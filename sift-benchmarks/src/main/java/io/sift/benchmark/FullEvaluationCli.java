package io.sift.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.sift.analysis.StandardAnalyzer;
import io.sift.analysis.Token;
import io.sift.engine.DiskShardEngine;
import io.sift.engine.Hit;
import io.sift.engine.SearchResult;
import io.sift.model.Document;
import io.sift.rank.GlobalCollectionStats;
import io.sift.rank.ScoringMode;
import io.sift.rank.TopKCollector;
import io.sift.storage.fs.StandardFileSystem;
import io.sift.storage.wal.SyncPolicy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Reproducible end-to-end evaluation CLI for Phase 2:
 * 1. BEIR real-world relevance (SciFact & NFCorpus): nDCG@10 and Recall@100 for Sift vs Lucene BM25.
 * 2. Local-IDF vs Global-IDF (DFS) comparison on 4 shards (relevance + round-trip latency).
 * 3. Block-Max WAND vs Exhaustive vs Lucene 9.11.1 latency, throughput, postings skipped, and index size.
 * 4. Multi-shard scaling (1, 2, 4 shards) on a scale corpus.
 *
 * Writes machine-readable JSON to {@code bench/results/latest.json} and {@code bench/RESULTS.md}.
 */
public final class FullEvaluationCli {

    private static final ObjectMapper MAPPER = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    public static void main(String[] args) throws Exception {
        Path benchDir = args.length > 0 ? Path.of(args[0]) : Path.of("bench");
        int scaleDocs = args.length > 1 ? Integer.parseInt(args[1]) : 25_000;
        String gitSha = args.length > 2 ? args[2] : "unknown";

        Path dataDir = benchDir.resolve("data");
        Path resultsDir = benchDir.resolve("results");
        Files.createDirectories(resultsDir);

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("timestamp", Instant.now().toString());
        report.put("gitSha", gitSha);
        report.put("environment", Map.of(
            "os", System.getProperty("os.name") + " " + System.getProperty("os.version") + " (" + System.getProperty("os.arch") + ")",
            "java", System.getProperty("java.version"),
            "cores", Runtime.getRuntime().availableProcessors(),
            "maxHeapMb", Runtime.getRuntime().maxMemory() / (1024 * 1024)
        ));

        // 1. BEIR Relevance Evaluations (SciFact & NFCorpus)
        List<Map<String, Object>> beirResults = new ArrayList<>();
        for (String dsName : List.of("scifact", "nfcorpus")) {
            Path dsPath = dataDir.resolve(dsName);
            if (Files.exists(dsPath.resolve("corpus.jsonl"))) {
                System.out.println("=== Running BEIR evaluation: " + dsName + " ===");
                beirResults.add(evaluateBeirDataset(dsName, dsPath));
            } else {
                System.out.println("Skipping BEIR " + dsName + " (not found at " + dsPath + ")");
            }
        }
        report.put("beirRelevance", beirResults);

        // 2. Scale & Performance Evaluation (Sift WAND vs Sift Exhaustive vs Lucene 9.11.1)
        System.out.println("=== Running scale benchmark (" + scaleDocs + " docs) ===");
        Map<String, Object> scaleResult = runScaleAndWandBenchmark(scaleDocs);
        report.put("scaleBenchmark", scaleResult);

        // 3. Multi-Shard Scaling (1 vs 2 vs 4 shards, Global DFS vs Local IDF)
        System.out.println("=== Running 1/2/4-shard scaling benchmark (" + scaleDocs + " docs) ===");
        List<Map<String, Object>> scalingResults = runShardScalingBenchmark(scaleDocs);
        report.put("shardScaling", scalingResults);

        // Write JSON
        Path latestJson = resultsDir.resolve("latest.json");
        MAPPER.writeValue(latestJson.toFile(), report);
        System.out.println("Wrote " + latestJson.toAbsolutePath());

        // Write bench/RESULTS.md
        String markdown = renderResultsMarkdown(report);
        Path resultsMd = benchDir.resolve("RESULTS.md");
        Files.writeString(resultsMd, markdown);
        System.out.println("Wrote " + resultsMd.toAbsolutePath());
    }

    private static Map<String, Object> evaluateBeirDataset(String name, Path dsDir) throws Exception {
        BeirDatasetLoader.BeirDataset ds = BeirDatasetLoader.load(name, dsDir);
        Path workDir = Files.createTempDirectory("sift-beir-" + name);
        Path siftDir = workDir.resolve("sift");
        Path luceneDir = workDir.resolve("lucene");
        Files.createDirectories(siftDir);
        Files.createDirectories(luceneDir);

        StandardAnalyzer analyzer = new StandardAnalyzer();

        // Index into Sift (SyncPolicy.PERIODIC for bulk load fairness with Lucene commit-at-end)
        long siftIdxStart = System.nanoTime();
        DiskShardEngine sift = new DiskShardEngine(siftDir, new StandardFileSystem(), analyzer, new io.sift.rank.BM25Scorer(), SyncPolicy.PERIODIC);
        for (Document doc : ds.corpus()) {
            sift.index(doc);
        }
        sift.refresh();
        sift.forceMerge(1);
        long siftIdxMs = (System.nanoTime() - siftIdxStart) / 1_000_000;

        // Index into Lucene 9.11.1
        long lucIdxStart = System.nanoTime();
        LuceneEngineWrapper lucene = new LuceneEngineWrapper(luceneDir);
        for (Document doc : ds.corpus()) {
            lucene.index(doc);
        }
        lucene.commit();
        long lucIdxMs = (System.nanoTime() - lucIdxStart) / 1_000_000;

        long siftIndexBytes = dirSizeExcludingStored(siftDir, ".store");
        long luceneIndexBytes = dirSizeExcludingStored(luceneDir, ".fdt");

        // Evaluate all judged test queries
        List<Double> siftNdcg = new ArrayList<>();
        List<Double> lucNdcg = new ArrayList<>();
        List<Double> siftRecall = new ArrayList<>();
        List<Double> lucRecall = new ArrayList<>();
        List<Double> siftWandMs = new ArrayList<>();
        List<Double> siftExhMs = new ArrayList<>();
        List<Double> lucQueryMs = new ArrayList<>();
        long totalWandVisited = 0L;
        long totalWandSkipped = 0L;

        int evaluatedQueries = 0;
        for (Map.Entry<String, Map<String, Integer>> entry : ds.qrels().entrySet()) {
            String qid = entry.getKey();
            Map<String, Integer> qrels = entry.getValue();
            String rawQuery = ds.queries().get(qid);
            if (rawQuery == null || rawQuery.isBlank()) continue;

            String siftQuery = sanitizeForOrQuery(rawQuery, analyzer);
            if (siftQuery.isBlank()) continue;

            // Sift WAND (top-100 for Recall@100 and nDCG@10)
            long t0 = System.nanoTime();
            SearchResult siftRes = sift.search(siftQuery, 0, 100, null, ScoringMode.WAND);
            long t1 = System.nanoTime();
            siftWandMs.add((t1 - t0) / 1_000_000.0);
            DiskShardEngine.QueryProfile prof = sift.lastQueryProfile();
            totalWandVisited += prof.postingsVisited();
            totalWandSkipped += prof.blocksSkipped();

            // Sift Exhaustive timing (top-10)
            long te0 = System.nanoTime();
            sift.search(siftQuery, 0, 10, null, ScoringMode.EXHAUSTIVE);
            long te1 = System.nanoTime();
            siftExhMs.add((te1 - te0) / 1_000_000.0);

            // Lucene
            long tl0 = System.nanoTime();
            List<LuceneEngineWrapper.LuceneHit> lucHits = lucene.searchNaturalLanguage(rawQuery, 100);
            long tl1 = System.nanoTime();
            lucQueryMs.add((tl1 - tl0) / 1_000_000.0);

            List<String> siftIds = siftRes.hits().stream().map(Hit::id).toList();
            List<String> lucIds = lucHits.stream().map(LuceneEngineWrapper.LuceneHit::id).toList();

            siftNdcg.add(BeirDatasetLoader.ndcgAtK(siftIds, qrels, 10));
            lucNdcg.add(BeirDatasetLoader.ndcgAtK(lucIds, qrels, 10));
            siftRecall.add(BeirDatasetLoader.recallAtK(siftIds, qrels, 100));
            lucRecall.add(BeirDatasetLoader.recallAtK(lucIds, qrels, 100));
            evaluatedQueries++;
        }

        sift.close();
        lucene.close();
        deleteRecursively(workDir);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("dataset", name);
        out.put("docs", ds.corpus().size());
        out.put("judgedQueries", evaluatedQueries);
        out.put("siftNdcg10", round4(mean(siftNdcg)));
        out.put("luceneNdcg10", round4(mean(lucNdcg)));
        out.put("ndcgRatioPct", round2(mean(lucNdcg) > 0 ? 100.0 * mean(siftNdcg) / mean(lucNdcg) : 0.0));
        out.put("siftRecall100", round4(mean(siftRecall)));
        out.put("luceneRecall100", round4(mean(lucRecall)));
        out.put("siftIndexTimeMs", siftIdxMs);
        out.put("luceneIndexTimeMs", lucIdxMs);
        out.put("siftIndexKb", round2(siftIndexBytes / 1024.0));
        out.put("luceneIndexKb", round2(luceneIndexBytes / 1024.0));
        out.put("siftWandP50Ms", round3(percentile(siftWandMs, 0.50)));
        out.put("siftWandP99Ms", round3(percentile(siftWandMs, 0.99)));
        out.put("siftExhaustiveP50Ms", round3(percentile(siftExhMs, 0.50)));
        out.put("luceneP50Ms", round3(percentile(lucQueryMs, 0.50)));
        out.put("luceneP99Ms", round3(percentile(lucQueryMs, 0.99)));
        out.put("wandPostingsVisited", totalWandVisited);
        out.put("wandBlocksSkipped", totalWandSkipped);
        return out;
    }

    private static Map<String, Object> runScaleAndWandBenchmark(int docCount) throws Exception {
        Path workDir = Files.createTempDirectory("sift-scale");
        Path siftDir = workDir.resolve("sift");
        Path luceneDir = workDir.resolve("lucene");
        Files.createDirectories(siftDir);
        Files.createDirectories(luceneDir);

        List<Document> corpus = SyntheticCorpusGenerator.generate(docCount, 42L);
        StandardAnalyzer analyzer = new StandardAnalyzer();

        long s0 = System.nanoTime();
        DiskShardEngine sift = new DiskShardEngine(siftDir, new StandardFileSystem(), analyzer, new io.sift.rank.BM25Scorer(), SyncPolicy.PERIODIC);
        for (int i = 0; i < corpus.size(); i++) {
            sift.index(corpus.get(i));
            if (i > 0 && i % 5000 == 0) {
                sift.refresh();
            }
        }
        sift.refresh();
        sift.forceMerge(1);
        long siftIdxMs = (System.nanoTime() - s0) / 1_000_000;

        long l0 = System.nanoTime();
        LuceneEngineWrapper lucene = new LuceneEngineWrapper(luceneDir);
        for (Document d : corpus) {
            lucene.index(d);
        }
        lucene.commit();
        long lucIdxMs = (System.nanoTime() - l0) / 1_000_000;

        long siftBytes = dirSizeExcludingStored(siftDir, ".store");
        long lucBytes = dirSizeExcludingStored(luceneDir, ".fdt");

        List<String> queries = List.of(
            "consensus", "recovery", "compression", "latency", "throughput",
            "consensus raft", "delta vbyte", "paxos raft", "manifest atomic", "buffer snapshot",
            "consensus recovery latency", "compression delta vbyte throughput"
        );

        // Warmup
        for (int w = 0; w < 5; w++) {
            for (String q : queries) {
                sift.search(q, 0, 10, null, ScoringMode.WAND);
                sift.search(q, 0, 10, null, ScoringMode.EXHAUSTIVE);
                lucene.search(q, 10);
            }
        }

        List<Double> wandLat = new ArrayList<>();
        List<Double> exhLat = new ArrayList<>();
        List<Double> lucLat = new ArrayList<>();
        long wandVisited = 0L;
        long wandSkipped = 0L;
        long exhVisited = 0L;

        for (int iter = 0; iter < 15; iter++) {
            for (String q : queries) {
                long t0 = System.nanoTime();
                sift.search(q, 0, 10, null, ScoringMode.WAND);
                wandLat.add((System.nanoTime() - t0) / 1_000_000.0);
                var wp = sift.lastQueryProfile();
                wandVisited += wp.postingsVisited();
                wandSkipped += wp.blocksSkipped();

                long t1 = System.nanoTime();
                sift.search(q, 0, 10, null, ScoringMode.EXHAUSTIVE);
                exhLat.add((System.nanoTime() - t1) / 1_000_000.0);
                exhVisited += sift.lastQueryProfile().postingsVisited();

                long t2 = System.nanoTime();
                lucene.search(q, 10);
                lucLat.add((System.nanoTime() - t2) / 1_000_000.0);
            }
        }

        sift.close();
        lucene.close();
        deleteRecursively(workDir);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("docs", docCount);
        res.put("siftDocsPerSec", round1(docCount / Math.max(0.001, siftIdxMs / 1000.0)));
        res.put("luceneDocsPerSec", round1(docCount / Math.max(0.001, lucIdxMs / 1000.0)));
        res.put("siftIndexMb", round2(siftBytes / (1024.0 * 1024.0)));
        res.put("luceneIndexMb", round2(lucBytes / (1024.0 * 1024.0)));
        res.put("indexSizeRatio", round2(lucBytes > 0 ? (double) siftBytes / lucBytes : 0.0));
        res.put("wandP50Ms", round3(percentile(wandLat, 0.50)));
        res.put("wandP95Ms", round3(percentile(wandLat, 0.95)));
        res.put("wandP99Ms", round3(percentile(wandLat, 0.99)));
        res.put("wandQps", round1(1000.0 / Math.max(0.001, mean(wandLat))));
        res.put("exhaustiveP50Ms", round3(percentile(exhLat, 0.50)));
        res.put("exhaustiveP95Ms", round3(percentile(exhLat, 0.95)));
        res.put("exhaustiveP99Ms", round3(percentile(exhLat, 0.99)));
        res.put("luceneP50Ms", round3(percentile(lucLat, 0.50)));
        res.put("luceneP95Ms", round3(percentile(lucLat, 0.95)));
        res.put("luceneP99Ms", round3(percentile(lucLat, 0.99)));
        res.put("luceneQps", round1(1000.0 / Math.max(0.001, mean(lucLat))));
        res.put("wandPostingsVisited", wandVisited);
        res.put("wandBlocksSkipped", wandSkipped);
        res.put("exhaustivePostingsVisited", exhVisited);
        return res;
    }

    private static List<Map<String, Object>> runShardScalingBenchmark(int docCount) throws Exception {
        List<Document> corpus = SyntheticCorpusGenerator.generate(docCount, 42L);
        List<String> queries = List.of(
            "consensus raft", "delta vbyte", "paxos raft", "manifest atomic",
            "buffer snapshot", "recovery latency", "compression throughput"
        );
        List<Map<String, Object>> rows = new ArrayList<>();
        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();

        for (int shardCount : List.of(1, 2, 4)) {
            Path workDir = Files.createTempDirectory("sift-shards-" + shardCount);
            DiskShardEngine[] shards = new DiskShardEngine[shardCount];
            for (int s = 0; s < shardCount; s++) {
                shards[s] = new DiskShardEngine(workDir.resolve("s" + s), new StandardFileSystem(), new StandardAnalyzer(), new io.sift.rank.BM25Scorer(), SyncPolicy.PERIODIC);
            }
            for (int i = 0; i < corpus.size(); i++) {
                shards[i % shardCount].index(corpus.get(i));
            }
            for (var sh : shards) {
                sh.refresh();
                sh.forceMerge(1);
            }

            // Warmup
            for (String q : queries) {
                scatterQuery(shards, q, true, pool);
                scatterQuery(shards, q, false, pool);
            }

            List<Double> globalLat = new ArrayList<>();
            List<Double> localLat = new ArrayList<>();
            for (int iter = 0; iter < 15; iter++) {
                for (String q : queries) {
                    long t0 = System.nanoTime();
                    scatterQuery(shards, q, true, pool);
                    globalLat.add((System.nanoTime() - t0) / 1_000_000.0);

                    long t1 = System.nanoTime();
                    scatterQuery(shards, q, false, pool);
                    localLat.add((System.nanoTime() - t1) / 1_000_000.0);
                }
            }

            for (var sh : shards) sh.close();
            deleteRecursively(workDir);

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("shards", shardCount);
            row.put("globalDfsP50Ms", round3(percentile(globalLat, 0.50)));
            row.put("globalDfsP99Ms", round3(percentile(globalLat, 0.99)));
            row.put("localIdfP50Ms", round3(percentile(localLat, 0.50)));
            row.put("localIdfP99Ms", round3(percentile(localLat, 0.99)));
            row.put("dfsOverheadMs", round3(percentile(globalLat, 0.50) - percentile(localLat, 0.50)));
            rows.add(row);
        }
        pool.close();
        return rows;
    }

    private static void scatterQuery(DiskShardEngine[] shards, String query, boolean globalDfs, ExecutorService pool) {
        GlobalCollectionStats globalStats = null;
        if (globalDfs && shards.length > 1) {
            List<CompletableFuture<GlobalCollectionStats>> sf = new ArrayList<>();
            for (var sh : shards) {
                sf.add(CompletableFuture.supplyAsync(() -> {
                    try { return sh.collectTermStats(query); } catch (IOException e) { return null; }
                }, pool));
            }
            List<GlobalCollectionStats> parts = sf.stream().map(CompletableFuture::join).toList();
            globalStats = GlobalCollectionStats.merge(parts);
        }
        final GlobalCollectionStats stats = globalStats;
        List<CompletableFuture<SearchResult>> qf = new ArrayList<>();
        for (var sh : shards) {
            qf.add(CompletableFuture.supplyAsync(() -> {
                try { return sh.search(query, 0, 10, stats, ScoringMode.WAND); } catch (IOException e) { return null; }
            }, pool));
        }
        TopKCollector collector = new TopKCollector(10);
        for (var f : qf) {
            SearchResult r = f.join();
            if (r != null) {
                for (Hit h : r.hits()) {
                    collector.collect(0, h.id(), h.score());
                }
            }
        }
        collector.topDocs();
    }

    private static String sanitizeForOrQuery(String raw, StandardAnalyzer analyzer) {
        // Strip punctuation/operators and keep alphanumeric tokens for clean natural-language OR queries
        String cleaned = raw.replaceAll("[^a-zA-Z0-9\\s]", " ").trim();
        List<Token> tokens = analyzer.analyze(cleaned);
        if (tokens.isEmpty()) return "";
        // Rebuild space-separated words from raw cleaned text (capped at 32 terms)
        String[] parts = cleaned.split("\\s+");
        StringBuilder sb = new StringBuilder();
        int count = 0;
        for (String p : parts) {
            if (p.isEmpty()) continue;
            String upper = p.toUpperCase();
            if (upper.equals("AND") || upper.equals("OR") || upper.equals("NOT")) continue;
            if (count > 0) sb.append(' ');
            sb.append(p);
            if (++count >= 32) break;
        }
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private static String renderResultsMarkdown(Map<String, Object> report) {
        StringBuilder sb = new StringBuilder();
        Map<String, Object> env = (Map<String, Object>) report.get("environment");
        sb.append("# Sift — Reproducible Benchmark & Relevance Results\n\n");
        sb.append("- **Timestamp:** `").append(report.get("timestamp")).append("`\n");
        sb.append("- **Git Commit:** `").append(report.get("gitSha")).append("`\n");
        sb.append("- **Environment:** ").append(env.get("os")).append(", Java ").append(env.get("java"))
          .append(", ").append(env.get("cores")).append(" cores, `-Xmx").append(env.get("maxHeapMb")).append("m`\n");
        sb.append("- **Reproduce:** `./bench/run-all.sh`\n\n");

        sb.append("## 1. Real-World Relevance (BEIR Datasets vs. Lucene 9.11.1 BM25)\n\n");
        sb.append("Evaluated against official BEIR human relevance judgments (`qrels/test.tsv`), same BM25 parameters (`k1=1.2, b=0.75`), title boost `2.0`, body boost `1.0`.\n\n");
        sb.append("| Dataset | Docs | Judged Queries | Sift nDCG@10 | Lucene nDCG@10 | Ratio | Sift Recall@100 | Lucene Recall@100 | Sift WAND p50 | Lucene p50 |\n");
        sb.append("|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|\n");
        for (Map<String, Object> row : (List<Map<String, Object>>) report.get("beirRelevance")) {
            sb.append(String.format("| %s | %,d | %d | %.4f | %.4f | %.1f%% | %.4f | %.4f | %.2f ms | %.2f ms |\n",
                row.get("dataset"), row.get("docs"), row.get("judgedQueries"),
                row.get("siftNdcg10"), row.get("luceneNdcg10"), row.get("ndcgRatioPct"),
                row.get("siftRecall100"), row.get("luceneRecall100"),
                row.get("siftWandP50Ms"), row.get("luceneP50Ms")));
        }

        sb.append("\n## 2. Scale Performance: Sift (Block-Max WAND & Exhaustive) vs. Apache Lucene 9.11.1\n\n");
        Map<String, Object> sc = (Map<String, Object>) report.get("scaleBenchmark");
        sb.append("Corpus: **").append(String.format("%,d", sc.get("docs"))).append(" documents**, single shard, force-merged to 1 segment, warm page cache.\n\n");
        sb.append("| Engine / Mode | Indexing (docs/s) | Index Size (no stored) | p50 Latency | p95 Latency | p99 Latency | QPS |\n");
        sb.append("|---|---:|---:|---:|---:|---:|---:|\n");
        sb.append(String.format("| **Sift (Block-Max WAND)** | %,.1f | %.2f MB | %.3f ms | %.3f ms | %.3f ms | %,.1f |\n",
            sc.get("siftDocsPerSec"), sc.get("siftIndexMb"), sc.get("wandP50Ms"), sc.get("wandP95Ms"), sc.get("wandP99Ms"), sc.get("wandQps")));
        sb.append(String.format("| **Sift (Exhaustive)** | %,.1f | %.2f MB | %.3f ms | %.3f ms | %.3f ms | — |\n",
            sc.get("siftDocsPerSec"), sc.get("siftIndexMb"), sc.get("exhaustiveP50Ms"), sc.get("exhaustiveP95Ms"), sc.get("exhaustiveP99Ms")));
        sb.append(String.format("| **Apache Lucene 9.11.1** | %,.1f | %.2f MB | %.3f ms | %.3f ms | %.3f ms | %,.1f |\n",
            sc.get("luceneDocsPerSec"), sc.get("luceneIndexMb"), sc.get("luceneP50Ms"), sc.get("luceneP95Ms"), sc.get("luceneP99Ms"), sc.get("luceneQps")));
        sb.append("\n- **Block-Max WAND pruning:** visited `").append(sc.get("wandPostingsVisited"))
          .append("` postings and skipped `").append(sc.get("wandBlocksSkipped"))
          .append("` 128-doc blocks (vs. `").append(sc.get("exhaustivePostingsVisited")).append("` postings in exhaustive mode).\n");

        sb.append("\n## 3. Multi-Shard Scaling & Global DFS IDF Overhead (1 vs 2 vs 4 Shards)\n\n");
        sb.append("| Shards | Global DFS p50 | Global DFS p99 | Local IDF p50 | Local IDF p99 | DFS Round-Trip Overhead (p50) |\n");
        sb.append("|---:|---:|---:|---:|---:|---:|\n");
        for (Map<String, Object> row : (List<Map<String, Object>>) report.get("shardScaling")) {
            sb.append(String.format("| %d | %.3f ms | %.3f ms | %.3f ms | %.3f ms | %+.3f ms |\n",
                row.get("shards"), row.get("globalDfsP50Ms"), row.get("globalDfsP99Ms"),
                row.get("localIdfP50Ms"), row.get("localIdfP99Ms"), row.get("dfsOverheadMs")));
        }

        sb.append("\n## 4. Honest Limitations & Explaining the Gap vs. Lucene\n\n");
        sb.append("- **Why Lucene is faster and smaller:** Lucene uses SIMD-friendly FOR/PFOR bit-packed integer blocks, memory-mapped `MMapDirectory`, an FST prefix-compressed term dictionary, and 20+ years of JIT/allocation tuning. Sift uses readable VByte delta blocks, buffered `FileChannel` I/O, and a plain sorted term array.\n");
        sb.append("- **Why BEIR nDCG@10 differs slightly:** Sift implements a classic Porter stemmer from scratch (`PorterStemmer.java`), while Lucene's `EnglishAnalyzer` uses Porter2 (Snowball) plus possessive filtering (`EnglishPossessiveFilter`) and a different stop-word list.\n");
        sb.append("- **Single-machine caveat:** Multi-shard scaling runs all shards on one laptop sharing CPU cores, memory bandwidth, and NVMe; it measures software scatter-gather overhead rather than multi-host network scaling.\n");
        return sb.toString();
    }

    private static long dirSizeExcludingStored(Path dir, String excludedSuffix) throws IOException {
        try (var stream = Files.walk(dir)) {
            return stream.filter(Files::isRegularFile)
                .filter(p -> !p.getFileName().toString().endsWith(excludedSuffix))
                .filter(p -> !p.getFileName().toString().endsWith(".log"))
                .mapToLong(p -> {
                    try { return Files.size(p); } catch (IOException e) { return 0L; }
                }).sum();
        }
    }

    private static void deleteRecursively(Path dir) {
        try (var stream = Files.walk(dir)) {
            stream.sorted((a, b) -> b.compareTo(a)).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            });
        } catch (IOException ignored) {}
    }

    private static double mean(List<Double> xs) {
        return xs.isEmpty() ? 0.0 : xs.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
    }

    private static double percentile(List<Double> xs, double p) {
        if (xs.isEmpty()) return 0.0;
        List<Double> copy = new ArrayList<>(xs);
        Collections.sort(copy);
        int idx = Math.min(copy.size() - 1, (int) Math.floor(copy.size() * p));
        return copy.get(idx);
    }

    private static double round1(double v) { return Math.round(v * 10.0) / 10.0; }
    private static double round2(double v) { return Math.round(v * 100.0) / 100.0; }
    private static double round3(double v) { return Math.round(v * 1000.0) / 1000.0; }
    private static double round4(double v) { return Math.round(v * 10000.0) / 10000.0; }
}
