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
        return unescapeString(body, raw);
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
                    throw new IllegalArgumentException(
                            "bytes can only contain ASCII literal characters");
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
                    throw new IllegalArgumentException(
                            "bytes can only contain ASCII literal characters");
                }
                out.write(c);
                i++;
                continue;
            }
            int[] next = new int[1];
            int cp = escape(body, i, true, next);
            if (cp >= 0) {
                if (cp > 0xff) {
                    throw new IllegalArgumentException("bytes must be in range(0, 256)");
                }
                out.write(cp);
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
                int value = hex(body, i + 1, 2);
                next[0] = i + 3;
                return value;
            }
            case 'u':
            case 'U': {
                if (bytes) {
                    throw new IllegalArgumentException("invalid \\" + e + " escape in bytes literal");
                }
                int digits = e == 'u' ? 4 : 8;
                int value = hex(body, i + 1, digits);
                if (value > 0x10ffff) {
                    throw new IllegalArgumentException("illegal Unicode character");
                }
                next[0] = i + 1 + digits;
                return value;
            }
            case 'N': {
                if (bytes) {
                    throw new IllegalArgumentException("invalid \\N escape in bytes literal");
                }
                if (i + 1 >= body.length() || body.charAt(i + 1) != '{') {
                    throw new IllegalArgumentException("malformed \\N character escape");
                }
                int close = body.indexOf('}', i + 2);
                if (close < 0) {
                    throw new IllegalArgumentException("malformed \\N character escape");
                }
                String name = body.substring(i + 2, close);
                next[0] = close + 1;
                try {
                    return Character.codePointOf(name);
                } catch (IllegalArgumentException ex) {
                    throw new IllegalArgumentException("unknown Unicode character name " + name);
                }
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

    private static int hex(String body, int start, int digits) {
        if (start + digits > body.length()) {
            throw new IllegalArgumentException("truncated escape sequence");
        }
        int value = 0;
        for (int i = start; i < start + digits; i++) {
            int digit = Character.digit(body.charAt(i), 16);
            if (digit < 0) {
                throw new IllegalArgumentException("truncated escape sequence");
            }
            value = value * 16 + digit;
        }
        return value;
    }

    static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }
}
