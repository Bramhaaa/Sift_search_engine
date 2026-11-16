package io.sift.model;

import java.util.Objects;

/**
 * A named field in a document.
 */
public record Field(String name, FieldType type, String value) {

    public Field {
        Objects.requireNonNull(name, "Field name must not be null");
        Objects.requireNonNull(type, "Field type must not be null");
        Objects.requireNonNull(value, "Field value must not be null");
    }

    public static Field text(String name, String value) {
        return new Field(name, FieldType.TEXT, value);
    }

    public static Field keyword(String name, String value) {
        return new Field(name, FieldType.KEYWORD, value);
    }

    public static Field stored(String name, String value) {
        return new Field(name, FieldType.STORED_ONLY, value);
    }
}
