package io.sift.query;

import io.sift.analysis.Analyzer;
import io.sift.analysis.Token;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Hand-written recursive descent query parser.
 * Supports:
 * - Terms: hello, title:sift
 * - Phrases: "distributed search", title:"inverted index"
 * - Operators: AND, OR, NOT (precedence: NOT > AND > OR)
 * - Grouping: (a OR b) AND c
 * - Configurable default operator (OR / AND)
 * - Exact character offset tracking for all syntax errors (FR-QRY-4)
 */
public final class QueryParser {

    public enum Operator {
        OR,
        AND
    }

    private final Analyzer analyzer;
    private final Operator defaultOperator;

    public QueryParser(Analyzer analyzer) {
        this(analyzer, Operator.OR);
    }

    public QueryParser(Analyzer analyzer, Operator defaultOperator) {
        this.analyzer = Objects.requireNonNull(analyzer, "analyzer must not be null");
        this.defaultOperator = Objects.requireNonNull(defaultOperator, "defaultOperator must not be null");
    }

    public Query parse(String queryString) {
        if (queryString == null || queryString.trim().isEmpty()) {
            throw new QueryParseException("Query string must not be empty", 0);
        }

        Lexer lexer = new Lexer(queryString);
        List<LexToken> tokens = lexer.tokenize();
        Parser parser = new Parser(tokens, queryString, analyzer, defaultOperator);
        Query query = parser.parseExpression();

        if (parser.hasMoreTokens()) {
            LexToken next = parser.peek();
            throw new QueryParseException("Unexpected token '" + next.text + "'", next.startOffset);
        }

        validateNoPureNot(query);
        return query;
    }

    private static void validateNoPureNot(Query query) {
        if (isPureNot(query)) {
            throw new QueryParseException("A query made only of NOT clauses is not allowed", 0);
        }
    }

    private static boolean isPureNot(Query query) {
        if (query instanceof NotQuery) {
            return true;
        }
        if (query instanceof BooleanQuery bq) {
            boolean hasPositive = false;
            for (BooleanClause clause : bq.clauses()) {
                if (clause.occur() != BooleanClause.Occur.MUST_NOT) {
                    if (!isPureNot(clause.query())) {
                        hasPositive = true;
                    }
                }
            }
            return !hasPositive;
        }
        return false;
    }

    // -------------------------------------------------------------
    // Lexer & Tokens
    // -------------------------------------------------------------

    private enum TokenType {
        TERM,
        PHRASE,
        FIELD_PREFIX, // e.g. "title:"
        AND,
        OR,
        NOT,
        LPAREN,
        RPAREN,
        EOF
    }

    private record LexToken(TokenType type, String text, int startOffset, int endOffset) {}

    private static class Lexer {
        private final String input;
        private final int length;
        private int pos = 0;

        Lexer(String input) {
            this.input = input;
            this.length = input.length();
        }

        List<LexToken> tokenize() {
            List<LexToken> tokens = new ArrayList<>();
            while (pos < length) {
                skipWhitespace();
                if (pos >= length) break;

                char c = input.charAt(pos);
                int start = pos;

                if (c == '(') {
                    tokens.add(new LexToken(TokenType.LPAREN, "(", start, ++pos));
                } else if (c == ')') {
                    tokens.add(new LexToken(TokenType.RPAREN, ")", start, ++pos));
                } else if (c == '"') {
                    // Quoted phrase
                    pos++; // skip open quote
                    StringBuilder phrase = new StringBuilder();
                    while (pos < length && input.charAt(pos) != '"') {
                        phrase.append(input.charAt(pos));
                        pos++;
                    }
                    if (pos >= length) {
                        throw new QueryParseException("Unclosed quotation mark", start);
                    }
                    pos++; // skip close quote
                    tokens.add(new LexToken(TokenType.PHRASE, phrase.toString(), start, pos));
                } else {
                    // Word or keyword operator or field prefix
                    StringBuilder sb = new StringBuilder();
                    while (pos < length && !isSpecialChar(input.charAt(pos))) {
                        sb.append(input.charAt(pos));
                        pos++;
                    }

                    String word = sb.toString();
                    if (pos < length && input.charAt(pos) == ':' && !word.isEmpty()) {
                        // Field prefix e.g. "title:"
                        pos++; // skip ':'
                        tokens.add(new LexToken(TokenType.FIELD_PREFIX, word, start, pos));
                    } else {
                        String upper = word.toUpperCase(Locale.ROOT);
                        switch (upper) {
                            case "AND" -> tokens.add(new LexToken(TokenType.AND, word, start, pos));
                            case "OR" -> tokens.add(new LexToken(TokenType.OR, word, start, pos));
                            case "NOT" -> tokens.add(new LexToken(TokenType.NOT, word, start, pos));
                            default -> tokens.add(new LexToken(TokenType.TERM, word, start, pos));
                        }
                    }
                }
            }
            tokens.add(new LexToken(TokenType.EOF, "", length, length));
            return tokens;
        }

        private void skipWhitespace() {
            while (pos < length && Character.isWhitespace(input.charAt(pos))) {
                pos++;
            }
        }

        private static boolean isSpecialChar(char c) {
            return Character.isWhitespace(c) || c == '(' || c == ')' || c == '"' || c == ':';
        }
    }

    // -------------------------------------------------------------
    // Recursive Descent Parser
    // Grammar:
    // Expression ::= OrExpr
    // OrExpr     ::= AndExpr ( "OR" AndExpr )*
    // AndExpr    ::= NotExpr ( ("AND" | <implicit>) NotExpr )*
    // NotExpr    ::= "NOT" NotExpr | Primary
    // Primary    ::= [FIELD_PREFIX] ( '(' Expression ')' | PHRASE | TERM )
    // -------------------------------------------------------------

    private static class Parser {
        private final List<LexToken> tokens;
        private final String rawQuery;
        private final Analyzer analyzer;
        private final Operator defaultOperator;
        private int current = 0;

        Parser(List<LexToken> tokens, String rawQuery, Analyzer analyzer, Operator defaultOperator) {
            this.tokens = tokens;
            this.rawQuery = rawQuery;
            this.analyzer = analyzer;
            this.defaultOperator = defaultOperator;
        }

        boolean hasMoreTokens() {
            return peek().type != TokenType.EOF;
        }

        LexToken peek() {
            return tokens.get(current);
        }

        LexToken advance() {
            LexToken tok = peek();
            if (tok.type != TokenType.EOF) {
                current++;
            }
            return tok;
        }

        boolean match(TokenType type) {
            if (peek().type == type) {
                advance();
                return true;
            }
            return false;
        }

        Query parseExpression() {
            return parseOr();
        }

        private Query parseOr() {
            List<BooleanClause> clauses = new ArrayList<>();
            Query first = parseAnd();
            addClause(clauses, first, BooleanClause.Occur.SHOULD);

            while (true) {
                if (match(TokenType.OR)) {
                    if (!hasMoreTokens() || peek().type == TokenType.RPAREN) {
                        throw new QueryParseException("Premature end of query after OR", peek().startOffset);
                    }
                    Query next = parseAnd();
                    addClause(clauses, next, BooleanClause.Occur.SHOULD);
                } else if (defaultOperator == Operator.OR && isNextImplicitClause()) {
                    Query next = parseAnd();
                    addClause(clauses, next, BooleanClause.Occur.SHOULD);
                } else {
                    break;
                }
            }

            if (clauses.size() == 1 && clauses.getFirst().occur() == BooleanClause.Occur.SHOULD) {
                return clauses.getFirst().query();
            }

            return new BooleanQuery(clauses);
        }

        private Query parseAnd() {
            List<BooleanClause> clauses = new ArrayList<>();
            Query first = parseNot();
            addClause(clauses, first, BooleanClause.Occur.MUST);

            while (true) {
                if (match(TokenType.AND)) {
                    if (!hasMoreTokens() || peek().type == TokenType.RPAREN) {
                        throw new QueryParseException("Premature end of query after AND", peek().startOffset);
                    }
                    addClause(clauses, parseNot(), BooleanClause.Occur.MUST);
                } else if (isNextImplicitClause()) {
                    // Next token is a Primary or NOT without explicit operator
                    if (defaultOperator == Operator.AND) {
                        addClause(clauses, parseNot(), BooleanClause.Occur.MUST);
                    } else {
                        // Default operator is OR; break to let outer parseOr handle it
                        break;
                    }
                } else {
                    break;
                }
            }

            if (clauses.size() == 1 && clauses.getFirst().occur() == BooleanClause.Occur.MUST) {
                return clauses.getFirst().query();
            }

            return new BooleanQuery(clauses);
        }

        private void addClause(List<BooleanClause> list, Query q, BooleanClause.Occur defaultOccur) {
            if (q instanceof NotQuery nq) {
                list.add(new BooleanClause(nq.query(), BooleanClause.Occur.MUST_NOT));
            } else {
                list.add(new BooleanClause(q, defaultOccur));
            }
        }

        private boolean isNextImplicitClause() {
            TokenType t = peek().type;
            return t == TokenType.TERM || t == TokenType.PHRASE || t == TokenType.FIELD_PREFIX
                    || t == TokenType.LPAREN || t == TokenType.NOT;
        }

        private Query parseNot() {
            if (match(TokenType.NOT)) {
                LexToken notToken = tokens.get(current - 1);
                if (!hasMoreTokens() || peek().type == TokenType.RPAREN) {
                    throw new QueryParseException("Premature end of query after NOT", notToken.endOffset);
                }
                Query operand = parseNot();
                return new NotQuery(operand);
            }
            return parsePrimary();
        }

        private Query parsePrimary() {
            String field = null;
            if (peek().type == TokenType.FIELD_PREFIX) {
                field = advance().text;
            }

            LexToken tok = peek();
            if (tok.type == TokenType.LPAREN) {
                int openParenOffset = tok.startOffset;
                advance(); // consume '('
                if (peek().type == TokenType.RPAREN) {
                    throw new QueryParseException("Empty parentheses are not allowed", openParenOffset);
                }
                Query inner = parseExpression();
                if (!match(TokenType.RPAREN)) {
                    throw new QueryParseException("Unmatched opening parenthesis", openParenOffset);
                }
                return inner;
            }

            if (tok.type == TokenType.PHRASE) {
                advance();
                return buildPhraseQuery(field, tok.text, tok.startOffset);
            }

            if (tok.type == TokenType.TERM) {
                advance();
                return buildTermQuery(field, tok.text);
            }

            if (tok.type == TokenType.RPAREN) {
                throw new QueryParseException("Unexpected closing parenthesis", tok.startOffset);
            }

            throw new QueryParseException("Expected term, phrase, or subquery but found " + tok.type, tok.startOffset);
        }

        private Query buildTermQuery(String field, String rawText) {
            List<Token> analyzed = analyzer.analyze(rawText);
            if (analyzed.isEmpty()) {
                return new TermQuery(field, rawText.toLowerCase(Locale.ROOT));
            }
            if (analyzed.size() == 1) {
                return new TermQuery(field, analyzed.getFirst().text());
            }
            List<String> termTexts = analyzed.stream().map(Token::text).toList();
            return new PhraseQuery(field, termTexts);
        }

        private Query buildPhraseQuery(String field, String phraseText, int offset) {
            List<Token> analyzed = analyzer.analyze(phraseText);
            if (analyzed.isEmpty()) {
                throw new QueryParseException("Phrase contains no searchable terms: \"" + phraseText + "\"", offset);
            }
            List<String> termTexts = analyzed.stream().map(Token::text).toList();
            List<Integer> termPositions = analyzed.stream().map(Token::position).toList();
            return new PhraseQuery(field, termTexts, termPositions, 1.0);
        }
    }
}
