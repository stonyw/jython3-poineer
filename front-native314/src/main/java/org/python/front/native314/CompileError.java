package org.python.front.native314;

/**
 * A construct the native code generator does not compile yet.
 *
 * <p>This is not a {@link ParseError} and deliberately does not pretend to be a {@code SyntaxError}:
 * the source parsed, and only code generation refused it. The message names the node kind and the
 * slice that owns it, and the position is the node's own so a report can point at it.
 */
public final class CompileError extends RuntimeException {

    private final String typeName = "CompileError";
    private final String fileName;
    private final int lineno;
    private final int offset;
    private final int endLineno;
    private final int endOffset;

    public CompileError(String message) {
        this(message, null, -1, -1, -1, -1);
    }

    public CompileError(String message, Ast node, String fileName) {
        this(
                message,
                fileName,
                node == null ? -1 : node.lineno(),
                node == null ? -1 : node.colOffset(),
                node == null ? -1 : node.endLineno(),
                node == null ? -1 : node.endColOffset());
    }

    private CompileError(
            String message,
            String fileName,
            int lineno,
            int offset,
            int endLineno,
            int endOffset) {
        super(message);
        this.fileName = fileName;
        this.lineno = lineno;
        this.offset = offset;
        this.endLineno = endLineno;
        this.endOffset = endOffset;
    }

    /** The name a report uses, {@code CompileError}, rather than an exception CPython would raise. */
    public String typeName() {
        return typeName;
    }

    public String fileName() {
        return fileName;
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
}
