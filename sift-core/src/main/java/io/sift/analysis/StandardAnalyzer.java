package io.sift.analysis;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Standard Sift Analyzer:
 * 1. NFC Unicode Normalization
 * 2. Alphanumeric tokenization (splitting on whitespace, punctuation, hyphens; handling intra-word apostrophes)
 * 3. Lowercasing
 * 4. Stop word removal (preserves position gaps)
 * 5. Martin Porter 1980 Stemmer
 * 6. Drops tokens exceeding 255 characters (FR-ANA-5)
 */
public final class StandardAnalyzer implements Analyzer {

    public static final String NAME = "standard";
    public static final int VERSION = 1;
    public static final int MAX_TOKEN_LENGTH = 255;

    private final Set<String> stopWords;
    private final PorterStemmer stemmer;
    private final boolean stemmingEnabled;
    private final AtomicLong droppedOversizedTokens = new AtomicLong(0);

    public StandardAnalyzer() {
        this(StopWords.DEFAULT_ENGLISH_STOP_WORDS, true);
    }

    public StandardAnalyzer(Set<String> stopWords, boolean stemmingEnabled) {
        this.stopWords = stopWords == null ? Collections.emptySet() : Collections.unmodifiableSet(stopWords);
        this.stemmingEnabled = stemmingEnabled;
        this.stemmer = new PorterStemmer();
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public int version() {
        return VERSION;
    }

    public long getDroppedOversizedTokensCount() {
        return droppedOversizedTokens.get();
    }

    @Override
    public List<Token> analyze(String text) {
        if (text == null || text.isEmpty()) {
            return Collections.emptyList();
        }

        // 1. Unicode NFC Normalization
        String normalized = Normalizer.normalize(text, Normalizer.Form.NFC);
        List<Token> tokens = new ArrayList<>();

        int length = normalized.length();
        int tokenStart = -1;
        int currentPosition = 0;

        StringBuilder currentWord = new StringBuilder();

        for (int i = 0; i < length; i++) {
            char c = normalized.charAt(i);

            if (Character.isLetterOrDigit(c)) {
                if (tokenStart == -1) {
                    tokenStart = i;
                }
                currentWord.append(Character.toLowerCase(c));
            } else if (c == '\'' && tokenStart != -1 && i + 1 < length && Character.isLetterOrDigit(normalized.charAt(i + 1))) {
                // Intra-word apostrophe (e.g. don't -> dont): omit apostrophe, continue word
                continue;
            } else {
                // Boundary hit
                if (tokenStart != -1) {
                    emitToken(currentWord.toString(), tokenStart, i, currentPosition++, tokens);
                    currentWord.setLength(0);
                    tokenStart = -1;
                }
            }
        }

        if (tokenStart != -1) {
            emitToken(currentWord.toString(), tokenStart, length, currentPosition, tokens);
        }

        return tokens;
    }

    private void emitToken(String rawWord, int startOffset, int endOffset, int position, List<Token> out) {
        if (rawWord.length() > MAX_TOKEN_LENGTH) {
            droppedOversizedTokens.incrementAndGet();
            return;
        }

        // Check stop words: stop words still consume position, but are omitted from token list
        if (stopWords.contains(rawWord)) {
            return;
        }

        String stemmed = stemmingEnabled ? stemmer.stem(rawWord) : rawWord;
        out.add(new Token(stemmed, position, startOffset, endOffset));
    }
}
