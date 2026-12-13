package io.sift.broker.service;

import io.sift.analysis.StandardAnalyzer;
import io.sift.broker.client.ShardCircuitBreaker;
import io.sift.broker.client.ShardClient;
import io.sift.broker.cluster.ClusterRoutingTable;
import io.sift.broker.model.DistributedSearchResult;
import io.sift.engine.Hit;
import io.sift.query.BooleanClause;
import io.sift.query.BooleanQuery;
import io.sift.query.PhraseQuery;
import io.sift.query.Query;
import io.sift.query.QueryParser;
import io.sift.query.TermQuery;
import io.sift.rank.GlobalCollectionStats;
import io.sift.rank.TopKCollector;
import io.sift.rpc.ShardRpc;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Scatter-gather distributed query engine implementing Query-then-Fetch (Section 6.3, FR-RES-4).
 */
public final class BrokerScatterGather {

    private final ClusterRoutingTable routingTable;
    private final ShardClient shardClient;
    private final ShardCircuitBreaker circuitBreaker;
    private final QueryParser queryParser;
    private final Duration queryTimeout;
    private final ExecutorService virtualThreadExecutor;

    public BrokerScatterGather(ClusterRoutingTable routingTable, ShardClient shardClient) {
        this(routingTable, shardClient, Duration.ofSeconds(2));
    }

    public BrokerScatterGather(ClusterRoutingTable routingTable, ShardClient shardClient, Duration queryTimeout) {
        this.routingTable = Objects.requireNonNull(routingTable);
        this.shardClient = Objects.requireNonNull(shardClient);
        this.circuitBreaker = new ShardCircuitBreaker();
        this.queryTimeout = queryTimeout != null ? queryTimeout : Duration.ofSeconds(2);
        this.queryParser = new QueryParser(new StandardAnalyzer());
        this.virtualThreadExecutor = Executors.newVirtualThreadPerTaskExecutor();
    }

    public ShardCircuitBreaker circuitBreaker() {
        return circuitBreaker;
    }

    public DistributedSearchResult search(String queryString, int offset, int limit) {
        return search(queryString, offset, limit, true);
    }

    public DistributedSearchResult search(String queryString, int offset, int limit, boolean useGlobalStats) {
        long startTime = System.nanoTime();

        // 1. Validate and parse query once
        Query query = queryParser.parse(queryString);
        Set<String> queryTerms = extractQueryTerms(query);

        int targetK = offset + limit;
        int shardCount = routingTable.shardCount();
        long currentEpoch = routingTable.epoch();

        // 1b. Optional DFS global statistics phase (default ON for cross-shard BM25 comparability)
        ShardRpc.GlobalStatsPayload globalStatsPayload = null;
        if (useGlobalStats) {
            globalStatsPayload = gatherGlobalStats(queryString, shardCount, currentEpoch);
        }

        AtomicInteger shardsQueried = new AtomicInteger(0);
        AtomicInteger shardsSucceeded = new AtomicInteger(0);
        AtomicInteger shardsFailed = new AtomicInteger(0);
        AtomicLong totalMatches = new AtomicLong(0);

        List<CompletableFuture<ShardRpc.QueryResponse>> futures = new ArrayList<>();
        final ShardRpc.GlobalStatsPayload statsToSend = globalStatsPayload;

        // 2. Scatter phase (Query Phase)
        for (int shardId = 0; shardId < shardCount; shardId++) {
            final int sId = shardId;
            shardsQueried.incrementAndGet();

            CompletableFuture<ShardRpc.QueryResponse> future = CompletableFuture.supplyAsync(() -> {
                ClusterRoutingTable.ShardRoute route = routingTable.getRoute(sId);
                if (route == null) {
                    shardsFailed.incrementAndGet();
                    return null;
                }

                ShardRpc.QueryRequest req = new ShardRpc.QueryRequest(queryString, targetK, currentEpoch, statsToSend);

                // Try primary first (unless circuit breaker is OPEN)
                if (circuitBreaker.allowRequest(route.primaryUrl())) {
                    try {
                        ShardRpc.QueryResponse resp = shardClient.queryShard(route.primaryUrl(), sId, req, queryTimeout);
                        circuitBreaker.recordSuccess(route.primaryUrl());
                        shardsSucceeded.incrementAndGet();
                        return resp;
                    } catch (Exception ePrimary) {
                        circuitBreaker.recordFailure(route.primaryUrl());
                    }
                }
                // Failover / hedged retry to replica if available (Section 6.3, 7.5)
                for (String replicaUrl : route.replicaUrls()) {
                    if (!circuitBreaker.allowRequest(replicaUrl)) continue;
                    try {
                        ShardRpc.QueryResponse resp = shardClient.queryShard(replicaUrl, sId, req, queryTimeout);
                        circuitBreaker.recordSuccess(replicaUrl);
                        shardsSucceeded.incrementAndGet();
                        return resp;
                    } catch (Exception ignored) {
                        circuitBreaker.recordFailure(replicaUrl);
                    }
                }
                shardsFailed.incrementAndGet();
                return null;
            }, virtualThreadExecutor);

            futures.add(future);
        }

        // Wait for all shard query futures
        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();

        // 3. Broker Top-K Heap Merge
        TopKCollector collector = new TopKCollector(targetK);
        Map<String, Integer> docToOwningShard = new HashMap<>();

        for (CompletableFuture<ShardRpc.QueryResponse> f : futures) {
            ShardRpc.QueryResponse resp = f.join();
            if (resp != null) {
                totalMatches.addAndGet(resp.totalHits());
                for (ShardRpc.DocScore hit : resp.hits()) {
                    collector.collect(resp.shardId(), hit.id(), hit.score());
                    docToOwningShard.put(hit.id(), resp.shardId());
                }
            }
        }

        List<TopKCollector.ScoredDoc> mergedTopDocs = collector.topDocs();

        // 4. Fetch phase (Query-then-Fetch: only fetch snippets for the final page [offset, offset + limit))
        int start = Math.min(offset, mergedTopDocs.size());
        int end = Math.min(start + limit, mergedTopDocs.size());
        List<TopKCollector.ScoredDoc> pageDocs = mergedTopDocs.subList(start, end);

        // Group by owning shard to batch fetch
        Map<Integer, List<String>> shardToDocIds = new HashMap<>();
        for (TopKCollector.ScoredDoc sd : pageDocs) {
            int owningShard = docToOwningShard.getOrDefault(sd.externalId(), 0);
            shardToDocIds.computeIfAbsent(owningShard, k -> new ArrayList<>()).add(sd.externalId());
        }

        Map<String, ShardRpc.FetchedDoc> fetchedDetails = new HashMap<>();
        List<CompletableFuture<Void>> fetchFutures = new ArrayList<>();

        for (Map.Entry<Integer, List<String>> entry : shardToDocIds.entrySet()) {
            int sId = entry.getKey();
            List<String> docIds = entry.getValue();

            CompletableFuture<Void> ff = CompletableFuture.runAsync(() -> {
                ClusterRoutingTable.ShardRoute route = routingTable.getRoute(sId);
                if (route == null) return;
                try {
                    ShardRpc.FetchRequest freq = new ShardRpc.FetchRequest(docIds, queryTerms);
                    ShardRpc.FetchResponse fresp = shardClient.fetchDocs(route.primaryUrl(), sId, freq, queryTimeout);
                    synchronized (fetchedDetails) {
                        for (ShardRpc.FetchedDoc fd : fresp.documents()) {
                            fetchedDetails.put(fd.id(), fd);
                        }
                    }
                } catch (Exception e) {
                    // Fallback to replica on fetch failure
                    for (String repUrl : route.replicaUrls()) {
                        try {
                            ShardRpc.FetchRequest freq = new ShardRpc.FetchRequest(docIds, queryTerms);
                            ShardRpc.FetchResponse fresp = shardClient.fetchDocs(repUrl, sId, freq, queryTimeout);
                            synchronized (fetchedDetails) {
                                for (ShardRpc.FetchedDoc fd : fresp.documents()) {
                                    fetchedDetails.put(fd.id(), fd);
                                }
                            }
                            return;
                        } catch (Exception ignored) {
                        }
                    }
                }
            }, virtualThreadExecutor);

            fetchFutures.add(ff);
        }

        CompletableFuture.allOf(fetchFutures.toArray(new CompletableFuture[0])).join();

        // 5. Build final distributed search result
        List<Hit> finalHits = new ArrayList<>();
        for (TopKCollector.ScoredDoc sd : pageDocs) {
            ShardRpc.FetchedDoc fd = fetchedDetails.get(sd.externalId());
            String title = fd != null ? fd.title() : "";
            String snippet = fd != null ? fd.snippet() : "";
            finalHits.add(new Hit(sd.externalId(), sd.score(), title, snippet));
        }

        long tookMs = (System.nanoTime() - startTime) / 1_000_000;
        boolean isPartial = shardsFailed.get() > 0;

        return new DistributedSearchResult(
            finalHits,
            totalMatches.get(),
            tookMs,
            shardsQueried.get(),
            shardsSucceeded.get(),
            shardsFailed.get(),
            isPartial,
            offset,
            limit
        );
    }

    private ShardRpc.GlobalStatsPayload gatherGlobalStats(String queryString, int shardCount, long currentEpoch) {
        List<CompletableFuture<ShardRpc.TermStatsResponse>> statsFutures = new ArrayList<>();
        for (int shardId = 0; shardId < shardCount; shardId++) {
            final int sId = shardId;
            statsFutures.add(CompletableFuture.supplyAsync(() -> {
                ClusterRoutingTable.ShardRoute route = routingTable.getRoute(sId);
                if (route == null) return null;
                ShardRpc.TermStatsRequest req = new ShardRpc.TermStatsRequest(queryString, currentEpoch);
                try {
                    return shardClient.collectStats(route.primaryUrl(), sId, req, queryTimeout);
                } catch (Exception ePrimary) {
                    for (String replicaUrl : route.replicaUrls()) {
                        try {
                            return shardClient.collectStats(replicaUrl, sId, req, queryTimeout);
                        } catch (Exception ignored) {
                        }
                    }
                    return null;
                }
            }, virtualThreadExecutor));
        }

        CompletableFuture.allOf(statsFutures.toArray(new CompletableFuture[0])).join();

        List<GlobalCollectionStats> parts = new ArrayList<>();
        for (CompletableFuture<ShardRpc.TermStatsResponse> f : statsFutures) {
            ShardRpc.TermStatsResponse r = f.join();
            if (r != null) {
                parts.add(new GlobalCollectionStats(r.totalDocs(), r.fieldTotalLengths(), r.termDocFreqs()));
            }
        }
        if (parts.isEmpty()) {
            return null;
        }
        GlobalCollectionStats merged = GlobalCollectionStats.merge(parts);
        return new ShardRpc.GlobalStatsPayload(merged.totalDocs(), merged.fieldTotalLengths(), merged.termDocFreqs());
    }

    private Set<String> extractQueryTerms(Query query) {
        Set<String> terms = new HashSet<>();
        collectTerms(query, terms);
        return terms;
    }

    private void collectTerms(Query query, Set<String> out) {
        if (query instanceof TermQuery tq) {
            out.add(tq.term());
        } else if (query instanceof PhraseQuery pq) {
            out.addAll(pq.terms());
        } else if (query instanceof BooleanQuery bq) {
            for (BooleanClause clause : bq.clauses()) {
                if (clause.occur() != BooleanClause.Occur.MUST_NOT) {
                    collectTerms(clause.query(), out);
                }
            }
        }
    }
}
