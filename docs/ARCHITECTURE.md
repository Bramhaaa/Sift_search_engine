# Sift — System Architecture

## 1. Module Boundaries

| Module | Dependencies | Ownership | Responsibility |
|---|---|---|---|
| `sift-core` | JDK 21 only (zero Spring, zero Lucene) | `@human-owned` | Text analysis, Porter stemmer, inverted index, Format v2 segments, generational WAL, atomic manifest, tiered merge, BM25, Block-Max WAND, query parser, snippets, fault-injecting FS |
| `sift-node` | `sift-core`, Spring Boot 3, Micrometer | Service wrapper | Hosts one `DiskShardEngine`, exposes REST + internal RPCs, epoch fencing, Prometheus `/actuator/prometheus`, demo chaos endpoints |
| `sift-broker` | `sift-core`, Spring Boot 3, Springdoc | Coordinator | Stateless scatter-gather, DFS global IDF phase, Murmur3 write router, sync replica forwarding, health checks + promotion, circuit breaker, rate limiter |
| `sift-benchmarks` | `sift-core`, Lucene 9.11.1, Jackson | Evaluation only | BEIR SciFact/NFCorpus qrels loader, Lucene comparative baseline, WAND vs exhaustive & multi-shard scaling harness |
| `web/` | Next.js 15, TypeScript, Tailwind | Playground | Zero-setup Search, Explain, Cluster, Chaos, Benchmarks, and Architecture UI with automatic Replay Mode fallback |

## 2. On-Disk Segment Format v2 (`DiskSegmentWriter` / `DiskSegmentReader`)

Every segment file starts with a `CodecUtil` header (`0x53494654` "SIFT" + codec name + `int version = 2`) and ends with a 12-byte footer (`0xDEADBEEF` + 8-byte `CRC32`), verified on open.

- **`_N.info`**: segment name, `docCount`, `deletedCount`, `minSeqNo`, `maxSeqNo`, `creationTime`.
- **`_N.ids`**: `docCount` + UTF-8 external ID strings for `O(1)` `externalId <-> localDocId` lookup.
- **`_N.store`**: `docCount`, placeholder table, sequential `(id, title, body)` records, trailing `long[docCount]` byte-offset table.
- **`_N.norm`**: per-field `int[docCount]` token counts; summed on open for exact `sumTotalTermFreq`.
- **`_N.dict`**: per-field sorted `(term, df, totalTermFreq, postOffset, posOffset)` loaded into parallel arrays for `O(log V)` binary search and ordered scans.
- **`_N.post`** (128-doc blocks + inline skip table):
  ```
  [int df][int numBlocks]
  numBlocks × [int lastDocId][long blockOffset][int maxTf][int minDocLen]
  numBlocks × [int byteLen][VByte(count)][VByte(firstDocId), VByte(delta)...][VByte(tf)...]
  ```
- **`_N.pos`** (lazy — read only for `PhraseQuery`): `[int df]` + `df × [int byteLen][DeltaCodec(positions)]`.
- **`_N_del_<gen>.bits`** (`LiveDocs`): checksummed versioned deletion bitset referenced by `manifest_<gen>`.

## 3. Generational WAL & Atomic Manifest Protocol

1. **WAL (`wal_<gen>.log`):** Opened with `FileSystem.openAppend` (never truncated on reopen). Each record carries `[int len][byte type][long seqNo][int payloadLen][payload][long crc32]` and is `fsync`ed before acknowledgement (`SyncPolicy.EVERY_REQUEST`).
2. **Torn-tail recovery (`WALReader`):** On startup, valid records with `seqNo > manifest.coveredSeqNo` are replayed in order. An incomplete trailing record is repaired via a single atomic in-place `FileChannel.truncate(lastValidOffset)` + `force(true)`.
3. **Atomic manifest (`ManifestManager`, v2):** `refresh()` writes new segment files + dirty `_N_del_<gen>.bits` files, writes `manifest.tmp`, `fsync`s it, calls `Files.move(..., ATOMIC_MOVE)` to `manifest_<gen+1>`, `fsync`s the directory, rolls to `wal_<gen+1>.log`, and deletes covered WAL files.
4. **Orphan cleanup & locking:** `DiskShardEngine` holds an exclusive `FileChannel.tryLock` on `write.lock` and removes any unreferenced files in `shardDir` on startup.

## 4. Query Execution (DFS Global IDF + Block-Max WAND)

1. **DFS Stats Phase (default `stats=global`):** Broker scatters `POST /internal/shards/{id}/stats` to collect `(totalDocs, fieldTotalLengths, termDocFreqs)` and sums them into `GlobalCollectionStats`.
2. **Block-Max WAND (`BlockMaxWandScorer`):** For pure top-K disjunctions (`k < 1000`), each term cursor computes an exact block-level BM25 upper bound from `(blockMaxTf, blockMinDocLen, globalAvgdl, globalIdf, fieldBoost)`. Blocks whose sum of upper bounds is strictly `< threshold` are skipped via binary search over the skip table without decompressing postings. Scores are canonicalized to 12 decimal places in `TopKCollector` to eliminate 1-ULP IEEE-754 summation-order drift on exact ties.
3. **Fetch Phase:** Broker merges shard top-K hits and fetches titles + highlighted snippets only for the final `[offset, offset + limit)` page.

## 5. Replication, Failover & Epoch Fencing

- **Writes:** `BrokerWriteRouter` partitions by `Murmur3-32(id) % shardCount`, writes to the primary at `routingTable.epoch()`, then synchronously replicates the `ReplicationBatch` to all in-sync replicas before returning `200 OK`. Failed replicas are dropped from ISR at `epoch + 1`.
- **Failover:** `ClusterControllerService` health-checks nodes every 1 s. After 3 consecutive primary failures (or via `POST /api/v1/admin/shards/{id}/promote`), it promotes a healthy in-sync replica, bumps the epoch, and pushes it to surviving nodes. Any write or replication from the stale primary is rejected with `409 EPOCH_FENCED`.
