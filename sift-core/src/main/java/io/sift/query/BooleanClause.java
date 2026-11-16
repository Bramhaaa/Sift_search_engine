package io.sift.query;

import java.util.Objects;

/**
 * A clause within a BooleanQuery.
 */
public record BooleanClause(Query query, Occur occur) {

    public enum Occur {
        MUST,     // AND
        SHOULD,   // OR
        MUST_NOT  // NOT
    }

    public BooleanClause {
        Objects.requireNonNull(query, "query must not be null");
        Objects.requireNonNull(occur, "occur must not be null");
    }

    public static BooleanClause must(Query query) {
        return new BooleanClause(query, Occur.MUST);
    }

    public static BooleanClause should(Query query) {
        return new BooleanClause(query, Occur.SHOULD);
    }

    public static BooleanClause mustNot(Query query) {
        return new BooleanClause(query, Occur.MUST_NOT);
    }
}
