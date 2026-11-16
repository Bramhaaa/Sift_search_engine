package io.sift.cli;

import io.sift.engine.Hit;
import io.sift.engine.MemorySearchEngine;
import io.sift.engine.SearchResult;
import io.sift.model.Document;
import io.sift.query.QueryParseException;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * Command-line search and inspection tool for Sift (Milestone R0).
 */
public final class SiftCli {

    public static void main(String[] args) {
        MemorySearchEngine engine = new MemorySearchEngine();
        loadSampleCorpus(engine);

        System.out.println("==================================================");
        System.out.println(" Sift Distributed Search Engine — Interactive CLI");
        System.out.println(" Indexed " + engine.documentCount() + " sample documents into memory.");
        System.out.println(" Type your search queries (e.g. \"search engine\", distributed AND database)");
        System.out.println(" Type 'exit' or 'quit' to stop.");
        System.out.println("==================================================\n");

        try (BufferedReader reader = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            while (true) {
                System.out.print("sift> ");
                String line = reader.readLine();
                if (line == null || line.equalsIgnoreCase("exit") || line.equalsIgnoreCase("quit")) {
                    System.out.println("Exiting Sift CLI. Goodbye!");
                    break;
                }

                if (line.trim().isEmpty()) {
                    continue;
                }

                try {
                    SearchResult result = engine.search(line, 0, 10);
                    System.out.printf("Found %d hits in %d ms:%n", result.totalHits(), result.tookMs());
                    int rank = 1;
                    for (Hit hit : result.hits()) {
                        System.out.printf(" [%d] Doc: %s (Score: %.4f)%n", rank++, hit.id(), hit.score());
                        System.out.printf("     Title: %s%n", hit.title());
                        System.out.printf("     Snippet: %s%n%n", hit.snippet());
                    }
                    if (result.hits().isEmpty()) {
                        System.out.println(" (No matching documents found)\n");
                    }
                } catch (QueryParseException e) {
                    System.err.println("Syntax Error: " + e.getMessage() + "\n");
                } catch (Exception e) {
                    System.err.println("Search error: " + e.getMessage() + "\n");
                }
            }
        } catch (IOException e) {
            System.err.println("Error reading input: " + e.getMessage());
        }
    }

    private static void loadSampleCorpus(MemorySearchEngine engine) {
        engine.index(Document.builder("wiki-001")
            .title("Apache Lucene")
            .body("Apache Lucene is a free and open-source search engine software library, originally written in Java by Doug Cutting. It is supported by the Apache Software Foundation.")
            .build());

        engine.index(Document.builder("wiki-002")
            .title("Inverted Index")
            .body("An inverted index is a database index storing a mapping from words to their locations in a document or a set of documents. It is the most popular data structure used in document retrieval systems.")
            .build());

        engine.index(Document.builder("wiki-003")
            .title("Okapi BM25 Ranking")
            .body("In information retrieval, Okapi BM25 is a ranking function used by search engines to estimate the relevance of documents to a given search query, utilizing term frequency saturation and document length normalization.")
            .build());

        engine.index(Document.builder("wiki-004")
            .title("Distributed Search Architecture")
            .body("Distributed search engines partition large indices into shards across multiple cluster nodes, coordinating query execution via scatter-gather brokers and maintaining replicas for fault tolerance.")
            .build());

        engine.index(Document.builder("wiki-005")
            .title("Write-Ahead Logging and Crash Recovery")
            .body("A write-ahead log ensures atomicity and durability in storage engines by persisting operations to non-volatile storage before applying updates to in-memory buffers or segments.")
            .build());
    }
}
