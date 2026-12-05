package org.python.front.native314;

import java.util.ArrayList;
import java.util.List;

/**
 * Port of CPython 3.14's lexer as observed through {@code tokenize.tokenize()}.
 *
 * <p>The reference implementation is split between {@code Parser/lexer/lexer.c} (the scanner) and
 * {@code Python/Python-tokenize.c} (the iterator that re-derives {@code (row, column)} pairs and
 * rewrites token types). This class merges both layers: it scans one token at a time exactly like
 * {@code tok_get_normal_mode}/{@code tok_get_fstring_mode}, then emits a {@link Token} with the
 * positions the iterator would have reported.
 *
 * <p>CPython's {@code buf/cur/inp/line_start} pointers are modelled as indices into an {@code int[]}
 * of code points. Since the reference converts UTF-8 byte offsets to character offsets for every
 * externally visible column, using code points directly yields the same numbers while removing the
 * whole byte/character conversion layer.
 *
 * <p>The instance is configured like {@code _tokenize.TokenizerIter} in extra-token mode:
 * {@code tok_extra_tokens=1} (so all operator tokens are reported, never {@code ERRORTOKEN} for
 * unbalanced brackets), {@code report_warnings=1} (warnings are not part of the token stream and are
 * not reproduced), {@code type_comments=0}.
 */
public final class Tokenizer {

    private static final int EOF = -1;
    /** Sentinel for a null {@code const char*} in the C code. */
    private static final int NULL_POS = Integer.MIN_VALUE;

    /* errcode.h, only the values reachable from the tokenizer are named. */
    private static final int E_OK = 0;
    private static final int E_EOF = 1;
    private static final int E_DEDENT = 3;
    private static final int E_TOODEEP = 4;
    private static final int E_TABSPACE = 5;
    private static final int E_LINECONT = 6;

    private static final int MAXINDENT = 100;
    private static final int MAXLEVEL = 200;
    private static final int MAXFSTRINGLEVEL = 150;
    private static final int MAX_EXPR_NESTING = 3;
    private static final int TABSIZE = 8;
    private static final int ALTTABSIZE = 1;

    private static final int TOK_REGULAR_MODE = 0;
    private static final int TOK_FSTRING_MODE = 1;
    private static final int FSTRING = 0;
    private static final int TSTRING = 1;

    /** {@code tokenizer_mode} from {@code Parser/lexer/state.h}. */
    private static final class Mode {
        int kind = TOK_REGULAR_MODE;
        int curlyBracketDepth;
        int curlyBracketExprStartDepth = -1;
        int quote;
        int quoteSize;
        boolean raw;
        int start = NULL_POS;
        int multiLineStart = NULL_POS;
        int firstLine;
        int lastExprStart = NULL_POS;
        boolean inDebug;
        boolean inFormatSpec;
        int stringKind = FSTRING;

        void reset() {
            kind = TOK_REGULAR_MODE;
            curlyBracketDepth = 0;
            curlyBracketExprStartDepth = -1;
            quote = 0;
            quoteSize = 0;
            raw = false;
            start = NULL_POS;
            multiLineStart = NULL_POS;
            firstLine = 0;
            lastExprStart = NULL_POS;
            inDebug = false;
            inFormatSpec = false;
            stringKind = FSTRING;
        }
    }

    /* ---- input ---- */
    private final List<int[]> lines;
    private int lineIndex;
    private int[] buf = new int[256];
    private int len;
    private int bufStart;

    /* ---- cursor state (tok_state) ---- */
    private int cur;
    private int inp;
    private int lineStart;
    private int multiLineStart;
    private int start = NULL_POS;
    private int lineno;
    private int firstLineno;
    /** Last physical line appended to the buffer, including the newline the buffer ensures. */
    private String currentLine = "";
    private boolean atbol = true;
    private int indent;
    private final int[] indstack = new int[MAXINDENT];
    private final int[] altindstack = new int[MAXINDENT];
    private int pendin;
    private int level;
    private final char[] parenstack = new char[MAXLEVEL];
    private final int[] parenlinenostack = new int[MAXLEVEL];
    private final int[] parencolstack = new int[MAXLEVEL];
    private int done = E_OK;
    private boolean contLine;
    private boolean implicitNewline;
    private boolean commentNewline;
    /** Whether the source gets the reference's {@code exec} newline when it ends without one. */
    private final boolean execInput;

    /**
     * Whether the input came through one of the reference's line tokenizers.
     *
     * <p>{@code compile()} of a string runs the string tokenizer; a script run by the launcher runs
     * the file one, and {@code tokenize} runs the readline one. The last two agree with each other
     * and differ from the string tokenizer at end of input: they rewind the buffer before finding
     * that no line follows, so a continuation that ends the input reports the buffer's start.
     */
    private final boolean lineInput;

    /* ---- f-string mode stack ---- */
    private final Mode[] modes = new Mode[MAXFSTRINGLEVEL];
    private int modeIndex;

    /* ---- output ---- */
    private final List<Token> out = new ArrayList<>();
    /**
     * Shared line slices: every token on the same physical line used to get its own copy, which is
     * quadratic in memory on a long line ({@code collections.namedtuple} with 150k fields). The
     * key packs the slice bounds; the value is immutable, so sharing is safe.
     */
    private final java.util.Map<Long, String> lineSlices = new java.util.HashMap<>();

    /* ---- current token span (p_start/p_end locals in the C code) ---- */
    private int pStart = NULL_POS;
    private int pEnd = NULL_POS;

    private Tokenizer(
            String source,
            boolean execInput,
            WarningSink warnings) {
        this(source, execInput, warnings, false);
    }

    private Tokenizer(
            String source,
            boolean execInput,
            WarningSink warnings,
            boolean lineInput) {
        this.lines = splitLines(source);
        this.execInput = execInput;
        this.lineInput = lineInput;
        this.warnings = warnings;
        // verify_identifier is skipped when tok_extra_tokens is set, i.e. for tokenize.
        this.verifyIdentifiers = warnings != null;
        modes[0] = new Mode();
    }

    /**
     * One compile-time warning, with enough position for the error it becomes when the filter is
     * {@code "error"}: the sentence, the 1-based line and column span, and the physical line.
     */
    @FunctionalInterface
    public interface WarningSink {
        void accept(String message, int lineno, int offset, int endOffset, String text);
    }

    /** Warning sink for tokenizer-level diagnostics; {@code null} when not compiling. */
    private final WarningSink warnings;

    /** {@code !tok->tok_extra_tokens}: compile mode validates non-ASCII identifiers. */
    private final boolean verifyIdentifiers;

    /**
     * {@code _PyTokenizer_translate_newlines}: source is read in universal-newline mode, so a lone
     * {@code \r} is a line break and {@code \r\n} collapses to {@code \n}.
     */
    public static String translateNewlines(String source) {
        if (source.indexOf('\r') < 0) {
            return source;
        }
        return source.replace("\r\n", "\n").replace('\r', '\n');
    }

    /** Tokenizes decoded text, i.e. what {@code tokenize.generate_tokens} yields. */
    public static List<Token> tokenize(String source) {
        return tokenize(source, true, null);
    }

    /**
     * Tokenizes decoded text as the reference does for a compile mode.
     *
     * <p>{@code exec} input gets a newline at the end if the source has none
     * ({@code _PyTokenizer_translate_newlines}); {@code eval} input does not, which is observable:
     * a source that ends in a lone backslash is a bad line continuation in {@code eval} but runs
     * into end-of-input in {@code exec}.
     */
    public static List<Token> tokenize(String source, boolean execInput) {
        return tokenize(source, execInput, null);
    }

    /** Tokenizes while forwarding syntax warnings to {@code warnings} ({@code null} to drop). */
    public static List<Token> tokenize(
            String source,
            boolean execInput,
            WarningSink warnings) {
        return tokenize(source, execInput, warnings, false);
    }

    /**
     * The same, choosing between the reference's string tokenizer and its line tokenizers.
     *
     * <p>{@code lineInput} selects the file/readline behavior described on {@link #lineInput}.
     */
    public static List<Token> tokenize(
            String source,
            boolean execInput,
            WarningSink warnings,
            boolean lineInput) {
        Tokenizer tokenizer = new Tokenizer(source, execInput, warnings, lineInput);
        tokenizer.run();
        return tokenizer.out;
    }

    /**
     * Tokenizes bytes the way {@code tokenize.tokenize} does: detects the encoding, decodes with
     * replacement, and prepends an {@code ENCODING} token.
     */
    public static List<Token> tokenize(byte[] source) {
        SourceEncoding.Detection detection = SourceEncoding.detectForTokenize(source);
        Tokenizer tokenizer =
                new Tokenizer(
                        SourceEncoding.decodeForTokenize(detection), true, null, true);
        tokenizer.out.add(new Token(Tokens.ENCODING, detection.encoding(), 0, 0, 0, 0, ""));
        tokenizer.run();
        return tokenizer.out;
    }

    private void run() {
        while (true) {
            int type = tokGet();
            if (type == Tokens.ENDMARKER) {
                return;
            }
        }
    }

    /* ############################ input ############################ */

    private static List<int[]> splitLines(String text) {
        List<int[]> result = new ArrayList<>();
        int n = text.length();
        int i = 0;
        while (i < n) {
            int nl = text.indexOf('\n', i);
            int end = nl < 0 ? n : nl + 1;
            result.add(text.substring(i, end).codePoints().toArray());
            i = end;
        }
        return result;
    }

    private void ensureCapacity(int needed) {
        if (needed <= buf.length) {
            return;
        }
        int capacity = Math.max(needed, buf.length * 2);
        int[] grown = new int[capacity];
        System.arraycopy(buf, 0, grown, 0, len);
        buf = grown;
    }

    /** {@code tok_nextc}: returns a code point or {@link #EOF}. */
    private int nextc() {
        for (;;) {
            if (cur != inp) {
                return buf[cur++];
            }
            if (done != E_OK) {
                return EOF;
            }
            if (!underflow()) {
                cur = inp;
                return EOF;
            }
            lineStart = cur;
            for (int i = lineStart; i < inp; i++) {
                if (buf[i] == 0) {
                    throw nullByteError(i);
                }
            }
        }
    }

    /** {@code tok->underflow} for the readline tokenizer. */
    private boolean underflow() {
        // CPython restarts from the beginning of the buffer; we drop the consumed prefix instead.
        // This is only legal when no in-progress token can refer to earlier positions.
        if (lineIndex >= lines.size()) {
            // At end of input the string tokenizer and the line tokenizers part company. The file and
            // readline readers have already moved the cursor back to the buffer's start
            // (`tok->cur = tok->inp = tok->buf`) before finding that no line follows, while
            // `tok_underflow_string` returns without touching the cursor. A continuation's refusal
            // is where the difference shows.
            if (lineInput && start == NULL_POS && modeIndex == 0) {
                len = 0;
                bufStart = 0;
                cur = 0;
                inp = 0;
                lineSlices.clear();
            }
            done = E_EOF;
            return false;
        }
        if (start == NULL_POS && modeIndex == 0) {
            len = 0;
            bufStart = 0;
            cur = 0;
            inp = 0;
            // Offsets restart at zero for the next line, so cached line slices would alias.
            lineSlices.clear();
        }
        int[] line = lines.get(lineIndex++);
        if (line.length == 0) {
            done = E_EOF;
            return false;
        }
        ensureCapacity(len + line.length + 1);
        int from = len;
        System.arraycopy(line, 0, buf, len, line.length);
        len += line.length;
        inp = len;
        implicitNewline = false;
        if (buf[inp - 1] != '\n' && execInput) {
            buf[len++] = '\n';
            inp = len;
            implicitNewline = true;
        }
        // The last physical line as the parser sees it (with the newline the buffer ensures).
        // Kept because the buffer may be dropped before the error shape is built.
        currentLine = new String(buf, from, len - from);
        lineno++;
        lineStart = cur;
        return true;
    }

    private void backup(int c) {
        if (c != EOF) {
            cur--;
        }
    }

    /** {@code tok_continuation_line}. */
    private int tokContinuationLine() {
        // An end-of-input read restarts the buffer around position zero, but the refusal still names
        // the character the backslash reached, so the position is restored before it is reported.
        int from = cur;
        int fromLine = lineStart;
        int c = nextc();
        if (c == '\r') {
            c = nextc();
        }
        if (c != '\n') {
            if (c == EOF) {
                cur = from;
                lineStart = fromLine;
            }
            done = E_LINECONT;
            throw tokenizerError();
        }
        c = nextc();
        if (c == EOF) {
            // `tok->cur = tok->inp`: after the failed read, not before it. The file tokenizer has
            // rewound the cursor as part of looking for the next line, so this is the buffer's start
            // there, while the string tokenizer leaves it at the end of the input.
            cur = inp;
            done = E_EOF;
            throw tokenizerError();
        }
        backup(c);
        return c;
    }

    /** {@code tok_decimal_tail}. */
    private int decimalTail() {
        for (;;) {
            int c;
            do {
                c = nextc();
            } while (isDigit(c));
            if (c != '_') {
                return c;
            }
            c = nextc();
            if (!isDigit(c)) {
                backup(c);
                throw syntaxError("invalid decimal literal");
            }
        }
    }

    /* ############################ dispatch ############################ */

    private int tokGet() {
        Mode current = modes[modeIndex];
        if (current.kind == TOK_REGULAR_MODE) {
            return tokGetNormalMode(current);
        }
        return tokGetFStringMode(current);
    }

    private int tokGetNormalMode(Mode current) {
        pStart = NULL_POS;
        pEnd = NULL_POS;
        int c;
        boolean blankline;

        while (true) {
            start = NULL_POS;
            blankline = false;

            if (atbol) {
                int col = 0;
                int altcol = 0;
                atbol = false;
                int contLineCol = 0;
                for (;;) {
                    c = nextc();
                    if (c == ' ') {
                        col++;
                        altcol++;
                    } else if (c == '\t') {
                        col = (col / TABSIZE + 1) * TABSIZE;
                        altcol = (altcol / ALTTABSIZE + 1) * ALTTABSIZE;
                    } else if (c == '\014') {
                        col = 0;
                        altcol = 0;
                    } else if (c == '\\') {
                        contLineCol = contLineCol != 0 ? contLineCol : col;
                        c = tokContinuationLine();
                    } else {
                        break;
                    }
                }
                backup(c);

                if (c == '#' || c == '\n' || c == '\r') {
                    blankline = true;
                }

                if (!blankline && level == 0) {
                    int colToUse = contLineCol != 0 ? contLineCol : col;
                    int altcolToUse = contLineCol != 0 ? contLineCol : altcol;
                    if (colToUse == indstack[indent]) {
                        if (altcolToUse != altindstack[indent]) {
                            throw indentError();
                        }
                    } else if (colToUse > indstack[indent]) {
                        if (indent + 1 >= MAXINDENT) {
                            done = E_TOODEEP;
                            cur = inp;
                            throw tokenizerError();
                        }
                        if (altcolToUse <= altindstack[indent]) {
                            throw indentError();
                        }
                        pendin++;
                        indstack[++indent] = colToUse;
                        altindstack[indent] = altcolToUse;
                    } else {
                        while (indent > 0 && colToUse < indstack[indent]) {
                            pendin--;
                            indent--;
                        }
                        if (colToUse != indstack[indent]) {
                            done = E_DEDENT;
                            cur = inp;
                            throw tokenizerError();
                        }
                        if (altcolToUse != altindstack[indent]) {
                            throw indentError();
                        }
                    }
                }
            }

            start = cur;

            if (pendin != 0) {
                if (pendin < 0) {
                    pStart = cur;
                    pEnd = cur;
                    pendin++;
                    return makeToken(Tokens.DEDENT);
                }
                pStart = bufStart;
                pEnd = cur;
                pendin--;
                return makeToken(Tokens.INDENT);
            }

            c = nextc();
            backup(c);

            again:
            while (true) {
                start = NULL_POS;
                do {
                    c = nextc();
                } while (c == ' ' || c == '\t' || c == '\014');
                start = cur - 1;

                if (c == '#') {
                    while (c != EOF && c != '\n' && c != '\r') {
                        c = nextc();
                    }
                    backup(c);
                    pStart = start;
                    pEnd = cur;
                    commentNewline = blankline;
                    return makeToken(Tokens.COMMENT);
                }

                if (c == EOF) {
                    if (level != 0) {
                        done = E_EOF;
                        throw tokenizerError();
                    }
                    return makeToken(Tokens.ENDMARKER);
                }

                if (isPotentialIdentifierStart(c)) {
                    int sawB = 0;
                    int sawR = 0;
                    int sawU = 0;
                    int sawF = 0;
                    int sawT = 0;
                    for (;;) {
                        if (sawB == 0 && (c == 'b' || c == 'B')) {
                            sawB = 1;
                        } else if (sawU == 0 && (c == 'u' || c == 'U')) {
                            sawU = 1;
                        } else if (sawR == 0 && (c == 'r' || c == 'R')) {
                            sawR = 1;
                        } else if (sawF == 0 && (c == 'f' || c == 'F')) {
                            sawF = 1;
                        } else if (sawT == 0 && (c == 't' || c == 'T')) {
                            sawT = 1;
                        } else {
                            break;
                        }
                        c = nextc();
                        if (c == '"' || c == '\'') {
                            maybeRaisePrefixError(sawB, sawR, sawU, sawF, sawT);
                            if (sawF != 0 || sawT != 0) {
                                return enterFString(c);
                            }
                            return scanPlainString(c, sawR != 0, sawB != 0);
                        }
                    }
                    while (isPotentialIdentifierChar(c)) {
                        c = nextc();
                    }
                    backup(c);
                    verifyIdentifier();
                    pStart = start;
                    pEnd = cur;
                    return makeToken(Tokens.NAME);
                }

                if (c == '\r') {
                    int following = nextc();
                    if (following != '\n') {
                        // A lone `\r` is a line ending too, the way universal-newline reading treats
                        // it; put the next character back, count the line, and let the newline
                        // branch below run. `splitLines` only breaks at `\n`, so the next line's
                        // start is still inside this buffer.
                        if (following != EOF) {
                            backup(following);
                        }
                        lineno++;
                        lineStart = cur;
                        c = '\n';
                    } else {
                        c = '\n';
                    }
                }
                if (c == '\n') {
                    atbol = true;
                    if (blankline || level > 0) {
                        if (commentNewline) {
                            commentNewline = false;
                        }
                        pStart = start;
                        pEnd = cur;
                        return makeToken(Tokens.NL);
                    }
                    if (commentNewline) {
                        commentNewline = false;
                        pStart = start;
                        pEnd = cur;
                        return makeToken(Tokens.NL);
                    }
                    pStart = start;
                    pEnd = cur - 1;
                    contLine = false;
                    return makeToken(Tokens.NEWLINE);
                }

                if (c == '.') {
                    c = nextc();
                    if (isDigit(c)) {
                        return fractionExponentImaginary(c);
                    }
                    if (c == '.') {
                        c = nextc();
                        if (c == '.') {
                            pStart = start;
                            pEnd = cur;
                            return makeToken(Tokens.ELLIPSIS);
                        }
                        backup(c);
                        backup('.');
                    } else {
                        backup(c);
                    }
                    pStart = start;
                    pEnd = cur;
                    return makeToken(Tokens.DOT);
                }

                if (isDigit(c)) {
                    return scanNumber(c);
                }

                if (c == '\'' || c == '"') {
                    return scanPlainString(c, false, false);
                }

                if (c == '\\') {
                    c = tokContinuationLine();
                    contLine = true;
                    continue again;
                }

                /* Punctuation, including the f-string format-spec switch. */
                boolean isPunctuation = c == ':' || c == '}' || c == '!' || c == '{';
                if (isPunctuation && modeIndex != 0 && current.curlyBracketExprStartDepth >= 0) {
                    int cursor = current.curlyBracketDepth - (c != '{' ? 1 : 0);
                    // set_ftstring_expr() at this point only records token metadata; it never
                    // changes the token stream, so it is not modelled. The format-spec switch below
                    // is a separate check in the reference and must not be skipped when `cursor` is
                    // outside the expression — a second nested field inside a spec lands here.
                    if (c == ':' && cursor == current.curlyBracketExprStartDepth) {
                        current.kind = TOK_FSTRING_MODE;
                        current.inFormatSpec = true;
                        pStart = start;
                        pEnd = cur;
                        return makeToken(Tokens.oneChar(c));
                    }
                }

                int c2 = nextc();
                int tokenType = Tokens.twoChars(c, c2);
                if (c == '<' && c2 == '>') {
                    // The lexer emits '<' and '>' as two OP tokens unless the barry_as_FLUFL
                    // future flag is set. Extra-token mode (tokenize) never sets it, and the
                    // parser recognises the adjacent pair, so the split is always observable here.
                    tokenType = Tokens.OP;
                }
                if (tokenType != Tokens.OP) {
                    int c3 = nextc();
                    int three = Tokens.threeChars(c, c2, c3);
                    if (three != Tokens.OP) {
                        tokenType = three;
                    } else {
                        backup(c3);
                    }
                    pStart = start;
                    pEnd = cur;
                    return makeToken(tokenType);
                }
                backup(c2);

                switch (c) {
                    case '(':
                    case '[':
                    case '{':
                        if (level >= MAXLEVEL) {
                            throw syntaxError("too many nested parentheses");
                        }
                        parenstack[level] = (char) c;
                        parenlinenostack[level] = lineno;
                        parencolstack[level] = start - lineStart;
                        level++;
                        if (modeIndex != 0) {
                            current.curlyBracketDepth++;
                        }
                        break;
                    case ')':
                    case ']':
                    case '}':
                        if (modeIndex != 0 && current.curlyBracketDepth == 0 && c == '}') {
                            throw syntaxError(String.format("%c-string: single '}' is not allowed",
                                    stringPrefix(current)));
                        }
                        if (level > 0) {
                            char opening = parenstack[level - 1];
                            if (modeIndex == 0 && !bracketMatches(opening, (char) c)) {
                                // The lexer refuses a closer that does not match the innermost
                                // opener, naming both and the opener's line when it differs.
                                String message = String.format(
                                        "closing parenthesis '%c' does not match "
                                                + "opening parenthesis '%c'",
                                        c, opening);
                                if (parenlinenostack[level - 1] != lineno) {
                                    message += String.format(" on line %d",
                                            parenlinenostack[level - 1]);
                                }
                                throw syntaxError(message);
                            }
                            level--;
                            // The closing bracket matched the '{' that opened the f-string
                            // expression: CPython reports this even in extra-token mode.
                            if (modeIndex != 0 && opening == '{' && c != '}'
                                    && current.curlyBracketDepth - 1
                                    == current.curlyBracketExprStartDepth) {
                                throw syntaxError(String.format("%c-string: unmatched '%c'",
                                        stringPrefix(current), c));
                            }
                        }
                        if (modeIndex != 0) {
                            current.curlyBracketDepth--;
                            if (current.curlyBracketDepth < 0) {
                                throw syntaxError(String.format("%c-string: unmatched '%c'",
                                        stringPrefix(current), c));
                            }
                            if (c == '}' && current.curlyBracketDepth
                                    == current.curlyBracketExprStartDepth) {
                                current.curlyBracketExprStartDepth--;
                                current.kind = TOK_FSTRING_MODE;
                                current.inFormatSpec = false;
                                current.inDebug = false;
                            }
                        }
                        break;
                    default:
                        break;
                }

                if (!isPrintable(c)) {
                    throw syntaxError(String.format("invalid non-printable character U+%04X", c));
                }

                if (c == '=' && modeIndex != 0
                        && current.curlyBracketDepth - current.curlyBracketExprStartDepth == 1) {
                    current.inDebug = true;
                }

                pStart = start;
                pEnd = cur;
                return makeToken(Tokens.oneChar(c));
            }
        }
    }

    /* ############################ numbers ############################ */

    private int scanNumber(int c) {
        if (c == '0') {
            c = nextc();
            if (c == 'x' || c == 'X') {
                c = nextc();
                do {
                    if (c == '_') {
                        c = nextc();
                    }
                    if (!isHexDigit(c)) {
                        backup(c);
                        throw syntaxError("invalid hexadecimal literal");
                    }
                    do {
                        c = nextc();
                    } while (isHexDigit(c));
                } while (c == '_');
                verifyEndOfNumber(c, "hexadecimal");
            } else if (c == 'o' || c == 'O') {
                c = nextc();
                do {
                    if (c == '_') {
                        c = nextc();
                    }
                    if (c < '0' || c >= '8') {
                        if (isDigit(c)) {
                            throw syntaxError(String.format("invalid digit '%c' in octal literal", c));
                        }
                        backup(c);
                        throw syntaxError("invalid octal literal");
                    }
                    do {
                        c = nextc();
                    } while (c >= '0' && c < '8');
                } while (c == '_');
                if (isDigit(c)) {
                    throw syntaxError(String.format("invalid digit '%c' in octal literal", c));
                }
                verifyEndOfNumber(c, "octal");
            } else if (c == 'b' || c == 'B') {
                c = nextc();
                do {
                    if (c == '_') {
                        c = nextc();
                    }
                    if (c != '0' && c != '1') {
                        if (isDigit(c)) {
                            throw syntaxError(String.format("invalid digit '%c' in binary literal", c));
                        }
                        backup(c);
                        throw syntaxError("invalid binary literal");
                    }
                    do {
                        c = nextc();
                    } while (c == '0' || c == '1');
                } while (c == '_');
                if (isDigit(c)) {
                    throw syntaxError(String.format("invalid digit '%c' in binary literal", c));
                }
                verifyEndOfNumber(c, "binary");
            } else {
                // Maybe old-style octal; extra-token mode accepts leading zeros without a warning.
                for (;;) {
                    if (c == '_') {
                        c = nextc();
                        if (!isDigit(c)) {
                            backup(c);
                            throw syntaxError("invalid decimal literal");
                        }
                    }
                    if (c != '0') {
                        break;
                    }
                    c = nextc();
                }
                boolean nonzero = false;
                int zerosEndCol = -1;
                if (isDigit(c)) {
                    nonzero = true;
                    // `zeros_end` sits on the first nonzero digit, which is where the range ends.
                    zerosEndCol = cur - 1 - lineStart;
                    c = decimalTail();
                }
                if (c == '.') {
                    c = nextc();
                    return fractionExponentImaginary(c);
                }
                if (c == 'e' || c == 'E') {
                    return exponentImaginary(c);
                }
                if (c == 'j' || c == 'J') {
                    return imaginary(c);
                }
                if (nonzero && verifyIdentifiers) {
                    // Old-style octal: now disallowed. The range covers the leading zeros.
                    throw knownRangeSyntaxError(start - lineStart + 1, zerosEndCol + 1,
                            "leading zeros in decimal integer literals are not permitted; "
                                    + "use an 0o prefix for octal integers");
                }
                verifyEndOfNumber(c, "decimal");
            }
            backup(c);
            pStart = start;
            pEnd = cur;
            return makeToken(Tokens.NUMBER);
        }

        c = decimalTail();
        if (c == '.') {
            c = nextc();
            return fractionExponentImaginary(c);
        }
        if (c == 'e' || c == 'E') {
            return exponentImaginary(c);
        }
        if (c == 'j' || c == 'J') {
            return imaginary(c);
        }
        verifyEndOfNumber(c, "decimal");
        backup(c);
        pStart = start;
        pEnd = cur;
        return makeToken(Tokens.NUMBER);
    }

    /** {@code fraction:} with the dot already consumed. */
    private int fractionExponentImaginary(int c) {
        if (isDigit(c)) {
            c = decimalTail();
        }
        if (c == 'e' || c == 'E') {
            return exponentImaginary(c);
        }
        return imaginary(c);
    }

    /** {@code exponent:} plus the shared imaginary/backup tail. */
    private int exponentImaginary(int c) {
        int e = c;
        c = nextc();
        if (c == '+' || c == '-') {
            c = nextc();
            if (!isDigit(c)) {
                backup(c);
                throw syntaxError("invalid decimal literal");
            }
        } else if (!isDigit(c)) {
            backup(c);
            verifyEndOfNumber(e, "decimal");
            backup(e);
            pStart = start;
            pEnd = cur;
            return makeToken(Tokens.NUMBER);
        }
        c = decimalTail();
        return imaginary(c);
    }

    /** {@code imaginary:} plus the final {@code tok_backup}. */
    private int imaginary(int c) {
        if (c == 'j' || c == 'J') {
            c = nextc();
            verifyEndOfNumber(c, "imaginary");
        } else {
            verifyEndOfNumber(c, "decimal");
        }
        backup(c);
        pStart = start;
        pEnd = cur;
        return makeToken(Tokens.NUMBER);
    }

    /**
     * {@code verify_end_of_number}: a literal immediately followed by a keyword that can follow a
     * number is still valid code ({@code 0b1and 2}), so it only warns; any other adjacent
     * identifier is the better-worded refusal. Extra-token mode is deliberately liberal.
     */
    private void verifyEndOfNumber(int c, String kind) {
        if (!verifyIdentifiers) {
            return;
        }
        int keyword = 0;
        if (c == 'a') {
            keyword = lookahead("nd");
        } else if (c == 'e') {
            keyword = lookahead("lse");
        } else if (c == 'f') {
            keyword = lookahead("or");
        } else if (c == 'i') {
            int c2 = nextc();
            if (c2 == 'f' || c2 == 'n' || c2 == 's') {
                keyword = 1;
            }
            backup(c2);
        } else if (c == 'o') {
            keyword = lookahead("r");
        } else if (c == 'n') {
            keyword = lookahead("ot");
        }
        if (keyword != 0) {
            warnings.accept("invalid " + kind + " literal", lineno, 1, 1, null);
            return;
        }
        if (c < 128 && isPotentialIdentifierChar(c)) {
            backup(c);
            throw syntaxError("invalid " + kind + " literal");
        }
    }

    /** {@code lookahead}: whether the text follows and is not continued by an identifier char. */
    private int lookahead(String test) {
        int index = 0;
        int result = 0;
        for (;;) {
            int c = nextc();
            if (index == test.length()) {
                result = isPotentialIdentifierChar(c) ? 0 : 1;
            } else if (c == test.charAt(index)) {
                index++;
                continue;
            }
            backup(c);
            while (index != 0) {
                index--;
                backup(test.charAt(index));
            }
            return result;
        }
    }

    /* ############################ strings ############################ */

    private void maybeRaisePrefixError(int sawB, int sawR, int sawU, int sawF, int sawT) {
        String reason = null;
        if (sawB != 0 && sawU != 0) {
            reason = "'u' and 'b' prefixes are incompatible";
        } else if (sawU != 0 && sawR != 0) {
            reason = "'u' and 'r' prefixes are incompatible";
        } else if (sawB != 0 && sawF != 0) {
            reason = "'b' and 'f' prefixes are incompatible";
        } else if (sawF != 0 && sawU != 0) {
            reason = "'u' and 'f' prefixes are incompatible";
        } else if (sawF != 0 && sawT != 0) {
            reason = "'f' and 't' prefixes are incompatible";
        } else if (sawT != 0 && sawB != 0) {
            reason = "'b' and 't' prefixes are incompatible";
        } else if (sawT != 0 && sawU != 0) {
            reason = "'u' and 't' prefixes are incompatible";
        }
        if (reason != null) {
            throw knownRangeSyntaxError(start + 1 - lineStart, cur - lineStart, reason);
        }
    }

    /** {@code letter_quote}: the rest of a plain (possibly triple-quoted) string. */
    private int scanPlainString(int c, boolean raw, boolean bytes) {
        int quote = c;
        int quoteSize = 1;
        int endQuoteSize = 0;
        boolean hasEscapedQuote = false;

        firstLineno = lineno;
        multiLineStart = lineStart;

        c = nextc();
        if (c == quote) {
            c = nextc();
            if (c == quote) {
                quoteSize = 3;
            } else {
                endQuoteSize = 1;
            }
        }
        if (c != quote) {
            backup(c);
        }

        while (endQuoteSize != quoteSize) {
            c = nextc();
            if (c == EOF || (quoteSize == 1 && c == '\n')) {
                boolean endOfInput = c == EOF;
                cur = start + 1;
                lineStart = multiLineStart;
                int detectedLine = lineno;
                lineno = firstLineno;

                TokenizerException failure;
                if (modeIndex != 0) {
                    Mode inner = modes[modeIndex];
                    if (inner.quote == quote && inner.quoteSize == quoteSize) {
                        failure = syntaxError(String.format("%c-string: expecting '}'",
                                stringPrefix(inner)));
                    } else {
                        failure = unterminatedString(quoteSize, hasEscapedQuote, detectedLine);
                    }
                } else {
                    failure = unterminatedString(quoteSize, hasEscapedQuote, detectedLine);
                }
                throw endOfInput ? failure.atEndOfInput() : failure;
            }
            if (c == quote) {
                endQuoteSize++;
            } else {
                endQuoteSize = 0;
                if (c == '\\') {
                    c = nextc();
                    if (!raw && isInvalidEscape(c, bytes)) {
                        warnInvalidEscape(c);
                    }
                    if (!raw && c >= '0' && c <= '7') {
                        // A bytes literal folds the escape into one octet, so three octal digits
                        // above 0o377 never fit; the tokenizer says so and keeps the low octet.
                        int value = c - '0';
                        int next = nextc();
                        if (next >= '0' && next <= '7') {
                            value = value * 8 + next - '0';
                            int third = nextc();
                            if (third >= '0' && third <= '7') {
                                value = value * 8 + third - '0';
                            } else {
                                backup(third);
                            }
                        } else {
                            backup(next);
                        }
                        if (value > 0xFF) {
                            warnInvalidOctal("\\" + Integer.toOctalString(value));
                        }
                    }
                    if (c == quote) {
                        hasEscapedQuote = true;
                    }
                    if (c == '\r') {
                        c = nextc();
                    }
                }
            }
        }

        pStart = start;
        pEnd = cur;
        return makeToken(Tokens.STRING);
    }

    /** The {@code f_string_quote} block: pushes a mode and emits FSTRING_START/TSTRING_START. */
    private int enterFString(int c) {
        int quote = c;
        int quoteSize = 1;

        firstLineno = lineno;
        multiLineStart = lineStart;

        int afterQuote = nextc();
        if (afterQuote == quote) {
            int afterAfterQuote = nextc();
            if (afterAfterQuote == quote) {
                quoteSize = 3;
            } else {
                backup(afterAfterQuote);
                backup(afterQuote);
            }
        }
        if (afterQuote != quote) {
            backup(afterQuote);
        }

        pStart = start;
        pEnd = cur;
        if (modeIndex + 1 >= MAXFSTRINGLEVEL) {
            throw syntaxError("too many nested f-strings or t-strings");
        }

        modeIndex++;
        Mode mode = modes[modeIndex];
        if (mode == null) {
            mode = new Mode();
            modes[modeIndex] = mode;
        }
        mode.reset();
        mode.kind = TOK_FSTRING_MODE;
        mode.quote = quote;
        mode.quoteSize = quoteSize;
        mode.start = start;
        mode.multiLineStart = lineStart;
        mode.firstLine = lineno;
        mode.lastExprStart = NULL_POS;
        mode.inFormatSpec = false;
        mode.inDebug = false;

        int first = buf[start];
        int second = start + 1 < len ? buf[start + 1] : EOF;
        int stringKind = FSTRING;
        switch (first) {
            case 'T':
            case 't':
                mode.raw = lower(second) == 'r';
                stringKind = TSTRING;
                break;
            case 'F':
            case 'f':
                mode.raw = lower(second) == 'r';
                break;
            case 'R':
            case 'r':
                mode.raw = true;
                if (lower(second) == 't') {
                    stringKind = TSTRING;
                }
                break;
            default:
                throw new IllegalStateException("f-string prefix is not f/r/t");
        }
        mode.stringKind = stringKind;
        mode.curlyBracketDepth = 0;
        mode.curlyBracketExprStartDepth = -1;
        return makeToken(stringKind == TSTRING ? Tokens.TSTRING_START : Tokens.FSTRING_START);
    }

    private int tokGetFStringMode(Mode current) {
        pStart = NULL_POS;
        pEnd = NULL_POS;
        boolean unicodeEscape = false;
        int endQuoteSize = 0;

        start = cur;
        firstLineno = lineno;
        int startChar = nextc();
        if (startChar == '{') {
            int peek1 = nextc();
            backup(peek1);
            if (peek1 != '{') {
                current.lastExprStart = cur;
            }
            backup(startChar);
            if (peek1 != '{') {
                current.curlyBracketExprStartDepth++;
                if (current.curlyBracketExprStartDepth >= MAX_EXPR_NESTING) {
                    throw syntaxError(String.format("%c-string: expressions nested too deeply",
                            stringPrefix(current)));
                }
                modes[modeIndex].kind = TOK_REGULAR_MODE;
                return tokGetNormalMode(current);
            }
        } else {
            backup(startChar);
        }

        for (int i = 0; i < current.quoteSize; i++) {
            int quote = nextc();
            if (quote != current.quote) {
                backup(quote);
                return fStringMiddle(current, unicodeEscape, endQuoteSize);
            }
        }

        pStart = start;
        pEnd = cur;
        modeIndex--;
        return makeToken(current.stringKind == TSTRING ? Tokens.TSTRING_END : Tokens.FSTRING_END);
    }

    private int fStringMiddle(Mode current, boolean unicodeEscape, int endQuoteSize) {
        // tok->multi_line_start = tok->line_start
        multiLineStart = lineStart;
        while (endQuoteSize != current.quoteSize) {
            int c = nextc();
            boolean inFormatSpec = current.inFormatSpec
                    && current.curlyBracketExprStartDepth >= 0;

            if (c == EOF || (current.quoteSize == 1 && c == '\n')) {
                if (inFormatSpec && c == '\n') {
                    if (current.quoteSize == 1) {
                        throw syntaxError(String.format(
                                "%c-string: newlines are not allowed in format specifiers for "
                                        + "single quoted %c-strings",
                                stringPrefix(current), stringPrefix(current)));
                    }
                    backup(c);
                    modes[modeIndex].kind = TOK_REGULAR_MODE;
                    current.inFormatSpec = false;
                    pStart = start;
                    pEnd = cur;
                    return makeToken(middleType(current));
                }

                cur = current.start + 1;
                lineStart = current.multiLineStart;
                int detectedLine = lineno;
                lineno = current.firstLine;

                TokenizerException failure;
                if (current.quoteSize == 3) {
                    failure = syntaxError(String.format(
                            "unterminated triple-quoted %c-string literal (detected at line %d)",
                            stringPrefix(current), detectedLine));
                } else {
                    failure = syntaxError(String.format(
                            "unterminated %c-string literal (detected at line %d)",
                            stringPrefix(current), detectedLine));
                }
                throw c == EOF ? failure.atEndOfInput() : failure;
            }

            if (c == current.quote) {
                endQuoteSize++;
                continue;
            }
            endQuoteSize = 0;

            if (c == '{') {
                int peek = nextc();
                if (peek != '{' || inFormatSpec) {
                    backup(peek);
                    current.lastExprStart = cur;
                    backup(c);
                    current.curlyBracketExprStartDepth++;
                    if (current.curlyBracketExprStartDepth >= MAX_EXPR_NESTING) {
                        throw syntaxError(String.format("%c-string: expressions nested too deeply",
                                stringPrefix(current)));
                    }
                    modes[modeIndex].kind = TOK_REGULAR_MODE;
                    current.inFormatSpec = false;
                    pStart = start;
                    pEnd = cur;
                } else {
                    pStart = start;
                    pEnd = cur - 1;
                }
                return makeToken(middleType(current));
            } else if (c == '}') {
                if (unicodeEscape) {
                    pStart = start;
                    pEnd = cur;
                    return makeToken(middleType(current));
                }
                int peek = nextc();
                int cursor = current.curlyBracketDepth;
                if (peek == '}' && !inFormatSpec && cursor == 0) {
                    pStart = start;
                    pEnd = cur - 1;
                } else {
                    backup(peek);
                    backup(c);
                    modes[modeIndex].kind = TOK_REGULAR_MODE;
                    current.inFormatSpec = false;
                    pStart = start;
                    pEnd = cur;
                }
                return makeToken(middleType(current));
            } else if (c == '\\') {
                int peek = nextc();
                if (peek == '\r') {
                    peek = nextc();
                }
                if (peek == '{' || peek == '}') {
                    // The backslash stays in the middle text and is decoded as a literal
                    // backslash; since 3.12 the spelling raises a SyntaxWarning.
                    if (!current.raw) {
                        warnInvalidEscape(peek);
                    }
                    backup(peek);
                    continue;
                }
                if (!current.raw) {
                    if (peek == 'N') {
                        peek = nextc();
                        if (peek == '{') {
                            unicodeEscape = true;
                        } else {
                            backup(peek);
                        }
                    }
                }
            }
        }

        for (int i = 0; i < current.quoteSize; i++) {
            backup(current.quote);
        }
        pStart = start;
        pEnd = cur;
        return makeToken(middleType(current));
    }

    private static int middleType(Mode mode) {
        return mode.stringKind == TSTRING ? Tokens.TSTRING_MIDDLE : Tokens.FSTRING_MIDDLE;
    }

    /** {@code _PyTokenizer_warn_invalid_escape_sequence}: one warning, at the current line. */
    private void warnInvalidEscape(int c) {
        if (warnings == null) {
            return;
        }
        // `cur` is just past the escaped character, so the backslash that starts it is two back.
        int from = cur - 2;
        warnings.accept(
                "\"\\" + (char) c + "\" is an invalid escape sequence. "
                        + "Such sequences will not work in the future. "
                        + "Did you mean \"\\\\" + (char) c + "\"? A raw string is also an option.",
                lineno,
                from - lineStart + 1,
                cur - lineStart + 1,
                physicalLine(lineStart));
    }

    /** The escapes a non-raw literal still knows; everything else warns since 3.12. */
    private static boolean isInvalidEscape(int c, boolean bytes) {
        return switch (c) {
            case '\\', '\'', '"', 'a', 'b', 'f', 'n', 'r', 't', 'v', 'x', '\n', '\r', EOF -> false;
            // A bytes literal has no code point to name, so these three are invalid there.
            case 'N', 'u', 'U' -> bytes;
            case '0', '1', '2', '3', '4', '5', '6', '7' -> false;
            default -> true;
        };
    }

    /** {@code warn_invalid_octal_escape}: the three-digit form that does not fit an octet. */
    private void warnInvalidOctal(String sequence) {
        if (warnings == null) {
            return;
        }
        int from = cur - sequence.length();
        warnings.accept(
                "\"" + sequence + "\" is an invalid octal escape sequence. "
                        + "Such sequences will not work in the future. "
                        + "Did you mean \"\\\\" + sequence.substring(1) + "\"? "
                        + "A raw string is also an option.",
                lineno,
                from - lineStart + 1,
                cur - lineStart + 1,
                physicalLine(lineStart));
    }

    private static char stringPrefix(Mode mode) {
        return mode.stringKind == TSTRING ? 't' : 'f';
    }

    /* ############################ token assembly ############################ */

    /**
     * {@code _PyLexer_token_setup} plus the {@code tokenizeriter_next} post-processing for extra
     * tokens.
     */
    private int makeToken(int type) {
        int startRow = Tokens.isStringLiteral(type) ? firstLineno : lineno;
        int endRow = lineno;
        int lineStartParam = Tokens.isStringLiteral(type) ? multiLineStart : lineStart;

        String string;
        if (pStart == NULL_POS || pEnd == NULL_POS) {
            string = "";
        } else {
            string = slice(pStart, pEnd);
        }

        boolean trailing = type == Tokens.ENDMARKER
                || (type == Tokens.DEDENT && done == E_EOF);

        String line;
        if (trailing) {
            line = "";
        } else {
            int size = inp - lineStartParam;
            if (size >= 1 && implicitNewline) {
                size -= 1;
            }
            line = lineSlice(lineStartParam, lineStartParam + size);
        }

        int col = -1;
        int endCol = -1;
        if (pStart != NULL_POS && pStart >= lineStartParam) {
            col = pStart - lineStartParam;
        }
        if (pEnd != NULL_POS && pEnd >= lineStart) {
            endCol = startRow == endRow ? pEnd - lineStartParam : pEnd - lineStart;
        }

        int row = startRow;
        int endRowOut = endRow;
        if (trailing) {
            row++;
            endRowOut++;
            col = 0;
            endCol = 0;
        }

        if (type > Tokens.DEDENT && type < Tokens.OP) {
            type = Tokens.OP;
        } else if (type == Tokens.NEWLINE) {
            if (!implicitNewline) {
                string = start != NULL_POS && start >= 0 && buf[start] == '\r' ? "\r\n" : "\n";
            }
            endCol++;
        } else if (type == Tokens.NL) {
            if (implicitNewline) {
                string = "";
            }
        }

        out.add(new Token(type, string, row, col, endRowOut, endCol, line));
        return type;
    }

    private String slice(int from, int to) {
        return new String(buf, from, to - from);
    }

    /** {@link #slice} with sharing: tokens on one physical line all get the same string. */
    private String lineSlice(int from, int to) {
        long key = ((long) from << 32) ^ (to & 0xFFFFFFFFL);
        String cached = lineSlices.get(key);
        if (cached == null) {
            cached = slice(from, to);
            lineSlices.put(key, cached);
        }
        return cached;
    }

    /* ############################ errors ############################ */

    /**
     * {@code _PyTokenizer_syntaxerror}: the lexer raises a plain {@code SyntaxError} whose text is
     * the current physical line without its newline, and whose end column equals the start column.
     * {@code tokenize} rewrites it to a {@code TokenError} with the transformed message and no
     * text.
     */
    private static boolean bracketMatches(char opening, char closing) {
        return (opening == '(' && closing == ')')
                || (opening == '[' && closing == ']')
                || (opening == '{' && closing == '}');
    }

    /** The refusal the reference makes for a string literal that is still open at end of input. */
    private TokenizerException unterminatedString(int quoteSize, boolean hasEscapedQuote,
                                                 int detectedLine) {
        if (quoteSize == 3) {
            return syntaxError("unterminated triple-quoted string literal (detected at line "
                    + detectedLine + ")");
        }
        if (hasEscapedQuote) {
            return syntaxError("unterminated string literal (detected at line "
                    + detectedLine + "); perhaps you escaped the end quote?");
        }
        return syntaxError("unterminated string literal (detected at line "
                + detectedLine + ")");
    }

    private TokenizerException syntaxError(String message) {
        int offset = cur - lineStart;
        TokenizerException.ParseShape shape = new TokenizerException.ParseShape(
                "SyntaxError", message, lineno, offset, lineno, offset, physicalLine(lineStart));
        // TokenError drops the third SyntaxError argument, so no text is exposed.
        return new TokenizerException(TokenizerException.Kind.TOKEN_ERROR, transform(message),
                lineno, offset, null, out, shape);
    }

    /**
     * The reference's null-byte refusal: the physical line's text up to the byte and no column span,
     * so the report quotes {@code x = '} rather than the bytes after the NUL.
     */
    private TokenizerException nullByteError(int at) {
        String message = "source code cannot contain null bytes";
        String text = slice(lineStart, at);
        TokenizerException.ParseShape shape = new TokenizerException.ParseShape(
                "SyntaxError", message, lineno, 0, lineno, 0, text);
        return new TokenizerException(TokenizerException.Kind.TOKEN_ERROR, transform(message),
                lineno, 0, null, out, shape);
    }

    /** {@code _PyTokenizer_syntaxerror_known_range}: explicit 1-based character columns. */
    private TokenizerException knownRangeSyntaxError(int colOffset, int endColOffset,
                                                    String message) {
        TokenizerException.ParseShape shape = new TokenizerException.ParseShape(
                "SyntaxError", message, lineno, colOffset, lineno, endColOffset,
                physicalLine(lineStart));
        return new TokenizerException(TokenizerException.Kind.TOKEN_ERROR, transform(message),
                lineno, colOffset, null, out, shape);
    }

    /** {@code _PyTokenizer_indenterror}: done=E_TABSPACE, cur=inp. */
    private TokenizerException indentError() {
        done = E_TABSPACE;
        cur = inp;
        return tokenizerError();
    }

    /**
     * {@code _tokenizer_error} for the {@code E_*} codes set by the scanner, plus the parser-facing
     * shape {@code _Pypegen_tokenizer_error} derives from the same state.
     *
     * <p>{@code tokenize} reports every one of these as a {@code TokenError} with
     * {@code inp - bufStart} as the offset; the parser raises {@code SyntaxError},
     * {@code IndentationError} or {@code TabError} and positions some of them differently (an
     * unclosed bracket points at the bracket, a bad line continuation at the offending character).
     */
    private TokenizerException tokenizerError() {
        String message;
        TokenizerException.Kind kind;
        TokenizerException.ParseShape shape;
        switch (done) {
            case E_EOF: {
                String tokenizeMessage = "unexpected EOF in multi-line statement";
                if (level > 0) {
                    // _Pypegen_tokenizer_error -> raise_unclosed_parentheses_error: point at the
                    // innermost bracket, with an empty end column.
                    int openLine = parenlinenostack[level - 1];
                    int openCol = parencolstack[level - 1] + 1;
                    // The same-line case reads the line the buffer was holding (which keeps the
                    // newline); the cross-line case reads the source line (which strips it).
                    String text = openLine == lineno ? currentLine
                            : sourceLineStripped(openLine);
                    shape = new TokenizerException.ParseShape("SyntaxError",
                            String.format("'%c' was never closed", parenstack[level - 1]),
                            openLine, openCol, openLine, 0, text);
                } else {
                    shape = new TokenizerException.ParseShape("SyntaxError",
                            "unexpected EOF while parsing", lineno, cur - lineStart, lineno, -1,
                            currentLine);
                }
                return new TokenizerException(TokenizerException.Kind.TOKEN_ERROR, tokenizeMessage,
                        lineno, inp - bufStart, null, out, shape);
            }
            case E_DEDENT:
                message = "unindent does not match any outer indentation level";
                kind = TokenizerException.Kind.INDENTATION_ERROR;
                shape = new TokenizerException.ParseShape(kind.pythonName(), message, lineno,
                        cur - lineStart, lineno, -1, currentLine);
                break;
            case E_TABSPACE:
                message = "inconsistent use of tabs and spaces in indentation";
                kind = TokenizerException.Kind.TAB_ERROR;
                shape = new TokenizerException.ParseShape(kind.pythonName(), message, lineno, 1,
                        lineno, 0, currentLine);
                break;
            case E_TOODEEP:
                message = "too many levels of indentation";
                kind = TokenizerException.Kind.INDENTATION_ERROR;
                shape = new TokenizerException.ParseShape(kind.pythonName(), message, lineno,
                        cur - lineStart, lineno, -1, currentLine);
                break;
            case E_LINECONT:
                message = "unexpected character after line continuation character";
                kind = TokenizerException.Kind.TOKEN_ERROR;
                // The parser points at the character that followed the backslash, not at the end
                // of the buffer that tokenize reports.
                shape = new TokenizerException.ParseShape("SyntaxError", message, lineno,
                        cur - lineStart, lineno, 0, currentLine);
                break;
            default:
                message = "unknown tokenization error";
                kind = TokenizerException.Kind.TOKEN_ERROR;
                shape = new TokenizerException.ParseShape("SyntaxError", message, lineno,
                        inp - bufStart, lineno, -1, null);
                break;
        }
        // Plain SyntaxErrors become TokenError, which only keeps (lineno, offset).
        String text = kind == TokenizerException.Kind.TOKEN_ERROR ? null : bufferText();
        return new TokenizerException(kind, message, lineno, inp - bufStart, text, out, shape);
    }

    /** Physical source line {@code row} (1-based) without its trailing newline. */
    private String sourceLineStripped(int row) {
        if (row < 1 || row > lines.size()) {
            return "";
        }
        int[] line = lines.get(row - 1);
        int end = line.length;
        if (end > 0 && line[end - 1] == '\n') {
            end--;
        }
        return new String(line, 0, end);
    }

    /** {@code tok->buf .. tok->inp}, minus the trailing newline {@code _tokenizer_error} strips. */
    private String bufferText() {
        int end = inp;
        if (end > bufStart && buf[end - 1] == '\n') {
            end--;
        }
        return slice(bufStart, end);
    }

    /** The physical line starting at {@code from}, without its newline. */
    private String physicalLine(int from) {
        int end = from;
        while (end < len && buf[end] != '\n') {
            end++;
        }
        return slice(from, end);
    }

    /** {@code tokenize._transform_msg}. */
    private static String transform(String message) {
        if (!message.contains("unterminated triple-quoted string literal")) {
            return message;
        }
        // _transform_msg replaces the whole message, dropping "(detected at line N)".
        return "EOF in multi-line string";
    }

    /* ############################ characters ############################ */

    private static boolean isDigit(int c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isHexDigit(int c) {
        return isDigit(c) || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static boolean isPotentialIdentifierStart(int c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_' || c >= 128;
    }

    private static boolean isPotentialIdentifierChar(int c) {
        return isPotentialIdentifierStart(c) || isDigit(c);
    }

    private static int lower(int c) {
        return (c >= 'A' && c <= 'Z') ? c + ('a' - 'A') : c;
    }

    /**
     * {@code verify_identifier}: a non-ASCII identifier must be XID_Start followed by
     * XID_Continue. Java's Unicode identifier predicates are the closest built-in spelling of the
     * same UAX #31 rules; a character only one side considers an identifier is the possible
     * divergence.
     */
    private void verifyIdentifier() {
        if (!verifyIdentifiers) {
            return;
        }
        boolean nonAscii = false;
        for (int i = start; i < cur; i++) {
            if (buf[i] >= 128) {
                nonAscii = true;
                break;
            }
        }
        if (!nonAscii) {
            return;
        }
        boolean first = true;
        for (int i = start; i < cur; i++) {
            int ch = buf[i];
            boolean valid = first
                    ? Character.isUnicodeIdentifierStart(ch)
                    : Character.isUnicodeIdentifierPart(ch);
            if (!valid) {
                if (isPrintable(ch)) {
                    throw syntaxError(String.format("invalid character '%c' (U+%04X)", ch, ch));
                }
                throw syntaxError(String.format("invalid non-printable character U+%04X", ch));
            }
            first = false;
        }
    }

    /**
     * {@code Py_UNICODE_ISPRINTABLE}. Java and CPython track slightly different Unicode versions;
     * characters whose category changed between them are the only possible divergence.
     */
    private static boolean isPrintable(int c) {
        if (c == ' ') {
            return true;
        }
        int type = Character.getType(c);
        return type != Character.CONTROL
                && type != Character.FORMAT
                && type != Character.SURROGATE
                && type != Character.PRIVATE_USE
                && type != Character.UNASSIGNED
                && type != Character.LINE_SEPARATOR
                && type != Character.PARAGRAPH_SEPARATOR
                && type != Character.SPACE_SEPARATOR;
    }
}
