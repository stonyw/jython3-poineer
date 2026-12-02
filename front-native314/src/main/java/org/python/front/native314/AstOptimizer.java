package org.python.front.native314;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

/**
 * {@code _PyCompile_AstPreprocess}: the folding {@code ast.parse(optimize=...)} sees.
 *
 * <p>This is not the compiler's own constant folding. In 3.14 the preprocessor does four things
 * only, and each is observable through {@code ast.parse}:
 *
 * <ul>
 *   <li>a loaded {@code __debug__} becomes a constant as soon as an optimization level is asked for;
 *   <li>at level 2 a docstring is removed (or replaced by {@code pass} when it is the only statement);
 *   <li>numeric literals inside {@code case} patterns are folded, so {@code case -0:} holds a
 *       {@code Constant} rather than a {@code UnaryOp};
 *   <li>{@code '%s' % (x,)} becomes an f-string when every format unit is a plain {@code s/r/a}.
 * </ul>
 *
 * <p>Everything else — arithmetic on ordinary expressions — is the compiler's folding and stays in
 * the tree here, which is why {@code ast.parse('-1 + 2')} still answers a {@code BinOp}.
 */
final class AstOptimizer {

    private static final String DEBUG_NAME = "__debug__";

    private AstOptimizer() {}

    /** Folds {@code tree}. When {@code syntaxCheckOnly} is set the tree is only walked. */
    static Ast fold(Ast tree, int optimize, boolean syntaxCheckOnly) {
        State state = new State(optimize, syntaxCheckOnly);
        return foldTop(tree, state);
    }

    private record State(int optimize, boolean syntaxCheckOnly) {}

    private static Ast foldTop(Ast node, State state) {
        switch (node.kind()) {
            case "Module" -> foldBody(node, "body", state);
            case "Interactive" -> {
                List<Object> body = mutable(node, "body");
                foldEach(body, state);
            }
            case "Expression" -> node.setFieldValue(indexOf(node, "body"),
                    foldAny((Ast) node.field("body"), state));
            default -> {
                // FunctionType and anything newer: no folding.
            }
        }
        return node;
    }

    // ------------------------------------------------------------------ statements

    private static Ast foldStmt(Ast node, State state) {
        switch (node.kind()) {
            case "FunctionDef", "AsyncFunctionDef", "ClassDef" -> {
                for (int i = 0; i < node.fieldCount(); i++) {
                    String name = node.fieldName(i);
                    Object value = node.fieldValue(i);
                    if (name.equals("body")) {
                        foldBody(node, "body", state);
                    } else {
                        node.setFieldValue(i, foldValue(value, state));
                    }
                }
            }
            default -> foldChildren(node, state);
        }
        return node;
    }

    /**
     * A statement list that may own a docstring. The removal happens before the statements are
     * folded, exactly like {@code astfold_body}; a one-statement body keeps a {@code pass} where the
     * docstring was so the body does not come out empty.
     *
     * <p>The list is replaced by a mutable copy first: a parsed tree may hold an immutable list,
     * while the folding pass edits the body in place.
     */
    private static void foldBody(Ast owner, String field, State state) {
        List<Object> stmts = mutable(owner, field);
        boolean docstring = isDocstring(stmts);
        if (docstring && state.optimize() >= 2) {
            Ast first = (Ast) stmts.get(0);
            if (stmts.size() == 1) {
                Ast pass = Ast.node("Pass").at(
                        first.lineno(), first.colOffset(), first.lineno(), first.colOffset() + 4);
                stmts.set(0, pass);
            } else {
                stmts.remove(0);
            }
            docstring = false;
        }
        for (int i = 0; i < stmts.size(); i++) {
            Object item = stmts.get(i);
            if (item instanceof Ast stmt) {
                stmts.set(i, foldStmt(stmt, state));
            }
        }
        if (!docstring && isDocstring(stmts)) {
            // A folded expression became a string constant in first position: keep it a docstring
            // by wrapping it in JoinedStr, as the reference does.
            Ast first = (Ast) stmts.get(0);
            List<Object> values = new ArrayList<>();
            values.add(first.field("value"));
            Ast joined = Ast.node("JoinedStr", "values", values).at(first);
            first.setFieldValue(indexOf(first, "value"), joined);
        }
    }

    private static boolean isDocstring(List<Object> stmts) {
        if (stmts.isEmpty() || !(stmts.get(0) instanceof Ast first)) {
            return false;
        }
        if (!first.kind().equals("Expr")) {
            return false;
        }
        Object value = first.field("value");
        return value instanceof Ast expr
                && expr.kind().equals("Constant")
                && expr.field("value") instanceof String;
    }

    // ----------------------------------------------------------------- expressions

    private static Ast foldExpr(Ast node, State state) {
        if (node.kind().equals("Name")) {
            Object id = node.field("id");
            Object ctx = node.field("ctx");
            if (!state.syntaxCheckOnly()
                    && DEBUG_NAME.equals(id)
                    && ctx instanceof Ast context
                    && context.kind().equals("Load")) {
                return constant(node, Boolean.valueOf(state.optimize() == 0));
            }
        }
        foldChildren(node, state);
        if (node.kind().equals("BinOp")) {
            return foldFormat(node, state);
        }
        return node;
    }

    /** {@code fold_binop}: only the {@code str % tuple} rewrite. Arithmetic waits for the compiler. */
    private static Ast foldFormat(Ast node, State state) {
        if (state.syntaxCheckOnly()) {
            return node;
        }
        Ast left = (Ast) node.field("left");
        Ast right = (Ast) node.field("right");
        Ast op = (Ast) node.field("op");
        if (left == null || right == null || op == null
                || !op.kind().equals("Mod")
                || !left.kind().equals("Constant")
                || !(left.field("value") instanceof String format)
                || !right.kind().equals("Tuple")) {
            return node;
        }
        List<Object> elements = list(right.field("elts"));
        for (Object element : elements) {
            if (element instanceof Ast ast && ast.kind().equals("Starred")) {
                return node;
            }
        }
        Ast joined = format(format, elements, node);
        return joined == null ? node : joined;
    }

    private static Ast format(String format, List<Object> elements, Ast node) {
        List<Object> values = new ArrayList<>();
        int pos = 0;
        int used = 0;
        while (true) {
            int start = pos;
            boolean percents = false;
            while (pos < format.length()) {
                if (format.charAt(pos) != '%') {
                    pos++;
                } else if (pos + 1 < format.length() && format.charAt(pos + 1) == '%') {
                    percents = true;
                    pos += 2;
                } else {
                    break;
                }
            }
            if (pos != start) {
                String literal = format.substring(start, pos);
                if (percents) {
                    literal = literal.replace("%%", "%");
                }
                values.add(Ast.node("Constant", "value", literal, "kind", null));
            }
            if (pos >= format.length()) {
                break;
            }
            if (used >= elements.size()) {
                return null;
            }
            if (format.charAt(pos) != '%') {
                return null;
            }
            pos++;
            Unit unit = unit(format, pos);
            if (unit == null) {
                return null;
            }
            pos = unit.pos();
            if (unit.spec() != 's' && unit.spec() != 'r' && unit.spec() != 'a') {
                return null;
            }
            Object argument = elements.get(used);
            used++;
            if (!(argument instanceof Ast expression)) {
                return null;
            }
            String spec = unit.specText();
            Ast formatSpec = spec.isEmpty()
                    ? null
                    : Ast.node("Constant", "value", spec, "kind", null);
            values.add(Ast.node("FormattedValue",
                            "value", expression,
                            "conversion", (int) unit.spec(),
                            "format_spec", formatSpec)
                    .at(expression));
        }
        if (used < elements.size()) {
            return null;
        }
        if (values.isEmpty()) {
            return null;
        }
        return Ast.node("JoinedStr", "values", values).at(node);
    }

    private record Unit(int spec, String specText, int pos) {}

    /** {@code simple_format_arg_parse}: flags, a three-digit width, a precision, then the spec. */
    private static Unit unit(String format, int start) {
        int pos = start;
        int length = format.length();
        boolean leftJustify = false;
        boolean widthSeen = false;
        int width = -1;
        int precision = -1;
        char ch;
        while (true) {
            if (pos >= length) {
                return null;
            }
            ch = format.charAt(pos++);
            if (ch == '-') {
                leftJustify = true;
            } else if (ch == '+' || ch == ' ' || ch == '#' || ch == '0') {
                // Other flags do not change the s/r/a spelling.
            } else {
                break;
            }
        }
        if (ch >= '0' && ch <= '9') {
            width = 0;
            int digits = 0;
            while (true) {
                width = width * 10 + (ch - '0');
                if (++digits >= 3) {
                    return null;
                }
                if (pos >= length) {
                    return null;
                }
                ch = format.charAt(pos++);
                if (ch < '0' || ch > '9') {
                    break;
                }
            }
            widthSeen = true;
        }
        if (ch == '.') {
            if (pos >= length) {
                return null;
            }
            ch = format.charAt(pos++);
            precision = 0;
            int digits = 0;
            while (ch >= '0' && ch <= '9') {
                precision = precision * 10 + (ch - '0');
                if (++digits >= 3) {
                    return null;
                }
                if (pos >= length) {
                    return null;
                }
                ch = format.charAt(pos++);
            }
        }
        StringBuilder spec = new StringBuilder();
        if (!leftJustify && widthSeen && width > 0) {
            spec.append('>');
        }
        if (widthSeen) {
            spec.append(width);
        }
        if (precision >= 0) {
            spec.append('.').append(precision);
        }
        return new Unit(ch, spec.toString(), pos);
    }

    // -------------------------------------------------------------------- patterns

    private static Ast foldPattern(Ast node, State state) {
        switch (node.kind()) {
            case "MatchValue" -> node.setFieldValue(indexOf(node, "value"),
                    foldPatternValue((Ast) node.field("value"), state));
            case "MatchSingleton" -> {
                // Nothing to fold.
            }
            case "MatchSequence" -> foldEach(list(node.field("patterns")), state);
            case "MatchMapping" -> {
                List<Object> keys = list(node.field("keys"));
                for (int i = 0; i < keys.size(); i++) {
                    if (keys.get(i) instanceof Ast key) {
                        keys.set(i, foldPatternValue(key, state));
                    }
                }
                foldEach(list(node.field("patterns")), state);
            }
            case "MatchClass" -> {
                node.setFieldValue(indexOf(node, "cls"), foldAny((Ast) node.field("cls"), state));
                foldEach(list(node.field("patterns")), state);
                foldEach(list(node.field("kwd_patterns")), state);
            }
            case "MatchStar" -> {
                // Nothing to fold.
            }
            case "MatchAs" -> {
                Object pattern = node.field("pattern");
                if (pattern instanceof Ast inner) {
                    node.setFieldValue(indexOf(node, "pattern"), foldPattern(inner, state));
                }
            }
            case "MatchOr" -> foldEach(list(node.field("patterns")), state);
            default -> {
                // Newer pattern kinds keep their shape.
            }
        }
        return node;
    }

    /** {@code fold_const_match_patterns}: negatives and sums of numeric literals. */
    private static Ast foldPatternValue(Ast node, State state) {
        if (state.syntaxCheckOnly()) {
            return node;
        }
        if (node.kind().equals("UnaryOp")) {
            Ast op = (Ast) node.field("op");
            Ast operand = (Ast) node.field("operand");
            if (op != null && operand != null && op.kind().equals("USub")
                    && operand.kind().equals("Constant")) {
                Object folded = negate(operand.field("value"));
                return folded == null ? node : constant(node, folded);
            }
            return node;
        }
        if (node.kind().equals("BinOp")) {
            Ast op = (Ast) node.field("op");
            Ast right = (Ast) node.field("right");
            if (op != null && right != null
                    && (op.kind().equals("Add") || op.kind().equals("Sub"))
                    && right.kind().equals("Constant")) {
                Ast left = foldPatternValue((Ast) node.field("left"), state);
                node.setFieldValue(indexOf(node, "left"), left);
                if (left.kind().equals("Constant")) {
                    Object folded = arithmetic(
                            op.kind().equals("Add"), left.field("value"), right.field("value"));
                    if (folded != null) {
                        return constant(node, folded);
                    }
                }
            }
        }
        return node;
    }

    // ------------------------------------------------------------------ arithmetic

    private static Object negate(Object value) {
        if (value instanceof BigInteger integer) {
            return integer.negate();
        }
        if (value instanceof Boolean flag) {
            return flag ? BigInteger.ONE.negate() : BigInteger.ZERO;
        }
        if (value instanceof Double number) {
            return -number;
        }
        if (value instanceof Ast.Complex complex) {
            return new Ast.Complex(-complex.real(), -complex.imag());
        }
        return null;
    }

    private static Object arithmetic(boolean add, Object left, Object right) {
        Object l = widen(left);
        Object r = widen(right);
        if (l == null || r == null) {
            return null;
        }
        if (l instanceof Ast.Complex || r instanceof Ast.Complex) {
            Ast.Complex a = complex(l);
            Ast.Complex b = complex(r);
            if (a == null || b == null) {
                return null;
            }
            return add
                    ? new Ast.Complex(a.real() + b.real(), a.imag() + b.imag())
                    : new Ast.Complex(a.real() - b.real(), a.imag() - b.imag());
        }
        if (l instanceof Double || r instanceof Double) {
            double a = number(l);
            double b = number(r);
            return add ? a + b : a - b;
        }
        if (l instanceof BigInteger a && r instanceof BigInteger b) {
            return add ? a.add(b) : a.subtract(b);
        }
        return null;
    }

    /** Booleans are integers in arithmetic; {@code None} and other types do not fold. */
    private static Object widen(Object value) {
        if (value instanceof Boolean flag) {
            return flag ? BigInteger.ONE : BigInteger.ZERO;
        }
        return value;
    }

    private static double number(Object value) {
        if (value instanceof Double d) {
            return d;
        }
        if (value instanceof BigInteger i) {
            return i.doubleValue();
        }
        return Double.NaN;
    }

    private static Ast.Complex complex(Object value) {
        if (value instanceof Ast.Complex c) {
            return c;
        }
        if (value instanceof Double d) {
            return new Ast.Complex(d, 0.0);
        }
        if (value instanceof BigInteger i) {
            return new Ast.Complex(i.doubleValue(), 0.0);
        }
        return null;
    }

    // -------------------------------------------------------------------- plumbing

    private static Ast constant(Ast node, Object value) {
        return Ast.node("Constant", "value", value, "kind", null).at(node);
    }

    private static Ast foldAny(Ast node, State state) {
        if (Ast.isStatementKind(node.kind())) {
            return foldStmt(node, state);
        }
        if (Ast.isExpressionKind(node.kind())) {
            return foldExpr(node, state);
        }
        if (Ast.isPatternKind(node.kind())) {
            return foldPattern(node, state);
        }
        foldChildren(node, state);
        return node;
    }

    private static void foldChildren(Ast node, State state) {
        for (int i = 0; i < node.fieldCount(); i++) {
            Object value = node.fieldValue(i);
            if (value instanceof Ast || value instanceof List<?>) {
                node.setFieldValue(i, foldValue(value, state));
            }
        }
    }

    private static Object foldValue(Object value, State state) {
        if (value instanceof Ast child) {
            return foldAny(child, state);
        }
        if (value instanceof List<?>) {
            List<Object> list = new ArrayList<>((List<Object>) value);
            for (int i = 0; i < list.size(); i++) {
                Object item = list.get(i);
                if (item instanceof Ast child) {
                    list.set(i, foldAny(child, state));
                }
            }
            return list;
        }
        return value;
    }

    /** Replaces {@code owner}'s {@code field} with a mutable copy of its statement list. */
    private static List<Object> mutable(Ast owner, String field) {
        List<Object> copy = new ArrayList<>(list(owner.field(field)));
        owner.setFieldValue(indexOf(owner, field), copy);
        return copy;
    }

    private static void foldEach(List<Object> nodes, State state) {
        for (int i = 0; i < nodes.size(); i++) {
            if (nodes.get(i) instanceof Ast node) {
                nodes.set(i, foldAny(node, state));
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object value) {
        if (value instanceof List<?> list) {
            return (List<Object>) list;
        }
        throw new IllegalStateException("expected a list field, got " + value);
    }

    private static int indexOf(Ast node, String name) {
        for (int i = 0; i < node.fieldCount(); i++) {
            if (node.fieldName(i).equals(name)) {
                return i;
            }
        }
        throw new IllegalStateException("no field " + name + " on " + node.kind());
    }
}
