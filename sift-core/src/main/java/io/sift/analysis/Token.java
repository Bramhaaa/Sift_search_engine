package io.sift.analysis;

import java.util.Objects;

/**
 * Represents an analyzed token with position and character offsets.
 */
public record Token(String text, int position, int startOffset, int endOffset) {

    public Token {
        Objects.requireNonNull(text, "text must not be null");
        if (position < 0) {
            throw new IllegalArgumentException("position must be non-negative: " + position);
        }
        if (startOffset < 0 || endOffset < startOffset) {
            throw new IllegalArgumentException("Invalid offsets: [" + startOffset + ", " + endOffset + "]");
        }
    }

    public Token withText(String newText) {
        return new Token(newText, position, startOffset, endOffset);
    }
}
