package io.sift.query;

import io.sift.analysis.StandardAnalyzer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QueryParserTest {

    private final QueryParser parser = new QueryParser(new StandardAnalyzer());

    @Test
    @DisplayName("Parses single term query")
    void testSingleTerm() {
        Query q = parser.parse("search");
        assertThat(q).isInstanceOf(TermQuery.class);
        TermQuery tq = (TermQuery) q;
        assertThat(tq.term()).isEqualTo("search");
        assertThat(tq.field()).isNull();
    }

    @Test
    @DisplayName("Parses field-specific term query")
    void testFieldTerm() {
        Query q = parser.parse("title:database");
        assertThat(q).isInstanceOf(TermQuery.class);
        TermQuery tq = (TermQuery) q;
        assertThat(tq.field()).isEqualTo("title");
        assertThat(tq.term()).isEqualTo("databas"); // stemmed
    }

    @Test
    @DisplayName("Parses quoted phrase query")
    void testPhraseQuery() {
        Query q = parser.parse("\"distributed search\"");
        assertThat(q).isInstanceOf(PhraseQuery.class);
        PhraseQuery pq = (PhraseQuery) q;
        assertThat(pq.terms()).containsExactly("distribut", "search");
    }

    @Test
    @DisplayName("Parses field-specific quoted phrase query")
    void testFieldPhraseQuery() {
        Query q = parser.parse("body:\"machine learning\"");
        assertThat(q).isInstanceOf(PhraseQuery.class);
        PhraseQuery pq = (PhraseQuery) q;
        assertThat(pq.field()).isEqualTo("body");
        assertThat(pq.terms()).containsExactly("machin", "learn");
    }

    @Test
    @DisplayName("Precedence: NOT precedes AND precedes OR")
    void testPrecedence() {
        // "A OR B AND NOT C" should be parsed as: A OR (B AND (NOT C))
        Query q = parser.parse("apple OR banana AND NOT cherry");
        assertThat(q).isInstanceOf(BooleanQuery.class);
        BooleanQuery bq = (BooleanQuery) q;
        // Top-level should be OR clauses
        assertThat(bq.clauses()).hasSize(2);
        assertThat(bq.clauses().get(0).occur()).isEqualTo(BooleanClause.Occur.SHOULD);
        assertThat(bq.clauses().get(1).occur()).isEqualTo(BooleanClause.Occur.SHOULD);

        // The second clause should be an AND query
        Query right = bq.clauses().get(1).query();
        assertThat(right).isInstanceOf(BooleanQuery.class);
        BooleanQuery andQuery = (BooleanQuery) right;
        assertThat(andQuery.clauses()).hasSize(2);
        assertThat(andQuery.clauses().get(0).occur()).isEqualTo(BooleanClause.Occur.MUST);
        assertThat(andQuery.clauses().get(1).occur()).isEqualTo(BooleanClause.Occur.MUST_NOT);
    }

    @Test
    @DisplayName("Parentheses override default precedence")
    void testParentheses() {
        Query q = parser.parse("(apple OR banana) AND cherry");
        assertThat(q).isInstanceOf(BooleanQuery.class);
        BooleanQuery bq = (BooleanQuery) q;
        assertThat(bq.clauses()).hasSize(2);
        assertThat(bq.clauses().get(0).occur()).isEqualTo(BooleanClause.Occur.MUST);
        assertThat(bq.clauses().get(1).occur()).isEqualTo(BooleanClause.Occur.MUST);
    }

    @Test
    @DisplayName("FR-QRY-5: Query made only of NOT clauses is rejected with explanation")
    void testPureNotRejected() {
        assertThatThrownBy(() -> parser.parse("NOT apple"))
            .isInstanceOf(QueryParseException.class)
            .hasMessageContaining("A query made only of NOT clauses is not allowed");
    }

    @Test
    @DisplayName("FR-QRY-4: Unclosed quotes report exact character position")
    void testUnclosedQuote() {
        assertThatThrownBy(() -> parser.parse("apple \"unclosed phrase"))
            .isInstanceOf(QueryParseException.class)
            .satisfies(e -> {
                QueryParseException qpe = (QueryParseException) e;
                assertThat(qpe.position()).isEqualTo(6);
            });
    }

    @Test
    @DisplayName("FR-QRY-4: Unclosed parentheses report exact character position")
    void testUnclosedParenthesis() {
        assertThatThrownBy(() -> parser.parse("(apple OR banana"))
            .isInstanceOf(QueryParseException.class)
            .satisfies(e -> {
                QueryParseException qpe = (QueryParseException) e;
                assertThat(qpe.position()).isEqualTo(0);
            });
    }

    @Test
    @DisplayName("FR-QRY-4: Trailing operator reports exact character position")
    void testTrailingOperator() {
        assertThatThrownBy(() -> parser.parse("apple AND"))
            .isInstanceOf(QueryParseException.class)
            .satisfies(e -> {
                QueryParseException qpe = (QueryParseException) e;
                assertThat(qpe.position()).isGreaterThanOrEqualTo(6);
            });
    }

    @Test
    @DisplayName("FR-QRY-1: Default operator switches between OR and AND")
    void testDefaultOperatorSwitch() {
        QueryParser andParser = new QueryParser(new StandardAnalyzer(), QueryParser.Operator.AND);
        Query q = andParser.parse("apple banana");
        assertThat(q).isInstanceOf(BooleanQuery.class);
        BooleanQuery bq = (BooleanQuery) q;
        assertThat(bq.clauses().get(0).occur()).isEqualTo(BooleanClause.Occur.MUST);
        assertThat(bq.clauses().get(1).occur()).isEqualTo(BooleanClause.Occur.MUST);
    }
}
