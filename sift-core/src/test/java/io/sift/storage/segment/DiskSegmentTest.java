package io.sift.storage.segment;

import io.sift.analysis.StandardAnalyzer;
import io.sift.index.Posting;
import io.sift.model.Document;
import io.sift.storage.fs.FaultInjectingFileSystem;
import io.sift.storage.fs.StandardFileSystem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DiskSegmentTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("FR-IDX-2, FR-IDX-5: Segment writer and reader round-trip with checksum verification")
    void testSegmentRoundTrip() throws IOException {
        StandardFileSystem sfs = new StandardFileSystem();
        StandardAnalyzer analyzer = new StandardAnalyzer();

        List<Document> docs = List.of(
            Document.builder("doc-1")
                .title("Distributed Search")
                .body("Sift is a distributed search engine in Java.")
                .build(),
            Document.builder("doc-2")
                .title("Storage Engine")
                .body("Immutable segments are written to disk and merged.")
                .build()
        );

        DiskSegmentWriter writer = new DiskSegmentWriter(sfs, tempDir, "_0", analyzer);
        SegmentMetadata meta = writer.writeSegment(docs, 1L, 2L);

        assertThat(meta.name()).isEqualTo("_0");
        assertThat(meta.docCount()).isEqualTo(2);

        // Open reader and verify contents
        try (DiskSegmentReader reader = new DiskSegmentReader(sfs, tempDir, "_0")) {
            assertThat(reader.docCount()).isEqualTo(2);

            // Verify stored fields
            Document d0 = reader.getDocument(0);
            assertThat(d0.id()).isEqualTo("doc-1");
            assertThat(d0.title()).isEqualTo("Distributed Search");

            Document d1 = reader.getDocument(1);
            assertThat(d1.id()).isEqualTo("doc-2");
            assertThat(d1.title()).isEqualTo("Storage Engine");

            // Verify postings
            List<Posting> postings = reader.getPostings("body", "search");
            assertThat(postings).hasSize(1);
            assertThat(postings.getFirst().docId()).isEqualTo(0);
            assertThat(postings.getFirst().positions()).contains(4); // "Sift(0) is(1-stop) a(2-stop) distributed(3) search(4)"
        }
    }

    @Test
    @DisplayName("NFR-DUR-4: Bit-flip in segment file is detected by checksum and throws CorruptIndexException")
    void testBitFlipChecksumDetection() throws IOException {
        FaultInjectingFileSystem fs = new FaultInjectingFileSystem(new StandardFileSystem());
        StandardAnalyzer analyzer = new StandardAnalyzer();

        List<Document> docs = List.of(
            Document.builder("doc-1")
                .title("Testing Integrity")
                .body("Checksums prevent silent corruption.")
                .build()
        );

        DiskSegmentWriter writer = new DiskSegmentWriter(fs, tempDir, "_1", analyzer);
        writer.writeSegment(docs, 10L, 10L);

        // Reader opens fine initially
        try (DiskSegmentReader reader = new DiskSegmentReader(fs, tempDir, "_1")) {
            assertThat(reader.docCount()).isEqualTo(1);
        }

        // Now flip a bit in _1.dict in the payload area
        Path dictFile = tempDir.resolve("_1.dict");
        fs.flipBit(dictFile, 45); // flip byte in dictionary payload

        // Opening corrupted segment MUST throw CorruptIndexException
        assertThatThrownBy(() -> new DiskSegmentReader(fs, tempDir, "_1"))
            .isInstanceOf(CorruptIndexException.class);
    }

    @Test
    @DisplayName("FR-IDX-8: Reference counting keeps segment open until last reader closes")
    void testReferenceCounting() throws IOException {
        StandardFileSystem sfs = new StandardFileSystem();
        StandardAnalyzer analyzer = new StandardAnalyzer();

        List<Document> docs = List.of(
            Document.builder("doc-ref")
                .title("Ref Count Test")
                .body("Snapshot safety.")
                .build()
        );

        DiskSegmentWriter writer = new DiskSegmentWriter(sfs, tempDir, "_ref", analyzer);
        writer.writeSegment(docs, 1L, 1L);

        DiskSegmentReader reader = new DiskSegmentReader(sfs, tempDir, "_ref");
        reader.incRef(); // refCount = 2

        reader.close(); // refCount = 1, should still be readable
        assertThat(reader.getDocument(0).id()).isEqualTo("doc-ref");

        reader.close(); // refCount = 0, closed
        assertThatThrownBy(() -> reader.getDocument(0))
            .isInstanceOf(IllegalStateException.class);
    }
}
