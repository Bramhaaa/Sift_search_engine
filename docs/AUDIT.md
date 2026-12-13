# Sift — Phase 0 Audit

*Audited at commit `b9b8fea` on 2026-12-13. Machine: Apple M2, 8 cores, 16 GB RAM, macOS, Java 22.0.2 (compiled with `--release 21`), Maven 3.10.1. This file goes into the repo as `docs/AUDIT.md` once the plan is approved.*

## 1. Architecture as built

| Module | LOC (src) | Role | Notes |
|---|---|---|---|
| `sift-core` | ~6.3k | Analyzer, Porter stemmer, query parser, BM25, top-K heap, in-memory index, on-disk segments, WAL, manifest, tiered merge, fault-injecting FS, RPC DTOs | No Spring dependency (good) |
| `sift-node` | ~0.6k | Spring Boot shard server wrapping one `DiskShardEngine` | Public + internal endpoints on the same port |
| `sift-broker` | ~0.8k | Spring Boot scatter-gather + write router | Static routing table, **never populated from config** |
| `sift-benchmarks` | ~0.9k | Synthetic corpus, Lucene 9.11.1 wrapper, latency + "relevance" | Lucene used as ground truth; no qrels |

```mermaid
flowchart LR
  C[Client] --> B[Broker :8080]
  B -- "hash(id) % N → primary only" --> N0[Node :8081]
  B -- "query all shards, fallback to replica on error" --> N1[Node :8082]
  N0 --> E0[DiskShardEngine]
  E0 --> W[wal.log]
  E0 --> S["segments _0.* _1.*"]
  E0 --> M[manifest_N]
```

**Write path (actual):** broker hashes `id` (`Math.abs(hashCode()) % N`) → HTTP PUT/bulk to the **primary only** → `DiskShardEngine.index` appends to the WAL (fsync per record by default) → adds to the in-memory buffer → `refresh()` writes six files per segment directly under their final names (`.info .store .norm .post .pos .dict`), fsyncs each, then commits the manifest (tmp → fsync → atomic rename → dir fsync). Merges run **synchronously inside `refresh()` while holding the write lock**.

**Read path (actual):** broker parses the query (validation only) → sends the raw query string to every shard (virtual threads, 2 s timeout) → each shard scores the in-memory buffer + every segment **exhaustively**, decoding every posting **including positions** → broker merges raw scores into a heap → fetch phase re-runs `search("id:<id>")` per hit to get snippets.

**Replication (actual):** a replica endpoint `/internal/shards/{id}/replicate` exists and enforces epoch fencing, but **nothing calls it**. The primary does not forward writes; the broker writes to the primary only. Promotion (`ClusterRoutingTable.promoteReplica`) exists but is only called from tests, and the new epoch is never pushed to nodes.

**Recovery (actual):** load the newest readable manifest → open its segments (checksums verified) → replay WAL records with `seq > coveredSeqNo` → reopen the WAL for append. **This last step is broken (see R1).**

## 2. Baseline results (real output)

**Test suite:** `./mvnw test` → **139 tests, 0 failures, 25 s.** By class: PorterStemmer 75, Codec 21, QueryParser 11, CrashConsistency 4, DiskSegment 3, StandardAnalyzer 3, BM25 3, BrokerScatterGather 3, SearchApiController 3, plus 13 others at 1–2 each. Of the 139, 75 are stemmer vectors; the differential test uses **5 docs and 10 queries**; the crash tests are **4 deterministic cases** and `FaultInjectingFileSystem` is imported but never used.

**Benchmark** (`LuceneComparativeBenchmarkTest`, 500 synthetic docs, 10 queries × 20 iterations, single-threaded, closed loop):

| Metric | Sift | Lucene 9.11.1 | Ratio |
|---|---|---|---|
| Indexing throughput | 221.6 docs/s | 1,661.1 docs/s | 0.13× |
| Index size | 966 KB | 165 KB | 5.85× |
| p50 / p99 latency | 44.2 / 68.9 ms | 0.49 / 1.86 ms | ~90× / ~37× |
| "nDCG@10" | 0.9952 | — | **Not relevance**: Lucene's ranking is used as the ideal; there are no human judgments |

The latency is dominated by unbuffered I/O: every `readByte` is a `FileChannel.read` syscall, and every posting's positions are read even for term queries.

## 3. Probe results: durability and correctness bugs (reproduced)

Script: `scratch/Probe.java` (run against `sift-core/target/classes`). Each line is real output.

| # | Scenario | Expected | Actual |
|---|---|---|---|
| P1 | index → close → reopen → close → reopen (no refresh) | 1 hit | **0 hits: an acknowledged write was lost** |
| P2 | index → close → reopen + index → close → reopen | opens | **`CorruptIndexException: Invalid magic header in wal.log`: the shard can't open** |
| P3 | index `x` → refresh → index `x` again → refresh | 1 version | **2 versions visible** |
| P4 | index `x` → refresh → delete `x` → index `y` → refresh → restart | 0 hits | **deleted doc comes back (1 hit)** |
| P5 | index `x` → refresh → delete `x` → re-index `x` | 1 version | **2 versions visible** |
| P6 | same 6 docs, 1 segment vs 2 segments | equal scores | **1.157 vs 0.223**: IDF is per segment |

## 4. PRD vs. reality

Legend: ✅ DONE · 🟡 PARTIAL · ❌ MISSING

### Ingestion & analysis
| Item | Status | Evidence |
|---|---|---|
| FR-ING-1 JSON doc, 1 MB limit | 🟡 | constant declared in `ShardEngineService`, not enforced on single PUT |
| FR-ING-2 bulk ≤1000 docs | 🟡 | doc count checked; 10 MB body limit not enforced |
| FR-ING-3 ack after WAL fsync | 🟡 | true for the first process lifetime only (P1/P2) |
| FR-ING-4 refresh interval 1 s | ❌ | refresh is manual only; no timer |
| FR-ING-5 deletion bitmap per segment | ❌ | in-memory `Set<String>` of external IDs, not persisted except in the WAL (P4) |
| FR-ING-6 replace never shows both | ❌ | P3, P5 |
| FR-ING-7 idempotent retries | ❌ | |
| FR-ING-8 429 backpressure | ❌ | |
| FR-ING-9 Wikipedia loader | ❌ | |
| FR-ANA-1..3,5,6 analyzer, stop words, Porter | ✅ | 75 stemmer vectors + analyzer tests |
| FR-ANA-4 analyzer version in segment | ❌ | |

### Index
| Item | Status | Evidence |
|---|---|---|
| FR-IDX-1 buffer → immutable segment | 🟡 | works; no 32 MB flush trigger |
| FR-IDX-2 segment files | 🟡 | no deletion bitmap, no ID map |
| FR-IDX-3 delta + VByte + skip every 128 | 🟡 | doc IDs delta+VByte; **tf and position offsets are raw 4+8 bytes per posting**; **no skip pointers** |
| FR-IDX-4 block dictionary + binary search | 🟡 | whole dictionary loaded into a `HashMap`; no ordered scan |
| FR-IDX-5 checksums verified on open | ✅ | `CodecUtil.checkFooter` on every file |
| FR-IDX-6 atomic manifest | ✅ | tmp → fsync → rename → dir fsync |
| FR-IDX-7 tiered background merge | 🟡 | tiered selection exists; merge runs synchronously under the write lock and loads all live docs into heap |
| FR-IDX-8 snapshot + ref counting | 🟡 | ref counting exists; `deletedExternalIds` is shared and mutable, so snapshots are not isolated from deletes |
| FR-IDX-9 local → external ID map | 🟡 | via stored fields (linear scan in `getDocumentById`) |
| FR-IDX-10 force merge | ✅ | |
| Orphan cleanup on start (PRD 6.4) | ❌ | |
| WAL truncation after flush | ❌ | WAL grows forever (when it isn't being wiped) |

### Query & ranking
| Item | Status | Evidence |
|---|---|---|
| FR-QRY-1..5 parser, precedence, phrases, errors | ✅ | 11 parser tests |
| FR-QRY-6 per-query timeout on shard | ❌ | broker-side HTTP timeout only |
| FR-RNK-1 BM25, non-negative IDF | 🟡 | formula correct; **`avgdl` hard-coded to 100.0** in `DiskSegmentReader`; N and df per segment |
| FR-RNK-2 per-shard statistics | ❌ | per **segment** (P6) |
| FR-RNK-3 bounded heap, deterministic ties | ✅ | |
| FR-RNK-4 MaxScore/WAND | ❌ | |
| FR-RNK-5 global statistics (DFS) | ❌ | |
| FR-RNK-6 title boost | ✅ | title ×2 |
| FR-RES-1,2 hits + snippets | ✅ | |
| FR-RES-3 exact vs lower-bound total | 🟡 | always "exact" |
| FR-RES-4 shard counts in response | ✅ | broker returns queried/succeeded/failed |
| FR-RES-5 paging cap 1000 | ❌ | |

### Distributed, ops, quality
| Item | Status | Evidence |
|---|---|---|
| Broker routing from config | ❌ | `setRoute` never called outside tests; `run-cluster.sh` passes `sift.broker.routing.*`, which nothing reads |
| Broker auth | ❌ | script sets `sift.broker.bearer-token`, controller reads `sift.security.bearer-token` |
| Hash routing | 🟡 | `Math.abs(Integer.MIN_VALUE)` is negative, so a shard ID can be negative |
| Scatter-gather + partial results | 🟡 | partial flag exists; no circuit breaker, no retry budget |
| Primary → replica replication | ❌ | receiver only |
| Epoch fencing on node | ✅ | tested (1 MockMvc test) |
| Promotion + epoch push | 🟡 | routing-table method only |
| Controller / heartbeats | ❌ | |
| Metrics (Prometheus), JSON logs, request IDs | ❌ | actuator health only; request IDs are random per error |
| Rate limits, request size limits | ❌ | |
| OpenAPI | ❌ | |
| Crash-test harness (100 trials) | ❌ | 4 deterministic tests; fault FS unused |
| Differential vs oracle at scale | 🟡 | 5 docs, in-memory engine only (disk engine not covered) |
| Coverage, formatter, CI | ❌ | no CI, no JaCoCo, no Spotless |
| Real corpus / BEIR / qrels | ❌ | |
| Docker / deploy / UI | ❌ | |
| README / docs | ❌ | only the PRD |

## 5. Top risks, ranked

| Rank | Risk | Severity | Why it matters in an interview |
|---|---|---|---|
| R1 | **WAL reopen truncates the log** (`createOutput` uses `TRUNCATE_EXISTING`; header not rewritten) → loses data on the 2nd restart and the shard fails to open on the 3rd (P1, P2) | Critical | Undercuts the core durability claim; an interviewer who restarts twice finds it |
| R2 | **WAL torn-tail repair is not crash-safe**: `truncateTo` deletes the WAL, then rewrites it. A crash in between loses every unflushed write | Critical | Classic "repair makes it worse" bug |
| R3 | **Deletes and updates are not durable or correct** (P3, P4, P5): tombstones are a global in-memory set keyed by external ID and are dropped once `coveredSeqNo` passes them | Critical | Breaks FR-ING-5/6 and the "deleted never reappears" invariant |
| R4 | **Scoring statistics are wrong at every level**: `avgdl = 100`, N/df per segment (P6), and no cross-shard stats. Rankings change with flush timing | High | The exact question the reviewer flagged, and it's worse than per-shard |
| R5 | **The distributed cluster doesn't work end to end** (no routes loaded, auth disabled by a property-name mismatch, no replication forwarding) | High | The demo would show every shard failing |
| R6 | **Performance pathologies**: unbuffered syscall-per-byte reads, positions decoded for every posting, `isDeleted` reads stored fields per posting, `getDocumentById` linear scan, fetch re-runs a search per hit, merges block writes | High | 90× slower than Lucene on 500 docs; won't scale to a 100k+ corpus |
| R7 | **Merge memory**: `SegmentMerger` materialises every live document in heap; segments are written from in-memory lists | Medium | Caps the realistic corpus size on a 16 GB laptop and a 1 GB VM |
| R8 | **Misleading benchmark labels**: "nDCG@10 0.9952" is agreement with Lucene, not relevance | Medium | Has to be relabelled before anything goes public |
| R9 | **Thin test evidence**: the fault FS is unused; the differential test is tiny and skips the disk engine | Medium | The test claims can't be stated with numbers yet |
| R10 | No orphan cleanup, no WAL truncation, no shard lock file | Low–Medium | Disk leaks and two-process corruption |

## 6. What is solid and worth keeping

- Clean module boundaries (core has no Spring), a `FileSystem` abstraction that is ready for fault injection, checksummed headers and footers on every file, and a correct atomic manifest protocol.
- The analyzer, from-scratch Porter stemmer (75 vectors), recursive-descent parser with precedence and position errors, BM25 formula, and deterministic top-K heap are correct and well tested.
- Epoch-fencing logic on the node is correct for what it covers.
