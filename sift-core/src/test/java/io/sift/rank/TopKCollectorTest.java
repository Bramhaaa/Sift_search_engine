package io.sift.rank;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TopKCollectorTest {

    @Test
    @DisplayName("Keeps only top-K documents")
    void testBoundedCollection() {
        TopKCollector collector = new TopKCollector(3);
        collector.collect(1, "doc-1", 1.5);
        collector.collect(2, "doc-2", 4.2);
        collector.collect(3, "doc-3", 2.1);
        collector.collect(4, "doc-4", 5.0);
        collector.collect(5, "doc-5", 0.8);

        assertThat(collector.totalHits()).isEqualTo(5);
        List<TopKCollector.ScoredDoc> top = collector.topDocs();
        assertThat(top).hasSize(3);
        assertThat(top.stream().map(TopKCollector.ScoredDoc::externalId).toList())
            .containsExactly("doc-4", "doc-2", "doc-3");
    }

    @Test
    @DisplayName("FR-RNK-3: Deterministic tie-breaking by lower external ID when scores are equal")
    void testDeterministicTieBreaking() {
        TopKCollector collector = new TopKCollector(2);
        collector.collect(1, "doc-z", 3.0);
        collector.collect(2, "doc-a", 3.0);
        collector.collect(3, "doc-m", 3.0);

        List<TopKCollector.ScoredDoc> top = collector.topDocs();
        assertThat(top).hasSize(2);
        // "doc-a" < "doc-m" < "doc-z"
        assertThat(top.get(0).externalId()).isEqualTo("doc-a");
        assertThat(top.get(1).externalId()).isEqualTo("doc-m");
    }
}
