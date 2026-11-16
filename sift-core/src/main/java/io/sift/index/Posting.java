package io.sift.index;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * A posting entry for a single term in a single document:
 * internal doc ID, term frequency, and token positions.
 */
public final class Posting {

    private final int docId;
    private int termFrequency;
    private final List<Integer> positions;

    public Posting(int docId) {
        this.docId = docId;
        this.termFrequency = 0;
        this.positions = new ArrayList<>();
    }

    public Posting(int docId, int termFrequency, List<Integer> positions) {
        this.docId = docId;
        this.termFrequency = termFrequency;
        this.positions = new ArrayList<>(positions);
    }

    public int docId() {
        return docId;
    }

    public int termFrequency() {
        return termFrequency;
    }

    public List<Integer> positions() {
        return Collections.unmodifiableList(positions);
    }

    public void addPosition(int position) {
        this.positions.add(position);
        this.termFrequency++;
    }
}
