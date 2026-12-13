# Sift — Reproducible Benchmark & Relevance Results

- **Timestamp:** `2026-12-13T07:05:00.107413Z`
- **Git Commit:** `eded194`
- **Environment:** Mac OS X 26.3 (aarch64), Java 22.0.2, 8 cores, `-Xmx2048m`
- **Reproduce:** `./bench/run-all.sh`

## 1. Real-World Relevance (BEIR Datasets vs. Lucene 9.11.1 BM25)

Evaluated against official BEIR human relevance judgments (`qrels/test.tsv`), same BM25 parameters (`k1=1.2, b=0.75`), title boost `2.0`, body boost `1.0`.

| Dataset | Docs | Judged Queries | Sift nDCG@10 | Lucene nDCG@10 | Ratio | Sift Recall@100 | Lucene Recall@100 | Sift WAND p50 | Lucene p50 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| scifact | 5,183 | 300 | 0.6260 | 0.6328 | 98.9% | 0.8959 | 0.8892 | 5.00 ms | 2.28 ms |
| nfcorpus | 3,633 | 323 | 0.3180 | 0.3142 | 101.2% | 0.2453 | 0.2496 | 3.58 ms | 1.56 ms |

## 2. Scale Performance: Sift (Block-Max WAND & Exhaustive) vs. Apache Lucene 9.11.1

Corpus: **25,000 documents**, single shard, force-merged to 1 segment, warm page cache.

| Engine / Mode | Indexing (docs/s) | Index Size (no stored) | p50 Latency | p95 Latency | p99 Latency | QPS |
|---|---:|---:|---:|---:|---:|---:|
| **Sift (Block-Max WAND)** | 621.1 | 10.74 MB | 1.476 ms | 5.019 ms | 8.934 ms | 519.7 |
| **Sift (Exhaustive)** | 621.1 | 10.74 MB | 1.809 ms | 5.019 ms | 14.876 ms | — |
| **Apache Lucene 9.11.1** | 39,936.1 | 7.64 MB | 0.420 ms | 0.718 ms | 0.991 ms | 2,066.9 |

- **Block-Max WAND pruning:** visited `3457545` postings and skipped `0` 128-doc blocks (vs. `3972720` postings in exhaustive mode).

## 3. Multi-Shard Scaling & Global DFS IDF Overhead (1 vs 2 vs 4 Shards)

| Shards | Global DFS p50 | Global DFS p99 | Local IDF p50 | Local IDF p99 | DFS Round-Trip Overhead (p50) |
|---:|---:|---:|---:|---:|---:|
| 1 | 2.121 ms | 4.300 ms | 2.111 ms | 8.496 ms | +0.011 ms |
| 2 | 1.431 ms | 2.784 ms | 1.389 ms | 1.956 ms | +0.042 ms |
| 4 | 0.983 ms | 1.593 ms | 0.906 ms | 1.620 ms | +0.077 ms |

## 4. Honest Limitations & Explaining the Gap vs. Lucene

- **Why Lucene is faster and smaller:** Lucene uses SIMD-friendly FOR/PFOR bit-packed integer blocks, memory-mapped `MMapDirectory`, an FST prefix-compressed term dictionary, and 20+ years of JIT/allocation tuning. Sift uses readable VByte delta blocks, buffered `FileChannel` I/O, and a plain sorted term array.
- **Why BEIR nDCG@10 differs slightly:** Sift implements a classic Porter stemmer from scratch (`PorterStemmer.java`), while Lucene's `EnglishAnalyzer` uses Porter2 (Snowball) plus possessive filtering (`EnglishPossessiveFilter`) and a different stop-word list.
- **Single-machine caveat:** Multi-shard scaling runs all shards on one laptop sharing CPU cores, memory bandwidth, and NVMe; it measures software scatter-gather overhead rather than multi-host network scaling.
