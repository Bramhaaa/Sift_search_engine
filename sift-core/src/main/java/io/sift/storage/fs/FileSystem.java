package io.sift.storage.fs;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * FileSystem abstraction for Sift.
 * Decouples storage operations from OS calls, allowing crash and fault injection in tests.
 */
public interface FileSystem {

    IndexOutput createOutput(Path path) throws IOException;

    IndexInput openInput(Path path) throws IOException;

    void delete(Path path) throws IOException;

    void atomicRename(Path source, Path target) throws IOException;

    void syncDirectory(Path dir) throws IOException;

    boolean exists(Path path);

    long size(Path path) throws IOException;

    List<Path> listDirectory(Path dir) throws IOException;

    void createDirectories(Path dir) throws IOException;
}
