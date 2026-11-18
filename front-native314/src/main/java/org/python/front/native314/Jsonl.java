package org.python.front.native314;

/**
 * Serializes tokenizer results to JSON Lines so they can be compared byte-for-byte with the
 * reference produced by {@code tools/generate_expected.py}.
 *
 * <p>The escaping mirrors CPython's {@code json.dumps(..., ensure_ascii=True)}: quotes,
 * backslashes and C0 controls are escaped, everything at or above U+007F is written as a
 * {@code \\uXXXX} escape (surrogate pairs included), and no other whitespace is emitted.
 */
final class Jsonl {

    private Jsonl() {
    }

    static String token(Token token) {
        StringBuilder sb = new StringBuilder(64);
        sb.append("{\"type\":").append(quote(Tokens.name(token.type())));
        sb.append(",\"string\":").append(quote(token.string()));
        sb.append(",\"start\":").append(position(token.startRow(), token.startCol()));
        sb.append(",\"end\":").append(position(token.endRow(), token.endCol()));
        sb.append(",\"line\":").append(quote(token.line()));
        sb.append('}');
        return sb.toString();
    }

    static String error(TokenizerException error) {
        StringBuilder sb = new StringBuilder(64);
        sb.append("{\"error\":{\"type\":").append(quote(error.typeName()));
        sb.append(",\"message\":").append(quote(error.getMessage()));
        // -1 marks "no location"; CPython leaves those attributes as None.
        sb.append(",\"row\":").append(error.row() < 0 ? "null" : Integer.toString(error.row()));
        sb.append(",\"offset\":")
                .append(error.offset() < 0 ? "null" : Integer.toString(error.offset()));
        sb.append(",\"text\":").append(error.text() == null ? "null" : quote(error.text()));
        sb.append("}}");
        return sb.toString();
    }

    static String ast(Ast tree) {
        return "{\"dump\":" + quote(tree.dump()) + "}";
    }

    static String parseError(ParseError error) {
        StringBuilder sb = new StringBuilder(96);
        sb.append("{\"error\":{\"type\":").append(quote(error.typeName()));
        sb.append(",\"message\":").append(quote(error.msg()));
        sb.append(",\"lineno\":").append(error.lineno());
        sb.append(",\"offset\":").append(error.offset());
        sb.append(",\"end_lineno\":").append(error.endLineno());
        sb.append(",\"end_offset\":").append(error.endOffset());
        sb.append(",\"text\":").append(error.text() == null ? "null" : quote(error.text()));
        sb.append("}}");
        return sb.toString();
    }

    private static String position(int row, int col) {
        return "[" + row + "," + col + "]";
    }

    static String quote(String value) {
        StringBuilder sb = new StringBuilder(value.length() + 2);
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            switch (ch) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\b':
                    sb.append("\\b");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\f':
                    sb.append("\\f");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                default:
                    if (ch < 0x20 || ch >= 0x7f) {
                        sb.append(String.format("\\u%04x", (int) ch));
                    } else {
                        sb.append(ch);
                    }
                    break;
            }
        }
        sb.append('"');
        return sb.toString();
    }
}
