package io.sift.query;

import io.sift.index.InvertedIndex;
import io.sift.rank.BM25Scorer;
import io.sift.rank.CollectionStats;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Boolean query supporting MUST (AND), SHOULD (OR), and MUST_NOT (NOT) clauses.
 */
public final class BooleanQuery implements Query {

    private final List<BooleanClause> clauses;

    public BooleanQuery(List<BooleanClause> clauses) {
        Objects.requireNonNull(clauses, "clauses must not be null");
        if (clauses.isEmpty()) {
            throw new IllegalArgumentException("BooleanQuery must contain at least one clause");
        }
        this.clauses = List.copyOf(clauses);
    }

    public List<BooleanClause> clauses() {
        return clauses;
    }

    @Override
    public Map<Integer, Double> evaluate(InvertedIndex index, BM25Scorer scorer, CollectionStats stats) {
        List<BooleanClause> mustClauses = new ArrayList<>();
        List<BooleanClause> shouldClauses = new ArrayList<>();
        List<BooleanClause> mustNotClauses = new ArrayList<>();

        for (BooleanClause clause : clauses) {
            switch (clause.occur()) {
                case MUST -> mustClauses.add(clause);
                case SHOULD -> shouldClauses.add(clause);
                case MUST_NOT -> mustNotClauses.add(clause);
            }
        }

        // 1. Gather all excluded document IDs from MUST_NOT clauses
        Set<Integer> excludedDocIds = new HashSet<>();
        for (BooleanClause clause : mustNotClauses) {
            Map<Integer, Double> res = clause.query().evaluate(index, scorer, stats);
            excludedDocIds.addAll(res.keySet());
        }

        Map<Integer, Double> resultMap = new HashMap<>();

        if (!mustClauses.isEmpty()) {
            // Must clauses: document must be in ALL must results (intersection)
            Map<Integer, Double> intersectionScores = null;

            for (BooleanClause clause : mustClauses) {
                Map<Integer, Double> clauseRes = clause.query().evaluate(index, scorer, stats);
                if (intersectionScores == null) {
                    intersectionScores = new HashMap<>(clauseRes);
                } else {
                    intersectionScores.keySet().retainAll(clauseRes.keySet());
                    for (Map.Entry<Integer, Double> entry : clauseRes.entrySet()) {
                        if (intersectionScores.containsKey(entry.getKey())) {
                            intersectionScores.merge(entry.getKey(), entry.getValue(), Double::sum);
                        }
                    }
                }
                if (intersectionScores.isEmpty()) {
                    return Collections.emptyMap();
                }
            }

            if (intersectionScores != null) {
                resultMap.putAll(intersectionScores);
            }

            // If there are also SHOULD clauses, add their scores if matching
            if (!shouldClauses.isEmpty() && !resultMap.isEmpty()) {
                for (BooleanClause clause : shouldClauses) {
                    Map<Integer, Double> shouldRes = clause.query().evaluate(index, scorer, stats);
                    for (Map.Entry<Integer, Double> entry : shouldRes.entrySet()) {
                        if (resultMap.containsKey(entry.getKey())) {
                            resultMap.merge(entry.getKey(), entry.getValue(), Double::sum);
                        }
                    }
                }
            }
        } else {
            // Only SHOULD clauses (union)
            for (BooleanClause clause : shouldClauses) {
                Map<Integer, Double> clauseRes = clause.query().evaluate(index, scorer, stats);
                for (Map.Entry<Integer, Double> entry : clauseRes.entrySet()) {
                    resultMap.merge(entry.getKey(), entry.getValue(), Double::sum);
                }
            }
        }

        // Apply MUST_NOT exclusions
        if (!excludedDocIds.isEmpty()) {
            resultMap.keySet().removeAll(excludedDocIds);
        }

        return resultMap;
    }

    public static Builder builder() {
        return new Builder();
    }

    public static class Builder {
        private final List<BooleanClause> clauses = new ArrayList<>();

        public Builder add(Query query, BooleanClause.Occur occur) {
            clauses.add(new BooleanClause(query, occur));
            return this;
        }

        public Builder addMust(Query query) {
            return add(query, BooleanClause.Occur.MUST);
        }

        public Builder addShould(Query query) {
            return add(query, BooleanClause.Occur.SHOULD);
        }

        public Builder addMustNot(Query query) {
            return add(query, BooleanClause.Occur.MUST_NOT);
        }

        public BooleanQuery build() {
            return new BooleanQuery(clauses);
        }
    }
}
