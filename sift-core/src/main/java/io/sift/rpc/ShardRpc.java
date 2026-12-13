package io.sift.rpc;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Shared RPC models for internal communication between Broker and Shard nodes (Section 6.3).
 */
public final class ShardRpc {

    private ShardRpc() {}

    public record GlobalStatsPayload(
        long totalDocs,
        Map<String, Long> fieldTotalLengths,
        Map<String, Map<String, Long>> termDocFreqs
    ) {
        public GlobalStatsPayload {
            fieldTotalLengths = fieldTotalLengths == null ? Map.of() : Map.copyOf(fieldTotalLengths);
            termDocFreqs = termDocFreqs == null ? Map.of() : termDocFreqs;
        }
    }

    public record TermStatsRequest(String queryString, long epoch) {
        public TermStatsRequest {
            Objects.requireNonNull(queryString, "queryString must not be null");
        }
    }

    public record TermStatsResponse(
        int shardId,
        long totalDocs,
        Map<String, Long> fieldTotalLengths,
        Map<String, Map<String, Long>> termDocFreqs,
        long tookMs
    ) {
        public TermStatsResponse {
            fieldTotalLengths = fieldTotalLengths == null ? Map.of() : Map.copyOf(fieldTotalLengths);
            termDocFreqs = termDocFreqs == null ? Map.of() : termDocFreqs;
        }
    }

    public record QueryRequest(String queryString, int topK, long epoch, GlobalStatsPayload globalStats) {
        public QueryRequest {
            Objects.requireNonNull(queryString, "queryString must not be null");
        }

        public QueryRequest(String queryString, int topK, long epoch) {
            this(queryString, topK, epoch, null);
        }
    }

    public record QueryResponse(int shardId, List<DocScore> hits, long totalHits, long tookMs) {
        public QueryResponse {
            hits = hits == null ? List.of() : List.copyOf(hits);
        }
    }

    public record DocScore(String id, double score) {}

    public record FetchRequest(List<String> documentIds, Set<String> queryTerms) {
        public FetchRequest {
            documentIds = documentIds == null ? List.of() : List.copyOf(documentIds);
            queryTerms = queryTerms == null ? Set.of() : Set.copyOf(queryTerms);
        }
    }

    public record FetchResponse(List<FetchedDoc> documents) {
        public FetchResponse {
            documents = documents == null ? List.of() : List.copyOf(documents);
        }
    }

    public record FetchedDoc(String id, String title, String snippet) {}

    public record ReplicationBatch(
        int shardId,
        long epoch,
        List<io.sift.rpc.dto.DocumentDto> puts,
        List<String> deletes,
        long fromSeqNo,
        long toSeqNo
    ) {
        public ReplicationBatch {
            puts = puts == null ? List.of() : List.copyOf(puts);
            deletes = deletes == null ? List.of() : List.copyOf(deletes);
        }
    }
}
