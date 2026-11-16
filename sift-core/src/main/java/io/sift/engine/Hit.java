package io.sift.engine;

import java.util.Objects;

/**
 * A search hit returned in results.
 */
public record Hit(String id, double score, String title, String snippet) {
    public Hit {
        Objects.requireNonNull(id, "Hit ID must not be null");
        Objects.requireNonNull(title, "Title must not be null");
        Objects.requireNonNull(snippet, "Snippet must not be null");
    }
}
