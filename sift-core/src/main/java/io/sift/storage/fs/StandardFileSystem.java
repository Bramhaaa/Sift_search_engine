package io.sift.storage.fs;

import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.stream.Stream;

/**
 * Standard OS filesystem implementation using NIO.2 and FileChannel.
 * Uses buffered reads to avoid syscall-per-byte overhead on segment scans.
 */
public final class StandardFileSystem implements FileSystem {

    private static final int READ_BUFFER_SIZE = 16 * 1024;

    @Override
    public IndexOutput createOutput(Path path) throws IOException {
        createDirectories(path.getParent());
        FileChannel channel = FileChannel.open(path,
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE,
            StandardOpenOption.TRUNCATE_EXISTING);
        return new FileChannelIndexOutput(path.getFileName().toString(), channel, 0L);
    }

    @Override
    public IndexOutput openAppend(Path path) throws IOException {
        createDirectories(path.getParent());
        FileChannel channel = FileChannel.open(path,
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE);
        long initialPos = channel.size();
        channel.position(initialPos);
        return new FileChannelIndexOutput(path.getFileName().toString(), channel, initialPos);
    }

    @Override
    public IndexInput openInput(Path path) throws IOException {
        FileChannel channel = FileChannel.open(path, StandardOpenOption.READ);
        return new BufferedFileChannelIndexInput(path.getFileName().toString(), channel, 0, channel.size());
    }

    @Override
    public void delete(Path path) throws IOException {
        Files.deleteIfExists(path);
    }

    @Override
    public void truncate(Path path, long size) throws IOException {
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.WRITE)) {
            channel.truncate(size);
            channel.force(true);
        }
    }

    @Override
    public void atomicRename(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    @Override
    public void syncDirectory(Path dir) throws IOException {
        if (dir != null && Files.exists(dir)) {
            try (FileChannel channel = FileChannel.open(dir, StandardOpenOption.READ)) {
                channel.force(true);
            } catch (Exception ignored) {
                // Directory syncing is not supported on all operating systems (e.g. Windows)
            }
        }
    }

    @Override
    public Closeable tryLock(Path lockPath) throws IOException {
        createDirectories(lockPath.getParent());
        FileChannel channel = FileChannel.open(lockPath,
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE);
        FileLock lock;
        try {
            lock = channel.tryLock();
        } catch (java.nio.channels.OverlappingFileLockException e) {
            channel.close();
            throw new IOException("Shard lock already held in this JVM: " + lockPath, e);
        }
        if (lock == null) {
            channel.close();
            throw new IOException("Shard lock already held by another process: " + lockPath);
        }
        return () -> {
            try {
                if (lock.isValid()) {
                    lock.release();
                }
            } finally {
                channel.close();
            }
        };
    }

    @Override
    public boolean exists(Path path) {
        return Files.exists(path);
    }

    @Override
    public long size(Path path) throws IOException {
        return Files.size(path);
    }

    @Override
    public List<Path> listDirectory(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.list(dir)) {
            return stream.toList();
        }
    }

    @Override
    public void createDirectories(Path dir) throws IOException {
        if (dir != null && !Files.exists(dir)) {
            Files.createDirectories(dir);
        }
    }

    private static class FileChannelIndexOutput extends IndexOutput {
        private final FileChannel channel;
        private final ByteBuffer singleByteBuf = ByteBuffer.allocate(1);

        FileChannelIndexOutput(String name, FileChannel channel, long initialPos) {
            super(name);
            this.channel = channel;
            this.bytesWritten = initialPos;
        }

        @Override
        public void writeByte(byte b) throws IOException {
            singleByteBuf.clear();
            singleByteBuf.put(b);
            singleByteBuf.flip();
            while (singleByteBuf.hasRemaining()) {
                channel.write(singleByteBuf);
            }
            crc.update(b);
            bytesWritten++;
        }

        @Override
        public void writeBytes(byte[] b, int offset, int length) throws IOException {
            ByteBuffer buffer = ByteBuffer.wrap(b, offset, length);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
            crc.update(b, offset, length);
            bytesWritten += length;
        }

        @Override
        public void sync() throws IOException {
            channel.force(true);
        }

        @Override
        public void close() throws IOException {
            channel.close();
        }
    }

    private static class BufferedFileChannelIndexInput extends IndexInput {
        private final FileChannel channel;
        private final long baseOffset;
        private final long length;
        private final byte[] buffer = new byte[READ_BUFFER_SIZE];
        private long bufferStart = -1;
        private int bufferLen = 0;
        private int bufferPos = 0;
        private final boolean isSlice;

        BufferedFileChannelIndexInput(String name, FileChannel channel, long baseOffset, long length) {
            this(name, channel, baseOffset, length, false);
        }

        private BufferedFileChannelIndexInput(String name, FileChannel channel, long baseOffset, long length, boolean isSlice) {
            super(name);
            this.channel = channel;
            this.baseOffset = baseOffset;
            this.length = length;
            this.isSlice = isSlice;
        }

        private void refill() throws IOException {
            long pos = getFilePointer();
            if (pos >= length) {
                throw new EOFException("EOF reached at " + pos + " in " + getName());
            }
            int toRead = (int) Math.min(buffer.length, length - pos);
            ByteBuffer bb = ByteBuffer.wrap(buffer, 0, toRead);
            int totalRead = 0;
            while (totalRead < toRead) {
                int n = channel.read(bb, baseOffset + pos + totalRead);
                if (n == -1) {
                    break;
                }
                totalRead += n;
            }
            if (totalRead == 0) {
                throw new EOFException("EOF reached reading from " + getName());
            }
            bufferStart = pos;
            bufferLen = totalRead;
            bufferPos = 0;
        }

        @Override
        public byte readByte() throws IOException {
            if (bufferStart < 0 || bufferPos >= bufferLen) {
                refill();
            }
            return buffer[bufferPos++];
        }

        @Override
        public void readBytes(byte[] b, int offset, int len) throws IOException {
            if (len == 0) return;
            long pos = getFilePointer();
            if (pos + len > length) {
                throw new EOFException("EOF reached reading " + len + " bytes at " + pos + " in " + getName());
            }
            int remaining = len;
            int outOffset = offset;
            while (remaining > 0) {
                if (bufferStart < 0 || bufferPos >= bufferLen) {
                    if (remaining >= buffer.length) {
                        // Direct read into destination buffer for large reads
                        ByteBuffer bb = ByteBuffer.wrap(b, outOffset, remaining);
                        int totalRead = 0;
                        while (totalRead < remaining) {
                            int n = channel.read(bb, baseOffset + pos + totalRead);
                            if (n == -1) {
                                throw new EOFException("Unexpected EOF in " + getName());
                            }
                            totalRead += n;
                        }
                        bufferStart = pos + totalRead;
                        bufferLen = 0;
                        bufferPos = 0;
                        return;
                    }
                    refill();
                }
                int avail = bufferLen - bufferPos;
                int copy = Math.min(avail, remaining);
                System.arraycopy(buffer, bufferPos, b, outOffset, copy);
                bufferPos += copy;
                outOffset += copy;
                remaining -= copy;
                pos += copy;
            }
        }

        @Override
        public long getFilePointer() {
            return bufferStart < 0 ? 0L : bufferStart + bufferPos;
        }

        @Override
        public void seek(long pos) throws IOException {
            if (pos < 0 || pos > length) {
                throw new IOException("Seek position " + pos + " out of bounds [0, " + length + "] in " + getName());
            }
            if (bufferStart >= 0 && pos >= bufferStart && pos <= bufferStart + bufferLen) {
                bufferPos = (int) (pos - bufferStart);
            } else {
                bufferStart = pos;
                bufferLen = 0;
                bufferPos = 0;
            }
        }

        @Override
        public long length() {
            return length;
        }

        @Override
        public IndexInput slice(String sliceDescription, long offset, long sliceLength) throws IOException {
            if (offset < 0 || sliceLength < 0 || offset + sliceLength > this.length) {
                throw new IllegalArgumentException("Slice out of bounds");
            }
            return new BufferedFileChannelIndexInput(sliceDescription, channel, baseOffset + offset, sliceLength, true);
        }

        @Override
        public void close() throws IOException {
            if (!isSlice) {
                channel.close();
            }
        }
    }
}
