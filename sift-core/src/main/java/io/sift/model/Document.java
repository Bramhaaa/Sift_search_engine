package io.sift.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * A document to be indexed and searched in Sift.
 */
public final class Document {

    private final String id;
    private final Map<String, Field> fields;

    public Document(String id, Map<String, Field> fields) {
        this.id = Objects.requireNonNull(id, "Document ID must not be null");
        if (id.isBlank()) {
            throw new IllegalArgumentException("Document ID must not be blank");
        }
        this.fields = Collections.unmodifiableMap(new LinkedHashMap<>(fields));
    }

    public String id() {
        return id;
    }

    public Map<String, Field> fields() {
        return fields;
    }

    public Optional<Field> getField(String name) {
        return Optional.ofNullable(fields.get(name));
    }

    public Optional<String> getFieldValue(String name) {
        return getField(name).map(Field::value);
    }

    public String title() {
        return getFieldValue("title").orElse("");
    }

    public String body() {
        return getFieldValue("body").orElse("");
    }

    public static Builder builder(String id) {
        return new Builder(id);
    }

    public static class Builder {
        private final String id;
        private final Map<String, Field> fields = new LinkedHashMap<>();

        public Builder(String id) {
            this.id = id;
        }

        public Builder add(Field field) {
            fields.put(field.name(), field);
            return this;
        }

        public Builder addText(String name, String value) {
            return add(Field.text(name, value));
        }

        public Builder addKeyword(String name, String value) {
            return add(Field.keyword(name, value));
        }

        public Builder addStored(String name, String value) {
            return add(Field.stored(name, value));
        }

        public Builder title(String title) {
            return addText("title", title);
        }

        public Builder body(String body) {
            return addText("body", body);
        }

        public Document build() {
            return new Document(id, fields);
        }
    }
}
