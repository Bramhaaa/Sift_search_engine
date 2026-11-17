package io.sift.storage.segment;

import java.io.IOException;

/**
 * Thrown when an index file fails checksum validation or contains invalid magic/footer headers.
 */
public class CorruptIndexException extends IOException {

    public CorruptIndexException(String message) {
        super(message);
    }

    public CorruptIndexException(String message, Throwable cause) {
        super(message, cause);
    }
}
