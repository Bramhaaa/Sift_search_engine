package io.sift.query;

import io.sift.index.InvertedIndex;
import io.sift.index.Posting;
import io.sift.rank.BM25Scorer;
import io.sift.rank.CollectionStats;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Searches for a single term in a specified field or default fields (title, body).
 */
public final class TermQuery implements Query {

    private final String field;
    private final String term;
    private final double boost;

    public TermQuery(String term) {
        this(null, term, 1.0);
    }

    public TermQuery(String field, String term) {
        this(field, term, 1.0);
    }

    public TermQuery(String field, String term, double boost) {
        this.field = field;
        this.term = Objects.requireNonNull(term, "term must not be null");
        this.boost = boost;
    }

    public String field() {
        return field;
    }

    public String term() {
        return term;
    }

    public double boost() {
        return boost;
    }

    @Override
    public Map<Integer, Double> evaluate(InvertedIndex index, BM25Scorer scorer, CollectionStats stats) {
        Map<Integer, Double> scores = new HashMap<>();

        if (field != null) {
            scoreField(index, scorer, stats, field, boost, scores);
        } else {
            // Search default fields: title (boost 2.0 per FR-RNK-6) and body (boost 1.0)
            scoreField(index, scorer, stats, "title", 2.0 * boost, scores);
            scoreField(index, scorer, stats, "body", 1.0 * boost, scores);
        }

        return scores;
    }

    private void scoreField(InvertedIndex index, BM25Scorer scorer, CollectionStats stats, String targetField, double fieldBoost, Map<Integer, Double> out) {
        List<Posting> postings = index.getPostings(targetField, term);
        if (postings.isEmpty()) {
            return;
        }

        long totalDocs = stats != null ? stats.totalDocs() : index.documentCount();
        long docFreq = stats != null ? stats.docFreq(targetField, term) : postings.size();
        double idf = scorer.idf(totalDocs, docFreq);
        if (idf <= 0.0) {
            return;
        }

        double avgdl = stats != null ? stats.avgDocLength(targetField) : index.getAverageDocumentLength(targetField);

        for (Posting posting : postings) {
            int docId = posting.docId();
            if (index.isDeleted(docId)) {
                continue;
            }
            int docLen = index.getDocumentLength(targetField, docId);
            double s = scorer.scoreTerm(posting.termFrequency(), docLen, avgdl, idf) * fieldBoost;
            if (s > 0.0) {
                out.merge(docId, s, Double::sum);
            }
        }
    }

    @Override
    public String toString() {
        return (field != null ? field + ":" : "") + term;
    }
}
