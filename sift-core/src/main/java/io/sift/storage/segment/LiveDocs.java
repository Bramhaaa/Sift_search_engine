package io.sift.storage.segment;

import io.sift.storage.fs.FileSystem;
import io.sift.storage.fs.IndexInput;
import io.sift.storage.fs.IndexOutput;

import java.io.IOException;
import java.nio.file.Path;
import java.util.BitSet;
import java.util.Objects;

/**
 * Immutable per-segment deletion bitmap persisted as versioned {@code <seg>_del_<gen>.bits} files (FR-ING-5, Section 9.4).
 * Segments remain immutable; deletions are tracked in a separate checksummed file referenced by the manifest.
 */
public final class LiveDocs {

    public static final String CODEC_LIVE_DOCS = "SiftLiveDocs";
    public static final int VERSION = 1;

    private final int docCount;
    private final BitSet deletedBits;
    private final int deletedCount;

    public LiveDocs(int docCount, BitSet deletedBits) {
        if (docCount < 0) {
            throw new IllegalArgumentException("docCount must be non-negative: " + docCount);
        }
        this.docCount = docCount;
        this.deletedBits = deletedBits == null ? new BitSet(docCount) : (BitSet) deletedBits.clone();
        this.deletedCount = this.deletedBits.cardinality();
    }

    public static LiveDocs allLive(int docCount) {
        return new LiveDocs(docCount, new BitSet(docCount));
    }

    public static String fileName(String segmentName, long delGen) {
        return segmentName + "_del_" + delGen + ".bits";
    }

    public boolean isDeleted(int docId) {
        return docId >= 0 && docId < docCount && deletedBits.get(docId);
    }

    public boolean isLive(int docId) {
        return docId >= 0 && docId < docCount && !deletedBits.get(docId);
    }

    public int docCount() {
        return docCount;
    }

    public int deletedCount() {
        return deletedCount;
    }

    public int liveCount() {
        return docCount - deletedCount;
    }

    public BitSet copyDeletedBits() {
        return (BitSet) deletedBits.clone();
    }

    public LiveDocs withDeleted(int docId) {
        if (docId < 0 || docId >= docCount) {
            throw new IndexOutOfBoundsException("docId " + docId + " out of bounds [0, " + docCount + ")");
        }
        if (deletedBits.get(docId)) {
            return this;
        }
        BitSet next = (BitSet) deletedBits.clone();
        next.set(docId);
        return new LiveDocs(docCount, next);
    }

    public static void write(FileSystem fs, Path path, LiveDocs liveDocs) throws IOException {
        Objects.requireNonNull(fs);
        Objects.requireNonNull(path);
        Objects.requireNonNull(liveDocs);

        long[] words = liveDocs.deletedBits.toLongArray();
        try (IndexOutput out = fs.createOutput(path)) {
            CodecUtil.writeHeader(out, CODEC_LIVE_DOCS, VERSION);
            out.writeInt(liveDocs.docCount);
            out.writeInt(liveDocs.deletedCount);
            out.writeInt(words.length);
            for (long w : words) {
                out.writeLong(w);
            }
            CodecUtil.writeFooter(out);
            out.sync();
        }
    }

    public static LiveDocs read(FileSystem fs, Path path) throws IOException {
        Objects.requireNonNull(fs);
        Objects.requireNonNull(path);

        try (IndexInput in = fs.openInput(path)) {
            CodecUtil.checkHeader(in, CODEC_LIVE_DOCS, VERSION, VERSION);
            CodecUtil.checkFooter(in);

            in.seek(0);
            CodecUtil.checkHeader(in, CODEC_LIVE_DOCS, VERSION, VERSION);
            int docCount = in.readInt();
            int expectedDeleted = in.readInt();
            int wordCount = in.readInt();
            long[] words = new long[wordCount];
            for (int i = 0; i < wordCount; i++) {
                words[i] = in.readLong();
            }
            BitSet bits = BitSet.valueOf(words);
            if (bits.cardinality() != expectedDeleted) {
                throw new CorruptIndexException("LiveDocs cardinality mismatch in " + path.getFileName()
                    + ": expected " + expectedDeleted + ", actual " + bits.cardinality());
            }
            return new LiveDocs(docCount, bits);
        }
    }
}
