package io.sift.analysis;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class StandardAnalyzerTest {

    private final StandardAnalyzer analyzer = new StandardAnalyzer();

    @Test
    @DisplayName("Analyzes simple text, lowercases, removes stop words, and stems")
    void testBasicAnalysis() {
        List<Token> tokens = analyzer.analyze("The quick brown foxes were jumping over the lazy dogs");

        // "the" and "were" and "over" are stop words
        // "the" pos 0 (stop)
        // "quick" pos 1
        // "brown" pos 2
        // "foxes" pos 3 -> "fox"
        // "were" pos 4 (stop)
        // "jumping" pos 5 -> "jump"
        // "over" pos 6 (stop)
        // "the" pos 7 (stop)
        // "lazy" pos 8 -> "lazi"
        // "dogs" pos 9 -> "dog"

        List<String> tokenTexts = tokens.stream().map(Token::text).toList();
        assertThat(tokenTexts).containsExactly("quick", "brown", "fox", "jump", "lazi", "dog");

        // Verify position gaps are preserved
        List<Integer> positions = tokens.stream().map(Token::position).toList();
        assertThat(positions).containsExactly(1, 2, 3, 5, 8, 9);
    }

    @Test
    @DisplayName("Handles intra-word apostrophes and hyphens properly")
    void testApostropheAndHyphen() {
        // "don't" -> "dont"
        // "state-of-the-art" -> "state", "of" (stop), "the" (stop), "art"
        List<Token> tokens = analyzer.analyze("state-of-the-art don't");
        List<String> texts = tokens.stream().map(Token::text).toList();
        assertThat(texts).contains("state", "art", "dont");
    }

    @Test
    @DisplayName("Tokens over 255 characters are dropped and metric is incremented (FR-ANA-5)")
    void testOversizedToken() {
        String hugeWord = "a".repeat(256);
        String normalWord = "search";
        List<Token> tokens = analyzer.analyze(hugeWord + " " + normalWord);

        assertThat(tokens).hasSize(1);
        assertThat(tokens.getFirst().text()).isEqualTo("search");
        assertThat(analyzer.getDroppedOversizedTokensCount()).isGreaterThanOrEqualTo(1);
    }
}
