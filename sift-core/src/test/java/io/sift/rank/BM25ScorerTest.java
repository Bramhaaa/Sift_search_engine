package io.sift.rank;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.data.Offset.offset;

class BM25ScorerTest {

    private final BM25Scorer scorer = new BM25Scorer(1.2, 0.75);

    @Test
    @DisplayName("IDF is strictly non-negative even when term appears in all documents")
    void testNonNegativeIdf() {
        // When term appears in all N documents, df = N
        double idfAll = scorer.idf(100, 100);
        assertThat(idfAll).isGreaterThanOrEqualTo(0.0);

        // When term appears in 0 documents
        double idfZero = scorer.idf(100, 0);
        assertThat(idfZero).isEqualTo(0.0);

        // Rarer terms have higher IDF
        double idfRare = scorer.idf(1000, 2);
        double idfCommon = scorer.idf(1000, 500);
        assertThat(idfRare).isGreaterThan(idfCommon);
    }

    @Test
    @DisplayName("BM25 score saturates with term frequency")
    void testTfSaturation() {
        double idf = scorer.idf(1000, 10);
        double scoreTf1 = scorer.scoreTerm(1, 100, 100.0, idf);
        double scoreTf2 = scorer.scoreTerm(2, 100, 100.0, idf);
        double scoreTf10 = scorer.scoreTerm(10, 100, 100.0, idf);
        double scoreTf100 = scorer.scoreTerm(100, 100, 100.0, idf);

        assertThat(scoreTf2).isGreaterThan(scoreTf1);
        assertThat(scoreTf10).isGreaterThan(scoreTf2);
        assertThat(scoreTf100).isGreaterThan(scoreTf10);

        // Marginal gain drops due to saturation (k1 = 1.2)
        double gain1To2 = scoreTf2 - scoreTf1;
        double gain2To3 = scorer.scoreTerm(3, 100, 100.0, idf) - scoreTf2;
        assertThat(gain1To2).isGreaterThan(gain2To3);
    }

    @Test
    @DisplayName("Document length normalization penalizes longer documents for same tf")
    void testLengthNormalization() {
        double idf = scorer.idf(1000, 10);
        double shortDocScore = scorer.scoreTerm(2, 50, 100.0, idf);
        double avgDocScore = scorer.scoreTerm(2, 100, 100.0, idf);
        double longDocScore = scorer.scoreTerm(2, 500, 100.0, idf);

        assertThat(shortDocScore).isGreaterThan(avgDocScore);
        assertThat(avgDocScore).isGreaterThan(longDocScore);
    }
}
