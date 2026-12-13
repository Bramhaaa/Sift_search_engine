package io.sift.rank;

/**
 * Controls whether top-K disjunctions use Block-Max WAND pruning or exhaustive scoring.
 */
public enum ScoringMode {
    /** Automatically select Block-Max WAND for pure top-K disjunctions and exhaustive otherwise. */
    AUTO,
    /** Force Block-Max WAND whenever applicable. */
    WAND,
    /** Force exhaustive scoring (reference path). */
    EXHAUSTIVE
}
