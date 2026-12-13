package io.sift.oracle;

import io.sift.analysis.StandardAnalyzer;
import io.sift.engine.DiskShardEngine;
import io.sift.engine.Hit;
import io.sift.engine.SearchResult;
import io.sift.model.Document;
import io.sift.rank.BM25Scorer;
import io.sift.rank.ScoringMode;
import io.sift.storage.fs.StandardFileSystem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.data.Offset.offset;

/**
 * Differential verification of Block-Max WAND against Exhaustive scoring (2,000 docs, 2,000 queries)
 * and of DiskShardEngine against BruteForceOracleEngine.
 */
class WandDifferentialTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Block-Max WAND matches Exhaustive scoring identically across 2,000 docs and 2,000 random queries")
    void testWandEqualsExhaustiveOn2000Queries() throws IOException {
        var fs = new StandardFileSystem();
        Random rng = new Random(2026L);

        // Zipfian-like vocabulary of 40 terms
        String[] vocab = new String[40];
        for (int i = 0; i < vocab.length; i++) {
            vocab[i] = "term" + i;
        }

        try (var engine = new DiskShardEngine(tempDir.resolve("wand-shard"), fs)) {
            for (int i = 0; i < 2000; i++) {
                StringBuilder title = new StringBuilder();
                StringBuilder body = new StringBuilder();
                title.append(vocab[zipfIndex(rng, vocab.length)]).append(' ')
                    .append(vocab[zipfIndex(rng, vocab.length)]);

                int len = 10 + rng.nextInt(30);
                for (int w = 0; w < len; w++) {
                    body.append(vocab[zipfIndex(rng, vocab.length)]).append(' ');
                }
                engine.index(Document.builder("doc-" + String.format("%04d", i))
                    .title(title.toString())
                    .body(body.toString().trim())
                    .build());

                if (i == 999) {
                    engine.refresh();
                }
            }
            // Add some deletes and updates to verify LiveDocs + WAND interaction
            for (int i = 0; i < 100; i += 7) {
                engine.delete("doc-" + String.format("%04d", i));
            }
            engine.refresh();

            long totalBlocksSkipped = 0L;
            int wandQueriesExecuted = 0;

            for (int q = 0; q < 2000; q++) {
                int numTerms = 1 + rng.nextInt(4);
                StringBuilder qBuf = new StringBuilder();
                for (int t = 0; t < numTerms; t++) {
                    if (t > 0) qBuf.append(' ');
                    qBuf.append(vocab[rng.nextInt(vocab.length)]);
                }
                String queryStr = qBuf.toString();

                SearchResult exhaustive = engine.search(queryStr, 0, 10, null, ScoringMode.EXHAUSTIVE);
                SearchResult wand = engine.search(queryStr, 0, 10, null, ScoringMode.WAND);

                DiskShardEngine.QueryProfile profile = engine.lastQueryProfile();
                if ("block_max_wand".equals(profile.scoringPath())) {
                    wandQueriesExecuted++;
                    totalBlocksSkipped += profile.blocksSkipped();
                }

                assertThat(wand.hits())
                    .as("Hit count mismatch on query #%d [%s]", q, queryStr)
                    .hasSameSizeAs(exhaustive.hits());

                for (int r = 0; r < exhaustive.hits().size(); r++) {
                    Hit exp = exhaustive.hits().get(r);
                    Hit act = wand.hits().get(r);
                    assertThat(act.id())
                        .as("Doc ID mismatch at rank %d for query #%d [%s]\n  EXHAUSTIVE=%s\n  WAND=%s",
                            r, q, queryStr,
                            exhaustive.hits().stream().map(h -> h.id() + ":" + String.format("%.4f", h.score())).toList(),
                            wand.hits().stream().map(h -> h.id() + ":" + String.format("%.4f", h.score())).toList())
                        .isEqualTo(exp.id());
                    assertThat(act.score())
                        .as("Score mismatch at rank %d for query #%d [%s]", r, q, queryStr)
                        .isCloseTo(exp.score(), offset(1e-9));
                }
            }

            assertThat(wandQueriesExecuted).isEqualTo(2000);
            assertThat(totalBlocksSkipped)
                .as("Block-Max WAND should skip posting blocks on a 2,000-doc Zipfian corpus")
                .isGreaterThan(0L);
        }
    }

    @Test
    @DisplayName("DiskShardEngine matches BruteForceOracleEngine over 300 randomized docs and 200 queries")
    void testDiskEngineMatchesBruteForceOracle() throws IOException {
        var fs = new StandardFileSystem();
        var analyzer = new StandardAnalyzer();
        var scorer = new BM25Scorer();
        var oracle = new BruteForceOracleEngine(analyzer, scorer);
        Random rng = new Random(99L);

        String[] vocab = {
            "alpha", "beta", "gamma", "delta", "search", "index", "segment", "merge",
            "query", "score", "shard", "replica", "manifest", "commit", "buffer"
        };

        try (var engine = new DiskShardEngine(tempDir.resolve("oracle-shard"), fs, analyzer, scorer, io.sift.storage.wal.SyncPolicy.EVERY_REQUEST)) {
            for (int i = 0; i < 300; i++) {
                StringBuilder body = new StringBuilder();
                int len = 6 + rng.nextInt(15);
                for (int w = 0; w < len; w++) {
                    body.append(vocab[rng.nextInt(vocab.length)]).append(' ');
                }
                Document d = Document.builder("d-" + String.format("%03d", i))
                    .title(vocab[rng.nextInt(vocab.length)] + " " + vocab[rng.nextInt(vocab.length)])
                    .body(body.toString().trim())
                    .build();
                engine.index(d);
                oracle.addDocument(d);
                if (i == 149) {
                    engine.refresh();
                }
            }
            engine.refresh();

            for (int q = 0; q < 200; q++) {
                String term = vocab[rng.nextInt(vocab.length)];
                String stemmed = analyzer.analyze(term).getFirst().text();
                SearchResult siftRes = engine.search(term, 0, 10, null, ScoringMode.WAND);
                List<BruteForceOracleEngine.OracleHit> oracleHits = oracle.searchTerm(stemmed, 10);

                assertThat(siftRes.hits()).hasSameSizeAs(oracleHits);
                for (int r = 0; r < oracleHits.size(); r++) {
                    assertThat(siftRes.hits().get(r).id()).isEqualTo(oracleHits.get(r).id());
                    assertThat(siftRes.hits().get(r).score()).isCloseTo(oracleHits.get(r).score(), offset(1e-6));
                }
            }
        }
    }

    private static int zipfIndex(Random rng, int vocabSize) {
        // Skewed toward lower indices so common terms span many 128-doc blocks
        double u = rng.nextDouble();
        return (int) Math.min(vocabSize - 1, Math.floor(vocabSize * u * u));
    }
}
