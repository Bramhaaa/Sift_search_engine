package io.sift.node;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.sift.rpc.ShardRpc;
import io.sift.rpc.dto.DocumentDto;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class ReplicationAndEpochFencingTest {

    @TempDir
    static Path testDir;

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("sift.data-dir", () -> testDir.toAbsolutePath().toString());
        registry.add("sift.security.bearer-token", () -> "rep-token");
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper mapper;

    @Test
    @DisplayName("FR-REP-1, FR-REP-2, Fault F3: Primary replication stream and epoch fencing on promotion")
    void testReplicationAndEpochFencing() throws Exception {
        String auth = "Bearer rep-token";

        // 1. Initial epoch should be 1
        mockMvc.perform(get("/api/v1/internal/shards/0/epoch"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.epoch", is(1)));

        // 2. Replica receives a replication batch with epoch 1
        DocumentDto doc1 = new DocumentDto("rep-1", "Distributed Consensus", "Paxos and Raft consensus algorithms.", Map.of());
        DocumentDto doc2 = new DocumentDto("rep-2", "Storage Engines", "Log Structured Merge trees and B-Trees.", Map.of());
        ShardRpc.ReplicationBatch batch1 = new ShardRpc.ReplicationBatch(0, 1L, List.of(doc1, doc2), List.of(), 1L, 2L);

        mockMvc.perform(post("/api/v1/internal/shards/0/replicate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(batch1)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status", is("APPLIED")))
            .andExpect(jsonPath("$.epoch", is(1)));

        // Refresh to commit to segment
        mockMvc.perform(post("/api/v1/refresh").header("Authorization", auth))
            .andExpect(status().isOk());

        // Search finds replicated documents
        mockMvc.perform(get("/api/v1/search").param("q", "consensus"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalHits", is(1)))
            .andExpect(jsonPath("$.hits[0].id", is("rep-1")));

        // 3. Cluster promotes replica / advances epoch to 2
        mockMvc.perform(post("/api/v1/internal/shards/0/epoch")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of("epoch", 2L))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.epoch", is(2)));

        // 4. Stale primary or message arrives with old epoch 1 -> must be rejected with 409 Conflict (FR-REP-2, Fault F3)
        DocumentDto staleDoc = new DocumentDto("stale-1", "Stale Write", "Old primary trying to write after partition.", Map.of());
        ShardRpc.ReplicationBatch staleBatch = new ShardRpc.ReplicationBatch(0, 1L, List.of(staleDoc), List.of(), 3L, 3L);

        mockMvc.perform(post("/api/v1/internal/shards/0/replicate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(staleBatch)))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code", is("EPOCH_FENCED")));

        // Write directly with old epoch header -> rejected
        mockMvc.perform(put("/api/v1/documents/stale-direct")
                .header("Authorization", auth)
                .header("X-Sift-Epoch", "1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(staleDoc)))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code", is("EPOCH_FENCED")));

        // 5. Write with current epoch 2 -> accepted!
        DocumentDto validDoc = new DocumentDto("valid-2", "Valid Epoch 2", "Accepted write on new epoch.", Map.of());
        mockMvc.perform(put("/api/v1/documents/valid-2")
                .header("Authorization", auth)
                .header("X-Sift-Epoch", "2")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(validDoc)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status", is("INDEXED")));
    }
}
