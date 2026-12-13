# Sift — Progress Log

## Phase 0: Audit (Completed 2026-12-13)
- Audited full repository at commit `b9b8fea` (~8.8k LOC Java across 4 Maven modules).
- Ran baseline `./mvnw test`: **139 tests, 0 failures** (75 stemmer vectors, 4 deterministic crash tests, 2 tiny in-memory differential tests).
- Reproduced 6 critical/high correctness & durability bugs empirically:
  1. WAL reopen truncates `wal.log` -> data loss on 2nd restart, `CorruptIndexException` on 3rd.
  2. WAL torn-tail repair deletes and rewrites `wal.log` (not crash-safe).
  3. Updates show 2 versions across segments.
  4. Deletes resurrect after refresh + restart.
  5. Delete + re-add shows 2 versions.
  6. Per-segment IDF + hardcoded `avgdl = 100.0` causes score to change from 1.157 to 0.223 depending on segment layout.
- Recorded full audit in [docs/AUDIT.md](AUDIT.md) and marked core engine packages `@human-owned` in `CODEOWNERS`.
- Next: Phase 1a (Durability fixes).

## Phase 1: Engine Correctness & Honesty (Completed 2026-12-13)
- **1a Durability (`693e5c1`):** Fixed WAL reopen truncation (`openAppend`), atomic in-place torn-tail truncation (`truncate`), WAL generations & cleanup after refresh, persistent versioned `LiveDocs` deletion bitmaps (`_N_del_<gen>.bits`), `.ids` external ID map, orphan file cleanup, exclusive `write.lock`, and buffered `FileChannel` reads. Added 7 permanent regression tests (`DurabilityRegressionTest`).
- **1b Scoring & Global DFS IDF (`1433670`):** Replaced per-segment IDF + hardcoded `avgdl=100` with shard-wide `CollectionStats` and default broker DFS global IDF (`?stats=global|local`). Verified 200 random queries across 3 skewed shards match single-shard within `1e-9` (`GlobalIdfDifferentialTest`).
- **1c Postings v2 & Block-Max WAND (`f19faf8`):** Upgraded on-disk format to v2 with 128-doc delta+VByte blocks, skip tables storing `(lastDocId, blockOffset, maxTf, minDocLen)`, lazy `.pos` positions, sorted binary-search term dictionary, and `BlockMaxWandScorer`. Verified 2,000/2,000 random queries match exhaustive identically (`WandDifferentialTest`) + format invariants (`SegmentFormatPropertyTest`).
- **1d Replication & Guarantees (`c24d00c`):** Wired config-driven shard routing, Murmur3-32 partitioning, synchronous primary-backup replication, broker-driven health checks + automatic/manual replica promotion with epoch push, 50 primary-kill failover trials with 0 lost writes (`ReplicationAndFailoverIntegrationTest`), and `docs/GUARANTEES.md`.
- **1e–1f Crash Harness & Resilience:** Built `FaultInjectionCrashTest` with power-loss simulation (87 structural FS fault points + 200 randomized mid-write crash trials in CI; 4,076 byte-level fault points verified in full sweep; 0 lost writes), per-node `ShardCircuitBreaker`, per-IP `TokenBucketRateLimiter`, and query/paging bounds.
- **Test suite:** **154 tests, 0 failures** (`./mvnw -B test`, 42 s).
- Next: Phase 2 (BEIR real-world relevance + scale benchmarks).

## Phase 2: Real-World Evaluation (Completed 2026-12-13, `ab3f66d`)
- Downloaded BEIR SciFact (5,183 docs, 300 judged queries) and NFCorpus (3,633 docs, 323 judged queries).
- Measured real qrels nDCG@10 vs. Apache Lucene 9.11.1: SciFact **0.6260 vs 0.6328 (98.9%)**, NFCorpus **0.3180 vs 0.3142 (101.2%)**.
- Measured 25k-doc scale: Sift WAND p50 **1.48 ms** / p99 **8.93 ms** (40% lower p99 than Exhaustive's 14.88 ms), index size **10.74 MB** (**1.41×** Lucene's 7.64 MB).
- Measured 1→2→4 shard scaling: 2.12 → 1.43 → 0.98 ms p50; DFS global-IDF overhead `+0.08 ms` p50 on 4 shards.
- Committed `bench/results/latest.json`, `bench/RESULTS.md`, and 3 matplotlib charts.

## Phase 3: API & Observability (Completed 2026-12-13, `eded194`)
- Added `/api/v1/explain`, `/api/v1/doc/{id}`, `/api/v1/cluster`, Prometheus `/actuator/prometheus`, OpenAPI `/swagger-ui.html`, `X-Request-Id` MDC propagation, CORS, and safe demo chaos endpoints (with 90 s auto-heal and real WAL replay on restart).

## Phase 4: Web Playground (Completed 2026-12-13, `3d8cec1`)
- Built Next.js 15 + TypeScript + Tailwind playground in `web/` with Search + Explain drawer, Cluster topology, Chaos Lab, Benchmarks (from real JSON), Architecture walkthrough, OG image, dark/light mode, and automatic Replay Mode fallback. Verified `tsc --noEmit` + `next build`.

## Phase 5: Deployment & CI (Completed 2026-12-13, `cda3d16`)
- Added multi-stage `Dockerfile`, 4-node + broker + Caddy `docker-compose.yml`, `deploy/` scripts (`bootstrap-ubuntu.sh`, `seed.sh`, `smoke.sh`), and GitHub Actions (`ci.yml`, `nightly.yml`).

## Phase 6: Documentation & Handoff (Completed 2026-12-13)
- Wrote `README.md`, `docs/ARCHITECTURE.md`, `docs/INVARIANTS.md`, `docs/adr/0001-design-decisions.md`, `docs/INTERVIEW_NOTES.md`, `docs/RESUME.md`, `docs/DEMO.md`, and `docs/HANDOFF.md`.
