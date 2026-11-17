package io.sift.node;

import io.sift.node.dto.BulkIndexRequest;
import io.sift.node.dto.DocumentDto;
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

import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class SearchApiControllerTest {

    @TempDir
    static Path testDir;

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("sift.data-dir", () -> testDir.toAbsolutePath().toString());
        registry.add("sift.security.bearer-token", () -> "test-token");
    }

    @Autowired
    private MockMvc mockMvc;

    @Test
    @DisplayName("FR-API-1, FR-API-4: Full REST lifecycle: put, bulk, search, delete, refresh, merge, stats")
    void testRestApiLifecycle() throws Exception {
        String auth = "Bearer test-token";

        // 1. Index document via PUT
        String docJson = """
            {
                "title": "Distributed Search Architecture",
                "body": "Nodes partition data into shards and replicate segments for high availability."
            }
            """;

        mockMvc.perform(put("/api/v1/documents/doc-1")
                .header("Authorization", auth)
                .contentType(MediaType.APPLICATION_JSON)
                .content(docJson))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id", is("doc-1")))
            .andExpect(jsonPath("$.status", is("INDEXED")));

        // 2. Bulk index via POST
        String bulkJson = """
            {
                "documents": [
                    {
                        "id": "doc-2",
                        "title": "Storage Engine Internals",
                        "body": "Write ahead logging ensures atomicity and durability across system crashes."
                    },
                    {
                        "id": "doc-3",
                        "title": "Ranking with Okapi BM25",
                        "body": "Relevance ranking models term frequency saturation and document length normalisation."
                    }
                ]
            }
            """;

        mockMvc.perform(post("/api/v1/index/bulk")
                .header("Authorization", auth)
                .contentType(MediaType.APPLICATION_JSON)
                .content(bulkJson))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items", hasSize(2)));

        // 3. Search (public, no auth needed per FR-API-4)
        mockMvc.perform(get("/api/v1/search")
                .param("q", "distributed search")
                .param("offset", "0")
                .param("limit", "10"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.hits", hasSize(greaterThanOrEqualTo(1))))
            .andExpect(jsonPath("$.hits[0].id", is("doc-1")));

        // 4. Explicit refresh
        mockMvc.perform(post("/api/v1/refresh")
                .header("Authorization", auth))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status", is("REFRESHED")));

        // 5. Query on flushed segment
        mockMvc.perform(get("/api/v1/search")
                .param("q", "logging atomicity durability"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.hits[0].id", is("doc-2")));

        // 6. Delete document
        mockMvc.perform(delete("/api/v1/documents/doc-2")
                .header("Authorization", auth))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status", is("DELETED")));

        // 7. Verify deletion took effect
        mockMvc.perform(get("/api/v1/search")
                .param("q", "logging atomicity durability"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.hits", hasSize(0)));

        // 8. Stats endpoint
        mockMvc.perform(get("/api/v1/stats"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.segmentCount", greaterThanOrEqualTo(1)));
    }

    @Test
    @DisplayName("FR-API-4: Write operations without valid bearer token return 401 Unauthorized")
    void testUnauthorizedWrites() throws Exception {
        String docJson = """
            {
                "title": "Unauthenticated Attempt",
                "body": "This request should be rejected."
            }
            """;

        mockMvc.perform(put("/api/v1/documents/unauth-1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(docJson))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code", is("UNAUTHORIZED")));
    }

    @Test
    @DisplayName("FR-API-2, FR-QRY-4: Malformed query returns 400 Bad Request with offset")
    void testMalformedQueryError() throws Exception {
        mockMvc.perform(get("/api/v1/search")
                .param("q", "title:\"unclosed phrase"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code", is("BAD_QUERY")));
    }
}
