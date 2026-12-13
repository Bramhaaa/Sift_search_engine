package io.sift.query;

import io.sift.index.InvertedIndex;
import io.sift.index.Posting;
import io.sift.rank.BM25Scorer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Searches for a sequence of terms appearing contiguously and in exact order.
 */
public final class PhraseQuery implements Query {

    private final String field;
    private final List<String> terms;
    private final List<Integer> positions;
    private final double boost;

    public PhraseQuery(List<String> terms) {
        this(null, terms, null, 1.0);
    }

    public PhraseQuery(String field, List<String> terms) {
        this(field, terms, null, 1.0);
    }

    public PhraseQuery(String field, List<String> terms, double boost) {
        this(field, terms, null, boost);
    }

    public PhraseQuery(String field, List<String> terms, List<Integer> positions, double boost) {
        this.field = field;
        Objects.requireNonNull(terms, "terms must not be null");
        if (terms.isEmpty()) {
            throw new IllegalArgumentException("Phrase must contain at least one term");
        }
        this.terms = List.copyOf(terms);
        if (positions != null && positions.size() == terms.size()) {
            this.positions = List.copyOf(positions);
        } else {
            List<Integer> defaultPos = new ArrayList<>(terms.size());
            for (int i = 0; i < terms.size(); i++) {
                defaultPos.add(i);
            }
            this.positions = List.copyOf(defaultPos);
        }
        this.boost = boost;
    }

    public String field() {
        return field;
    }

    public List<String> terms() {
        return terms;
    }

    public List<Integer> positions() {
        return positions;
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
            scoreField(index, scorer, "title", 2.0 * boost, scores);
            scoreField(index, scorer, "body", 1.0 * boost, scores);
        }

        return scores;
    }

    private void scoreField(InvertedIndex index, BM25Scorer scorer, String targetField, double fieldBoost, Map<Integer, Double> out) {
        if (terms.isEmpty()) {
            return;
        }

        // Fetch postings for each term
        List<List<Posting>> termPostings = new ArrayList<>();
        for (String term : terms) {
            List<Posting> postings = index.getPostings(targetField, term);
            if (postings.isEmpty()) {
                // If any term does not exist, phrase match is impossible
                return;
            }
            termPostings.add(postings);
        }

        // Intersect document IDs across all term postings
        Set<Integer> candidateDocs = new HashSet<>();
        Map<Integer, List<Integer>> firstTermDocPositions = new HashMap<>();
        for (Posting p : termPostings.getFirst()) {
            if (!index.isDeleted(p.docId())) {
                candidateDocs.add(p.docId());
                firstTermDocPositions.put(p.docId(), p.positions());
            }
        }

        for (int i = 1; i < termPostings.size(); i++) {
            Set<Integer> currentDocs = new HashSet<>();
            for (Posting p : termPostings.get(i)) {
                if (candidateDocs.contains(p.docId())) {
                    currentDocs.add(p.docId());
                }
            }
            candidateDocs = currentDocs;
            if (candidateDocs.isEmpty()) {
                return;
            }
        }

        // Now for each matching docId, check for sequential adjacency: pos(i+1) == pos(i) + 1
        int totalDocs = index.documentCount();
        double avgdl = index.getAverageDocumentLength(targetField);

        // Pre-build posting position lookups per term for candidate docs
        List<Map<Integer, Set<Integer>>> termPosLookups = new ArrayList<>();
        for (List<Posting> postings : termPostings) {
            Map<Integer, Set<Integer>> lookup = new HashMap<>();
            for (Posting p : postings) {
                if (candidateDocs.contains(p.docId())) {
                    lookup.put(p.docId(), new HashSet<>(p.positions()));
                }
            }
            termPosLookups.add(lookup);
        }

        for (int docId : candidateDocs) {
            List<Integer> initialPositions = firstTermDocPositions.get(docId);
            if (initialPositions == null) continue;

            int phraseFreq = 0;
            for (int startPos : initialPositions) {
                boolean matches = true;
                for (int termIdx = 1; termIdx < terms.size(); termIdx++) {
                    int expectedPos = startPos + (positions.get(termIdx) - positions.get(0));
                    Set<Integer> posSet = termPosLookups.get(termIdx).get(docId);
                    if (posSet == null || !posSet.contains(expectedPos)) {
                        matches = false;
                        break;
                    }
                }
                if (matches) {
                    phraseFreq++;
                }
            }

            if (phraseFreq > 0) {
                int docLen = index.getDocumentLength(targetField, docId);
                double totalScore = 0.0;
                for (String term : terms) {
                    int docFreq = index.docFreq(targetField, term);
                    double idf = scorer.idf(totalDocs, docFreq);
                    totalScore += scorer.scoreTerm(phraseFreq, docLen, avgdl, idf);
                }
                double finalScore = totalScore * fieldBoost;
                if (finalScore > 0.0) {
                    out.merge(docId, finalScore, Double::sum);
                }
            }
        }
    }

    @Override
    public String toString() {
        return (field != null ? field + ":" : "") + "\"" + String.join(" ", terms) + "\"";
    }
}
