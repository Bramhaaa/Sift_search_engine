package io.sift.storage.wal;

import io.sift.model.Document;
import io.sift.model.Field;
import io.sift.model.FieldType;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * An individual WAL record with serialization and deserialization (Section 9.3).
 */
public record WALRecord(WALRecordType type, long sequenceNumber, Document document, String externalId, long checkpointSeqNo) {

    public static WALRecord put(long seqNo, Document doc) {
        Objects.requireNonNull(doc, "document must not be null");
        return new WALRecord(WALRecordType.PUT, seqNo, doc, doc.id(), 0L);
    }

    public static WALRecord delete(long seqNo, String externalId) {
        Objects.requireNonNull(externalId, "externalId must not be null");
        return new WALRecord(WALRecordType.DELETE, seqNo, null, externalId, 0L);
    }

    public static WALRecord checkpoint(long seqNo, long checkpointSeqNo) {
        return new WALRecord(WALRecordType.CHECKPOINT, seqNo, null, null, checkpointSeqNo);
    }

    public byte[] serializePayload() throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DataOutputStream dos = new DataOutputStream(baos)) {
            switch (type) {
                case PUT -> {
                    dos.writeUTF(document.id());
                    Map<String, Field> fields = document.fields();
                    dos.writeInt(fields.size());
                    for (Field field : fields.values()) {
                        dos.writeUTF(field.name());
                        dos.writeByte(field.type().ordinal());
                        dos.writeUTF(field.value());
                    }
                }
                case DELETE -> {
                    dos.writeUTF(externalId);
                }
                case CHECKPOINT -> {
                    dos.writeLong(checkpointSeqNo);
                }
            }
        }
        return baos.toByteArray();
    }

    public static WALRecord deserialize(WALRecordType type, long seqNo, byte[] payloadBytes) throws IOException {
        try (DataInputStream dis = new DataInputStream(new ByteArrayInputStream(payloadBytes))) {
            switch (type) {
                case PUT -> {
                    String id = dis.readUTF();
                    int fieldCount = dis.readInt();
                    Map<String, Field> fields = new LinkedHashMap<>();
                    FieldType[] types = FieldType.values();
                    for (int i = 0; i < fieldCount; i++) {
                        String name = dis.readUTF();
                        byte typeOrd = dis.readByte();
                        String val = dis.readUTF();
                        fields.put(name, new Field(name, types[typeOrd], val));
                    }
                    return put(seqNo, new Document(id, fields));
                }
                case DELETE -> {
                    String id = dis.readUTF();
                    return delete(seqNo, id);
                }
                case CHECKPOINT -> {
                    long cp = dis.readLong();
                    return checkpoint(seqNo, cp);
                }
            }
        }
        throw new IllegalStateException("Unhandled WAL record type: " + type);
    }
}
