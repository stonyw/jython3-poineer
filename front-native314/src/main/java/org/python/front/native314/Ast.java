package org.python.front.native314;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A generic AST node whose field order, attribute list and textual rendering match
 * {@code ast.dump(tree, include_attributes=True)} on CPython 3.14.
 *
 * <p>The node kinds and field names come from {@code Parser/Python.asdl}. Fields are stored in
 * ASDL order; optional fields whose value is {@code null} and empty list fields are omitted from
 * the dump exactly like {@code ast.dump(show_empty=False)} does. Attributes ({@code lineno},
 * {@code col_offset}, {@code end_lineno}, {@code end_col_offset}) are printed after the fields.
 */
public final class Ast {

    /** Sentinel for {@code Constant(value=Ellipsis)}. */
    public static final Object ELLIPSIS = new Object() {
        @Override
        public String toString() {
            return "Ellipsis";
        }
    };

    /** Complex constant, rendered like CPython's {@code repr(complex)}. */
    public record Complex(double real, double imag) {
    }

    /** A tuple constant; only {@code Constant.value} holds one, and its items are constants. */
    public record TupleConstant(List<Object> items) {
    }

    /** A frozenset constant; only {@code Constant.value} holds one, and its items are constants. */
    public record FrozenSetConstant(List<Object> items) {
    }

    private static final Set<String> STMT_KINDS = Set.of(
            "FunctionDef", "AsyncFunctionDef", "ClassDef", "Return", "Delete", "Assign", "TypeAlias",
            "AugAssign", "AnnAssign", "For", "AsyncFor", "While", "If", "With", "AsyncWith", "Match",
            "Raise", "Try", "TryStar", "Assert", "Import", "ImportFrom", "Global", "Nonlocal", "Expr",
            "Pass", "Break", "Continue");

    private static final Set<String> EXPR_KINDS = Set.of(
            "BoolOp", "NamedExpr", "BinOp", "UnaryOp", "Lambda", "IfExp", "Dict", "Set", "ListComp",
            "SetComp", "DictComp", "GeneratorExp", "Await", "Yield", "YieldFrom", "Compare", "Call",
            "FormattedValue", "Interpolation", "JoinedStr", "TemplateStr", "Constant", "Attribute",
            "Subscript", "Starred", "Name", "List", "Tuple", "Slice");

    private static final Set<String> PATTERN_KINDS = Set.of(
            "MatchValue", "MatchSingleton", "MatchSequence", "MatchMapping", "MatchClass", "MatchStar",
            "MatchAs", "MatchOr");

    private static final Set<String> TYPE_PARAM_KINDS = Set.of("TypeVar", "ParamSpec", "TypeVarTuple");

    private static final Set<String> POSITIONAL_KINDS = Set.of(
            "ExceptHandler", "arg", "keyword", "alias");

    static boolean isStatementKind(String kind) {
        return STMT_KINDS.contains(kind);
    }

    static boolean isExpressionKind(String kind) {
        return EXPR_KINDS.contains(kind);
    }

    static boolean isPatternKind(String kind) {
        return PATTERN_KINDS.contains(kind);
    }

    private final String kind;
    private final String[] names;
    private final Object[] values;
    private int lineno = -1;
    private int colOffset;
    private int endLineno = -1;
    private int endColOffset;
    private boolean hasPosition;

    private Ast(String kind, String[] names, Object[] values) {
        this.kind = kind;
        this.names = names;
        this.values = values;
    }

    /** Builds a node from alternating {@code name, value} pairs in ASDL order. */
    public static Ast node(String kind, Object... pairs) {
        if (pairs.length % 2 != 0) {
            throw new IllegalArgumentException("field list must be name/value pairs: " + kind);
        }
        String[] names = new String[pairs.length / 2];
        Object[] values = new Object[pairs.length / 2];
        for (int i = 0; i < pairs.length; i += 2) {
            names[i / 2] = (String) pairs[i];
            values[i / 2] = pairs[i + 1];
        }
        return new Ast(kind, names, values);
    }

    /** Builds a node with no fields (contexts, operators, {@code Pass}, ...). */
    public static Ast node(String kind) {
        return new Ast(kind, new String[0], new Object[0]);
    }

    /**
     * Attaches source attributes. Columns are UTF-8 byte offsets; all four attributes are printed.
     */
    public Ast at(int row, int col, int endRow, int endCol) {
        this.lineno = row;
        this.colOffset = col;
        this.endLineno = endRow;
        this.endColOffset = endCol;
        this.hasPosition = true;
        return this;
    }

    public String kind() {
        return kind;
    }

    /** Replaces one field value (used to switch an expression's context to Store/Del). */
    public Ast set(String name, Object value) {
        for (int i = 0; i < names.length; i++) {
            if (names[i].equals(name)) {
                values[i] = value;
                return this;
            }
        }
        throw new IllegalArgumentException("no field " + name + " on " + kind);
    }

    public Object field(String name) {
        for (int i = 0; i < names.length; i++) {
            if (names[i].equals(name)) {
                return values[i];
            }
        }
        return null;
    }

    /** The ASDL field count, for the preprocessor's generic walk. */
    public int fieldCount() {
        return names.length;
    }

    public String fieldName(int index) {
        return names[index];
    }

    public Object fieldValue(int index) {
        return values[index];
    }

    public void setFieldValue(int index, Object value) {
        values[index] = value;
    }

    /** Copies the source attributes of {@code other} onto this node, returning this node. */
    public Ast at(Ast other) {
        if (other.hasPosition) {
            this.lineno = other.lineno;
            this.colOffset = other.colOffset;
            this.endLineno = other.endLineno;
            this.endColOffset = other.endColOffset;
            this.hasPosition = true;
        }
        return this;
    }

    public int lineno() {
        return lineno;
    }

    public int colOffset() {
        return colOffset;
    }

    public int endLineno() {
        return endLineno;
    }

    public int endColOffset() {
        return endColOffset;
    }

    public boolean hasPosition() {
        return hasPosition;
    }

    /** {@code ast.dump(node, include_attributes=True)}. */
    public String dump() {
        StringBuilder sb = new StringBuilder();
        dump(sb);
        return sb.toString();
    }

    /**
     * The node as the constructor expression that rebuilds it in {@code _ast}.
     *
     * <p>{@link #dump()} omits the optional fields the parser set to {@code None} and the lists it
     * set empty, because that is what {@code ast.dump(show_empty=False)} prints. A rebuilt node
     * would then lack those fields rather than hold {@code None}, so the seam's text carries every
     * field of the node, in ASDL order, followed by the attributes:
     * {@code Constant(value=1, kind=None, lineno=1, col_offset=0, end_lineno=1, end_col_offset=1)}.
     *
     * <p>The rendering follows {@code Cpython314Compiler}'s driver: a float that has no literal is
     * written as the arithmetic that produces it — {@code 1e999} for infinity and
     * {@code (1e999-1e999)} for NaN — and every other value uses Python's {@code repr}.
     */
    public String constructorText() {
        StringBuilder sb = new StringBuilder();
        constructorText(sb);
        return sb.toString();
    }

    private void constructorText(StringBuilder sb) {
        sb.append(kind).append('(');
        for (int i = 0; i < names.length; i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(names[i]).append('=');
            constructorValue(sb, values[i]);
        }
        if (includeAttributes() && hasPosition) {
            if (names.length > 0) {
                sb.append(", ");
            }
            sb.append("lineno=").append(lineno)
                    .append(", col_offset=").append(colOffset)
                    .append(", end_lineno=").append(endLineno)
                    .append(", end_col_offset=").append(endColOffset);
        }
        sb.append(')');
    }

    private static void constructorValue(StringBuilder sb, Object value) {
        if (value == null) {
            sb.append("None");
        } else if (value instanceof Ast ast) {
            ast.constructorText(sb);
        } else if (value instanceof List<?> list) {
            sb.append('[');
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                constructorValue(sb, list.get(i));
            }
            sb.append(']');
        } else if (value instanceof String s) {
            sb.append(strRepr(s));
        } else if (value instanceof byte[] bytes) {
            sb.append(bytesRepr(bytes));
        } else if (value instanceof Double d) {
            sb.append(constructorFloat(d));
        } else if (value instanceof BigInteger big) {
            sb.append(big.toString());
        } else if (value instanceof Integer || value instanceof Long) {
            sb.append(value);
        } else if (value instanceof Boolean b) {
            sb.append(b ? "True" : "False");
        } else if (value instanceof Complex c) {
            sb.append(complexRepr(c));
        } else if (value instanceof TupleConstant tuple) {
            constructorSequence(sb, tuple.items(), '(', ')');
        } else if (value instanceof FrozenSetConstant set) {
            sb.append("frozenset(");
            constructorSequence(sb, set.items(), '{', '}');
            sb.append(')');
        } else if (value == ELLIPSIS) {
            sb.append("Ellipsis");
        } else {
            throw new IllegalStateException("cannot write " + value.getClass());
        }
    }

    /** A tuple or frozenset body: comma separated, with the one-item tuple's trailing comma. */
    private static void constructorSequence(StringBuilder sb, List<Object> items, char open, char close) {
        sb.append(open);
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            constructorValue(sb, items.get(i));
        }
        if (open == '(' && items.size() == 1) {
            sb.append(',');
        }
        sb.append(close);
    }

    private static String constructorFloat(double value) {
        if (Double.isNaN(value)) {
            return "(1e999-1e999)";
        }
        if (value == Double.POSITIVE_INFINITY) {
            return "1e999";
        }
        if (value == Double.NEGATIVE_INFINITY) {
            return "-1e999";
        }
        return floatRepr(value);
    }

    /** Fields whose type is required-but-nullable, so {@code None} is a value, not "absent". */
    private static boolean alwaysShown(String kind, String field) {
        return (kind.equals("Constant") || kind.equals("MatchSingleton")) && field.equals("value");
    }

    private void dump(StringBuilder sb) {
        sb.append(kind).append('(');
        boolean first = true;
        for (int i = 0; i < names.length; i++) {
            Object value = values[i];
            if (value == null && !alwaysShown(kind, names[i])) {
                continue;
            }
            if (value instanceof List<?> list && list.isEmpty()) {
                continue;
            }
            if (!first) {
                sb.append(", ");
            }
            first = false;
            sb.append(names[i]).append('=');
            dumpValue(sb, value);
        }
        if (includeAttributes() && hasPosition) {
            if (!first) {
                sb.append(", ");
            }
            first = false;
            sb.append("lineno=").append(lineno)
                    .append(", col_offset=").append(colOffset)
                    .append(", end_lineno=").append(endLineno)
                    .append(", end_col_offset=").append(endColOffset);
        }
        sb.append(')');
    }

    private boolean includeAttributes() {
        if (kind.equals("TypeIgnore")) {
            return false;
        }
        return STMT_KINDS.contains(kind) || EXPR_KINDS.contains(kind) || PATTERN_KINDS.contains(kind)
                || TYPE_PARAM_KINDS.contains(kind) || POSITIONAL_KINDS.contains(kind);
    }

    private static void dumpValue(StringBuilder sb, Object value) {
        if (value == null) {
            sb.append("None");
        } else if (value instanceof Ast ast) {
            ast.dump(sb);
        } else if (value instanceof List<?> list) {
            sb.append('[');
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                dumpValue(sb, list.get(i));
            }
            sb.append(']');
        } else if (value instanceof String s) {
            sb.append(strRepr(s));
        } else if (value instanceof byte[] bytes) {
            sb.append(bytesRepr(bytes));
        } else if (value instanceof Double d) {
            sb.append(floatRepr(d));
        } else if (value instanceof BigInteger big) {
            sb.append(big.toString());
        } else if (value instanceof Integer || value instanceof Long) {
            sb.append(value);
        } else if (value instanceof Boolean b) {
            sb.append(b ? "True" : "False");
        } else if (value instanceof Complex c) {
            sb.append(complexRepr(c));
        } else if (value instanceof TupleConstant tuple) {
            dumpSequence(sb, tuple.items(), '(', ')');
        } else if (value instanceof FrozenSetConstant set) {
            sb.append("frozenset(");
            dumpSequence(sb, set.items(), '{', '}');
            sb.append(')');
        } else if (value == ELLIPSIS) {
            sb.append("Ellipsis");
        } else {
            throw new IllegalStateException("cannot dump " + value.getClass());
        }
    }

    private static void dumpSequence(StringBuilder sb, List<Object> items, char open, char close) {
        sb.append(open);
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            dumpValue(sb, items.get(i));
        }
        if (open == '(' && items.size() == 1) {
            sb.append(',');
        }
        sb.append(close);
    }

    // ---------------------------------------------------------------- repr()

    /** Python {@code repr(str)}. */
    static String strRepr(String s) {
        char quote = '\'';
        if (s.indexOf('\'') >= 0 && s.indexOf('"') < 0) {
            quote = '"';
        }
        StringBuilder sb = new StringBuilder();
        sb.append(quote);
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            escape(sb, cp, quote, false);
        }
        return sb.append(quote).toString();
    }

    /** Python {@code repr(bytes)}. */
    static String bytesRepr(byte[] bytes) {
        StringBuilder sb = new StringBuilder("b'");
        for (byte b : bytes) {
            int v = b & 0xff;
            switch (v) {
                case '\\' -> sb.append("\\\\");
                case '\'' -> sb.append("\\'");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (v >= 0x20 && v < 0x7f) {
                        sb.append((char) v);
                    } else {
                        sb.append(String.format("\\x%02x", v));
                    }
                }
            }
        }
        return sb.append('\'').toString();
    }

    private static void escape(StringBuilder sb, int cp, char quote, boolean raw) {
        switch (cp) {
            case '\\' -> sb.append("\\\\");
            case '\n' -> sb.append("\\n");
            case '\r' -> sb.append("\\r");
            case '\t' -> sb.append("\\t");
            default -> {
                if (cp == quote) {
                    sb.append('\\').append(quote);
                } else if (cp < 0x20 || cp == 0x7f) {
                    sb.append(String.format("\\x%02x", cp));
                } else if (cp < 0x7f) {
                    sb.append((char) cp);
                } else if (Character.isDefined(cp) && !Character.isISOControl(cp)
                        && Character.getType(cp) != Character.UNASSIGNED
                        && Character.getType(cp) != Character.PRIVATE_USE
                        && !Character.isSurrogate((char) cp)) {
                    sb.appendCodePoint(cp);
                } else if (cp <= 0xff) {
                    sb.append(String.format("\\x%02x", cp));
                } else if (cp <= 0xffff) {
                    sb.append(String.format("\\u%04x", cp));
                } else {
                    sb.append(String.format("\\U%08x", cp));
                }
            }
        }
    }

    /**
     * Python {@code repr(float)}: shortest round-trip digits with CPython's fixed/scientific
     * switch at exponents -4 and 16.
     */
    static String floatRepr(double value) {
        if (Double.isNaN(value)) {
            return "nan";
        }
        if (Double.isInfinite(value)) {
            // Source text, not `repr`: `inf` is a name and would not read back as a literal, while
            // the reference unparser spells an overflowing literal as `1e309`.
            return value > 0 ? "1e309" : "-1e309";
        }
        if (value == 0.0) {
            return (1.0 / value < 0) ? "-0.0" : "0.0";
        }
        String sign = value < 0 ? "-" : "";
        String java = Double.toString(Math.abs(value));
        int e = 0;
        int expAt = java.indexOf('E');
        if (expAt >= 0) {
            e = Integer.parseInt(java.substring(expAt + 1));
            java = java.substring(0, expAt);
        }
        int pointAt = java.indexOf('.');
        if (pointAt < 0) {
            pointAt = java.length();
        }
        String digits = java.replace(".", "");
        int firstNonZero = 0;
        while (firstNonZero < digits.length() - 1 && digits.charAt(firstNonZero) == '0') {
            firstNonZero++;
        }
        int exp10 = pointAt - 1 - firstNonZero + e;
        String sig = digits.substring(firstNonZero);
        int end = sig.length();
        while (end > 1 && sig.charAt(end - 1) == '0') {
            end--;
        }
        sig = sig.substring(0, end);

        StringBuilder sb = new StringBuilder(sign);
        if (exp10 >= -4 && exp10 < 16) {
            if (exp10 >= 0) {
                if (sig.length() > exp10 + 1) {
                    sb.append(sig, 0, exp10 + 1).append('.').append(sig.substring(exp10 + 1));
                } else {
                    sb.append(sig);
                    sb.append("0".repeat(exp10 + 1 - sig.length()));
                    sb.append(".0");
                }
            } else {
                sb.append("0.").append("0".repeat(-exp10 - 1)).append(sig);
            }
        } else {
            sb.append(sig.charAt(0));
            if (sig.length() > 1) {
                sb.append('.').append(sig.substring(1));
            }
            sb.append('e').append(exp10 < 0 ? '-' : '+');
            int abs = Math.abs(exp10);
            if (abs < 10) {
                sb.append('0');
            }
            sb.append(abs);
        }
        return sb.toString();
    }

    static String complexRepr(Complex value) {
        StringBuilder sb = new StringBuilder();
        if (value.real() == 0.0 && Math.copySign(1.0, value.real()) > 0) {
            sb.append(imagRepr(value.imag()));
        } else {
            sb.append('(').append(floatRepr(value.real()));
            double imag = value.imag();
            sb.append(imag < 0 || (imag == 0.0 && Math.copySign(1.0, imag) < 0) ? "-" : "+");
            sb.append(imagRepr(Math.abs(imag)));
            sb.append(')');
        }
        return sb.toString();
    }

    private static String imagRepr(double imag) {
        if (imag == Math.rint(imag) && Math.abs(imag) < 1e16) {
            return Long.toString((long) imag) + "j";
        }
        return floatRepr(imag) + "j";
    }

    // ------------------------------------------------------------- accessors

    static List<Object> list(Object... items) {
        List<Object> out = new ArrayList<>(items.length);
        for (Object item : items) {
            out.add(item);
        }
        return out;
    }

    static Map<String, Object> unused() {
        return Map.of();
    }
}
