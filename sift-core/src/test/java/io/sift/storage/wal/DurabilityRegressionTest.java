package io.sift.storage.wal;

import io.sift.engine.DiskShardEngine;
import io.sift.model.Document;
import io.sift.storage.fs.StandardFileSystem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Permanent regression tests for the Phase 0 audit durability bugs (P1–P5),
 * WAL truncation, orphan cleanup, and exclusive write locking.
 */
class DurabilityRegressionTest {

    @TempDir
    Path shardDir;

    private static Document doc(String id, String body) {
        return Document.builder(id).title("Title " + id).body(body).build();
    }

    @Test
    @DisplayName("P1: Double restart without refresh preserves all acknowledged writes")
    void testDoubleRestartPreservesUnflushedWrites() throws IOException {
        var fs = new StandardFileSystem();
        try (var e = new DiskShardEngine(shardDir, fs)) {
            e.index(doc("a", "zebra"));
        }
        try (var e = new DiskShardEngine(shardDir, fs)) {
            assertThat(e.search("zebra", 0, 10).hits()).hasSize(1);
        }
        try (var e = new DiskShardEngine(shardDir, fs)) {
            assertThat(e.search("zebra", 0, 10).hits()).hasSize(1);
            assertThat(e.search("zebra", 0, 10).hits().getFirst().id()).isEqualTo("a");
        }
    }

    @Test
    @DisplayName("P2: Restart, write more, and restart opens cleanly with all writes intact")
    void testRestartWriteRestart() throws IOException {
        var fs = new StandardFileSystem();
        try (var e = new DiskShardEngine(shardDir, fs)) {
            e.index(doc("a", "zebra"));
        }
        try (var e = new DiskShardEngine(shardDir, fs)) {
            e.index(doc("b", "zebra"));
        }
        try (var e = new DiskShardEngine(shardDir, fs)) {
            assertThat(e.search("zebra", 0, 10).hits())
                .extracting(h -> h.id())
                .containsExactlyInAnyOrder("a", "b");
        }
    }

    @Test
    @DisplayName("P3: Updating an existing ID across segments never exposes both versions")
    void testUpdateAcrossSegmentsShowsOnlyLatest() throws IOException {
        var fs = new StandardFileSystem();
        try (var e = new DiskShardEngine(shardDir, fs)) {
            e.index(doc("x", "apple old"));
            e.refresh();
            e.index(doc("x", "apple new"));
            e.refresh();

            assertThat(e.search("apple", 0, 10).hits()).hasSize(1);
            assertThat(e.search("old", 0, 10).hits()).isEmpty();
            assertThat(e.search("new", 0, 10).hits()).hasSize(1);
        }
        // Verify update survives restart
        try (var e = new DiskShardEngine(shardDir, fs)) {
            assertThat(e.search("apple", 0, 10).hits()).hasSize(1);
            assertThat(e.search("old", 0, 10).hits()).isEmpty();
            assertThat(e.search("new", 0, 10).hits()).hasSize(1);
        }
    }

    @Test
    @DisplayName("P4: Deleted doc never resurrects after subsequent refresh and restart")
    void testDeleteSurvivesSubsequentRefreshAndRestart() throws IOException {
        var fs = new StandardFileSystem();
        try (var e = new DiskShardEngine(shardDir, fs)) {
            e.index(doc("x", "mango"));
            e.refresh();
            e.delete("x");
            e.index(doc("y", "papaya"));
            e.refresh();
            assertThat(e.search("mango", 0, 10).hits()).isEmpty();
        }
        try (var e = new DiskShardEngine(shardDir, fs)) {
            assertThat(e.search("mango", 0, 10).hits()).isEmpty();
            assertThat(e.search("papaya", 0, 10).hits()).hasSize(1);
        }
    }

    @Test
    @DisplayName("P5: Delete then re-add same ID while old version lives in a segment shows only new version")
    void testDeleteThenReAddShowsOnlyNewVersion() throws IOException {
        var fs = new StandardFileSystem();
        try (var e = new DiskShardEngine(shardDir, fs)) {
            e.index(doc("x", "kiwi v1"));
            e.refresh();
            e.delete("x");
            e.index(doc("x", "kiwi v2"));

            assertThat(e.search("kiwi", 0, 10).hits()).hasSize(1);
            assertThat(e.search("v1", 0, 10).hits()).isEmpty();
            assertThat(e.search("v2", 0, 10).hits()).hasSize(1);
        }
    }

    @Test
    @DisplayName("WAL rolls and deletes covered WAL files after refresh; orphan files cleaned on startup")
    void testWalTruncationAndOrphanCleanup() throws IOException {
        var fs = new StandardFileSystem();
        try (var e = new DiskShardEngine(shardDir, fs)) {
            e.index(doc("d1", "alpha"));
            e.refresh();
            // Old wal_1.log should be deleted and replaced by wal_2.log
            assertThat(Files.exists(shardDir.resolve("wal_1.log"))).isFalse();
            assertThat(Files.exists(shardDir.resolve("wal_2.log"))).isTrue();
        }

        // Plant orphan temp/segment files
        Files.writeString(shardDir.resolve("manifest.tmp"), "orphan");
        Files.writeString(shardDir.resolve("_999.post"), "orphan");

        try (var e = new DiskShardEngine(shardDir, fs)) {
            assertThat(Files.exists(shardDir.resolve("manifest.tmp"))).isFalse();
            assertThat(Files.exists(shardDir.resolve("_999.post"))).isFalse();
            assertThat(e.search("alpha", 0, 10).hits()).hasSize(1);
        }
    }

    @Test
    @DisplayName("Write lock prevents two DiskShardEngine instances from opening the same directory")
    void testExclusiveWriteLock() throws IOException {
        var fs = new StandardFileSystem();
        try (var ignored = new DiskShardEngine(shardDir, fs)) {
            assertThatThrownBy(() -> new DiskShardEngine(shardDir, fs))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("lock");
        }
    }
}
