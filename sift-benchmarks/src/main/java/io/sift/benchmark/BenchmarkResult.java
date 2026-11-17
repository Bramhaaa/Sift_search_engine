package io.sift.benchmark;

import java.util.List;

public record BenchmarkResult(
    int docCount,
    long siftIndexTimeMs,
    long luceneIndexTimeMs,
    double siftIndexThroughputDocsPerSec,
    double luceneIndexThroughputDocsPerSec,
    long siftIndexSizeBytes,
    long luceneIndexSizeBytes,
    LatencySummary siftLatency,
    LatencySummary luceneLatency,
    double avgTop10Overlap,
    double avgNdcgAt10,
    double avgKendallTau
) {
    public record LatencySummary(
        double p50Ms,
        double p90Ms,
        double p95Ms,
        double p99Ms,
        double maxMs,
        double throughputQps
    ) {}
}
