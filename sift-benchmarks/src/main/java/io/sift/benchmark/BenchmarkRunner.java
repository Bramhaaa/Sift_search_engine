package io.sift.benchmark;

import io.sift.engine.DiskShardEngine;
import io.sift.engine.Hit;
import io.sift.engine.SearchResult;
import io.sift.model.Document;
import io.sift.storage.fs.StandardFileSystem;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Executes comparative performance benchmarks and relevance evaluation between Sift and Lucene.
 */
public final class BenchmarkRunner {

    private final Path workDir;
    private final int docCount;

    public BenchmarkRunner(Path workDir, int docCount) {
        this.workDir = workDir;
        this.docCount = docCount;
    }

    public BenchmarkResult runBenchmark() throws Exception {
        Path siftDir = workDir.resolve("sift-data");
        Path luceneDir = workDir.resolve("lucene-data");

        Files.createDirectories(siftDir);
        Files.createDirectories(luceneDir);

        System.out.printf("Generating synthetic corpus of %,d documents...%n", docCount);
        List<Document> corpus = SyntheticCorpusGenerator.generate(docCount, 42L);

        // -------------------------------------------------------------
        // 1. Indexing Benchmark
        // -------------------------------------------------------------
        System.out.println("Indexing into Sift Engine...");
        long siftIndexStart = System.nanoTime();
        DiskShardEngine siftEngine = new DiskShardEngine(siftDir, new StandardFileSystem());
        for (Document doc : corpus) {
            siftEngine.index(doc);
        }
        siftEngine.refresh();
        long siftIndexTimeMs = (System.nanoTime() - siftIndexStart) / 1_000_000;
        double siftDocsPerSec = (double) docCount / (siftIndexTimeMs / 1000.0);

        System.out.println("Indexing into Lucene Engine...");
        long luceneIndexStart = System.nanoTime();
        LuceneEngineWrapper luceneEngine = new LuceneEngineWrapper(luceneDir);
        for (Document doc : corpus) {
            luceneEngine.index(doc);
        }
        luceneEngine.commit();
        long luceneIndexTimeMs = (System.nanoTime() - luceneIndexStart) / 1_000_000;
        double luceneDocsPerSec = (double) docCount / (luceneIndexTimeMs / 1000.0);

        long siftSizeBytes = calculateDirectorySize(siftDir);
        long luceneSizeBytes = calculateDirectorySize(luceneDir);

        // -------------------------------------------------------------
        // 2. Query Benchmark Suite
        // -------------------------------------------------------------
        List<String> querySuite = List.of(
            "consensus",
            "recovery",
            "compression",
            "latency",
            "throughput",
            "consensus AND raft",
            "delta OR vbyte",
            "paxos OR raft",
            "manifest AND atomic",
            "buffer AND snapshot"
        );

        // Warm up runs
        for (int w = 0; w < 5; w++) {
            for (String q : querySuite) {
                siftEngine.search(q, 0, 10);
                luceneEngine.search(q, 10);
            }
        }

        List<Double> siftLatencies = new ArrayList<>();
        List<Double> luceneLatencies = new ArrayList<>();
        List<Double> top10Overlaps = new ArrayList<>();
        List<Double> ndcgScores = new ArrayList<>();
        List<Double> kendallTauScores = new ArrayList<>();

        int iterations = 20; // 20 iterations * 10 queries = 200 query evaluations
        for (int iter = 0; iter < iterations; iter++) {
            for (String q : querySuite) {
                long t0 = System.nanoTime();
                SearchResult siftRes = siftEngine.search(q, 0, 10);
                long t1 = System.nanoTime();
                siftLatencies.add((t1 - t0) / 1_000_000.0);

                long t2 = System.nanoTime();
                List<LuceneEngineWrapper.LuceneHit> luceneHits = luceneEngine.search(q, 10);
                long t3 = System.nanoTime();
                luceneLatencies.add((t3 - t2) / 1_000_000.0);

                List<String> siftIds = siftRes.hits().stream().map(Hit::id).toList();
                List<String> luceneIds = luceneHits.stream().map(LuceneEngineWrapper.LuceneHit::id).toList();

                top10Overlaps.add(RelevanceEvaluator.topKOverlap(siftIds, luceneIds, 10));
                ndcgScores.add(RelevanceEvaluator.ndcgAtK(siftIds, luceneIds, 10));
                kendallTauScores.add(RelevanceEvaluator.kendallTau(siftIds, luceneIds));
            }
        }

        // Clean up
        siftEngine.close();
        luceneEngine.close();

        BenchmarkResult.LatencySummary siftSummary = computeLatencySummary(siftLatencies);
        BenchmarkResult.LatencySummary luceneSummary = computeLatencySummary(luceneLatencies);

        double avgOverlap = top10Overlaps.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
        double avgNdcg = ndcgScores.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
        double avgTau = kendallTauScores.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);

        return new BenchmarkResult(
            docCount,
            siftIndexTimeMs,
            luceneIndexTimeMs,
            siftDocsPerSec,
            luceneDocsPerSec,
            siftSizeBytes,
            luceneSizeBytes,
            siftSummary,
            luceneSummary,
            avgOverlap,
            avgNdcg,
            avgTau
        );
    }

    private BenchmarkResult.LatencySummary computeLatencySummary(List<Double> latencies) {
        Collections.sort(latencies);
        int n = latencies.size();
        double p50 = latencies.get((int) (n * 0.50));
        double p90 = latencies.get((int) (n * 0.90));
        double p95 = latencies.get((int) (n * 0.95));
        double p99 = latencies.get((int) (n * 0.99));
        double max = latencies.getLast();
        double avg = latencies.stream().mapToDouble(Double::doubleValue).average().orElse(1.0);
        double qps = 1000.0 / avg;

        return new BenchmarkResult.LatencySummary(p50, p90, p95, p99, max, qps);
    }

    private long calculateDirectorySize(Path dir) throws IOException {
        try (var stream = Files.walk(dir)) {
            return stream.filter(Files::isRegularFile)
                .mapToLong(p -> {
                    try {
                        return Files.size(p);
                    } catch (IOException e) {
                        return 0L;
                    }
                })
                .sum();
        }
    }
}
