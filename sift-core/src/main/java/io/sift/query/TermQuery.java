package io.sift.query;

import io.sift.index.InvertedIndex;
import io.sift.index.Posting;
import io.sift.rank.BM25Scorer;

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
    public Map<Integer, Double> evaluate(InvertedIndex index, BM25Scorer scorer) {
        Map<Integer, Double> scores = new HashMap<>();

        if (field != null) {
            scoreField(index, scorer, field, boost, scores);
        } else {
            // Search default fields: title (boost 2.0 per FR-RNK-6) and body (boost 1.0)
            scoreField(index, scorer, "title", 2.0 * boost, scores);
            scoreField(index, scorer, "body", 1.0 * boost, scores);
        }

        return scores;
    }

    private void scoreField(InvertedIndex index, BM25Scorer scorer, String targetField, double fieldBoost, Map<Integer, Double> out) {
        List<Posting> postings = index.getPostings(targetField, term);
        if (postings.isEmpty()) {
            return;
        }

        int totalDocs = index.documentCount();
        int docFreq = postings.size();
        double idf = scorer.idf(totalDocs, docFreq);
        if (idf <= 0.0) {
            return;
        }

        double avgdl = index.getAverageDocumentLength(targetField);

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
