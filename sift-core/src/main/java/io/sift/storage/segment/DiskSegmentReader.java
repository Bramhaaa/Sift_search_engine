package io.sift.storage.segment;

import io.sift.index.Posting;
import io.sift.model.Document;
import io.sift.storage.codec.DeltaCodec;
import io.sift.storage.fs.FileSystem;
import io.sift.storage.fs.IndexInput;

import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Reads an immutable segment from disk, verifying file integrity and checksums on open (FR-IDX-2, FR-IDX-5).
 * Implements reference counting for snapshot isolation (FR-IDX-8).
 */
public final class DiskSegmentReader implements Closeable {

    public record TermEntry(int docFreq, long postOffset) {}

    private final FileSystem fs;
    private final Path segmentDir;
    private final String segmentName;
    private final SegmentMetadata metadata;

    private final IndexInput postIn;
    private final IndexInput posIn;
    private final IndexInput storeIn;
    private final IndexInput normIn;

    // Field -> Term -> TermEntry
    private final Map<String, Map<String, TermEntry>> dictionary = new HashMap<>();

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

        // 1. Open and verify .info
        this.metadata = readAndVerifyInfo();

        // 2. Open and verify .store
        Path storePath = segmentDir.resolve(segmentName + ".store");
        this.storeIn = fs.openInput(storePath);
        CodecUtil.checkHeader(storeIn, DiskSegmentWriter.CODEC_STORE, 1, 1);
        CodecUtil.checkFooter(storeIn);
        this.docOffsets = readDocOffsets(storeIn, metadata.docCount());

        // 2b. Open and verify .ids (O(1) externalId <-> localDocId lookup)
        this.externalIds = new String[metadata.docCount()];
        this.externalToLocalId = new HashMap<>(Math.max(16, metadata.docCount() * 2));
        Path idsPath = segmentDir.resolve(segmentName + ".ids");
        try (IndexInput idsIn = fs.openInput(idsPath)) {
            CodecUtil.checkHeader(idsIn, DiskSegmentWriter.CODEC_IDS, 1, 1);
            CodecUtil.checkFooter(idsIn);
            idsIn.seek(0);
            CodecUtil.checkHeader(idsIn, DiskSegmentWriter.CODEC_IDS, 1, 1);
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
        CodecUtil.checkHeader(normIn, DiskSegmentWriter.CODEC_NORM, 1, 1);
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
        CodecUtil.checkHeader(postIn, DiskSegmentWriter.CODEC_POST, 1, 1);
        CodecUtil.checkFooter(postIn);

        Path posPath = segmentDir.resolve(segmentName + ".pos");
        this.posIn = fs.openInput(posPath);
        CodecUtil.checkHeader(posIn, DiskSegmentWriter.CODEC_POS, 1, 1);
        CodecUtil.checkFooter(posIn);

        // 5. Open and verify .dict
        Path dictPath = segmentDir.resolve(segmentName + ".dict");
        try (IndexInput dictIn = fs.openInput(dictPath)) {
            CodecUtil.checkHeader(dictIn, DiskSegmentWriter.CODEC_DICT, 1, 1);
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

    public SegmentMetadata metadata() {
        return metadata;
    }

    public int docCount() {
        return metadata.docCount();
    }

    public synchronized Map<Integer, Double> evaluate(io.sift.query.Query query, io.sift.rank.BM25Scorer scorer, LiveDocs snapshotLiveDocs) throws IOException {
        return evaluate(query, scorer, snapshotLiveDocs, null);
    }

    public synchronized Map<Integer, Double> evaluate(io.sift.query.Query query, io.sift.rank.BM25Scorer scorer, LiveDocs snapshotLiveDocs, io.sift.rank.CollectionStats stats) throws IOException {
        ensureOpen();
        if (query instanceof io.sift.query.TermQuery tq) {
            return evaluateTerm(tq, scorer, snapshotLiveDocs, stats);
        } else if (query instanceof io.sift.query.PhraseQuery pq) {
            return evaluatePhrase(pq, scorer, snapshotLiveDocs, stats);
        } else if (query instanceof io.sift.query.BooleanQuery bq) {
            return evaluateBoolean(bq, scorer, snapshotLiveDocs, stats);
        }
        return Collections.emptyMap();
    }

    public synchronized Map<Integer, Double> evaluate(io.sift.query.Query query, io.sift.rank.BM25Scorer scorer, Set<String> deletedIds) throws IOException {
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
        return evaluate(query, scorer, snap);
    }

    private Map<Integer, Double> evaluateTerm(io.sift.query.TermQuery tq, io.sift.rank.BM25Scorer scorer, LiveDocs snap, io.sift.rank.CollectionStats stats) throws IOException {
        Map<Integer, Double> scores = new HashMap<>();
        if (tq.field() != null) {
            scoreTermField(tq.field(), tq.term(), tq.boost(), scorer, snap, stats, scores);
        } else {
            scoreTermField("title", tq.term(), 2.0 * tq.boost(), scorer, snap, stats, scores);
            scoreTermField("body", tq.term(), 1.0 * tq.boost(), scorer, snap, stats, scores);
        }
        return scores;
    }

    private void scoreTermField(String field, String term, double boost, io.sift.rank.BM25Scorer scorer, LiveDocs snap, io.sift.rank.CollectionStats stats, Map<Integer, Double> out) throws IOException {
        List<Posting> postings = getPostings(field, term);
        if (postings.isEmpty()) return;

        long totalDocs = stats != null ? stats.totalDocs() : docCount();
        long df = stats != null ? stats.docFreq(field, term) : postings.size();
        double idf = scorer.idf(totalDocs, df);
        if (idf <= 0.0) return;

        double avgdl = stats != null ? stats.avgDocLength(field) : (totalDocs > 0 ? (double) totalFieldLength(field) / totalDocs : 1.0);
        for (Posting p : postings) {
            int docId = p.docId();
            if (snap != null && snap.isDeleted(docId)) continue;

            int docLen = getDocumentLength(field, docId);
            double s = scorer.scoreTerm(p.termFrequency(), docLen, avgdl, idf) * boost;
            if (s > 0.0) {
                out.merge(docId, s, Double::sum);
            }
        }
    }

    private Map<Integer, Double> evaluatePhrase(io.sift.query.PhraseQuery pq, io.sift.rank.BM25Scorer scorer, LiveDocs snap, io.sift.rank.CollectionStats stats) throws IOException {
        Map<Integer, Double> scores = new HashMap<>();
        if (pq.field() != null) {
            scorePhraseField(pq.field(), pq.terms(), pq.positions(), pq.boost(), scorer, snap, stats, scores);
        } else {
            scorePhraseField("title", pq.terms(), pq.positions(), 2.0 * pq.boost(), scorer, snap, stats, scores);
            scorePhraseField("body", pq.terms(), pq.positions(), 1.0 * pq.boost(), scorer, snap, stats, scores);
        }
        return scores;
    }

    private void scorePhraseField(String field, List<String> terms, List<Integer> positions, double boost, io.sift.rank.BM25Scorer scorer, LiveDocs snap, io.sift.rank.CollectionStats stats, Map<Integer, Double> out) throws IOException {
        if (terms.isEmpty()) return;

        List<List<Posting>> termPostings = new ArrayList<>();
        for (String term : terms) {
            List<Posting> p = getPostings(field, term);
            if (p.isEmpty()) return;
            termPostings.add(p);
        }

        // Intersect doc IDs
        Set<Integer> candidateDocs = new java.util.HashSet<>();
        Map<Integer, List<Integer>> firstTermPositions = new HashMap<>();
        for (Posting p : termPostings.getFirst()) {
            if (snap == null || snap.isLive(p.docId())) {
                candidateDocs.add(p.docId());
                firstTermPositions.put(p.docId(), p.positions());
            }
        }

        for (int i = 1; i < termPostings.size(); i++) {
            Set<Integer> nextDocs = new java.util.HashSet<>();
            for (Posting p : termPostings.get(i)) {
                if (candidateDocs.contains(p.docId())) {
                    nextDocs.add(p.docId());
                }
            }
            candidateDocs = nextDocs;
            if (candidateDocs.isEmpty()) return;
        }

        long totalDocs = stats != null ? stats.totalDocs() : docCount();
        double avgdl = stats != null ? stats.avgDocLength(field) : (totalDocs > 0 ? (double) totalFieldLength(field) / totalDocs : 1.0);

        List<Map<Integer, Set<Integer>>> termPosLookups = new ArrayList<>();
        for (List<Posting> postings : termPostings) {
            Map<Integer, Set<Integer>> lookup = new HashMap<>();
            for (Posting p : postings) {
                if (candidateDocs.contains(p.docId())) {
                    lookup.put(p.docId(), new java.util.HashSet<>(p.positions()));
                }
            }
            termPosLookups.add(lookup);
        }

        for (int docId : candidateDocs) {
            List<Integer> initialPositions = firstTermPositions.get(docId);
            if (initialPositions == null) continue;

            int phraseFreq = 0;
            for (int startPos : initialPositions) {
                boolean matches = true;
                for (int termIdx = 1; termIdx < terms.size(); termIdx++) {
                    int expectedPos = startPos + (positions.get(termIdx) - positions.get(0));
                    Set<Integer> posSet = termPosLookups.get(termIdx).get(docId);
                    if (posSet == null || !posSet.contains(expectedPos)) {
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

    private Map<Integer, Double> evaluateBoolean(io.sift.query.BooleanQuery bq, io.sift.rank.BM25Scorer scorer, LiveDocs snap, io.sift.rank.CollectionStats stats) throws IOException {
        List<io.sift.query.BooleanClause> mustClauses = new ArrayList<>();
        List<io.sift.query.BooleanClause> shouldClauses = new ArrayList<>();
        List<io.sift.query.BooleanClause> mustNotClauses = new ArrayList<>();

        for (io.sift.query.BooleanClause clause : bq.clauses()) {
            switch (clause.occur()) {
                case MUST -> mustClauses.add(clause);
                case SHOULD -> shouldClauses.add(clause);
                case MUST_NOT -> mustNotClauses.add(clause);
            }
        }

        Set<Integer> excludedDocs = new java.util.HashSet<>();
        for (io.sift.query.BooleanClause clause : mustNotClauses) {
            excludedDocs.addAll(evaluate(clause.query(), scorer, snap, stats).keySet());
        }

        Map<Integer, Double> resultMap = new HashMap<>();

        if (!mustClauses.isEmpty()) {
            Map<Integer, Double> intersection = null;
            for (io.sift.query.BooleanClause clause : mustClauses) {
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
                for (io.sift.query.BooleanClause clause : shouldClauses) {
                    Map<Integer, Double> shouldRes = evaluate(clause.query(), scorer, snap, stats);
                    for (Map.Entry<Integer, Double> e : shouldRes.entrySet()) {
                        if (resultMap.containsKey(e.getKey())) {
                            resultMap.merge(e.getKey(), e.getValue(), Double::sum);
                        }
                    }
                }
            }
        } else {
            for (io.sift.query.BooleanClause clause : shouldClauses) {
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

    public synchronized List<Posting> getPostings(String field, String term) throws IOException {
        ensureOpen();
        Map<String, TermEntry> termMap = dictionary.get(field);
        if (termMap == null) {
            return Collections.emptyList();
        }
        TermEntry entry = termMap.get(term);
        if (entry == null) {
            return Collections.emptyList();
        }

        postIn.seek(entry.postOffset());
        int df = postIn.readInt();

        int deltaBytesLen = postIn.readInt();
        byte[] deltaBytes = new byte[deltaBytesLen];
        postIn.readBytes(deltaBytes, 0, deltaBytesLen);

        List<Integer> docIds = DeltaCodec.decodeDeltas(new ByteArrayInputStream(deltaBytes));
        List<Posting> postings = new ArrayList<>(df);

        for (int docId : docIds) {
            int tf = postIn.readInt();
            long posOffset = postIn.readLong();

            // Read positions from posIn
            posIn.seek(posOffset);
            int pBytesLen = posIn.readInt();
            byte[] pBytes = new byte[pBytesLen];
            posIn.readBytes(pBytes, 0, pBytesLen);
            List<Integer> positions = DeltaCodec.decodeDeltas(new ByteArrayInputStream(pBytes));

            postings.add(new Posting(docId, tf, positions));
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
        Map<String, TermEntry> termMap = dictionary.get(field);
        if (termMap == null) return 0;
        TermEntry entry = termMap.get(term);
        return entry != null ? entry.docFreq() : 0;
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

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("DiskSegmentReader for " + segmentName + " is closed");
        }
    }

    @Override
    public void close() throws IOException {
        decRef();
    }

    private synchronized void closeInternal() throws IOException {
        if (!closed) {
            closed = true;
            postIn.close();
            posIn.close();
            storeIn.close();
            normIn.close();
        }
    }

    // -------------------------------------------------------------
    // Header/Footer parsing helpers
    // -------------------------------------------------------------

    private SegmentMetadata readAndVerifyInfo() throws IOException {
        Path path = segmentDir.resolve(segmentName + ".info");
        try (IndexInput in = fs.openInput(path)) {
            CodecUtil.checkHeader(in, DiskSegmentWriter.CODEC_INFO, 1, 1);
            CodecUtil.checkFooter(in);
            in.seek(0);
            CodecUtil.checkHeader(in, DiskSegmentWriter.CODEC_INFO, 1, 1);
            String name = in.readString();
            int docCount = in.readInt();
            int deletedCount = in.readInt();
            long minSeqNo = in.readLong();
            long maxSeqNo = in.readLong();
            long creationTime = in.readLong();
            return new SegmentMetadata(name, docCount, deletedCount, minSeqNo, maxSeqNo, creationTime);
        }
    }

    private long[] readDocOffsets(IndexInput in, int docCount) throws IOException {
        in.seek(0);
        CodecUtil.checkHeader(in, DiskSegmentWriter.CODEC_STORE, 1, 1);
        int storedDocCount = in.readInt();
        if (storedDocCount != docCount) {
            throw new CorruptIndexException("Doc count mismatch in .store: expected " + docCount + ", got " + storedDocCount);
        }

        // Seek to table at the end of data before footer
        long tableOffsetPtrPos = in.length() - CodecUtil.FOOTER_LENGTH - (docCount * 8L) - 8L;
        in.seek(tableOffsetPtrPos);
        in.readLong(); // table offset

        long[] offsets = new long[docCount];
        for (int i = 0; i < docCount; i++) {
            offsets[i] = in.readLong();
        }
        return offsets;
    }

    private void readNorms(IndexInput in) throws IOException {
        in.seek(0);
        CodecUtil.checkHeader(in, DiskSegmentWriter.CODEC_NORM, 1, 1);
        int fieldCount = in.readInt();
        for (int f = 0; f < fieldCount; f++) {
            String field = in.readString();
            int count = in.readInt();
            int[] norms = new int[count];
            for (int i = 0; i < count; i++) {
                norms[i] = in.readInt();
            }
            fieldNorms.put(field, norms);
        }
    }

    private void readDictionary(IndexInput in) throws IOException {
        in.seek(0);
        CodecUtil.checkHeader(in, DiskSegmentWriter.CODEC_DICT, 1, 1);
        int fieldCount = in.readInt();
        for (int f = 0; f < fieldCount; f++) {
            String field = in.readString();
            int termCount = in.readInt();
            Map<String, TermEntry> termMap = new HashMap<>(termCount);
            for (int i = 0; i < termCount; i++) {
                String term = in.readString();
                int df = in.readInt();
                long offset = in.readLong();
                termMap.put(term, new TermEntry(df, offset));
            }
            dictionary.put(field, termMap);
        }
    }
}
