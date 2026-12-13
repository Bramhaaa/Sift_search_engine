package io.sift.engine;

import io.sift.analysis.Analyzer;
import io.sift.analysis.StandardAnalyzer;
import io.sift.highlight.SnippetGenerator;
import io.sift.index.InvertedIndex;
import io.sift.model.Document;
import io.sift.query.BooleanClause;
import io.sift.query.BooleanQuery;
import io.sift.query.PhraseQuery;
import io.sift.query.Query;
import io.sift.query.QueryParser;
import io.sift.query.TermQuery;
import io.sift.rank.BM25Scorer;
import io.sift.rank.BlockMaxWandScorer;
import io.sift.rank.CollectionStats;
import io.sift.rank.GlobalCollectionStats;
import io.sift.rank.ScoringMode;
import io.sift.rank.TopKCollector;
import io.sift.storage.fs.FileSystem;
import io.sift.storage.manifest.Manifest;
import io.sift.storage.manifest.ManifestManager;
import io.sift.storage.merge.SegmentMerger;
import io.sift.storage.merge.TieredMergePolicy;
import io.sift.storage.segment.DiskSegmentReader;
import io.sift.storage.segment.DiskSegmentWriter;
import io.sift.storage.segment.LiveDocs;
import io.sift.storage.segment.SegmentMetadata;
import io.sift.storage.wal.SyncPolicy;
import io.sift.storage.wal.WALReader;
import io.sift.storage.wal.WALRecord;
import io.sift.storage.wal.WALWriter;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Crash-safe, durable single-shard search engine.
 * Combines generational Write-Ahead Logs, an in-memory write buffer, immutable on-disk segments,
 * persistent versioned deletion bitmaps, atomic manifest swaps, and snapshot isolation.
 */
public final class DiskShardEngine implements Closeable {

    private static final Pattern WAL_GEN_PATTERN = Pattern.compile("^wal_(\\d+)\\.log$");
    private static final String LOCK_FILE = "write.lock";

    private final Path shardDir;
    private final FileSystem fs;
    private final Analyzer analyzer;
    private final BM25Scorer scorer;
    private final QueryParser queryParser;
    private final SnippetGenerator snippetGenerator;
    private final SyncPolicy syncPolicy;
    private final ManifestManager manifestManager;
    private final TieredMergePolicy mergePolicy;
    private final SegmentMerger segmentMerger;

    private Closeable dirLock;
    private WALWriter walWriter;
    private long currentWalGen = 1L;
    private Manifest currentManifest;
    private final List<DiskSegmentReader> liveSegmentReaders = new ArrayList<>();
    private final Set<String> dirtyLiveDocsSegments = new HashSet<>();

    // In-memory write buffer for uncommitted documents
    private InvertedIndex memIndex;
    private int lastReplayedWalRecords = 0;

    private final AtomicLong nextSegmentNum = new AtomicLong(0);
    private final AtomicLong currentEpoch = new AtomicLong(1);
    private final Object writeLock = new Object();

    public DiskShardEngine(Path shardDir, FileSystem fs) throws IOException {
        this(shardDir, fs, new StandardAnalyzer(), new BM25Scorer(), SyncPolicy.EVERY_REQUEST);
    }

    public DiskShardEngine(Path shardDir, FileSystem fs, Analyzer analyzer, BM25Scorer scorer, SyncPolicy syncPolicy) throws IOException {
        this.shardDir = Objects.requireNonNull(shardDir);
        this.fs = Objects.requireNonNull(fs);
        this.analyzer = Objects.requireNonNull(analyzer);
        this.scorer = Objects.requireNonNull(scorer);
        this.syncPolicy = Objects.requireNonNull(syncPolicy);
        this.queryParser = new QueryParser(analyzer);
        this.snippetGenerator = new SnippetGenerator(analyzer);
        this.manifestManager = new ManifestManager(fs);
        this.mergePolicy = new TieredMergePolicy();
        this.segmentMerger = new SegmentMerger(fs, shardDir, analyzer);
        this.memIndex = new InvertedIndex(analyzer);

        fs.createDirectories(shardDir);
        this.dirLock = fs.tryLock(shardDir.resolve(LOCK_FILE));
        try {
            recoverAndOpen();
        } catch (IOException | RuntimeException e) {
            releaseLockQuietly();
            throw e;
        }
    }

    private void recoverAndOpen() throws IOException {
        // 1. Load latest valid manifest
        this.currentManifest = manifestManager.loadLatest(shardDir);

        // 2. Open all live segments and their persistent deletion bitmaps
        for (SegmentMetadata meta : currentManifest.segments()) {
            DiskSegmentReader reader = new DiskSegmentReader(fs, shardDir, meta.name(), meta.delGen());
            liveSegmentReaders.add(reader);
            long num = Long.parseLong(meta.name().replace("_", ""));
            nextSegmentNum.updateAndGet(curr -> Math.max(curr, num + 1));
        }

        // 3. Delete orphan segment/temp/bitmap files not referenced by the loaded manifest
        cleanupOrphanFiles();

        // 4. Discover WAL files in generation order and replay records newer than manifest.coveredSeqNo
        List<Path> walFiles = discoverWalFiles();
        long highestSeqNo = currentManifest.coveredSeqNo();
        int replayed = 0;

        for (Path walPath : walFiles) {
            WALReader walReader = new WALReader(fs, walPath);
            List<WALRecord> uncommitted = walReader.readAndRecover(currentManifest.coveredSeqNo());
            for (WALRecord rec : uncommitted) {
                highestSeqNo = Math.max(highestSeqNo, rec.sequenceNumber());
                replayed++;
                switch (rec.type()) {
                    case PUT -> applyPutInMemory(rec.document());
                    case DELETE -> applyDeleteInMemory(rec.externalId());
                    case CHECKPOINT -> {}
                }
            }
        }
        this.lastReplayedWalRecords = replayed;

        // 5. Open newest WAL file for append (never truncating existing records)
        Path activeWalPath;
        if (walFiles.isEmpty()) {
            this.currentWalGen = 1L;
            activeWalPath = shardDir.resolve("wal_1.log");
        } else {
            activeWalPath = walFiles.getLast();
            long gen = extractWalGen(activeWalPath);
            this.currentWalGen = gen > 0 ? gen : 1L;
        }
        this.walWriter = new WALWriter(fs, activeWalPath, syncPolicy, highestSeqNo + 1);
    }

    private List<Path> discoverWalFiles() throws IOException {
        List<Path> files = fs.listDirectory(shardDir);
        List<Path> wals = new ArrayList<>();
        for (Path p : files) {
            String name = p.getFileName().toString();
            if (name.equals("wal.log") || WAL_GEN_PATTERN.matcher(name).matches()) {
                wals.add(p);
            }
        }
        wals.sort(Comparator.comparingLong(this::extractWalGen));
        return wals;
    }

    private long extractWalGen(Path p) {
        String name = p.getFileName().toString();
        if (name.equals("wal.log")) {
            return 0L;
        }
        Matcher m = WAL_GEN_PATTERN.matcher(name);
        if (m.matches()) {
            return Long.parseLong(m.group(1));
        }
        return -1L;
    }

    private void cleanupOrphanFiles() throws IOException {
        Set<String> keep = new HashSet<>();
        keep.add(LOCK_FILE);
        String[] segExts = {".info", ".dict", ".post", ".pos", ".store", ".norm", ".ids"};
        for (SegmentMetadata meta : currentManifest.segments()) {
            for (String ext : segExts) {
                keep.add(meta.name() + ext);
            }
            if (meta.delGen() > 0) {
                keep.add(LiveDocs.fileName(meta.name(), meta.delGen()));
            }
        }

        for (Path p : fs.listDirectory(shardDir)) {
            String name = p.getFileName().toString();
            if (keep.contains(name)) {
                continue;
            }
            if (name.startsWith("manifest_") || name.equals("wal.log") || WAL_GEN_PATTERN.matcher(name).matches()) {
                continue;
            }
            // Any other file (manifest.tmp, unreferenced segment files, superseded .bits) is an orphan
            try {
                fs.delete(p);
            } catch (Exception ignored) {
            }
        }
    }

    private void applyPutInMemory(Document doc) {
        // Mask any older version of doc.id() in existing on-disk segments so updates never show two versions
        markDeletedInSegments(doc.id());
        // Add to memIndex (which atomically tombstones any previous in-buffer version of doc.id())
        memIndex.addDocument(doc);
    }

    private void applyDeleteInMemory(String externalId) {
        markDeletedInSegments(externalId);
        memIndex.deleteByExternalId(externalId);
    }

    private void markDeletedInSegments(String externalId) {
        for (DiskSegmentReader reader : liveSegmentReaders) {
            Integer localDocId = reader.getLocalDocId(externalId);
            if (localDocId != null && reader.liveDocs().isLive(localDocId)) {
                reader.setLiveDocs(reader.liveDocs().withDeleted(localDocId));
                dirtyLiveDocsSegments.add(reader.metadata().name());
            }
        }
    }

    public long index(Document doc) throws IOException {
        Objects.requireNonNull(doc, "Document must not be null");
        synchronized (writeLock) {
            WALRecord record = WALRecord.put(0L, doc);
            long seqNo = walWriter.append(record);
            applyPutInMemory(doc);
            return seqNo;
        }
    }

    public long delete(String externalId) throws IOException {
        Objects.requireNonNull(externalId, "External ID must not be null");
        synchronized (writeLock) {
            WALRecord record = WALRecord.delete(0L, externalId);
            long seqNo = walWriter.append(record);
            applyDeleteInMemory(externalId);
            return seqNo;
        }
    }

    public long epoch() {
        return currentEpoch.get();
    }

    public void updateEpoch(long newEpoch) {
        currentEpoch.updateAndGet(curr -> Math.max(curr, newEpoch));
    }

    public void validateEpoch(long requestEpoch) {
        if (requestEpoch > 0) {
            long curr = currentEpoch.get();
            if (requestEpoch < curr) {
                throw new EpochFencedException(curr, requestEpoch);
            } else if (requestEpoch > curr) {
                currentEpoch.set(requestEpoch);
            }
        }
    }

    public long applyReplicationBatch(long batchEpoch, List<Document> puts, List<String> deletes) throws IOException {
        validateEpoch(batchEpoch);
        synchronized (writeLock) {
            long lastSeq = walWriter.nextSeqNo() - 1;
            if (puts != null) {
                for (Document doc : puts) {
                    WALRecord record = WALRecord.put(0L, doc);
                    lastSeq = walWriter.append(record);
                    applyPutInMemory(doc);
                }
            }
            if (deletes != null) {
                for (String extId : deletes) {
                    WALRecord record = WALRecord.delete(0L, extId);
                    lastSeq = walWriter.append(record);
                    applyDeleteInMemory(extId);
                }
            }
            return lastSeq;
        }
    }

    /**
     * Flushes the write buffer into a new immutable segment, persists updated deletion bitmaps,
     * commits the manifest atomically, and rolls/truncates covered WAL files.
     */
    public void refresh() throws IOException {
        synchronized (writeLock) {
            List<Document> toFlush = memIndex.liveDocuments();
            boolean hasUncommittedSeq = (walWriter.nextSeqNo() - 1) > currentManifest.coveredSeqNo();
            if (toFlush.isEmpty() && dirtyLiveDocsSegments.isEmpty() && !hasUncommittedSeq) {
                return;
            }

            long minSeq = currentManifest.coveredSeqNo() + 1;
            long maxSeq = Math.max(currentManifest.coveredSeqNo(), walWriter.nextSeqNo() - 1);

            // 1. Write new segment if buffer has live documents
            SegmentMetadata newSegMeta = null;
            DiskSegmentReader newReader = null;
            if (!toFlush.isEmpty()) {
                String segName = "_" + nextSegmentNum.getAndIncrement();
                DiskSegmentWriter writer = new DiskSegmentWriter(fs, shardDir, segName, analyzer);
                newSegMeta = writer.writeSegment(toFlush, minSeq, maxSeq);
                newReader = new DiskSegmentReader(fs, shardDir, segName, 0L);
            }

            // 2. Persist updated deletion bitmaps for dirty existing segments
            Map<String, SegmentMetadata> metaByName = new HashMap<>();
            for (SegmentMetadata m : currentManifest.segments()) {
                metaByName.put(m.name(), m);
            }

            List<SegmentMetadata> updatedSegList = new ArrayList<>();
            List<Path> obsoleteDelFiles = new ArrayList<>();
            for (DiskSegmentReader reader : liveSegmentReaders) {
                String segName = reader.metadata().name();
                SegmentMetadata prevMeta = metaByName.get(segName);
                if (dirtyLiveDocsSegments.contains(segName)) {
                    long nextDelGen = prevMeta.delGen() + 1;
                    Path delPath = shardDir.resolve(LiveDocs.fileName(segName, nextDelGen));
                    LiveDocs.write(fs, delPath, reader.liveDocs());
                    if (prevMeta.delGen() > 0) {
                        obsoleteDelFiles.add(shardDir.resolve(LiveDocs.fileName(segName, prevMeta.delGen())));
                    }
                    updatedSegList.add(prevMeta.withDeletions(reader.liveDocs().deletedCount(), nextDelGen));
                } else {
                    updatedSegList.add(prevMeta);
                }
            }
            if (newSegMeta != null) {
                updatedSegList.add(newSegMeta);
            }

            // 3. Commit atomic manifest swap
            Manifest newManifest = new Manifest(
                currentManifest.generation() + 1,
                maxSeq,
                updatedSegList
            );
            manifestManager.commit(shardDir, newManifest);

            // 4. Advance in-memory state
            this.currentManifest = newManifest;
            if (newReader != null) {
                this.liveSegmentReaders.add(newReader);
            }
            this.dirtyLiveDocsSegments.clear();
            this.memIndex = new InvertedIndex(analyzer);

            // 5. Delete superseded deletion bitmap files
            for (Path oldDel : obsoleteDelFiles) {
                try {
                    fs.delete(oldDel);
                } catch (Exception ignored) {
                }
            }

            // 6. Roll WAL to a new generation and delete fully covered WAL files
            rollAndTruncateWal(maxSeq + 1);

            // 7. Trigger merge check
            maybeMerge();
        }
    }

    private void rollAndTruncateWal(long nextSeqNo) throws IOException {
        List<Path> oldWals = discoverWalFiles();
        long nextGen = currentWalGen + 1;
        Path nextWalPath = shardDir.resolve("wal_" + nextGen + ".log");
        WALWriter newWriter = new WALWriter(fs, nextWalPath, syncPolicy, nextSeqNo);
        WALWriter prevWriter = this.walWriter;
        this.walWriter = newWriter;
        this.currentWalGen = nextGen;
        try {
            prevWriter.close();
        } catch (Exception ignored) {
        }
        for (Path oldWal : oldWals) {
            if (!oldWal.equals(nextWalPath)) {
                try {
                    fs.delete(oldWal);
                } catch (Exception ignored) {
                }
            }
        }
    }

    public void maybeMerge() throws IOException {
        synchronized (writeLock) {
            List<SegmentMetadata> segs = currentManifest.segments();
            List<List<SegmentMetadata>> candidateGroups = mergePolicy.selectMerges(segs);
            for (List<SegmentMetadata> group : candidateGroups) {
                executeMerge(group);
            }
        }
    }

    public void forceMerge(int maxNumSegments) throws IOException {
        synchronized (writeLock) {
            while (true) {
                List<SegmentMetadata> segs = currentManifest.segments();
                List<List<SegmentMetadata>> candidateGroups = mergePolicy.selectForceMerge(segs, maxNumSegments);
                if (candidateGroups.isEmpty()) {
                    break;
                }
                executeMerge(candidateGroups.getFirst());
            }
        }
    }

    private void executeMerge(List<SegmentMetadata> group) throws IOException {
        Set<String> targetNames = new HashSet<>();
        List<DiskSegmentReader> readersToMerge = new ArrayList<>();

        for (SegmentMetadata meta : group) {
            targetNames.add(meta.name());
        }

        for (DiskSegmentReader reader : liveSegmentReaders) {
            if (targetNames.contains(reader.metadata().name())) {
                readersToMerge.add(reader);
            }
        }

        if (readersToMerge.size() < 2) {
            return;
        }

        String mergedSegName = "_" + nextSegmentNum.getAndIncrement();
        SegmentMerger.MergeResult result = segmentMerger.merge(readersToMerge, mergedSegName, null);

        // Build updated manifest
        List<SegmentMetadata> newSegList = new ArrayList<>();
        for (SegmentMetadata meta : currentManifest.segments()) {
            if (!targetNames.contains(meta.name())) {
                newSegList.add(meta);
            }
        }
        if (result.newMetadata().docCount() > 0) {
            newSegList.add(result.newMetadata());
        }

        Manifest newManifest = new Manifest(
            currentManifest.generation() + 1,
            currentManifest.coveredSeqNo(),
            newSegList
        );

        manifestManager.commit(shardDir, newManifest);

        // Update liveSegmentReaders
        this.currentManifest = newManifest;
        this.liveSegmentReaders.removeAll(readersToMerge);
        if (result.newMetadata().docCount() > 0) {
            this.liveSegmentReaders.add(result.newReader());
        } else {
            result.newReader().decRef();
            segmentMerger.deleteMergedSegmentFiles(List.of(mergedSegName));
        }

        // Dereference old readers and delete old files
        for (DiskSegmentReader r : readersToMerge) {
            r.decRef();
        }
        segmentMerger.deleteMergedSegmentFiles(result.mergedSegmentNames());
    }

    private record SegmentSnapshot(DiskSegmentReader reader, LiveDocs liveDocs) {}

    public Document getDocument(String externalId) throws IOException {
        List<SegmentSnapshot> snapshots;
        InvertedIndex memSnapshot;
        synchronized (writeLock) {
            snapshots = new ArrayList<>(liveSegmentReaders.size());
            for (DiskSegmentReader r : liveSegmentReaders) {
                r.incRef();
                snapshots.add(new SegmentSnapshot(r, r.liveDocs()));
            }
            memSnapshot = memIndex;
        }
        try {
            return getDocumentById(externalId, snapshots, memSnapshot);
        } finally {
            for (SegmentSnapshot snap : snapshots) {
                snap.reader().decRef();
            }
        }
    }

    public GlobalCollectionStats collectTermStats(String queryString) throws IOException {
        Query query = queryParser.parse(queryString);
        return collectTermStats(query);
    }

    public GlobalCollectionStats collectTermStats(Query query) throws IOException {
        List<SegmentSnapshot> snapshots;
        InvertedIndex memSnapshot;
        synchronized (writeLock) {
            snapshots = new ArrayList<>(liveSegmentReaders.size());
            for (DiskSegmentReader r : liveSegmentReaders) {
                r.incRef();
                snapshots.add(new SegmentSnapshot(r, r.liveDocs()));
            }
            memSnapshot = memIndex;
        }
        try {
            return collectTermStatsInternal(query, snapshots, memSnapshot);
        } finally {
            for (SegmentSnapshot snap : snapshots) {
                snap.reader().decRef();
            }
        }
    }

    private GlobalCollectionStats collectTermStatsInternal(Query query, List<SegmentSnapshot> snapshots, InvertedIndex memSnapshot) {
        Map<String, Set<String>> fieldTerms = extractFieldTerms(query);
        long totalDocs = memSnapshot.documentCount();
        Map<String, Long> fieldTotalLengths = new HashMap<>();
        for (String field : fieldTerms.keySet()) {
            fieldTotalLengths.put(field, memSnapshot.totalFieldLength(field));
        }

        Map<String, Map<String, Long>> termDocFreqs = new HashMap<>();
        for (Map.Entry<String, Set<String>> fe : fieldTerms.entrySet()) {
            String field = fe.getKey();
            Map<String, Long> dfMap = termDocFreqs.computeIfAbsent(field, k -> new HashMap<>());
            for (String term : fe.getValue()) {
                dfMap.merge(term, (long) memSnapshot.docFreq(field, term), Long::sum);
            }
        }

        for (SegmentSnapshot snap : snapshots) {
            DiskSegmentReader r = snap.reader();
            totalDocs += r.docCount();
            for (String field : fieldTerms.keySet()) {
                fieldTotalLengths.merge(field, r.totalFieldLength(field), Long::sum);
            }
            for (Map.Entry<String, Set<String>> fe : fieldTerms.entrySet()) {
                String field = fe.getKey();
                Map<String, Long> dfMap = termDocFreqs.get(field);
                for (String term : fe.getValue()) {
                    dfMap.merge(term, (long) r.docFreq(field, term), Long::sum);
                }
            }
        }

        return new GlobalCollectionStats(totalDocs, fieldTotalLengths, termDocFreqs);
    }

    private Map<String, Set<String>> extractFieldTerms(Query query) {
        Map<String, Set<String>> out = new HashMap<>();
        out.put("title", new HashSet<>());
        out.put("body", new HashSet<>());
        collectFieldTerms(query, out);
        return out;
    }

    private void collectFieldTerms(Query query, Map<String, Set<String>> out) {
        if (query instanceof TermQuery tq) {
            if (tq.field() != null) {
                out.computeIfAbsent(tq.field(), k -> new HashSet<>()).add(tq.term());
            } else {
                out.get("title").add(tq.term());
                out.get("body").add(tq.term());
            }
        } else if (query instanceof PhraseQuery pq) {
            if (pq.field() != null) {
                out.computeIfAbsent(pq.field(), k -> new HashSet<>()).addAll(pq.terms());
            } else {
                out.get("title").addAll(pq.terms());
                out.get("body").addAll(pq.terms());
            }
        } else if (query instanceof BooleanQuery bq) {
            for (BooleanClause clause : bq.clauses()) {
                collectFieldTerms(clause.query(), out);
            }
        }
    }

    public record QueryProfile(
        String scoringPath,
        int segmentsTouched,
        long postingsVisited,
        long blocksSkipped,
        boolean pruned
    ) {}

    private volatile QueryProfile lastQueryProfile = new QueryProfile("exhaustive", 0, 0L, 0L, false);

    public QueryProfile lastQueryProfile() {
        return lastQueryProfile;
    }

    public SearchResult search(String queryString, int offset, int limit) throws IOException {
        return search(queryString, offset, limit, null, ScoringMode.AUTO);
    }

    public SearchResult search(String queryString, int offset, int limit, CollectionStats overrideStats) throws IOException {
        return search(queryString, offset, limit, overrideStats, ScoringMode.AUTO);
    }

    public SearchResult search(String queryString, int offset, int limit, CollectionStats overrideStats, ScoringMode scoringMode) throws IOException {
        Query query = queryParser.parse(queryString);
        return search(query, offset, limit, overrideStats, scoringMode);
    }

    public SearchResult search(Query query, int offset, int limit) throws IOException {
        return search(query, offset, limit, null, ScoringMode.AUTO);
    }

    public SearchResult search(Query query, int offset, int limit, CollectionStats overrideStats) throws IOException {
        return search(query, offset, limit, overrideStats, ScoringMode.AUTO);
    }

    public SearchResult search(Query query, int offset, int limit, CollectionStats overrideStats, ScoringMode scoringMode) throws IOException {
        long startTime = System.nanoTime();
        int targetK = offset + limit;
        TopKCollector collector = new TopKCollector(targetK);
        ScoringMode mode = scoringMode != null ? scoringMode : ScoringMode.AUTO;

        // Snapshot of current readers + their immutable LiveDocs + memIndex
        List<SegmentSnapshot> snapshots;
        InvertedIndex memSnapshot;
        synchronized (writeLock) {
            snapshots = new ArrayList<>(liveSegmentReaders.size());
            for (DiskSegmentReader r : liveSegmentReaders) {
                r.incRef();
                snapshots.add(new SegmentSnapshot(r, r.liveDocs()));
            }
            memSnapshot = memIndex;
        }

        try {
            // Use global DFS stats if supplied; otherwise compute shard-wide stats across all live segments + buffer
            CollectionStats effectiveStats = overrideStats != null
                ? overrideStats
                : collectTermStatsInternal(query, snapshots, memSnapshot);

            // 1. Search in-memory write buffer (always exhaustive; buffer is small)
            Map<Integer, Double> memScores = query.evaluate(memSnapshot, scorer, effectiveStats);
            for (Map.Entry<Integer, Double> entry : memScores.entrySet()) {
                int localId = entry.getKey();
                if (!memSnapshot.isDeleted(localId)) {
                    String extId = memSnapshot.getExternalId(localId);
                    if (extId != null) {
                        collector.collect(-1, extId, entry.getValue());
                    }
                }
            }

            // 2. Search on-disk segments using Block-Max WAND (for pure disjunctions) or exhaustive scorer
            List<TermQuery> wandTerms = (mode != ScoringMode.EXHAUSTIVE && targetK < 1000)
                ? extractPureDisjunctionTerms(query)
                : null;

            boolean usedWand = wandTerms != null && !wandTerms.isEmpty() && !snapshots.isEmpty();
            boolean anyPruned = false;
            long postingsVisited = 0L;
            long blocksSkipped = 0L;

            if (usedWand) {
                for (SegmentSnapshot snap : snapshots) {
                    BlockMaxWandScorer.WandStats ws = snap.reader().evaluateWand(
                        wandTerms, scorer, snap.liveDocs(), effectiveStats, collector
                    );
                    postingsVisited += ws.postingsVisited();
                    blocksSkipped += ws.blocksSkipped();
                    if (ws.pruned()) {
                        anyPruned = true;
                    }
                }
            } else {
                for (SegmentSnapshot snap : snapshots) {
                    Map<Integer, Double> segScores = snap.reader().evaluate(query, scorer, snap.liveDocs(), effectiveStats);
                    postingsVisited += segScores.size();
                    for (Map.Entry<Integer, Double> entry : segScores.entrySet()) {
                        String extId = snap.reader().getExternalId(entry.getKey());
                        collector.collect(entry.getKey(), extId, entry.getValue());
                    }
                }
            }

            this.lastQueryProfile = new QueryProfile(
                usedWand ? "block_max_wand" : "exhaustive",
                snapshots.size(),
                postingsVisited,
                blocksSkipped,
                anyPruned
            );

            List<TopKCollector.ScoredDoc> topDocs = collector.topDocs();
            Set<String> queryTerms = extractQueryTerms(query);

            List<Hit> hits = new ArrayList<>();
            int start = Math.min(offset, topDocs.size());
            int end = Math.min(start + limit, topDocs.size());

            for (int i = start; i < end; i++) {
                TopKCollector.ScoredDoc sd = topDocs.get(i);
                Document doc = getDocumentById(sd.externalId(), snapshots, memSnapshot);
                String title = doc != null ? doc.title() : "";
                String body = doc != null ? doc.body() : "";
                String snippet = snippetGenerator.generateSnippet(body.isEmpty() ? title : body, queryTerms);
                hits.add(new Hit(sd.externalId(), sd.score(), title, snippet));
            }

            long tookMs = (System.nanoTime() - startTime) / 1_000_000;
            return new SearchResult(hits, collector.totalHits(), !anyPruned, tookMs, offset, limit);
        } finally {
            for (SegmentSnapshot snap : snapshots) {
                snap.reader().decRef();
            }
        }
    }

    private static List<TermQuery> extractPureDisjunctionTerms(Query query) {
        if (query instanceof TermQuery tq) {
            return List.of(tq);
        }
        if (query instanceof BooleanQuery bq) {
            List<TermQuery> terms = new ArrayList<>();
            for (BooleanClause clause : bq.clauses()) {
                if (clause.occur() != BooleanClause.Occur.SHOULD) {
                    return null;
                }
                if (clause.query() instanceof TermQuery tq) {
                    terms.add(tq);
                } else {
                    return null;
                }
            }
            return terms.isEmpty() ? null : terms;
        }
        return null;
    }

    private Document getDocumentById(String extId, List<SegmentSnapshot> snapshots, InvertedIndex mem) throws IOException {
        Integer memDocId = mem.getInternalId(extId);
        if (memDocId != null && !mem.isDeleted(memDocId)) {
            return mem.getDocument(memDocId);
        }
        for (SegmentSnapshot snap : snapshots) {
            Integer localId = snap.reader().getLocalDocId(extId);
            if (localId != null && snap.liveDocs().isLive(localId)) {
                return snap.reader().getDocument(localId);
            }
        }
        return null;
    }

    private Set<String> extractQueryTerms(Query query) {
        Set<String> terms = new HashSet<>();
        collectTerms(query, terms);
        return terms;
    }

    private void collectTerms(Query query, Set<String> out) {
        if (query instanceof TermQuery tq) {
            out.add(tq.term());
        } else if (query instanceof PhraseQuery pq) {
            out.addAll(pq.terms());
        } else if (query instanceof BooleanQuery bq) {
            for (BooleanClause clause : bq.clauses()) {
                if (clause.occur() != BooleanClause.Occur.MUST_NOT) {
                    collectTerms(clause.query(), out);
                }
            }
        }
    }

    public ExplainResult explain(String queryString, String externalId, CollectionStats overrideStats) throws IOException {
        Query query = queryParser.parse(queryString);
        List<SegmentSnapshot> snapshots;
        InvertedIndex memSnapshot;
        synchronized (writeLock) {
            snapshots = new ArrayList<>(liveSegmentReaders.size());
            for (DiskSegmentReader r : liveSegmentReaders) {
                r.incRef();
                snapshots.add(new SegmentSnapshot(r, r.liveDocs()));
            }
            memSnapshot = memIndex;
        }
        try {
            Document doc = getDocumentById(externalId, snapshots, memSnapshot);
            if (doc == null) {
                return new ExplainResult(externalId, queryString, 0.0, false, "none", List.of());
            }
            CollectionStats stats = overrideStats != null
                ? overrideStats
                : collectTermStatsInternal(query, snapshots, memSnapshot);

            Map<String, Set<String>> fieldTerms = extractFieldTerms(query);
            List<ExplainResult.TermContribution> contributions = new ArrayList<>();
            double total = 0.0;

            for (Map.Entry<String, Set<String>> fe : fieldTerms.entrySet()) {
                String field = fe.getKey();
                double boost = "title".equals(field) ? 2.0 : 1.0;
                String fieldVal = "title".equals(field) ? doc.title() : doc.body();
                List<io.sift.analysis.Token> tokens = analyzer.analyze(fieldVal == null ? "" : fieldVal);
                int docLen = tokens.size();
                double avgdl = stats.avgDocLength(field);

                Map<String, Integer> tfMap = new HashMap<>();
                for (io.sift.analysis.Token tok : tokens) {
                    tfMap.merge(tok.text(), 1, Integer::sum);
                }

                for (String term : fe.getValue()) {
                    int tf = tfMap.getOrDefault(term, 0);
                    long df = stats.docFreq(field, term);
                    double idf = scorer.idf(stats.totalDocs(), df);
                    double score = tf > 0 ? scorer.scoreTerm(tf, docLen, avgdl, idf) * boost : 0.0;
                    if (tf > 0) {
                        total += score;
                        contributions.add(new ExplainResult.TermContribution(
                            field, term, tf, df, stats.totalDocs(), idf, docLen, avgdl, boost, score
                        ));
                    }
                }
            }

            List<TermQuery> wandTerms = extractPureDisjunctionTerms(query);
            String path = (wandTerms != null && !wandTerms.isEmpty() && !snapshots.isEmpty()) ? "block_max_wand" : "exhaustive";
            return new ExplainResult(externalId, queryString, total, total > 0.0, path, contributions);
        } finally {
            for (SegmentSnapshot snap : snapshots) {
                snap.reader().decRef();
            }
        }
    }

    public Manifest manifest() {
        return currentManifest;
    }

    public int lastReplayedWalRecords() {
        return lastReplayedWalRecords;
    }

    private void releaseLockQuietly() {
        if (dirLock != null) {
            try {
                dirLock.close();
            } catch (Exception ignored) {
            }
            dirLock = null;
        }
    }

    @Override
    public synchronized void close() throws IOException {
        try {
            if (walWriter != null) {
                walWriter.close();
            }
            for (DiskSegmentReader reader : liveSegmentReaders) {
                reader.decRef();
            }
            liveSegmentReaders.clear();
        } finally {
            releaseLockQuietly();
        }
    }
}
