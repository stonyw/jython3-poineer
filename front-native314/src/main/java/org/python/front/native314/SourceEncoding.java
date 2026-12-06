package org.python.front.native314;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Port of {@code Lib/tokenize.py:detect_encoding} plus the decode step performed by
 * {@code _tokenize.TokenizerIter} for byte input.
 *
 * <p>CPython decodes each line with {@code errors="replace"} inside the tokenize iterator, but a
 * script compiled from a file is decoded strictly and refused when a byte cannot be read. This port
 * decodes the whole buffer at once — equivalent for every stateless codec the cookie grammar can
 * name — and follows the compiling path. Known divergences (charset alias table, codec set) are
 * recorded in {@code docs/plan/native-frontend.md}.
 */
public final class SourceEncoding {

    private static final byte[] BOM_UTF8 = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};

    private static final Pattern COOKIE =
            Pattern.compile("^[ \\t\\f]*#.*?coding[:=][ \\t]*([-\\w.]+)");
    private static final Pattern BLANK =
            Pattern.compile("^[ \\t\\f]*(?:[#\\r\\n]|$)");

    /** Encoding name to report in the ENCODING token, and the BOM-free payload. */
    public record Detection(String encoding, byte[] data) {
    }

    private SourceEncoding() {
    }

    /**
     * Mirrors {@code detect_encoding}: returns the normalized encoding name (never
     * {@code "utf-8-sig"}) and the input with a leading UTF-8 BOM removed.
     *
     * <p>A NUL byte is left to the tokenizer: the reference reports it at the line it is on, with
     * the text before it, and a scan of the whole buffer here would lose both.
     */
    public static Detection detect(byte[] source) {
        boolean bomFound = startsWithBom(source);
        byte[] data = bomFound
                ? java.util.Arrays.copyOfRange(source, 3, source.length)
                : source;
        String defaultEncoding = "utf-8";

        byte[] first = readLine(data, 0);
        if (first.length == 0) {
            return new Detection(defaultEncoding, data);
        }

        String cookieEncoding = findCookie(first, bomFound, 1);
        if (cookieEncoding != null) {
            return new Detection(canonicalOutputName(cookieEncoding), data);
        }
        if (!BLANK.matcher(latin1(first)).lookingAt()) {
            return new Detection(defaultEncoding, data);
        }

        byte[] second = readLine(data, first.length);
        if (second.length == 0) {
            return new Detection(defaultEncoding, data);
        }
        String secondCookie = findCookie(second, bomFound, 2);
        if (secondCookie != null) {
            return new Detection(canonicalOutputName(secondCookie), data);
        }
        return new Detection(defaultEncoding, data);
    }

    /**
     * Decodes byte input to compile it.
     *
     * <p>A source file is decoded strictly: a byte its encoding cannot read is a SyntaxError before
     * a single token is made, which is what the reference does — {@code _PyPegen_run_parser_from_file_pointer}
     * refuses the file rather than replacing the byte. (The {@code tokenize} module's byte input is
     * a different reader and does replace; that lives in the runtime.)
     *
     * <p>When no cookie declared an encoding, an unreadable byte is reported by the lexer's own
     * UTF-8 validator ({@code _PyTokenizer_ensure_utf8}) rather than by the codec, which is why it
     * names the byte and its line instead of the decoder's position.
     */
    public static String decode(Detection detection) {
        return decode(detection, null);
    }

    /**
     * Decodes byte input for compilation from {@code filename}; a file's name is part of the
     * lexer's non-UTF-8 complaint ({@code "in file <name>"}) while a {@code compile()} pseudo name is
     * not part of it.
     */
    public static String decode(Detection detection, String filename) {
        byte[] data = detection.data();
        String encoding = detection.encoding();
        if (isUtf7(encoding)) {
            return decodeUtf7(data);
        }
        Charset charset = charsetFor(encoding);
        if (charset == null) {
            // detect() has already validated the name, so this is unreachable for detected encodings.
            charset = StandardCharsets.UTF_8;
        }
        // The reference reads a physical line, refuses a NUL in its raw bytes, and only then decodes
        // the line. The buffer is decoded whole here, so the same order is rebuilt from byte offsets:
        // a NUL on an earlier line than the bad byte wins, and one on the same line wins too.
        int nul = indexOfNul(data);
        try {
            String text = decodeStrict(data, charset);
            if (nul >= 0) {
                throw nullByteError(data, nul);
            }
            return text;
        } catch (DecodeFailure failure) {
            if (nul >= 0 && lineOf(data, nul) <= lineOf(data, failure.position())) {
                throw nullByteError(data, nul);
            }
            // A source that is UTF-8 by declaration or default goes through the lexer's own
            // validator, so the message names the byte and its line. A cookie naming another
            // spelling (e.g. `utf8`) is a real codec lookup and reports the decoder's position.
            if ("utf-8".equals(encoding)) {
                throw nonUtf8Error(data, failure.position(), filename);
            }
            throw codecError(encoding, data, failure.position());
        }
    }

    /** The offset of the first NUL byte, or {@code -1}. */
    private static int indexOfNul(byte[] data) {
        for (int i = 0; i < data.length; i++) {
            if (data[i] == 0) {
                return i;
            }
        }
        return -1;
    }

    /** The 1-based line a byte offset lands on. */
    private static int lineOf(byte[] data, int position) {
        int line = 1;
        for (int i = 0; i < position && i < data.length; i++) {
            if (data[i] == '\n') {
                line++;
            }
        }
        return line;
    }

    /** A NUL byte: the text before it on its line, with no column span. */
    private static TokenizerException nullByteError(byte[] data, int position) {
        LinePosition where = locate(data, position);
        String message = "source code cannot contain null bytes";
        String text = new String(
                data, where.start(), position - where.start(), StandardCharsets.ISO_8859_1);
        return new TokenizerException(
                TokenizerException.Kind.TOKEN_ERROR,
                message,
                where.line(),
                0,
                null,
                java.util.List.of(),
                new TokenizerException.ParseShape(
                        "SyntaxError", message, where.line(), 0, where.line(), 0, text));
    }

    /** A strict decode that stopped on the byte at {@code position}. */
    private static final class DecodeFailure extends RuntimeException {
        private final int position;

        DecodeFailure(int position) {
            super(null, null, false, false);
            this.position = position;
        }

        int position() {
            return position;
        }
    }

    private static String decodeStrict(byte[] data, Charset charset) {
        CharsetDecoder decoder = charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        ByteBuffer input = ByteBuffer.wrap(data);
        CharBuffer chars = CharBuffer.allocate(
                (int) Math.ceil(data.length * (double) decoder.maxCharsPerByte()) + 1);
        CoderResult decoded = decoder.decode(input, chars, true);
        if (decoded.isError()) {
            throw new DecodeFailure(input.position());
        }
        CoderResult flushed = decoder.flush(chars);
        if (flushed.isError()) {
            throw new DecodeFailure(data.length);
        }
        chars.flip();
        return chars.toString();
    }

    /** How a byte offset lands on a physical line: 1-based line, 0-based code-point column. */
    private record LinePosition(int line, int column, int start, int end) {
    }

    private static LinePosition locate(byte[] data, int at) {
        int index = Math.min(Math.max(at, 0), Math.max(data.length - 1, 0));
        int line = 1;
        int start = 0;
        for (int i = 0; i < index; i++) {
            if (data[i] == '\n') {
                line++;
                start = i + 1;
            }
        }
        int end = start;
        while (end < data.length && data[end] != '\n') {
            end++;
        }
        String prefix = new String(data, start, index - start, StandardCharsets.UTF_8);
        int column = prefix.codePointCount(0, prefix.length());
        return new LinePosition(line, column, start, end);
    }

    /** {@code _PyTokenizer_ensure_utf8}: a byte no undeclared source may contain. */
    private static TokenizerException nonUtf8Error(byte[] data, int position, String filename) {
        LinePosition where = locate(data, position);
        int bad = data[position] & 0xFF;
        String line = new String(data, where.start(), where.end() - where.start(),
                StandardCharsets.UTF_8);
        String whereInFile = filename == null ? "" : " in file " + filename;
        String message = String.format(
                "Non-UTF-8 code starting with '\\x%02x'%s on line %d, "
                        + "but no encoding declared; "
                        + "see https://peps.python.org/pep-0263/ for details",
                bad, whereInFile, where.line());
        return new TokenizerException(
                TokenizerException.Kind.SYNTAX_ERROR,
                message,
                where.line(),
                where.column() + 1,
                line,
                java.util.List.of(),
                new TokenizerException.ParseShape(
                        "SyntaxError",
                        message,
                        where.line(),
                        where.column() + 1,
                        where.line(),
                        where.column() + 1,
                        line));
    }

    /** A byte the declared codec cannot read; the codec's own sentence, at no source position. */
    private static TokenizerException codecError(String encoding, byte[] data, int position) {
        int bad = data[Math.min(position, Math.max(data.length - 1, 0))] & 0xFF;
        String reason;
        Charset charset = charsetFor(encoding);
        if (StandardCharsets.US_ASCII.equals(charset)) {
            reason = "ordinal not in range(128)";
        } else if (StandardCharsets.UTF_8.equals(charset)) {
            reason = bad >= 0x80 && bad <= 0xBF ? "invalid start byte" : "invalid continuation byte";
        } else {
            reason = "illegal multibyte sequence";
        }
        String message = String.format("'%s' codec can't decode byte 0x%02x in position %d: %s",
                pythonCodecName(encoding), bad, position, reason);
        return new TokenizerException(
                TokenizerException.Kind.SYNTAX_ERROR,
                message,
                0,
                -1,
                null,
                java.util.List.of(),
                new TokenizerException.ParseShape("SyntaxError", message, 0, -1, -1, -1, null));
    }

    /** The name a Python codec answers for itself, which is what its error message quotes. */
    private static String pythonCodecName(String encoding) {
        String n = encoding.toLowerCase(java.util.Locale.ROOT).replace('_', '-');
        switch (n) {
            case "utf-8":
            case "utf-8-sig":
            case "utf8":
            case "u8":
            case "utf":
                return "utf-8";
            case "ascii":
            case "us-ascii":
            case "646":
                return "ascii";
            default:
                return encoding.toLowerCase(java.util.Locale.ROOT).replace('-', '_');
        }
    }

    /**
     * {@code tokenize.detect_encoding} for the public reader, whose messages name no file.
     *
     * <p>The reader and the compiler ask the same question but answer it differently: this one
     * reports {@code encoding problem: utf-8} where the compiler names the cookie, and it reads
     * every line through UTF-8 before looking for a cookie, so a line that is not UTF-8 is refused
     * as a missing declaration rather than as a stray byte.
     */
    public static Detection detectForTokenize(byte[] source) {
        boolean bomFound = startsWithBom(source);
        byte[] data = bomFound
                ? java.util.Arrays.copyOfRange(source, 3, source.length)
                : source;
        byte[] first = readLine(data, 0);
        if (first.length == 0) {
            return new Detection("utf-8", data);
        }
        String firstText = tokenizeLine(first);
        String cookie = findTokenizeCookie(firstText, bomFound);
        if (cookie != null) {
            return new Detection(cookie.equals("utf-8-sig") ? "utf-8" : cookie, data);
        }
        if (!BLANK.matcher(firstText).lookingAt()) {
            return new Detection("utf-8", data);
        }
        byte[] second = readLine(data, first.length);
        if (second.length == 0) {
            return new Detection("utf-8", data);
        }
        String secondCookie = findTokenizeCookie(tokenizeLine(second), bomFound);
        String name = secondCookie == null ? "utf-8" : secondCookie;
        return new Detection(name.equals("utf-8-sig") ? "utf-8" : name, data);
    }

    /** Decodes bytes the way the tokenize iterator does: unreadable bytes become U+FFFD. */
    public static String decodeForTokenize(Detection detection) {
        Charset charset = charsetFor(detection.encoding());
        if (charset == null) {
            charset = StandardCharsets.UTF_8;
        }
        return new String(detection.data(), charset);
    }

    /** {@code tokenize.detect_encoding}'s line decode: text, or the missing-declaration refusal. */
    private static String tokenizeLine(byte[] line) {
        for (byte b : line) {
            if (b == 0) {
                throw encodingError("source code cannot contain null bytes");
            }
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(line)).toString();
        } catch (java.nio.charset.CharacterCodingException e) {
            throw encodingError("invalid or missing encoding declaration");
        }
    }

    private static String findTokenizeCookie(String line, boolean bomFound) {
        Matcher m = COOKIE.matcher(line);
        if (!m.find()) {
            return null;
        }
        String encoding = normalize(m.group(1));
        if (charsetFor(encoding) == null && !isUtf7(encoding)) {
            throw encodingError("unknown encoding: " + encoding);
        }
        if (bomFound) {
            if (!encoding.equals("utf-8")) {
                throw encodingError("encoding problem: utf-8");
            }
            encoding = "utf-8-sig";
        }
        return encoding;
    }

    /**
     * {@code _get_normal_name} from tokenize.py; additionally folds the {@code -sig} suffix away
     * because {@code tokenize()} reports {@code utf-8} for BOM input.
     */
    static String normalize(String origEnc) {
        String enc = origEnc.length() > 12 ? origEnc.substring(0, 12) : origEnc;
        enc = enc.toLowerCase().replace('_', '-');
        if (enc.equals("utf-8") || enc.startsWith("utf-8-")) {
            return "utf-8";
        }
        if (enc.equals("latin-1") || enc.equals("latin1") || enc.equals("latin")
                || enc.equals("iso-8859-1") || enc.equals("iso-latin-1")
                || enc.startsWith("latin-1-") || enc.startsWith("iso-8859-1-")
                || enc.startsWith("iso-latin-1-")) {
            return "iso-8859-1";
        }
        return origEnc;
    }

    private static String canonicalOutputName(String encoding) {
        return encoding.equals("utf-8-sig") ? "utf-8" : encoding;
    }

    private static String findCookie(byte[] line, boolean bomFound, int lineNumber) {
        Matcher m = COOKIE.matcher(latin1(line));
        if (!m.find()) {
            return null;
        }
        String encoding = normalize(m.group(1));
        if (bomFound) {
            // A BOM fixes the encoding; a cookie naming another one is refused before its lookup.
            if (!encoding.equals("utf-8")) {
                throw encodingProblem(encoding, line, lineNumber);
            }
            return "utf-8-sig";
        }
        if (encoding.toLowerCase(java.util.Locale.ROOT).endsWith("_codec")) {
            throw notTextEncoding(encoding);
        }
        if (charsetFor(encoding) == null && !isUtf7(encoding)) {
            throw unknownEncoding(encoding);
        }
        return encoding;
    }

    /** {@code encoding problem: %s with BOM}, spanning the cookie line. */
    private static TokenizerException encodingProblem(
            String encoding, byte[] line, int lineNumber) {
        String text = latin1(line);
        if (text.endsWith("\n")) {
            text = text.substring(0, text.length() - 1);
        }
        if (text.endsWith("\r")) {
            text = text.substring(0, text.length() - 1);
        }
        String message = "encoding problem: " + encoding + " with BOM";
        return new TokenizerException(
                TokenizerException.Kind.SYNTAX_ERROR,
                message,
                lineNumber,
                0,
                text,
                java.util.List.of(),
                new TokenizerException.ParseShape(
                        "SyntaxError", message, lineNumber, 0, lineNumber,
                        text.codePointCount(0, text.length()), text));
    }

    /** A codec name CPython refuses because it does not decode to text. */
    private static TokenizerException notTextEncoding(String encoding) {
        String message = "'" + encoding + "' is not a text encoding; "
                + "use codecs.decode() to handle arbitrary codecs";
        return new TokenizerException(
                TokenizerException.Kind.SYNTAX_ERROR,
                message,
                0,
                -1,
                null,
                java.util.List.of(),
                new TokenizerException.ParseShape("SyntaxError", message, 0, -1, -1, -1, null));
    }

    /** A cookie naming no codec; the reference reports it at line 0 with no text. */
    private static TokenizerException unknownEncoding(String encoding) {
        String message = "unknown encoding: " + encoding;
        return new TokenizerException(
                TokenizerException.Kind.SYNTAX_ERROR,
                message,
                0,
                -1,
                null,
                java.util.List.of(),
                new TokenizerException.ParseShape("SyntaxError", message, 0, -1, -1, -1, null));
    }

    private static TokenizerException encodingError(String message) {
        return new TokenizerException(TokenizerException.Kind.SYNTAX_ERROR, message, -1, -1, null,
                java.util.List.of());
    }

    private static boolean startsWithBom(byte[] source) {
        return source.length >= 3 && source[0] == BOM_UTF8[0] && source[1] == BOM_UTF8[1]
                && source[2] == BOM_UTF8[2];
    }

    /** One {@code readline()} over bytes: up to and including {@code \n}. */
    private static byte[] readLine(byte[] data, int from) {
        if (from >= data.length) {
            return new byte[0];
        }
        int end = from;
        while (end < data.length && data[end] != '\n') {
            end++;
        }
        if (end < data.length) {
            end++;
        }
        return java.util.Arrays.copyOfRange(data, from, end);
    }

    private static String latin1(byte[] bytes) {
        return new String(bytes, StandardCharsets.ISO_8859_1);
    }

    /** Whether a cookie names the UTF-7 family, which Java's charsets do not carry. */
    private static boolean isUtf7(String encoding) {
        String n = encoding.toLowerCase(java.util.Locale.ROOT).replace('_', '-');
        return n.equals("u7") || n.equals("utf-7") || n.equals("utf7");
    }

    /**
     * A UTF-7 source buffer, decoded the way the reference's pure-Python codec does it.
     *
     * <p>Direct characters stand for themselves; a {@code +} begins a run of base64 digits whose
     * bytes are UTF-16 code units, and a {@code -} closes the run (and is consumed). The run also
     * ends at any character outside the base64 alphabet. Only the shape a source file can contain
     * is handled: the decoder is stricter about stuttered shifts than the reference is.
     */
    private static String decodeUtf7(byte[] data) {
        StringBuilder out = new StringBuilder(data.length);
        int i = 0;
        while (i < data.length) {
            int b = data[i] & 0xFF;
            if (b == '+') {
                int j = i + 1;
                int bits = 0;
                int count = 0;
                java.io.ByteArrayOutputStream units = new java.io.ByteArrayOutputStream();
                while (j < data.length) {
                    int digit = base64Digit(data[j] & 0xFF);
                    if (digit < 0) {
                        break;
                    }
                    bits = (bits << 6) | digit;
                    count += 6;
                    if (count >= 8) {
                        count -= 8;
                        units.write((bits >> count) & 0xFF);
                    }
                    j++;
                }
                out.append(new String(
                        units.toByteArray(), java.nio.charset.StandardCharsets.UTF_16BE));
                if (j < data.length && data[j] == '-') {
                    j++;
                }
                i = j;
            } else {
                out.append((char) b);
                i++;
            }
        }
        return out.toString();
    }

    private static int base64Digit(int c) {
        if (c >= 'A' && c <= 'Z') {
            return c - 'A';
        }
        if (c >= 'a' && c <= 'z') {
            return c - 'a' + 26;
        }
        if (c >= '0' && c <= '9') {
            return c - '0' + 52;
        }
        if (c == '+') {
            return 62;
        }
        if (c == '/') {
            return 63;
        }
        return -1;
    }

    /**
     * Best-effort equivalent of {@code codecs.lookup}. Returns {@code null} for names CPython
     * rejects. Java's canonical names differ from Python's, so the reported name is always the
     * Python-normalized one, not {@link Charset#name()}.
     */
    static Charset charsetFor(String encoding) {
        String n = encoding.toLowerCase(java.util.Locale.ROOT).replace('_', '-');
        switch (n) {
            case "utf-8":
            case "utf-8-sig":
            case "utf8":
            case "u8":
            case "utf":
                return StandardCharsets.UTF_8;
            case "iso-8859-1":
            case "latin-1":
            case "iso-latin-1":
            case "latin1":
            case "8859":
            case "cp819":
            case "iso8859-1":
                return StandardCharsets.ISO_8859_1;
            case "ascii":
            case "us-ascii":
            case "646":
                return StandardCharsets.US_ASCII;
            case "utf-16":
            case "utf16":
                return StandardCharsets.UTF_16;
            case "utf-16-le":
            case "utf16-le":
                return StandardCharsets.UTF_16LE;
            case "utf-16-be":
            case "utf16-be":
                return StandardCharsets.UTF_16BE;
            case "utf-32":
            case "utf32":
                return Charset.forName("UTF-32");
            case "cp1252":
            case "windows-1252":
                return Charset.forName("windows-1252");
            case "cp1251":
            case "windows-1251":
                return Charset.forName("windows-1251");
            case "cp1250":
            case "windows-1250":
                return Charset.forName("windows-1250");
            case "cp437":
            case "cp850":
            case "cp852":
            case "cp866":
            case "cp932":
            case "cp936":
            case "cp949":
            case "cp950":
            case "koi8-r":
            case "koi8-u":
            case "mac-roman":
            case "macroman":
            case "gbk":
            case "gb2312":
            case "gb18030":
            case "big5":
            case "euc-jp":
            case "euc-kr":
            case "shift-jis":
            case "sjis":
            case "iso-8859-2":
            case "iso-8859-5":
            case "iso-8859-15":
                try {
                    return Charset.forName(n);
                } catch (RuntimeException e) {
                    return null;
                }
            default:
                try {
                    return Charset.forName(encoding);
                } catch (RuntimeException e) {
                    return null;
                }
        }
    }
}
