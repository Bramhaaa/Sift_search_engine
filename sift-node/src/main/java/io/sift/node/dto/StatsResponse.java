package io.sift.node.dto;

import java.util.List;

public record StatsResponse(
    int totalDocuments,
    int liveDocuments,
    int segmentCount,
    long coveredSeqNo,
    List<SegmentStat> segments
) {
    public record SegmentStat(String name, int docCount, int deletedCount, long minSeqNo, long maxSeqNo) {}
}
