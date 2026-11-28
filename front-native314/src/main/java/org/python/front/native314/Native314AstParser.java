package org.python.front.native314;

import org.python.core.AstParser;
import org.python.core.SourceRefused;

/**
 * The parser as the runtime's {@code ast} module sees it.
 *
 * <p>It answers the constructor text {@code runtime} evaluates against {@code _ast} and nothing else:
 * no code object, no cache, no symbol table. That is enough for {@code ast.parse} and for
 * {@code compile(..., flags=PyCF_ONLY_AST)}, and it is deliberately less than a
 * {@code SourceCompiler}, which this front end grows into in a later slice.
 *
 * <p>What it does not do is recorded rather than approximated:
 *
 * <ul>
 *   <li>{@code func_type} mode is refused with {@code ValueError}: the grammar has no {@code func_type}
 *       entry, and inventing one would accept a signature the interpreter's own compile does not
 *       accept either.
 *   <li>{@code PyCF_TYPE_COMMENTS} is ignored, as it was in slice 2: the tokenizer does not retain
 *       comments, so {@code type_comment} stays {@code None}. A source without a {@code # type:}
 *       comment produces the same tree either way.
 * </ul>
 *
 * <p>{@code _feature_version} and {@code optimize} are honoured: older requests refuse the syntax
 * they predate, and an optimized request folds {@code __debug__}, docstrings and match patterns the
 * way {@code ast.parse} observes.
 */
public final class Native314AstParser implements AstParser {

    /** The one instance; the parser is stateless. */
    public static final Native314AstParser INSTANCE = new Native314AstParser();

    private Native314AstParser() {}

    @Override
    public String parseAst(
            String source,
            String fileName,
            String mode,
            int flags,
            int optimize,
            int featureVersion) {
        checkSupported(mode, fileName);
        try {
            return parseTree(source, fileName, mode, flags, optimize, featureVersion)
                    .constructorText();
        } catch (ParseError error) {
            throw refuse(error);
        }
    }

    /**
     * Parses {@code source} in the compile mode CPython answers with the same root kind.
     *
     * <p>{@code single} goes through the interactive grammar, so "multiple statements found while
     * compiling a single statement" and the expression echo are the interactive parser's own.
     * {@code PyCF_OPTIMIZED_AST} (which {@code ast.parse} adds when {@code optimize > 0}) runs the
     * preprocessor; without it the tree is left exactly as parsed.
     */
    static Ast parseTree(String source, String fileName, String mode) {
        return parseTree(source, fileName, mode, 0, 0, -1);
    }

    /** {@code PyCF_OPTIMIZED_AST}'s own bit; see {@code compile.h}. */
    static final int OPTIMIZED_AST = 32768;

    static Ast parseTree(
            String source, String fileName, String mode, int flags, int optimize,
            int featureVersion) {
        Ast tree;
        try {
            tree = switch (mode) {
                case "eval" -> Parser.parseExpression(source, fileName, featureVersion);
                case "single" -> Parser.parseInteractive(source, fileName, featureVersion);
                default -> Parser.parse(source, fileName, featureVersion);
            };
        } catch (Peg.ReservedName reserved) {
            throw refused(
                    "ValueError",
                    "identifier field can't represent '" + reserved.name() + "' constant",
                    fileName);
        }
        if ((flags & OPTIMIZED_AST) != 0) {
            AstOptimizer.fold(tree, Math.max(optimize, 0), false);
        }
        return tree;
    }

    @Override
    public String parseAstBytes(
            byte[] source,
            String fileName,
            String mode,
            int flags,
            int optimize,
            int featureVersion) {
        checkSupported(mode, fileName);
        String text;
        try {
            SourceEncoding.Detection detection = SourceEncoding.detect(source);
            text = SourceEncoding.decode(detection.data(), detection.encoding());
        } catch (TokenizerException error) {
            throw refuse(ParseError.fromTokenizer(error, null, fileName));
        }
        return parseAst(text, fileName, mode, flags, optimize, featureVersion);
    }

    private static void checkSupported(String mode, String fileName) {
        switch (mode) {
            case "exec", "eval", "single" -> {
                // Parsed below.
            }
            case "func_type" -> throw refused(
                    "ValueError",
                    "compile() mode 'func_type' is not supported by the native parser",
                    fileName);
            default -> throw refused(
                    "ValueError",
                    "compile() mode must be 'exec', 'eval', 'single' or 'func_type'",
                    fileName);
        }
    }

    static SourceRefused refuse(ParseError error) {
        return new SourceRefused(
                report(error),
                error.typeName(),
                error.msg(),
                error.filename(),
                error.lineno(),
                error.offset(),
                error.text(),
                error.endLineno(),
                error.endOffset());
    }

    private static SourceRefused refused(String type, String message, String fileName) {
        return new SourceRefused(type + ": " + message, type, message, fileName,
                SourceRefused.ABSENT, SourceRefused.ABSENT, null,
                SourceRefused.ABSENT, SourceRefused.ABSENT);
    }

    /**
     * The report CPython would print, close enough to read at top level.
     *
     * <p>Exact caret placement is the launcher's milestone (slice 7); this writes the file, the line,
     * a caret under the reported span and the exception's own line.
     */
    private static String report(ParseError error) {
        StringBuilder sb = new StringBuilder();
        String name = error.filename() == null ? Parser.DEFAULT_FILENAME : error.filename();
        sb.append("  File \"").append(name).append('"');
        if (error.lineno() > 0) {
            sb.append(", line ").append(error.lineno());
        }
        sb.append('\n');
        String text = error.text();
        if (text != null) {
            String line = text.stripTrailing();
            sb.append("    ").append(line).append('\n');
            int column = Math.max(error.offset(), 1);
            int width = error.endLineno() == error.lineno() && error.endOffset() > error.offset()
                    ? error.endOffset() - error.offset()
                    : 1;
            sb.append("    ");
            for (int i = 1; i < column; i++) {
                sb.append(' ');
            }
            sb.append('^');
            for (int i = 1; i < width; i++) {
                sb.append('~');
            }
            sb.append('\n');
        }
        sb.append(error.typeName()).append(": ").append(error.msg());
        return sb.toString();
    }
}
