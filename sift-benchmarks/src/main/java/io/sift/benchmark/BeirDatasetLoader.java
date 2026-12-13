package io.sift.benchmark;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.sift.model.Document;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Loads standard BEIR evaluation datasets (corpus.jsonl, queries.jsonl, qrels/test.tsv).
 */
public final class BeirDatasetLoader {

    public record BeirDataset(
        String name,
        List<Document> corpus,
        Map<String, String> queries,
        Map<String, Map<String, Integer>> qrels
    ) {}

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private BeirDatasetLoader() {}

    public static BeirDataset load(String name, Path datasetDir) throws IOException {
        List<Document> corpus = new ArrayList<>();
        try (BufferedReader br = Files.newBufferedReader(datasetDir.resolve("corpus.jsonl"))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isBlank()) continue;
                JsonNode node = MAPPER.readTree(line);
                String id = node.path("_id").asText();
                String title = node.path("title").asText("");
                String text = node.path("text").asText("");
                corpus.add(Document.builder(id).title(title).body(text).build());
            }
        }

        Map<String, String> queries = new LinkedHashMap<>();
        try (BufferedReader br = Files.newBufferedReader(datasetDir.resolve("queries.jsonl"))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isBlank()) continue;
                JsonNode node = MAPPER.readTree(line);
                String id = node.path("_id").asText();
                String text = node.path("text").asText("");
                queries.put(id, text);
            }
        }

        Map<String, Map<String, Integer>> qrels = new LinkedHashMap<>();
        Path qrelsFile = datasetDir.resolve("qrels").resolve("test.tsv");
        try (BufferedReader br = Files.newBufferedReader(qrelsFile)) {
            String line;
            boolean header = true;
            while ((line = br.readLine()) != null) {
                if (header) {
                    header = false;
                    continue;
                }
                if (line.isBlank()) continue;
                String[] parts = line.split("\t");
                if (parts.length < 3) continue;
                String qid = parts[0].trim();
                String docId = parts[1].trim();
                int rel = Integer.parseInt(parts[2].trim());
                if (rel > 0) {
                    qrels.computeIfAbsent(qid, k -> new HashMap<>()).put(docId, rel);
                }
            }
        }

        return new BeirDataset(name, corpus, queries, qrels);
    }

    /**
     * Computes standard graded nDCG@K against human relevance judgments (qrels).
     */
    public static double ndcgAtK(List<String> retrievedIds, Map<String, Integer> qrels, int k) {
        if (qrels == null || qrels.isEmpty()) return 0.0;
        double dcg = 0.0;
        int limit = Math.min(k, retrievedIds.size());
        for (int i = 0; i < limit; i++) {
            int rel = qrels.getOrDefault(retrievedIds.get(i), 0);
            if (rel > 0) {
                dcg += (Math.pow(2.0, rel) - 1.0) / (Math.log(i + 2.0) / Math.log(2.0));
            }
        }

        List<Integer> idealRels = new ArrayList<>(qrels.values());
        idealRels.sort((a, b) -> Integer.compare(b, a));
        double idcg = 0.0;
        int idealLimit = Math.min(k, idealRels.size());
        for (int i = 0; i < idealLimit; i++) {
            int rel = idealRels.get(i);
            if (rel > 0) {
                idcg += (Math.pow(2.0, rel) - 1.0) / (Math.log(i + 2.0) / Math.log(2.0));
            }
        }
        return idcg > 0.0 ? dcg / idcg : 0.0;
    }

    /**
     * Computes Recall@K against human relevance judgments (qrels).
     */
    public static double recallAtK(List<String> retrievedIds, Map<String, Integer> qrels, int k) {
        if (qrels == null || qrels.isEmpty()) return 0.0;
        int hits = 0;
        int limit = Math.min(k, retrievedIds.size());
        for (int i = 0; i < limit; i++) {
            if (qrels.getOrDefault(retrievedIds.get(i), 0) > 0) {
                hits++;
            }
        }
        return (double) hits / qrels.size();
    }
}
