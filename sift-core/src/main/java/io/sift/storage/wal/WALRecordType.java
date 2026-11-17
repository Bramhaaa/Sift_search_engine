package io.sift.storage.wal;

/**
 * Types of records stored in the Write-Ahead Log (Section 9.3).
 */
public enum WALRecordType {
    PUT((byte) 1),
    DELETE((byte) 2),
    CHECKPOINT((byte) 3);

    private final byte code;

    WALRecordType(byte code) {
        this.code = code;
    }

    public byte code() {
        return code;
    }

    public static WALRecordType fromCode(byte code) {
        for (WALRecordType type : values()) {
            if (type.code == code) {
                return type;
            }
        }
        throw new IllegalArgumentException("Unknown WALRecordType code: " + code);
    }
}
