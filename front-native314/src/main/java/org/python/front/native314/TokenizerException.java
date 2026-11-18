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

    private final Kind kind;
    private final int row;
    private final int offset;
    private final String text;
    private final List<Token> tokens;

    public TokenizerException(Kind kind, String message, int row, int offset, String text,
                              List<Token> tokens) {
        super(message);
        this.kind = kind;
        this.row = row;
        this.offset = offset;
        this.text = text;
        this.tokens = List.copyOf(tokens);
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
