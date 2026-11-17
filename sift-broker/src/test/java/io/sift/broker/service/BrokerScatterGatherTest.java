package io.sift.broker.service;

import io.sift.broker.client.ShardClient;
import io.sift.broker.cluster.ClusterRoutingTable;
import io.sift.broker.model.DistributedSearchResult;
import io.sift.rpc.ShardRpc;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class BrokerScatterGatherTest {

    private ClusterRoutingTable routingTable;
    private MockShardClient mockClient;
    private BrokerScatterGather broker;

    @BeforeEach
    void setUp() {
        routingTable = new ClusterRoutingTable(3);
        // Shard 0: primary 8081, replica 8082
        routingTable.setRoute(0, "http://node-0:8081", List.of("http://node-0-rep:8082"));
        // Shard 1: primary 8083, replica 8084
        routingTable.setRoute(1, "http://node-1:8083", List.of("http://node-1-rep:8084"));
        // Shard 2: primary 8085, no replica
        routingTable.setRoute(2, "http://node-2:8085", List.of());

        mockClient = new MockShardClient();
        broker = new BrokerScatterGather(routingTable, mockClient, Duration.ofMillis(500));
    }

    @Test
    @DisplayName("FR-RES-4, Section 6.3: Scatter-gather fans out to all shards and merges top-K in sorted order")
    void testScatterGatherMerge() {
        // Setup mock shard query responses
        mockClient.registerQueryResponse("http://node-0:8081", 0, new ShardRpc.QueryResponse(0,
            List.of(new ShardRpc.DocScore("doc-a", 9.2), new ShardRpc.DocScore("doc-b", 5.1)), 2, 5));

        mockClient.registerQueryResponse("http://node-1:8083", 1, new ShardRpc.QueryResponse(1,
            List.of(new ShardRpc.DocScore("doc-c", 8.4), new ShardRpc.DocScore("doc-d", 3.0)), 2, 4));

        mockClient.registerQueryResponse("http://node-2:8085", 2, new ShardRpc.QueryResponse(2,
            List.of(new ShardRpc.DocScore("doc-e", 10.5), new ShardRpc.DocScore("doc-f", 1.2)), 2, 6));

        // Setup mock fetch responses for snippet retrieval
        mockClient.registerFetchResponse("http://node-2:8085", 2, List.of(new ShardRpc.FetchedDoc("doc-e", "Doc E Title", "Snippet E")));
        mockClient.registerFetchResponse("http://node-0:8081", 0, List.of(new ShardRpc.FetchedDoc("doc-a", "Doc A Title", "Snippet A")));
        mockClient.registerFetchResponse("http://node-1:8083", 1, List.of(new ShardRpc.FetchedDoc("doc-c", "Doc C Title", "Snippet C")));

        DistributedSearchResult result = broker.search("test query", 0, 3);

        assertThat(result.shardsQueried()).isEqualTo(3);
        assertThat(result.shardsSucceeded()).isEqualTo(3);
        assertThat(result.shardsFailed()).isEqualTo(0);
        assertThat(result.isPartial()).isFalse();
        assertThat(result.totalHits()).isEqualTo(6);

        // Verify top-3 hits sorted by score descending: doc-e (10.5), doc-a (9.2), doc-c (8.4)
        assertThat(result.hits()).hasSize(3);
        assertThat(result.hits().get(0).id()).isEqualTo("doc-e");
        assertThat(result.hits().get(0).score()).isEqualTo(10.5);
        assertThat(result.hits().get(0).snippet()).isEqualTo("Snippet E");

        assertThat(result.hits().get(1).id()).isEqualTo("doc-a");
        assertThat(result.hits().get(1).score()).isEqualTo(9.2);

        assertThat(result.hits().get(2).id()).isEqualTo("doc-c");
        assertThat(result.hits().get(2).score()).isEqualTo(8.4);
    }

    @Test
    @DisplayName("Fault F1, Section 6.5: Failover retries to replica when primary fails")
    void testFailoverToReplica() {
        // Primary for shard 0 fails with IOException
        mockClient.setFailUrl("http://node-0:8081");

        // Replica for shard 0 answers
        mockClient.registerQueryResponse("http://node-0-rep:8082", 0, new ShardRpc.QueryResponse(0,
            List.of(new ShardRpc.DocScore("doc-replica-0", 7.7)), 1, 3));

        mockClient.registerQueryResponse("http://node-1:8083", 1, new ShardRpc.QueryResponse(1,
            List.of(new ShardRpc.DocScore("doc-1", 4.2)), 1, 3));

        mockClient.registerQueryResponse("http://node-2:8085", 2, new ShardRpc.QueryResponse(2,
            List.of(new ShardRpc.DocScore("doc-2", 3.1)), 1, 3));

        DistributedSearchResult result = broker.search("failover test", 0, 10);

        // All 3 shards succeeded (shard 0 succeeded via replica!)
        assertThat(result.shardsSucceeded()).isEqualTo(3);
        assertThat(result.shardsFailed()).isEqualTo(0);
        assertThat(result.isPartial()).isFalse();
        assertThat(result.hits().getFirst().id()).isEqualTo("doc-replica-0");
    }

    @Test
    @DisplayName("Fault F7, NFR-AVL-4: Shard with no replica returns partial results flagged as partial")
    void testPartialResultOnShardFailure() {
        // Shard 2 has no replica and its primary fails
        mockClient.setFailUrl("http://node-2:8085");

        mockClient.registerQueryResponse("http://node-0:8081", 0, new ShardRpc.QueryResponse(0,
            List.of(new ShardRpc.DocScore("doc-0", 8.0)), 1, 3));
        mockClient.registerQueryResponse("http://node-1:8083", 1, new ShardRpc.QueryResponse(1,
            List.of(new ShardRpc.DocScore("doc-1", 7.0)), 1, 3));

        DistributedSearchResult result = broker.search("partial test", 0, 10);

        assertThat(result.shardsQueried()).isEqualTo(3);
        assertThat(result.shardsSucceeded()).isEqualTo(2);
        assertThat(result.shardsFailed()).isEqualTo(1);
        assertThat(result.isPartial()).isTrue();
        assertThat(result.hits()).hasSize(2);
    }

    private static class MockShardClient extends ShardClient {
        private final Map<String, ShardRpc.QueryResponse> queryResponses = new java.util.concurrent.ConcurrentHashMap<>();
        private final Map<String, List<ShardRpc.FetchedDoc>> fetchResponses = new java.util.concurrent.ConcurrentHashMap<>();
        private volatile String failUrl = null;

        void registerQueryResponse(String url, int shardId, ShardRpc.QueryResponse resp) {
            queryResponses.put(url, resp);
        }

        void registerFetchResponse(String url, int shardId, List<ShardRpc.FetchedDoc> docs) {
            fetchResponses.put(url, docs);
        }

        void setFailUrl(String url) {
            this.failUrl = url;
        }

        @Override
        public ShardRpc.QueryResponse queryShard(String nodeUrl, int shardId, ShardRpc.QueryRequest request, Duration timeout) throws IOException {
            if (nodeUrl.equals(failUrl)) {
                throw new IOException("Simulated network connection failure to " + nodeUrl);
            }
            ShardRpc.QueryResponse resp = queryResponses.get(nodeUrl);
            if (resp != null) return resp;
            return new ShardRpc.QueryResponse(shardId, List.of(), 0, 1);
        }

        @Override
        public ShardRpc.FetchResponse fetchDocs(String nodeUrl, int shardId, ShardRpc.FetchRequest request, Duration timeout) throws IOException {
            if (nodeUrl.equals(failUrl)) {
                throw new IOException("Simulated network connection failure to " + nodeUrl);
            }
            List<ShardRpc.FetchedDoc> docs = fetchResponses.getOrDefault(nodeUrl, List.of());
            return new ShardRpc.FetchResponse(docs);
        }
    }
}
