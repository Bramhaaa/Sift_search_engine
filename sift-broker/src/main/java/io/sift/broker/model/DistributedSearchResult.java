package io.sift.broker.model;

import io.sift.engine.Hit;

import java.util.Collections;
import java.util.List;

/**
 * Global search result aggregated across cluster shards (FR-RES-1 to FR-RES-5).
 */
public record DistributedSearchResult(
    List<Hit> hits,
    long totalHits,
    long tookMs,
    int shardsQueried,
    int shardsSucceeded,
    int shardsFailed,
    boolean isPartial,
    int offset,
    int limit
) {
    public DistributedSearchResult {
        hits = hits == null ? Collections.emptyList() : List.copyOf(hits);
    }
}
