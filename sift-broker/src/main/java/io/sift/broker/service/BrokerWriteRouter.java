package io.sift.broker.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.sift.broker.client.ShardClient;
import io.sift.broker.cluster.ClusterRoutingTable;
import io.sift.rpc.dto.BulkIndexRequest;
import io.sift.rpc.dto.BulkIndexResponse;
import io.sift.rpc.dto.DocumentDto;

import java.io.IOException;
import java.net.http.HttpResponse;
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
 * Handles write-path routing by partitioning documents across shard primaries (Section 6.2).
 */
public final class BrokerWriteRouter {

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

        // 2. Dispatch sub-batches in parallel to shard primaries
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
        String json = mapper.writeValueAsString(doc);
        return shardClient.putDocument(route.primaryUrl(), docId, json, routingTable.epoch(), bearerToken);
    }

    public HttpResponse<String> routeDelete(String docId, String bearerToken) throws IOException, InterruptedException {
        int shardId = routingTable.getShardIdForDoc(docId);
        ClusterRoutingTable.ShardRoute route = routingTable.getRoute(shardId);
        if (route == null) {
            throw new IOException("No route found for shard " + shardId);
        }
        return shardClient.deleteDocument(route.primaryUrl(), docId, routingTable.epoch(), bearerToken);
    }
}
