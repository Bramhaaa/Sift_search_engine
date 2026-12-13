# Sift — Resume Bullets & Portfolio Blurb

*Every number below is directly measured and reproducible from committed scripts (`./mvnw -B test` and `./bench/run-all.sh` at commit `eded194`).*

## Resume Bullets

- **Built Sift, a distributed full-text search engine from scratch in Java 21** (immutable Format v2 segments with 128-doc delta+VByte blocks, skip pointers, lazy positions, persistent deletion bitmaps, generational WAL, and atomic manifest commits; zero Lucene in the engine path).
- **Implemented Block-Max WAND pruning and DFS global-IDF scatter-gather**, cutting p99 query latency by **40%** (14.88 ms → 8.93 ms on 25k docs) and matching single-shard BM25 within `1e-9` across skewed shards (`+0.08 ms` DFS overhead on 4 shards); verified via **2,000-query** differential tests.
- **Evaluated against Apache Lucene 9.11.1 on official BEIR benchmarks**, achieving **98.9% of Lucene's nDCG@10 on SciFact** (0.6260 vs. 0.6328 across 300 judged queries), **101.2% on NFCorpus** (0.3180 vs. 0.3142), and **1.41× Lucene's on-disk index size** (10.74 MB vs. 7.64 MB).
- **Verified crash consistency and replication durability with fault injection**, achieving **0 acknowledged writes lost** across **87 structural + 4,076 byte-level filesystem crash points**, **200 randomized power-loss trials**, and **50 synchronous RF=2 primary-kill failover trials** with epoch fencing (`409 EPOCH_FENCED`).
- **Shipped a zero-setup Next.js 15 / TypeScript playground** with live BM25 score explanations, shard topology visualization, chaos fault injection (kill/promote/WAL-replay restart), and automatic Replay Mode fallback, containerized with Docker Compose and Caddy TLS.

## Portfolio Blurb (2 Sentences)

Sift is a from-scratch distributed full-text search engine in Java 21 combining an immutable-segment storage engine (WAL, 128-doc skip blocks, Block-Max WAND, persistent deletion bitmaps) with DFS global-IDF scatter-gather and epoch-fenced primary-backup replication. Benchmarked reproducibly against Apache Lucene 9 on BEIR SciFact and NFCorpus (98.9%–101.2% nDCG@10 parity) and hardened with 4,000+ fault-injection crash points, it ships with an interactive Next.js 15 chaos and explain playground.
