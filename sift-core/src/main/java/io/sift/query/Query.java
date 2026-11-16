package io.sift.query;

import io.sift.index.InvertedIndex;
import io.sift.rank.BM25Scorer;

import java.util.Map;

/**
 * Common interface for all search queries.
 */
public interface Query {

    /**
     * Evaluates this query against the inverted index, returning matching docIds mapped to their scores.
     */
    Map<Integer, Double> evaluate(InvertedIndex index, BM25Scorer scorer);
}
