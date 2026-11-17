package io.sift.rpc.dto;

public record ErrorResponse(
    String code,
    String message,
    String requestId
) {}
