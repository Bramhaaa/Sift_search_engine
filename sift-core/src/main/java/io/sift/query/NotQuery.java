package io.sift.query;

import io.sift.index.InvertedIndex;
import io.sift.rank.BM25Scorer;
import io.sift.rank.CollectionStats;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;

/**
 * Represents a negated sub-query (NOT q).
 * When evaluated standalone, produces no positive hits because pure NOT queries are disallowed.
 */
public record NotQuery(Query query) implements Query {

    public NotQuery {
        Objects.requireNonNull(query, "Negated query must not be null");
    }

    @Override
    public Map<Integer, Double> evaluate(InvertedIndex index, BM25Scorer scorer, CollectionStats stats) {
        // Standalone NOT query has no positive documents
        return Collections.emptyMap();
    }

    @Override
    public String toString() {
        return "NOT " + query;
    }
}
