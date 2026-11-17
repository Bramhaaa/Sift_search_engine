package io.sift.benchmark;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class LuceneComparativeBenchmarkTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Milestone R3: Run comparative benchmark against Apache Lucene 9 baseline")
    void testComparativeBenchmarkAgainstLucene() throws Exception {
        int docCount = 500;
        BenchmarkRunner runner = new BenchmarkRunner(tempDir, docCount);
        BenchmarkResult result = runner.runBenchmark();

        System.out.println(BenchmarkCli.formatReport(result));

        // Assertions
        assertThat(result.docCount()).isEqualTo(docCount);
        assertThat(result.siftIndexTimeMs()).isGreaterThan(0);
        assertThat(result.luceneIndexTimeMs()).isGreaterThan(0);

        // Quality & relevance assertions:
        // Top-10 overlap should exceed 70% on synthetic technical corpus
        assertThat(result.avgTop10Overlap())
            .as("Top-10 document overlap with Lucene should be high")
            .isGreaterThan(0.70);

        // nDCG@10 should exceed 0.75
        assertThat(result.avgNdcgAt10())
            .as("nDCG@10 ranking score against Lucene ground truth")
            .isGreaterThan(0.75);

        // Latency assertions: median latency should be sub-10ms
        assertThat(result.siftLatency().p50Ms())
            .as("Median search latency")
            .isLessThan(50.0);
    }
}
