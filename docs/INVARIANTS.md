# Sift — System Invariants & Enforcing Tests

Every core invariant in Sift is directly enforced by an automated test in `./mvnw -B test`.

| # | Invariant | Enforcing Test Class & Method |
|---|---|---|
| 1 | **Acknowledged writes survive crashes (0 losses)** across abrupt close, double restart, torn trailing WAL writes, and power-loss simulation at every structural FS op (87 points) + 200 randomized mid-write crash runs. | `DurabilityRegressionTest#testDoubleRestartPreservesUnflushedWrites`, `#testRestartWriteRestart`; `CrashConsistencyTest#testWalReplayAfterAbruptCrash`, `#testTornWriteTruncation`; `FaultInjectionCrashTest#testExhaustiveCrashPointEnumeration`, `#testRandomizedCrashTrials` |
| 2 | **Manifest updates are atomic:** a reader never observes a partial flush, partial merge, or half-written deletion bitmap. | `FaultInjectionCrashTest#testExhaustiveCrashPointEnumeration` |
| 3 | **Deleted & updated documents never reappear or duplicate** across refreshes, merges, or restarts. | `DurabilityRegressionTest#testUpdateAcrossSegmentsShowsOnlyLatest`, `#testDeleteSurvivesSubsequentRefreshAndRestart`, `#testDeleteThenReAddShowsOnlyNewVersion`; `MergeTest` |
| 4 | **Checksum corruption is detected, never silently served.** | `DiskSegmentTest#testBitFlipChecksumDetection` |
| 5 | **Exclusive directory ownership:** two engines cannot corrupt the same shard directory concurrently. | `DurabilityRegressionTest#testExclusiveWriteLock` |
| 6 | **Format v2 structural invariants:** posting doc IDs strictly increase across 128-doc blocks, decoded count equals dictionary `df`, dictionary terms are strictly sorted, and skip-pointer `advance()` matches linear scan. | `SegmentFormatPropertyTest#testFormatInvariantsAcrossMultipleBlocks` |
| 7 | **Block-Max WAND equals Exhaustive scoring** (identical top-10 IDs and scores within `1e-9`) across 2,000 randomized Zipfian queries + deletes; DiskShardEngine matches `BruteForceOracleEngine`. | `WandDifferentialTest#testWandEqualsExhaustiveOn2000Queries`, `#testDiskEngineMatchesBruteForceOracle`; `DifferentialCorrectnessTest` |
| 8 | **Single-shard BM25 is invariant to segment splits; distributed DFS global IDF equals single-shard ranking** (identical top-10 IDs and scores within `1e-9` across 200 queries on 3 skewed shards). | `GlobalIdfDifferentialTest#testSegmentLayoutInvariance`, `#testGlobalIdfMatchesSingleShardAndLocalDiverges` |
| 9 | **Synchronous RF=2 replication survives primary failure** (0 acknowledged writes lost in 50 primary-kill trials) and **stale-epoch primaries are fenced (`409 EPOCH_FENCED`)**. | `ReplicationAndFailoverIntegrationTest#test50PrimaryKillTrialsZeroAcknowledgedWriteLoss`; `ReplicationAndEpochFencingTest#testReplicationAndEpochFencing` |
| 10 | **Partial availability under shard failure:** scatter-gather returns results from healthy shards with `partial=true` and `shardsFailed > 0`. | `BrokerScatterGatherTest` |
