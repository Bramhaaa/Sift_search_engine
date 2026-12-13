package io.sift.engine;

import java.util.List;

/**
 * Per-term BM25 scoring breakdown for a single document and query (Phase 3 /explain).
 */
public record ExplainResult(
    String docId,
    String query,
    double totalScore,
    boolean matched,
    String scoringPath,
    List<TermContribution> terms
) {
    public record TermContribution(
        String field,
        String term,
        int tf,
        long df,
        long totalDocs,
        double idf,
        int docLen,
        double avgDocLen,
        double boost,
        double score
    ) {}
}
