package io.sift.benchmark;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Information retrieval metrics comparing ranking order and relevance overlap between Sift and Lucene baseline.
 */
public final class RelevanceEvaluator {

    private RelevanceEvaluator() {}

    /**
     * Percentage of top-K documents retrieved by Sift that are also present in Lucene's top-K.
     */
    public static double topKOverlap(List<String> siftDocs, List<String> luceneDocs, int k) {
        if (siftDocs.isEmpty() && luceneDocs.isEmpty()) {
            return 1.0;
        }
        if (siftDocs.isEmpty() || luceneDocs.isEmpty()) {
            return 0.0;
        }

        int limit = Math.min(k, Math.min(siftDocs.size(), luceneDocs.size()));
        if (limit == 0) {
            return 1.0;
        }

        Set<String> setA = new HashSet<>(siftDocs.subList(0, Math.min(k, siftDocs.size())));
        Set<String> setB = new HashSet<>(luceneDocs.subList(0, Math.min(k, luceneDocs.size())));

        Set<String> intersection = new HashSet<>(setA);
        intersection.retainAll(setB);

        return (double) intersection.size() / limit;
    }

    /**
     * Normalized Discounted Cumulative Gain at K (nDCG@K).
     * Uses Lucene's ranking as the relevance ground-truth:
     * Document at Lucene rank r has relevance grade = (K - r).
     */
    public static double ndcgAtK(List<String> siftDocs, List<String> luceneDocs, int k) {
        if (siftDocs.isEmpty() && luceneDocs.isEmpty()) {
            return 1.0;
        }
        if (siftDocs.isEmpty() || luceneDocs.isEmpty()) {
            return 0.0;
        }

        int evalK = Math.min(k, Math.max(siftDocs.size(), luceneDocs.size()));
        Map<String, Double> groundTruthRelevance = new HashMap<>();

        for (int i = 0; i < Math.min(evalK, luceneDocs.size()); i++) {
            groundTruthRelevance.put(luceneDocs.get(i), (double) (evalK - i));
        }

        // Compute DCG for Sift
        double dcg = 0.0;
        for (int i = 0; i < Math.min(evalK, siftDocs.size()); i++) {
            String docId = siftDocs.get(i);
            double rel = groundTruthRelevance.getOrDefault(docId, 0.0);
            dcg += (Math.pow(2.0, rel) - 1.0) / (Math.log(i + 2) / Math.log(2));
        }

        // Compute IDCG (Ideal DCG from ground truth)
        double idcg = 0.0;
        for (int i = 0; i < Math.min(evalK, luceneDocs.size()); i++) {
            double rel = evalK - i;
            idcg += (Math.pow(2.0, rel) - 1.0) / (Math.log(i + 2) / Math.log(2));
        }

        if (idcg == 0.0) {
            return 1.0;
        }

        return Math.min(1.0, dcg / idcg);
    }

    /**
     * Kendall's Tau-b rank correlation coefficient evaluated on the intersection of retrieved documents.
     */
    public static double kendallTau(List<String> listA, List<String> listB) {
        Set<String> common = new HashSet<>(listA);
        common.retainAll(listB);

        if (common.size() <= 1) {
            return 1.0; // Trivial correlation when <= 1 document
        }

        List<String> items = new ArrayList<>(common);
        Map<String, Integer> rankA = new HashMap<>();
        Map<String, Integer> rankB = new HashMap<>();

        for (int i = 0; i < listA.size(); i++) rankA.put(listA.get(i), i);
        for (int i = 0; i < listB.size(); i++) rankB.put(listB.get(i), i);

        long concordant = 0;
        long discordant = 0;
        int n = items.size();

        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                String item1 = items.get(i);
                String item2 = items.get(j);

                int cmpA = Integer.compare(rankA.get(item1), rankA.get(item2));
                int cmpB = Integer.compare(rankB.get(item1), rankB.get(item2));

                if (cmpA * cmpB > 0) {
                    concordant++;
                } else if (cmpA * cmpB < 0) {
                    discordant++;
                }
            }
        }

        long totalPairs = (long) n * (n - 1) / 2;
        return totalPairs == 0 ? 1.0 : (double) (concordant - discordant) / totalPairs;
    }
}
