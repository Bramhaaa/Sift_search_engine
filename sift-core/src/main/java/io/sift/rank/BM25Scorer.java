package io.sift.rank;

import io.sift.index.InvertedIndex;

/**
 * BM25 ranking algorithm implementation.
 * Guarantees strictly non-negative IDF:
 * IDF(t) = ln(1 + (N - n(t) + 0.5) / (n(t) + 0.5))
 */
public final class BM25Scorer {

    public static final double DEFAULT_K1 = 1.2;
    public static final double DEFAULT_B = 0.75;

    private final double k1;
    private final double b;

    public BM25Scorer() {
        this(DEFAULT_K1, DEFAULT_B);
    }

    public BM25Scorer(double k1, double b) {
        if (k1 < 0) throw new IllegalArgumentException("k1 must be non-negative: " + k1);
        if (b < 0 || b > 1) throw new IllegalArgumentException("b must be in [0, 1]: " + b);
        this.k1 = k1;
        this.b = b;
    }

    public double k1() {
        return k1;
    }

    public double b() {
        return b;
    }

    /**
     * Computes the strictly non-negative Inverse Document Frequency.
     *
     * @param totalDocs Total number of documents in collection (N)
     * @param docFreq   Number of documents containing the term (n)
     * @return non-negative IDF
     */
    public double idf(long totalDocs, long docFreq) {
        if (totalDocs == 0 || docFreq == 0) {
            return 0.0;
        }
        double numerator = totalDocs - docFreq + 0.5;
        double denominator = docFreq + 0.5;
        return Math.log(1.0 + (numerator / denominator));
    }

    /**
     * Computes the BM25 score for a single term in a document.
     *
     * @param termFreq  Term frequency in document f(t, D)
     * @param docLength Document length in tokens |D|
     * @param avgDocLength Average document length in collection avgdl
     * @param idf Precomputed IDF
     * @return BM25 score component
     */
    public double scoreTerm(int termFreq, int docLength, double avgDocLength, double idf) {
        if (termFreq <= 0 || idf <= 0.0) {
            return 0.0;
        }
        double lenNorm = avgDocLength > 0 ? (double) docLength / avgDocLength : 1.0;
        double denominator = termFreq + k1 * (1.0 - b + b * lenNorm);
        double tfWeight = (termFreq * (k1 + 1.0)) / denominator;
        return idf * tfWeight;
    }
}
