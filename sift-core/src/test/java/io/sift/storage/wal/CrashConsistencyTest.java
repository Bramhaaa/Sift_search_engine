package io.sift.storage.wal;

import io.sift.engine.DiskShardEngine;
import io.sift.engine.SearchResult;
import io.sift.model.Document;
import io.sift.storage.fs.FaultInjectingFileSystem;
import io.sift.storage.fs.StandardFileSystem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CrashConsistencyTest {

    @TempDir
    Path shardDir;

    @Test
    @DisplayName("NFR-DUR-1: 0 acknowledged writes lost on crash prior to segment flush (WAL replay)")
    void testWalReplayAfterAbruptCrash() throws IOException {
        StandardFileSystem fs = new StandardFileSystem();

        // 1. Start engine, index 50 documents, do NOT call refresh()
        try (DiskShardEngine engine = new DiskShardEngine(shardDir, fs)) {
            for (int i = 0; i < 50; i++) {
                engine.index(Document.builder("doc-" + i)
                    .title("Document Title " + i)
                    .body("Distributed systems durability and WAL test content for document number " + i)
                    .build());
            }
        } // Closed abruptly without flushing segments

        // 2. Restart engine from shardDir
        try (DiskShardEngine recoveredEngine = new DiskShardEngine(shardDir, fs)) {
            // Verify that all 50 documents were replayed into write buffer and are searchable
            for (int i = 0; i < 50; i++) {
                SearchResult res = recoveredEngine.search("title:\"Document Title " + i + "\"", 0, 10);
                assertThat(res.hits())
                    .as("Expected doc-" + i + " to be recovered via WAL replay")
                    .hasSize(1);
                assertThat(res.hits().getFirst().id()).isEqualTo("doc-" + i);
            }
        }
    }

    @Test
    @DisplayName("Section 9.3: Torn trailing write in WAL is truncated and acknowledged writes are preserved")
    void testTornWriteTruncation() throws IOException {
        StandardFileSystem fs = new StandardFileSystem();

        // 1. Index 20 acknowledged documents
        try (DiskShardEngine engine = new DiskShardEngine(shardDir, fs)) {
            for (int i = 0; i < 20; i++) {
                engine.index(Document.builder("doc-" + i)
                    .title("Valid Doc " + i)
                    .body("Search query content")
                    .build());
            }
        }

        // 2. Corrupt the very tail of active WAL by appending 7 incomplete garbage bytes (simulating sudden power loss during a write)
        Path walPath = shardDir.resolve("wal_1.log");
        byte[] tornBytes = new byte[]{0x00, 0x00, 0x05, 0x01, (byte) 0xFE, 0x12, 0x34};
        Files.write(walPath, tornBytes, StandardOpenOption.APPEND);

        // 3. Reopen engine: must truncate torn write cleanly and recover all 20 acknowledged documents
        try (DiskShardEngine recoveredEngine = new DiskShardEngine(shardDir, fs)) {
            for (int i = 0; i < 20; i++) {
                SearchResult res = recoveredEngine.search("title:\"Valid Doc " + i + "\"", 0, 10);
                assertThat(res.hits()).hasSize(1);
            }

            // New writes after recovery must succeed
            long newSeq = recoveredEngine.index(Document.builder("doc-post-recovery")
                .title("Post Recovery")
                .body("Newly indexed document after torn write recovery")
                .build());
            assertThat(newSeq).isGreaterThan(20L);
        }
    }

    @Test
    @DisplayName("FR-ING-5: Deletions are durable across crashes")
    void testDeletionDurability() throws IOException {
        StandardFileSystem fs = new StandardFileSystem();

        try (DiskShardEngine engine = new DiskShardEngine(shardDir, fs)) {
            engine.index(Document.builder("doc-del")
                .title("Will be deleted")
                .body("Content before delete")
                .build());
            engine.refresh();

            // Document should be searchable initially
            assertThat(engine.search("title:\"Will be deleted\"", 0, 10).hits()).hasSize(1);

            // Delete document
            engine.delete("doc-del");
            // Must not appear anymore
            assertThat(engine.search("title:\"Will be deleted\"", 0, 10).hits()).isEmpty();
        }

        // Restart engine
        try (DiskShardEngine recoveredEngine = new DiskShardEngine(shardDir, fs)) {
            // Deleted document must remain excluded after recovery
            assertThat(recoveredEngine.search("title:\"Will be deleted\"", 0, 10).hits()).isEmpty();
        }
    }

    @Test
    @DisplayName("NFR-CON-1: Read-your-writes holds after explicit refresh()")
    void testReadYourWritesAfterRefresh() throws IOException {
        StandardFileSystem fs = new StandardFileSystem();

        try (DiskShardEngine engine = new DiskShardEngine(shardDir, fs)) {
            engine.index(Document.builder("doc-ryws")
                .title("Read Your Writes")
                .body("Checking refresh creates persistent segment")
                .build());

            engine.refresh();

            SearchResult res = engine.search("title:\"Read Your Writes\"", 0, 10);
            assertThat(res.hits()).hasSize(1);
            assertThat(res.hits().getFirst().id()).isEqualTo("doc-ryws");

            // Verify a new segment was committed to manifest
            assertThat(engine.manifest().segments()).hasSize(1);
            assertThat(engine.manifest().segments().getFirst().docCount()).isEqualTo(1);
        }
    }
}
