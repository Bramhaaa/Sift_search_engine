package io.sift.highlight;

import io.sift.analysis.Analyzer;
import io.sift.analysis.Token;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Generates highlighted snippets up to 200 characters (FR-RES-2).
 * Finds the window with the most distinct query terms.
 * Escapes non-highlighted characters safely.
 */
public final class SnippetGenerator {

    public static final int DEFAULT_MAX_LENGTH = 200;
    public static final String PRE_TAG = "<em>";
    public static final String POST_TAG = "</em>";

    private final Analyzer analyzer;
    private final int maxLength;

    public SnippetGenerator(Analyzer analyzer) {
        this(analyzer, DEFAULT_MAX_LENGTH);
    }

    public SnippetGenerator(Analyzer analyzer, int maxLength) {
        this.analyzer = Objects.requireNonNull(analyzer, "Analyzer must not be null");
        this.maxLength = maxLength > 0 ? maxLength : DEFAULT_MAX_LENGTH;
    }

    public String generateSnippet(String text, Set<String> queryTerms) {
        if (text == null || text.isBlank() || queryTerms == null || queryTerms.isEmpty()) {
            return truncateAndEscape(text != null ? text : "", maxLength);
        }

        List<Token> tokens = analyzer.analyze(text);
        if (tokens.isEmpty()) {
            return truncateAndEscape(text, maxLength);
        }

        // Find all token occurrences that match query terms
        List<Token> matchingTokens = new ArrayList<>();
        for (Token t : tokens) {
            if (queryTerms.contains(t.text().toLowerCase(Locale.ROOT))) {
                matchingTokens.add(t);
            }
        }

        if (matchingTokens.isEmpty()) {
            return truncateAndEscape(text, maxLength);
        }

        // Find the best window of length <= maxLength that contains the maximum distinct matching query terms
        int bestStart = 0;
        int bestEnd = Math.min(text.length(), maxLength);
        int maxDistinct = 0;

        for (int i = 0; i < matchingTokens.size(); i++) {
            Token startToken = matchingTokens.get(i);
            int windowStart = Math.max(0, startToken.startOffset() - 20);
            int windowEnd = Math.min(text.length(), windowStart + maxLength);

            if (windowEnd - windowStart < maxLength && windowEnd == text.length()) {
                windowStart = Math.max(0, windowEnd - maxLength);
            }

            Set<String> distinctInWindow = new HashSet<>();
            for (int j = i; j < matchingTokens.size(); j++) {
                Token t = matchingTokens.get(j);
                if (t.endOffset() <= windowEnd && t.startOffset() >= windowStart) {
                    distinctInWindow.add(t.text());
                } else if (t.startOffset() > windowEnd) {
                    break;
                }
            }

            if (distinctInWindow.size() > maxDistinct) {
                maxDistinct = distinctInWindow.size();
                bestStart = windowStart;
                bestEnd = windowEnd;
            }
        }

        // Adjust bestStart/bestEnd to avoid chopping words in the middle if possible
        if (bestStart > 0) {
            int space = text.indexOf(' ', bestStart);
            if (space != -1 && space < bestStart + 15) {
                bestStart = space + 1;
            }
        }
        if (bestEnd < text.length()) {
            int lastSpace = text.lastIndexOf(' ', bestEnd);
            if (lastSpace > bestEnd - 15 && lastSpace > bestStart) {
                bestEnd = lastSpace;
            }
        }

        // Highlight matching tokens within [bestStart, bestEnd]
        StringBuilder snippet = new StringBuilder();
        if (bestStart > 0) {
            snippet.append("... ");
        }

        int cursor = bestStart;
        for (Token t : matchingTokens) {
            if (t.startOffset() < bestStart || t.endOffset() > bestEnd) {
                continue;
            }
            if (t.startOffset() > cursor) {
                snippet.append(escapeHtml(text.substring(cursor, t.startOffset())));
            }
            snippet.append(PRE_TAG);
            snippet.append(escapeHtml(text.substring(t.startOffset(), t.endOffset())));
            snippet.append(POST_TAG);
            cursor = t.endOffset();
        }

        if (cursor < bestEnd) {
            snippet.append(escapeHtml(text.substring(cursor, bestEnd)));
        }

        if (bestEnd < text.length()) {
            snippet.append(" ...");
        }

        return snippet.toString();
    }

    private static String truncateAndEscape(String text, int max) {
        if (text.length() <= max) {
            return escapeHtml(text);
        }
        int end = Math.min(text.length(), max);
        int space = text.lastIndexOf(' ', end);
        if (space > max - 20) {
            end = space;
        }
        return escapeHtml(text.substring(0, end)) + " ...";
    }

    private static String escapeHtml(String s) {
        StringBuilder out = new StringBuilder(Math.max(16, s.length()));
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }
}
