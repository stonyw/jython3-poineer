package org.python.front.native314;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Decodes Python string literals the way {@code Parser/string_parser.c} does.
 *
 * <p>A string token carries its prefix ({@code r}, {@code b}, {@code u} and combinations) and its
 * quote character(s). This class produces either a {@link String} or a {@code byte[]} plus the
 * {@code kind} field used by {@code ast.Constant}.
 */
final class Literal {

    private Literal() {
    }

    /** Decoded literal value and its ASDL {@code kind} (only {@code "u"} survives in 3.14). */
    record Value(Object value, String kind) {
    }

    /**
     * A failure the reference reports through the unicode escape codec rather than as a bare
     * {@code invalid syntax}.
     *
     * <p>{@code start} and {@code end} are the positions the reference prints: the escape's
     * backslash and the last character the decoder consumed before it gave up. The reference words
     * them that way — {@code '\x1'} spans {@code 0-2} while {@code '\xzz'} spans {@code 0-1} — and
     * {@link #position} carries the tokenizer's spelling of non-ASCII characters into the count.
     */
    static final class Decode extends IllegalArgumentException {

        /** Which wording the parser uses for the failure. */
        enum Kind {
            /** {@code (unicode error) 'unicodeescape' codec ...} for a {@code str} literal. */
            UNICODE,
            /** {@code (value error) invalid \\x escape at position N} for a {@code bytes} literal. */
            VALUE,
            /** A message with no codec wrapper and no positions. */
            PLAIN
        }

        final Kind kind;
        final String detail;
        final int start;
        final int end;

        private Decode(Kind kind, String detail, int start, int end) {
            super(detail);
            this.kind = kind;
            this.detail = detail;
            this.start = start;
            this.end = end;
        }

        static Decode unicode(int start, int end, String detail) {
            return new Decode(Kind.UNICODE, detail, start, end);
        }

        static Decode value(int start) {
            return new Decode(Kind.VALUE, "invalid \\x escape", start, start);
        }

        static Decode plain(String message) {
            return new Decode(Kind.PLAIN, message, -1, -1);
        }
    }

    /**
     * Decodes a whole {@code STRING} token, including prefix and quotes.
     *
     * @throws IllegalArgumentException when the literal is not representable (the reference would
     *         raise {@code SyntaxError} while compiling the literal)
     */
    static Value parse(String tokenText) {
        int quoteIndex = 0;
        while (quoteIndex < tokenText.length()
                && tokenText.charAt(quoteIndex) != '\''
                && tokenText.charAt(quoteIndex) != '"') {
            quoteIndex++;
        }
        String prefix = tokenText.substring(0, quoteIndex).toLowerCase();
        char quote = tokenText.charAt(quoteIndex);
        int quoteLength = tokenText.startsWith(String.valueOf(quote).repeat(3), quoteIndex) ? 3 : 1;
        int bodyStart = quoteIndex + quoteLength;
        int bodyEnd = tokenText.length() - quoteLength;
        String body = tokenText.substring(bodyStart, Math.max(bodyStart, bodyEnd));

        boolean raw = prefix.indexOf('r') >= 0;
        boolean bytes = prefix.indexOf('b') >= 0;
        String kind = !bytes && prefix.indexOf('u') >= 0 ? "u" : null;

        if (bytes) {
            return new Value(unescapeBytes(body, raw), null);
        }
        return new Value(unescapeString(body, raw), kind);
    }

    /** Decodes the text of a f-string {@code FSTRING_MIDDLE} token. */
    static String decodeMiddle(String body, boolean raw) {
        // The tokenizer re-joins doubled braces into the token; CPython keeps "{{"/"}}" as a
        // one-character literal when the tokenizer hands them over untouched.
        if (body.equals("{{") || body.equals("}}")) {
            return body.substring(0, 1);
        }
        if (!raw && endsWithLoneBackslash(body)) {
            // A `\{` escape leaves the backslash at the end of the middle part; the reference
            // keeps it literally (after warning) instead of treating it as a truncated escape.
            return unescapeString(body.substring(0, body.length() - 1), false) + "\\";
        }
        return unescapeString(body, raw);
    }

    private static boolean endsWithLoneBackslash(String body) {
        int count = 0;
        for (int i = body.length() - 1; i >= 0 && body.charAt(i) == '\\'; i--) {
            count++;
        }
        return count % 2 == 1;
    }

    // ------------------------------------------------------------------ str

    static String unescapeString(String body, boolean raw) {
        if (raw || body.indexOf('\\') < 0) {
            return body;
        }
        StringBuilder out = new StringBuilder(body.length());
        int i = 0;
        while (i < body.length()) {
            char c = body.charAt(i);
            if (c != '\\') {
                out.append(c);
                i++;
                continue;
            }
            int[] next = new int[1];
            int cp = escape(body, i, false, next);
            if (cp >= 0) {
                out.appendCodePoint(cp);
            } else if (cp <= -2) {
                out.append('\\').append((char) (-2 - cp));
            }
            i = next[0];
        }
        return out.toString();
    }

    static byte[] unescapeBytes(String body, boolean raw) {
        if (raw) {
            byte[] out = new byte[body.length()];
            for (int i = 0; i < body.length(); i++) {
                char c = body.charAt(i);
                if (c > 0x7f) {
                    throw Decode.plain("bytes can only contain ASCII literal characters");
                }
                out[i] = (byte) c;
            }
            return out;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(body.length());
        int i = 0;
        while (i < body.length()) {
            char c = body.charAt(i);
            if (c != '\\') {
                if (c > 0x7f) {
                    throw Decode.plain("bytes can only contain ASCII literal characters");
                }
                out.write(c);
                i++;
                continue;
            }
            int[] next = new int[1];
            int cp = escape(body, i, true, next);
            if (cp >= 0) {
                // An octal escape may reach 0o777; the reference keeps its low byte rather than
                // refusing the literal, and warns that the spelling is going away.
                out.write(cp > 0xff ? cp & 0xff : cp);
            } else if (cp <= -2) {
                out.write('\\');
                out.write(-2 - cp);
            }
            i = next[0];
        }
        return out.toByteArray();
    }

    /**
     * Consumes one backslash escape starting at {@code start} (which points at the backslash).
     * Returns the code point to append, or {@code -1} when the escape produces no character
     * (line continuation). {@code next[0]} receives the index after the escape.
     */
    private static int escape(String body, int start, boolean bytes, int[] next) {
        int i = start + 1;
        if (i >= body.length()) {
            throw new IllegalArgumentException("unexpected end of string literal");
        }
        char e = body.charAt(i);
        switch (e) {
            case '\n':
                next[0] = i + 1;
                return -1;
            case '\r':
                next[0] = i + 1 < body.length() && body.charAt(i + 1) == '\n' ? i + 2 : i + 1;
                return -1;
            case '\\':
            case '\'':
            case '"':
                next[0] = i + 1;
                return e;
            case 'a':
                next[0] = i + 1;
                return 0x07;
            case 'b':
                next[0] = i + 1;
                return 0x08;
            case 'f':
                next[0] = i + 1;
                return 0x0c;
            case 'n':
                next[0] = i + 1;
                return '\n';
            case 'r':
                next[0] = i + 1;
                return '\r';
            case 't':
                next[0] = i + 1;
                return '\t';
            case 'v':
                next[0] = i + 1;
                return 0x0b;
            case 'x': {
                int value = 0;
                int last = i;
                for (int k = 1; k <= 2; k++) {
                    int at = i + k;
                    int digit = at < body.length() ? Character.digit(body.charAt(at), 16) : -1;
                    if (digit < 0) {
                        if (bytes) {
                            throw Decode.value(position(body, start));
                        }
                        throw Decode.unicode(position(body, start), position(body, last),
                                "truncated \\xXX escape");
                    }
                    value = value * 16 + digit;
                    last = at;
                }
                next[0] = i + 3;
                return value;
            }
            case 'u':
            case 'U': {
                if (bytes) {
                    // The reference treats this as an unknown escape in a bytes literal: it warns
                    // and keeps the backslash rather than refusing the literal.
                    next[0] = i + 1;
                    return -2 - e;
                }
                int digits = e == 'u' ? 4 : 8;
                long value = 0;
                int last = i;
                for (int k = 1; k <= digits; k++) {
                    int at = i + k;
                    int digit = at < body.length() ? Character.digit(body.charAt(at), 16) : -1;
                    if (digit < 0) {
                        throw Decode.unicode(position(body, start), position(body, last),
                                "truncated \\" + e + (e == 'u' ? "XXXX" : "XXXXXXXX") + " escape");
                    }
                    value = value * 16 + digit;
                    last = at;
                }
                if (value > 0x10ffff) {
                    throw Decode.unicode(position(body, start), position(body, last),
                            "illegal Unicode character");
                }
                next[0] = i + 1 + digits;
                return (int) value;
            }
            case 'N': {
                if (bytes) {
                    next[0] = i + 1;
                    return -2 - e;
                }
                if (i + 1 >= body.length()) {
                    throw Decode.unicode(position(body, start), position(body, i),
                            "malformed \\N character escape");
                }
                if (body.charAt(i + 1) != '{') {
                    throw Decode.unicode(position(body, start), position(body, i + 1),
                            "malformed \\N character escape");
                }
                int close = body.indexOf('}', i + 2);
                if (close < 0) {
                    throw Decode.unicode(position(body, start), position(body, body.length() - 1),
                            "malformed \\N character escape");
                }
                String name = body.substring(i + 2, close);
                if (name.isEmpty()) {
                    throw Decode.unicode(position(body, start), position(body, close - 1),
                            "malformed \\N character escape");
                }
                next[0] = close + 1;
                int codePoint = org.python.core.UnicodeNames.codePointOf(name);
                if (codePoint < 0) {
                    throw Decode.unicode(position(body, start), position(body, close),
                            "unknown Unicode character name");
                }
                return codePoint;
            }
            default:
                if (e >= '0' && e <= '7') {
                    int value = e - '0';
                    int consumed = 1;
                    while (consumed < 3 && i + consumed < body.length()) {
                        char d = body.charAt(i + consumed);
                        if (d < '0' || d > '7') {
                            break;
                        }
                        value = value * 8 + (d - '0');
                        consumed++;
                    }
                    next[0] = i + consumed;
                    return value;
                }
                // Unknown escape: the backslash is preserved.
                next[0] = i + 1;
                return -2 - e;
        }
    }

    /**
     * Where the reference reports a body index in a decoding failure.
     *
     * <p>Its tokenizer hands the decoder a form in which every non-ASCII character occupies a
     * ten-character {@code \UXXXXXXXX} spelling, so a literal {@code é} ahead of the failing escape
     * shifts the reported positions by nine. Counting code points and adding that shift reproduces
     * the arithmetic exactly.
     */
    private static int position(String body, int charIndex) {
        int index = Math.min(charIndex, body.length());
        int codePoints = body.codePointCount(0, index);
        int shift = 0;
        for (int i = 0; i < index; ) {
            int codePoint = body.codePointAt(i);
            if (codePoint > 0x7f) {
                shift += 9;
            }
            i += Character.charCount(codePoint);
        }
        return codePoints + shift;
    }

    static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }
}
