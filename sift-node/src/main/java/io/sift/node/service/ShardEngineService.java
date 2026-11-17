package io.sift.node.service;

import io.sift.engine.DiskShardEngine;
import io.sift.engine.SearchResult;
import io.sift.model.Document;
import io.sift.model.Field;
import io.sift.node.dto.BulkIndexRequest;
import io.sift.node.dto.BulkIndexResponse;
import io.sift.node.dto.DocumentDto;
import io.sift.node.dto.StatsResponse;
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

    private final DiskShardEngine engine;

    public ShardEngineService(@Value("${sift.data-dir:./data/shard-0}") String dataDirStr) throws IOException {
        Path dataDir = Paths.get(dataDirStr);
        log.info("Initializing Sift Shard Engine at data directory: {}", dataDir.toAbsolutePath());
        this.engine = new DiskShardEngine(dataDir, new StandardFileSystem());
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
