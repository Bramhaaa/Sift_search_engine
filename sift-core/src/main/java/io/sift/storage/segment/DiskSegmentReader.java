package io.sift.storage.segment;

import io.sift.index.Posting;
import io.sift.model.Document;
import io.sift.query.BooleanClause;
import io.sift.query.BooleanQuery;
import io.sift.query.PhraseQuery;
import io.sift.query.Query;
import io.sift.query.TermQuery;
import io.sift.rank.BM25Scorer;
import io.sift.rank.BlockMaxWandScorer;
import io.sift.rank.CollectionStats;
import io.sift.rank.PostingsCursor;
import io.sift.rank.TopKCollector;
import io.sift.storage.codec.DeltaCodec;
import io.sift.storage.codec.VByte;
import io.sift.storage.fs.FileSystem;
import io.sift.storage.fs.IndexInput;

import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Reads an immutable segment (Format v2) from disk, verifying CRC32 checksums on open (FR-IDX-2, FR-IDX-5).
 * Supports:
 * - Sorted term dictionary with binary search and ordered prefix/range scans (FR-IDX-4)
 * - 128-doc posting blocks with skip pointers and Block-Max WAND upper bounds (FR-IDX-3, FR-RNK-4)
 * - Lazy position decoding (read only for phrase queries)
 * - Persistent LiveDocs deletion bitmaps and reference-counted snapshot isolation (FR-IDX-8).
 */
public final class DiskSegmentReader implements Closeable {

    public record TermEntry(int docFreq, long totalTermFreq, long postOffset, long posOffset) {}

    public record SkipEntry(int lastDocId, long blockOffset, int maxTf, int minDocLen) {}

    private record FieldDictionary(String[] terms, TermEntry[] entries) {
        TermEntry lookup(String term) {
            int idx = Arrays.binarySearch(terms, term);
            return idx >= 0 ? entries[idx] : null;
        }
    }

    private final FileSystem fs;
    private final Path segmentDir;
    private final String segmentName;
    private final SegmentMetadata metadata;

    private final IndexInput postIn;
    private final IndexInput posIn;
    private final IndexInput storeIn;
    private final IndexInput normIn;

    // Field -> sorted term dictionary (binary search + ordered scan)
    private final Map<String, FieldDictionary> dictionary = new HashMap<>();

    // Field -> docId -> docLength
    private final Map<String, int[]> fieldNorms = new HashMap<>();
    private final Map<String, Long> fieldTotalLengths = new HashMap<>();

    // Document offset in .store file
    private final long[] docOffsets;

    // External ID <-> Local docId mappings loaded from .ids
    private final String[] externalIds;
    private final Map<String, Integer> externalToLocalId;

    // Current immutable LiveDocs bitmap for this segment
    private volatile LiveDocs liveDocs;

    // Reference counting for snapshot safety (FR-IDX-8)
    private final AtomicInteger refCount = new AtomicInteger(1);
    private volatile boolean closed = false;

    public DiskSegmentReader(FileSystem fs, Path segmentDir, String segmentName) throws IOException {
        this(fs, segmentDir, segmentName, 0L);
    }

    public DiskSegmentReader(FileSystem fs, Path segmentDir, String segmentName, long delGen) throws IOException {
        this.fs = Objects.requireNonNull(fs);
        this.segmentDir = Objects.requireNonNull(segmentDir);
        this.segmentName = Objects.requireNonNull(segmentName);

        int v = DiskSegmentWriter.VERSION;

        // 1. Open and verify .info
        this.metadata = readAndVerifyInfo();

        // 2. Open and verify .store
        Path storePath = segmentDir.resolve(segmentName + ".store");
        this.storeIn = fs.openInput(storePath);
        CodecUtil.checkHeader(storeIn, DiskSegmentWriter.CODEC_STORE, v, v);
        CodecUtil.checkFooter(storeIn);
        this.docOffsets = readDocOffsets(storeIn, metadata.docCount());

        // 2b. Open and verify .ids (O(1) externalId <-> localDocId lookup)
        this.externalIds = new String[metadata.docCount()];
        this.externalToLocalId = new HashMap<>(Math.max(16, metadata.docCount() * 2));
        Path idsPath = segmentDir.resolve(segmentName + ".ids");
        try (IndexInput idsIn = fs.openInput(idsPath)) {
            CodecUtil.checkHeader(idsIn, DiskSegmentWriter.CODEC_IDS, v, v);
            CodecUtil.checkFooter(idsIn);
            idsIn.seek(0);
            CodecUtil.checkHeader(idsIn, DiskSegmentWriter.CODEC_IDS, v, v);
            int count = idsIn.readInt();
            for (int i = 0; i < count; i++) {
                String id = idsIn.readString();
                externalIds[i] = id;
                externalToLocalId.put(id, i);
            }
        }

        // 3. Open and verify .norm
        Path normPath = segmentDir.resolve(segmentName + ".norm");
        this.normIn = fs.openInput(normPath);
        CodecUtil.checkHeader(normIn, DiskSegmentWriter.CODEC_NORM, v, v);
        CodecUtil.checkFooter(normIn);
        readNorms(normIn);
        for (Map.Entry<String, int[]> e : fieldNorms.entrySet()) {
            long sum = 0L;
            for (int len : e.getValue()) {
                sum += len;
            }
            fieldTotalLengths.put(e.getKey(), sum);
        }

        // 4. Open and verify .post and .pos
        Path postPath = segmentDir.resolve(segmentName + ".post");
        this.postIn = fs.openInput(postPath);
        CodecUtil.checkHeader(postIn, DiskSegmentWriter.CODEC_POST, v, v);
        CodecUtil.checkFooter(postIn);

        Path posPath = segmentDir.resolve(segmentName + ".pos");
        this.posIn = fs.openInput(posPath);
        CodecUtil.checkHeader(posIn, DiskSegmentWriter.CODEC_POS, v, v);
        CodecUtil.checkFooter(posIn);

        // 5. Open and verify .dict (sorted arrays)
        Path dictPath = segmentDir.resolve(segmentName + ".dict");
        try (IndexInput dictIn = fs.openInput(dictPath)) {
            CodecUtil.checkHeader(dictIn, DiskSegmentWriter.CODEC_DICT, v, v);
            CodecUtil.checkFooter(dictIn);
            readDictionary(dictIn);
        }

        // 6. Load persistent deletion bitmap if delGen > 0
        if (delGen > 0) {
            Path delPath = segmentDir.resolve(LiveDocs.fileName(segmentName, delGen));
            this.liveDocs = LiveDocs.read(fs, delPath);
        } else {
            this.liveDocs = LiveDocs.allLive(metadata.docCount());
        }
    }

    public SegmentMetadata metadata() {
        return metadata;
    }

    public int docCount() {
        return metadata.docCount();
    }

    public String getExternalId(int docId) {
        return externalIds[docId];
    }

    public Integer getLocalDocId(String externalId) {
        return externalToLocalId.get(externalId);
    }

    public LiveDocs liveDocs() {
        return liveDocs;
    }

    public void setLiveDocs(LiveDocs updated) {
        this.liveDocs = Objects.requireNonNull(updated);
    }

    public long totalFieldLength(String field) {
        return fieldTotalLengths.getOrDefault(field, 0L);
    }

    public List<String> termsForField(String field) {
        FieldDictionary fd = dictionary.get(field);
        return fd == null ? List.of() : List.of(fd.terms());
    }

    /**
     * Opens a block-aware {@link PostingsCursor} for a (field, term) pair without reading positions.
     * Returns {@code null} if the term does not exist in this segment.
     */
    public synchronized PostingsCursor openPostingsCursor(String field, String term) throws IOException {
        ensureOpen();
        FieldDictionary fd = dictionary.get(field);
        if (fd == null) return null;
        TermEntry entry = fd.lookup(term);
        if (entry == null) return null;

        postIn.seek(entry.postOffset());
        int df = postIn.readInt();
        int numBlocks = postIn.readInt();
        SkipEntry[] skips = new SkipEntry[numBlocks];
        int globalMaxTf = 0;
        int globalMinDocLen = Integer.MAX_VALUE;

        for (int b = 0; b < numBlocks; b++) {
            int lastDoc = postIn.readInt();
            long blockOff = postIn.readLong();
            int maxTf = postIn.readInt();
            int minLen = postIn.readInt();
            skips[b] = new SkipEntry(lastDoc, blockOff, maxTf, minLen);
            if (maxTf > globalMaxTf) globalMaxTf = maxTf;
            if (minLen < globalMinDocLen) globalMinDocLen = minLen;
        }
        if (globalMinDocLen == Integer.MAX_VALUE) globalMinDocLen = 1;

        return new BlockPostingsCursor(df, skips, globalMaxTf, globalMinDocLen);
    }

    /**
     * Evaluates a pure top-K disjunction directly into {@code collector} using Block-Max WAND.
     */
    public synchronized BlockMaxWandScorer.WandStats evaluateWand(
        List<TermQuery> termQueries,
        BM25Scorer scorer,
        LiveDocs snapshotLiveDocs,
        CollectionStats stats,
        TopKCollector collector
    ) throws IOException {
        ensureOpen();
        List<BlockMaxWandScorer.TermCursor> cursors = new ArrayList<>();
        for (TermQuery tq : termQueries) {
            if (tq.field() != null) {
                addTermCursor(cursors, tq.field(), tq.term(), tq.boost(), scorer, stats);
            } else {
                addTermCursor(cursors, "title", tq.term(), 2.0 * tq.boost(), scorer, stats);
                addTermCursor(cursors, "body", tq.term(), 1.0 * tq.boost(), scorer, stats);
            }
        }
        if (cursors.isEmpty()) {
            return new BlockMaxWandScorer.WandStats(0L, 0L, false);
        }
        return BlockMaxWandScorer.score(cursors, snapshotLiveDocs, this::getExternalId, collector);
    }

    private void addTermCursor(
        List<BlockMaxWandScorer.TermCursor> out,
        String field,
        String term,
        double boost,
        BM25Scorer scorer,
        CollectionStats stats
    ) throws IOException {
        PostingsCursor cursor = openPostingsCursor(field, term);
        if (cursor == null) return;

        long totalDocs = stats != null ? stats.totalDocs() : docCount();
        long df = stats != null ? stats.docFreq(field, term) : docFreq(field, term);
        double idf = scorer.idf(totalDocs, df);
        if (idf <= 0.0) return;

        double avgdl = stats != null ? stats.avgDocLength(field) : (totalDocs > 0 ? (double) totalFieldLength(field) / totalDocs : 1.0);
        int[] norms = fieldNorms.get(field);
        out.add(new BlockMaxWandScorer.TermCursor(
            cursor,
            idf,
            avgdl,
            boost,
            docId -> (norms != null && docId >= 0 && docId < norms.length) ? norms[docId] : 0,
            scorer
        ));
    }

    // -------------------------------------------------------------
    // Exhaustive reference evaluation (never reads .pos for TermQuery)
    // -------------------------------------------------------------

    public synchronized Map<Integer, Double> evaluate(Query query, BM25Scorer scorer, LiveDocs snapshotLiveDocs) throws IOException {
        return evaluate(query, scorer, snapshotLiveDocs, null);
    }

    public synchronized Map<Integer, Double> evaluate(Query query, BM25Scorer scorer, LiveDocs snapshotLiveDocs, CollectionStats stats) throws IOException {
        ensureOpen();
        if (query instanceof TermQuery tq) {
            return evaluateTerm(tq, scorer, snapshotLiveDocs, stats);
        } else if (query instanceof PhraseQuery pq) {
            return evaluatePhrase(pq, scorer, snapshotLiveDocs, stats);
        } else if (query instanceof BooleanQuery bq) {
            return evaluateBoolean(bq, scorer, snapshotLiveDocs, stats);
        }
        return Collections.emptyMap();
    }

    public synchronized Map<Integer, Double> evaluate(Query query, BM25Scorer scorer, Set<String> deletedIds) throws IOException {
        LiveDocs snap = liveDocs;
        if (deletedIds != null && !deletedIds.isEmpty()) {
            java.util.BitSet bits = snap.copyDeletedBits();
            for (String extId : deletedIds) {
                Integer local = externalToLocalId.get(extId);
                if (local != null) {
                    bits.set(local);
                }
            }
            snap = new LiveDocs(docCount(), bits);
        }
        return evaluate(query, scorer, snap, null);
    }

    private Map<Integer, Double> evaluateTerm(TermQuery tq, BM25Scorer scorer, LiveDocs snap, CollectionStats stats) throws IOException {
        Map<Integer, Double> scores = new HashMap<>();
        if (tq.field() != null) {
            scoreTermField(tq.field(), tq.term(), tq.boost(), scorer, snap, stats, scores);
        } else {
            scoreTermField("title", tq.term(), 2.0 * tq.boost(), scorer, snap, stats, scores);
            scoreTermField("body", tq.term(), 1.0 * tq.boost(), scorer, snap, stats, scores);
        }
        return scores;
    }

    private void scoreTermField(String field, String term, double boost, BM25Scorer scorer, LiveDocs snap, CollectionStats stats, Map<Integer, Double> out) throws IOException {
        PostingsCursor cursor = openPostingsCursor(field, term);
        if (cursor == null) return;

        long totalDocs = stats != null ? stats.totalDocs() : docCount();
        long df = stats != null ? stats.docFreq(field, term) : docFreq(field, term);
        double idf = scorer.idf(totalDocs, df);
        if (idf <= 0.0) return;

        double avgdl = stats != null ? stats.avgDocLength(field) : (totalDocs > 0 ? (double) totalFieldLength(field) / totalDocs : 1.0);
        int[] norms = fieldNorms.get(field);

        int docId;
        while ((docId = cursor.nextDoc()) != PostingsCursor.NO_MORE_DOCS) {
            if (snap != null && snap.isDeleted(docId)) continue;
            int docLen = (norms != null && docId < norms.length) ? norms[docId] : 0;
            double s = scorer.scoreTerm(cursor.freq(), docLen, avgdl, idf) * boost;
            if (s > 0.0) {
                out.merge(docId, s, Double::sum);
            }
        }
    }

    private Map<Integer, Double> evaluatePhrase(PhraseQuery pq, BM25Scorer scorer, LiveDocs snap, CollectionStats stats) throws IOException {
        Map<Integer, Double> scores = new HashMap<>();
        if (pq.field() != null) {
            scorePhraseField(pq.field(), pq.terms(), pq.positions(), pq.boost(), scorer, snap, stats, scores);
        } else {
            scorePhraseField("title", pq.terms(), pq.positions(), 2.0 * pq.boost(), scorer, snap, stats, scores);
            scorePhraseField("body", pq.terms(), pq.positions(), 1.0 * pq.boost(), scorer, snap, stats, scores);
        }
        return scores;
    }

    private void scorePhraseField(String field, List<String> terms, List<Integer> positions, double boost, BM25Scorer scorer, LiveDocs snap, CollectionStats stats, Map<Integer, Double> out) throws IOException {
        if (terms.isEmpty()) return;

        // 1. Intersect doc IDs using skip pointers (without decoding positions yet!)
        List<PostingsCursor> cursors = new ArrayList<>(terms.size());
        for (String term : terms) {
            PostingsCursor c = openPostingsCursor(field, term);
            if (c == null) return;
            cursors.add(c);
        }

        Set<Integer> candidateDocs = new HashSet<>();
        int target = cursors.getFirst().nextDoc();
        while (target != PostingsCursor.NO_MORE_DOCS) {
            boolean allMatch = true;
            for (int i = 1; i < cursors.size(); i++) {
                int d = cursors.get(i).advance(target);
                if (d == PostingsCursor.NO_MORE_DOCS) {
                    target = PostingsCursor.NO_MORE_DOCS;
                    allMatch = false;
                    break;
                }
                if (d > target) {
                    target = cursors.getFirst().advance(d);
                    allMatch = false;
                    break;
                }
            }
            if (allMatch) {
                if (snap == null || snap.isLive(target)) {
                    candidateDocs.add(target);
                }
                target = cursors.getFirst().nextDoc();
            }
        }

        if (candidateDocs.isEmpty()) return;

        // 2. Lazily decode positions only for terms when at least one candidate doc matched all terms
        List<Map<Integer, List<Integer>>> termPosLists = new ArrayList<>(terms.size());
        for (String term : terms) {
            List<Posting> postings = getPostings(field, term);
            Map<Integer, List<Integer>> byDoc = new HashMap<>();
            for (Posting p : postings) {
                if (candidateDocs.contains(p.docId())) {
                    byDoc.put(p.docId(), p.positions());
                }
            }
            termPosLists.add(byDoc);
        }

        long totalDocs = stats != null ? stats.totalDocs() : docCount();
        double avgdl = stats != null ? stats.avgDocLength(field) : (totalDocs > 0 ? (double) totalFieldLength(field) / totalDocs : 1.0);

        for (int docId : candidateDocs) {
            List<Integer> initialPositions = termPosLists.getFirst().get(docId);
            if (initialPositions == null) continue;

            List<Set<Integer>> posSets = new ArrayList<>(terms.size());
            posSets.add(null);
            for (int t = 1; t < terms.size(); t++) {
                List<Integer> pl = termPosLists.get(t).get(docId);
                posSets.add(pl != null ? new HashSet<>(pl) : Set.of());
            }

            int phraseFreq = 0;
            for (int startPos : initialPositions) {
                boolean matches = true;
                for (int termIdx = 1; termIdx < terms.size(); termIdx++) {
                    int expectedPos = startPos + (positions.get(termIdx) - positions.get(0));
                    if (!posSets.get(termIdx).contains(expectedPos)) {
                        matches = false;
                        break;
                    }
                }
                if (matches) phraseFreq++;
            }

            if (phraseFreq > 0) {
                int docLen = getDocumentLength(field, docId);
                double totalScore = 0.0;
                for (String term : terms) {
                    long df = stats != null ? stats.docFreq(field, term) : docFreq(field, term);
                    double idf = scorer.idf(totalDocs, df);
                    totalScore += scorer.scoreTerm(phraseFreq, docLen, avgdl, idf);
                }
                double finalScore = totalScore * boost;
                if (finalScore > 0.0) {
                    out.merge(docId, finalScore, Double::sum);
                }
            }
        }
    }

    private Map<Integer, Double> evaluateBoolean(BooleanQuery bq, BM25Scorer scorer, LiveDocs snap, CollectionStats stats) throws IOException {
        List<BooleanClause> mustClauses = new ArrayList<>();
        List<BooleanClause> shouldClauses = new ArrayList<>();
        List<BooleanClause> mustNotClauses = new ArrayList<>();

        for (BooleanClause clause : bq.clauses()) {
            switch (clause.occur()) {
                case MUST -> mustClauses.add(clause);
                case SHOULD -> shouldClauses.add(clause);
                case MUST_NOT -> mustNotClauses.add(clause);
            }
        }

        Set<Integer> excludedDocs = new HashSet<>();
        for (BooleanClause clause : mustNotClauses) {
            excludedDocs.addAll(evaluate(clause.query(), scorer, snap, stats).keySet());
        }

        Map<Integer, Double> resultMap = new HashMap<>();

        if (!mustClauses.isEmpty()) {
            Map<Integer, Double> intersection = null;
            for (BooleanClause clause : mustClauses) {
                Map<Integer, Double> clauseRes = evaluate(clause.query(), scorer, snap, stats);
                if (intersection == null) {
                    intersection = new HashMap<>(clauseRes);
                } else {
                    intersection.keySet().retainAll(clauseRes.keySet());
                    for (Map.Entry<Integer, Double> e : clauseRes.entrySet()) {
                        if (intersection.containsKey(e.getKey())) {
                            intersection.merge(e.getKey(), e.getValue(), Double::sum);
                        }
                    }
                }
                if (intersection.isEmpty()) return Collections.emptyMap();
            }
            if (intersection != null) resultMap.putAll(intersection);

            if (!shouldClauses.isEmpty() && !resultMap.isEmpty()) {
                for (BooleanClause clause : shouldClauses) {
                    Map<Integer, Double> shouldRes = evaluate(clause.query(), scorer, snap, stats);
                    for (Map.Entry<Integer, Double> e : shouldRes.entrySet()) {
                        if (resultMap.containsKey(e.getKey())) {
                            resultMap.merge(e.getKey(), e.getValue(), Double::sum);
                        }
                    }
                }
            }
        } else {
            for (BooleanClause clause : shouldClauses) {
                Map<Integer, Double> shouldRes = evaluate(clause.query(), scorer, snap, stats);
                for (Map.Entry<Integer, Double> e : shouldRes.entrySet()) {
                    resultMap.merge(e.getKey(), e.getValue(), Double::sum);
                }
            }
        }

        if (!excludedDocs.isEmpty()) {
            resultMap.keySet().removeAll(excludedDocs);
        }

        return resultMap;
    }

    /**
     * Full postings + positions read for phrase queries and inspection/tests.
     */
    public synchronized List<Posting> getPostings(String field, String term) throws IOException {
        ensureOpen();
        FieldDictionary fd = dictionary.get(field);
        if (fd == null) return Collections.emptyList();
        TermEntry entry = fd.lookup(term);
        if (entry == null) return Collections.emptyList();

        PostingsCursor cursor = openPostingsCursor(field, term);
        if (cursor == null) return Collections.emptyList();

        posIn.seek(entry.posOffset());
        int posDf = posIn.readInt();

        List<Posting> postings = new ArrayList<>(entry.docFreq());
        int docId;
        int idx = 0;
        while ((docId = cursor.nextDoc()) != PostingsCursor.NO_MORE_DOCS) {
            List<Integer> positions = Collections.emptyList();
            if (idx < posDf) {
                int pBytesLen = posIn.readInt();
                byte[] pBytes = new byte[pBytesLen];
                posIn.readBytes(pBytes, 0, pBytesLen);
                positions = DeltaCodec.decodeDeltas(new ByteArrayInputStream(pBytes));
            }
            postings.add(new Posting(docId, cursor.freq(), positions));
            idx++;
        }
        return postings;
    }

    public synchronized Document getDocument(int docId) throws IOException {
        ensureOpen();
        if (docId < 0 || docId >= docOffsets.length) {
            throw new IndexOutOfBoundsException("docId " + docId + " out of bounds for docCount " + docOffsets.length);
        }

        storeIn.seek(docOffsets[docId]);
        String extId = storeIn.readString();
        String title = storeIn.readString();
        String body = storeIn.readString();

        return Document.builder(extId)
            .title(title)
            .body(body)
            .build();
    }

    public int getDocumentLength(String field, int docId) {
        int[] norms = fieldNorms.get(field);
        if (norms == null || docId < 0 || docId >= norms.length) {
            return 0;
        }
        return norms[docId];
    }

    public int docFreq(String field, String term) {
        FieldDictionary fd = dictionary.get(field);
        if (fd == null) return 0;
        TermEntry entry = fd.lookup(term);
        return entry != null ? entry.docFreq() : 0;
    }

    // -------------------------------------------------------------
    // Block-aware PostingsCursor with skip pointers & block-max stats
    // -------------------------------------------------------------

    private final class BlockPostingsCursor implements PostingsCursor {
        private final int df;
        private final SkipEntry[] skips;
        private final int globalMaxTf;
        private final int globalMinDocLen;

        private int currentBlock = -1;
        private int shallowBlock = 0;
        private int[] blockDocIds = new int[DiskSegmentWriter.BLOCK_SIZE];
        private int[] blockTfs = new int[DiskSegmentWriter.BLOCK_SIZE];
        private int blockCount = 0;
        private int indexInBlock = 0;

        private int currentDoc = -1;
        private int currentFreq = 0;
        private long visited = 0L;
        private long skippedBlocks = 0L;

        BlockPostingsCursor(int df, SkipEntry[] skips, int globalMaxTf, int globalMinDocLen) {
            this.df = df;
            this.skips = skips;
            this.globalMaxTf = globalMaxTf;
            this.globalMinDocLen = globalMinDocLen;
        }

        private void decodeBlock(int blockIdx) throws IOException {
            SkipEntry skip = skips[blockIdx];
            postIn.seek(skip.blockOffset());
            int byteLen = postIn.readInt();
            byte[] blockBytes = new byte[byteLen];
            postIn.readBytes(blockBytes, 0, byteLen);

            ByteArrayInputStream bis = new ByteArrayInputStream(blockBytes);
            this.blockCount = VByte.readVInt(bis);
            int prev = 0;
            for (int i = 0; i < blockCount; i++) {
                int delta = VByte.readVInt(bis);
                prev = (i == 0) ? delta : (prev + delta);
                blockDocIds[i] = prev;
            }
            for (int i = 0; i < blockCount; i++) {
                blockTfs[i] = VByte.readVInt(bis);
            }
            this.currentBlock = blockIdx;
            if (shallowBlock < blockIdx) {
                shallowBlock = blockIdx;
            }
            this.indexInBlock = 0;
        }

        @Override
        public int docId() {
            return currentDoc;
        }

        @Override
        public int freq() {
            return currentFreq;
        }

        @Override
        public int nextDoc() throws IOException {
            if (currentDoc == NO_MORE_DOCS) return NO_MORE_DOCS;
            if (currentBlock < 0 || indexInBlock >= blockCount) {
                int nextBlk = currentBlock + 1;
                if (nextBlk >= skips.length) {
                    currentDoc = NO_MORE_DOCS;
                    currentFreq = 0;
                    return NO_MORE_DOCS;
                }
                decodeBlock(nextBlk);
            }
            currentDoc = blockDocIds[indexInBlock];
            currentFreq = blockTfs[indexInBlock];
            indexInBlock++;
            visited++;
            return currentDoc;
        }

        @Override
        public int advance(int target) throws IOException {
            if (currentDoc == NO_MORE_DOCS) return NO_MORE_DOCS;
            if (currentDoc >= target) return currentDoc;

            // If target is beyond the current decoded block, skip directly via skip table!
            if (currentBlock < 0 || target > skips[currentBlock].lastDocId()) {
                int startSearch = Math.max(0, currentBlock + 1);
                // Binary search over skips[startSearch .. skips.length - 1] for first lastDocId >= target
                int lo = startSearch;
                int hi = skips.length - 1;
                int found = skips.length;
                while (lo <= hi) {
                    int mid = (lo + hi) >>> 1;
                    if (skips[mid].lastDocId() >= target) {
                        found = mid;
                        hi = mid - 1;
                    } else {
                        lo = mid + 1;
                    }
                }
                if (found >= skips.length) {
                    skippedBlocks += (skips.length - startSearch);
                    currentDoc = NO_MORE_DOCS;
                    currentFreq = 0;
                    return NO_MORE_DOCS;
                }
                skippedBlocks += (found - startSearch);
                decodeBlock(found);
            }

            // Binary search within the decoded block for first docId >= target
            int lo = indexInBlock;
            int hi = blockCount - 1;
            int found = blockCount;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                if (blockDocIds[mid] >= target) {
                    found = mid;
                    hi = mid - 1;
                } else {
                    lo = mid + 1;
                }
            }
            if (found >= blockCount) {
                currentDoc = NO_MORE_DOCS;
                currentFreq = 0;
                return NO_MORE_DOCS;
            }
            currentDoc = blockDocIds[found];
            currentFreq = blockTfs[found];
            indexInBlock = found + 1;
            visited++;
            return currentDoc;
        }

        @Override
        public int advanceShallow(int target) {
            if (skips.length == 0 || target == NO_MORE_DOCS) {
                return NO_MORE_DOCS;
            }
            // Start from currentBlock (monotonic), never shallowBlock (which may have looked ahead of currentDoc)
            int lo = Math.max(0, currentBlock);
            if (lo < skips.length && skips[lo].lastDocId() >= target) {
                shallowBlock = lo;
                return skips[lo].lastDocId();
            }
            int hi = skips.length - 1;
            int found = skips.length;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                if (skips[mid].lastDocId() >= target) {
                    found = mid;
                    hi = mid - 1;
                } else {
                    lo = mid + 1;
                }
            }
            if (found >= skips.length) {
                shallowBlock = skips.length;
                return NO_MORE_DOCS;
            }
            shallowBlock = found;
            return skips[found].lastDocId();
        }

        @Override
        public int blockMaxTf() {
            return (shallowBlock >= 0 && shallowBlock < skips.length) ? skips[shallowBlock].maxTf() : 0;
        }

        @Override
        public int blockMinDocLen() {
            return (shallowBlock >= 0 && shallowBlock < skips.length) ? skips[shallowBlock].minDocLen() : 1;
        }

        @Override
        public int globalMaxTf() {
            return globalMaxTf;
        }

        @Override
        public int globalMinDocLen() {
            return globalMinDocLen;
        }

        @Override
        public long postingsVisited() {
            return visited;
        }

        @Override
        public long blocksSkipped() {
            return skippedBlocks;
        }
    }

    // -------------------------------------------------------------
    // Reference Counting (FR-IDX-8)
    // -------------------------------------------------------------

    public void incRef() {
        int refs = refCount.incrementAndGet();
        if (refs <= 1) {
            throw new IllegalStateException("Cannot increment refCount on an already closed segment reader");
        }
    }

    public void decRef() throws IOException {
        int refs = refCount.decrementAndGet();
        if (refs == 0) {
            closeInternal();
        } else if (refs < 0) {
            throw new IllegalStateException("Negative refCount: " + refs);
        }
    }

    public int refCount() {
        return refCount.get();
    }

    @Override
    public void close() throws IOException {
        decRef();
    }

    private void closeInternal() throws IOException {
        if (!closed) {
            closed = true;
            postIn.close();
            posIn.close();
            storeIn.close();
            normIn.close();
        }
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("SegmentReader " + segmentName + " is already closed");
        }
    }

    // -------------------------------------------------------------
    // Internal Readers
    // -------------------------------------------------------------

    private SegmentMetadata readAndVerifyInfo() throws IOException {
        Path infoPath = segmentDir.resolve(segmentName + ".info");
        int v = DiskSegmentWriter.VERSION;
        try (IndexInput in = fs.openInput(infoPath)) {
            CodecUtil.checkHeader(in, DiskSegmentWriter.CODEC_INFO, v, v);
            CodecUtil.checkFooter(in);

            in.seek(0);
            CodecUtil.checkHeader(in, DiskSegmentWriter.CODEC_INFO, v, v);
            String name = in.readString();
            int docCount = in.readInt();
            int deletedCount = in.readInt();
            long minSeqNo = in.readLong();
            long maxSeqNo = in.readLong();
            long creationTime = in.readLong();
            return new SegmentMetadata(name, docCount, deletedCount, minSeqNo, maxSeqNo, creationTime, 0L);
        }
    }

    private long[] readDocOffsets(IndexInput in, int docCount) throws IOException {
        long footerStart = in.length() - CodecUtil.FOOTER_LENGTH;
        long offsetsStart = footerStart - (long) docCount * 8L;
        in.seek(offsetsStart);
        long[] offsets = new long[docCount];
        for (int i = 0; i < docCount; i++) {
            offsets[i] = in.readLong();
        }
        return offsets;
    }

    private void readNorms(IndexInput in) throws IOException {
        in.seek(0);
        CodecUtil.checkHeader(in, DiskSegmentWriter.CODEC_NORM, DiskSegmentWriter.VERSION, DiskSegmentWriter.VERSION);
        int fieldCount = in.readInt();
        for (int f = 0; f < fieldCount; f++) {
            String fieldName = in.readString();
            int docCount = in.readInt();
            int[] norms = new int[docCount];
            for (int i = 0; i < docCount; i++) {
                norms[i] = in.readInt();
            }
            fieldNorms.put(fieldName, norms);
        }
    }

    private void readDictionary(IndexInput in) throws IOException {
        in.seek(0);
        CodecUtil.checkHeader(in, DiskSegmentWriter.CODEC_DICT, DiskSegmentWriter.VERSION, DiskSegmentWriter.VERSION);
        int fieldCount = in.readInt();
        for (int f = 0; f < fieldCount; f++) {
            String fieldName = in.readString();
            int termCount = in.readInt();
            String[] terms = new String[termCount];
            TermEntry[] entries = new TermEntry[termCount];
            for (int t = 0; t < termCount; t++) {
                String term = in.readString();
                int df = in.readInt();
                long ttf = in.readLong();
                long postOffset = in.readLong();
                long posOffset = in.readLong();
                terms[t] = term;
                entries[t] = new TermEntry(df, ttf, postOffset, posOffset);
            }
            dictionary.put(fieldName, new FieldDictionary(terms, entries));
        }
    }
}
