package io.sift.node.dto;

import java.util.List;

public record BulkIndexResponse(
    List<ItemResult> items,
    long tookMs
) {
    public record ItemResult(String id, String status, long sequenceNumber, String error) {}
}
