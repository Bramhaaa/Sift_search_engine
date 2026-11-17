package io.sift.storage.manifest;

import io.sift.storage.segment.SegmentMetadata;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Single source of truth for all live segments and covered sequence numbers (FR-IDX-6, Section 9.5).
 */
public record Manifest(
    long generation,
    long coveredSeqNo,
    List<SegmentMetadata> segments
) {
    public Manifest {
        Objects.requireNonNull(segments, "segments must not be null");
        segments = List.copyOf(segments);
        if (generation < 0) throw new IllegalArgumentException("generation must be non-negative: " + generation);
        if (coveredSeqNo < 0) throw new IllegalArgumentException("coveredSeqNo must be non-negative: " + coveredSeqNo);
    }

    public static Manifest empty() {
        return new Manifest(0L, 0L, List.of());
    }

    public int totalDocCount() {
        return segments.stream().mapToInt(SegmentMetadata::docCount).sum();
    }

    public int totalLiveDocCount() {
        return segments.stream().mapToInt(SegmentMetadata::liveDocCount).sum();
    }
}
