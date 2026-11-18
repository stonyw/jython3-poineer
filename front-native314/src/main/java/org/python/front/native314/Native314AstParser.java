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
 *   <li>{@code single} and {@code func_type} modes are refused with {@code ValueError}; neither has a
 *       grammar entry here yet, and a plausible-looking tree for {@code single} would hide the
 *       "multiple statements found" diagnostic the interactive parser raises.
 *   <li>{@code _feature_version} is refused: the grammar is 3.14's, so accepting a request for an
 *       older version would silently admit syntax that version rejects.
 *   <li>{@code PyCF_TYPE_COMMENTS} is ignored, as it was in slice 2: the tokenizer does not retain
 *       comments, so {@code type_comment} stays {@code None}. A source without a {@code # type:}
 *       comment produces the same tree either way.
 *   <li>{@code optimize > 0} is ignored: {@code __debug__} is not folded until the compiler slice
 *       owns that switch.
 * </ul>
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
        checkSupported(mode, fileName, featureVersion);
        try {
            Ast tree = mode.equals("eval")
                    ? Parser.parseExpression(source, fileName)
                    : Parser.parse(source, fileName);
            return tree.constructorText();
        } catch (ParseError error) {
            throw refuse(error);
        }
    }

    @Override
    public String parseAstBytes(
            byte[] source,
            String fileName,
            String mode,
            int flags,
            int optimize,
            int featureVersion) {
        checkSupported(mode, fileName, featureVersion);
        String text;
        try {
            SourceEncoding.Detection detection = SourceEncoding.detect(source);
            text = SourceEncoding.decode(detection.data(), detection.encoding());
        } catch (TokenizerException error) {
            throw refuse(ParseError.fromTokenizer(error, null, fileName));
        }
        return parseAst(text, fileName, mode, flags, optimize, featureVersion);
    }

    private static void checkSupported(String mode, String fileName, int featureVersion) {
        switch (mode) {
            case "exec", "eval" -> {
                // Parsed below.
            }
            case "single", "func_type" -> throw refused(
                    "ValueError",
                    "compile() mode '" + mode + "' is not supported by the native parser yet",
                    fileName);
            default -> throw refused(
                    "ValueError",
                    "compile() mode must be 'exec', 'eval', 'single' or 'func_type'",
                    fileName);
        }
        if (featureVersion != -1) {
            throw refused(
                    "ValueError",
                    "_feature_version is not supported by the native parser yet",
                    fileName);
        }
    }

    private static SourceRefused refuse(ParseError error) {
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
