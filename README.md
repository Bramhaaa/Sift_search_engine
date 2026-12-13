# Sift — Distributed Full-Text Search Engine

[![Live Playground](https://img.shields.io/badge/Live_Playground-sift--search--engine.vercel.app-000000?style=for-the-badge&logo=vercel)](https://sift-search-engine.vercel.app)
[![Live API](https://img.shields.io/badge/Live_API-Azure_VM_%2B_Caddy_TLS-0078D4?style=for-the-badge&logo=microsoftazure)](https://172.128.34.172.nip.io/actuator/health)
[![Java 21](https://img.shields.io/badge/Java-21-ED8B00?style=for-the-badge&logo=openjdk&logoColor=white)](https://openjdk.org/projects/jdk/21/)
[![Next.js 15](https://img.shields.io/badge/Next.js-15-000000?style=for-the-badge&logo=nextdotjs)](https://nextjs.org/)
[![Tests](https://img.shields.io/badge/Tests-154_Passing-22C55E?style=for-the-badge)](#reliability-crash-consistency--verification)

**Sift** is a from-scratch **distributed full-text search engine written in Java 21** — with **zero Apache Lucene in the engine path** (`sift-core`, `sift-node`, `sift-broker`). It builds an entire inverted-index storage engine from raw bytes (immutable Format v2 segments, 128-doc delta+VByte skip blocks, lazy positional postings, persistent versioned `LiveDocs` deletion bitmaps, generational CRC32 WAL, and atomic manifest commits), scores top-K queries with **BM25 + Block-Max WAND** and **DFS Global IDF**, and replicates writes synchronously across sharded nodes with health-checked failover and monotonic **epoch fencing**.

Every performance, relevance, and durability claim below is backed by an automated test or reproducible benchmark (`./bench/run-all.sh`) evaluated head-to-head against **Apache Lucene 9.11.1**.

---

## Live Deployment

| Component | URL | Stack |
|---|---|---|
| **Interactive Playground** | **[https://sift-search-engine.vercel.app](https://sift-search-engine.vercel.app)** | Next.js 15 (App Router, TypeScript, Tailwind) on Vercel |
| **Live 4-Node Cluster API** | **[https://172.128.34.172.nip.io](https://172.128.34.172.nip.io/api/v1/cluster)** | 4× `sift-node` + `sift-broker` + Caddy 2 TLS on Azure Ubuntu 24.04 |
| **Live Health Endpoint** | [`GET /actuator/health`](https://172.128.34.172.nip.io/actuator/health) | Spring Boot Actuator (Broker) |
| **Live Search Example** | [`GET /api/v1/search?q=microRNA&limit=5`](https://172.128.34.172.nip.io/api/v1/search?q=microRNA&limit=5) | 5,183 BEIR SciFact docs, 2 shards × RF=2 |

---

## Table of Contents

1. [Interactive Playground](#interactive-playground)
2. [System Architecture](#system-architecture)
3. [Storage Engine & On-Disk Format v2](#storage-engine--on-disk-format-v2)
4. [Query Execution, BM25 & Block-Max WAND](#query-execution-bm25--block-max-wand)
5. [Distributed Writes, Replication & Epoch Fencing](#distributed-writes-replication--epoch-fencing)
6. [Benchmarks & Relevance vs. Apache Lucene 9.11.1](#benchmarks--relevance-vs-apache-lucene-9111)
7. [Reliability, Crash Consistency & Verification](#reliability-crash-consistency--verification)
8. [Guarantees & Explicit Non-Goals](#guarantees--explicit-non-goals)
9. [HTTP API Reference](#http-api-reference)
10. [Local Quickstart](#local-quickstart)
11. [Production Deployment (Azure VM + Caddy + Vercel)](#production-deployment-azure-vm--caddy--vercel)
12. [Documentation Index](#documentation-index)

---

## Interactive Playground

Visit **[https://sift-search-engine.vercel.app](https://sift-search-engine.vercel.app)** to inspect the live 4-node cluster seeded with the **5,183-document BEIR SciFact** biomedical corpus (Shard 0: 2,530 live docs × 2 replicas; Shard 1: 2,653 live docs × 2 replicas):

| Route | What You Can Explore |
|---|---|
| **`/` (Search & Explain)** | Run full-text, phrase, boolean (`AND`/`OR`/`NOT`), and field-targeted queries against the live cluster. Toggle **DFS Global IDF vs. Local IDF** and **Block-Max WAND vs. Exhaustive** scoring, and open the **BM25 Explain** drawer for per-term `tf`, `df`, `idf`, `dl`, `avgdl`, and field-boost math. |
| **`/cluster` (Topology & Segments)** | Live view of cluster `epoch`, shard primary/replica roles, in-sync replica (ISR) status, per-node circuit breaker state, segment counts, `liveDocuments`, and covered WAL sequence numbers. |
| **`/chaos` (Live Failure Injection)** | Kill or restart individual shard nodes in real time (demo mode uses an in-process `simulatedDown` flag with **90 s auto-heal**; `restart` genuinely closes and reopens `DiskShardEngine` to run real WAL replay), trigger manual primary promotion, and observe epoch increments + search availability under node loss. |
| **`/benchmarks` (Lucene Comparison)** | Interactive view of BEIR SciFact & NFCorpus relevance (nDCG@10, Recall@100), 25k-doc WAND vs. Exhaustive vs. Lucene latency/size, and 1 → 4 shard scaling charts. |
| **`/architecture` (Internals)** | Visual walkthrough of Format v2 segment layout, generational WAL recovery, DFS scatter-gather, and synchronous replication. |

> **Automatic Replay Mode Fallback:** All frontend requests pass through `/api/sift/[...path]` with a 2-second timeout. If the backend VM is ever unreachable, the UI automatically switches to recorded **Replay Mode** rather than breaking.

---

## System Architecture

```mermaid
flowchart LR
  User["Browser"] --> Web["Next.js 15 Playground\n(Vercel · /api/sift proxy)"]
  Web -- "HTTPS (Let's Encrypt)" --> Caddy["Caddy 2 Reverse Proxy\n172.128.34.172.nip.io"]
  Caddy --> Broker["sift-broker (:8080)\nDFS Global IDF · Scatter-Gather\nMurmur3 Router · Circuit Breaker · Rate Limiter"]

  Broker -- "Murmur3(id) % 2 · X-Sift-Epoch" --> S0P["node-0-primary (:8081)\nShard 0 PRIMARY"]
  Broker -. "Sync ReplicationBatch" .-> S0R["node-0-replica (:8082)\nShard 0 REPLICA_ISR"]
  Broker -- "Murmur3(id) % 2 · X-Sift-Epoch" --> S1P["node-1-primary (:8083)\nShard 1 PRIMARY"]
  Broker -. "Sync ReplicationBatch" .-> S1R["node-1-replica (:8084)\nShard 1 REPLICA_ISR"]

  S0P --> Core["sift-core (DiskShardEngine)\nGenerational WAL · Format v2 Segments\nLiveDocs Bitsets · Atomic Manifest · Tiered Merge"]
```

### Maven & Frontend Modules

| Module | Dependencies | Responsibility |
|---|---|---|
| **`sift-core`** | **JDK 21 only** (zero Spring, zero Lucene) | Text analysis (`StandardAnalyzer`, `PorterStemmer`, `StopWords`), inverted index, Format v2 segments, `LiveDocs`, generational WAL, atomic manifest, tiered merge policy, BM25, `BlockMaxWandScorer`, query parser, snippet highlighter, `FaultInjectingFileSystem`. |
| **`sift-node`** | `sift-core`, Spring Boot 3.3.4, Micrometer | Hosts one `DiskShardEngine` per process; exposes public & internal shard RPCs, epoch fencing, `/actuator/prometheus`, and demo-mode chaos endpoints. |
| **`sift-broker`** | `sift-core`, Spring Boot 3.3.4, Springdoc | Stateless scatter-gather coordinator + embedded cluster controller (`ClusterRoutingTable`, `BrokerScatterGather`, `BrokerWriteRouter`, `ClusterControllerService`, `ShardCircuitBreaker`, `TokenBucketRateLimiter`). |
| **`sift-benchmarks`** | `sift-core`, **Apache Lucene 9.11.1**, Jackson | Comparative evaluation harness only: BEIR SciFact & NFCorpus qrels loader, Lucene BM25 baseline, WAND vs. Exhaustive ablation, and multi-shard scaling CLI. |
| **`web/`** | Next.js 15.5, React 19, TypeScript, Tailwind | Interactive search, explain, cluster topology, chaos engineering, and benchmark playground. |

---

## Storage Engine & On-Disk Format v2

Every segment file in `sift-core` begins with a `CodecUtil` header (`0x53494654` `"SIFT"` + codec name + `int version = 2`) and ends with a 12-byte checksum footer (`0xDEADBEEF` + 8-byte `CRC32`) verified on open. Version 1 files are explicitly rejected with `CorruptIndexException`.

### Segment File Layout

| File | Purpose & Binary Layout |
|---|---|
| **`_N.info`** | Segment metadata: name, `docCount`, `deletedCount`, `minSeqNo`, `maxSeqNo`, creation timestamp. |
| **`_N.ids`** | `docCount` + length-prefixed UTF-8 external IDs for `O(1)` `externalId ↔ localDocId` mapping. |
| **`_N.store`** | Stored document fields (`id`, `title`, `body`) + trailing `long[docCount]` random-access byte-offset table. |
| **`_N.norm`** | Per-field `int[docCount]` token counts, summed on open for exact `sumTotalTermFreq` and `avgdl`. |
| **`_N.dict`** | Per-field sorted `(term, df, totalTermFreq, postOffset, posOffset)` loaded into parallel arrays for `O(log V)` binary search. |
| **`_N.post`** | **128-doc delta+VByte blocks with inline skip tables:**<br>`[int df][int numBlocks]`<br>`numBlocks × [int lastDocId][long blockOffset][int maxTf][int minDocLen]`<br>`numBlocks × [int byteLen][VByte(count)][VByte(firstDocId), VByte(delta)...][VByte(tf)...]` |
| **`_N.pos`** | **Lazy positional postings** (read only when executing `PhraseQuery`): `[int df]` + `df × [int byteLen][DeltaCodec(positions)]`. |
| **`_N_del_<gen>.bits`** | Checksummed, versioned `LiveDocs` deletion bitset referenced by `manifest_<gen>`. Deletes and updates never mutate existing segments and survive refresh, merge, and restart. |

### Generational WAL, Recovery & Atomic Manifest Protocol

1. **Exclusive Locking & Orphan Cleanup:** On startup, `DiskShardEngine` acquires an exclusive `FileChannel.tryLock` on `write.lock` and removes any unreferenced files left behind by a prior crash.
2. **Generational WAL (`wal_<gen>.log`):** Opened with `FileSystem.openAppend` (never wiped on reopen). Every record carries `[int len][byte type][long seqNo][int payloadLen][payload][long crc32]` and is `fsync`ed before acknowledgement (`SyncPolicy.EVERY_REQUEST`).
3. **Torn-Tail Recovery (`WALReader`):** On startup, valid records with `seqNo > manifest.coveredSeqNo` are replayed in order. A partial/corrupted trailing record from a mid-write crash is repaired via a single atomic in-place `FileChannel.truncate(lastValidOffset)` + `force(true)`.
4. **Atomic Manifest Commit (`ManifestManager` v2):** `refresh()` flushes the in-memory write buffer to a new segment + writes dirty `_N_del_<gen>.bits` files → writes `manifest.tmp` → `fsync`s `manifest.tmp` → atomically renames (`ATOMIC_MOVE`) to `manifest_<gen+1>` → `fsync`s the shard directory → rolls to `wal_<gen+1>.log` → deletes covered WAL generations.
5. **Tiered Merging (`TieredMergePolicy`, `SegmentMerger`):** Merges similarly sized segments in the background, reclaiming deleted documents and dropping superseded deletion bitmaps while in-flight searches continue reading reference-counted snapshots safely.

---

## Query Execution, BM25 & Block-Max WAND

### Text Analysis & Query Language
- **Analyzer (`StandardAnalyzer`):** Lowercasing, Unicode tokenization, English stop-word filtering (`StopWords`), and a from-scratch **Porter Stemmer** (`PorterStemmer`).
- **Query Parser (`QueryParser`):** Supports single/multi-term disjunctions, `"exact phrase queries"`, boolean `AND` / `OR` / `NOT` (`-term`), and field targeting (`title:...`, `body:...`).

### 3-Phase Distributed Read Path

1. **Phase 1 — DFS Global IDF (`stats=global`, default):**
   `BrokerScatterGather` scatters `POST /api/v1/internal/shards/{id}/stats` across shards to collect `(totalDocs, fieldTotalLengths, termDocFreqs)` and aggregates them into `GlobalCollectionStats`. This eliminates skewed-shard IDF distortion so multi-shard ranking matches a single-shard index identically (`?stats=local` is available for ablation).
2. **Phase 2 — Block-Max WAND Scoring (`POST /api/v1/internal/shards/{id}/query`):**
   - For top-K disjunctions (`k < 1000`), `BlockMaxWandScorer` computes an exact block-level BM25 upper bound from each 128-doc skip entry's `(blockMaxTf, blockMinDocLen, globalAvgdl, globalIdf, fieldBoost)`.
   - Blocks whose sum of upper bounds is strictly `< currentThreshold` are skipped via binary search over the skip table without decompressing postings.
   - Scores are canonicalized to **12 decimal places** in `TopKCollector` with deterministic doc-ID tie-breaking to eliminate 1-ULP IEEE-754 summation-order drift between WAND and exhaustive evaluation.
   - Every query runs against a reference-counted `DiskSegmentReader` + immutable `LiveDocs` snapshot.
3. **Phase 3 — Fetch & Highlight (`POST /api/v1/internal/shards/{id}/fetch`):**
   The broker merges per-shard top-K hits via a min-heap and fetches stored titles and `<em>`-highlighted snippets **only** for the final `[offset, offset + limit)` page.

---

## Distributed Writes, Replication & Epoch Fencing

- **Partitioning:** `BrokerWriteRouter` hashes each document ID via `Murmur3-32(id) % shardCount`.
- **Synchronous Primary-Backup Replication (RF=2):**
  1. Broker sends the write/delete to the shard's primary with header `X-Sift-Epoch: <epoch>`.
  2. Primary validates `requestEpoch >= nodeEpoch`, appends + `fsync`s to its WAL, and returns a `ReplicationBatch`.
  3. Broker synchronously forwards the `ReplicationBatch` to all in-sync replicas (ISR) before returning `200 OK` to the client.
  4. If a replica fails, it is dropped from ISR at `epoch + 1`.
- **Health Checks, Failover & Split-Brain Fencing:**
  - `ClusterControllerService` polls node health every **1 s**.
  - After **3 consecutive primary failures** (or manual `POST /api/v1/admin/shards/{id}/promote`), the controller promotes a healthy ISR replica, increments the monotonic cluster `epoch`, and pushes it to surviving nodes.
  - Any subsequent write or replication request arriving from a partitioned/stale primary carries an older epoch and is rejected with **`409 EPOCH_FENCED`**.
- **Resilience:** Per-node `ShardCircuitBreaker` (CLOSED → OPEN → HALF_OPEN), per-IP `TokenBucketRateLimiter`, and graceful partial-result degradation (`isPartial: true`, `shardsFailed > 0`) if all copies of a shard go down.

---

## Benchmarks & Relevance vs. Apache Lucene 9.11.1

*Hardware: Apple M2 (8 cores, 16 GB RAM), Java 22.0.2 (`--release 21`), commit `eded194`. Reproduce everything with `./bench/run-all.sh`. Full methodology in [bench/RESULTS.md](bench/RESULTS.md).*

### 1. Real-World IR Relevance (Official BEIR Qrels, BM25 `k1=1.2, b=0.75`)

| Dataset | Docs | Judged Queries | Sift nDCG@10 | Lucene 9.11.1 nDCG@10 | Ratio | Sift Recall@100 | Lucene Recall@100 | Sift WAND p50 | Lucene p50 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| **BEIR SciFact** | 5,183 | 300 | **0.6260** | 0.6328 | **98.9%** | **0.8959** | 0.8892 | 5.00 ms | 2.28 ms |
| **BEIR NFCorpus** | 3,633 | 323 | **0.3180** | 0.3142 | **101.2%** | 0.2453 | 0.2496 | 3.58 ms | 1.56 ms |

### 2. Scale Performance (25,000 Documents, Single Merged Segment, Warm Cache)

| Engine / Mode | Indexing (docs/s) | Index Size (no stored) | p50 Latency | p95 Latency | p99 Latency | QPS |
|---|---:|---:|---:|---:|---:|---:|
| **Sift (Block-Max WAND)** | 621.1 | **10.74 MB** (1.41×) | **1.48 ms** | 5.02 ms | **8.93 ms** | **519.7** |
| **Sift (Exhaustive)** | 621.1 | 10.74 MB | 1.81 ms | 5.02 ms | 14.88 ms | — |
| **Apache Lucene 9.11.1** | 39,936.1 | 7.64 MB | 0.42 ms | 0.72 ms | 0.99 ms | 2,066.9 |

- Block-Max WAND cuts **p99 latency by 40%** compared to Exhaustive (8.93 ms vs. 14.88 ms).

### 3. Multi-Shard Scaling & DFS Global IDF Overhead (25k Docs)

| Shards | Global DFS p50 | Global DFS p99 | Local IDF p50 | Local IDF p99 | DFS Overhead (p50) |
|---:|---:|---:|---:|---:|---:|
| 1 | 2.12 ms | 4.30 ms | 2.11 ms | 8.50 ms | +0.01 ms |
| 2 | 1.43 ms | 2.78 ms | 1.39 ms | 1.96 ms | +0.04 ms |
| 4 | **0.98 ms** | **1.59 ms** | 0.91 ms | 1.62 ms | **+0.08 ms** |

### Why Lucene Is Faster & Smaller (Honest Gap Analysis)
- **Compression & I/O:** Lucene uses SIMD-friendly FOR/PFOR bit-packed integer blocks, memory-mapped `MMapDirectory`, and an FST prefix-compressed term dictionary. Sift uses readable VByte delta blocks, buffered `FileChannel` I/O, and a plain sorted term array.
- **Small nDCG delta:** Sift implements a classic Porter stemmer (`PorterStemmer.java`), whereas Lucene's `EnglishAnalyzer` uses Snowball Porter2 + `EnglishPossessiveFilter` and a slightly different stop-word list.

---

## Reliability, Crash Consistency & Verification

The full Maven suite runs **154 automated tests with 0 failures** (`./mvnw -B test`):

| Verification Suite | Scope & Result |
|---|---|
| **`FaultInjectionCrashTest`** | **0 acknowledged writes lost** across **87 structural filesystem fault points** (every create, append, sync, truncate, atomic rename, directory fsync, and delete) + **200 randomized mid-write power-loss trials** in CI (**4,076 byte-level fault points** verified in full sweep; 5,000 nightly). |
| **`WandDifferentialTest`** | **2,000 / 2,000** randomized Zipfian queries match Block-Max WAND top-K doc IDs and scores identically to exhaustive evaluation (within `1e-9`). |
| **`GlobalIdfDifferentialTest`** | **200 / 200** queries across 3 intentionally skewed shards with DFS Global IDF match a single-shard index identically (within `1e-9`). |
| **`ReplicationAndFailoverIntegrationTest`** | **0 acknowledged writes lost** across **50 RF=2 primary-kill trials**; partitioned old primaries rejected with `409 EPOCH_FENCED`. |
| **`DurabilityRegressionTest`** | Regression tests for all 6 critical/high durability & scoring bugs discovered during the Phase 0 audit (WAL wipe on reopen, torn-tail truncation, update duplicates, delete resurrection across refresh/merge). |
| **`DiskSegmentTest`** | Bit-flip CRC32 corruption detection, Format v1 rejection, and reference-counted snapshot isolation under concurrent merge/close. |

---

## Guarantees & Explicit Non-Goals

Full details in [docs/GUARANTEES.md](docs/GUARANTEES.md) and [docs/INVARIANTS.md](docs/INVARIANTS.md).

- **Guaranteed:** Zero lost acknowledged writes on `kill -9` or power loss (`SyncPolicy.EVERY_REQUEST`); atomic manifest transitions; CRC32 bit-flip detection; persistent deletes/updates across refresh, merge, and restart; per-shard snapshot isolation; 0 lost acknowledged writes on single primary failure under RF=2 sync replication; split-brain epoch fencing (`409 EPOCH_FENCED`); exact WAND and DFS Global IDF equivalence.
- **Explicit Non-Goals (No False Claims):**
  - **No Raft / Paxos consensus:** Single broker/controller — if the broker dies during a primary failure, automatic promotions pause until it returns.
  - **No automatic replica catch-up:** A dropped/fenced replica moves to `outOfSyncUrls` and requires re-seeding or segment copy to rejoin ISR.
  - **No cross-shard atomic snapshots:** Each shard serves its own latest refresh generation.
  - **Fixed shard count:** Partitioning (`Murmur3 % N`) is fixed at index creation; online shard splitting is out of scope.

---

## HTTP API Reference

### Public Endpoints (Exposed via Caddy TLS)

| Method & Path | Description |
|---|---|
| `GET /api/v1/search?q=<query>&limit=10&offset=0&stats=global&mode=auto` | Distributed top-K search (`stats=global\|local`, `mode=auto\|wand\|exhaustive`). |
| `GET /api/v1/explain?q=<query>&docId=<id>` | Detailed per-term BM25 score breakdown (`tf`, `df`, `idf`, `dl`, `avgdl`, boosts). |
| `GET /api/v1/doc/{id}` | Fetch stored document fields (`id`, `title`, `body`). |
| `GET /api/v1/cluster` | Cluster epoch, shard topology, ISR list, circuit breakers, and per-node segment stats. |
| `GET /actuator/health` | Broker health check (`{"status":"UP"}`). |
| `POST /api/v1/admin/nodes/{nodeId}/kill` *(demo mode)* | Simulate node failure (auto-heals after 90 s). |
| `POST /api/v1/admin/nodes/{nodeId}/restart` *(demo mode)* | Close and reopen `DiskShardEngine`, running real WAL replay. |
| `POST /api/v1/admin/shards/{shardId}/promote` *(demo mode)* | Promote a healthy ISR replica and bump cluster epoch. |

### Authenticated Write & Admin Endpoints (Broker Internal / Bearer Token)

| Method & Path | Description |
|---|---|
| `POST /api/v1/documents` | Index or update a single JSON document (`Authorization: Bearer <token>`). |
| `POST /api/v1/index/bulk` | Bulk-index a batch of documents across shards. |
| `DELETE /api/v1/documents/{id}` | Tombstone a document across primary + ISR. |
| `POST /api/v1/admin/refresh` | Flush write buffers + dirty `LiveDocs` and atomically swap manifests on all shards. |
| `POST /api/v1/admin/force-merge` | Trigger segment compaction to reclaim tombstoned documents. |

### Try the Live Cluster from Your Terminal

```bash
# 1. Check live cluster topology (2 shards × RF=2, 5,183 SciFact docs)
curl -s https://172.128.34.172.nip.io/api/v1/cluster | jq .

# 2. Run a BM25 + Block-Max WAND query with DFS Global IDF
curl -s "https://172.128.34.172.nip.io/api/v1/search?q=microRNA&limit=3&stats=global&mode=wand" | jq .

# 3. Compare Local IDF vs Global DFS IDF
curl -s "https://172.128.34.172.nip.io/api/v1/search?q=checkpoint+blockade&limit=3&stats=local" | jq .
```

---

## Local Quickstart

**Prerequisites:** Java 21+, Docker & Docker Compose, Node.js 20+ (for the playground), Python 3 (for seeding/charts).

```bash
# 1. Run all 154 automated tests (unit, differential, replication, crash injection)
./mvnw -B test

# 2. Start the full 4-node + broker + Caddy cluster locally
docker compose up -d --build
./deploy/seed.sh http://localhost:8080
./deploy/smoke.sh http://localhost:8080

# 3. Run the Next.js 15 playground locally (auto-falls back to Replay Mode if backend is off)
cd web && npm install && npm run dev
# Open http://localhost:3000

# 4. Reproduce all BEIR + Lucene 9.11.1 benchmarks and charts
./bench/run-all.sh
```

---

## Production Deployment (Azure VM + Caddy + Vercel)

The live deployment runs on a **zero-dollar stack**:
- **Backend (`172.128.34.172.nip.io`):** Azure Ubuntu 24.04 VM (2 vCPU, 4 GB RAM + 2 GB swap) running [docker-compose.yml](docker-compose.yml) (4× `sift-node` with `-Xmx384m`, 1× `sift-broker` with `-Xmx256m`, and Caddy 2 issuing automatic Let's Encrypt TLS certificates via `.nip.io` with public route allowlisting in [deploy/Caddyfile](deploy/Caddyfile)).
- **Frontend (`sift-search-engine.vercel.app`):** Next.js 15.5 (`web/`) deployed on Vercel Hobby with `SIFT_API_URL=https://172.128.34.172.nip.io`.

```bash
# On a fresh Ubuntu 22.04/24.04 VM (inbound ports 22, 80, 443 open):
git clone https://github.com/Bramhaaa/Sift_search_engine.git ~/sift
cd ~/sift
sudo ./deploy/bootstrap-ubuntu.sh

# Configure domain + random write token
cat > .env <<EOF
SIFT_DOMAIN=<VM_PUBLIC_IP>.nip.io
SIFT_BEARER_TOKEN=$(openssl rand -hex 24)
SIFT_DEMO_MODE=true
SIFT_RATE_LIMIT_RPS=60
EOF

# Build, start, seed BEIR SciFact (5,183 docs), and smoke-test
docker compose up -d --build
set -a && source .env && set +a
./deploy/seed.sh http://localhost:8080
./deploy/smoke.sh https://<VM_PUBLIC_IP>.nip.io

# Deploy frontend to Vercel
cd web
vercel link --yes --project sift-search-engine
printf 'https://<VM_PUBLIC_IP>.nip.io' | vercel env add SIFT_API_URL production
vercel deploy --prod --yes
```

---

## Documentation Index

- **[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)** — Module boundaries, Format v2 binary layout, WAL & manifest protocol, WAND, scatter-gather, replication.
- **[docs/GUARANTEES.md](docs/GUARANTEES.md)** — Explicit durability/consistency guarantees and honest non-goals.
- **[docs/INVARIANTS.md](docs/INVARIANTS.md)** — Every system invariant mapped directly to its enforcing test.
- **[docs/AUDIT.md](docs/AUDIT.md)** — Phase 0 baseline audit & reproduced durability bugs fixed in Phase 1.
- **[docs/INTERVIEW_NOTES.md](docs/INTERVIEW_NOTES.md)** — Subsystem-by-subsystem engineering Q&A and tradeoffs.
- **[docs/DEMO.md](docs/DEMO.md)** — 75-second interactive playground walkthrough.
- **[docs/adr/0001-design-decisions.md](docs/adr/0001-design-decisions.md)** — Architecture Decision Records.
- **[bench/RESULTS.md](bench/RESULTS.md)** — Full BEIR + Lucene 9.11.1 benchmark methodology, tables, and gap analysis.
