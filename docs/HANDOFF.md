# Sift — Project Handoff

## What Is Done

- **Phase 0 (Audit):** Full codebase audit in [docs/AUDIT.md](AUDIT.md), `@human-owned` markers in `CODEOWNERS`.
- **Phase 1 (Engine Correctness & Honesty):**
  - Durability fixes: `openAppend` WAL, atomic in-place torn-tail truncation, WAL generations + cleanup, persistent versioned `LiveDocs` bitmaps (`_N_del_<gen>.bits`), `.ids` map, orphan cleanup, `write.lock`, buffered `FileChannel` I/O (`DurabilityRegressionTest`).
  - Scoring: shard-wide `CollectionStats` + default broker DFS global IDF (`GlobalIdfDifferentialTest`: 200/200 queries match single-shard within `1e-9`).
  - Query perf: Format v2 (128-doc delta+VByte blocks, skip tables, lazy `.pos`, sorted binary-search `.dict`) + `BlockMaxWandScorer` (`WandDifferentialTest`: 2,000/2,000 queries match exhaustive identically).
  - Replication & guarantees: config-driven routing, Murmur3-32 partitioning, sync primary-backup replication, `ClusterControllerService` health checks + promotion + epoch push (`ReplicationAndFailoverIntegrationTest`: 50/50 primary-kill trials with 0 lost writes), [docs/GUARANTEES.md](GUARANTEES.md).
  - Crash harness & resilience: `FaultInjectionCrashTest` (87 structural + 4,076 byte-level fault points + 200 randomized power-loss trials, 0 lost writes), `ShardCircuitBreaker`, `TokenBucketRateLimiter`, query/paging bounds.
- **Phase 2 (Real-World Evaluation):** BEIR SciFact & NFCorpus download script + loader, `FullEvaluationCli`, matplotlib chart generator, committed `bench/results/latest.json` and [bench/RESULTS.md](../bench/RESULTS.md).
- **Phase 3 (API & Observability):** `/api/v1/explain`, `/api/v1/doc/{id}`, `/api/v1/cluster`, Prometheus `/actuator/prometheus`, OpenAPI `/swagger-ui.html`, `X-Request-Id` MDC propagation, CORS, safe demo chaos endpoints (with 90 s auto-heal and real WAL replay on restart).
- **Phase 4 (Web Playground):** Next.js 15 + TypeScript + Tailwind app in `web/` (Search + Explain drawer, Cluster topology, Chaos Lab, Benchmarks from real JSON, Architecture walkthrough, OG image, dark/light mode, automatic Replay Mode fallback). Verified with `tsc --noEmit` and `next build`.
- **Phase 5 (Deploy & CI):** Multi-stage `Dockerfile`, 4-node + broker + Caddy `docker-compose.yml`, `deploy/bootstrap-ubuntu.sh`, `deploy/seed.sh`, `deploy/smoke.sh`, GitHub Actions `.github/workflows/ci.yml` and `nightly.yml`.
- **Phase 6 (Docs):** `README.md`, `docs/ARCHITECTURE.md`, `docs/INVARIANTS.md`, `docs/GUARANTEES.md`, `docs/adr/0001-design-decisions.md`, `docs/INTERVIEW_NOTES.md`, `docs/RESUME.md`, `docs/DEMO.md`.

## Exact Commands to Run

```bash
# Run all 154 Java tests (unit, differential, replication, crash injection)
./mvnw -B test

# Run nightly 5,000-trial crash stress test
./mvnw -B -pl sift-core test -Dtest=FaultInjectionCrashTest -Dsift.crash.trials=5000

# Reproduce all BEIR + Lucene 9.11.1 benchmarks & PNG charts
./bench/run-all.sh

# Run full 4-node cluster + broker + Caddy locally
docker compose up -d --build
./deploy/seed.sh http://localhost:8080
./deploy/smoke.sh http://localhost:8080

# Run Next.js 15 playground locally
cd web && npm run dev
```

## Manual Steps You Need to Perform (Credentials / Hosting)

1. **Push to GitHub:** Create a repository, `git remote add origin <url> && git push -u origin main`. GitHub Actions (`ci.yml`) will run automatically.
2. **Provision a free Linux VM (e.g., Oracle Cloud Always Free Ampere ARM, 2–4 OCPU, 12–24 GB RAM):**
   - Open ports `80` and `443` in the VM firewall/security list.
   - Point an `A` DNS record (e.g., `api.sift.yourdomain.com`) to the VM's public IP.
   - Clone the repo on the VM and run `sudo ./deploy/bootstrap-ubuntu.sh`.
   - Create `.env` with `SIFT_DOMAIN=api.sift.yourdomain.com`, `SIFT_BEARER_TOKEN=<strong-random-secret>`, `SIFT_DEMO_MODE=true`.
   - Run `docker compose up -d --build && ./deploy/seed.sh http://localhost:8080 && ./deploy/smoke.sh https://api.sift.yourdomain.com`.
3. **Connect `web/` to Vercel:**
   - Import the GitHub repo in Vercel, set **Root Directory** to `web`.
   - Set environment variable `SIFT_API_URL=https://api.sift.yourdomain.com`.
   - Deploy. Even if the VM is ever stopped, the Vercel URL will stay alive in automatic Replay Mode.

## Top 5 Things to Rehearse Before Interviews

1. **The Phase 0 → Phase 1 durability story:** How reopening the WAL truncated it, how deletes resurrected after refresh, and how you fixed both with `openAppend`, atomic `truncate`, persistent `LiveDocs` bitmaps, and verified 0 lost writes across 4,076 fault points.
2. **Block-Max WAND + the 1-ULP IEEE-754 tie bug:** Explain why `(maxTf, minDocLen)` gives a mathematically sound BM25 upper bound for any global IDF, why you prune strictly `< threshold`, and how differential testing caught floating-point summation-order drift on exact ties.
3. **Per-shard vs. DFS Global IDF:** Walk through why skewed shards make local BM25 scores incomparable and how the 2-phase DFS gather fixes it for `+0.08 ms` p50 overhead.
4. **Honest replication & non-consensus limits:** Clearly explain sync RF=2 acks, broker-driven promotion, `409 EPOCH_FENCED` split-brain protection, and what happens if the single broker/controller fails (no Raft).
5. **Honest Lucene comparison:** Explain why Sift hits **98.9%–101.2% of Lucene's nDCG@10** on BEIR SciFact/NFCorpus while Lucene is ~3.5× faster on p50 and 1.4× smaller (FOR/PFOR bit-packing, `MMapDirectory`, FST dictionary).
