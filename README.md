# Sift — Distributed Full-Text Search Engine

Sift is a from-scratch **distributed full-text search engine in Java 21** (zero Lucene in the engine path). It indexes JSON documents into immutable on-disk inverted-index segments (Format v2: 128-doc delta+VByte blocks, skip pointers, lazy positions, persistent deletion bitmaps), scores top-K queries with **BM25 + Block-Max WAND** and **DFS global IDF**, and replicates writes synchronously across sharded nodes with epoch fencing.

Every claim below is backed by a committed test or reproducible benchmark (`./bench/run-all.sh`) against **Apache Lucene 9.11.1**.

```mermaid
flowchart LR
  UI["Next.js 15 Playground (web/)"] --> B["sift-broker (:8080)\nDFS Global IDF · Scatter-Gather · Circuit Breaker"]
  B -- "Murmur3(id) % N + Epoch" --> S0P["Shard 0 Primary (:8081)"]
  B -. "Sync ReplicationBatch" .-> S0R["Shard 0 Replica (:8082)"]
  B -- "Murmur3(id) % N + Epoch" --> S1P["Shard 1 Primary (:8083)"]
  B -. "Sync ReplicationBatch" .-> S1R["Shard 1 Replica (:8084)"]
  S0P --> E["sift-core (DiskShardEngine)\nWAL · Immutable Segments v2 · LiveDocs · Manifest"]
```

## Measured Results (Reproducible via `./bench/run-all.sh`)

*Hardware: Apple M2 (8 cores, 16 GB RAM), Java 22.0.2 (`--release 21`), commit `eded194`. Full tables & charts in [bench/RESULTS.md](bench/RESULTS.md).*

| Benchmark | Sift | Apache Lucene 9.11.1 | Notes |
|---|---:|---:|---|
| **BEIR SciFact nDCG@10** (5,183 docs, 300 judged queries) | **0.6260** | 0.6328 | **98.9%** of Lucene; Recall@100: 0.8959 vs 0.8892 |
| **BEIR NFCorpus nDCG@10** (3,633 docs, 323 judged queries) | **0.3180** | 0.3142 | **101.2%** of Lucene; p50: 3.58 ms vs 1.56 ms |
| **25k-doc p50 / p99 Latency** (Block-Max WAND, warm) | **1.48 / 8.93 ms** | 0.42 / 0.99 ms | WAND cuts p99 by **40%** vs Exhaustive (14.88 ms) |
| **25k-doc Index Size** (excluding stored fields) | **10.74 MB** | 7.64 MB | **1.41×** Lucene (VByte vs FOR/PFOR bit-packing) |
| **Multi-Shard Scaling** (25k docs, 1 → 4 shards, Global DFS) | **2.12 → 0.98 ms** | — | DFS global-IDF overhead: **+0.08 ms** p50 on 4 shards |

## Reliability & Verification Numbers

- **Crash consistency (`FaultInjectionCrashTest`):** **0 acknowledged writes lost** across **87 structural filesystem fault points** (every create, append, sync, truncate, atomic rename, directory fsync, and delete) + **200 randomized mid-write power-loss trials** in CI (and **4,076 byte-level fault points** verified in full sweep; 5,000 nightly).
- **Differential correctness (`WandDifferentialTest`, `GlobalIdfDifferentialTest`):** **2,000/2,000** randomized Zipfian queries match Block-Max WAND identically to exhaustive scoring (within `1e-9`); **200/200** queries across 3 skewed shards with DFS global IDF match single-shard ranking identically.
- **Replication failover (`ReplicationAndFailoverIntegrationTest`):** **0 acknowledged writes lost** across **50 primary-kill trials** (RF=2); stale primaries fenced with `409 EPOCH_FENCED`.
- **Total automated suite:** **154 tests, 0 failures** (`./mvnw -B test`).

## Quickstart

```bash
# 1. Run the full test suite (unit, differential, replication, crash injection)
./mvnw -B test

# 2. Launch 4 shard nodes + broker + Caddy locally via Docker Compose
docker compose up -d --build
./deploy/seed.sh http://localhost:8080
./deploy/smoke.sh http://localhost:8080

# 3. Launch the Next.js 15 playground (auto-switches to Replay Mode if backend is offline)
cd web && npm install && npm run dev
# Open http://localhost:3000

# 4. Reproduce all BEIR + Lucene benchmarks and charts
./bench/run-all.sh
```

## Documentation

- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) — Modules, on-disk Format v2 byte layout, WAL, manifest, WAND, scatter-gather, replication
- [docs/GUARANTEES.md](docs/GUARANTEES.md) — Explicit guarantees & non-goals (no Raft/Paxos honesty)
- [docs/INVARIANTS.md](docs/INVARIANTS.md) — Every system invariant mapped to its enforcing test
- [docs/AUDIT.md](docs/AUDIT.md) — Phase 0 baseline audit & reproduced durability bugs fixed in Phase 1
- [docs/INTERVIEW_NOTES.md](docs/INTERVIEW_NOTES.md) — Deep-dive Q&A per subsystem
- [docs/DEMO.md](docs/DEMO.md) — 75-second interactive playground walkthrough
- [docs/adr/](docs/adr/) — Architecture Decision Records
- [bench/RESULTS.md](bench/RESULTS.md) — Full benchmark methodology, tables, and honest Lucene gap analysis
