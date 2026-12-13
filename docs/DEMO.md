# Sift — 75-Second Interactive Demo Script

Use this script when walking a recruiter, hiring manager, or interviewer through the live playground.

1. **Search & Global DFS IDF (0:00 – 0:20)**
   - Open `/` (Search). Type `microRNA stem cell` (or click a sample chip).
   - Point out the latency badge, highlighted `<mark>` snippets, and the green `S0 / S1` shard strip.
   - Toggle **Global DFS IDF** vs **Local IDF** to show how scores shift when shards don't share global document frequencies.
2. **BM25 Explain Drawer (0:20 – 0:35)**
   - Click **Explain** on rank #1.
   - Walk through the per-term breakdown: `tf`, `df/N`, `idf`, `docLen/avgDocLen`, `title ×2` boost, and `path=block_max_wand`.
3. **Live Cluster Topology (0:35 – 0:50)**
   - Click **Cluster**. Show the 2 shards × (Primary + In-Sync Replica), routing `epoch`, circuit breaker states, and per-node immutable segment counts.
4. **Chaos & Failover (0:50 – 1:05)**
   - Click **Chaos**. Click **Kill node** on Shard 0 Primary.
   - Show the live probe staying green via replica failover (or kill both copies of Shard 0 to show `PARTIAL (1 shard failed)` instead of a 500 error).
   - Click **Promote replica** to watch `epoch` increment and the old primary become `OUT_OF_SYNC` (fenced).
   - Click **Restart (WAL replay)** and point out the recovery log entry showing replayed WAL records and recovery time.
5. **Honest Benchmarks vs. Lucene (1:05 – 1:15)**
   - Click **Benchmarks** to show real BEIR SciFact (98.9% of Lucene nDCG@10) and NFCorpus (101.2%) relevance alongside honest latency/size gaps vs. Apache Lucene 9.11.1.
