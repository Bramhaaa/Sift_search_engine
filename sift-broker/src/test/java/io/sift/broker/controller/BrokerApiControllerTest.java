package io.sift.broker.controller;

import io.sift.broker.cluster.ClusterRoutingTable;
import io.sift.broker.model.DistributedSearchResult;
import io.sift.broker.service.BrokerScatterGather;
import io.sift.broker.service.BrokerWriteRouter;
import io.sift.engine.Hit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class BrokerApiControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private BrokerScatterGather scatterGather;

    @MockBean
    private BrokerWriteRouter writeRouter;

    @Autowired
    private ClusterRoutingTable routingTable;

    @Test
    @DisplayName("GET /api/v1/search returns distributed scatter-gather results")
    void testSearchEndpoint() throws Exception {
        DistributedSearchResult mockResult = new DistributedSearchResult(
            List.of(new Hit("doc-1", 4.5, "Search Engine", "Snippet text")),
            1L, 12L, 4, 4, 0, false, 0, 10
        );

        when(scatterGather.search(anyString(), anyInt(), anyInt())).thenReturn(mockResult);

        mockMvc.perform(get("/api/v1/search")
                .param("q", "distributed search"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalHits", is(1)))
            .andExpect(jsonPath("$.shardsQueried", is(4)))
            .andExpect(jsonPath("$.shardsSucceeded", is(4)))
            .andExpect(jsonPath("$.isPartial", is(false)))
            .andExpect(jsonPath("$.hits[0].id", is("doc-1")));
    }

    @Test
    @DisplayName("Cluster routing and replica promotion bumps epoch")
    void testPromoteReplica() throws Exception {
        routingTable.setRoute(0, "http://node-0:8081", List.of("http://node-0-rep:8082"));
        long initialEpoch = routingTable.epoch();

        mockMvc.perform(post("/api/v1/cluster/promote")
                .header("Authorization", "Bearer sift-secret-token")
                .param("shardId", "0")
                .param("newPrimaryUrl", "http://node-0-rep:8082"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status", is("PROMOTED")))
            .andExpect(jsonPath("$.newEpoch", is((int) (initialEpoch + 1))));

        mockMvc.perform(get("/api/v1/cluster/routes"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.epoch", is((int) (initialEpoch + 1))));
    }
}
