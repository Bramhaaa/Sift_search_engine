package io.sift.broker.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.sift.rpc.ShardRpc;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Objects;

/**
 * HTTP client communicating with shard nodes for scatter-gather queries, fetches, and writes.
 */
public class ShardClient {

    private final HttpClient httpClient;
    private final ObjectMapper mapper;

    public ShardClient() {
        this(HttpClient.newBuilder()
            .connectTimeout(Duration.ofMillis(1000))
            .build(), new ObjectMapper());
    }

    public ShardClient(HttpClient httpClient, ObjectMapper mapper) {
        this.httpClient = Objects.requireNonNull(httpClient);
        this.mapper = Objects.requireNonNull(mapper);
    }

    public ShardRpc.TermStatsResponse collectStats(String nodeUrl, int shardId, ShardRpc.TermStatsRequest request, Duration timeout) throws IOException, InterruptedException {
        String url = nodeUrl + "/api/v1/internal/shards/" + shardId + "/stats";
        String body = mapper.writeValueAsString(request);

        HttpRequest req = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .timeout(timeout)
            .header("Content-Type", "application/json")
            .header("X-Sift-Epoch", String.valueOf(request.epoch()))
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();

        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) {
            throw new IOException("Shard stats failed with status " + resp.statusCode() + ": " + resp.body());
        }

        return mapper.readValue(resp.body(), ShardRpc.TermStatsResponse.class);
    }

    public ShardRpc.QueryResponse queryShard(String nodeUrl, int shardId, ShardRpc.QueryRequest request, Duration timeout) throws IOException, InterruptedException {
        String url = nodeUrl + "/api/v1/internal/shards/" + shardId + "/query";
        String body = mapper.writeValueAsString(request);

        HttpRequest req = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .timeout(timeout)
            .header("Content-Type", "application/json")
            .header("X-Sift-Epoch", String.valueOf(request.epoch()))
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();

        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) {
            throw new IOException("Shard query failed with status " + resp.statusCode() + ": " + resp.body());
        }

        return mapper.readValue(resp.body(), ShardRpc.QueryResponse.class);
    }

    public ShardRpc.FetchResponse fetchDocs(String nodeUrl, int shardId, ShardRpc.FetchRequest request, Duration timeout) throws IOException, InterruptedException {
        String url = nodeUrl + "/api/v1/internal/shards/" + shardId + "/fetch";
        String body = mapper.writeValueAsString(request);

        HttpRequest req = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .timeout(timeout)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();

        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) {
            throw new IOException("Shard fetch failed with status " + resp.statusCode() + ": " + resp.body());
        }

        return mapper.readValue(resp.body(), ShardRpc.FetchResponse.class);
    }

    public HttpResponse<String> putDocument(String nodeUrl, String docId, String jsonPayload, long epoch, String bearerToken) throws IOException, InterruptedException {
        String url = nodeUrl + "/api/v1/documents/" + docId;
        HttpRequest.Builder builder = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .header("Content-Type", "application/json")
            .header("X-Sift-Epoch", String.valueOf(epoch))
            .PUT(HttpRequest.BodyPublishers.ofString(jsonPayload));

        if (bearerToken != null && !bearerToken.isBlank()) {
            builder.header("Authorization", "Bearer " + bearerToken);
        }

        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    public HttpResponse<String> bulkIndex(String nodeUrl, String bulkJson, long epoch, String bearerToken) throws IOException, InterruptedException {
        String url = nodeUrl + "/api/v1/index/bulk";
        HttpRequest.Builder builder = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .header("Content-Type", "application/json")
            .header("X-Sift-Epoch", String.valueOf(epoch))
            .POST(HttpRequest.BodyPublishers.ofString(bulkJson));

        if (bearerToken != null && !bearerToken.isBlank()) {
            builder.header("Authorization", "Bearer " + bearerToken);
        }

        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    public HttpResponse<String> deleteDocument(String nodeUrl, String docId, long epoch, String bearerToken) throws IOException, InterruptedException {
        String url = nodeUrl + "/api/v1/documents/" + docId;
        HttpRequest.Builder builder = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .header("X-Sift-Epoch", String.valueOf(epoch))
            .DELETE();

        if (bearerToken != null && !bearerToken.isBlank()) {
            builder.header("Authorization", "Bearer " + bearerToken);
        }

        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    public HttpResponse<String> replicateBatch(String replicaUrl, int shardId, ShardRpc.ReplicationBatch batch, Duration timeout) throws IOException, InterruptedException {
        String url = replicaUrl + "/api/v1/internal/shards/" + shardId + "/replicate";
        String body = mapper.writeValueAsString(batch);
        HttpRequest req = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .timeout(timeout)
            .header("Content-Type", "application/json")
            .header("X-Sift-Epoch", String.valueOf(batch.epoch()))
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
        return httpClient.send(req, HttpResponse.BodyHandlers.ofString());
    }

    public HttpResponse<String> pushEpoch(String nodeUrl, int shardId, long epoch, Duration timeout) throws IOException, InterruptedException {
        String url = nodeUrl + "/api/v1/internal/shards/" + shardId + "/epoch";
        String body = mapper.writeValueAsString(java.util.Map.of("epoch", epoch));
        HttpRequest req = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .timeout(timeout)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
        return httpClient.send(req, HttpResponse.BodyHandlers.ofString());
    }

    public HttpResponse<String> refreshNode(String nodeUrl, String bearerToken, Duration timeout) throws IOException, InterruptedException {
        String url = nodeUrl + "/api/v1/refresh";
        HttpRequest.Builder builder = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .timeout(timeout)
            .POST(HttpRequest.BodyPublishers.noBody());
        if (bearerToken != null && !bearerToken.isBlank()) {
            builder.header("Authorization", "Bearer " + bearerToken);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    public boolean checkHealth(String nodeUrl, Duration timeout) {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(nodeUrl + "/api/v1/stats"))
                .timeout(timeout)
                .GET()
                .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            return resp.statusCode() == 200;
        } catch (Exception e) {
            return false;
        }
    }

    public HttpResponse<String> getJson(String url, Duration timeout) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .timeout(timeout)
            .GET()
            .build();
        return httpClient.send(req, HttpResponse.BodyHandlers.ofString());
    }

    public HttpResponse<String> postEmpty(String url, Duration timeout) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .timeout(timeout)
            .POST(HttpRequest.BodyPublishers.noBody())
            .build();
        return httpClient.send(req, HttpResponse.BodyHandlers.ofString());
    }
}
