package io.sift.storage.fs;

import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Random-access input stream abstraction for reading index files.
 */
public abstract class IndexInput implements Closeable {

    private final String name;

    protected IndexInput(String name) {
        this.name = name;
    }

    public String getName() {
        return name;
    }

    public abstract byte readByte() throws IOException;

    public void readBytes(byte[] b, int offset, int length) throws IOException {
        for (int i = 0; i < length; i++) {
            b[offset + i] = readByte();
        }
    }

    public int readInt() throws IOException {
        int b1 = readByte() & 0xFF;
        int b2 = readByte() & 0xFF;
        int b3 = readByte() & 0xFF;
        int b4 = readByte() & 0xFF;
        return (b1 << 24) | (b2 << 16) | (b3 << 8) | b4;
    }

    public long readLong() throws IOException {
        long high = readInt() & 0xFFFFFFFFL;
        long low = readInt() & 0xFFFFFFFFL;
        return (high << 32) | low;
    }

    public String readString() throws IOException {
        int length = readInt();
        if (length < 0) {
            throw new IOException("Corrupted string length: " + length);
        }
        byte[] bytes = new byte[length];
        readBytes(bytes, 0, length);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    public abstract long getFilePointer();

    public abstract void seek(long pos) throws IOException;

    public abstract long length();

    public abstract IndexInput slice(String sliceName, long offset, long length) throws IOException;

    @Override
    public abstract void close() throws IOException;
}
