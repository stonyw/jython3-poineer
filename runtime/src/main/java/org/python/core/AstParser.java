package org.python.core;

/**
 * What {@code ast.parse} asks for when a compiler is installed but the parser is a separate thing.
 *
 * <p>{@link SourceCompiler} carries the whole front end: parsing, the symbol table, code objects and
 * {@code .pyc} bytes. A front end that has only the parser can still answer {@code ast.parse} and
 * {@code compile(..., flags=PyCF_ONLY_AST)}, because both want a tree and neither wants code. This
 * interface is that narrower hand-in, so the parser can be installed before any code object exists.
 *
 * <p>The answer is the same constructor text {@link SourceCompiler#parseAst} answers — the runtime
 * evaluates it against the {@code _ast} classes it owns — and a refusal is the same
 * {@link SourceRefused} the compiler raises. Nothing here knows how a tree was parsed.
 *
 * <p>Transitional: once the native front end implements {@link SourceCompiler} (M5.1 slice 5), a
 * build can hand in a single compiler and this hook stops being the only way to reach a tree. It
 * stays until then so the AST seam can be exercised without a code generator.
 */
public interface AstParser {

    /**
     * Parse {@code source} and answer the tree as constructor text.
     *
     * @param mode {@code exec}, {@code eval}, {@code single} or {@code func_type}, as {@code
     *     ast.parse} passes it
     * @param flags the caller's {@code PyCF_*} bits, including the {@code PyCF_ONLY_AST} the runtime
     *     adds; only {@code PyCF_TYPE_COMMENTS} and {@code PyCF_ALLOW_INCOMPLETE_INPUT} change what
     *     a parser keeps
     * @param optimize {@code 0}..{@code 2}, with {@code __debug__} already folded out when above
     *     zero, as {@code ast.parse(optimize=...)} asks for
     * @param featureVersion {@code _feature_version}, or {@code -1} for the running version
     */
    String parseAst(
            String source,
            String fileName,
            String mode,
            int flags,
            int optimize,
            int featureVersion);

    /** Parse bytes as {@link #parseAst} parses text, leaving the encoding declaration to the decoder. */
    String parseAstBytes(
            byte[] source,
            String fileName,
            String mode,
            int flags,
            int optimize,
            int featureVersion);
}
