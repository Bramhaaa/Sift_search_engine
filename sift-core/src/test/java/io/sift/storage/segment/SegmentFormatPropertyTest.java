package io.sift.storage.segment;

import io.sift.analysis.StandardAnalyzer;
import io.sift.model.Document;
import io.sift.rank.PostingsCursor;
import io.sift.storage.fs.StandardFileSystem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Property tests verifying PRD Section 9.8 on-disk format invariants for Format v2:
 * 1. Posting doc IDs strictly increase across 128-doc blocks.
 * 2. Total postings decoded equals the term's dictionary df.
 * 3. Dictionary terms are strictly sorted for binary search and ordered scan.
 * 4. Skip-pointer advance(target) lands on the exact same doc IDs as linear scanning.
 */
class SegmentFormatPropertyTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Format v2 invariants: strictly increasing docIds, df consistency, sorted dict, skip-pointer exactness")
    void testFormatInvariantsAcrossMultipleBlocks() throws IOException {
        var fs = new StandardFileSystem();
        var analyzer = new StandardAnalyzer();

        // 600 docs guarantees 5 posting blocks (5 * 128 = 640 > 600) for common terms
        List<Document> docs = new ArrayList<>(600);
        for (int i = 0; i < 600; i++) {
            String body = "common " + (i % 2 == 0 ? "even " : "odd ") + (i % 7 == 0 ? "seventh " : "") + "doc" + i;
            docs.add(Document.builder("id-" + i).title("t" + i).body(body).build());
        }

        DiskSegmentWriter writer = new DiskSegmentWriter(fs, tempDir, "_0", analyzer);
        writer.writeSegment(docs, 1L, 600L);

        try (DiskSegmentReader reader = new DiskSegmentReader(fs, tempDir, "_0")) {
            // Invariant: dictionary is strictly sorted
            List<String> terms = reader.termsForField("body");
            assertThat(terms).isNotEmpty();
            for (int i = 1; i < terms.size(); i++) {
                assertThat(terms.get(i).compareTo(terms.get(i - 1))).isGreaterThan(0);
            }

            // Invariant: docIds strictly increase & count == df
            PostingsCursor c = reader.openPostingsCursor("body", "common");
            assertThat(c).isNotNull();
            int prev = -1;
            int count = 0;
            int d;
            while ((d = c.nextDoc()) != PostingsCursor.NO_MORE_DOCS) {
                assertThat(d).isGreaterThan(prev);
                prev = d;
                count++;
            }
            assertThat(count).isEqualTo(reader.docFreq("body", "common"));
            assertThat(count).isEqualTo(600);

            // Invariant: skip-pointer advance() jumps over blocks accurately
            PostingsCursor skipCursor = reader.openPostingsCursor("body", "even");
            assertThat(skipCursor).isNotNull();
            assertThat(skipCursor.advance(257)).isEqualTo(258); // first even >= 257 is 258
            assertThat(skipCursor.blocksSkipped()).isGreaterThan(0);
            assertThat(skipCursor.advance(513)).isEqualTo(514);
            assertThat(skipCursor.advance(600)).isEqualTo(PostingsCursor.NO_MORE_DOCS);
        }
    }
}
