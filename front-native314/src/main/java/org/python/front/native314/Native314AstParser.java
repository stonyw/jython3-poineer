package org.python.front.native314;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
 *   <li>{@code func_type} mode is parsed here as {@code ast.parse} needs, but a type comment on a
 *       definition or assignment is not read into {@code type_comment}; only {@code # type: ignore}
 *       is collected. The grammar and token stream drop comments, and a source without them
 *       produces the same tree either way.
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

    /**
     * Whether the refusal landed on the end of the token stream, which is what makes an incomplete
     * prompt line answer {@code None} instead of an error.
     */
    private static boolean endsAtInput(ParseError error, String source) {
        if (error.endOfInput() != ParseError.EndOfInput.NONE) {
            return true;
        }
        if (error.msg().endsWith("was never closed")
                || error.msg().equals("unexpected EOF while parsing")) {
            return true;
        }
        // A block header with only blank or comment lines after it fails as an indentation error
        // at that header; one followed by real code reports a later line and is a true error.
        if (!"IndentationError".equals(error.typeName())
                || !error.msg().startsWith("expected an indented block")) {
            return false;
        }
        int at = error.msg().lastIndexOf(" on line ");
        if (at < 0) {
            return false;
        }
        int header;
        try {
            header = Integer.parseInt(error.msg().substring(at + 9).trim());
        } catch (NumberFormatException malformed) {
            return false;
        }
        String[] lines = source.split("\n", -1);
        if (header < 1 || header > lines.length) {
            return false;
        }
        for (int i = header; i < lines.length; i++) {
            String text = lines[i].strip();
            if (!text.isEmpty() && !text.startsWith("#")) {
                return false;
            }
        }
        return true;
    }

    /** {@code PyCF_OPTIMIZED_AST}'s own bit; see {@code compile.h}. */
    static final int OPTIMIZED_AST = 32768;

    /** {@code PyCF_ONLY_AST}; the request answers a tree rather than a code object. */
    static final int ONLY_AST = 1024;

    /** {@code PyCF_TYPE_COMMENTS}; the tokenizer keeps comments only for this request. */
    static final int TYPE_COMMENTS = 4096;

    /** {@code PyCF_ALLOW_INCOMPLETE_INPUT}; a refusal at end of input becomes a marker error. */
    static final int ALLOW_INCOMPLETE_INPUT = 0x4000;

    /**
     * {@code PyCF_DONT_IMPLY_DEDENT}; interactive input is not closed at end of input, so a final
     * compound statement without a trailing newline never completes.
     */
    static final int DONT_IMPLY_DEDENT = 0x200;

    /** {@code CO_FUTURE_BARRY_AS_BDFL} from {@code code.h}; {@code <>} becomes NotEq. */
    static final int CO_FUTURE_BARRY_AS_BDFL = 0x400000;

    static Ast parseTree(
            String source, String fileName, String mode, int flags, int optimize,
            int featureVersion) {
        return parseTree(source, fileName, mode, flags, optimize, featureVersion, false);
    }

    /**
     * The same, choosing CPython's file tokenizer for source the launcher read from a script.
     *
     * <p>Only {@code exec} mode reaches it; the file/string distinction exists only for modules.
     */
    static Ast parseTree(
            String source,
            String fileName,
            String mode,
            int flags,
            int optimize,
            int featureVersion,
            boolean fileInput) {
        boolean barryAsFlufl = (flags & CO_FUTURE_BARRY_AS_BDFL) != 0;
        Ast tree;
        try {
            tree = switch (mode) {
                case "eval" -> Parser.parseExpression(
                        source, fileName, featureVersion, barryAsFlufl);
                case "single" -> Parser.parseInteractive(
                        source, fileName, featureVersion, barryAsFlufl);
                case "func_type" -> Parser.parseFuncType(source, fileName, featureVersion);
                default -> Parser.parse(
                        source, fileName, featureVersion, barryAsFlufl, fileInput);
            };
        } catch (Peg.ReservedName reserved) {
            throw refused(
                    "ValueError",
                    "identifier field can't represent '" + reserved.name() + "' constant",
                    fileName);
        } catch (ParseError error) {
            if ((flags & ALLOW_INCOMPLETE_INPUT) != 0 && error.lineno() > 0
                    && endsAtInput(error, source)) {
                // `codeop` asks for this shape and answers None; the reference raises
                // `_IncompleteInputError`, a SyntaxError subclass that carries the same position.
                throw new ParseError(
                        "_IncompleteInputError", "incomplete input", error.lineno(),
                        error.offset(), error.endLineno(), -1, error.text(),
                        fileName);
            }
            throw error;
        }
        if ("single".equals(mode) && (flags & DONT_IMPLY_DEDENT) != 0
                && !source.endsWith("\n") && endsInCompoundStatement(tree)) {
            // The tokenizer would close the trailing block with a DEDENT it fabricates at end of
            // input; `PyCF_DONT_IMPLY_DEDENT` turns that off, so the statement stays unterminated.
            throw incompleteInteractive(
                    source, fileName, (flags & ALLOW_INCOMPLETE_INPUT) != 0);
        }
        if (featureVersion >= 0 && featureVersion < 6 && hasUnderscoredNumber(source)) {
            throw new ParseError("SyntaxError", "invalid decimal literal", 1, 1, 1, 1, null,
                    fileName);
        }
        if ((flags & TYPE_COMMENTS) != 0 && "exec".equals(mode)) {
            attachTypeComments(source, tree, fileName, featureVersion);
        }
        if ((flags & OPTIMIZED_AST) != 0
                || (flags & ONLY_AST) == 0) {
            // `ast.parse` folds only when an optimization level is asked for, but every compiling
            // entry point runs `_PyAST_Preprocess` before building the symbol table (`new_compiler`),
            // so a plain `compile()` already folds `__debug__`, docstrings and match literals.
            AstOptimizer.fold(tree, Math.max(optimize, 0), false);
        }
        if ((flags & TYPE_COMMENTS) != 0 && "exec".equals(mode)) {
            for (int i = 0; i < tree.fieldCount(); i++) {
                if ("type_ignores".equals(tree.fieldName(i))) {
                    tree.setFieldValue(i, typeIgnores(source));
                    break;
                }
            }
        }
        return tree;
    }

    /** Whether a {@code single} input parsed to exactly one compound statement. */
    private static boolean endsInCompoundStatement(Ast tree) {
        Object body = tree.field("body");
        if (!(body instanceof List<?> statements) || statements.size() != 1
                || !(statements.get(0) instanceof Ast node)) {
            return false;
        }
        return switch (node.kind()) {
            case "FunctionDef", "AsyncFunctionDef", "ClassDef", "If", "While", "For", "AsyncFor",
                 "Try", "TryStar", "With", "AsyncWith", "Match" -> true;
            default -> false;
        };
    }

    /**
     * The refusal an unterminated final compound statement produces.
     *
     * <p>With {@code PyCF_ALLOW_INCOMPLETE_INPUT} the reference raises {@code
     * _IncompleteInputError} at the cursor: the last physical line, one column past its final
     * character, without an end column. Without the flag it is a plain {@code invalid syntax} at
     * the start of that same line.
     */
    private static ParseError incompleteInteractive(
            String source, String fileName, boolean incompleteInput) {
        List<String> lines = List.of(source.split("\n", -1));
        int lineno = lines.size();
        String text = lines.get(lineno - 1);
        if (!incompleteInput) {
            return new ParseError("SyntaxError", "invalid syntax", lineno, 0, lineno, 0, text,
                    fileName);
        }
        int offset = text.codePointCount(0, text.length());
        return new ParseError(
                "_IncompleteInputError", "incomplete input", lineno, offset, lineno, -1, text,
                fileName);
    }

    /**
     * The {@code TypeIgnore} nodes a source carries, in line order.
     *
     * <p>The grammar's {@code Module} keeps a list of these even though nothing else reads the
     * comment; the reference collects them in the tokenizer, so this re-reads the comment tokens
     * after a successful parse. A match is {@code #}, optional whitespace, {@code type:}, optional
     * whitespace, {@code ignore}, and then either the end of the comment or a character that is
     * not a letter or digit; whatever follows is the tag verbatim.
     */
    private static List<Object> typeIgnores(String source) {
        List<Token> tokens;
        try {
            tokens = Tokenizer.tokenize(source);
        } catch (TokenizerException error) {
            return List.of();
        }
        List<Object> ignores = new ArrayList<>();
        for (Token token : tokens) {
            if (token.type() != Tokens.COMMENT) {
                continue;
            }
            String tag = typeIgnoreTag(token.string());
            if (tag != null) {
                ignores.add(Ast.node("TypeIgnore",
                        "lineno", token.startRow(), "tag", tag));
            }
        }
        return ignores;
    }

    private static String typeIgnoreTag(String comment) {
        int i = 1; // past '#'
        i = skipSpace(comment, i);
        if (!comment.startsWith("type:", i)) {
            return null;
        }
        i = skipSpace(comment, i + 5);
        if (!comment.startsWith("ignore", i)) {
            return null;
        }
        i += 6;
        if (i < comment.length()) {
            char next = comment.charAt(i);
            if ((next >= '0' && next <= '9') || (next >= 'a' && next <= 'z')
                    || (next >= 'A' && next <= 'Z')) {
                return null;
            }
        }
        return comment.substring(i);
    }

    // ================================================================ type comments

    /** Whether any numeric token carries an underscore, which needs Python 3.6. */
    private static boolean hasUnderscoredNumber(String source) {
        try {
            for (Token token : Tokenizer.tokenize(source)) {
                if (token.type() == Tokens.NUMBER && token.string().indexOf('_') >= 0) {
                    return true;
                }
            }
        } catch (TokenizerException ignored) {
            // The parse already succeeded, so a tokenizer refusal here is not the answer.
        }
        return false;
    }

    /**
     * Attaches {@code # type:} comments to the nodes the reference allows, when asked.
     *
     * <p>The tokenizer keeps comment tokens even though the parser skips them, so this re-reads them
     * after the parse and matches each by physical line: a function takes the comment after its
     * header (or the standalone comment on the next line), statement kinds take the one on their own
     * line, and each parameter takes the one on its line. A comment nothing claims is a misplaced
     * type comment, which is an error rather than a silent no-op.
     */
    private static void attachTypeComments(String source, Ast tree, String fileName,
                                           int featureVersion) {
        List<Token> tokens;
        try {
            tokens = Tokenizer.tokenize(source);
        } catch (TokenizerException error) {
            return;
        }
        Map<Integer, String> comments = new LinkedHashMap<>();
        for (Token token : tokens) {
            if (token.type() != Tokens.COMMENT) {
                continue;
            }
            String tag = typeCommentTag(token.string());
            if (tag != null) {
                comments.putIfAbsent(token.startRow(), tag);
            }
        }
        if (comments.isEmpty()) {
            return;
        }
        List<String> lines = List.of(source.split("\n", -1));
        Set<Integer> used = new HashSet<>();
        walkTypeComments(tree, comments, used, lines, fileName);
        for (Integer line : comments.keySet()) {
            if (!used.contains(line)) {
                String text = line <= lines.size() ? lines.get(line - 1) : null;
                throw new ParseError("SyntaxError", "invalid syntax", line, 0, line, 0, text,
                        fileName);
            }
        }
        if (featureVersion >= 0 && featureVersion < 8 && hasArgumentTypeComment(tree)) {
            throw new ParseError("SyntaxError",
                    "Type comments on function arguments are only supported in Python 3.8 "
                            + "and greater", 1, 0, 1, 0, null, fileName);
        }
    }

    private static void walkTypeComments(Ast node, Map<Integer, String> comments,
                                         Set<Integer> used, List<String> lines, String fileName) {
        switch (node.kind()) {
            case "FunctionDef", "AsyncFunctionDef" -> {
                int line = node.lineno();
                String inline = comments.get(line);
                boolean inlineOk = inline != null && !used.contains(line)
                        && headerEndsBeforeComment(lines, line);
                String following = comments.get(line + 1);
                boolean nextOk = following != null && !used.contains(line + 1)
                        && isCommentOnlyLine(lines, line + 1);
                if (inlineOk && nextOk) {
                    String text = line + 1 <= lines.size() ? lines.get(line) : null;
                    throw new ParseError("SyntaxError",
                            "Cannot have two type comments on def " + node.field("name"),
                            line + 1, 1, line + 1, 1, text, fileName);
                }
                if (inlineOk) {
                    node.set("type_comment", inline);
                    used.add(line);
                } else if (nextOk) {
                    node.set("type_comment", following);
                    used.add(line + 1);
                }
                attachArgumentTypeComments(node, comments, used);
            }
            case "For", "AsyncFor", "With", "AsyncWith", "Assign" -> {
                int line = node.lineno();
                String tag = comments.get(line);
                if (tag != null && !used.contains(line)) {
                    node.set("type_comment", tag);
                    used.add(line);
                }
            }
            default -> {
            }
        }
        for (int i = 0; i < node.fieldCount(); i++) {
            Object value = node.fieldValue(i);
            if (value instanceof Ast child) {
                walkTypeComments(child, comments, used, lines, fileName);
            } else if (value instanceof List<?> list) {
                for (Object element : list) {
                    if (element instanceof Ast child) {
                        walkTypeComments(child, comments, used, lines, fileName);
                    }
                }
            }
        }
    }

    private static void attachArgumentTypeComments(Ast functionNode, Map<Integer, String> comments,
                                                   Set<Integer> used) {
        if (!(functionNode.field("args") instanceof Ast arguments)) {
            return;
        }
        for (String field : List.of("posonlyargs", "args", "kwonlyargs")) {
            if (arguments.field(field) instanceof List<?> parameters) {
                for (Object value : parameters) {
                    attachArgumentTypeComment(value, comments, used);
                }
            }
        }
        attachArgumentTypeComment(arguments.field("vararg"), comments, used);
        attachArgumentTypeComment(arguments.field("kwarg"), comments, used);
    }

    private static void attachArgumentTypeComment(Object value, Map<Integer, String> comments,
                                                  Set<Integer> used) {
        if (!(value instanceof Ast argument) || !"arg".equals(argument.kind())) {
            return;
        }
        int line = argument.lineno();
        String tag = comments.get(line);
        if (tag != null && !used.contains(line)) {
            argument.set("type_comment", tag);
            used.add(line);
        }
    }

    private static boolean hasArgumentTypeComment(Ast node) {
        if ("arg".equals(node.kind()) && node.field("type_comment") != null) {
            return true;
        }
        for (int i = 0; i < node.fieldCount(); i++) {
            Object value = node.fieldValue(i);
            if (value instanceof Ast child && hasArgumentTypeComment(child)) {
                return true;
            }
            if (value instanceof List<?> list) {
                for (Object element : list) {
                    if (element instanceof Ast child && hasArgumentTypeComment(child)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** The tag of a regular {@code # type:} comment, or {@code null} for anything else. */
    private static String typeCommentTag(String comment) {
        int i = skipSpace(comment, 1);
        if (!comment.startsWith("type:", i)) {
            return null;
        }
        i = skipSpace(comment, i + 5);
        if (comment.startsWith("ignore", i)) {
            int next = i + 6;
            // A letter or digit makes it a malformed ignore, which the reference still reports as a
            // misplaced type comment rather than a TypeIgnore.
            if (next >= comment.length() || !Character.isLetterOrDigit(comment.charAt(next))) {
                return null;
            }
        }
        return comment.substring(i).strip();
    }

    private static boolean headerEndsBeforeComment(List<String> lines, int line) {
        String text = line <= lines.size() ? lines.get(line - 1) : "";
        int hash = text.indexOf('#');
        return hash >= 0 && text.substring(0, hash).indexOf(')') >= 0;
    }

    private static boolean isCommentOnlyLine(List<String> lines, int line) {
        if (line > lines.size()) {
            return false;
        }
        return lines.get(line - 1).strip().startsWith("#");
    }

    private static int skipSpace(String text, int from) {
        int i = from;
        while (i < text.length() && Character.isWhitespace(text.charAt(i))) {
            i++;
        }
        return i;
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
            text = SourceEncoding.decode(detection);
        } catch (TokenizerException error) {
            throw refuse(ParseError.fromTokenizer(error, null, fileName));
        }
        return parseAst(text, fileName, mode, flags, optimize, featureVersion);
    }

    private static void checkSupported(String mode, String fileName) {
        switch (mode) {
            case "exec", "eval", "single", "func_type" -> {
                // Parsed below.
            }
            default -> throw refused(
                    "ValueError",
                    "compile() mode must be 'exec', 'eval', 'single' or 'func_type'",
                    fileName);
        }
    }

    static SourceRefused refuse(ParseError error) {
        // An encoding refusal is reported at line 0 and leaves the end fields None; every other
        // refusal keeps the reference's -1, which its exception answers for an unnamed end.
        boolean encoding = error.lineno() == 0;
        // `_PyErr_RaiseSyntaxError` reads the line back from the file when the parser did not hold
        // it, which is why a compile-time refusal in a real script quotes its source and the same
        // refusal from `compile(..., '<string>')` has `text is None`.
        String text = error.text() != null
                ? error.text() : programText(error.filename(), error.lineno());
        return new SourceRefused(
                report(error),
                error.typeName(),
                error.msg(),
                error.filename(),
                error.lineno() < 0 ? SourceRefused.ABSENT : error.lineno(),
                error.offset(),
                text,
                encoding ? SourceRefused.ABSENT : error.endLineno(),
                encoding ? SourceRefused.ABSENT : error.endOffset());
    }

    /** {@code PyErr_ProgramTextObject}: the pointed-at line read back from a real file. */
    static String programText(String fileName, int lineno) {
        if (fileName == null || fileName.isEmpty() || lineno <= 0) {
            return null;
        }
        try {
            byte[] raw = java.nio.file.Files.readAllBytes(java.nio.file.Path.of(fileName));
            // `_PyErr_ProgramDecodedTextObject` re-detects the file's coding cookie and decodes the
            // line with `errors="replace"`; `detect` has already dropped a UTF-8 BOM for us.
            SourceEncoding.Detection detection = SourceEncoding.detect(raw);
            java.nio.charset.Charset charset = SourceEncoding.charsetFor(detection.encoding());
            if (charset == null) {
                return null;
            }
            String text = new String(detection.data(), charset);
            int start = 0;
            for (int line = 1; line < lineno; line++) {
                int end = text.indexOf('\n', start);
                if (end < 0) {
                    return null;
                }
                start = end + 1;
            }
            int end = text.indexOf('\n', start);
            String line = end < 0 ? text.substring(start) : text.substring(start, end);
            if (line.endsWith("\r")) {
                line = line.substring(0, line.length() - 1);
            }
            return line + "\n";
        } catch (java.io.IOException | RuntimeException error) {
            return null;
        }
    }

    /**
     * The same refusal with the source attached, so the traceback printer can offer a keyword spelling
     * for it. Callers that only have a tree or a single line pass the {@link #refuse(ParseError)} form.
     */
    static SourceRefused refuse(ParseError error, String source) {
        return refuse(error).withMetadataSource(source);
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
            // The reference prints the caret only when the 1-based column falls inside the line's
            // bytes: an end-of-input refusal one past the last character still shows it, but a
            // single-character line whose offset is one past its bytes does not.
            if (column - 1 < line.getBytes(java.nio.charset.StandardCharsets.UTF_8).length) {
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
        }
        sb.append(error.typeName()).append(": ").append(error.msg());
        return sb.toString();
    }
}
