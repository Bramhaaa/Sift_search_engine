package io.sift.storage.merge;

import io.sift.analysis.Analyzer;
import io.sift.model.Document;
import io.sift.storage.fs.FileSystem;
import io.sift.storage.segment.DiskSegmentReader;
import io.sift.storage.segment.DiskSegmentWriter;
import io.sift.storage.segment.LiveDocs;
import io.sift.storage.segment.SegmentMetadata;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Merges multiple segments into a single segment, dropping deleted documents (FR-IDX-7, FR-ING-5).
 */
public final class SegmentMerger {

    private final FileSystem fs;
    private final Path shardDir;
    private final Analyzer analyzer;

    public SegmentMerger(FileSystem fs, Path shardDir, Analyzer analyzer) {
        this.fs = Objects.requireNonNull(fs);
        this.shardDir = Objects.requireNonNull(shardDir);
        this.analyzer = Objects.requireNonNull(analyzer);
    }

    public record MergeResult(SegmentMetadata newMetadata, DiskSegmentReader newReader, List<String> mergedSegmentNames) {}

    public MergeResult merge(List<DiskSegmentReader> readersToMerge, String newSegmentName, Set<String> deletedIds) throws IOException {
        List<Document> liveDocs = new ArrayList<>();
        long minSeq = Long.MAX_VALUE;
        long maxSeq = Long.MIN_VALUE;
        List<String> oldNames = new ArrayList<>();

        for (DiskSegmentReader reader : readersToMerge) {
            oldNames.add(reader.metadata().name());
            minSeq = Math.min(minSeq, reader.metadata().minSeqNo());
            maxSeq = Math.max(maxSeq, reader.metadata().maxSeqNo());
            LiveDocs segLiveDocs = reader.liveDocs();

            for (int i = 0; i < reader.docCount(); i++) {
                if (segLiveDocs.isDeleted(i)) {
                    continue;
                }
                Document doc = reader.getDocument(i);
                if (deletedIds == null || !deletedIds.contains(doc.id())) {
                    liveDocs.add(doc);
                }
            }
        }

        if (minSeq == Long.MAX_VALUE) minSeq = 0L;
        if (maxSeq == Long.MIN_VALUE) maxSeq = 0L;

        // Write new merged segment
        DiskSegmentWriter writer = new DiskSegmentWriter(fs, shardDir, newSegmentName, analyzer);
        SegmentMetadata newMeta = writer.writeSegment(liveDocs, minSeq, maxSeq);

        // Open reader for new segment
        DiskSegmentReader newReader = new DiskSegmentReader(fs, shardDir, newSegmentName);

        return new MergeResult(newMeta, newReader, oldNames);
    }

    /**
     * Deletes on-disk files of merged segments (including versioned deletion bitmaps) after readers are dereferenced.
     */
    public void deleteMergedSegmentFiles(List<String> segmentNames) {
        String[] extensions = {".info", ".dict", ".post", ".pos", ".store", ".norm", ".ids"};
        for (String name : segmentNames) {
            for (String ext : extensions) {
                try {
                    fs.delete(shardDir.resolve(name + ext));
                } catch (Exception ignored) {
                }
            }
            // Delete any versioned deletion bitmap files (<name>_del_*.bits)
            try {
                String delPrefix = name + "_del_";
                for (Path p : fs.listDirectory(shardDir)) {
                    String fn = p.getFileName().toString();
                    if (fn.startsWith(delPrefix) && fn.endsWith(".bits")) {
                        fs.delete(p);
                    }
                }
            } catch (Exception ignored) {
            }
        }
    }
}
