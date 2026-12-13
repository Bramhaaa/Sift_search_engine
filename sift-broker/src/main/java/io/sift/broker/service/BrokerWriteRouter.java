package io.sift.broker.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.sift.broker.client.ShardClient;
import io.sift.broker.cluster.ClusterRoutingTable;
import io.sift.rpc.ShardRpc;
import io.sift.rpc.dto.BulkIndexRequest;
import io.sift.rpc.dto.BulkIndexResponse;
import io.sift.rpc.dto.DocumentDto;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Handles write-path routing by partitioning documents across shard primaries
 * and synchronously replicating to every in-sync replica before acknowledging (Section 6.2).
 */
public final class BrokerWriteRouter {

    private static final Duration REPLICATION_TIMEOUT = Duration.ofSeconds(3);

    private final ClusterRoutingTable routingTable;
    private final ShardClient shardClient;
    private final ObjectMapper mapper = new ObjectMapper();
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public BrokerWriteRouter(ClusterRoutingTable routingTable, ShardClient shardClient) {
        this.routingTable = Objects.requireNonNull(routingTable);
        this.shardClient = Objects.requireNonNull(shardClient);
    }

    public BulkIndexResponse routeBulk(BulkIndexRequest request, String bearerToken) {
        long startTime = System.nanoTime();

        // 1. Partition documents by owning shard
        Map<Integer, List<DocumentDto>> partitionedDocs = new HashMap<>();
        for (DocumentDto doc : request.documents()) {
            int shardId = routingTable.getShardIdForDoc(doc.id());
            partitionedDocs.computeIfAbsent(shardId, k -> new ArrayList<>()).add(doc);
        }

        List<BulkIndexResponse.ItemResult> allResults = Collections.synchronizedList(new ArrayList<>());
        List<CompletableFuture<Void>> futures = new ArrayList<>();
        long currentEpoch = routingTable.epoch();

        // 2. Dispatch sub-batches in parallel to shard primaries, then synchronously replicate to in-sync replicas
        for (Map.Entry<Integer, List<DocumentDto>> entry : partitionedDocs.entrySet()) {
            int shardId = entry.getKey();
            List<DocumentDto> subBatch = entry.getValue();

            CompletableFuture<Void> future = CompletableFuture.runAsync(() -> {
                ClusterRoutingTable.ShardRoute route = routingTable.getRoute(shardId);
                if (route == null) {
                    for (DocumentDto d : subBatch) {
                        allResults.add(new BulkIndexResponse.ItemResult(d.id(), "ERROR", -1, "No primary route for shard " + shardId));
                    }
                    return;
                }

                try {
                    String bulkJson = mapper.writeValueAsString(new BulkIndexRequest(subBatch));
                    HttpResponse<String> resp = shardClient.bulkIndex(route.primaryUrl(), bulkJson, currentEpoch, bearerToken);
                    if (resp.statusCode() == 200) {
                        BulkIndexResponse shardResp = mapper.readValue(resp.body(), BulkIndexResponse.class);
                        // Synchronously replicate committed docs to all in-sync replicas
                        if (!route.replicaUrls().isEmpty()) {
                            replicateToInSyncReplicas(shardId, route, currentEpoch, subBatch, List.of());
                        }
                        allResults.addAll(shardResp.items());
                    } else {
                        for (DocumentDto d : subBatch) {
                            allResults.add(new BulkIndexResponse.ItemResult(d.id(), "ERROR", -1, "Shard error: " + resp.statusCode()));
                        }
                    }
                } catch (Exception e) {
                    for (DocumentDto d : subBatch) {
                        allResults.add(new BulkIndexResponse.ItemResult(d.id(), "ERROR", -1, e.getMessage()));
                    }
                }
            }, executor);

            futures.add(future);
        }

        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
        long tookMs = (System.nanoTime() - startTime) / 1_000_000;
        return new BulkIndexResponse(allResults, tookMs);
    }

    public HttpResponse<String> routePut(String docId, DocumentDto doc, String bearerToken) throws IOException, InterruptedException {
        int shardId = routingTable.getShardIdForDoc(docId);
        ClusterRoutingTable.ShardRoute route = routingTable.getRoute(shardId);
        if (route == null) {
            throw new IOException("No route found for shard " + shardId);
        }
        long currentEpoch = routingTable.epoch();
        String json = mapper.writeValueAsString(doc);
        HttpResponse<String> resp = shardClient.putDocument(route.primaryUrl(), docId, json, currentEpoch, bearerToken);
        if (resp.statusCode() == 200 && !route.replicaUrls().isEmpty()) {
            DocumentDto withId = new DocumentDto(docId, doc.title(), doc.body(), doc.fields());
            replicateToInSyncReplicas(shardId, route, currentEpoch, List.of(withId), List.of());
        }
        return resp;
    }

    public HttpResponse<String> routeDelete(String docId, String bearerToken) throws IOException, InterruptedException {
        int shardId = routingTable.getShardIdForDoc(docId);
        ClusterRoutingTable.ShardRoute route = routingTable.getRoute(shardId);
        if (route == null) {
            throw new IOException("No route found for shard " + shardId);
        }
        long currentEpoch = routingTable.epoch();
        HttpResponse<String> resp = shardClient.deleteDocument(route.primaryUrl(), docId, currentEpoch, bearerToken);
        if (resp.statusCode() == 200 && !route.replicaUrls().isEmpty()) {
            replicateToInSyncReplicas(shardId, route, currentEpoch, List.of(), List.of(docId));
        }
        return resp;
    }

    public void refreshAllShards(String bearerToken) {
        List<CompletableFuture<Void>> futures = new ArrayList<>();
        for (ClusterRoutingTable.ShardRoute route : routingTable.allRoutes().values()) {
            for (String url : route.allNodeUrls()) {
                futures.add(CompletableFuture.runAsync(() -> {
                    try {
                        shardClient.refreshNode(url, bearerToken, REPLICATION_TIMEOUT);
                    } catch (Exception ignored) {
                    }
                }, executor));
            }
        }
        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
    }

    private void replicateToInSyncReplicas(
        int shardId,
        ClusterRoutingTable.ShardRoute route,
        long epoch,
        List<DocumentDto> puts,
        List<String> deletes
    ) {
        ShardRpc.ReplicationBatch batch = new ShardRpc.ReplicationBatch(shardId, epoch, puts, deletes, 0L, 0L);
        List<CompletableFuture<Void>> repFutures = new ArrayList<>();
        for (String replicaUrl : route.replicaUrls()) {
            repFutures.add(CompletableFuture.runAsync(() -> {
                try {
                    HttpResponse<String> repResp = shardClient.replicateBatch(replicaUrl, shardId, batch, REPLICATION_TIMEOUT);
                    if (repResp.statusCode() != 200) {
                        dropAndFence(shardId, route.primaryUrl(), replicaUrl);
                    }
                } catch (Exception e) {
                    dropAndFence(shardId, route.primaryUrl(), replicaUrl);
                }
            }, executor));
        }
        CompletableFuture.allOf(repFutures.toArray(new CompletableFuture[0])).join();
    }

    private void dropAndFence(int shardId, String primaryUrl, String failedReplicaUrl) {
        long newEpoch = routingTable.dropReplicaFromInSync(shardId, failedReplicaUrl);
        try {
            shardClient.pushEpoch(primaryUrl, shardId, newEpoch, REPLICATION_TIMEOUT);
        } catch (Exception ignored) {
        }
    }
}
