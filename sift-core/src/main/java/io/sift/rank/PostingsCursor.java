package io.sift.rank;

import java.io.IOException;

/**
 * Block-aware posting list iterator supporting skip-pointer {@link #advance(int)} and
 * Block-Max WAND shallow upper-bound queries.
 */
public interface PostingsCursor {

    int NO_MORE_DOCS = Integer.MAX_VALUE;

    /** Current document ID, or -1 before first call, or {@link #NO_MORE_DOCS} when exhausted. */
    int docId();

    /** Term frequency in the current document. */
    int freq();

    /** Advances to the next document in the posting list. */
    int nextDoc() throws IOException;

    /** Advances to the first document with {@code docId >= target} using skip pointers. */
    int advance(int target) throws IOException;

    /**
     * Shallowly positions the block cursor at the block containing {@code target} without
     * decompressing postings, returning the maximum docId of that block (or {@link #NO_MORE_DOCS}).
     */
    int advanceShallow(int target);

    /** Maximum term frequency in the current shallow block. */
    int blockMaxTf();

    /** Minimum document length (>= 1) in the current shallow block. */
    int blockMinDocLen();

    /** Global maximum term frequency across all blocks in this posting list. */
    int globalMaxTf();

    /** Global minimum document length (>= 1) across all blocks in this posting list. */
    int globalMinDocLen();

    /** Number of postings decoded/visited by this cursor (for query profiling). */
    long postingsVisited();

    /** Number of 128-doc blocks skipped without decoding (for query profiling). */
    long blocksSkipped();
}
