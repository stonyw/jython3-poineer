package org.python.front.native314;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * PEG runtime shared by the grammar rules.
 *
 * <p>Semantics follow {@code Parser/pegen.c}: ordered choice, full backtracking to the entry
 * position of a rule on failure, and packrat memoization keyed by (rule, token index). Rules
 * return a value and may throw {@link Fail} to signal a mismatch; {@link #rule} resets the cursor.
 *
 * <p>{@code python.gram}'s left-recursive rules ({@code sum}, {@code term}, {@code primary},
 * {@code t_primary}, ...) are realized as loops, which is what CPython's pegen generator emits.
 * The memo entry also guards against re-entering a rule at the same position (direct left
 * recursion): re-entry fails instead of recursing forever. Indirect left recursion is not
 * supported, and {@code python.gram} contains none.
 *
 * <p>Token columns are converted to UTF-8 byte offsets here because the AST reports byte
 * columns while the tokenizer reports code-point columns.
 */
public abstract class Peg {

    /** Backtracking signal; never carries a stack trace. */
    protected static final class Fail extends RuntimeException {
        static final Fail INSTANCE = new Fail();

        private Fail() {
            super(null, null, false, false);
        }
    }

    private static final class Memo {
        final int end;
        final Object value;

        Memo(int end, Object value) {
            this.end = end;
            this.value = value;
        }
    }

    private record Key(int rule, int pos) {
    }

    /** Hard keywords get a distinct pseudo token type, as {@code initialize_token} does. */
    private static final Map<String, Integer> HARD_KEYWORDS = keywordTable();

    private static final int KEYWORD_BASE = 300;

    private static Map<String, Integer> keywordTable() {
        String[] words = {
                "False", "None", "True", "and", "as", "assert", "async", "await", "break", "class",
                "continue", "def", "del", "elif", "else", "except", "finally", "for", "from", "global",
                "if", "import", "in", "is", "lambda", "nonlocal", "not", "or", "pass", "raise",
                "return", "try", "while", "with", "yield",
        };
        Map<String, Integer> table = new HashMap<>();
        for (int i = 0; i < words.length; i++) {
            table.put(words[i], KEYWORD_BASE + i);
        }
        return table;
    }

    protected final Token[] toks;
    protected final int[] keywordId;
    protected final int[] startByteCol;
    protected final int[] endByteCol;
    /** Filtered token text per row, used for UTF-8 conversion and error text. */
    protected final String source;
    /** Original source split on {@code \n}; column values are code point offsets. */
    private final String[] sourceLines;
    /** Name reported in syntax errors; {@code <unknown>} is {@code ast.parse}'s default. */
    protected String filename = "<unknown>";

    /** Whether a leading {@code from __future__ import barry_as_FLUFL} governs the comparisons. */
    protected boolean barryAsFlufl;
    protected int pos;
    private final Map<Key, Memo> memo = new HashMap<>();
    private final java.util.Set<Key> inProgress = new java.util.HashSet<>();
    /** Per physical line, the UTF-8 byte offset of each code point prefix (see {@link #byteCol}). */
    private final Map<String, int[]> lineBytePrefix = new java.util.IdentityHashMap<>();

    protected Peg(String source, List<Token> tokens) {
        this.source = source;
        List<Token> filtered = new ArrayList<>();
        for (Token token : tokens) {
            int type = token.type();
            if (type == Tokens.ENCODING || type == Tokens.COMMENT || type == Tokens.NL) {
                continue;
            }
            filtered.add(token);
        }
        this.toks = filtered.toArray(new Token[0]);
        this.sourceLines = source.split("\n", -1);
        this.keywordId = new int[toks.length];
        this.startByteCol = new int[toks.length];
        this.endByteCol = new int[toks.length];
        for (int i = 0; i < toks.length; i++) {
            Token token = toks[i];
            keywordId[i] = token.type() == Tokens.NAME
                    ? HARD_KEYWORDS.getOrDefault(token.string(), -1) : -1;
            startByteCol[i] = byteCol(token, token.startRow(), token.startCol());
            endByteCol[i] = byteCol(token, token.endRow(), token.endCol());
        }
    }

    /** UTF-8 byte length of the first {@code col} code points of the requested physical line. */
    private int byteCol(Token token, int row, int col) {
        String line = token.line();
        if (line == null || line.isEmpty() || col <= 0) {
            return 0;
        }
        int currentRow = token.startRow();
        if (row == currentRow) {
            // Columns inside one physical line are the common case: one prefix table per line
            // keeps the conversion linear in the source size instead of quadratic in its tokens.
            int[] prefix = codePointBytePrefix(line);
            return prefix[Math.min(col, prefix.length - 1)];
        }
        int offset = 0;
        if (row > currentRow) {
            for (int i = 0; i < line.length() && currentRow < row; i++) {
                if (line.charAt(i) == '\n') {
                    currentRow++;
                    offset = i + 1;
                }
            }
            if (currentRow != row) {
                return 0;
            }
        }
        int bytes = 0;
        int index = offset;
        int remaining = col;
        while (index < line.length() && remaining > 0) {
            int cp = line.codePointAt(index);
            if (cp == '\n') {
                break;
            }
            bytes += utf8Length(cp);
            index += Character.charCount(cp);
            remaining--;
        }
        return bytes;
    }

    /**
     * UTF-8 byte length of the first {@code i} code points, for every {@code i} of {@code line}.
     *
     * <p>The table is keyed by the shared line string the tokenizer hands to every token on that
     * line, so a long line costs one pass rather than one pass per token.
     */
    private int[] codePointBytePrefix(String line) {
        int[] prefix = lineBytePrefix.get(line);
        if (prefix == null) {
            prefix = new int[line.length() + 1];
            int cp = 0;
            for (int i = 0; i < line.length(); ) {
                int ch = line.codePointAt(i);
                prefix[cp + 1] = prefix[cp] + utf8Length(ch);
                cp++;
                i += Character.charCount(ch);
            }
            // Trailing entries repeat the last value so callers can clamp by code point count.
            java.util.Arrays.fill(prefix, cp + 1, prefix.length, prefix[cp]);
            lineBytePrefix.put(line, prefix);
        }
        return prefix;
    }

    private static int utf8Length(int cp) {
        if (cp < 0x80) {
            return 1;
        }
        if (cp < 0x800) {
            return 2;
        }
        if (cp < 0x10000) {
            return 3;
        }
        return 4;
    }

    /**
     * The code point column that a UTF-8 byte column on {@code row} refers to.
     *
     * <p>AST positions are byte offsets while {@code SyntaxError} offsets count characters, and
     * CPython converts between them with {@code _PyPegen_byte_offset_to_character_offset}.
     */
    protected int charCol(int row, int byteCol) {
        if (row < 1 || row > sourceLines.length || byteCol <= 0) {
            return 0;
        }
        String line = sourceLines[row - 1];
        int bytes = 0;
        int index = 0;
        int chars = 0;
        while (index < line.length() && bytes < byteCol) {
            bytes += utf8Length(line.codePointAt(index));
            index += Character.charCount(line.codePointAt(index));
            chars++;
        }
        return chars;
    }

    // ------------------------------------------------------------- errors

    /** Builds a refusal located at an AST node, converting its byte columns to character columns. */
    protected ParseError errorAt(Ast node, String typeName, String message) {
        int row = node.lineno();
        int endRow = node.endLineno();
        return new ParseError(typeName, message, row,
                charCol(row, node.colOffset()) + 1, endRow, charCol(endRow, node.endColOffset()),
                ParseError.lineText(source, row), filename);
    }

    /**
     * Builds a refusal located at {@code token}, with 1-based character columns and a closing
     * position. Mirrors {@code RAISE_SYNTAX_ERROR}.
     */
    protected ParseError error(String typeName, String message, Token token) {
        return new ParseError(typeName, message, token.startRow(), token.startCol() + 1,
                token.endRow(), token.endCol() + 1,
                ParseError.lineText(source, token.startRow()), filename);
    }

    /**
     * Builds a refusal spanning {@code first}'s start to {@code last}'s end, both 1-based as
     * CPython reports them.
     *
     * <p>The grammar rules that answer after consuming a whole construct — an {@code except} clause
     * that may not take {@code as} — report the construct, not the token that ended it.
     */
    protected ParseError errorSpan(String typeName, String message, Token first, Token last) {
        return new ParseError(typeName, message, first.startRow(), first.startCol() + 1,
                last.endRow(), last.endCol() + 1,
                ParseError.lineText(source, first.startRow()), filename);
    }

    /**
     * Builds a refusal whose end position CPython leaves unset ({@code end_offset == -1}), which is
     * what an indentation error or a missing handler reports.
     */
    protected ParseError errorWithoutEnd(String typeName, String message, Token token) {
        return new ParseError(typeName, message, token.startRow(), token.startCol() + 1,
                token.startRow(), -1, ParseError.lineText(source, token.startRow()), filename);
    }

    /**
     * Builds a refusal spanning {@code first}'s start through a byte column, which is
     * {@code RAISE_SYNTAX_ERROR_KNOWN_RANGE} when the right side is a node or token end.
     */
    protected ParseError errorRange(String typeName, String message, Ast first,
                                    int endRow, int endColByte) {
        int row = first.lineno();
        return new ParseError(typeName, message, row, charCol(row, first.colOffset()) + 1,
                endRow, charCol(endRow, endColByte) + 1,
                ParseError.lineText(source, row), filename);
    }

    /**
     * Builds a refusal at end of input, which is where CPython's ENDMARKER sits: the close of the
     * last line, with an unset end column. One trailing newline does not open a new line.
     */
    protected ParseError errorAtEnd(String typeName, String message) {
        int index = sourceLines.length - 1;
        if (index > 0 && source.endsWith("\n") && sourceLines[index].isEmpty()) {
            index--;
        }
        String line = sourceLines[index];
        int col = line.codePointCount(0, line.length());
        return new ParseError(typeName, message, index + 1, col + 1, index + 1, -1,
                ParseError.lineText(source, index + 1), filename);
    }

    // ------------------------------------------------------------- cursor

    /** Highest token index examined so far; CPython reports generic errors at this token. */
    protected int furthest;

    /** The tokenizer failure behind a truncated stream, or {@code null} when it completed. */
    TokenizerException lexicalFailure;

    private static boolean isOpener(String text) {
        return text.equals("(") || text.equals("[") || text.equals("{");
    }

    private static boolean isCloser(String text) {
        return text.equals(")") || text.equals("]") || text.equals("}");
    }

    /** Cached {@link #bracketMismatchIndex()}; {@code -2} means "not computed yet". */
    private int bracketMismatchIndex = -2;

    private int bracketMismatchIndex() {
        if (bracketMismatchIndex != -2) {
            return bracketMismatchIndex;
        }
        bracketMismatchIndex = -1;
        char[] openers = new char[toks.length + 1];
        int depth = 0;
        for (int i = 0; i < toks.length; i++) {
            Token token = toks[i];
            if (token.type() != Tokens.OP) {
                continue;
            }
            String text = token.string();
            if (isOpener(text)) {
                openers[depth++] = text.charAt(0);
            } else if (isCloser(text)) {
                if (depth == 0) {
                    bracketMismatchIndex = i;
                    return i;
                }
                char opening = openers[--depth];
                if (!matches(opening, text)) {
                    bracketMismatchIndex = i;
                    return i;
                }
            }
        }
        return -1;
    }

    private static boolean matches(char opening, String closer) {
        return (opening == '(' && closer.equals(")"))
                || (opening == '[' && closer.equals("]"))
                || (opening == '{' && closer.equals("}"));
    }

    /** First token at which the reference's lazy tokenizer would raise, or one past the stream. */
    private int lexicalFailureLimit() {
        int mismatch = bracketMismatchIndex();
        if (mismatch >= 0) {
            return mismatch;
        }
        return lexicalFailure != null ? toks.length : Integer.MAX_VALUE;
    }

    /**
     * Whether the parser has read far enough that the reference tokenizer would have raised.
     *
     * <p>Several f-string diagnostics in {@code invalid_fstring_replacement_field} are guarded by
     * {@code PyErr_Occurred()}: they only answer when tokenizing the next token did not fail. The
     * prefix here is tokenized eagerly, so the furthest token read stands in for that reach.
     */
    protected boolean lexicalFailureReached() {
        return furthest >= lexicalFailureLimit();
    }

    /** Whether the prefix ended because the reference refused further f-string nesting. */
    protected boolean nestedFStringRefusal() {
        String message = lexicalFailure == null ? null : lexicalFailure.getMessage();
        return message != null && message.startsWith("too many nested f-strings");
    }

    /** Optional "forgot a comma" refusal for two adjacent expressions; see {@code Parser}. */
    protected ParseError fieldDelimiterHint() {
        return null;
    }

    /**
     * The reference tokenizer's bracket refusal at {@code index}, when that is where the parse
     * stopped. Compile mode reports a mismatch the extra-token stream itself keeps silent, which
     * is why it cannot be raised while tokenizing.
     */
    private ParseError bracketMismatchHint(int index) {
        int mismatch = bracketMismatchIndex();
        if (mismatch < 0 || mismatch > index) {
            return null;
        }
        char[] openers = new char[mismatch + 1];
        int[] lines = new int[mismatch + 1];
        int depth = 0;
        for (int i = 0; i <= mismatch; i++) {
            Token token = toks[i];
            if (token.type() != Tokens.OP) {
                continue;
            }
            String text = token.string();
            if (isOpener(text)) {
                openers[depth] = text.charAt(0);
                lines[depth] = token.startRow();
                depth++;
            } else if (isCloser(text)) {
                if (depth == 0) {
                    return error("SyntaxError", "unmatched '" + text + "'", token);
                }
                char opening = openers[--depth];
                if (!matches(opening, text)) {
                    int line = lines[depth];
                    String message = line == token.startRow()
                            ? "closing parenthesis '" + text + "' does not match opening parenthesis '"
                                    + opening + "'"
                            : "closing parenthesis '" + text + "' does not match opening parenthesis '"
                                    + opening + "' on line " + line;
                    return error("SyntaxError", message, token);
                }
            }
        }
        return null;
    }

    /** The bracket refusal for the token the parser stopped at, or {@code null}. */
    protected ParseError bracketMismatchHint() {
        return bracketMismatchHint(furthest);
    }

    /**
     * The refusal a literal's escaping earns, when the token the parser stopped at would not decode.
     *
     * <p>The grammar cannot carry this through an alternative: the reference decodes while the token
     * is made, so the wording comes from the codec rather than from the grammar. Recording it
     * beside the farthest token keeps it available for {@code Parser.syntaxError}, which prefers it
     * over the generic refusal when both land on the same token.
     */
    private ParseError decodeFailure;
    private int decodeFailureIndex = -1;

    protected void recordDecode(Literal.Decode failure, Token token, int index) {
        if (decodeFailure != null) {
            return;
        }
        String message;
        switch (failure.kind) {
            case UNICODE:
                message = "(unicode error) 'unicodeescape' codec can't decode bytes in position "
                        + failure.start + "-" + failure.end + ": " + failure.detail;
                break;
            case VALUE:
                message = "(value error) " + failure.detail + " at position " + failure.start;
                break;
            default:
                message = failure.detail;
                break;
        }
        decodeFailure = error("SyntaxError", message, token);
        decodeFailureIndex = index;
    }

    /** The literal refusal recorded for {@code index}, or {@code null} when there is none there. */
    protected ParseError decodeFailureAt(int index) {
        return decodeFailureIndex == index ? decodeFailure : null;
    }

    private int touch(int index) {
        int clamped = Math.min(index, toks.length - 1);
        if (clamped > furthest) {
            furthest = clamped;
        }
        return clamped;
    }

    protected Token tok() {
        return toks[touch(Math.min(pos, toks.length - 1))];
    }

    protected Token tok(int offset) {
        return toks[touch(Math.min(pos + offset, toks.length - 1))];
    }

    /** Token by absolute index, unlike {@link #tok(int)} which treats the argument as an offset. */
    protected Token tokenAt(int index) {
        return toks[touch(clamp(index))];
    }

    protected int type() {
        if (pos >= toks.length) {
            // The tokenizer refused and supplied only a prefix (no ENDMARKER); report the end
            // rather than re-reading the last token forever.
            return Tokens.ENDMARKER;
        }
        int index = touch(pos);
        int id = keywordId[index];
        return id >= 0 ? id : toks[index].type();
    }

    protected int type(int offset) {
        int index = pos + offset;
        if (index >= toks.length) {
            return Tokens.ENDMARKER;
        }
        touch(index);
        int id = keywordId[index];
        return id >= 0 ? id : toks[index].type();
    }

    /** Token type before keyword classification. */
    protected int rawType() {
        return pos >= toks.length ? Tokens.ENDMARKER : toks[touch(pos)].type();
    }

    protected int rawType(int offset) {
        int index = pos + offset;
        return index >= toks.length ? Tokens.ENDMARKER : toks[touch(index)].type();
    }

    protected boolean isIdentifier() {
        return pos < toks.length && rawType() == Tokens.NAME && keywordId[pos] < 0;
    }

    protected String text() {
        return pos >= toks.length ? "" : toks[touch(pos)].string();
    }

    protected String text(int offset) {
        int index = pos + offset;
        return index >= toks.length ? "" : toks[touch(index)].string();
    }

    protected boolean atEnd() {
        return type() == Tokens.ENDMARKER;
    }

    /** Matches an operator/NEWLINE/INDENT style token by its exact text. */
    protected boolean isOp(String value) {
        return text().equals(value) && type() != Tokens.NAME && type() != Tokens.NUMBER
                && type() != Tokens.STRING;
    }

    /** Matches a terminal word: a hard keyword or a soft keyword/identifier by text. */
    protected boolean isName(String value) {
        return text().equals(value) && (rawType() == Tokens.NAME || type() >= KEYWORD_BASE);
    }

    protected boolean eatOp(String value) {
        if (isOp(value)) {
            pos++;
            return true;
        }
        return false;
    }

    protected void expectOp(String value) {
        if (!eatOp(value)) {
            throw Fail.INSTANCE;
        }
    }

    protected String expectName() {
        if (!isIdentifier()) {
            throw Fail.INSTANCE;
        }
        return identifier(toks[pos++].string());
    }

    /**
     * {@code cf_feature_version}: the minor version the caller asked the grammar to pretend to be,
     * or {@code -1} for "this interpreter's version". {@code CHECK_VERSION} in the reference grammar
     * refuses newer syntax when the request is lower.
     */
    protected int featureVersion = -1;

    /** {@code CHECK_VERSION}: refuses a construct newer than the requested minor version. */
    protected void requireFeature(int minor, String what) {
        if (featureVersion >= 0 && featureVersion < minor) {
            throw error(
                    "SyntaxError",
                    what + " only supported in Python 3." + minor + " and greater",
                    tok());
        }
    }

    /**
     * {@code _PyPegen_new_identifier}: NFKC-normalizes a non-ASCII spelling, then refuses a value the
     * tokenizer never meant as a name. The error is a {@code ValueError}, not a syntax error, so it
     * travels as its own unchecked exception instead of {@link Fail} or {@link ParseError}.
     */
    private static String identifier(String text) {
        boolean ascii = true;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) > 0x7f) {
                ascii = false;
                break;
            }
        }
        String name = ascii ? text : Normalizer.normalize(text, Normalizer.Form.NFKC);
        if (name.equals("True") || name.equals("False") || name.equals("None")) {
            throw new ReservedName(name);
        }
        return name;
    }

    /** The identifier spelled like a constant after NFKC; {@code Native314AstParser} turns this into
     * a {@code ValueError}. */
    static final class ReservedName extends RuntimeException {
        private final String name;

        ReservedName(String name) {
            super(name, null, false, false);
            this.name = name;
        }

        String name() {
            return name;
        }
    }

    protected void expectType(int tokenType) {
        if (type() != tokenType) {
            throw Fail.INSTANCE;
        }
        pos++;
    }

    protected void advance() {
        if (pos < toks.length) {
            touch(pos);
            pos++;
        }
    }

    protected int mark() {
        return pos;
    }

    protected void reset(int mark) {
        pos = mark;
    }

    /** Ordered choice helper: tries the alternatives in order, restoring the cursor on failure. */
    protected Object choice(Supplier<Object>... alternatives) {
        int start = pos;
        for (Supplier<Object> alternative : alternatives) {
            try {
                return alternative.get();
            } catch (Fail fail) {
                pos = start;
            }
        }
        throw Fail.INSTANCE;
    }

    /** Optional rule: returns {@code null} on failure. */
    protected Object optional(Supplier<Object> body) {
        int start = pos;
        try {
            return body.get();
        } catch (Fail fail) {
            pos = start;
            return null;
        }
    }

    /** Negative lookahead. */
    protected void not(Supplier<Object> body) {
        int start = pos;
        try {
            body.get();
        } catch (Fail fail) {
            pos = start;
            return;
        }
        pos = start;
        throw Fail.INSTANCE;
    }

    /** Positive lookahead. */
    protected void and(Supplier<Object> body) {
        int start = pos;
        try {
            body.get();
        } catch (Fail fail) {
            pos = start;
            throw Fail.INSTANCE;
        }
        pos = start;
    }

    /**
     * Packrat entry point. {@code ruleId} must be stable per grammar rule.
     */
    protected Object rule(int ruleId, Supplier<Object> body) {
        Key key = new Key(ruleId, pos);
        Memo cached = memo.get(key);
        if (cached != null) {
            pos = cached.end;
            if (cached.value == null) {
                throw Fail.INSTANCE;
            }
            return cached.value;
        }
        if (!inProgress.add(key)) {
            // Direct left recursion: fail this iteration; CPython's grammar has none.
            throw Fail.INSTANCE;
        }
        int start = pos;
        try {
            Object value = body.get();
            memo.put(key, new Memo(pos, value));
            return value;
        } catch (Fail fail) {
            pos = start;
            memo.put(key, new Memo(start, null));
            throw Fail.INSTANCE;
        } finally {
            inProgress.remove(key);
        }
    }

    // --------------------------------------------------------- positions

    /** UTF-8 byte column of the start of token {@code index}. */
    protected int startCol(int index) {
        return startByteCol[clamp(index)];
    }

    /** UTF-8 byte column of the end of token {@code index}. */
    protected int endCol(int index) {
        return endByteCol[clamp(index)];
    }

    protected int startRow(int index) {
        return toks[clamp(index)].startRow();
    }

    protected int endRow(int index) {
        return toks[clamp(index)].endRow();
    }

    private int clamp(int index) {
        return Math.max(0, Math.min(index, toks.length - 1));
    }

    private static boolean isWhitespace(int type) {
        return type == Tokens.NEWLINE || type == Tokens.INDENT
                || type == Tokens.DEDENT || type == Tokens.ENDMARKER;
    }

    /** Index of the last token at or before {@code index} that carries no whitespace. */
    protected int lastNonWhite(int index) {
        int i = Math.min(index, toks.length - 1);
        while (i > 0 && isWhitespace(toks[i].type())) {
            i--;
        }
        return i;
    }

    /**
     * Source text between two code point positions. Mirrors the reference parser's use of the
     * original UTF-8 source for f-string debug text and interpolation {@code str} fields.
     */
    protected String slice(int row1, int col1, int row2, int col2) {
        if (row1 == row2) {
            String line = lines(row1);
            int start = Math.min(col1, line.length());
            int end = Math.min(Math.max(col2, start), line.length());
            return line.substring(start, end);
        }
        StringBuilder sb = new StringBuilder();
        String first = lines(row1);
        sb.append(first.substring(Math.min(col1, first.length())));
        for (int row = row1 + 1; row < row2; row++) {
            sb.append('\n').append(lines(row));
        }
        String last = lines(row2);
        sb.append('\n').append(last, 0, Math.min(Math.max(col2, 0), last.length()));
        return sb.toString();
    }

    private String lines(int row) {
        return row - 1 >= 0 && row - 1 < sourceLines.length ? sourceLines[row - 1] : "";
    }

    /** Positions {@code node} from token {@code from} through the last non-whitespace token. */
    protected Ast at(Ast node, int from) {
        int last = lastNonWhite(pos - 1);
        return node.at(startRow(from), startCol(from), endRow(last), endCol(last));
    }

    /** Positions a node that starts at token {@code from} and ends at token {@code last}. */
    protected Ast span(Ast node, int from, int last) {
        return node.at(startRow(from), startCol(from), endRow(last), endCol(last));
    }
}
