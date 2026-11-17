package io.sift.storage.merge;

import io.sift.storage.segment.SegmentMetadata;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Tiered segment merge policy (FR-IDX-7).
 * Identifies groups of similar-sized segments to merge together,
 * bounding write amplification and keeping segment count low.
 */
public final class TieredMergePolicy {

    public static final int DEFAULT_MAX_MERGE_AT_ONCE = 4;
    public static final int DEFAULT_SEGMENTS_PER_TIER = 4;

    private final int maxMergeAtOnce;
    private final int segmentsPerTier;

    public TieredMergePolicy() {
        this(DEFAULT_MAX_MERGE_AT_ONCE, DEFAULT_SEGMENTS_PER_TIER);
    }

    public TieredMergePolicy(int maxMergeAtOnce, int segmentsPerTier) {
        if (maxMergeAtOnce < 2) throw new IllegalArgumentException("maxMergeAtOnce must be >= 2");
        if (segmentsPerTier < 2) throw new IllegalArgumentException("segmentsPerTier must be >= 2");
        this.maxMergeAtOnce = maxMergeAtOnce;
        this.segmentsPerTier = segmentsPerTier;
    }

    /**
     * Finds candidates to merge from the current list of live segments.
     */
    public List<List<SegmentMetadata>> selectMerges(List<SegmentMetadata> segments) {
        if (segments.size() < segmentsPerTier) {
            return List.of();
        }

        // Sort by docCount ascending
        List<SegmentMetadata> sorted = new ArrayList<>(segments);
        sorted.sort(Comparator.comparingInt(SegmentMetadata::docCount));

        List<List<SegmentMetadata>> mergeGroups = new ArrayList<>();
        List<SegmentMetadata> currentGroup = new ArrayList<>();

        for (SegmentMetadata seg : sorted) {
            if (currentGroup.isEmpty()) {
                currentGroup.add(seg);
            } else {
                SegmentMetadata first = currentGroup.getFirst();
                // If segment is within 4x size of the first segment in group, include in tier
                if (seg.docCount() <= Math.max(10, first.docCount() * 4)) {
                    currentGroup.add(seg);
                    if (currentGroup.size() >= maxMergeAtOnce) {
                        mergeGroups.add(new ArrayList<>(currentGroup));
                        currentGroup.clear();
                    }
                } else {
                    if (currentGroup.size() >= 2) {
                        mergeGroups.add(new ArrayList<>(currentGroup));
                    }
                    currentGroup.clear();
                    currentGroup.add(seg);
                }
            }
        }

        if (currentGroup.size() >= 2) {
            mergeGroups.add(currentGroup);
        }

        return mergeGroups;
    }

    /**
     * Force merge to reduce down to target segment count (FR-IDX-10).
     */
    public List<List<SegmentMetadata>> selectForceMerge(List<SegmentMetadata> segments, int maxNumSegments) {
        if (segments.size() <= maxNumSegments) {
            return List.of();
        }

        List<SegmentMetadata> sorted = new ArrayList<>(segments);
        sorted.sort(Comparator.comparingInt(SegmentMetadata::docCount));

        int toMergeCount = segments.size() - maxNumSegments + 1;
        int count = Math.min(toMergeCount, maxMergeAtOnce);
        return List.of(sorted.subList(0, count));
    }
}
