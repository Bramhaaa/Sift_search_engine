package io.sift.rank;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.PriorityQueue;

/**
 * Bounded min-heap collector for top-K results.
 * Tie-breaking: higher score first; if equal score, lower external ID first (lexicographically).
 */
public final class TopKCollector {

    public record ScoredDoc(int docId, String externalId, double score) {
        public ScoredDoc {
            Objects.requireNonNull(externalId, "externalId must not be null");
        }
    }

    private final int k;
    private final PriorityQueue<ScoredDoc> minHeap;
    private long totalHits = 0;

    /**
     * Comparator where the "worst" (minimum) element has lower score,
     * or on equal score, higher external ID (so it gets evicted first).
     */
    private static final Comparator<ScoredDoc> WORST_FIRST = (a, b) -> {
        int scoreCmp = Double.compare(a.score(), b.score());
        if (scoreCmp != 0) {
            return scoreCmp;
        }
        // Higher externalId is "worse" in tie-break, so compareTo reversed
        return b.externalId().compareTo(a.externalId());
    };

    /**
     * Final presentation comparator: higher score first, lower external ID first.
     */
    private static final Comparator<ScoredDoc> BEST_FIRST = (a, b) -> {
        int scoreCmp = Double.compare(b.score(), a.score());
        if (scoreCmp != 0) {
            return scoreCmp;
        }
        return a.externalId().compareTo(b.externalId());
    };

    public TopKCollector(int k) {
        if (k <= 0) {
            throw new IllegalArgumentException("k must be positive: " + k);
        }
        this.k = k;
        this.minHeap = new PriorityQueue<>(k, WORST_FIRST);
    }

    public void collect(int docId, String externalId, double score) {
        totalHits++;
        if (score <= 0.0) {
            return;
        }

        // Canonicalize to 12 decimal places to eliminate 1-ULP IEEE-754 summation-order drift
        // between exhaustive and WAND scorers so true ties always break deterministically by externalId.
        double canonicalScore = Math.rint(score * 1e12) / 1e12;
        ScoredDoc candidate = new ScoredDoc(docId, externalId, canonicalScore);

        if (minHeap.size() < k) {
            minHeap.add(candidate);
        } else {
            ScoredDoc worst = minHeap.peek();
            if (worst != null && WORST_FIRST.compare(candidate, worst) > 0) {
                minHeap.poll();
                minHeap.add(candidate);
            }
        }
    }

    public double threshold() {
        if (minHeap.size() < k) {
            return 0.0;
        }
        ScoredDoc worst = minHeap.peek();
        return worst != null ? worst.score() : 0.0;
    }

    public int size() {
        return minHeap.size();
    }

    public long totalHits() {
        return totalHits;
    }

    public List<ScoredDoc> topDocs() {
        List<ScoredDoc> results = new ArrayList<>(minHeap);
        results.sort(BEST_FIRST);
        return Collections.unmodifiableList(results);
    }
}
