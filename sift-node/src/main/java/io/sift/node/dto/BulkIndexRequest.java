package io.sift.node.dto;

import java.util.List;

public record BulkIndexRequest(List<DocumentDto> documents) {}
