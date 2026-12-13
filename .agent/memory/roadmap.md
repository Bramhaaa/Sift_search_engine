# Roadmap

## Completed
- [x] Phase 0: Codebase audit & `@human-owned` CODEOWNERS
- [x] Phase 1: Durability fixes (WAL, LiveDocs, orphans, lock), DFS global IDF, Format v2 + Block-Max WAND, sync replication + epoch fencing, fault-injection crash harness, circuit breaker + rate limiter
- [x] Phase 2: BEIR SciFact & NFCorpus real relevance + 25k-doc Lucene benchmarks & charts
- [x] Phase 3: `/explain`, `/doc/{id}`, `/cluster`, Prometheus metrics, OpenAPI, `X-Request-Id`, safe demo chaos endpoints
- [x] Phase 4: Next.js 15 playground (`web/`) with instant Replay Mode fallback
- [x] Phase 5: Multi-stage Dockerfile, 4-node Docker Compose + Caddy TLS, deploy/seed/smoke scripts, GitHub Actions CI & nightly
- [x] Phase 6: README, ARCHITECTURE, INVARIANTS, GUARANTEES, ADRs, INTERVIEW_NOTES, RESUME, DEMO, HANDOFF

## Next (User / Optional Stretch)
- [ ] Push to GitHub & verify Actions CI
- [ ] Deploy backend to Azure for Students VM + Caddy HTTPS (`.nip.io`)
- [ ] Deploy `web/` to Vercel with `SIFT_API_URL`
- [ ] Stretch: streaming k-way `SegmentMerger`, gRPC internal RPC, 100k Wikipedia scale run
