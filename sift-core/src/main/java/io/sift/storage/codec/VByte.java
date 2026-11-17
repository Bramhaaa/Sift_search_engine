package io.sift.storage.codec;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Variable-byte integer and long compression codec (FR-IDX-3).
 * Uses 7 bits per byte for payload, with bit 7 as continuation flag.
 */
public final class VByte {

    private VByte() {}

    /**
     * Writes a non-negative integer using variable-byte encoding.
     */
    public static void writeVInt(OutputStream out, int value) throws IOException {
        if (value < 0) {
            throw new IllegalArgumentException("VByte supports non-negative integers: " + value);
        }
        while ((value & ~0x7F) != 0) {
            out.write((byte) ((value & 0x7F) | 0x80));
            value >>>= 7;
        }
        out.write((byte) (value & 0x7F));
    }

    /**
     * Reads a variable-byte encoded integer.
     */
    public static int readVInt(InputStream in) throws IOException {
        int result = 0;
        int shift = 0;
        while (true) {
            int b = in.read();
            if (b == -1) {
                throw new EOFException("Unexpected EOF while reading VInt");
            }
            result |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                return result;
            }
            shift += 7;
            if (shift > 35) {
                throw new IOException("Corrupted VInt: excessive length");
            }
        }
    }

    /**
     * Writes a non-negative long using variable-byte encoding.
     */
    public static void writeVLong(OutputStream out, long value) throws IOException {
        if (value < 0) {
            throw new IllegalArgumentException("VByte supports non-negative longs: " + value);
        }
        while ((value & ~0x7FL) != 0) {
            out.write((byte) (((int) (value & 0x7F)) | 0x80));
            value >>>= 7;
        }
        out.write((byte) ((int) (value & 0x7F)));
    }

    /**
     * Reads a variable-byte encoded long.
     */
    public static long readVLong(InputStream in) throws IOException {
        long result = 0;
        int shift = 0;
        while (true) {
            int b = in.read();
            if (b == -1) {
                throw new EOFException("Unexpected EOF while reading VLong");
            }
            result |= ((long) (b & 0x7F)) << shift;
            if ((b & 0x80) == 0) {
                return result;
            }
            shift += 7;
            if (shift > 70) {
                throw new IOException("Corrupted VLong: excessive length");
            }
        }
    }
}
