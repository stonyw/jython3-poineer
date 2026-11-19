package org.python.front.native314;

import java.util.List;

/**
 * A parse failure shaped like CPython's {@code SyntaxError} family.
 *
 * <p>{@code offset} and {@code endOffset} are 1-based <em>character</em> columns, which is what
 * {@code SyntaxError} reports; AST positions use UTF-8 byte columns instead.
 */
public final class ParseError extends RuntimeException {

    private final String typeName;
    private final String msg;
    private final int lineno;
    private final int offset;
    private final int endLineno;
    private final int endOffset;
    private final String text;
    private final String filename;

    public ParseError(String typeName, String msg, int lineno, int offset, int endLineno,
                      int endOffset, String text, String filename) {
        super(msg);
        this.typeName = typeName;
        this.msg = msg;
        this.lineno = lineno;
        this.offset = offset;
        this.endLineno = endLineno;
        this.endOffset = endOffset;
        this.text = text;
        this.filename = filename;
    }

    public String typeName() {
        return typeName;
    }

    public String msg() {
        return msg;
    }

    public int lineno() {
        return lineno;
    }

    public int offset() {
        return offset;
    }

    public int endLineno() {
        return endLineno;
    }

    public int endOffset() {
        return endOffset;
    }

    public String text() {
        return text;
    }

    public String filename() {
        return filename;
    }

    /**
     * Maps a tokenizer failure to the shape {@code compile()} shows. The tokenizer computes that
     * shape itself, because the two surfaces ({@code tokenize} and the parser) disagree on the
     * message, end position and source line; see {@link TokenizerException.ParseShape}.
     */
    static ParseError fromTokenizer(TokenizerException e, String source) {
        return fromTokenizer(e, source, "<unknown>");
    }

    static ParseError fromTokenizer(TokenizerException e, String source, String filename) {
        TokenizerException.ParseShape shape = e.parseShape();
        String text = shape.text();
        if (text == null && source != null) {
            text = lineText(source, shape.lineno());
        }
        return new ParseError(shape.typeName(), shape.message(), shape.lineno(), shape.offset(),
                shape.endLineno(), shape.endOffset(), text, filename);
    }

    /** Physical line {@code lineno} (1-based) with a trailing newline, or {@code null}. */
    static String lineText(String source, int lineno) {
        if (lineno <= 0) {
            return null;
        }
        List<String> lines = List.of(source.split("\n", -1));
        if (lineno > lines.size()) {
            return null;
        }
        return lines.get(lineno - 1) + "\n";
    }
}
