package io.sift.rank;

/**
 * Abstraction for BM25 collection statistics (N, average field length, and term document frequency).
 * Can be backed by a single segment, an entire shard (all segments + buffer), or global DFS cluster stats.
 */
public interface CollectionStats {

    long totalDocs();

    double avgDocLength(String field);

    long docFreq(String field, String term);
}
