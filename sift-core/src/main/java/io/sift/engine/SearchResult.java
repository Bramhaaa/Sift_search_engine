package io.sift.engine;

import java.util.Collections;
import java.util.List;

/**
 * Search response containing hits and metadata.
 */
public record SearchResult(
    List<Hit> hits,
    long totalHits,
    boolean isExactTotalHits,
    long tookMs,
    int offset,
    int limit
) {
    public SearchResult {
        hits = hits == null ? Collections.emptyList() : List.copyOf(hits);
    }
}
