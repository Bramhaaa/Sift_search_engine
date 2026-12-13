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
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Writes an immutable segment to disk using delta and variable-byte compression (FR-IDX-2, FR-IDX-3).
 * Checksums are calculated on every byte and verified in footers (FR-IDX-5).
 */
public final class DiskSegmentWriter {

    public static final String CODEC_INFO = "SiftSegmentInfo";
    public static final String CODEC_DICT = "SiftTermDictionary";
    public static final String CODEC_POST = "SiftPostings";
    public static final String CODEC_POS = "SiftPositions";
    public static final String CODEC_STORE = "SiftStoredFields";
    public static final String CODEC_NORM = "SiftNorms";
    public static final String CODEC_IDS = "SiftDocIds";
    public static final int VERSION = 1;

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

        // 1. Process documents into in-memory structures:
        // fieldName -> sorted terms -> docId -> positions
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

        // 2. Write .store (Stored Fields) and .ids (External ID map)
        writeStoredFields(documents);
        writeDocIds(documents);

        // 3. Write .norm (Field Norms)
        writeNorms(fieldNorms, docCount);

        // 4. Write .pos and .post and .dict
        writePostingsAndDictionary(fieldIndices);

        // 5. Write .info (Segment Metadata)
        SegmentMetadata metadata = new SegmentMetadata(segmentName, docCount, 0, minSeqNo, maxSeqNo, creationTime);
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

            // Document offset table
            long tableOffsetPos = out.getFilePointer();
            // Allocate space for offset table: docCount * 8 bytes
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

            // Write actual document offsets by seeking or writing offset table at end
            // Storing offsets at footer position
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

    private void writePostingsAndDictionary(Map<String, Map<String, List<DocPosting>>> fieldIndices) throws IOException {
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

                dictOut.writeString(fieldName);
                dictOut.writeInt(termMap.size());

                for (Map.Entry<String, List<DocPosting>> termEntry : termMap.entrySet()) {
                    String term = termEntry.getKey();
                    List<DocPosting> postings = termEntry.getValue();

                    long postOffset = postOut.getFilePointer();

                    // Write postings for this term
                    // 1. Doc count (DF)
                    int df = postings.size();
                    postOut.writeInt(df);

                    // 2. Doc IDs (delta-encoded)
                    List<Integer> docIds = new ArrayList<>(df);
                    for (DocPosting p : postings) {
                        docIds.add(p.docId);
                    }
                    ByteArrayOutputStream deltaBuf = new ByteArrayOutputStream();
                    DeltaCodec.encodeDeltas(deltaBuf, docIds);
                    byte[] deltaBytes = deltaBuf.toByteArray();
                    postOut.writeInt(deltaBytes.length);
                    postOut.writeBytes(deltaBytes);

                    // 3. Frequencies & Pos offsets
                    for (DocPosting p : postings) {
                        postOut.writeInt(p.positions.size());
                        long posOffset = posOut.getFilePointer();
                        postOut.writeLong(posOffset);

                        // Write positions in posOut (delta encoded)
                        ByteArrayOutputStream posBuf = new ByteArrayOutputStream();
                        DeltaCodec.encodeDeltas(posBuf, p.positions);
                        byte[] pBytes = posBuf.toByteArray();
                        posOut.writeInt(pBytes.length);
                        posOut.writeBytes(pBytes);
                    }

                    // Write dictionary entry
                    dictOut.writeString(term);
                    dictOut.writeInt(df);
                    dictOut.writeLong(postOffset);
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
