# Known Issues & Explicit Limitations

- **No consensus (single controller):** Automatic replica promotions pause while the broker is down.
- **No automated replica catch-up:** A fenced primary or dropped replica must be re-seeded or copied manually to rejoin ISR.
- **Merge memory:** `SegmentMerger` loads live documents into heap rather than streaming k-way posting merges; caps comfortable single-laptop corpus around 100k–250k docs.
- **Deleted docs in BM25 stats until merge:** Matches Lucene behavior; tombstoned docs contribute to `N`/`df`/`avgdl` until reclaimed by merge.
- **Fixed shard count:** `Murmur3-32(id) % shardCount` requires reindexing to change shard count.
- **1 GB Azure `B1s` tuning:** Default `docker-compose.yml` uses `-Xmx384m` per node; on a 1 GB RAM VM, add a 2 GB swapfile and lower `-Xmx` to `160m`.
