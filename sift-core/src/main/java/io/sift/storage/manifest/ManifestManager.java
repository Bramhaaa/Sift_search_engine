package io.sift.storage.manifest;

import io.sift.storage.fs.FileSystem;
import io.sift.storage.fs.IndexInput;
import io.sift.storage.fs.IndexOutput;
import io.sift.storage.segment.CodecUtil;
import io.sift.storage.segment.SegmentMetadata;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Manages atomic replacement, serialization, and discovery of manifest files (FR-IDX-6, Section 9.5).
 */
public final class ManifestManager {

    public static final String CODEC_MANIFEST = "SiftManifest";
    public static final int VERSION = 2;
    private static final Pattern MANIFEST_PATTERN = Pattern.compile("^manifest_(\\d+)$");

    private final FileSystem fs;

    public ManifestManager(FileSystem fs) {
        this.fs = Objects.requireNonNull(fs);
    }

    /**
     * Loads the latest valid manifest file. Returns Manifest.empty() if no manifest exists.
     */
    public Manifest loadLatest(Path shardDir) throws IOException {
        if (!fs.exists(shardDir)) {
            return Manifest.empty();
        }

        List<Path> files = fs.listDirectory(shardDir);
        List<Path> manifestFiles = new ArrayList<>();

        for (Path f : files) {
            String name = f.getFileName().toString();
            if (MANIFEST_PATTERN.matcher(name).matches()) {
                manifestFiles.add(f);
            }
        }

        if (manifestFiles.isEmpty()) {
            return Manifest.empty();
        }

        // Sort by generation descending: newest first
        manifestFiles.sort(Comparator.comparingLong(this::extractGeneration).reversed());

        for (Path manifestPath : manifestFiles) {
            try {
                return readManifest(manifestPath);
            } catch (Exception e) {
                // If a crash happened during manifest writing, fall back to next newest
            }
        }

        return Manifest.empty();
    }

    /**
     * Atomically writes and commits a new manifest generation.
     */
    public void commit(Path shardDir, Manifest manifest) throws IOException {
        fs.createDirectories(shardDir);

        Path tmpPath = shardDir.resolve("manifest.tmp");
        Path targetPath = shardDir.resolve("manifest_" + manifest.generation());

        // 1. Write new manifest to temporary file
        try (IndexOutput out = fs.createOutput(tmpPath)) {
            CodecUtil.writeHeader(out, CODEC_MANIFEST, VERSION);
            out.writeLong(manifest.generation());
            out.writeLong(manifest.coveredSeqNo());

            List<SegmentMetadata> segments = manifest.segments();
            out.writeInt(segments.size());
            for (SegmentMetadata seg : segments) {
                out.writeString(seg.name());
                out.writeInt(seg.docCount());
                out.writeInt(seg.deletedCount());
                out.writeLong(seg.minSeqNo());
                out.writeLong(seg.maxSeqNo());
                out.writeLong(seg.creationTime());
                out.writeLong(seg.delGen());
            }

            CodecUtil.writeFooter(out);
            // 2. Sync file contents
            out.sync();
        }

        // 3. Atomic rename into place
        fs.atomicRename(tmpPath, targetPath);

        // 4. Sync directory to ensure metadata is flushed
        fs.syncDirectory(shardDir);

        // 5. Clean up old manifests older than generation - 2
        cleanupOldManifests(shardDir, manifest.generation());
    }

    private Manifest readManifest(Path path) throws IOException {
        try (IndexInput in = fs.openInput(path)) {
            CodecUtil.checkHeader(in, CODEC_MANIFEST, VERSION, VERSION);
            CodecUtil.checkFooter(in);

            in.seek(0);
            CodecUtil.checkHeader(in, CODEC_MANIFEST, VERSION, VERSION);
            long gen = in.readLong();
            long coveredSeqNo = in.readLong();
            int segCount = in.readInt();

            List<SegmentMetadata> segments = new ArrayList<>(segCount);
            for (int i = 0; i < segCount; i++) {
                String name = in.readString();
                int docCount = in.readInt();
                int deletedCount = in.readInt();
                long minSeqNo = in.readLong();
                long maxSeqNo = in.readLong();
                long creationTime = in.readLong();
                long delGen = in.readLong();
                segments.add(new SegmentMetadata(name, docCount, deletedCount, minSeqNo, maxSeqNo, creationTime, delGen));
            }

            return new Manifest(gen, coveredSeqNo, segments);
        }
    }

    private long extractGeneration(Path path) {
        String name = path.getFileName().toString();
        Matcher m = MANIFEST_PATTERN.matcher(name);
        if (m.matches()) {
            return Long.parseLong(m.group(1));
        }
        return -1L;
    }

    private void cleanupOldManifests(Path shardDir, long currentGen) {
        try {
            List<Path> files = fs.listDirectory(shardDir);
            for (Path f : files) {
                long g = extractGeneration(f);
                if (g >= 0 && g < currentGen - 2) {
                    fs.delete(f);
                }
            }
        } catch (Exception ignored) {
        }
    }
}
