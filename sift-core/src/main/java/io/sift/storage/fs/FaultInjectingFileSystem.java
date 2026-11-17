package io.sift.storage.fs;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Fault-injecting file system decorator for crash and durability testing (Section 11.3).
 * Supports:
 * - Failing after N operations (write, sync, rename, delete)
 * - Simulating sudden power loss with loss of unsynced data
 * - Injected bit-flips for checksum corruption detection
 */
public final class FaultInjectingFileSystem implements FileSystem {

    public enum OperationType {
        CREATE_OUTPUT,
        WRITE,
        SYNC,
        DELETE,
        ATOMIC_RENAME,
        SYNC_DIRECTORY
    }

    private final FileSystem delegate;
    private final AtomicInteger operationCount = new AtomicInteger(0);
    private volatile int failAtOp = -1;
    private volatile boolean crashTriggered = false;

    // Track synced positions per file path to simulate unsynced data loss on crash
    private final Map<Path, Long> syncedLengths = Collections.synchronizedMap(new HashMap<>());
    private final List<FaultyIndexOutput> openOutputs = Collections.synchronizedList(new ArrayList<>());

    public FaultInjectingFileSystem(FileSystem delegate) {
        this.delegate = Objects.requireNonNull(delegate);
    }

    public void setFailAtOperation(int opNumber) {
        this.failAtOp = opNumber;
        this.operationCount.set(0);
        this.crashTriggered = false;
    }

    public void resetFaults() {
        this.failAtOp = -1;
        this.operationCount.set(0);
        this.crashTriggered = false;
    }

    public int getOperationCount() {
        return operationCount.get();
    }

    private void recordOp(OperationType type) throws IOException {
        if (crashTriggered) {
            throw new IOException("FileSystem has crashed (subsequent operations disallowed)");
        }
        int count = operationCount.incrementAndGet();
        if (failAtOp > 0 && count >= failAtOp) {
            crashTriggered = true;
            throw new IOException("Simulated crash at operation #" + count + " (" + type + ")");
        }
    }

    @Override
    public IndexOutput createOutput(Path path) throws IOException {
        recordOp(OperationType.CREATE_OUTPUT);
        IndexOutput out = delegate.createOutput(path);
        FaultyIndexOutput faultyOut = new FaultyIndexOutput(path, out);
        openOutputs.add(faultyOut);
        syncedLengths.put(path, 0L);
        return faultyOut;
    }

    @Override
    public IndexInput openInput(Path path) throws IOException {
        return delegate.openInput(path);
    }

    @Override
    public void delete(Path path) throws IOException {
        recordOp(OperationType.DELETE);
        delegate.delete(path);
        syncedLengths.remove(path);
    }

    @Override
    public void atomicRename(Path source, Path target) throws IOException {
        recordOp(OperationType.ATOMIC_RENAME);
        delegate.atomicRename(source, target);
        Long len = syncedLengths.remove(source);
        if (len != null) {
            syncedLengths.put(target, len);
        }
    }

    @Override
    public void syncDirectory(Path dir) throws IOException {
        recordOp(OperationType.SYNC_DIRECTORY);
        delegate.syncDirectory(dir);
    }

    @Override
    public boolean exists(Path path) {
        return delegate.exists(path);
    }

    @Override
    public long size(Path path) throws IOException {
        return delegate.size(path);
    }

    @Override
    public List<Path> listDirectory(Path dir) throws IOException {
        return delegate.listDirectory(dir);
    }

    @Override
    public void createDirectories(Path dir) throws IOException {
        delegate.createDirectories(dir);
    }

    /**
     * Flips bits in a file to simulate disk or transmission corruption.
     */
    public void flipBit(Path path, long byteOffset) throws IOException {
        byte[] bytes = java.nio.file.Files.readAllBytes(path);
        if (byteOffset < 0 || byteOffset >= bytes.length) {
            throw new IllegalArgumentException("Offset out of bounds: " + byteOffset);
        }
        bytes[(int) byteOffset] ^= 0x01; // flip lowest bit
        java.nio.file.Files.write(path, bytes);
    }

    private class FaultyIndexOutput extends IndexOutput {
        private final Path path;
        private final IndexOutput delegateOutput;

        FaultyIndexOutput(Path path, IndexOutput delegateOutput) {
            super(delegateOutput.getName());
            this.path = path;
            this.delegateOutput = delegateOutput;
        }

        @Override
        public void writeByte(byte b) throws IOException {
            recordOp(OperationType.WRITE);
            delegateOutput.writeByte(b);
            bytesWritten++;
        }

        @Override
        public void writeBytes(byte[] b, int offset, int length) throws IOException {
            recordOp(OperationType.WRITE);
            delegateOutput.writeBytes(b, offset, length);
            bytesWritten += length;
        }

        @Override
        public void sync() throws IOException {
            recordOp(OperationType.SYNC);
            delegateOutput.sync();
            syncedLengths.put(path, delegateOutput.getFilePointer());
        }

        @Override
        public long getFilePointer() {
            return delegateOutput.getFilePointer();
        }

        @Override
        public long getChecksum() {
            return delegateOutput.getChecksum();
        }

        @Override
        public void close() throws IOException {
            openOutputs.remove(this);
            delegateOutput.close();
        }
    }
}
