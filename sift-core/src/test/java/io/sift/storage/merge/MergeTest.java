package io.sift.storage.merge;

import io.sift.engine.DiskShardEngine;
import io.sift.engine.SearchResult;
import io.sift.model.Document;
import io.sift.storage.fs.StandardFileSystem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class MergeTest {

    @TempDir
    Path shardDir;

    @Test
    @DisplayName("FR-IDX-10, Invariant 7: Force merge merges down to 1 segment and preserves exact search results")
    void testForceMerge() throws IOException {
        StandardFileSystem fs = new StandardFileSystem();

        try (DiskShardEngine engine = new DiskShardEngine(shardDir, fs)) {
            // Create 3 separate segments via refreshes
            for (int seg = 0; seg < 3; seg++) {
                for (int i = 0; i < 5; i++) {
                    int docNum = seg * 5 + i;
                    engine.index(Document.builder("doc-" + docNum)
                        .title("Title " + docNum)
                        .body("Shared content term in segment " + seg)
                        .build());
                }
                engine.refresh();
            }

            // Verify 3 segments in manifest initially
            assertThat(engine.manifest().segments()).hasSize(3);

            // Execute search before merge
            SearchResult beforeResult = engine.search("shared content", 0, 20);
            assertThat(beforeResult.totalHits()).isEqualTo(15);

            // Force merge down to 1 segment
            engine.forceMerge(1);

            // Verify manifest now has exactly 1 segment
            assertThat(engine.manifest().segments()).hasSize(1);
            assertThat(engine.manifest().segments().getFirst().docCount()).isEqualTo(15);

            // Execute search after merge: must return identical hits!
            SearchResult afterResult = engine.search("shared content", 0, 20);
            assertThat(afterResult.totalHits()).isEqualTo(15);
            assertThat(afterResult.hits()).hasSameSizeAs(beforeResult.hits());

            for (int i = 0; i < 15; i++) {
                assertThat(afterResult.hits().get(i).id())
                    .isEqualTo(beforeResult.hits().get(i).id());
            }
        }
    }

    @Test
    @DisplayName("FR-ING-5: Merging reclaims space by dropping deleted documents")
    void testSpaceReclamationOnMerge() throws IOException {
        StandardFileSystem fs = new StandardFileSystem();

        try (DiskShardEngine engine = new DiskShardEngine(shardDir, fs)) {
            // Create segment 1 with 4 docs
            engine.index(Document.builder("keep-1").title("Keep 1").body("Alpha").build());
            engine.index(Document.builder("del-1").title("Delete 1").body("Alpha").build());
            engine.refresh();

            // Create segment 2 with 4 docs
            engine.index(Document.builder("keep-2").title("Keep 2").body("Alpha").build());
            engine.index(Document.builder("del-2").title("Delete 2").body("Alpha").build());
            engine.refresh();

            // Delete 2 documents
            engine.delete("del-1");
            engine.delete("del-2");

            assertThat(engine.manifest().segments()).hasSize(2);
            assertThat(engine.search("Alpha", 0, 10).totalHits()).isEqualTo(2);

            // Force merge
            engine.forceMerge(1);

            // Manifest should have 1 segment with docCount = 2 (deleted documents permanently purged)
            assertThat(engine.manifest().segments()).hasSize(1);
            assertThat(engine.manifest().segments().getFirst().docCount()).isEqualTo(2);

            SearchResult res = engine.search("Alpha", 0, 10);
            assertThat(res.hits().stream().map(h -> h.id()).toList())
                .containsExactlyInAnyOrder("keep-1", "keep-2");
        }
    }
}
