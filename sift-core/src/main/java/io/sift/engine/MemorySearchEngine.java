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
import io.sift.rank.TopKCollector;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * In-memory Sift search engine for R0 walking skeleton.
 */
public final class MemorySearchEngine {

    private final InvertedIndex index;
    private final BM25Scorer scorer;
    private final QueryParser queryParser;
    private final SnippetGenerator snippetGenerator;

    public MemorySearchEngine() {
        this(new StandardAnalyzer(), new BM25Scorer());
    }

    public MemorySearchEngine(Analyzer analyzer, BM25Scorer scorer) {
        Objects.requireNonNull(analyzer, "Analyzer must not be null");
        Objects.requireNonNull(scorer, "BM25Scorer must not be null");
        this.index = new InvertedIndex(analyzer);
        this.scorer = scorer;
        this.queryParser = new QueryParser(analyzer);
        this.snippetGenerator = new SnippetGenerator(analyzer);
    }

    public synchronized void index(Document doc) {
        index.addDocument(doc);
    }

    public synchronized void indexAll(Iterable<Document> docs) {
        for (Document doc : docs) {
            index.addDocument(doc);
        }
    }

    public SearchResult search(String queryString, int offset, int limit) {
        Query query = queryParser.parse(queryString);
        return search(query, offset, limit);
    }

    public SearchResult search(Query query, int offset, int limit) {
        long startTime = System.nanoTime();

        if (offset < 0) throw new IllegalArgumentException("offset must be non-negative: " + offset);
        if (limit <= 0) throw new IllegalArgumentException("limit must be positive: " + limit);
        if (offset + limit > 1000) {
            throw new IllegalArgumentException("offset + limit must not exceed 1000 (FR-RES-5)");
        }

        int targetK = offset + limit;
        TopKCollector collector = new TopKCollector(targetK);

        Map<Integer, Double> scoredDocs = query.evaluate(index, scorer);
        for (Map.Entry<Integer, Double> entry : scoredDocs.entrySet()) {
            int docId = entry.getKey();
            double score = entry.getValue();
            String extId = index.getExternalId(docId);
            if (extId != null) {
                collector.collect(docId, extId, score);
            }
        }

        List<TopKCollector.ScoredDoc> topDocs = collector.topDocs();
        long totalHits = collector.totalHits();

        // Extract query terms for snippet generation
        Set<String> queryTerms = extractQueryTerms(query);

        List<Hit> hits = new ArrayList<>();
        int start = Math.min(offset, topDocs.size());
        int end = Math.min(start + limit, topDocs.size());

        for (int i = start; i < end; i++) {
            TopKCollector.ScoredDoc sd = topDocs.get(i);
            Document doc = index.getDocument(sd.docId());
            String title = doc != null ? doc.title() : "";
            String body = doc != null ? doc.body() : "";
            String snippet = snippetGenerator.generateSnippet(body.isEmpty() ? title : body, queryTerms);
            hits.add(new Hit(sd.externalId(), sd.score(), title, snippet));
        }

        long tookMs = (System.nanoTime() - startTime) / 1_000_000;
        return new SearchResult(hits, totalHits, true, tookMs, offset, limit);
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

    public int documentCount() {
        return index.documentCount();
    }

    public Document getDocument(String id) {
        Integer docId = index.getInternalId(id);
        return docId != null ? index.getDocument(docId) : null;
    }

    public InvertedIndex index() {
        return index;
    }

    public BM25Scorer scorer() {
        return scorer;
    }
}
