# Sift — Interview Preparation Notes

Concise, honest answers to the hardest questions an interviewer can ask about each subsystem.

## 1. Storage Engine, WAL & Crash Consistency
- **Q: How do you guarantee zero acknowledged writes are lost on `kill -9`?**
  - Every `index()` / `delete()` appends a CRC32-checksummed record to `wal_<gen>.log` and calls `FileChannel.force(true)` (`SyncPolicy.EVERY_REQUEST`) before returning. On restart, `DiskShardEngine` loads the latest valid `manifest_<gen>`, replays all WAL records with `seqNo > coveredSeqNo`, and repairs any torn trailing record via a single atomic `FileChannel.truncate(lastValidOffset)` + `force(true)`. Enforced by `FaultInjectionCrashTest` across 87 structural + 4,076 byte-level fault points and 200 randomized power-loss trials (0 losses).
- **Q: Why immutable segments instead of updating postings in place?**
  - Immutable segments give lock-free reads via reference-counted snapshots, sequential disk writes, and trivial crash recovery (an unreferenced segment is just deleted as an orphan). The cost is write amplification during tiered background merges and tombstoned deletes (`_N_del_<gen>.bits`) that consume space until merge.
- **Q: How do you handle updates and deletes without mutating segments?**
  - Each segment writes an `.ids` map (`externalId -> localDocId`). On update or delete, we mark the old `localDocId` in the owning segment's immutable `LiveDocs` bitset. On `refresh()`, dirty bitsets are written to `<seg>_del_<delGen+1>.bits` and swapped atomically in `manifest_<gen+1>`. Merges drop deleted docs and reclaim disk space.

## 2. Ranking, BM25 & Block-Max WAND
- **Q: Why did you add a DFS global statistics phase? Isn't an extra round trip expensive?**
  - Without global stats, each shard computes BM25 IDF from its own local `N`, `df`, and `avgdl`, so scores aren't comparable across shards (especially when documents aren't uniformly distributed). Our `GlobalIdfDifferentialTest` proves DFS matches single-shard ranking identically (within `1e-9` across 200 queries on 3 skewed shards) while local IDF diverges. On 4 shards, the DFS round trip adds `+0.08 ms` p50 in-process (and in production at 10× scale, you'd cache term DFs at the broker and refresh periodically).
- **Q: How does Block-Max WAND guarantee exact top-K results?**
  - BM25 is monotonically increasing in `tf` and monotonically decreasing in `docLen`. Each 128-doc block stores `(maxTf, minDocLen)`, giving a mathematically sound upper bound for any `idf`/`avgdl` at query time. We only prune when `blockUb + 1e-12 < threshold` (strictly less than), never dropping ties. Differential tests verify **2,000/2,000** random queries match exhaustive scoring identically while cutting p99 latency by **40%** (14.88 ms → 8.93 ms on 25k docs).
- **Q: Why did you catch a floating-point tie bug during WAND testing?**
  - Exhaustive scoring summed `(title1 + body1) + (title2 + body2)` while WAND summed `((title1 + body1) + title2) + body2` — differing by 1 ULP (`1e-15`) on mathematically tied docs. Canonicalizing scores to 12 decimal places in `TopKCollector` + ordinal tie-breaking made ties 100% deterministic.

## 3. Distributed Systems, Replication & Honest Limits
- **Q: What happens when a primary dies? Did you build Raft?**
  - No Raft/Paxos — I'm explicit about that in `docs/GUARANTEES.md`. Writes use synchronous primary-backup replication: primary fsyncs WAL, then broker replicates synchronously to all in-sync replicas before returning 200. `ClusterControllerService` health-checks nodes every 1 s; after 3 misses it promotes a healthy in-sync replica, bumps the cluster `epoch`, and pushes the new epoch to surviving nodes. If the old primary returns, its stale epoch is rejected with `409 EPOCH_FENCED`.
- **Q: What breaks if the broker/controller itself dies?**
  - Because there is no consensus group, automatic promotions pause while the broker is down. And a failed/fenced node requires re-seeding or manual segment copy to rejoin the in-sync set (no automated incremental catch-up).
- **Q: What breaks first at 10× and 100× scale?**
  - At **10×**: merge memory/bandwidth (currently `SegmentMerger` loads live docs into heap; next step is streaming k-way posting-list merge without re-analyzing text) and JSON serialization overhead (next step: gRPC/Protobuf).
  - At **100×**: fixed shard count (`Murmur3 % N` requires reindexing to grow shards) and single controller (replace with Raft/etcd).

## 4. Benchmarks vs. Apache Lucene 9.11.1
- **Q: Why is Lucene still ~3.5× faster on p50 and 1.4× smaller?**
  - Lucene uses SIMD-accelerated FOR/PFOR bit-packed blocks, `MMapDirectory` (zero-copy off-heap reads), an FST prefix-compressed dictionary, and 20 years of allocation tuning. Sift uses readable VByte blocks, buffered `FileChannel` I/O, and a sorted `String[]` dictionary. On BEIR relevance, Sift matches Lucene at **98.9%** nDCG@10 on SciFact (0.6260 vs 0.6328) and **101.2%** on NFCorpus (0.3180 vs 0.3142), with the ~1% difference explained by classic Porter vs Lucene's Porter2/Snowball stemmer.
