package io.sift.query;

import io.sift.index.InvertedIndex;
import io.sift.rank.BM25Scorer;
import io.sift.rank.CollectionStats;

import java.util.Map;

/**
 * Common interface for all search queries.
 */
public interface Query {

    /**
     * Evaluates this query against the inverted index using the index's own statistics.
     */
    default Map<Integer, Double> evaluate(InvertedIndex index, BM25Scorer scorer) {
        return evaluate(index, scorer, null);
    }

    /**
     * Evaluates this query against the inverted index using optional external {@link CollectionStats}
     * (e.g., shard-wide stats across segments or global DFS cluster stats).
     */
    Map<Integer, Double> evaluate(InvertedIndex index, BM25Scorer scorer, CollectionStats stats);
}
