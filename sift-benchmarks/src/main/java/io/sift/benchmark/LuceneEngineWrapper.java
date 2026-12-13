package io.sift.benchmark;

import io.sift.model.Document;
import org.apache.lucene.analysis.en.EnglishAnalyzer;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.queryparser.classic.MultiFieldQueryParser;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.TopDocs;
import org.apache.lucene.search.similarities.BM25Similarity;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Lucene baseline engine wrapper for differential benchmarking and relevance evaluation.
 */
public final class LuceneEngineWrapper implements Closeable {

    private final Path indexPath;
    private final Directory directory;
    private final EnglishAnalyzer analyzer;
    private IndexWriter writer;
    private IndexReader reader;
    private IndexSearcher searcher;

    public LuceneEngineWrapper(Path indexPath) throws IOException {
        this.indexPath = indexPath;
        this.directory = FSDirectory.open(indexPath);
        this.analyzer = new EnglishAnalyzer();

        IndexWriterConfig config = new IndexWriterConfig(analyzer);
        config.setSimilarity(new BM25Similarity(1.2f, 0.75f));
        this.writer = new IndexWriter(directory, config);
    }

    public void index(Document doc) throws IOException {
        org.apache.lucene.document.Document luceneDoc = new org.apache.lucene.document.Document();
        luceneDoc.add(new StringField("id", doc.id(), Field.Store.YES));

        if (doc.title() != null) {
            luceneDoc.add(new TextField("title", doc.title(), Field.Store.YES));
        }
        if (doc.body() != null) {
            luceneDoc.add(new TextField("body", doc.body(), Field.Store.YES));
        }

        writer.addDocument(luceneDoc);
    }

    public void commit() throws IOException {
        writer.commit();
        if (reader != null) {
            reader.close();
        }
        this.reader = DirectoryReader.open(directory);
        this.searcher = new IndexSearcher(reader);
        this.searcher.setSimilarity(new BM25Similarity(1.2f, 0.75f));
    }

    public record LuceneHit(String id, float score) {}

    public List<LuceneHit> search(String queryString, int topK) throws Exception {
        if (searcher == null) {
            commit();
        }
        String[] fields = new String[]{"title", "body"};
        Map<String, Float> boosts = Map.of("title", 2.0f, "body", 1.0f);
        MultiFieldQueryParser parser = new MultiFieldQueryParser(fields, analyzer, boosts);
        org.apache.lucene.search.Query q = parser.parse(queryString);
        TopDocs topDocs = searcher.search(q, topK);

        List<LuceneHit> hits = new ArrayList<>(topDocs.scoreDocs.length);
        for (ScoreDoc sd : topDocs.scoreDocs) {
            org.apache.lucene.document.Document d = reader.storedFields().document(sd.doc);
            hits.add(new LuceneHit(d.get("id"), sd.score));
        }
        return hits;
    }

    /**
     * Escapes natural-language query text (e.g. BEIR claims) safely before parsing.
     */
    public List<LuceneHit> searchNaturalLanguage(String rawText, int topK) throws Exception {
        String escaped = org.apache.lucene.queryparser.classic.QueryParser.escape(rawText);
        if (escaped.isBlank()) {
            return List.of();
        }
        return search(escaped, topK);
    }

    @Override
    public void close() throws IOException {
        if (reader != null) {
            reader.close();
        }
        if (writer != null && writer.isOpen()) {
            writer.close();
        }
        directory.close();
    }
}
