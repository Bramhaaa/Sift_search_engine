package io.sift.model;

/**
 * Supported field types in Sift.
 */
public enum FieldType {
    /**
     * Full-text analyzed field (split into tokens, stemmed, indexed with positions).
     */
    TEXT,

    /**
     * Unanalyzed exact-match keyword.
     */
    KEYWORD,

    /**
     * Stored for presentation only; not searchable.
     */
    STORED_ONLY
}
