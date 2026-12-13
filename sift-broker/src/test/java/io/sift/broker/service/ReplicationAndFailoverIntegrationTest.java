package io.sift.broker.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.sift.broker.client.ShardClient;
import io.sift.broker.cluster.ClusterRoutingTable;
import io.sift.engine.DiskShardEngine;
import io.sift.engine.EpochFencedException;
import io.sift.model.Document;
import io.sift.rpc.ShardRpc;
import io.sift.rpc.dto.DocumentDto;
import io.sift.storage.fs.StandardFileSystem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import javax.net.ssl.SSLSession;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Verifies NFR-DUR-2 (0 acknowledged writes lost across 50 primary-kill trials with RF=2),
 * synchronous primary-backup replication, broker-driven promotion, and stale-primary epoch fencing.
 */
class ReplicationAndFailoverIntegrationTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("NFR-DUR-2: 0 acknowledged writes lost across 50 primary-kill trials + stale primary is epoch-fenced")
    void test50PrimaryKillTrialsZeroAcknowledgedWriteLoss() throws Exception {
        var fs = new StandardFileSystem();

        for (int trial = 0; trial < 50; trial++) {
            Path trialDir = tempDir.resolve("trial-" + trial);
            try (var primary = new DiskShardEngine(trialDir.resolve("primary"), fs);
                 var replica = new DiskShardEngine(trialDir.resolve("replica"), fs)) {

                Map<String, DiskShardEngine> nodes = new HashMap<>();
                nodes.put("node://primary", primary);
                nodes.put("node://replica", replica);
                Set<String> killedNodes = new HashSet<>();

                ClusterRoutingTable routing = new ClusterRoutingTable(1);
                routing.setRoute(0, "node://primary", List.of("node://replica"));

                InMemoryClusterClient client = new InMemoryClusterClient(nodes, killedNodes);
                BrokerWriteRouter writer = new BrokerWriteRouter(routing, client);
                ClusterControllerService controller = new ClusterControllerService(routing, client);

                // Write N documents synchronously to primary + in-sync replica
                int docsInTrial = 3 + (trial % 5);
                for (int i = 0; i < docsInTrial; i++) {
                    String id = "t" + trial + "-doc-" + i;
                    DocumentDto dto = new DocumentDto(id, "Title " + i, "replicated consensus payload " + id, Map.of());
                    HttpResponse<String> resp = writer.routePut(id, dto, "tok");
                    assertThat(resp.statusCode()).isEqualTo(200);
                }

                // Kill the primary abruptly!
                killedNodes.add("node://primary");

                // Controller detects 3 missed health checks and promotes replica
                for (int miss = 0; miss < ClusterControllerService.FAILURE_THRESHOLD; miss++) {
                    controller.checkClusterHealth();
                }

                assertThat(routing.getRoute(0).primaryUrl()).isEqualTo("node://replica");
                assertThat(routing.epoch()).isEqualTo(2L);
                assertThat(replica.epoch()).isEqualTo(2L);

                // Refresh promoted replica and verify ALL acknowledged writes survived
                replica.refresh();
                for (int i = 0; i < docsInTrial; i++) {
                    String id = "t" + trial + "-doc-" + i;
                    assertThat(replica.getDocument(id))
                        .as("Trial %d: acknowledged doc %s must survive primary kill", trial, id)
                        .isNotNull();
                }

                // New write at epoch 2 succeeds on promoted primary
                DocumentDto postFailover = new DocumentDto("post-" + trial, "After Failover", "new epoch write", Map.of());
                assertThat(writer.routePut("post-" + trial, postFailover, "tok").statusCode()).isEqualTo(200);

                // Stale primary comes back and tries to send a replication batch with old epoch 1 -> FENCED!
                assertThatThrownBy(() -> replica.applyReplicationBatch(
                    1L,
                    List.of(Document.builder("stale").title("stale").body("stale").build()),
                    List.of()
                )).isInstanceOf(EpochFencedException.class);
            }
        }
    }

    private static final class InMemoryClusterClient extends ShardClient {
        private final Map<String, DiskShardEngine> nodes;
        private final Set<String> killed;
        private final ObjectMapper mapper = new ObjectMapper();

        InMemoryClusterClient(Map<String, DiskShardEngine> nodes, Set<String> killed) {
            this.nodes = nodes;
            this.killed = killed;
        }

        private DiskShardEngine liveNode(String url) throws IOException {
            if (killed.contains(url)) {
                throw new IOException("Node killed: " + url);
            }
            DiskShardEngine eng = nodes.get(url);
            if (eng == null) throw new IOException("Unknown node: " + url);
            return eng;
        }

        @Override
        public HttpResponse<String> putDocument(String nodeUrl, String docId, String jsonPayload, long epoch, String bearerToken) throws IOException {
            DiskShardEngine eng = liveNode(nodeUrl);
            eng.validateEpoch(epoch);
            DocumentDto dto = mapper.readValue(jsonPayload, DocumentDto.class);
            eng.index(Document.builder(docId).title(dto.title()).body(dto.body()).build());
            return okResponse("{\"status\":\"INDEXED\"}");
        }

        @Override
        public HttpResponse<String> replicateBatch(String replicaUrl, int shardId, ShardRpc.ReplicationBatch batch, Duration timeout) throws IOException {
            DiskShardEngine eng = liveNode(replicaUrl);
            List<Document> puts = batch.puts().stream()
                .map(d -> Document.builder(d.id()).title(d.title()).body(d.body()).build())
                .toList();
            eng.applyReplicationBatch(batch.epoch(), puts, batch.deletes());
            return okResponse("{\"status\":\"APPLIED\"}");
        }

        @Override
        public HttpResponse<String> pushEpoch(String nodeUrl, int shardId, long epoch, Duration timeout) throws IOException {
            DiskShardEngine eng = liveNode(nodeUrl);
            eng.updateEpoch(epoch);
            return okResponse("{\"epoch\":" + epoch + "}");
        }

        @Override
        public boolean checkHealth(String nodeUrl, Duration timeout) {
            return !killed.contains(nodeUrl) && nodes.containsKey(nodeUrl);
        }

        private static HttpResponse<String> okResponse(String body) {
            return new HttpResponse<>() {
                @Override public int statusCode() { return 200; }
                @Override public HttpRequest request() { return null; }
                @Override public Optional<HttpResponse<String>> previousResponse() { return Optional.empty(); }
                @Override public HttpHeaders headers() { return HttpHeaders.of(Map.of(), (a, b) -> true); }
                @Override public String body() { return body; }
                @Override public Optional<SSLSession> sslSession() { return Optional.empty(); }
                @Override public URI uri() { return URI.create("http://inproc"); }
                @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_1_1; }
            };
        }
    }
}
