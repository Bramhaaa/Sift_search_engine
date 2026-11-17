package io.sift.storage.fs;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.stream.Stream;

/**
 * Standard OS filesystem implementation using NIO.2 and FileChannel.
 */
public final class StandardFileSystem implements FileSystem {

    @Override
    public IndexOutput createOutput(Path path) throws IOException {
        createDirectories(path.getParent());
        FileChannel channel = FileChannel.open(path,
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE,
            StandardOpenOption.TRUNCATE_EXISTING);
        return new FileChannelIndexOutput(path.getFileName().toString(), channel);
    }

    @Override
    public IndexInput openInput(Path path) throws IOException {
        FileChannel channel = FileChannel.open(path, StandardOpenOption.READ);
        return new FileChannelIndexInput(path.getFileName().toString(), channel, 0, channel.size());
    }

    @Override
    public void delete(Path path) throws IOException {
        Files.deleteIfExists(path);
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

        FileChannelIndexOutput(String name, FileChannel channel) {
            super(name);
            this.channel = channel;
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

    private static class FileChannelIndexInput extends IndexInput {
        private final FileChannel channel;
        private final long baseOffset;
        private final long length;
        private long currentPos;
        private final ByteBuffer singleByteBuf = ByteBuffer.allocate(1);

        FileChannelIndexInput(String name, FileChannel channel, long baseOffset, long length) {
            super(name);
            this.channel = channel;
            this.baseOffset = baseOffset;
            this.length = length;
            this.currentPos = 0;
        }

        @Override
        public byte readByte() throws IOException {
            if (currentPos >= length) {
                throw new EOFException("EOF reached at " + currentPos + " in " + getName());
            }
            singleByteBuf.clear();
            channel.position(baseOffset + currentPos);
            int n = channel.read(singleByteBuf);
            if (n == -1) {
                throw new EOFException("EOF reached reading single byte in " + getName());
            }
            currentPos++;
            singleByteBuf.flip();
            return singleByteBuf.get();
        }

        @Override
        public void readBytes(byte[] b, int offset, int lengthToRead) throws IOException {
            if (currentPos + lengthToRead > length) {
                throw new EOFException("Attempted to read past slice/file EOF: " + (currentPos + lengthToRead) + " > " + length);
            }
            ByteBuffer buffer = ByteBuffer.wrap(b, offset, lengthToRead);
            channel.position(baseOffset + currentPos);
            while (buffer.hasRemaining()) {
                int read = channel.read(buffer);
                if (read == -1) {
                    throw new EOFException("Unexpected EOF in " + getName());
                }
            }
            currentPos += lengthToRead;
        }

        @Override
        public long getFilePointer() {
            return currentPos;
        }

        @Override
        public void seek(long pos) throws IOException {
            if (pos < 0 || pos > length) {
                throw new IllegalArgumentException("Invalid seek target " + pos + " for length " + length);
            }
            currentPos = pos;
        }

        @Override
        public long length() {
            return length;
        }

        @Override
        public IndexInput slice(String sliceName, long offset, long sliceLen) throws IOException {
            if (offset < 0 || sliceLen < 0 || offset + sliceLen > length) {
                throw new IllegalArgumentException("Invalid slice bounds [" + offset + ", " + (offset + sliceLen) + "] for file length " + length);
            }
            return new FileChannelIndexInput(sliceName, channel, baseOffset + offset, sliceLen);
        }

        @Override
        public void close() throws IOException {
            channel.close();
        }
    }
}
