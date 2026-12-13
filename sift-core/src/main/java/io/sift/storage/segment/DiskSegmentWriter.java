package io.sift.storage.segment;

import io.sift.analysis.Analyzer;
import io.sift.analysis.Token;
import io.sift.model.Document;
import io.sift.model.Field;
import io.sift.model.FieldType;
import io.sift.storage.codec.DeltaCodec;
import io.sift.storage.codec.VByte;
import io.sift.storage.fs.FileSystem;
import io.sift.storage.fs.IndexOutput;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Writes an immutable segment to disk (Format v2) with:
 * - 128-document posting blocks (delta + VByte docIds and VByte term frequencies)
 * - Per-block skip entries storing (lastDocId, blockOffset, maxTf, minDocLen) for skip pointers and Block-Max WAND
 * - Separate lazy positions file (.pos) read only for phrase queries
 * - Sorted term dictionary (.dict) for binary search and ordered scans
 * - External ID table (.ids) for O(1) ID resolution
 * - CRC32 checksums on every file (FR-IDX-2, FR-IDX-3, FR-IDX-5).
 */
public final class DiskSegmentWriter {

    public static final String CODEC_INFO = "SiftSegmentInfo";
    public static final String CODEC_DICT = "SiftTermDictionary";
    public static final String CODEC_POST = "SiftPostings";
    public static final String CODEC_POS = "SiftPositions";
    public static final String CODEC_STORE = "SiftStoredFields";
    public static final String CODEC_NORM = "SiftNorms";
    public static final String CODEC_IDS = "SiftDocIds";
    public static final int VERSION = 2;
    public static final int BLOCK_SIZE = 128;

    private final FileSystem fs;
    private final Path segmentDir;
    private final String segmentName;
    private final Analyzer analyzer;

    public DiskSegmentWriter(FileSystem fs, Path segmentDir, String segmentName, Analyzer analyzer) {
        this.fs = Objects.requireNonNull(fs);
        this.segmentDir = Objects.requireNonNull(segmentDir);
        this.segmentName = Objects.requireNonNull(segmentName);
        this.analyzer = Objects.requireNonNull(analyzer);
    }

    public SegmentMetadata writeSegment(List<Document> documents, long minSeqNo, long maxSeqNo) throws IOException {
        fs.createDirectories(segmentDir);

        int docCount = documents.size();
        long creationTime = System.currentTimeMillis();

        // 1. Analyze documents into field -> sorted term -> postings + norms
        Map<String, Map<String, List<DocPosting>>> fieldIndices = new HashMap<>();
        Map<String, int[]> fieldNorms = new HashMap<>();

        for (int docId = 0; docId < docCount; docId++) {
            Document doc = documents.get(docId);
            for (Field field : doc.fields().values()) {
                String fieldName = field.name();
                fieldIndices.putIfAbsent(fieldName, new TreeMap<>());
                fieldNorms.putIfAbsent(fieldName, new int[docCount]);

                if (field.type() == FieldType.TEXT) {
                    List<Token> tokens = analyzer.analyze(field.value());
                    fieldNorms.get(fieldName)[docId] = tokens.size();

                    Map<String, List<DocPosting>> termMap = fieldIndices.get(fieldName);
                    for (Token token : tokens) {
                        List<DocPosting> postings = termMap.computeIfAbsent(token.text(), k -> new ArrayList<>());
                        DocPosting posting;
                        if (postings.isEmpty() || postings.getLast().docId != docId) {
                            posting = new DocPosting(docId);
                            postings.add(posting);
                        } else {
                            posting = postings.getLast();
                        }
                        posting.positions.add(token.position());
                    }
                } else if (field.type() == FieldType.KEYWORD) {
                    fieldNorms.get(fieldName)[docId] = 1;
                    Map<String, List<DocPosting>> termMap = fieldIndices.get(fieldName);
                    List<DocPosting> postings = termMap.computeIfAbsent(field.value(), k -> new ArrayList<>());
                    DocPosting posting = new DocPosting(docId);
                    posting.positions.add(0);
                    postings.add(posting);
                }
            }
        }

        // 2. Write .store and .ids
        writeStoredFields(documents);
        writeDocIds(documents);

        // 3. Write .norm
        writeNorms(fieldNorms, docCount);

        // 4. Write .post (128-doc blocks + skip table), .pos (lazy positions), and .dict (sorted)
        writePostingsAndDictionary(fieldIndices, fieldNorms);

        // 5. Write .info
        SegmentMetadata metadata = new SegmentMetadata(segmentName, docCount, 0, minSeqNo, maxSeqNo, creationTime, 0L);
        writeInfo(metadata);

        return metadata;
    }

    private void writeInfo(SegmentMetadata metadata) throws IOException {
        Path path = segmentDir.resolve(segmentName + ".info");
        try (IndexOutput out = fs.createOutput(path)) {
            CodecUtil.writeHeader(out, CODEC_INFO, VERSION);
            out.writeString(metadata.name());
            out.writeInt(metadata.docCount());
            out.writeInt(metadata.deletedCount());
            out.writeLong(metadata.minSeqNo());
            out.writeLong(metadata.maxSeqNo());
            out.writeLong(metadata.creationTime());
            CodecUtil.writeFooter(out);
            out.sync();
        }
    }

    private void writeStoredFields(List<Document> documents) throws IOException {
        Path path = segmentDir.resolve(segmentName + ".store");
        try (IndexOutput out = fs.createOutput(path)) {
            CodecUtil.writeHeader(out, CODEC_STORE, VERSION);
            int docCount = documents.size();
            out.writeInt(docCount);

            long tableOffsetPos = out.getFilePointer();
            for (int i = 0; i < docCount; i++) {
                out.writeLong(0L);
            }

            long[] docOffsets = new long[docCount];
            for (int i = 0; i < docCount; i++) {
                docOffsets[i] = out.getFilePointer();
                Document doc = documents.get(i);
                out.writeString(doc.id());
                out.writeString(doc.title());
                out.writeString(doc.body());
            }

            out.writeLong(tableOffsetPos);
            for (long offset : docOffsets) {
                out.writeLong(offset);
            }

            CodecUtil.writeFooter(out);
            out.sync();
        }
    }

    private void writeDocIds(List<Document> documents) throws IOException {
        Path path = segmentDir.resolve(segmentName + ".ids");
        try (IndexOutput out = fs.createOutput(path)) {
            CodecUtil.writeHeader(out, CODEC_IDS, VERSION);
            out.writeInt(documents.size());
            for (Document doc : documents) {
                out.writeString(doc.id());
            }
            CodecUtil.writeFooter(out);
            out.sync();
        }
    }

    private void writeNorms(Map<String, int[]> fieldNorms, int docCount) throws IOException {
        Path path = segmentDir.resolve(segmentName + ".norm");
        try (IndexOutput out = fs.createOutput(path)) {
            CodecUtil.writeHeader(out, CODEC_NORM, VERSION);
            out.writeInt(fieldNorms.size());

            for (Map.Entry<String, int[]> entry : fieldNorms.entrySet()) {
                out.writeString(entry.getKey());
                out.writeInt(docCount);
                for (int len : entry.getValue()) {
                    out.writeInt(len);
                }
            }

            CodecUtil.writeFooter(out);
            out.sync();
        }
    }

    private void writePostingsAndDictionary(
        Map<String, Map<String, List<DocPosting>>> fieldIndices,
        Map<String, int[]> fieldNorms
    ) throws IOException {
        Path postPath = segmentDir.resolve(segmentName + ".post");
        Path posPath = segmentDir.resolve(segmentName + ".pos");
        Path dictPath = segmentDir.resolve(segmentName + ".dict");

        try (IndexOutput postOut = fs.createOutput(postPath);
             IndexOutput posOut = fs.createOutput(posPath);
             IndexOutput dictOut = fs.createOutput(dictPath)) {

            CodecUtil.writeHeader(postOut, CODEC_POST, VERSION);
            CodecUtil.writeHeader(posOut, CODEC_POS, VERSION);
            CodecUtil.writeHeader(dictOut, CODEC_DICT, VERSION);

            dictOut.writeInt(fieldIndices.size());

            for (Map.Entry<String, Map<String, List<DocPosting>>> fieldEntry : fieldIndices.entrySet()) {
                String fieldName = fieldEntry.getKey();
                Map<String, List<DocPosting>> termMap = fieldEntry.getValue();
                int[] norms = fieldNorms.get(fieldName);

                dictOut.writeString(fieldName);
                dictOut.writeInt(termMap.size());

                for (Map.Entry<String, List<DocPosting>> termEntry : termMap.entrySet()) {
                    String term = termEntry.getKey();
                    List<DocPosting> postings = termEntry.getValue();
                    int df = postings.size();
                    long totalTermFreq = 0L;

                    // 1. Encode 128-doc blocks in memory so we know exact block byte offsets for the skip table
                    int numBlocks = (df + BLOCK_SIZE - 1) / BLOCK_SIZE;
                    byte[][] encodedBlocks = new byte[numBlocks][];
                    int[] lastDocIds = new int[numBlocks];
                    int[] maxTfs = new int[numBlocks];
                    int[] minDocLens = new int[numBlocks];

                    for (int b = 0; b < numBlocks; b++) {
                        int start = b * BLOCK_SIZE;
                        int end = Math.min(start + BLOCK_SIZE, df);
                        int count = end - start;

                        ByteArrayOutputStream blockBuf = new ByteArrayOutputStream(count * 3);
                        VByte.writeVInt(blockBuf, count);

                        int prevDoc = 0;
                        int maxTf = 0;
                        int minLen = Integer.MAX_VALUE;

                        // Doc IDs (first is absolute, subsequent are deltas)
                        for (int i = start; i < end; i++) {
                            DocPosting p = postings.get(i);
                            int delta = (i == start) ? p.docId : (p.docId - prevDoc);
                            VByte.writeVInt(blockBuf, delta);
                            prevDoc = p.docId;

                            int tf = p.positions.size();
                            totalTermFreq += tf;
                            if (tf > maxTf) maxTf = tf;
                            int docLen = (norms != null && p.docId < norms.length) ? Math.max(1, norms[p.docId]) : 1;
                            if (docLen < minLen) minLen = docLen;
                        }
                        // Term frequencies (VByte)
                        for (int i = start; i < end; i++) {
                            VByte.writeVInt(blockBuf, postings.get(i).positions.size());
                        }

                        encodedBlocks[b] = blockBuf.toByteArray();
                        lastDocIds[b] = postings.get(end - 1).docId;
                        maxTfs[b] = maxTf;
                        minDocLens[b] = minLen == Integer.MAX_VALUE ? 1 : minLen;
                    }

                    // 2. Write skip table + blocks into .post
                    long postOffset = postOut.getFilePointer();
                    postOut.writeInt(df);
                    postOut.writeInt(numBlocks);

                    // Skip table size: numBlocks * (4 + 8 + 4 + 4) = numBlocks * 20 bytes
                    long blocksStartOffset = postOut.getFilePointer() + (long) numBlocks * 20L;
                    long runningOffset = blocksStartOffset;
                    for (int b = 0; b < numBlocks; b++) {
                        postOut.writeInt(lastDocIds[b]);
                        postOut.writeLong(runningOffset);
                        postOut.writeInt(maxTfs[b]);
                        postOut.writeInt(minDocLens[b]);
                        // Each block is prefixed by its 4-byte length
                        runningOffset += 4L + encodedBlocks[b].length;
                    }
                    for (int b = 0; b < numBlocks; b++) {
                        postOut.writeInt(encodedBlocks[b].length);
                        postOut.writeBytes(encodedBlocks[b]);
                    }

                    // 3. Write lazy positions into .pos
                    long posOffset = posOut.getFilePointer();
                    posOut.writeInt(df);
                    for (DocPosting p : postings) {
                        ByteArrayOutputStream posBuf = new ByteArrayOutputStream();
                        DeltaCodec.encodeDeltas(posBuf, p.positions);
                        byte[] pBytes = posBuf.toByteArray();
                        posOut.writeInt(pBytes.length);
                        posOut.writeBytes(pBytes);
                    }

                    // 4. Write sorted dictionary entry
                    dictOut.writeString(term);
                    dictOut.writeInt(df);
                    dictOut.writeLong(totalTermFreq);
                    dictOut.writeLong(postOffset);
                    dictOut.writeLong(posOffset);
                }
            }

            CodecUtil.writeFooter(postOut);
            CodecUtil.writeFooter(posOut);
            CodecUtil.writeFooter(dictOut);

            postOut.sync();
            posOut.sync();
            dictOut.sync();
        }
    }

    private static class DocPosting {
        final int docId;
        final List<Integer> positions = new ArrayList<>();

        DocPosting(int docId) {
            this.docId = docId;
        }
    }
}
