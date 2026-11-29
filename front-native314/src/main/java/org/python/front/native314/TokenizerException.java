package org.python.front.native314;

import java.util.List;

/**
 * The tokenizer-level failure that CPython's {@code tokenize} module surfaces to callers.
 *
 * <p>{@code tokenize} wraps plain {@code SyntaxError} in {@code TokenError} and re-raises
 * {@code IndentationError}/{@code TabError} unchanged; this type keeps that distinction plus the
 * location fields needed for differential comparison. {@link #tokens()} holds everything produced
 * before the failure, i.e. the same prefix the reference iterator yielded.
 */
public final class TokenizerException extends RuntimeException {

    public enum Kind {
        /** Python {@code TokenError}; carries {@code (row, offset)}. */
        TOKEN_ERROR("TokenError"),
        /** Python {@code IndentationError}; carries {@code row}, {@code offset} and {@code text}. */
        INDENTATION_ERROR("IndentationError"),
        /** Python {@code TabError}; carries {@code row}, {@code offset} and {@code text}. */
        TAB_ERROR("TabError"),
        /** Plain {@code SyntaxError} outside tokenization, e.g. a bad encoding declaration. */
        SYNTAX_ERROR("SyntaxError");

        private final String pythonName;

        Kind(String pythonName) {
            this.pythonName = pythonName;
        }

        public String pythonName() {
            return pythonName;
        }
    }

    /**
     * The fields {@code compile()}/{@code ast.parse} report for this failure.
     *
     * <p>The tokenizer reports through two different surfaces: {@code tokenize} keeps a
     * {@code TokenError} with a rewritten message and only {@code (row, offset)}, while the parser
     * raises the original {@code SyntaxError} family with the end position and the source line.
     * Both are computed at the failure site, where the tokenizer state that distinguishes them is
     * still available.
     */
    public record ParseShape(String typeName, String message, int lineno, int offset,
                             int endLineno, int endOffset, String text) {
    }

    private final Kind kind;
    private final int row;
    private final int offset;
    private final String text;
    private final List<Token> tokens;
    private final ParseShape parseShape;
    private final boolean atEndOfInput;

    public TokenizerException(Kind kind, String message, int row, int offset, String text,
                              List<Token> tokens) {
        this(kind, message, row, offset, text, tokens,
                defaultShape(kind, message, row, offset, text), false);
    }

    public TokenizerException(Kind kind, String message, int row, int offset, String text,
                              List<Token> tokens, ParseShape parseShape) {
        this(kind, message, row, offset, text, tokens, parseShape, false);
    }

    private TokenizerException(Kind kind, String message, int row, int offset, String text,
                              List<Token> tokens, ParseShape parseShape, boolean atEndOfInput) {
        super(message);
        this.kind = kind;
        this.row = row;
        this.offset = offset;
        this.text = text;
        this.tokens = List.copyOf(tokens);
        this.parseShape = parseShape;
        this.atEndOfInput = atEndOfInput;
    }

    /**
     * The same failure, marked as having been reached only because the input ended.
     *
     * <p>An unterminated string is a hard error when a newline ends it but a sign of incomplete
     * input when the buffer runs out, so the two cases must stay distinguishable.
     */
    public TokenizerException atEndOfInput() {
        return new TokenizerException(kind, getMessage(), row, offset, text, tokens, parseShape,
                true);
    }

    /** Whether the failure was reached at end of input rather than at a concrete character. */
    public boolean endsAtInput() {
        return atEndOfInput;
    }

    /**
     * The shape the parser used before slice 7a: tab errors start at column 1 with an empty end,
     * indentation errors carry the buffer line, token errors surface as {@code SyntaxError}.
     */
    private static ParseShape defaultShape(Kind kind, String message, int row, int offset,
                                          String text) {
        String type = kind.pythonName();
        int parseOffset = offset;
        int endOffset = -1;
        String parseText = text == null ? null : text + "\n";
        if (kind == Kind.TAB_ERROR) {
            type = "TabError";
            parseOffset = 1;
            endOffset = 0;
        } else if (kind == Kind.TOKEN_ERROR) {
            type = "SyntaxError";
            parseText = null;
        }
        return new ParseShape(type, message, row, parseOffset, row, endOffset, parseText);
    }

    /** The shape {@code compile()} reports, computed by the tokenizer at the failure site. */
    public ParseShape parseShape() {
        return parseShape;
    }

    public Kind kind() {
        return kind;
    }

    /** Python-visible exception class name. */
    public String typeName() {
        return kind.pythonName();
    }

    /** 1-based line, or -1 when CPython reports no location. */
    public int row() {
        return row;
    }

    /** 1-based character offset, or -1 when CPython reports no location. */
    public int offset() {
        return offset;
    }

    /** The offending line text, or {@code null} when CPython reports no location. */
    public String text() {
        return text;
    }

    /** Tokens emitted before the failure. */
    public List<Token> tokens() {
        return tokens;
    }
}
