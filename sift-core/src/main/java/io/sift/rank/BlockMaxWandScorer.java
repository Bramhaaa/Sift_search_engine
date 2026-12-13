package io.sift.rank;

import io.sift.storage.segment.LiveDocs;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.IntFunction;
import java.util.function.IntUnaryOperator;

/**
 * Block-Max WAND (Ding & Suel, SIGIR 2011) top-K disjunction scorer.
 * Uses per-block (maxTf, minDocLen) upper bounds to skip entire 128-doc posting blocks
 * that cannot enter the top-K heap. Strictly preserves exact top-K equivalence (including ties)
 * by only pruning when {@code upperBound < threshold} (strictly less than).
 */
public final class BlockMaxWandScorer {

    public static final class TermCursor {
        final PostingsCursor cursor;
        final double idf;
        final double avgdl;
        final double boost;
        final IntUnaryOperator docLenLookup;
        final double globalUpperBound;
        final BM25Scorer scorer;
        int ordinal;

        public TermCursor(
            PostingsCursor cursor,
            double idf,
            double avgdl,
            double boost,
            IntUnaryOperator docLenLookup,
            BM25Scorer scorer
        ) {
            this.cursor = cursor;
            this.idf = idf;
            this.avgdl = avgdl;
            this.boost = boost;
            this.docLenLookup = docLenLookup;
            this.scorer = scorer;
            this.globalUpperBound = scorer.scoreTerm(
                Math.max(1, cursor.globalMaxTf()),
                Math.max(1, cursor.globalMinDocLen()),
                avgdl,
                idf
            ) * boost;
        }

        double blockUpperBound(int targetDocId) {
            int upTo = cursor.advanceShallow(targetDocId);
            if (upTo == PostingsCursor.NO_MORE_DOCS) {
                return 0.0;
            }
            return scorer.scoreTerm(
                Math.max(1, cursor.blockMaxTf()),
                Math.max(1, cursor.blockMinDocLen()),
                avgdl,
                idf
            ) * boost;
        }

        double scoreCurrent() {
            int docLen = docLenLookup.applyAsInt(cursor.docId());
            return scorer.scoreTerm(cursor.freq(), docLen, avgdl, idf) * boost;
        }
    }

    public record WandStats(long postingsVisited, long blocksSkipped, boolean pruned) {}

    private BlockMaxWandScorer() {}

    /**
     * Scores a disjunction of {@link TermCursor}s into {@code collector} using Block-Max WAND.
     * Multiple cursors may refer to different fields (e.g. title and body) for the same term;
     * their contributions for a given docId are summed atomically before insertion into the heap.
     */
    public static WandStats score(
        List<TermCursor> inputCursors,
        LiveDocs liveDocs,
        IntFunction<String> externalIdLookup,
        TopKCollector collector
    ) throws IOException {
        List<TermCursor> active = new ArrayList<>(inputCursors.size());
        for (int i = 0; i < inputCursors.size(); i++) {
            TermCursor tc = inputCursors.get(i);
            tc.ordinal = i;
            if (tc.globalUpperBound > 0.0 && tc.cursor.nextDoc() != PostingsCursor.NO_MORE_DOCS) {
                active.add(tc);
            }
        }

        boolean pruned = false;
        // Tie-break by original cursor ordinal so aligned cursors sum in identical IEEE-754 order to Exhaustive
        Comparator<TermCursor> byDocId = Comparator
            .comparingInt((TermCursor tc) -> tc.cursor.docId())
            .thenComparingInt(tc -> tc.ordinal);

        while (!active.isEmpty()) {
            active.sort(byDocId);

            // 1. Find pivot: smallest index p where sum(globalUpperBound[0..p]) >= threshold
            // (using strict '<' with 1e-12 epsilon so equal-score ties are never dropped).
            double threshold = collector.threshold();
            double sumUb = 0.0;
            int pivot = -1;
            for (int i = 0; i < active.size(); i++) {
                sumUb += active.get(i).globalUpperBound;
                if (sumUb + 1e-12 >= threshold && sumUb > 0.0) {
                    pivot = i;
                    break;
                }
            }
            if (pivot == -1) {
                // Remaining cursors cannot reach the top-K threshold
                pruned = true;
                break;
            }

            int pivotDoc = active.get(pivot).cursor.docId();
            if (pivotDoc == PostingsCursor.NO_MORE_DOCS) {
                break;
            }

            // Include all subsequent cursors that are also already at pivotDoc
            while (pivot + 1 < active.size() && active.get(pivot + 1).cursor.docId() == pivotDoc) {
                pivot++;
            }

            if (active.getFirst().cursor.docId() == pivotDoc) {
                // 2. All cursors 0..pivot are aligned at pivotDoc.
                // Check tighter block-max upper bound before scoring!
                double blockUb = 0.0;
                int minBlockEnd = Integer.MAX_VALUE;
                for (int i = 0; i <= pivot; i++) {
                    TermCursor tc = active.get(i);
                    int blockEnd = tc.cursor.advanceShallow(pivotDoc);
                    if (blockEnd < minBlockEnd) {
                        minBlockEnd = blockEnd;
                    }
                    blockUb += tc.blockUpperBound(pivotDoc);
                }
                // Also include any cursor > pivot whose block covers pivotDoc (safe upper bound)
                for (int i = pivot + 1; i < active.size(); i++) {
                    TermCursor tc = active.get(i);
                    if (tc.cursor.docId() <= pivotDoc) {
                        blockUb += tc.blockUpperBound(pivotDoc);
                    }
                }

                if (blockUb + 1e-12 >= threshold) {
                    // Score pivotDoc across all aligned cursors
                    if (liveDocs == null || liveDocs.isLive(pivotDoc)) {
                        double totalScore = 0.0;
                        for (int i = 0; i <= pivot; i++) {
                            totalScore += active.get(i).scoreCurrent();
                        }
                        if (totalScore > 0.0) {
                            collector.collect(pivotDoc, externalIdLookup.apply(pivotDoc), totalScore);
                        }
                    }
                    // Advance all cursors at pivotDoc
                    for (int i = pivot; i >= 0; i--) {
                        if (active.get(i).cursor.nextDoc() == PostingsCursor.NO_MORE_DOCS) {
                            active.remove(i);
                        }
                    }
                } else {
                    // Block-max pruned! Only docs up to min(minBlockEnd, nextCursorDoc - 1) are guaranteed below threshold.
                    pruned = true;
                    int nextTarget = Math.max(pivotDoc + 1, minBlockEnd == PostingsCursor.NO_MORE_DOCS ? PostingsCursor.NO_MORE_DOCS : minBlockEnd + 1);
                    if (pivot + 1 < active.size()) {
                        nextTarget = Math.min(nextTarget, active.get(pivot + 1).cursor.docId());
                    }
                    // Pick the cursor in 0..pivot with highest globalUpperBound to jump
                    int bestIdx = 0;
                    for (int i = 1; i <= pivot; i++) {
                        if (active.get(i).globalUpperBound > active.get(bestIdx).globalUpperBound) {
                            bestIdx = i;
                        }
                    }
                    if (active.get(bestIdx).cursor.advance(nextTarget) == PostingsCursor.NO_MORE_DOCS) {
                        active.remove(bestIdx);
                    }
                }
            } else {
                // 3. Cursors 0..pivot are NOT aligned at pivotDoc.
                // Check block-max upper bound at pivotDoc before advancing!
                double blockUb = 0.0;
                int minBlockEnd = Integer.MAX_VALUE;
                for (int i = 0; i <= pivot; i++) {
                    TermCursor tc = active.get(i);
                    int blockEnd = tc.cursor.advanceShallow(pivotDoc);
                    if (blockEnd < minBlockEnd) {
                        minBlockEnd = blockEnd;
                    }
                    blockUb += tc.blockUpperBound(pivotDoc);
                }

                if (blockUb + 1e-12 < threshold) {
                    // Even at pivotDoc, the block-max sum cannot beat threshold!
                    pruned = true;
                    int nextTarget = Math.max(pivotDoc + 1, minBlockEnd == PostingsCursor.NO_MORE_DOCS ? PostingsCursor.NO_MORE_DOCS : minBlockEnd + 1);
                    if (pivot + 1 < active.size()) {
                        nextTarget = Math.min(nextTarget, active.get(pivot + 1).cursor.docId());
                    }
                    // Advance cursor 0 (lowest docId < pivotDoc) to nextTarget
                    if (active.getFirst().cursor.advance(nextTarget) == PostingsCursor.NO_MORE_DOCS) {
                        active.removeFirst();
                    }
                } else {
                    // Advance cursor 0 (strictly behind pivotDoc) to pivotDoc using skip pointers
                    if (active.getFirst().cursor.advance(pivotDoc) == PostingsCursor.NO_MORE_DOCS) {
                        active.removeFirst();
                    }
                }
            }
        }

        long visited = 0L;
        long skipped = 0L;
        for (TermCursor tc : inputCursors) {
            visited += tc.cursor.postingsVisited();
            skipped += tc.cursor.blocksSkipped();
        }
        return new WandStats(visited, skipped, pruned);
    }
}
