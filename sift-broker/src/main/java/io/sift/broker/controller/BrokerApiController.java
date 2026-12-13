package io.sift.broker.controller;

import io.sift.broker.cluster.ClusterRoutingTable;
import io.sift.broker.model.DistributedSearchResult;
import io.sift.broker.service.BrokerScatterGather;
import io.sift.broker.service.BrokerWriteRouter;
import io.sift.broker.service.TokenBucketRateLimiter;
import io.sift.query.QueryParseException;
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
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class BrokerApiController {

    private static final int MAX_QUERY_LENGTH = 1024;
    private static final int MAX_LIMIT = 100;
    private static final int MAX_PAGE_DEPTH = 1000;

    private final BrokerScatterGather scatterGather;
    private final BrokerWriteRouter writeRouter;
    private final ClusterRoutingTable routingTable;
    private final String requiredBearerToken;
    private final TokenBucketRateLimiter rateLimiter;

    public BrokerApiController(
        BrokerScatterGather scatterGather,
        BrokerWriteRouter writeRouter,
        ClusterRoutingTable routingTable,
        @Value("${sift.security.bearer-token:}") String requiredBearerToken,
        @Value("${sift.rate-limit.rps:100}") double rateLimitRps
    ) {
        this.scatterGather = scatterGather;
        this.writeRouter = writeRouter;
        this.routingTable = routingTable;
        this.requiredBearerToken = requiredBearerToken;
        this.rateLimiter = new TokenBucketRateLimiter(rateLimitRps, Math.max(20.0, rateLimitRps * 2.0));
    }

    // -------------------------------------------------------------
    // Global Search (Public endpoint, scatter-gather across shards)
    // -------------------------------------------------------------

    @GetMapping("/search")
    public ResponseEntity<?> search(
        @RequestParam("q") String query,
        @RequestParam(value = "offset", defaultValue = "0") int offset,
        @RequestParam(value = "limit", defaultValue = "10") int limit,
        @RequestParam(value = "stats", defaultValue = "global") String statsMode,
        HttpServletRequest httpRequest
    ) {
        String clientIp = httpRequest != null && httpRequest.getRemoteAddr() != null ? httpRequest.getRemoteAddr() : "local";
        if (!rateLimiter.tryConsume(clientIp)) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header("Retry-After", "1")
                .body(new ErrorResponse("RATE_LIMITED", "Rate limit exceeded; retry shortly", UUID.randomUUID().toString()));
        }
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("Query parameter 'q' must not be empty");
        }
        if (query.length() > MAX_QUERY_LENGTH) {
            throw new IllegalArgumentException("Query exceeds maximum length of " + MAX_QUERY_LENGTH + " characters");
        }
        if (offset < 0 || limit < 1 || limit > MAX_LIMIT || offset + limit > MAX_PAGE_DEPTH) {
            throw new IllegalArgumentException("Invalid paging: offset >= 0, 1 <= limit <= " + MAX_LIMIT + ", offset + limit <= " + MAX_PAGE_DEPTH);
        }
        DistributedSearchResult result = "local".equalsIgnoreCase(statsMode)
            ? scatterGather.search(query, offset, limit, false)
            : scatterGather.search(query, offset, limit);
        return ResponseEntity.ok(result);
    }

    // -------------------------------------------------------------
    // Ingestion Routing
    // -------------------------------------------------------------

    @PostMapping("/index/bulk")
    public ResponseEntity<BulkIndexResponse> bulkIndex(
        @RequestBody BulkIndexRequest request,
        @RequestHeader(value = "Authorization", required = false) String authHeader
    ) {
        validateAuth(authHeader);
        String token = extractToken(authHeader);
        BulkIndexResponse response = writeRouter.routeBulk(request, token);
        return ResponseEntity.ok(response);
    }

    @PutMapping("/documents/{id}")
    public ResponseEntity<String> putDocument(
        @PathVariable("id") String id,
        @RequestBody DocumentDto dto,
        @RequestHeader(value = "Authorization", required = false) String authHeader
    ) throws IOException, InterruptedException {
        validateAuth(authHeader);
        String token = extractToken(authHeader);
        HttpResponse<String> resp = writeRouter.routePut(id, dto, token);
        return ResponseEntity.status(resp.statusCode()).body(resp.body());
    }

    @DeleteMapping("/documents/{id}")
    public ResponseEntity<String> deleteDocument(
        @PathVariable("id") String id,
        @RequestHeader(value = "Authorization", required = false) String authHeader
    ) throws IOException, InterruptedException {
        validateAuth(authHeader);
        String token = extractToken(authHeader);
        HttpResponse<String> resp = writeRouter.routeDelete(id, token);
        return ResponseEntity.status(resp.statusCode()).body(resp.body());
    }

    // -------------------------------------------------------------
    // Cluster Administration & Failover
    // -------------------------------------------------------------

    @GetMapping("/cluster/routes")
    public ResponseEntity<Map<String, Object>> getRoutes() {
        return ResponseEntity.ok(Map.of(
            "epoch", routingTable.epoch(),
            "shardCount", routingTable.shardCount(),
            "routes", routingTable.allRoutes()
        ));
    }

    @PostMapping("/cluster/promote")
    public ResponseEntity<Map<String, Object>> promoteReplica(
        @RequestParam("shardId") int shardId,
        @RequestParam("newPrimaryUrl") String newPrimaryUrl,
        @RequestHeader(value = "Authorization", required = false) String authHeader
    ) {
        validateAuth(authHeader);
        routingTable.promoteReplica(shardId, newPrimaryUrl);
        return ResponseEntity.ok(Map.of(
            "status", "PROMOTED",
            "shardId", shardId,
            "newPrimaryUrl", newPrimaryUrl,
            "newEpoch", routingTable.epoch()
        ));
    }

    private void validateAuth(String authHeader) {
        if (requiredBearerToken == null || requiredBearerToken.isBlank()) {
            return;
        }
        String expected = "Bearer " + requiredBearerToken;
        if (authHeader == null || !authHeader.equals(expected)) {
            throw new SecurityException("Invalid or missing Bearer token");
        }
    }

    private String extractToken(String authHeader) {
        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            return authHeader.substring(7);
        }
        return "";
    }

    @ExceptionHandler(QueryParseException.class)
    public ResponseEntity<ErrorResponse> handleQueryParse(QueryParseException e) {
        String reqId = UUID.randomUUID().toString();
        return ResponseEntity.badRequest().body(new ErrorResponse("BAD_QUERY", e.getMessage(), reqId));
    }

    @ExceptionHandler(SecurityException.class)
    public ResponseEntity<ErrorResponse> handleSecurity(SecurityException e) {
        String reqId = UUID.randomUUID().toString();
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
            .body(new ErrorResponse("UNAUTHORIZED", e.getMessage(), reqId));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleGeneric(Exception e) {
        String reqId = UUID.randomUUID().toString();
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
            .body(new ErrorResponse("INTERNAL_ERROR", e.getMessage(), reqId));
    }
}
