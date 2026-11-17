package io.sift.node.dto;

public record ErrorResponse(
    String code,
    String message,
    String requestId
) {}
