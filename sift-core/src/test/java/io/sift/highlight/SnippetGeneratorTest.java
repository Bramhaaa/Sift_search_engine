package io.sift.highlight;

import io.sift.analysis.StandardAnalyzer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class SnippetGeneratorTest {

    private final SnippetGenerator generator = new SnippetGenerator(new StandardAnalyzer(), 200);

    @Test
    @DisplayName("FR-RES-2: Snippet highlights matching query terms and caps length at 200 chars")
    void testHighlightAndLengthCap() {
        String body = "Distributed search systems like Sift partition inverted indexes across multiple nodes. " +
            "Queries are routed through a scatter-gather broker and results are merged using a min-heap.";

        String snippet = generator.generateSnippet(body, Set.of("sift", "scatter", "gather"));
        assertThat(snippet).contains("<em>");
        assertThat(snippet).contains("</em>");
        assertThat(snippet.length()).isLessThanOrEqualTo(250); // with tags
    }

    @Test
    @DisplayName("FR-RES-2: All non-matching characters are escaped safely")
    void testHtmlEscaping() {
        String body = "Comparison: A < B && C > D for search engine optimization.";
        String snippet = generator.generateSnippet(body, Set.of("search"));

        assertThat(snippet).contains("&lt;");
        assertThat(snippet).contains("&gt;");
        assertThat(snippet).contains("&amp;&amp;");
        assertThat(snippet).contains("<em>search</em>");
    }
}
