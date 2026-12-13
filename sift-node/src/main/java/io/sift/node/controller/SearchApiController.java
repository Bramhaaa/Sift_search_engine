package io.sift.node.controller;

import io.sift.engine.SearchResult;
import io.sift.node.dto.StatsResponse;
import io.sift.node.service.ShardEngineService;
import io.sift.query.QueryParseException;
import io.sift.rpc.ShardRpc;
import io.sift.rpc.dto.BulkIndexRequest;
import io.sift.rpc.dto.BulkIndexResponse;
import io.sift.rpc.dto.DocumentDto;
import io.sift.rpc.dto.ErrorResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class SearchApiController {

    private final ShardEngineService service;
    private final String requiredBearerToken;
    private final boolean demoMode;

    public SearchApiController(
        ShardEngineService service,
        @Value("${sift.security.bearer-token:}") String requiredBearerToken,
        @Value("${sift.demo.mode:false}") boolean demoMode
    ) {
        this.service = service;
        this.requiredBearerToken = requiredBearerToken;
        this.demoMode = demoMode;
    }

    private void ensureNodeUp() {
        if (service.isSimulatedDown()) {
            throw new IllegalStateException("Node is simulated DOWN (demo chaos mode)");
        }
    }

    // -------------------------------------------------------------
    // Search (Public endpoint, no bearer token required per FR-API-4)
    // -------------------------------------------------------------

    @GetMapping("/search")
    public ResponseEntity<SearchResult> search(
        @RequestParam("q") String query,
        @RequestParam(value = "offset", defaultValue = "0") int offset,
        @RequestParam(value = "limit", defaultValue = "10") int limit
    ) throws IOException {
        ensureNodeUp();
        SearchResult result = service.search(query, offset, limit);
        return ResponseEntity.ok(result);
    }

    @GetMapping("/documents/{id}")
    public ResponseEntity<?> getDocument(@PathVariable("id") String id) throws IOException {
        ensureNodeUp();
        var doc = service.getDocumentById(id);
        if (doc == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ErrorResponse("NOT_FOUND", "Document not found: " + id, UUID.randomUUID().toString()));
        }
        return ResponseEntity.ok(Map.of("id", doc.id(), "title", doc.title(), "body", doc.body()));
    }

    @GetMapping("/explain")
    public ResponseEntity<io.sift.engine.ExplainResult> explain(
        @RequestParam("q") String query,
        @RequestParam("id") String docId
    ) throws IOException {
        ensureNodeUp();
        return ResponseEntity.ok(service.explain(query, docId));
    }

    // -------------------------------------------------------------
    // Ingestion & Administration (Protected by Bearer Token)
    // -------------------------------------------------------------

    @PutMapping("/documents/{id}")
    public ResponseEntity<Map<String, Object>> putDocument(
        @PathVariable("id") String id,
        @RequestBody DocumentDto dto,
        @RequestHeader(value = "Authorization", required = false) String authHeader,
        @RequestHeader(value = "X-Sift-Epoch", required = false) Long epochHeader
    ) throws IOException {
        validateAuth(authHeader);
        if (epochHeader != null) {
            service.validateEpoch(epochHeader);
        }
        DocumentDto finalDto = new DocumentDto(id, dto.title(), dto.body(), dto.fields());
        long seq = service.indexDocument(finalDto);
        return ResponseEntity.ok(Map.of("id", id, "status", "INDEXED", "sequenceNumber", seq));
    }

    @PostMapping("/index/bulk")
    public ResponseEntity<BulkIndexResponse> bulkIndex(
        @RequestBody BulkIndexRequest request,
        @RequestHeader(value = "Authorization", required = false) String authHeader,
        @RequestHeader(value = "X-Sift-Epoch", required = false) Long epochHeader
    ) {
        validateAuth(authHeader);
        if (epochHeader != null) {
            service.validateEpoch(epochHeader);
        }
        BulkIndexResponse response = service.bulkIndex(request);
        return ResponseEntity.ok(response);
    }

    @DeleteMapping("/documents/{id}")
    public ResponseEntity<Map<String, Object>> deleteDocument(
        @PathVariable("id") String id,
        @RequestHeader(value = "Authorization", required = false) String authHeader,
        @RequestHeader(value = "X-Sift-Epoch", required = false) Long epochHeader
    ) throws IOException {
        validateAuth(authHeader);
        if (epochHeader != null) {
            service.validateEpoch(epochHeader);
        }
        long seq = service.deleteDocument(id);
        return ResponseEntity.ok(Map.of("id", id, "status", "DELETED", "sequenceNumber", seq));
    }

    @PostMapping("/refresh")
    public ResponseEntity<Map<String, String>> refresh(
        @RequestHeader(value = "Authorization", required = false) String authHeader
    ) throws IOException {
        validateAuth(authHeader);
        service.refresh();
        return ResponseEntity.ok(Map.of("status", "REFRESHED"));
    }

    @PostMapping("/force-merge")
    public ResponseEntity<Map<String, String>> forceMerge(
        @RequestParam(value = "maxSegments", defaultValue = "1") int maxSegments,
        @RequestHeader(value = "Authorization", required = false) String authHeader
    ) throws IOException {
        validateAuth(authHeader);
        service.forceMerge(maxSegments);
        return ResponseEntity.ok(Map.of("status", "MERGED", "maxSegments", String.valueOf(maxSegments)));
    }

    @GetMapping("/stats")
    public ResponseEntity<StatsResponse> getStats() {
        return ResponseEntity.ok(service.getStats());
    }

    // -------------------------------------------------------------
    // Internal RPC Endpoints (Broker to Shard)
    // -------------------------------------------------------------

    @PostMapping("/internal/shards/{shardId}/stats")
    public ResponseEntity<ShardRpc.TermStatsResponse> internalStats(
        @PathVariable("shardId") int shardId,
        @RequestBody ShardRpc.TermStatsRequest request
    ) throws IOException {
        ensureNodeUp();
        ShardRpc.TermStatsResponse response = service.collectStatsInternal(shardId, request);
        return ResponseEntity.ok(response);
    }

    @PostMapping("/internal/shards/{shardId}/query")
    public ResponseEntity<ShardRpc.QueryResponse> internalQuery(
        @PathVariable("shardId") int shardId,
        @RequestBody ShardRpc.QueryRequest request
    ) throws IOException {
        ensureNodeUp();
        ShardRpc.QueryResponse response = service.queryInternal(shardId, request);
        return ResponseEntity.ok(response);
    }

    @PostMapping("/internal/shards/{shardId}/fetch")
    public ResponseEntity<ShardRpc.FetchResponse> internalFetch(
        @PathVariable("shardId") int shardId,
        @RequestBody ShardRpc.FetchRequest request
    ) throws IOException {
        ensureNodeUp();
        ShardRpc.FetchResponse response = service.fetchInternal(request);
        return ResponseEntity.ok(response);
    }

    @PostMapping("/internal/chaos/kill")
    public ResponseEntity<?> chaosKill(@RequestParam(value = "autoHealSeconds", defaultValue = "90") int autoHealSeconds) {
        if (!demoMode) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(new ErrorResponse("DEMO_MODE_DISABLED", "Chaos endpoints require sift.demo.mode=true", UUID.randomUUID().toString()));
        }
        service.simulateKill(Math.min(Math.max(autoHealSeconds, 10), 300));
        return ResponseEntity.ok(Map.of("status", "KILLED", "autoHealSeconds", autoHealSeconds));
    }

    @PostMapping("/internal/chaos/restart")
    public ResponseEntity<?> chaosRestart() throws IOException {
        if (!demoMode) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(new ErrorResponse("DEMO_MODE_DISABLED", "Chaos endpoints require sift.demo.mode=true", UUID.randomUUID().toString()));
        }
        return ResponseEntity.ok(service.simulateRestart());
    }

    @PostMapping("/internal/shards/{shardId}/replicate")
    public ResponseEntity<Map<String, Object>> internalReplicate(
        @PathVariable("shardId") int shardId,
        @RequestBody ShardRpc.ReplicationBatch batch
    ) throws IOException {
        long seq = service.applyReplication(shardId, batch);
        return ResponseEntity.ok(Map.of(
            "status", "APPLIED",
            "shardId", shardId,
            "epoch", batch.epoch(),
            "lastSequenceNumber", seq
        ));
    }

    @GetMapping("/internal/shards/{shardId}/epoch")
    public ResponseEntity<Map<String, Object>> getEpoch(@PathVariable("shardId") int shardId) {
        return ResponseEntity.ok(Map.of("shardId", shardId, "epoch", service.epoch()));
    }

    @PostMapping("/internal/shards/{shardId}/epoch")
    public ResponseEntity<Map<String, Object>> updateEpoch(
        @PathVariable("shardId") int shardId,
        @RequestBody Map<String, Long> payload
    ) {
        Long newEpoch = payload.get("epoch");
        if (newEpoch != null) {
            service.updateEpoch(newEpoch);
        }
        return ResponseEntity.ok(Map.of("shardId", shardId, "epoch", service.epoch()));
    }

    // -------------------------------------------------------------
    // Security & Exceptions
    // -------------------------------------------------------------

    private void validateAuth(String authHeader) {
        if (requiredBearerToken == null || requiredBearerToken.isBlank()) {
            return;
        }
        String expected = "Bearer " + requiredBearerToken;
        if (authHeader == null || !authHeader.equals(expected)) {
            throw new SecurityException("Invalid or missing Bearer token (FR-API-4)");
        }
    }

    @ExceptionHandler(io.sift.engine.EpochFencedException.class)
    public ResponseEntity<ErrorResponse> handleEpochFenced(io.sift.engine.EpochFencedException e, HttpServletRequest request) {
        String reqId = UUID.randomUUID().toString();
        return ResponseEntity.status(HttpStatus.CONFLICT)
            .body(new ErrorResponse("EPOCH_FENCED", e.getMessage(), reqId));
    }

    @ExceptionHandler(QueryParseException.class)
    public ResponseEntity<ErrorResponse> handleQueryParse(QueryParseException e, HttpServletRequest request) {
        String reqId = UUID.randomUUID().toString();
        return ResponseEntity.badRequest().body(new ErrorResponse("BAD_QUERY", e.getMessage(), reqId));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ErrorResponse> handleIllegalArgument(IllegalArgumentException e, HttpServletRequest request) {
        String reqId = UUID.randomUUID().toString();
        return ResponseEntity.badRequest().body(new ErrorResponse("INVALID_ARGUMENT", e.getMessage(), reqId));
    }

    @ExceptionHandler(SecurityException.class)
    public ResponseEntity<ErrorResponse> handleSecurity(SecurityException e, HttpServletRequest request) {
        String reqId = UUID.randomUUID().toString();
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
            .body(new ErrorResponse("UNAUTHORIZED", e.getMessage(), reqId));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<ErrorResponse> handleNodeDown(IllegalStateException e, HttpServletRequest request) {
        String reqId = UUID.randomUUID().toString();
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
            .body(new ErrorResponse("NODE_UNAVAILABLE", e.getMessage(), reqId));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleGeneric(Exception e, HttpServletRequest request) {
        String reqId = UUID.randomUUID().toString();
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
            .body(new ErrorResponse("INTERNAL_ERROR", e.getMessage(), reqId));
    }
}
