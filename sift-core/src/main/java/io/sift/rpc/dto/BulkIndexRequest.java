package io.sift.rpc.dto;

import java.util.List;

public record BulkIndexRequest(List<DocumentDto> documents) {}
