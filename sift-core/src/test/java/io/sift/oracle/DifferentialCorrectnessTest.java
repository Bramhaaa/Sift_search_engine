package io.sift.oracle;

import io.sift.analysis.StandardAnalyzer;
import io.sift.engine.Hit;
import io.sift.engine.MemorySearchEngine;
import io.sift.engine.SearchResult;
import io.sift.model.Document;
import io.sift.query.PhraseQuery;
import io.sift.query.TermQuery;
import io.sift.rank.BM25Scorer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.data.Offset.offset;

class DifferentialCorrectnessTest {

    private StandardAnalyzer analyzer;
    private BM25Scorer scorer;
    private MemorySearchEngine siftEngine;
    private BruteForceOracleEngine oracleEngine;

    @BeforeEach
    void setUp() {
        analyzer = new StandardAnalyzer();
        scorer = new BM25Scorer();
        siftEngine = new MemorySearchEngine(analyzer, scorer);
        oracleEngine = new BruteForceOracleEngine(analyzer, scorer);
    }

    @Test
    @DisplayName("Single-term queries return identical results to brute-force oracle")
    void testSingleTermEquivalence() {
        populateCorpus();

        String[] queryTerms = {"distribut", "system", "search", "engin", "databas", "scale", "queri"};

        for (String term : queryTerms) {
            SearchResult siftResult = siftEngine.search(new TermQuery(term), 0, 10);
            List<BruteForceOracleEngine.OracleHit> oracleHits = oracleEngine.searchTerm(term, 10);

            assertThat(siftResult.hits()).hasSameSizeAs(oracleHits);
            for (int i = 0; i < siftResult.hits().size(); i++) {
                Hit sHit = siftResult.hits().get(i);
                BruteForceOracleEngine.OracleHit oHit = oracleHits.get(i);

                assertThat(sHit.id()).as("Doc ID match at rank " + i + " for term: " + term)
                    .isEqualTo(oHit.id());
                assertThat(sHit.score()).as("Score match at rank " + i + " for term: " + term)
                    .isCloseTo(oHit.score(), offset(1e-5));
            }
        }
    }

    @Test
    @DisplayName("Phrase queries return identical results to brute-force oracle")
    void testPhraseEquivalence() {
        populateCorpus();

        List<List<String>> phrases = List.of(
            List.of("distribut", "search"),
            List.of("search", "engin"),
            List.of("databas", "system")
        );

        for (List<String> phrase : phrases) {
            SearchResult siftResult = siftEngine.search(new PhraseQuery(phrase), 0, 10);
            List<BruteForceOracleEngine.OracleHit> oracleHits = oracleEngine.searchPhrase(phrase, 10);

            assertThat(siftResult.hits()).hasSameSizeAs(oracleHits);
            for (int i = 0; i < siftResult.hits().size(); i++) {
                Hit sHit = siftResult.hits().get(i);
                BruteForceOracleEngine.OracleHit oHit = oracleHits.get(i);

                assertThat(sHit.id()).as("Doc ID match for phrase: " + phrase)
                    .isEqualTo(oHit.id());
                assertThat(sHit.score()).as("Score match for phrase: " + phrase)
                    .isCloseTo(oHit.score(), offset(1e-5));
            }
        }
    }

    private void populateCorpus() {
        List<Document> docs = List.of(
            Document.builder("doc-1")
                .title("Distributed Search Engine Architecture")
                .body("A distributed search engine scales across multiple nodes and partitions data into shards.")
                .build(),
            Document.builder("doc-2")
                .title("Database Systems and Replication")
                .body("Modern database systems use primary-backup replication for high availability and fault tolerance.")
                .build(),
            Document.builder("doc-3")
                .title("Inverted Index for Full-Text Search")
                .body("An inverted index maps terms to document postings, enabling fast full-text search queries.")
                .build(),
            Document.builder("doc-4")
                .title("Search Engine Query Processing")
                .body("A search engine executes queries using BM25 ranking and collects top-K results.")
                .build(),
            Document.builder("doc-5")
                .title("Scale-Out Storage Systems")
                .body("Storage engines write immutable segments to disk and merge them in background threads.")
                .build()
        );

        for (Document doc : docs) {
            siftEngine.index(doc);
            oracleEngine.addDocument(doc);
        }
    }
}
