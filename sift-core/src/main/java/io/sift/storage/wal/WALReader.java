package io.sift.storage.wal;

import io.sift.storage.fs.FileSystem;
import io.sift.storage.fs.IndexInput;
import io.sift.storage.segment.CodecUtil;
import io.sift.storage.segment.CorruptIndexException;

import java.io.EOFException;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.zip.CRC32;

/**
 * Reads WAL records and performs crash-recovery replay and torn-write truncation (Section 9.3).
 */
public final class WALReader {

    private final FileSystem fs;
    private final Path walPath;

    public WALReader(FileSystem fs, Path walPath) {
        this.fs = Objects.requireNonNull(fs);
        this.walPath = Objects.requireNonNull(walPath);
    }

    public List<WALRecord> readAndRecover(long minSeqNoToReplay) throws IOException {
        if (!fs.exists(walPath) || fs.size(walPath) == 0) {
            return List.of();
        }

        List<WALRecord> validRecords = new ArrayList<>();
        long lastValidFilePointer = 0;
        long fileLength = fs.size(walPath);

        try (IndexInput in = fs.openInput(walPath)) {
            CodecUtil.checkHeader(in, WALWriter.CODEC_WAL, 1, 1);
            lastValidFilePointer = in.getFilePointer();

            while (in.getFilePointer() < in.length()) {
                long recordStartPos = in.getFilePointer();
                try {
                    int recordLen = in.readInt();
                    if (recordLen <= 0 || in.getFilePointer() + recordLen - 4 > in.length()) {
                        // Incomplete or invalid length
                        handleTornOrCorrupt(recordStartPos, in.length());
                        break;
                    }

                    byte typeCode = in.readByte();
                    long seqNo = in.readLong();
                    int payloadLen = in.readInt();
                    if (payloadLen < 0 || payloadLen > recordLen) {
                        handleTornOrCorrupt(recordStartPos, in.length());
                        break;
                    }

                    byte[] payload = new byte[payloadLen];
                    in.readBytes(payload, 0, payloadLen);
                    long expectedChecksum = in.readLong();

                    CRC32 crc = new CRC32();
                    crc.update(typeCode);
                    updateCrcLong(crc, seqNo);
                    crc.update(payload);
                    long actualChecksum = crc.getValue();

                    if (actualChecksum != expectedChecksum) {
                        handleTornOrCorrupt(recordStartPos, in.length());
                        break;
                    }

                    WALRecordType type = WALRecordType.fromCode(typeCode);
                    WALRecord record = WALRecord.deserialize(type, seqNo, payload);

                    if (seqNo > minSeqNoToReplay) {
                        validRecords.add(record);
                    }

                    lastValidFilePointer = in.getFilePointer();
                } catch (EOFException e) {
                    // Torn record at the end of the log
                    handleTornOrCorrupt(recordStartPos, in.length());
                    break;
                }
            }
        }

        // If file had a torn trailing write, truncate to last valid position
        if (lastValidFilePointer < fileLength) {
            truncateTo(lastValidFilePointer);
        }

        return validRecords;
    }

    private void handleTornOrCorrupt(long startOffset, long totalLength) throws IOException {
        // If remaining bytes are less than a full header or at the very tail, it's a torn write
        // If there's significantly more data ahead, it's corrupted middle log
        long remaining = totalLength - startOffset;
        if (remaining > 64 * 1024) { // over 64KB unreadable in middle of log
            throw new CorruptIndexException("Corrupted WAL record at offset " + startOffset + " followed by " + remaining + " unread bytes");
        }
        // Valid torn write at tail: truncate silently
    }

    private void truncateTo(long validLength) throws IOException {
        byte[] validBytes = new byte[(int) validLength];
        try (IndexInput in = fs.openInput(walPath)) {
            in.readBytes(validBytes, 0, (int) validLength);
        }
        fs.delete(walPath);
        try (var out = fs.createOutput(walPath)) {
            out.writeBytes(validBytes);
            out.sync();
        }
    }

    private static void updateCrcLong(CRC32 crc, long val) {
        crc.update((int) (val >>> 56));
        crc.update((int) (val >>> 48));
        crc.update((int) (val >>> 40));
        crc.update((int) (val >>> 32));
        crc.update((int) (val >>> 24));
        crc.update((int) (val >>> 16));
        crc.update((int) (val >>> 8));
        crc.update((int) val);
    }
}
