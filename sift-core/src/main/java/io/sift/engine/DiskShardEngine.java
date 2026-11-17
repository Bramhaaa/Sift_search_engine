package io.sift.engine;

import io.sift.analysis.Analyzer;
import io.sift.analysis.StandardAnalyzer;
import io.sift.highlight.SnippetGenerator;
import io.sift.index.InvertedIndex;
import io.sift.index.Posting;
import io.sift.model.Document;
import io.sift.query.BooleanClause;
import io.sift.query.BooleanQuery;
import io.sift.query.PhraseQuery;
import io.sift.query.Query;
import io.sift.query.QueryParser;
import io.sift.query.TermQuery;
import io.sift.rank.BM25Scorer;
import io.sift.rank.TopKCollector;
import io.sift.storage.fs.FileSystem;
import io.sift.storage.manifest.Manifest;
import io.sift.storage.manifest.ManifestManager;
import io.sift.storage.merge.SegmentMerger;
import io.sift.storage.merge.TieredMergePolicy;
import io.sift.storage.segment.DiskSegmentReader;
import io.sift.storage.segment.DiskSegmentWriter;
import io.sift.storage.segment.SegmentMetadata;
import io.sift.storage.wal.SyncPolicy;
import io.sift.storage.wal.WALReader;
import io.sift.storage.wal.WALRecord;
import io.sift.storage.wal.WALWriter;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Crash-safe, durable single-shard search engine (Milestone R1).
 * Combines Write-Ahead Log, in-memory write buffer, on-disk immutable segments,
 * atomic manifest swaps, and snapshot isolation.
 */
public final class DiskShardEngine implements Closeable {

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

    private WALWriter walWriter;
    private Manifest currentManifest;
    private final List<DiskSegmentReader> liveSegmentReaders = new ArrayList<>();

    // In-memory write buffer for uncommitted documents
    private final List<Document> writeBuffer = Collections.synchronizedList(new ArrayList<>());
    private InvertedIndex memIndex;

    // Tombstones for deletes
    private final Set<String> deletedExternalIds = ConcurrentHashMap.newKeySet();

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
        recoverAndOpen();
    }

    private void recoverAndOpen() throws IOException {
        // 1. Load latest manifest
        this.currentManifest = manifestManager.loadLatest(shardDir);

        // 2. Open all live segments in manifest
        for (SegmentMetadata meta : currentManifest.segments()) {
            DiskSegmentReader reader = new DiskSegmentReader(fs, shardDir, meta.name());
            liveSegmentReaders.add(reader);
            long num = Long.parseLong(meta.name().replace("_", ""));
            nextSegmentNum.updateAndGet(curr -> Math.max(curr, num + 1));
        }

        // 3. Replay WAL records newer than manifest's coveredSeqNo
        Path walPath = shardDir.resolve("wal.log");
        WALReader walReader = new WALReader(fs, walPath);
        List<WALRecord> uncommitted = walReader.readAndRecover(currentManifest.coveredSeqNo());

        long highestSeqNo = currentManifest.coveredSeqNo();
        for (WALRecord rec : uncommitted) {
            highestSeqNo = Math.max(highestSeqNo, rec.sequenceNumber());
            switch (rec.type()) {
                case PUT -> {
                    writeBuffer.add(rec.document());
                    memIndex.addDocument(rec.document());
                }
                case DELETE -> {
                    deletedExternalIds.add(rec.externalId());
                }
                case CHECKPOINT -> {}
            }
        }

        // 4. Initialize WAL writer starting from highestSeqNo + 1
        this.walWriter = new WALWriter(fs, walPath, syncPolicy, highestSeqNo + 1);
    }

    public long index(Document doc) throws IOException {
        Objects.requireNonNull(doc, "Document must not be null");
        synchronized (writeLock) {
            WALRecord record = WALRecord.put(0L, doc);
            long seqNo = walWriter.append(record);
            writeBuffer.add(doc);
            memIndex.addDocument(doc);
            deletedExternalIds.remove(doc.id());
            return seqNo;
        }
    }

    public long delete(String externalId) throws IOException {
        Objects.requireNonNull(externalId, "External ID must not be null");
        synchronized (writeLock) {
            WALRecord record = WALRecord.delete(0L, externalId);
            long seqNo = walWriter.append(record);
            deletedExternalIds.add(externalId);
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
            long lastSeq = walWriter.nextSeqNo();
            if (puts != null) {
                for (Document doc : puts) {
                    WALRecord record = WALRecord.put(0L, doc);
                    lastSeq = walWriter.append(record);
                    writeBuffer.add(doc);
                    memIndex.addDocument(doc);
                    deletedExternalIds.remove(doc.id());
                }
            }
            if (deletes != null) {
                for (String extId : deletes) {
                    WALRecord record = WALRecord.delete(0L, extId);
                    lastSeq = walWriter.append(record);
                    deletedExternalIds.add(extId);
                }
            }
            return lastSeq;
        }
    }

    /**
     * Flushes write buffer into a new immutable segment and updates manifest atomically (FR-ING-4, FR-IDX-1).
     */
    public void refresh() throws IOException {
        synchronized (writeLock) {
            if (writeBuffer.isEmpty()) {
                return;
            }

            List<Document> toFlush = new ArrayList<>(writeBuffer);
            long minSeq = currentManifest.coveredSeqNo() + 1;
            long maxSeq = walWriter.nextSeqNo() - 1;

            String segName = "_" + nextSegmentNum.getAndIncrement();
            DiskSegmentWriter writer = new DiskSegmentWriter(fs, shardDir, segName, analyzer);
            SegmentMetadata newMeta = writer.writeSegment(toFlush, minSeq, maxSeq);

            // Open reader for the newly created segment
            DiskSegmentReader newReader = new DiskSegmentReader(fs, shardDir, segName);

            List<SegmentMetadata> updatedSegList = new ArrayList<>(currentManifest.segments());
            updatedSegList.add(newMeta);

            Manifest newManifest = new Manifest(
                currentManifest.generation() + 1,
                maxSeq,
                updatedSegList
            );

            // Commit atomic manifest swap
            manifestManager.commit(shardDir, newManifest);

            this.currentManifest = newManifest;
            this.liveSegmentReaders.add(newReader);

            // Clear write buffer and reset in-memory index
            writeBuffer.clear();
            memIndex = new InvertedIndex(analyzer);

            // Trigger background merge check
            maybeMerge();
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
        SegmentMerger.MergeResult result = segmentMerger.merge(readersToMerge, mergedSegName, deletedExternalIds);

        // Build updated manifest
        List<SegmentMetadata> newSegList = new ArrayList<>();
        for (SegmentMetadata meta : currentManifest.segments()) {
            if (!targetNames.contains(meta.name())) {
                newSegList.add(meta);
            }
        }
        newSegList.add(result.newMetadata());

        Manifest newManifest = new Manifest(
            currentManifest.generation() + 1,
            currentManifest.coveredSeqNo(),
            newSegList
        );

        manifestManager.commit(shardDir, newManifest);

        // Update liveSegmentReaders
        this.currentManifest = newManifest;
        this.liveSegmentReaders.removeAll(readersToMerge);
        this.liveSegmentReaders.add(result.newReader());

        // Dereference old readers and schedule file deletion
        for (DiskSegmentReader r : readersToMerge) {
            r.decRef();
        }
        segmentMerger.deleteMergedSegmentFiles(result.mergedSegmentNames());
    }

    public SearchResult search(String queryString, int offset, int limit) throws IOException {
        Query query = queryParser.parse(queryString);
        return search(query, offset, limit);
    }

    public SearchResult search(Query query, int offset, int limit) throws IOException {
        long startTime = System.nanoTime();
        int targetK = offset + limit;
        TopKCollector collector = new TopKCollector(targetK);

        // Snapshot of current readers + memIndex
        List<DiskSegmentReader> readersSnapshot;
        InvertedIndex memSnapshot;
        synchronized (writeLock) {
            readersSnapshot = new ArrayList<>(liveSegmentReaders);
            for (DiskSegmentReader r : readersSnapshot) {
                r.incRef();
            }
            memSnapshot = memIndex;
        }

        try {
            // 1. Search in-memory write buffer
            Map<Integer, Double> memScores = query.evaluate(memSnapshot, scorer);
            for (Map.Entry<Integer, Double> entry : memScores.entrySet()) {
                String extId = memSnapshot.getExternalId(entry.getKey());
                if (extId != null && !deletedExternalIds.contains(extId)) {
                    collector.collect(-1, extId, entry.getValue());
                }
            }

            // 2. Search on-disk segments
            for (DiskSegmentReader reader : readersSnapshot) {
                Map<Integer, Double> segScores = reader.evaluate(query, scorer, deletedExternalIds);
                for (Map.Entry<Integer, Double> entry : segScores.entrySet()) {
                    Document doc = reader.getDocument(entry.getKey());
                    collector.collect(entry.getKey(), doc.id(), entry.getValue());
                }
            }

            List<TopKCollector.ScoredDoc> topDocs = collector.topDocs();
            Set<String> queryTerms = extractQueryTerms(query);

            List<Hit> hits = new ArrayList<>();
            int start = Math.min(offset, topDocs.size());
            int end = Math.min(start + limit, topDocs.size());

            for (int i = start; i < end; i++) {
                TopKCollector.ScoredDoc sd = topDocs.get(i);
                Document doc = getDocumentById(sd.externalId(), readersSnapshot, memSnapshot);
                String title = doc != null ? doc.title() : "";
                String body = doc != null ? doc.body() : "";
                String snippet = snippetGenerator.generateSnippet(body.isEmpty() ? title : body, queryTerms);
                hits.add(new Hit(sd.externalId(), sd.score(), title, snippet));
            }

            long tookMs = (System.nanoTime() - startTime) / 1_000_000;
            return new SearchResult(hits, collector.totalHits(), true, tookMs, offset, limit);
        } finally {
            for (DiskSegmentReader r : readersSnapshot) {
                r.decRef();
            }
        }
    }

    private Document getDocumentById(String extId, List<DiskSegmentReader> readers, InvertedIndex mem) throws IOException {
        Integer memDocId = mem.getInternalId(extId);
        if (memDocId != null) {
            return mem.getDocument(memDocId);
        }
        for (DiskSegmentReader reader : readers) {
            for (int i = 0; i < reader.docCount(); i++) {
                Document d = reader.getDocument(i);
                if (d.id().equals(extId)) {
                    return d;
                }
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

    public Manifest manifest() {
        return currentManifest;
    }

    @Override
    public synchronized void close() throws IOException {
        walWriter.close();
        for (DiskSegmentReader reader : liveSegmentReaders) {
            reader.close();
        }
        liveSegmentReaders.clear();
    }
}
