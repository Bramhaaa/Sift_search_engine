package io.sift.rank;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Immutable snapshot of aggregated collection statistics across segments or shards.
 */
public record GlobalCollectionStats(
    long totalDocs,
    Map<String, Long> fieldTotalLengths,
    Map<String, Map<String, Long>> termDocFreqs
) implements CollectionStats {

    public GlobalCollectionStats {
        fieldTotalLengths = fieldTotalLengths == null ? Map.of() : Map.copyOf(fieldTotalLengths);
        if (termDocFreqs == null) {
            termDocFreqs = Map.of();
        } else {
            Map<String, Map<String, Long>> copy = new HashMap<>();
            for (Map.Entry<String, Map<String, Long>> e : termDocFreqs.entrySet()) {
                copy.put(e.getKey(), Map.copyOf(e.getValue()));
            }
            termDocFreqs = Collections.unmodifiableMap(copy);
        }
    }

    @Override
    public double avgDocLength(String field) {
        if (totalDocs <= 0) {
            return 0.0;
        }
        return (double) fieldTotalLengths.getOrDefault(field, 0L) / totalDocs;
    }

    @Override
    public long docFreq(String field, String term) {
        Map<String, Long> fieldMap = termDocFreqs.get(field);
        if (fieldMap == null) {
            return 0L;
        }
        return fieldMap.getOrDefault(term, 0L);
    }

    public static GlobalCollectionStats merge(List<GlobalCollectionStats> parts) {
        long totalDocs = 0L;
        Map<String, Long> totalLens = new HashMap<>();
        Map<String, Map<String, Long>> totalDfs = new HashMap<>();

        for (GlobalCollectionStats part : parts) {
            if (part == null) continue;
            totalDocs += part.totalDocs();
            for (Map.Entry<String, Long> fl : part.fieldTotalLengths().entrySet()) {
                totalLens.merge(fl.getKey(), fl.getValue(), Long::sum);
            }
            for (Map.Entry<String, Map<String, Long>> fe : part.termDocFreqs().entrySet()) {
                Map<String, Long> targetField = totalDfs.computeIfAbsent(fe.getKey(), k -> new HashMap<>());
                for (Map.Entry<String, Long> te : fe.getValue().entrySet()) {
                    targetField.merge(te.getKey(), te.getValue(), Long::sum);
                }
            }
        }
        return new GlobalCollectionStats(totalDocs, totalLens, totalDfs);
    }
}
