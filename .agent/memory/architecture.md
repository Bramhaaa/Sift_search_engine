# Architecture Summary

## Modules
- `sift-core` (`@human-owned`, zero Spring/Lucene): `io.sift.analysis`, `index`, `model`, `query`, `rank`, `highlight`, `storage.{codec,fs,manifest,merge,segment,wal}`, `engine`, `rpc`.
- `sift-node` (Spring Boot 3): wraps one `DiskShardEngine` (`ShardEngineService`, `SearchApiController`), exposes `/api/v1/{search,documents,index/bulk,refresh,force-merge,stats,explain}`, `/api/v1/internal/shards/{id}/{stats,query,fetch,replicate,epoch}`, `/api/v1/internal/chaos/{kill,restart}` (demo mode only), and `/actuator/prometheus`.
- `sift-broker` (Spring Boot 3): stateless scatter-gather + embedded controller (`ClusterRoutingTable`, `BrokerScatterGather`, `BrokerWriteRouter`, `ClusterControllerService`, `ShardClient`, `ShardCircuitBreaker`, `TokenBucketRateLimiter`, `BrokerApiController`, `BrokerWebConfig`).
- `sift-benchmarks`: `BeirDatasetLoader`, `LuceneEngineWrapper`, `FullEvaluationCli`, `BenchmarkRunner`, `SyntheticCorpusGenerator`.
- `web/`: Next.js 15 App Router playground (`/`, `/cluster`, `/chaos`, `/benchmarks`, `/architecture`, `/api/sift/[...path]` proxy with 2 s timeout + automatic Replay Mode fallback).

## Key Paths
- **Write path:** Client → `BrokerWriteRouter` (Murmur3-32 % N) → Primary WAL append+fsync (`X-Sift-Epoch`) → synchronous `ReplicationBatch` to all in-sync replicas → ack `200 OK`. `refresh()` flushes write buffer + dirty `LiveDocs` bitmaps → atomic manifest swap → rolls WAL & deletes covered WAL files.
- **Read path:** Client → `BrokerScatterGather` → Phase 1 DFS `/stats` (default) → Phase 2 `/query` (`BlockMaxWandScorer` on 128-doc skip blocks over ref-counted segment + `LiveDocs` snapshots) → broker min-heap merge → Phase 3 `/fetch` titles & snippets for final page.
- **Deploy:** `Dockerfile` (multi-stage Maven → Temurin 21 JRE), `docker-compose.yml` (4 shard nodes + broker + Caddy TLS), `deploy/{Caddyfile,bootstrap-ubuntu.sh,seed.sh,smoke.sh}`.
