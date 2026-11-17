package io.sift.node.dto;

import java.util.Map;

public record DocumentDto(
    String id,
    String title,
    String body,
    Map<String, String> fields
) {}
