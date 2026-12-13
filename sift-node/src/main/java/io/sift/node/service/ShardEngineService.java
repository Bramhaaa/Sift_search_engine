package io.sift.node.service;

import io.sift.engine.DiskShardEngine;
import io.sift.engine.Hit;
import io.sift.engine.SearchResult;
import io.sift.highlight.SnippetGenerator;
import io.sift.model.Document;
import io.sift.model.Field;
import io.sift.node.dto.StatsResponse;
import io.sift.rpc.ShardRpc;
import io.sift.rpc.dto.BulkIndexRequest;
import io.sift.rpc.dto.BulkIndexResponse;
import io.sift.rpc.dto.DocumentDto;
import io.sift.storage.fs.StandardFileSystem;
import io.sift.storage.segment.SegmentMetadata;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

@Service
public class ShardEngineService {

    private static final Logger log = LoggerFactory.getLogger(ShardEngineService.class);
    private static final int MAX_DOC_SIZE_BYTES = 1024 * 1024; // 1 MB (FR-ING-1)
    private static final int MAX_BULK_DOCS = 1000;              // 1,000 docs (FR-ING-2)

    private final Path dataDir;
    private volatile DiskShardEngine engine;
    private volatile boolean simulatedDown = false;
    private final java.util.concurrent.ScheduledExecutorService autoHealScheduler =
        java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
    private volatile java.util.concurrent.ScheduledFuture<?> autoHealTask;

    public ShardEngineService(@Value("${sift.data-dir:./data/shard-0}") String dataDirStr) throws IOException {
        this.dataDir = Paths.get(dataDirStr);
        log.info("Initializing Sift Shard Engine at data directory: {}", dataDir.toAbsolutePath());
        this.engine = new DiskShardEngine(dataDir, new StandardFileSystem());
    }

    public boolean isSimulatedDown() {
        return simulatedDown;
    }

    public void simulateKill(int autoHealSeconds) {
        this.simulatedDown = true;
        if (autoHealTask != null) {
            autoHealTask.cancel(false);
        }
        if (autoHealSeconds > 0) {
            autoHealTask = autoHealScheduler.schedule(() -> {
                log.info("Auto-healing simulated node outage after {}s", autoHealSeconds);
                this.simulatedDown = false;
            }, autoHealSeconds, java.util.concurrent.TimeUnit.SECONDS);
        }
    }

    public synchronized java.util.Map<String, Object> simulateRestart() throws IOException {
        if (autoHealTask != null) {
            autoHealTask.cancel(false);
        }
        long t0 = System.nanoTime();
        long prevEpoch = engine.epoch();
        engine.close();
        DiskShardEngine reopened = new DiskShardEngine(dataDir, new StandardFileSystem());
        reopened.updateEpoch(prevEpoch);
        this.engine = reopened;
        this.simulatedDown = false;
        long recoveryMs = (System.nanoTime() - t0) / 1_000_000;
        return java.util.Map.of(
            "status", "RESTARTED",
            "replayedWalRecords", reopened.lastReplayedWalRecords(),
            "recoveryMs", recoveryMs,
            "epoch", reopened.epoch()
        );
    }

    public Document getDocumentById(String id) throws IOException {
        return engine.getDocument(id);
    }

    public io.sift.engine.ExplainResult explain(String query, String docId) throws IOException {
        return engine.explain(query, docId, null);
    }

    public DiskShardEngine.QueryProfile lastQueryProfile() {
        return engine.lastQueryProfile();
    }

    public long indexDocument(DocumentDto dto) throws IOException {
        Document doc = toDocument(dto);
        return engine.index(doc);
    }

    public BulkIndexResponse bulkIndex(BulkIndexRequest request) {
        long start = System.nanoTime();
        if (request.documents().size() > MAX_BULK_DOCS) {
            throw new IllegalArgumentException("Bulk request exceeds maximum of " + MAX_BULK_DOCS + " documents (FR-ING-2)");
        }

        List<BulkIndexResponse.ItemResult> itemResults = new ArrayList<>();
        for (DocumentDto dto : request.documents()) {
            try {
                Document doc = toDocument(dto);
                long seq = engine.index(doc);
                itemResults.add(new BulkIndexResponse.ItemResult(dto.id(), "CREATED", seq, null));
            } catch (Exception e) {
                log.warn("Failed indexing document in bulk: {}", dto.id(), e);
                itemResults.add(new BulkIndexResponse.ItemResult(dto.id(), "ERROR", -1L, e.getMessage()));
            }
        }

        long tookMs = (System.nanoTime() - start) / 1_000_000;
        return new BulkIndexResponse(itemResults, tookMs);
    }

    public long deleteDocument(String id) throws IOException {
        return engine.delete(id);
    }

    public SearchResult search(String query, int offset, int limit) throws IOException {
        return engine.search(query, offset, limit);
    }

    public ShardRpc.TermStatsResponse collectStatsInternal(int shardId, ShardRpc.TermStatsRequest request) throws IOException {
        long start = System.nanoTime();
        io.sift.rank.GlobalCollectionStats stats = engine.collectTermStats(request.queryString());
        long tookMs = (System.nanoTime() - start) / 1_000_000;
        return new ShardRpc.TermStatsResponse(shardId, stats.totalDocs(), stats.fieldTotalLengths(), stats.termDocFreqs(), tookMs);
    }

    public ShardRpc.QueryResponse queryInternal(int shardId, ShardRpc.QueryRequest request) throws IOException {
        long start = System.nanoTime();
        io.sift.rank.CollectionStats globalStats = null;
        if (request.globalStats() != null) {
            ShardRpc.GlobalStatsPayload p = request.globalStats();
            globalStats = new io.sift.rank.GlobalCollectionStats(p.totalDocs(), p.fieldTotalLengths(), p.termDocFreqs());
        }
        SearchResult res = engine.search(request.queryString(), 0, request.topK(), globalStats);
        List<ShardRpc.DocScore> scores = res.hits().stream()
            .map(h -> new ShardRpc.DocScore(h.id(), h.score()))
            .toList();
        long tookMs = (System.nanoTime() - start) / 1_000_000;
        return new ShardRpc.QueryResponse(shardId, scores, res.totalHits(), tookMs);
    }

    public ShardRpc.FetchResponse fetchInternal(ShardRpc.FetchRequest request) throws IOException {
        List<ShardRpc.FetchedDoc> fetched = new ArrayList<>();
        SnippetGenerator snippetGen = new SnippetGenerator(new io.sift.analysis.StandardAnalyzer());

        for (String id : request.documentIds()) {
            Document doc = engine.getDocument(id);
            if (doc != null) {
                String source = doc.body().isEmpty() ? doc.title() : doc.body();
                String snippet = snippetGen.generateSnippet(source, request.queryTerms());
                fetched.add(new ShardRpc.FetchedDoc(doc.id(), doc.title(), snippet));
            } else {
                fetched.add(new ShardRpc.FetchedDoc(id, "", ""));
            }
        }
        return new ShardRpc.FetchResponse(fetched);
    }

    public long epoch() {
        return engine.epoch();
    }

    public void updateEpoch(long epoch) {
        engine.updateEpoch(epoch);
    }

    public void validateEpoch(long epoch) {
        engine.validateEpoch(epoch);
    }

    public long applyReplication(int shardId, ShardRpc.ReplicationBatch batch) throws IOException {
        validateEpoch(batch.epoch());
        List<Document> docs = new ArrayList<>();
        if (batch.puts() != null) {
            for (DocumentDto dto : batch.puts()) {
                docs.add(toDocument(dto));
            }
        }
        return engine.applyReplicationBatch(batch.epoch(), docs, batch.deletes());
    }

    public void refresh() throws IOException {
        engine.refresh();
    }

    public void forceMerge(int maxSegments) throws IOException {
        engine.forceMerge(maxSegments);
    }

    public StatsResponse getStats() {
        var manifest = engine.manifest();
        List<StatsResponse.SegmentStat> segmentStats = manifest.segments().stream()
            .map(s -> new StatsResponse.SegmentStat(s.name(), s.docCount(), s.deletedCount(), s.minSeqNo(), s.maxSeqNo()))
            .toList();

        return new StatsResponse(
            manifest.totalDocCount(),
            manifest.totalLiveDocCount(),
            manifest.segments().size(),
            manifest.coveredSeqNo(),
            segmentStats
        );
    }

    private Document toDocument(DocumentDto dto) {
        if (dto.id() == null || dto.id().isBlank()) {
            throw new IllegalArgumentException("Document ID must not be blank");
        }

        Document.Builder builder = Document.builder(dto.id());
        int estimatedSize = dto.id().length();

        if (dto.title() != null) {
            builder.title(dto.title());
            estimatedSize += dto.title().length();
        }
        if (dto.body() != null) {
            builder.body(dto.body());
            estimatedSize += dto.body().length();
        }
        if (dto.fields() != null) {
            for (var entry : dto.fields().entrySet()) {
                builder.addText(entry.getKey(), entry.getValue());
                estimatedSize += entry.getKey().length() + entry.getValue().length();
            }
        }

        if (estimatedSize > MAX_DOC_SIZE_BYTES) {
            throw new IllegalArgumentException("Document size exceeds 1 MB limit (FR-ING-1): estimated " + estimatedSize + " bytes");
        }

        return builder.build();
    }

    @PreDestroy
    public void shutdown() {
        log.info("Graceful shutdown triggered: flushing buffer and closing storage engine (FR-ADM-2)...");
        try {
            engine.refresh();
            engine.close();
            log.info("Sift storage engine closed cleanly.");
        } catch (Exception e) {
            log.error("Error during graceful shutdown", e);
        }
    }
}
