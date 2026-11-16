package io.sift.oracle;

import io.sift.analysis.Analyzer;
import io.sift.analysis.Token;
import io.sift.model.Document;
import io.sift.rank.BM25Scorer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Deliberately naive, brute-force linear-scan search oracle (PRD 11.2).
 * Stores documents in a list, tokenizes linearly, and calculates BM25 scores
 * without inverted indexes. Serves as ground-truth oracle for differential tests.
 */
public final class BruteForceOracleEngine {

    public record OracleHit(String id, double score) {}

    private final Analyzer analyzer;
    private final BM25Scorer scorer;
    private final List<Document> documents = new ArrayList<>();
    private final Map<String, List<Token>> titleTokens = new HashMap<>();
    private final Map<String, List<Token>> bodyTokens = new HashMap<>();

    public BruteForceOracleEngine(Analyzer analyzer, BM25Scorer scorer) {
        this.analyzer = Objects.requireNonNull(analyzer);
        this.scorer = Objects.requireNonNull(scorer);
    }

    public synchronized void addDocument(Document doc) {
        documents.add(doc);
        titleTokens.put(doc.id(), analyzer.analyze(doc.title()));
        bodyTokens.put(doc.id(), analyzer.analyze(doc.body()));
    }

    public List<OracleHit> searchTerm(String term, int topK) {
        int N = documents.size();
        if (N == 0) return Collections.emptyList();

        // 1. Calculate document frequencies for title and body
        int titleDf = 0;
        int bodyDf = 0;
        long totalTitleTokens = 0;
        long totalBodyTokens = 0;

        for (Document doc : documents) {
            List<Token> tTokens = titleTokens.get(doc.id());
            List<Token> bTokens = bodyTokens.get(doc.id());

            totalTitleTokens += tTokens.size();
            totalBodyTokens += bTokens.size();

            if (containsTerm(tTokens, term)) titleDf++;
            if (containsTerm(bTokens, term)) bodyDf++;
        }

        double avgTitleLen = (double) totalTitleTokens / N;
        double avgBodyLen = (double) totalBodyTokens / N;

        double titleIdf = scorer.idf(N, titleDf);
        double bodyIdf = scorer.idf(N, bodyDf);

        // 2. Score each document linearly
        List<OracleHit> hits = new ArrayList<>();
        for (Document doc : documents) {
            List<Token> tTokens = titleTokens.get(doc.id());
            List<Token> bTokens = bodyTokens.get(doc.id());

            int tTf = countTerm(tTokens, term);
            int bTf = countTerm(bTokens, term);

            double score = 0.0;
            if (tTf > 0 && titleIdf > 0.0) {
                score += scorer.scoreTerm(tTf, tTokens.size(), avgTitleLen, titleIdf) * 2.0; // 2.0x title boost
            }
            if (bTf > 0 && bodyIdf > 0.0) {
                score += scorer.scoreTerm(bTf, bTokens.size(), avgBodyLen, bodyIdf) * 1.0;
            }

            if (score > 0.0) {
                hits.add(new OracleHit(doc.id(), score));
            }
        }

        // 3. Sort by score descending, external ID ascending
        hits.sort(Comparator.comparingDouble(OracleHit::score).reversed()
            .thenComparing(OracleHit::id));

        return hits.subList(0, Math.min(topK, hits.size()));
    }

    public List<OracleHit> searchPhrase(List<String> terms, int topK) {
        int N = documents.size();
        if (N == 0 || terms.isEmpty()) return Collections.emptyList();

        // Count doc frequency for each term
        Map<String, Integer> titleDfs = new HashMap<>();
        Map<String, Integer> bodyDfs = new HashMap<>();
        long totalTitleTokens = 0;
        long totalBodyTokens = 0;

        for (Document doc : documents) {
            List<Token> tTokens = titleTokens.get(doc.id());
            List<Token> bTokens = bodyTokens.get(doc.id());
            totalTitleTokens += tTokens.size();
            totalBodyTokens += bTokens.size();

            for (String t : terms) {
                if (containsTerm(tTokens, t)) titleDfs.merge(t, 1, Integer::sum);
                if (containsTerm(bTokens, t)) bodyDfs.merge(t, 1, Integer::sum);
            }
        }

        double avgTitleLen = (double) totalTitleTokens / N;
        double avgBodyLen = (double) totalBodyTokens / N;

        List<OracleHit> hits = new ArrayList<>();
        for (Document doc : documents) {
            List<Token> tTokens = titleTokens.get(doc.id());
            List<Token> bTokens = bodyTokens.get(doc.id());

            int titlePhraseFreq = countPhraseOccurrences(tTokens, terms);
            int bodyPhraseFreq = countPhraseOccurrences(bTokens, terms);

            double score = 0.0;
            if (titlePhraseFreq > 0) {
                double tScore = 0.0;
                for (String t : terms) {
                    double idf = scorer.idf(N, titleDfs.getOrDefault(t, 0));
                    tScore += scorer.scoreTerm(titlePhraseFreq, tTokens.size(), avgTitleLen, idf);
                }
                score += tScore * 2.0;
            }
            if (bodyPhraseFreq > 0) {
                double bScore = 0.0;
                for (String t : terms) {
                    double idf = scorer.idf(N, bodyDfs.getOrDefault(t, 0));
                    bScore += scorer.scoreTerm(bodyPhraseFreq, bTokens.size(), avgBodyLen, idf);
                }
                score += bScore * 1.0;
            }

            if (score > 0.0) {
                hits.add(new OracleHit(doc.id(), score));
            }
        }

        hits.sort(Comparator.comparingDouble(OracleHit::score).reversed()
            .thenComparing(OracleHit::id));

        return hits.subList(0, Math.min(topK, hits.size()));
    }

    private static boolean containsTerm(List<Token> tokens, String term) {
        for (Token t : tokens) {
            if (t.text().equals(term)) return true;
        }
        return false;
    }

    private static int countTerm(List<Token> tokens, String term) {
        int count = 0;
        for (Token t : tokens) {
            if (t.text().equals(term)) count++;
        }
        return count;
    }

    private static int countPhraseOccurrences(List<Token> tokens, List<String> phraseTerms) {
        if (tokens.isEmpty() || phraseTerms.isEmpty()) return 0;
        int matches = 0;
        for (int i = 0; i < tokens.size(); i++) {
            if (tokens.get(i).text().equals(phraseTerms.getFirst())) {
                int expectedPos = tokens.get(i).position();
                boolean allMatched = true;
                for (int j = 1; j < phraseTerms.size(); j++) {
                    expectedPos++;
                    int targetPos = expectedPos;
                    boolean found = false;
                    for (int k = i + 1; k < tokens.size(); k++) {
                        Token nextTok = tokens.get(k);
                        if (nextTok.position() == targetPos && nextTok.text().equals(phraseTerms.get(j))) {
                            found = true;
                            break;
                        }
                    }
                    if (!found) {
                        allMatched = false;
                        break;
                    }
                }
                if (allMatched) {
                    matches++;
                }
            }
        }
        return matches;
    }
}
