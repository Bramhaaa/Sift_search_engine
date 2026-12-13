# Overview — Sift Distributed Search Engine

- **What it is:** A from-scratch distributed full-text search engine in **Java 21** (Maven multi-module, Spring Boot 3.3.4 for HTTP services) with a **Next.js 15 / TypeScript / Tailwind** interactive playground (`web/`).
- **Hard constraint:** Zero Apache Lucene in the engine path (`sift-core`, `sift-node`, `sift-broker`). Lucene 9.11.1 lives strictly in `sift-benchmarks` as the comparative baseline.
- **Core capabilities:**
  - Immutable Format v2 segments (128-doc delta+VByte blocks, inline skip tables, lazy `.pos` positions, sorted binary-search `.dict`, `.ids` map, persistent versioned `LiveDocs` deletion bitmaps, CRC32 checksums).
  - Generational WAL (`wal_<gen>.log`) with `openAppend`, atomic in-place torn-tail truncation, atomic manifest commits (`manifest_<gen>`), orphan cleanup, and exclusive `write.lock`.
  - BM25 ranking with **Block-Max WAND** pruning (`ScoringMode.AUTO|WAND|EXHAUSTIVE`), shard-wide stats, and default broker **DFS global IDF** (`?stats=global|local`).
  - Murmur3-32 hash partitioning, synchronous primary-backup replication, broker-driven health checks + replica promotion, epoch fencing (`409 EPOCH_FENCED`), per-node circuit breaker, and per-IP rate limiter.
- **Verified numbers (commit `eded194`–`2245b89`):**
  - **154/154 tests passing** (`./mvnw -B test`).
  - **BEIR SciFact nDCG@10:** 0.6260 vs Lucene 0.6328 (**98.9%**); **NFCorpus:** 0.3180 vs 0.3142 (**101.2%**).
  - **25k-doc scale:** Sift WAND p50 **1.48 ms** / p99 **8.93 ms** (40% lower p99 than Exhaustive), index size **10.74 MB** (**1.41×** Lucene).
  - **Durability:** 0 lost writes across 87 structural + 4,076 byte-level crash points, 200 randomized power-loss trials, and 50 RF=2 primary-kill failover trials.
