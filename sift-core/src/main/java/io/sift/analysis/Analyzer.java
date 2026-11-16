package io.sift.analysis;

import java.util.List;

/**
 * Text analyzer interface.
 */
public interface Analyzer {

    /**
     * Analyzes raw text into an ordered list of tokens with positions and offsets.
     * Stop words preserve position gaps if skipped.
     */
    List<Token> analyze(String text);

    /**
     * Name identifier for this analyzer.
     */
    String name();

    /**
     * Version of this analyzer implementation.
     */
    int version();
}
