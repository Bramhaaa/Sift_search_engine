package io.sift.benchmark;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Command-line entrypoint for running Sift vs Lucene benchmarks.
 */
public final class BenchmarkCli {

    public static void main(String[] args) throws Exception {
        int docCount = 2000;
        if (args.length > 0) {
            docCount = Integer.parseInt(args[0]);
        }

        Path tempDir = Files.createTempDirectory("sift-benchmark-");
        try {
            BenchmarkRunner runner = new BenchmarkRunner(tempDir, docCount);
            BenchmarkResult res = runner.runBenchmark();
            String report = formatReport(res);
            System.out.println(report);

            Path reportPath = Path.of("BENCHMARK_REPORT.md");
            Files.writeString(reportPath, report);
            System.out.println("Benchmark report written to " + reportPath.toAbsolutePath());
        } finally {
            // Delete temp dir
            try (var stream = Files.walk(tempDir)) {
                stream.sorted((a, b) -> b.compareTo(a)).forEach(p -> {
                    try { Files.deleteIfExists(p); } catch (Exception ignored) {}
                });
            }
        }
    }

    public static String formatReport(BenchmarkResult res) {
        StringBuilder sb = new StringBuilder();
        sb.append("# Sift vs Apache Lucene 9 Benchmark Report\n\n");
        sb.append(String.format("Corpus Size: %,d synthetic technical documents\n\n", res.docCount()));

        sb.append("## 1. Ingestion & Storage Footprint\n\n");
        sb.append("| Metric | Sift Engine | Apache Lucene 9 | Comparison |\n");
        sb.append("|---|---|---|---|\n");
        sb.append(String.format("| **Indexing Time** | %,d ms | %,d ms | %.2fx |\n",
            res.siftIndexTimeMs(), res.luceneIndexTimeMs(), (double) res.siftIndexTimeMs() / Math.max(1, res.luceneIndexTimeMs())));
        sb.append(String.format("| **Throughput** | %,.1f docs/sec | %,.1f docs/sec | %.2fx |\n",
            res.siftIndexThroughputDocsPerSec(), res.luceneIndexThroughputDocsPerSec(), res.siftIndexThroughputDocsPerSec() / Math.max(1.0, res.luceneIndexThroughputDocsPerSec())));
        sb.append(String.format("| **Index Size** | %,.2f KB | %,.2f KB | %.2fx |\n\n",
            res.siftIndexSizeBytes() / 1024.0, res.luceneIndexSizeBytes() / 1024.0, (double) res.siftIndexSizeBytes() / Math.max(1, res.luceneIndexSizeBytes())));

        sb.append("## 2. Query Latency Distribution\n\n");
        sb.append("| Percentile | Sift Engine | Apache Lucene 9 |\n");
        sb.append("|---|---|---|\n");
        sb.append(String.format("| **p50 (Median)** | %.3f ms | %.3f ms |\n", res.siftLatency().p50Ms(), res.luceneLatency().p50Ms()));
        sb.append(String.format("| **p90** | %.3f ms | %.3f ms |\n", res.siftLatency().p90Ms(), res.luceneLatency().p90Ms()));
        sb.append(String.format("| **p95** | %.3f ms | %.3f ms |\n", res.siftLatency().p95Ms(), res.luceneLatency().p95Ms()));
        sb.append(String.format("| **p99** | %.3f ms | %.3f ms |\n", res.siftLatency().p99Ms(), res.luceneLatency().p99Ms()));
        sb.append(String.format("| **Max** | %.3f ms | %.3f ms |\n", res.siftLatency().maxMs(), res.luceneLatency().maxMs()));
        sb.append(String.format("| **Query Throughput** | %,.1f QPS | %,.1f QPS |\n\n", res.siftLatency().throughputQps(), res.luceneLatency().throughputQps()));

        sb.append("## 3. Information Retrieval Relevance Metrics\n\n");
        sb.append("| Metric | Score | Target / Interpretation |\n");
        sb.append("|---|---|---|\n");
        sb.append(String.format("| **Avg Top-10 Overlap** | %.2f%% | Target >= 80%% (Measures result set agreement) |\n", res.avgTop10Overlap() * 100));
        sb.append(String.format("| **Avg nDCG@10** | %.4f | Target >= 0.85 (Evaluates ranking quality relative to Lucene ground-truth) |\n", res.avgNdcgAt10()));
        sb.append(String.format("| **Kendall's Tau** | %.4f | Measures pairwise rank order correlation (scale -1.0 to +1.0) |\n\n", res.avgKendallTau()));

        return sb.toString();
    }
}
