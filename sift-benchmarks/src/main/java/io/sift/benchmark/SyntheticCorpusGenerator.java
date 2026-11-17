package io.sift.benchmark;

import io.sift.model.Document;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Generates synthetic technical documents for reproducible benchmarking and relevance evaluation.
 * Uses domain vocabulary from distributed systems and search engines (purely synthetic text).
 */
public final class SyntheticCorpusGenerator {

    private static final String[] TOPICS = {
        "Distributed consensus protocols and leader election",
        "Log structured merge trees and immutable disk segments",
        "Inverted index compression with delta and variable byte encoding",
        "BM25 probabilistic relevance ranking and term frequency saturation",
        "Write ahead logging and crash recovery guarantees",
        "B-tree index structures and page cache management",
        "Network partition handling and split brain fencing with epochs",
        "Garbage collection overhead and off-heap memory management",
        "Dynamic query parsing with recursive descent syntax trees",
        "Scatter gather broker fan out with virtual thread executors"
    };

    private static final String[] VOCABULARY = {
        "consensus", "raft", "paxos", "election", "quorum", "segment", "compression", "vbyte",
        "delta", "wal", "recovery", "manifest", "atomic", "btree", "lsm", "compaction",
        "merge", "bm25", "idf", "tf", "scorer", "collector", "heap", "broker", "scatter",
        "gather", "replica", "primary", "epoch", "fencing", "partition", "latency", "throughput",
        "virtual", "thread", "executor", "pipeline", "cache", "buffer", "snapshot", "isolation"
    };

    private SyntheticCorpusGenerator() {}

    public static List<Document> generate(int docCount, long seed) {
        Random rng = new Random(seed);
        List<Document> docs = new ArrayList<>(docCount);

        for (int i = 0; i < docCount; i++) {
            String id = "doc-" + (i + 1);
            String title = TOPICS[rng.nextInt(TOPICS.length)] + " " + (i + 1);

            int wordCount = 30 + rng.nextInt(70); // 30 to 100 words per doc
            StringBuilder body = new StringBuilder();
            for (int w = 0; w < wordCount; w++) {
                String word = VOCABULARY[rng.nextInt(VOCABULARY.length)];
                body.append(word).append(" ");
            }

            docs.add(Document.builder(id)
                .title(title)
                .body(body.toString().trim())
                .build());
        }

        return docs;
    }
}
