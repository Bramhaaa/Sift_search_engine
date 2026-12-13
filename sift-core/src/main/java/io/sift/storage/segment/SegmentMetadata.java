package io.sift.storage.segment;

import java.util.Objects;

/**
 * Metadata descriptor for an immutable on-disk segment.
 */
public record SegmentMetadata(
    String name,
    int docCount,
    int deletedCount,
    long minSeqNo,
    long maxSeqNo,
    long creationTime,
    long delGen
) {
    public SegmentMetadata {
        Objects.requireNonNull(name, "segment name must not be null");
        if (docCount < 0) throw new IllegalArgumentException("docCount must be non-negative: " + docCount);
        if (deletedCount < 0) throw new IllegalArgumentException("deletedCount must be non-negative: " + deletedCount);
        if (delGen < 0) throw new IllegalArgumentException("delGen must be non-negative: " + delGen);
    }

    public SegmentMetadata(String name, int docCount, int deletedCount, long minSeqNo, long maxSeqNo, long creationTime) {
        this(name, docCount, deletedCount, minSeqNo, maxSeqNo, creationTime, 0L);
    }

    public SegmentMetadata withDeletions(int newDeletedCount, long newDelGen) {
        return new SegmentMetadata(name, docCount, newDeletedCount, minSeqNo, maxSeqNo, creationTime, newDelGen);
    }

    public int liveDocCount() {
        return docCount - deletedCount;
    }
}
