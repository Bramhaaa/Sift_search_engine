package io.sift.broker.service;

import io.sift.broker.client.ShardClient;
import io.sift.broker.cluster.ClusterRoutingTable;
import io.sift.broker.model.DistributedSearchResult;
import io.sift.engine.DiskShardEngine;
import io.sift.engine.Hit;
import io.sift.engine.SearchResult;
import io.sift.model.Document;
import io.sift.rank.GlobalCollectionStats;
import io.sift.rpc.ShardRpc;
import io.sift.storage.fs.StandardFileSystem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.data.Offset.offset;

/**
 * Differential tests proving:
 * 1. P6 regression: single-shard BM25 scores are invariant to segment layout (1 segment vs N segments).
 * 2. Distributed global IDF (DFS) over 3 skewed shards produces identical top-10 IDs and scores (within 1e-9)
 *    to a single-shard index over 200 random queries.
 * 3. Companion negative test: local-IDF diverges on the same skewed 3-shard corpus.
 */
class GlobalIdfDifferentialTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("P6: Single-shard BM25 scores are identical regardless of segment split")
    void testSegmentLayoutInvariance() throws IOException {
        var fs = new StandardFileSystem();
        try (var oneSeg = new DiskShardEngine(tempDir.resolve("one-seg"), fs);
             var twoSeg = new DiskShardEngine(tempDir.resolve("two-seg"), fs)) {

            for (int i = 0; i < 6; i++) {
                Document d = Document.builder("d" + i)
                    .title("Title " + i)
                    .body(i < 3 ? "rare consensus word" : "filler background text")
                    .build();
                oneSeg.index(d);
                twoSeg.index(d);
                if (i == 2) {
                    twoSeg.refresh();
                }
            }
            oneSeg.refresh();
            twoSeg.refresh();

            SearchResult r1 = oneSeg.search("rare", 0, 10);
            SearchResult r2 = twoSeg.search("rare", 0, 10);

            assertThat(r1.hits()).hasSameSizeAs(r2.hits());
            for (int i = 0; i < r1.hits().size(); i++) {
                assertThat(r1.hits().get(i).id()).isEqualTo(r2.hits().get(i).id());
                assertThat(r1.hits().get(i).score()).isCloseTo(r2.hits().get(i).score(), offset(1e-12));
            }
        }
    }

    @Test
    @DisplayName("DFS global IDF across 3 skewed shards matches single-shard ranking identically over 200 random queries")
    void testGlobalIdfMatchesSingleShardAndLocalDiverges() throws IOException {
        var fs = new StandardFileSystem();
        String[] vocab = {
            "raft", "paxos", "lucene", "segment", "manifest", "wal", "bm25", "wand",
            "skip", "posting", "shard", "broker", "replica", "epoch", "merge", "bloom"
        };
        Random rng = new Random(12345L);

        // Build 150 documents with intentionally skewed shard placement:
        // Shard 0 gets mostly "raft"/"paxos" docs, Shard 1 gets mostly "lucene"/"segment" docs,
        // Shard 2 gets mostly "broker"/"replica" docs.
        List<Document> corpus = new ArrayList<>();
        int[] shardAssignment = new int[150];
        for (int i = 0; i < 150; i++) {
            int shard = i % 3;
            shardAssignment[i] = shard;
            StringBuilder title = new StringBuilder();
            StringBuilder body = new StringBuilder();
            int base = shard * 5;
            title.append(vocab[base % vocab.length]).append(" ").append(vocab[(base + 1) % vocab.length]);
            int len = 8 + rng.nextInt(25);
            for (int w = 0; w < len; w++) {
                // 70% bias toward shard's local topic words, 30% uniform across all vocab
                String word = rng.nextDouble() < 0.7
                    ? vocab[(base + rng.nextInt(5)) % vocab.length]
                    : vocab[rng.nextInt(vocab.length)];
                body.append(word).append(' ');
            }
            corpus.add(Document.builder("doc-" + String.format("%03d", i))
                .title(title.toString())
                .body(body.toString().trim())
                .build());
        }

        try (var singleShard = new DiskShardEngine(tempDir.resolve("single"), fs);
             var shard0 = new DiskShardEngine(tempDir.resolve("s0"), fs);
             var shard1 = new DiskShardEngine(tempDir.resolve("s1"), fs);
             var shard2 = new DiskShardEngine(tempDir.resolve("s2"), fs)) {

            DiskShardEngine[] shards = {shard0, shard1, shard2};
            for (int i = 0; i < corpus.size(); i++) {
                singleShard.index(corpus.get(i));
                shards[shardAssignment[i]].index(corpus.get(i));
                if (i == 75) {
                    singleShard.refresh();
                    for (var s : shards) s.refresh();
                }
            }
            singleShard.refresh();
            for (var s : shards) s.refresh();

            ClusterRoutingTable routing = new ClusterRoutingTable(3);
            routing.setRoute(0, "inproc://0", List.of());
            routing.setRoute(1, "inproc://1", List.of());
            routing.setRoute(2, "inproc://2", List.of());

            ShardClient inProcClient = new InProcessShardClient(shards);
            BrokerScatterGather broker = new BrokerScatterGather(routing, inProcClient);

            int localScoreDivergences = 0;

            for (int qIdx = 0; qIdx < 200; qIdx++) {
                String t1 = vocab[rng.nextInt(vocab.length)];
                String t2 = vocab[rng.nextInt(vocab.length)];
                String query = (qIdx % 3 == 0) ? t1
                    : (qIdx % 3 == 1) ? (t1 + " " + t2)
                    : (t1 + " AND " + t2);

                SearchResult singleRes = singleShard.search(query, 0, 10);
                DistributedSearchResult globalRes = broker.search(query, 0, 10, true);
                DistributedSearchResult localRes = broker.search(query, 0, 10, false);

                // Global DFS MUST match single-shard identically (IDs and scores within 1e-9)
                assertThat(globalRes.hits())
                    .as("Global DFS hit count for query [%s]", query)
                    .hasSameSizeAs(singleRes.hits());
                for (int r = 0; r < singleRes.hits().size(); r++) {
                    Hit expected = singleRes.hits().get(r);
                    Hit actual = globalRes.hits().get(r);
                    assertThat(actual.id())
                        .as("Global DFS doc ID at rank %d for query [%s]", r, query)
                        .isEqualTo(expected.id());
                    assertThat(actual.score())
                        .as("Global DFS score at rank %d for query [%s]", r, query)
                        .isCloseTo(expected.score(), offset(1e-9));
                }

                // Track how often local-IDF diverges in score or rank
                if (!singleRes.hits().isEmpty() && !localRes.hits().isEmpty()) {
                    if (!localRes.hits().getFirst().id().equals(singleRes.hits().getFirst().id())
                        || Math.abs(localRes.hits().getFirst().score() - singleRes.hits().getFirst().score()) > 1e-3) {
                        localScoreDivergences++;
                    }
                }
            }

            // Prove the skewed corpus actually exercises cross-shard IDF divergence
            assertThat(localScoreDivergences)
                .as("Local IDF should diverge from single-shard scores on a skewed 3-shard corpus")
                .isGreaterThan(50);
        }
    }

    private static final class InProcessShardClient extends ShardClient {
        private final DiskShardEngine[] shards;

        InProcessShardClient(DiskShardEngine[] shards) {
            this.shards = shards;
        }

        @Override
        public ShardRpc.TermStatsResponse collectStats(String nodeUrl, int shardId, ShardRpc.TermStatsRequest request, Duration timeout) throws IOException {
            GlobalCollectionStats st = shards[shardId].collectTermStats(request.queryString());
            return new ShardRpc.TermStatsResponse(shardId, st.totalDocs(), st.fieldTotalLengths(), st.termDocFreqs(), 0L);
        }

        @Override
        public ShardRpc.QueryResponse queryShard(String nodeUrl, int shardId, ShardRpc.QueryRequest request, Duration timeout) throws IOException {
            GlobalCollectionStats gs = null;
            if (request.globalStats() != null) {
                var p = request.globalStats();
                gs = new GlobalCollectionStats(p.totalDocs(), p.fieldTotalLengths(), p.termDocFreqs());
            }
            SearchResult res = shards[shardId].search(request.queryString(), 0, request.topK(), gs);
            List<ShardRpc.DocScore> hits = res.hits().stream()
                .map(h -> new ShardRpc.DocScore(h.id(), h.score()))
                .toList();
            return new ShardRpc.QueryResponse(shardId, hits, res.totalHits(), res.tookMs());
        }

        @Override
        public ShardRpc.FetchResponse fetchDocs(String nodeUrl, int shardId, ShardRpc.FetchRequest request, Duration timeout) throws IOException {
            List<ShardRpc.FetchedDoc> docs = new ArrayList<>();
            for (String id : request.documentIds()) {
                Document d = shards[shardId].getDocument(id);
                docs.add(d != null
                    ? new ShardRpc.FetchedDoc(d.id(), d.title(), d.body())
                    : new ShardRpc.FetchedDoc(id, "", ""));
            }
            return new ShardRpc.FetchResponse(docs);
        }
    }
}
