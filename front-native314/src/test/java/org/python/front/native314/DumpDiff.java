package org.python.front.native314;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Compares two {@code ast.dump} strings and names the first field that differs.
 *
 * <p>A whole-string mismatch says only that something is wrong; the differential tests need to say
 * <em>where</em>. This reads the dump grammar — {@code Name(field=value, ...)}, lists, scalars — into
 * a small tree and walks both sides in lockstep, reporting a path such as
 * {@code Module.body[1].value.left.id}. The constructor text the AST seam writes has the same grammar,
 * so the same comparison explains a seam mismatch field by field.
 */
final class DumpDiff {

    private static final class Value {
        final String kind;          // node kind, or null
        final List<String> names;   // node field names, or null
        final List<Value> values;   // node field values, list items, or null
        final String atom;          // scalar text, or null

        private Value(String kind, List<String> names, List<Value> values, String atom) {
            this.kind = kind;
            this.names = names;
            this.values = values;
            this.atom = atom;
        }

        static Value node(String kind, List<String> names, List<Value> values) {
            return new Value(kind, names, values, null);
        }

        static Value list(List<Value> values) {
            return new Value(null, null, values, null);
        }

        static Value atom(String text) {
            return new Value(null, null, null, text);
        }
    }

    private final String text;
    private int index;

    private DumpDiff(String text) {
        this.text = text;
    }

    /** The first difference between the two dumps, or {@code null} when they are equal. */
    static String describe(String expected, String actual) {
        Value left = new DumpDiff(expected).value();
        Value right = new DumpDiff(actual).value();
        return diff(left, right, left.kind == null ? "value" : left.kind);
    }

    private static String diff(Value expected, Value actual, String path) {
        if (!Objects.equals(expected.kind, actual.kind)) {
            return path + ": node " + expected.kind + " vs " + actual.kind;
        }
        if (expected.kind != null) {
            if (!expected.names.equals(actual.names)) {
                return path + ": fields " + expected.names + " vs " + actual.names;
            }
            for (int i = 0; i < expected.names.size(); i++) {
                String difference = diff(
                        expected.values.get(i),
                        actual.values.get(i),
                        path + "." + expected.names.get(i));
                if (difference != null) {
                    return difference;
                }
            }
            return null;
        }
        if (expected.atom != null) {
            return expected.atom.equals(actual.atom)
                    ? null
                    : path + ": expected " + expected.atom + " but was " + actual.atom;
        }
        if (expected.values.size() != actual.values.size()) {
            return path + ": " + expected.values.size() + " items expected, "
                    + actual.values.size() + " produced";
        }
        for (int i = 0; i < expected.values.size(); i++) {
            String difference =
                    diff(expected.values.get(i), actual.values.get(i), path + "[" + i + "]");
            if (difference != null) {
                return difference;
            }
        }
        return null;
    }

    private Value value() {
        skipWhitespace();
        char c = text.charAt(index);
        if (c == '[') {
            return list();
        }
        if (Character.isJavaIdentifierStart(c)) {
            int start = index;
            while (index < text.length()
                    && Character.isJavaIdentifierPart(text.charAt(index))) {
                index++;
            }
            String name = text.substring(start, index);
            skipWhitespace();
            if (index < text.length()
                    && text.charAt(index) == '('
                    && Character.isUpperCase(name.charAt(0))) {
                return node(name);
            }
            index = start;
        }
        return Value.atom(atom());
    }

    private Value node(String kind) {
        expect('(');
        List<String> names = new ArrayList<>();
        List<Value> values = new ArrayList<>();
        skipWhitespace();
        if (text.charAt(index) == ')') {
            index++;
            return Value.node(kind, names, values);
        }
        while (true) {
            skipWhitespace();
            int start = index;
            while (index < text.length()
                    && Character.isJavaIdentifierPart(text.charAt(index))) {
                index++;
            }
            names.add(text.substring(start, index));
            skipWhitespace();
            expect('=');
            values.add(value());
            skipWhitespace();
            if (text.charAt(index) == ',') {
                index++;
                continue;
            }
            expect(')');
            return Value.node(kind, names, values);
        }
    }

    private Value list() {
        expect('[');
        List<Value> values = new ArrayList<>();
        skipWhitespace();
        if (text.charAt(index) == ']') {
            index++;
            return Value.list(values);
        }
        while (true) {
            values.add(value());
            skipWhitespace();
            if (text.charAt(index) == ',') {
                index++;
                continue;
            }
            expect(']');
            return Value.list(values);
        }
    }

    /** A scalar up to the next top-level comma or closing bracket, quotes and brackets balanced. */
    private String atom() {
        int start = index;
        int depth = 0;
        char quote = 0;
        while (index < text.length()) {
            char c = text.charAt(index);
            if (quote != 0) {
                if (c == '\\') {
                    index += 2;
                    continue;
                }
                if (c == quote) {
                    quote = 0;
                }
                index++;
                continue;
            }
            if (c == '\'' || c == '"') {
                quote = c;
                index++;
                continue;
            }
            if (c == '(' || c == '[') {
                depth++;
            } else if (c == ')' || c == ']') {
                if (depth == 0) {
                    break;
                }
                depth--;
            } else if (c == ',' && depth == 0) {
                break;
            }
            index++;
        }
        return text.substring(start, index).strip();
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
