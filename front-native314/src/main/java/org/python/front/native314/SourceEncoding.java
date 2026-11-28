package org.python.front.native314;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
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
     */
    public static Detection detect(byte[] source) {
        boolean bomFound = false;
        int offset = 0;
        String defaultEncoding = "utf-8";
        if (startsWithBom(source)) {
            bomFound = true;
            offset = 3;
            defaultEncoding = "utf-8";
        }
        byte[] data = offset == 0 ? source : java.util.Arrays.copyOfRange(source, offset, source.length);

        byte[] first = readLine(data, 0);
        if (first.length == 0) {
            return new Detection(defaultEncoding, data);
        }

        String cookieEncoding = findCookie(first, bomFound);
        if (cookieEncoding != null) {
            check(first, cookieEncoding);
            return new Detection(canonicalOutputName(cookieEncoding), data);
        }
        if (!BLANK.matcher(latin1(first)).lookingAt()) {
            check(first, defaultEncoding);
            return new Detection(defaultEncoding, data);
        }

        byte[] second = readLine(data, first.length);
        if (second.length == 0) {
            check(first, defaultEncoding);
            return new Detection(defaultEncoding, data);
        }
        String secondCookie = findCookie(second, bomFound);
        if (secondCookie != null) {
            check(concat(first, second), secondCookie);
            return new Detection(canonicalOutputName(secondCookie), data);
        }
        check(concat(first, second), defaultEncoding);
        return new Detection(defaultEncoding, data);
    }

    /**
     * Decodes byte input to compile it.
     *
     * <p>A source file is decoded strictly: a byte its encoding cannot read is a SyntaxError before
     * a single token is made, which is what the reference does — {@code _PyPegen_run_parser_from_file_pointer}
     * refuses the file rather than replacing the byte. (The {@code tokenize} module's byte input is
     * a different reader and does replace; that lives in the runtime.)
     */
    public static String decode(byte[] data, String encoding) {
        Charset charset = charsetFor(encoding);
        if (charset == null) {
            // detect() has already validated the name, so this is unreachable for detected encodings.
            charset = StandardCharsets.UTF_8;
        }
        CharsetDecoder decoder = charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        ByteBuffer input = ByteBuffer.wrap(data);
        CharBuffer chars = CharBuffer.allocate(
                (int) Math.ceil(data.length * (double) decoder.maxCharsPerByte()) + 1);
        CoderResult decoded = decoder.decode(input, chars, true);
        if (decoded.isError()) {
            throw refuseDecoding(data, encoding, input.position());
        }
        CoderResult flushed = decoder.flush(chars);
        if (flushed.isError()) {
            throw refuseDecoding(data, encoding, data.length);
        }
        chars.flip();
        return chars.toString();
    }

    /** The SyntaxError a byte no codec can read earns, pointing at its line. */
    private static TokenizerException refuseDecoding(byte[] data, String encoding, int badAt) {
        int at = Math.min(Math.max(badAt, 0), Math.max(data.length - 1, 0));
        int line = 1;
        for (int index = 0; index < at; index++) {
            if (data[index] == '\n') {
                line++;
            }
        }
        String hex = String.format("%02X", data.length == 0 ? 0 : data[at] & 0xFF);
        return encodingError(
                "'"
                        + encoding
                        + "' codec can't decode byte 0x"
                        + hex
                        + " in position "
                        + at
                        + " (line "
                        + line
                        + ")");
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

    private static String findCookie(byte[] line, boolean bomFound) {
        Matcher m = COOKIE.matcher(latin1(line));
        if (!m.find()) {
            return null;
        }
        String encoding = normalize(m.group(1));
        if (charsetFor(encoding) == null) {
            throw encodingError("unknown encoding: " + encoding);
        }
        if (bomFound) {
            if (!encoding.equals("utf-8")) {
                throw encodingError("encoding problem: utf-8");
            }
            encoding += "-sig";
        }
        return encoding;
    }

    private static void check(byte[] line, String encoding) {
        for (byte b : line) {
            if (b == 0) {
                throw encodingError("source code cannot contain null bytes");
            }
        }
        Charset charset = charsetFor(encoding);
        if (charset == null) {
            throw encodingError("unknown encoding: " + encoding);
        }
        CharsetDecoder decoder = charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            decoder.decode(ByteBuffer.wrap(line));
        } catch (CharacterCodingException e) {
            throw encodingError("invalid or missing encoding declaration");
        }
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

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = java.util.Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    private static String latin1(byte[] bytes) {
        return new String(bytes, StandardCharsets.ISO_8859_1);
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
