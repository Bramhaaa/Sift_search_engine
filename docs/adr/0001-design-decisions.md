# Sift — Architecture Decision Records (ADRs)

## ADR-0001: On-Disk Segment Format v2 (128-Doc Delta+VByte Blocks + Lazy Positions)
- **Decision:** Split postings into 128-doc blocks with delta-encoded doc IDs, VByte frequencies, inline per-block skip tables `(lastDocId, blockOffset, maxTf, minDocLen)`, a sorted binary-search term dictionary, an `.ids` external-ID table, and a separate lazy `.pos` file. Reject v1 segments with `CorruptIndexException`.
- **Why:** Reading positions eagerly on every term query and doing syscall-per-byte reads made v1 ~90× slower and 5.85× larger than Lucene. Splitting `.pos` and adding buffered reads + 128-doc blocks cut index size to **1.41× Lucene** and p50 latency from 44 ms to **1.48 ms** (on 25k docs).
- **Trade-off:** VByte is simpler and easier to defend line-by-line than Lucene's SIMD FOR/PFOR bit-packing, at the cost of ~1.4× larger postings and ~3× slower decode.

## ADR-0002: Persistent Versioned Deletion Bitmaps (`LiveDocs`)
- **Decision:** Keep segments immutable; persist per-segment deletions in checksummed `<seg>_del_<gen>.bits` files referenced by `manifest_<gen>` (v2), with `O(1)` ID resolution via `.ids`. Reclaim space during tiered merges.
- **Why:** Phase 0 audit proved that an in-memory external-ID tombstone set resurrects deleted docs after `refresh()` + restart and shows duplicate versions on updates.

## ADR-0003: Generational WAL & Atomic In-Place Torn-Tail Truncation
- **Decision:** Open WAL files with `openAppend` (never `TRUNCATE_EXISTING`), repair torn tails via in-place `FileChannel.truncate` + `force(true)`, roll to `wal_<gen+1>.log` after manifest commit, and delete covered WAL files.
- **Why:** Eliminates both data loss on double-restart (P1/P2) and the delete-and-rewrite crash window in `WALReader`.

## ADR-0004: Block-Max WAND with Exact Tie-Breaking
- **Decision:** Implement Block-Max WAND (`BlockMaxWandScorer`) for pure top-K disjunctions (`k < 1000`), keeping exhaustive scoring as the reference path (`ScoringMode.EXHAUSTIVE`). Canonicalize scores to 12 decimal places in `TopKCollector` and sort aligned cursors by original query ordinal.
- **Why:** Cuts p99 latency by **40%** (14.88 ms → 8.93 ms on 25k docs) while guaranteeing **2,000/2,000** differential test parity with exhaustive scoring (eliminating 1-ULP IEEE-754 summation-order drift on ties).

## ADR-0005: DFS Global IDF as Default (`?stats=global|local`)
- **Decision:** Default `BrokerScatterGather` to a 2-phase DFS statistics gather before scoring, with `?stats=local` available for ablation.
- **Why:** Per-shard IDF makes BM25 scores incomparable across skewed shards (`GlobalIdfDifferentialTest` proves local IDF diverges on >50/200 skewed queries, while DFS matches single-shard within `1e-9` for +0.08 ms p50 overhead on 4 shards).

## ADR-0006: Synchronous Primary-Backup Replication & Single Broker-Controller (No Consensus)
- **Decision:** `BrokerWriteRouter` writes to primary (WAL fsync) then synchronously replicates to all in-sync replicas before acking. `ClusterControllerService` (embedded in broker) handles health checks and replica promotion with epoch bumps + fencing (`409 EPOCH_FENCED`).
- **Why:** Achieves 0 acknowledged-write loss across 50 primary-kill trials without building Raft/Paxos. Single-controller failure (promotions pause while broker is down) and manual replica resync are documented explicitly in `docs/GUARANTEES.md`.

## ADR-0007: Safe In-Process Demo Chaos with 90 s Auto-Heal
- **Decision:** In demo mode (`SIFT_DEMO_MODE=true`), `kill` sets an in-process fault flag (returning 503) with a 90 s auto-heal timer; `restart` genuinely closes and reopens `DiskShardEngine` so real WAL replay executes.
- **Why:** Never exposes `docker kill` to public web traffic, cannot leave the public demo permanently dead, and still demonstrates real circuit-breaker failover, partial results, epoch promotion, and WAL recovery.

## ADR-0008: Zero-Dollar Hosting & Corpus Sizing
- **Decision:** Relevance is measured on official BEIR SciFact (5,183 docs, 300 queries) and NFCorpus (3,633 docs, 323 queries). Scale benchmarks run on 25k docs on the local 16 GB M2. Hosting targets Oracle Cloud Always Free (ARM, 4 OCPU / 24 GB) via Docker Compose + Caddy, and Vercel for the Next.js 15 playground (with instant Replay Mode fallback).
