# Repository Index

## Core Engine (`sift-core/src/main/java/io/sift/`)
- `engine/DiskShardEngine.java` — Main durable shard engine (WAL generations, segments, LiveDocs, WAND/exhaustive search, explain, orphan cleanup, write.lock)
- `engine/ExplainResult.java` — Per-term BM25 explanation DTO
- `storage/fs/{FileSystem,StandardFileSystem,FaultInjectingFileSystem}.java` — Buffered FS + power-loss fault injection
- `storage/wal/{WALWriter,WALReader,WALRecord,SyncPolicy}.java` — Append-only CRC32 WAL + in-place truncate
- `storage/manifest/{Manifest,ManifestManager}.java` — Atomic manifest v2 (`delGen` support)
- `storage/segment/{DiskSegmentWriter,DiskSegmentReader,LiveDocs,SegmentMetadata,CodecUtil}.java` — Format v2 (128-doc skip blocks, lazy `.pos`, sorted `.dict`, `.ids`, `_del_<gen>.bits`)
- `storage/merge/{TieredMergePolicy,SegmentMerger}.java` — Tiered merge reclaiming deleted docs
- `rank/{BM25Scorer,BlockMaxWandScorer,PostingsCursor,CollectionStats,GlobalCollectionStats,ScoringMode,TopKCollector}.java`
- `query/{QueryParser,Query,TermQuery,PhraseQuery,BooleanQuery,NotQuery}.java`
- `analysis/{StandardAnalyzer,PorterStemmer,StopWords}.java`

## Services
- `sift-node/src/main/java/io/sift/node/{service/ShardEngineService,controller/SearchApiController,dto/StatsResponse}.java`
- `sift-broker/src/main/java/io/sift/broker/{SiftBrokerApplication,cluster/ClusterRoutingTable,client/ShardClient,client/ShardCircuitBreaker,service/BrokerScatterGather,service/BrokerWriteRouter,service/ClusterControllerService,service/TokenBucketRateLimiter,controller/BrokerApiController,config/BrokerWebConfig}.java`

## Benchmarks, Playground, Deploy & Docs
- `sift-benchmarks/src/main/java/io/sift/benchmark/{BeirDatasetLoader,FullEvaluationCli,LuceneEngineWrapper}.java`
- `bench/{run-all.sh,RESULTS.md,scripts/fetch_beir.sh,analysis/plot.py,results/latest.json}`
- `web/src/{app/page.tsx,app/cluster/page.tsx,app/chaos/page.tsx,app/benchmarks/page.tsx,app/architecture/page.tsx,app/api/sift/[...path]/route.ts,lib/siftApi.ts}`
- `Dockerfile`, `docker-compose.yml`, `deploy/{Caddyfile,bootstrap-ubuntu.sh,seed.sh,smoke.sh}`, `.github/workflows/{ci,nightly}.yml`
- `README.md`, `CODEOWNERS`, `docs/{AUDIT,ARCHITECTURE,GUARANTEES,INVARIANTS,INTERVIEW_NOTES,RESUME,DEMO,HANDOFF,PROGRESS}.md`, `docs/adr/0001-design-decisions.md`
