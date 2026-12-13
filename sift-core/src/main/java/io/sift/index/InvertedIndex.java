package io.sift.index;

import io.sift.analysis.Analyzer;
import io.sift.analysis.Token;
import io.sift.model.Document;
import io.sift.model.Field;
import io.sift.model.FieldType;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * In-memory inverted index for Sift search engine.
 * Supports atomic document updates and tombstoned deletes via an internal deleted-doc bitset.
 */
public final class InvertedIndex {

    private final Analyzer analyzer;
    private final AtomicInteger nextDocId = new AtomicInteger(0);

    // Document mappings
    private final Map<String, Integer> externalToInternalId = new ConcurrentHashMap<>();
    private final List<String> internalToExternalId = Collections.synchronizedList(new ArrayList<>());
    private final List<Document> storedDocuments = Collections.synchronizedList(new ArrayList<>());
    private final BitSet deletedDocIds = new BitSet();

    // Field-specific inverted indices: fieldName -> term -> List<Posting>
    private final Map<String, Map<String, List<Posting>>> index = new ConcurrentHashMap<>();

    // Document lengths for BM25 length normalization: fieldName -> docId -> length
    private final Map<String, List<Integer>> fieldDocLengths = new ConcurrentHashMap<>();
    private final Map<String, Long> totalFieldLengths = new ConcurrentHashMap<>();

    public InvertedIndex(Analyzer analyzer) {
        this.analyzer = Objects.requireNonNull(analyzer, "Analyzer must not be null");
    }

    public synchronized int addDocument(Document doc) {
        Objects.requireNonNull(doc, "Document must not be null");

        String extId = doc.id();
        Integer existingDocId = externalToInternalId.get(extId);
        if (existingDocId != null) {
            deletedDocIds.set(existingDocId);
        }

        int docId = nextDocId.getAndIncrement();
        externalToInternalId.put(extId, docId);
        internalToExternalId.add(extId);
        storedDocuments.add(doc);

        for (Field field : doc.fields().values()) {
            String fieldName = field.name();
            index.putIfAbsent(fieldName, new ConcurrentHashMap<>());
            fieldDocLengths.putIfAbsent(fieldName, Collections.synchronizedList(new ArrayList<>()));

            List<Integer> lengths = fieldDocLengths.get(fieldName);
            while (lengths.size() <= docId) {
                lengths.add(0);
            }

            if (field.type() == FieldType.TEXT) {
                List<Token> tokens = analyzer.analyze(field.value());
                int docLength = tokens.size();
                lengths.set(docId, docLength);
                totalFieldLengths.merge(fieldName, (long) docLength, Long::sum);

                Map<String, List<Posting>> termMap = index.get(fieldName);
                for (Token token : tokens) {
                    List<Posting> postings = termMap.computeIfAbsent(token.text(), k -> Collections.synchronizedList(new ArrayList<>()));
                    Posting posting;
                    if (postings.isEmpty() || postings.getLast().docId() != docId) {
                        posting = new Posting(docId);
                        postings.add(posting);
                    } else {
                        posting = postings.getLast();
                    }
                    posting.addPosition(token.position());
                }
            } else if (field.type() == FieldType.KEYWORD) {
                lengths.set(docId, 1);
                totalFieldLengths.merge(fieldName, 1L, Long::sum);

                Map<String, List<Posting>> termMap = index.get(fieldName);
                List<Posting> postings = termMap.computeIfAbsent(field.value(), k -> Collections.synchronizedList(new ArrayList<>()));
                Posting posting = new Posting(docId);
                posting.addPosition(0);
                postings.add(posting);
            }
        }

        return docId;
    }

    public synchronized boolean deleteByExternalId(String externalId) {
        Integer existing = externalToInternalId.remove(externalId);
        if (existing != null) {
            deletedDocIds.set(existing);
            return true;
        }
        return false;
    }

    public synchronized boolean isDeleted(int docId) {
        return deletedDocIds.get(docId);
    }

    public synchronized List<Document> liveDocuments() {
        List<Document> result = new ArrayList<>();
        int count = storedDocuments.size();
        for (int i = 0; i < count; i++) {
            if (!deletedDocIds.get(i)) {
                result.add(storedDocuments.get(i));
            }
        }
        return result;
    }

    public synchronized int liveDocumentCount() {
        return nextDocId.get() - deletedDocIds.cardinality();
    }

    public int documentCount() {
        return nextDocId.get();
    }

    public String getExternalId(int docId) {
        if (docId < 0 || docId >= internalToExternalId.size()) {
            return null;
        }
        return internalToExternalId.get(docId);
    }

    public Integer getInternalId(String externalId) {
        return externalToInternalId.get(externalId);
    }

    public Document getDocument(int docId) {
        if (docId < 0 || docId >= storedDocuments.size()) {
            return null;
        }
        return storedDocuments.get(docId);
    }

    public List<Posting> getPostings(String field, String term) {
        Map<String, List<Posting>> termMap = index.get(field);
        if (termMap == null) {
            return Collections.emptyList();
        }
        List<Posting> postings = termMap.get(term);
        return postings == null ? Collections.emptyList() : postings;
    }

    public int docFreq(String field, String term) {
        return getPostings(field, term).size();
    }

    public int getDocumentLength(String field, int docId) {
        List<Integer> lengths = fieldDocLengths.get(field);
        if (lengths == null || docId >= lengths.size()) {
            return 0;
        }
        return lengths.get(docId);
    }

    public long totalFieldLength(String field) {
        return totalFieldLengths.getOrDefault(field, 0L);
    }

    public double getAverageDocumentLength(String field) {
        int docCount = documentCount();
        if (docCount == 0) {
            return 0.0;
        }
        long totalLen = totalFieldLengths.getOrDefault(field, 0L);
        return (double) totalLen / docCount;
    }

    public Analyzer analyzer() {
        return analyzer;
    }
}
