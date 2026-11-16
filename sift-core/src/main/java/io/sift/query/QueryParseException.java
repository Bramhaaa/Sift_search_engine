package io.sift.query;

/**
 * Exception thrown when a query string cannot be parsed.
 * Contains the character position where the error occurred.
 */
public class QueryParseException extends RuntimeException {

    private final int position;

    public QueryParseException(String message, int position) {
        super(message + (position >= 0 ? " at position " + position : ""));
        this.position = position;
    }

    public int position() {
        return position;
    }
}
