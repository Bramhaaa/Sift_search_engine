package io.sift.storage.segment;

import io.sift.storage.fs.IndexInput;
import io.sift.storage.fs.IndexOutput;

import java.io.IOException;
import java.util.zip.CRC32;

/**
 * Standard utility for writing and verifying segment headers, footers, and CRC32 checksums (FR-IDX-5).
 */
public final class CodecUtil {

    public static final int MAGIC_HEADER = 0x53494654; // ASCII "SIFT"
    public static final int MAGIC_FOOTER = 0xDEADBEEF;
    public static final int FOOTER_LENGTH = 12; // 4 bytes MAGIC_FOOTER + 8 bytes CRC32

    private CodecUtil() {}

    public static void writeHeader(IndexOutput out, String codecName, int version) throws IOException {
        out.writeInt(MAGIC_HEADER);
        out.writeString(codecName);
        out.writeInt(version);
    }

    public static int checkHeader(IndexInput in, String expectedCodecName, int minVersion, int maxVersion) throws IOException {
        int magic = in.readInt();
        if (magic != MAGIC_HEADER) {
            throw new CorruptIndexException("Invalid magic header in " + in.getName() + ": expected "
                + Integer.toHexString(MAGIC_HEADER) + ", found " + Integer.toHexString(magic));
        }

        String actualCodecName = in.readString();
        if (!actualCodecName.equals(expectedCodecName)) {
            throw new CorruptIndexException("Codec mismatch in " + in.getName() + ": expected "
                + expectedCodecName + ", found " + actualCodecName);
        }

        int version = in.readInt();
        if (version < minVersion || version > maxVersion) {
            throw new CorruptIndexException("Unsupported version in " + in.getName() + ": " + version
                + " (supported: [" + minVersion + ", " + maxVersion + "])");
        }

        return version;
    }

    public static void writeFooter(IndexOutput out) throws IOException {
        long checksum = out.getChecksum();
        out.writeInt(MAGIC_FOOTER);
        out.writeLong(checksum);
    }

    public static void checkFooter(IndexInput in) throws IOException {
        long fileLen = in.length();
        if (fileLen < FOOTER_LENGTH) {
            throw new CorruptIndexException("File " + in.getName() + " is too small to contain a footer: length=" + fileLen);
        }

        // Calculate CRC32 of all bytes up to the footer
        long dataLen = fileLen - FOOTER_LENGTH;
        in.seek(0);
        CRC32 crc = new CRC32();
        byte[] buffer = new byte[8192];
        long remaining = dataLen;
        while (remaining > 0) {
            int toRead = (int) Math.min(buffer.length, remaining);
            in.readBytes(buffer, 0, toRead);
            crc.update(buffer, 0, toRead);
            remaining -= toRead;
        }

        int magic = in.readInt();
        if (magic != MAGIC_FOOTER) {
            throw new CorruptIndexException("Invalid magic footer in " + in.getName() + ": expected "
                + Integer.toHexString(MAGIC_FOOTER) + ", found " + Integer.toHexString(magic));
        }

        long expectedChecksum = in.readLong();
        long actualChecksum = crc.getValue();
        if (actualChecksum != expectedChecksum) {
            throw new CorruptIndexException("Checksum verification failed in " + in.getName()
                + ": expected " + expectedChecksum + ", actual " + actualChecksum);
        }
    }
}
