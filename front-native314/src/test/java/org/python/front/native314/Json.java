package org.python.front.native314;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Just enough JSON to read the reference records the tests compare against.
 *
 * <p>The generator writes one flat object per file, but the differential tests compare field by
 * field and therefore need to separate the record from its string. Numbers keep their source text,
 * because the comparison is about the value the reference printed — {@code -1} and {@code -1.0} are
 * different answers from {@code SyntaxError}.
 */
final class Json {

    /** A number exactly as the reference wrote it. */
    record Num(String text) {
        @Override
        public String toString() {
            return text;
        }
    }

    private final String text;
    private int index;

    private Json(String text) {
        this.text = text;
    }

    static Object parse(String text) {
        Json json = new Json(text);
        Object value = json.value();
        json.skipWhitespace();
        if (json.index != text.length()) {
            throw new IllegalArgumentException(
                    "trailing characters at " + json.index + " in " + text);
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> object(String text) {
        Object value = parse(text.strip());
        if (!(value instanceof Map)) {
            throw new IllegalArgumentException("expected an object: " + text);
        }
        return (Map<String, Object>) value;
    }

    private Object value() {
        skipWhitespace();
        char c = text.charAt(index);
        return switch (c) {
            case '{' -> objectValue();
            case '[' -> arrayValue();
            case '"' -> stringValue();
            case 't' -> literal("true", Boolean.TRUE);
            case 'f' -> literal("false", Boolean.FALSE);
            case 'n' -> literal("null", null);
            default -> numberValue();
        };
    }

    private Map<String, Object> objectValue() {
        index++; // {
        Map<String, Object> map = new LinkedHashMap<>();
        skipWhitespace();
        if (text.charAt(index) == '}') {
            index++;
            return map;
        }
        while (true) {
            skipWhitespace();
            String key = stringValue();
            skipWhitespace();
            expect(':');
            map.put(key, value());
            skipWhitespace();
            if (text.charAt(index) == ',') {
                index++;
                continue;
            }
            expect('}');
            return map;
        }
    }

    private List<Object> arrayValue() {
        index++; // [
        List<Object> list = new ArrayList<>();
        skipWhitespace();
        if (text.charAt(index) == ']') {
            index++;
            return list;
        }
        while (true) {
            list.add(value());
            skipWhitespace();
            if (text.charAt(index) == ',') {
                index++;
                continue;
            }
            expect(']');
            return list;
        }
    }

    private String stringValue() {
        expect('"');
        StringBuilder sb = new StringBuilder();
        while (true) {
            char c = text.charAt(index++);
            if (c == '"') {
                return sb.toString();
            }
            if (c != '\\') {
                sb.append(c);
                continue;
            }
            char escape = text.charAt(index++);
            switch (escape) {
                case '"' -> sb.append('"');
                case '\\' -> sb.append('\\');
                case '/' -> sb.append('/');
                case 'b' -> sb.append('\b');
                case 'f' -> sb.append('\f');
                case 'n' -> sb.append('\n');
                case 'r' -> sb.append('\r');
                case 't' -> sb.append('\t');
                case 'u' -> {
                    sb.append((char) Integer.parseInt(text.substring(index, index + 4), 16));
                    index += 4;
                }
                default -> throw new IllegalArgumentException("bad escape \\" + escape);
            }
        }
    }

    private Object numberValue() {
        int start = index;
        while (index < text.length() && "+-0123456789.eE".indexOf(text.charAt(index)) >= 0) {
            index++;
        }
        return new Num(text.substring(start, index));
    }

    private Object literal(String word, Object value) {
        if (!text.startsWith(word, index)) {
            throw new IllegalArgumentException("expected " + word + " at " + index);
        }
        index += word.length();
        return value;
    }

    private void expect(char expected) {
        if (text.charAt(index) != expected) {
            throw new IllegalArgumentException(
                    "expected '" + expected + "' at " + index + " in " + text);
        }
        index++;
    }

    private void skipWhitespace() {
        while (index < text.length() && Character.isWhitespace(text.charAt(index))) {
            index++;
        }
    }
}
