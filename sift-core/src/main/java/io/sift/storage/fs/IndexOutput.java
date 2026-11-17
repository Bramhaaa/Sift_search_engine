package io.sift.storage.fs;

import java.io.Closeable;
import java.io.IOException;
import java.util.zip.CRC32;

/**
 * Output stream abstraction for writing index files with automatic CRC32 checksum tracking.
 */
public abstract class IndexOutput implements Closeable {

    private final String name;
    protected final CRC32 crc = new CRC32();
    protected long bytesWritten = 0;

    protected IndexOutput(String name) {
        this.name = name;
    }

    public String getName() {
        return name;
    }

    public abstract void writeByte(byte b) throws IOException;

    public void writeBytes(byte[] b, int offset, int length) throws IOException {
        for (int i = 0; i < length; i++) {
            writeByte(b[offset + i]);
        }
    }

    public void writeBytes(byte[] b) throws IOException {
        writeBytes(b, 0, b.length);
    }

    public void writeInt(int v) throws IOException {
        writeByte((byte) (v >>> 24));
        writeByte((byte) (v >>> 16));
        writeByte((byte) (v >>> 8));
        writeByte((byte) v);
    }

    public void writeLong(long v) throws IOException {
        writeInt((int) (v >>> 32));
        writeInt((int) v);
    }

    public void writeString(String s) throws IOException {
        byte[] bytes = s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        writeInt(bytes.length);
        writeBytes(bytes);
    }

    public long getFilePointer() {
        return bytesWritten;
    }

    public long getChecksum() {
        return crc.getValue();
    }

    /**
     * Forces pending writes to non-volatile durable storage (fsync).
     */
    public abstract void sync() throws IOException;

    @Override
    public abstract void close() throws IOException;
}
