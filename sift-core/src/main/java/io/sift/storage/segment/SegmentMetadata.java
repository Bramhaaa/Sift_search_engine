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
    long creationTime
) {
    public SegmentMetadata {
        Objects.requireNonNull(name, "segment name must not be null");
        if (docCount < 0) throw new IllegalArgumentException("docCount must be non-negative: " + docCount);
        if (deletedCount < 0) throw new IllegalArgumentException("deletedCount must be non-negative: " + deletedCount);
    }

    public int liveDocCount() {
        return docCount - deletedCount;
    }
}
