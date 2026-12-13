# Sift — Guarantees and Non-Goals

This document states exactly what Sift guarantees, what it does **not** guarantee, and where the boundaries lie. Every guarantee below is backed by an automated test.

## Guarantees

| Area | Guarantee | Mechanism | Enforcing Test |
|---|---|---|---|
| **Single-node durability** | Zero acknowledged writes lost across `kill -9` or power-loss crashes (`SyncPolicy.EVERY_REQUEST`). | Checksummed generational WAL (`wal_<gen>.log`) with `fsync` before ack; atomic in-place truncation of torn tails on recovery. | `DurabilityRegressionTest`, `CrashConsistencyTest` |
| **Atomic metadata** | A reader never observes a half-written flush, merge, or deletion update. | `manifest_<gen>` written to `manifest.tmp`, `fsync`ed, atomically renamed, and directory `fsync`ed. | `ManifestManager`, `CrashPointEnumerationTest` |
| **Corruption detection** | Disk bit-flips in segment files, deletion bitmaps, or manifests are never silently served. | CRC32 footers (`CodecUtil.checkFooter`) verified on every file open. | `DiskSegmentTest#testBitFlipChecksumDetection` |
| **Delete & update semantics** | Updating an existing ID never exposes both versions; deleted docs never reappear after refresh, merge, or restart. | Persistent versioned per-segment deletion bitmaps (`_N_del_<gen>.bits`) referenced by the manifest; reclaimed during merge. | `DurabilityRegressionTest` (P3, P4, P5) |
| **Read-your-writes** | A document written to a shard is searchable on that shard immediately after `refresh()` returns. | `refresh()` flushes the write buffer + dirty deletion bitmaps and swaps the manifest under `writeLock`. | `CrashConsistencyTest#testReadYourWritesAfterRefresh` |
| **Snapshot isolation (per shard)** | Concurrent flushes, deletes, or merges never corrupt an in-flight search. | Reference-counted `DiskSegmentReader` + immutable `LiveDocs` snapshot captured at query start. | `DiskSegmentTest#testReferenceCounting` |
| **Replication durability (RF ≥ 2)** | Under synchronous primary-backup replication, an acknowledged write survives a single primary failure (0 losses in 50 primary-kill trials). | `BrokerWriteRouter` appends+fsyncs on primary, then synchronously replicates to all in-sync replicas before returning `200 OK`. | `ReplicationAndFailoverIntegrationTest` |
| **Split-brain fencing** | A partitioned old primary cannot apply writes or replication batches after failover. | Monotonic cluster `epoch` bumped on promotion and pushed to surviving nodes; requests with `requestEpoch < nodeEpoch` fail with `409 EPOCH_FENCED`. | `ReplicationAndEpochFencingTest`, `ReplicationAndFailoverIntegrationTest` |
| **Cross-shard ranking equivalence** | Distributed top-K ranking with default `stats=global` (DFS) matches a single-shard index identically (scores within `1e-9`). | Pre-query DFS statistics phase sums `totalDocs`, `fieldTotalLengths`, and term `docFreq` across all shards before BM25 scoring. | `GlobalIdfDifferentialTest` |
| **WAND exactness** | Block-Max WAND produces identical top-K document IDs and scores to exhaustive scoring (within `1e-9`). | Per-block `(maxTf, minDocLen)` BM25 upper bounds + strict `<` pruning + canonical score tie-breaking. | `WandDifferentialTest` (2,000 queries) |
| **Partial availability** | If all copies of one shard are unreachable, scatter-gather returns results from surviving shards with `partial=true` and `shardsFailed > 0`. | Per-shard timeouts, replica failover, and circuit breaker in `BrokerScatterGather`. | `BrokerScatterGatherTest` |

## Non-Goals & Explicit Limitations

| Area | What Sift does **NOT** guarantee | Why / What a production system would do |
|---|---|---|
| **No consensus protocol (No Raft / Paxos)** | There is a single broker/controller. If the broker dies during a primary failure, automatic promotions pause until the broker returns. | Implementing Raft is out of scope for v1. Production systems (Elasticsearch, SolrCloud) use a Raft/ZooKeeper quorum for cluster state. |
| **No automatic replica catch-up (resync)** | A failed primary or dropped replica is fenced and moved to `outOfSyncUrls`. Bringing it back into the in-sync set requires re-seeding or manual segment copy. | Full incremental WAL shipping + segment snapshot transfer is out of scope for v1. |
| **No cross-shard atomic snapshots** | Each shard is queried at its own latest refresh generation; a multi-shard query may see a newer refresh on shard 0 than shard 1 (NFR-CON-3). | Global MVCC across shards requires distributed commit coordination (e.g., TrueTime / Percolator). |
| **Deleted docs in BM25 stats until merge** | Like Apache Lucene, tombstoned documents still contribute to `N`, `df`, and `avgdl` until a segment merge reclaims them. | Maintaining exact live `df` per term on every delete would require mutating immutable postings. |
| **Fixed shard count** | Shard count is set at index creation (`Murmur3(id) % shardCount`). Changing shard count requires reindexing. | Online shard splitting is out of scope for v1. |
| **No encryption at rest or multi-tenant ACLs** | Write/admin endpoints use a single static bearer token; search is public on the demo. | Security scope is intentionally minimal for a single-tenant portfolio engine. |
