package io.sift.storage.wal;

import io.sift.storage.fs.FileSystem;
import io.sift.storage.fs.IndexOutput;
import io.sift.storage.segment.CodecUtil;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.CRC32;

/**
 * Write-Ahead Log writer (FR-ING-3, Section 9.3).
 * Appends checksummed records and enforces fsync policies.
 */
public final class WALWriter implements Closeable {

    public static final String CODEC_WAL = "SiftWAL";
    public static final int VERSION = 1;

    private final FileSystem fs;
    private final Path walPath;
    private final SyncPolicy syncPolicy;
    private final IndexOutput out;
    private final AtomicLong nextSeqNo = new AtomicLong(1);

    public WALWriter(FileSystem fs, Path walPath, SyncPolicy syncPolicy, long startSeqNo) throws IOException {
        this.fs = Objects.requireNonNull(fs);
        this.walPath = Objects.requireNonNull(walPath);
        this.syncPolicy = Objects.requireNonNull(syncPolicy);
        this.nextSeqNo.set(startSeqNo);

        boolean isNew = !fs.exists(walPath) || fs.size(walPath) == 0;
        this.out = fs.createOutput(walPath);
        if (isNew) {
            CodecUtil.writeHeader(out, CODEC_WAL, VERSION);
            out.sync();
        }
    }

    public synchronized long append(WALRecord record) throws IOException {
        long seqNo = nextSeqNo.getAndIncrement();
        byte[] payload = record.serializePayload();

        // Calculate CRC32 of [type][seqNo][payload]
        CRC32 crc = new CRC32();
        crc.update(record.type().code());
        updateCrcLong(crc, seqNo);
        crc.update(payload);
        long recordChecksum = crc.getValue();

        // Record wire length: 1 (type) + 8 (seqNo) + 4 (payloadLen) + payload.length
        int recordLen = 1 + 8 + 4 + payload.length;

        out.writeInt(recordLen);
        out.writeByte(record.type().code());
        out.writeLong(seqNo);
        out.writeInt(payload.length);
        out.writeBytes(payload);
        out.writeLong(recordChecksum);

        if (syncPolicy == SyncPolicy.EVERY_REQUEST) {
            out.sync();
        }

        return seqNo;
    }

    public synchronized void sync() throws IOException {
        out.sync();
    }

    public long nextSeqNo() {
        return nextSeqNo.get();
    }

    @Override
    public synchronized void close() throws IOException {
        out.sync();
        out.close();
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
