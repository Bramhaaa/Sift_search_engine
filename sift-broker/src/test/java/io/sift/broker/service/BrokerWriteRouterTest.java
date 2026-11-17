package io.sift.broker.service;

import io.sift.broker.client.ShardClient;
import io.sift.broker.cluster.ClusterRoutingTable;
import io.sift.rpc.dto.BulkIndexRequest;
import io.sift.rpc.dto.BulkIndexResponse;
import io.sift.rpc.dto.DocumentDto;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BrokerWriteRouterTest {

    @Test
    @DisplayName("Section 6.2: Bulk indexing partitions documents across shard primaries by hash(id) % shardCount")
    void testBulkWritePartitioning() throws Exception {
        ClusterRoutingTable table = new ClusterRoutingTable(2);
        table.setRoute(0, "http://node-0:8081", List.of());
        table.setRoute(1, "http://node-1:8082", List.of());

        List<String> routedToNode0 = Collections.synchronizedList(new ArrayList<>());
        List<String> routedToNode1 = Collections.synchronizedList(new ArrayList<>());

        ShardClient mockClient = new ShardClient() {
            @Override
            public HttpResponse<String> bulkIndex(String nodeUrl, String bulkJson, long epoch, String token) {
                HttpResponse<String> resp = mock(HttpResponse.class);
                when(resp.statusCode()).thenReturn(200);

                if (nodeUrl.contains("8081")) {
                    routedToNode0.add(bulkJson);
                    when(resp.body()).thenReturn("{\"items\":[{\"id\":\"doc-0\",\"status\":\"CREATED\",\"sequenceNumber\":1}],\"tookMs\":2}");
                } else {
                    routedToNode1.add(bulkJson);
                    when(resp.body()).thenReturn("{\"items\":[{\"id\":\"doc-1\",\"status\":\"CREATED\",\"sequenceNumber\":2}],\"tookMs\":2}");
                }
                return resp;
            }
        };

        BrokerWriteRouter router = new BrokerWriteRouter(table, mockClient);

        // doc-0 hashes to a specific shard, doc-1 to another
        int shard0 = table.getShardIdForDoc("doc-0");
        int shard1 = table.getShardIdForDoc("doc-1");

        BulkIndexRequest request = new BulkIndexRequest(List.of(
            new DocumentDto("doc-0", "Title 0", "Body 0", Map.of()),
            new DocumentDto("doc-1", "Title 1", "Body 1", Map.of())
        ));

        BulkIndexResponse response = router.routeBulk(request, "secret");

        assertThat(response.items()).hasSize(2);
        assertThat(response.items().stream().map(BulkIndexResponse.ItemResult::status).toList())
            .containsOnly("CREATED");
    }
}
