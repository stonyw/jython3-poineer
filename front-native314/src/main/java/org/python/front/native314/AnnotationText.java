package org.python.front.native314;

import java.math.BigInteger;
import java.util.List;

/**
 * An expression as the text {@code from __future__ import annotations} stores.
 *
 * <p>This is a port of the reference's {@code Python/ast_unparse.c} in its single mode of use:
 * {@code _PyAST_ExprAsUnicode}, which calls {@code append_ast_expr} at priority {@code PR_TEST}.
 * That file is deliberately not the full unparser — {@code ast.unparse} is Python — so only
 * expressions are handled here, with the same parentheses and the same {@code repr} spellings the
 * compiler needs. {@code f}-strings are rebuilt from their pieces and handed to {@code repr}, which
 * is how the reference produces {@code f'{x!r:>10}'} from a tree.
 */
final class AnnotationText {

    private static final int PR_TUPLE = 0;
    private static final int PR_TEST = 1;
    private static final int PR_OR = 2;
    private static final int PR_AND = 3;
    private static final int PR_NOT = 4;
    private static final int PR_CMP = 5;
    private static final int PR_EXPR = 6;
    private static final int PR_BOR = PR_EXPR;
    private static final int PR_BXOR = 7;
    private static final int PR_BAND = 8;
    private static final int PR_SHIFT = 9;
    private static final int PR_ARITH = 10;
    private static final int PR_TERM = 11;
    private static final int PR_FACTOR = 12;
    private static final int PR_POWER = 13;
    private static final int PR_AWAIT = 14;
    private static final int PR_ATOM = 15;

    private AnnotationText() {}

    /** {@code _PyAST_ExprAsUnicode}: the annotation expression as source text. */
    static String text(Ast expression) {
        return expression(expression, PR_TEST);
    }

    private static String expression(Ast node, int level) {
        switch (node.kind()) {
            case "BoolOp": {
                boolean and = ast(node.field("op")).kind().equals("And");
                int priority = and ? PR_AND : PR_OR;
                String operator = and ? " and " : " or ";
                StringBuilder sb = new StringBuilder();
                if (level > priority) {
                    sb.append('(');
                }
                List<Object> values = seq(node.field("values"));
                for (int i = 0; i < values.size(); i++) {
                    if (i > 0) {
                        sb.append(operator);
                    }
                    sb.append(expression(ast(values.get(i)), priority + 1));
                }
                if (level > priority) {
                    sb.append(')');
                }
                return sb.toString();
            }
            case "BinOp":
                return binary(node, level);
            case "UnaryOp": {
                String kind = ast(node.field("op")).kind();
                String operator;
                int priority;
                switch (kind) {
                    case "Invert" -> {
                        operator = "~";
                        priority = PR_FACTOR;
                    }
                    case "Not" -> {
                        operator = "not ";
                        priority = PR_NOT;
                    }
                    case "UAdd" -> {
                        operator = "+";
                        priority = PR_FACTOR;
                    }
                    case "USub" -> {
                        operator = "-";
                        priority = PR_FACTOR;
                    }
                    default -> throw unknown("unary operator", node.field("op"));
                }
                StringBuilder sb = new StringBuilder();
                if (level > priority) {
                    sb.append('(');
                }
                sb.append(operator).append(expression(ast(node.field("operand")), priority));
                if (level > priority) {
                    sb.append(')');
                }
                return sb.toString();
            }
            case "Lambda": {
                StringBuilder sb = new StringBuilder();
                if (level > PR_TEST) {
                    sb.append('(');
                }
                Ast arguments = ast(node.field("args"));
                int positional = seq(arguments.field("args")).size()
                        + seq(arguments.field("posonlyargs")).size();
                sb.append(positional > 0 ? "lambda " : "lambda");
                sb.append(arguments(arguments));
                sb.append(": ");
                sb.append(expression(ast(node.field("body")), PR_TEST));
                if (level > PR_TEST) {
                    sb.append(')');
                }
                return sb.toString();
            }
            case "IfExp": {
                StringBuilder sb = new StringBuilder();
                if (level > PR_TEST) {
                    sb.append('(');
                }
                sb.append(expression(ast(node.field("body")), PR_TEST + 1))
                        .append(" if ")
                        .append(expression(ast(node.field("test")), PR_TEST + 1))
                        .append(" else ")
                        .append(expression(ast(node.field("orelse")), PR_TEST));
                if (level > PR_TEST) {
                    sb.append(')');
                }
                return sb.toString();
            }
            case "Dict": {
                StringBuilder sb = new StringBuilder("{");
                List<Object> keys = seq(node.field("keys"));
                List<Object> values = seq(node.field("values"));
                for (int i = 0; i < values.size(); i++) {
                    if (i > 0) {
                        sb.append(", ");
                    }
                    Object key = keys.get(i);
                    if (key != null) {
                        sb.append(expression(ast(key), PR_TEST)).append(": ");
                        sb.append(expression(ast(values.get(i)), PR_TEST));
                    } else {
                        sb.append("**").append(expression(ast(values.get(i)), PR_EXPR));
                    }
                }
                return sb.append('}').toString();
            }
            case "Set": {
                StringBuilder sb = new StringBuilder("{");
                elements(sb, node.field("elts"));
                return sb.append('}').toString();
            }
            case "List": {
                StringBuilder sb = new StringBuilder("[");
                elements(sb, node.field("elts"));
                return sb.append(']').toString();
            }
            case "Tuple": {
                List<Object> elements = seq(node.field("elts"));
                if (elements.isEmpty()) {
                    return "()";
                }
                StringBuilder sb = new StringBuilder();
                if (level > PR_TUPLE) {
                    sb.append('(');
                }
                for (int i = 0; i < elements.size(); i++) {
                    if (i > 0) {
                        sb.append(", ");
                    }
                    sb.append(expression(ast(elements.get(i)), PR_TEST));
                }
                if (elements.size() == 1) {
                    sb.append(',');
                }
                if (level > PR_TUPLE) {
                    sb.append(')');
                }
                return sb.toString();
            }
            case "GeneratorExp":
                return "(" + expression(ast(node.field("elt")), PR_TEST)
                        + comprehensions(node.field("generators")) + ")";
            case "ListComp":
                return "[" + expression(ast(node.field("elt")), PR_TEST)
                        + comprehensions(node.field("generators")) + "]";
            case "SetComp":
                return "{" + expression(ast(node.field("elt")), PR_TEST)
                        + comprehensions(node.field("generators")) + "}";
            case "DictComp":
                return "{" + expression(ast(node.field("key")), PR_TEST) + ": "
                        + expression(ast(node.field("value")), PR_TEST)
                        + comprehensions(node.field("generators")) + "}";
            case "Compare": {
                StringBuilder sb = new StringBuilder();
                if (level > PR_CMP) {
                    sb.append('(');
                }
                sb.append(expression(ast(node.field("left")), PR_CMP + 1));
                List<Object> ops = seq(node.field("ops"));
                List<Object> comparators = seq(node.field("comparators"));
                for (int i = 0; i < comparators.size(); i++) {
                    sb.append(compareOperator(ast(ops.get(i))));
                    sb.append(expression(ast(comparators.get(i)), PR_CMP + 1));
                }
                if (level > PR_CMP) {
                    sb.append(')');
                }
                return sb.toString();
            }
            case "Call":
                return call(node);
            case "Constant":
                return constant(node);
            case "JoinedStr":
                return joinedString(node, false);
            case "TemplateStr": {
                String body = joinedBody(node.field("values"), false);
                return "t" + Ast.strRepr(body);
            }
            case "FormattedValue":
                return formattedValue(node);
            case "Interpolation":
                return interpolation(node);
            case "Attribute": {
                Ast value = ast(node.field("value"));
                String separator =
                        value.kind().equals("Constant") && isInteger(value.field("value"))
                                ? " ."
                                : ".";
                return expression(value, PR_ATOM) + separator + node.field("attr");
            }
            case "Subscript":
                return expression(ast(node.field("value")), PR_ATOM) + "["
                        + expression(ast(node.field("slice")), PR_TUPLE) + "]";
            case "Starred":
                return "*" + expression(ast(node.field("value")), PR_EXPR);
            case "Slice": {
                StringBuilder sb = new StringBuilder();
                if (node.field("lower") != null) {
                    sb.append(expression(ast(node.field("lower")), PR_TEST));
                }
                sb.append(':');
                if (node.field("upper") != null) {
                    sb.append(expression(ast(node.field("upper")), PR_TEST));
                }
                if (node.field("step") != null) {
                    sb.append(':').append(expression(ast(node.field("step")), PR_TEST));
                }
                return sb.toString();
            }
            case "Name":
                return (String) node.field("id");
            case "NamedExpr": {
                StringBuilder sb = new StringBuilder();
                if (level > PR_TUPLE) {
                    sb.append('(');
                }
                sb.append(expression(ast(node.field("target")), PR_ATOM)).append(" := ");
                sb.append(expression(ast(node.field("value")), PR_ATOM));
                if (level > PR_TUPLE) {
                    sb.append(')');
                }
                return sb.toString();
            }
            case "Await": {
                StringBuilder sb = new StringBuilder();
                if (level > PR_AWAIT) {
                    sb.append('(');
                }
                sb.append("await ").append(expression(ast(node.field("value")), PR_ATOM));
                if (level > PR_AWAIT) {
                    sb.append(')');
                }
                return sb.toString();
            }
            case "Yield":
                if (node.field("value") == null) {
                    return "(yield)";
                }
                return "(yield " + expression(ast(node.field("value")), PR_TEST) + ")";
            case "YieldFrom":
                return "(yield from " + expression(ast(node.field("value")), PR_TEST) + ")";
            default:
                throw unknown("expression kind", node.kind());
        }
    }

    private static String binary(Ast node, int level) {
        String kind = ast(node.field("op")).kind();
        String operator;
        int priority;
        boolean rightAssociative = false;
        switch (kind) {
            case "Add" -> {
                operator = " + ";
                priority = PR_ARITH;
            }
            case "Sub" -> {
                operator = " - ";
                priority = PR_ARITH;
            }
            case "Mult" -> {
                operator = " * ";
                priority = PR_TERM;
            }
            case "MatMult" -> {
                operator = " @ ";
                priority = PR_TERM;
            }
            case "Div" -> {
                operator = " / ";
                priority = PR_TERM;
            }
            case "Mod" -> {
                operator = " % ";
                priority = PR_TERM;
            }
            case "LShift" -> {
                operator = " << ";
                priority = PR_SHIFT;
            }
            case "RShift" -> {
                operator = " >> ";
                priority = PR_SHIFT;
            }
            case "BitOr" -> {
                operator = " | ";
                priority = PR_BOR;
            }
            case "BitXor" -> {
                operator = " ^ ";
                priority = PR_BXOR;
            }
            case "BitAnd" -> {
                operator = " & ";
                priority = PR_BAND;
            }
            case "FloorDiv" -> {
                operator = " // ";
                priority = PR_TERM;
            }
            case "Pow" -> {
                operator = " ** ";
                priority = PR_POWER;
                rightAssociative = true;
            }
            default -> throw unknown("binary operator", kind);
        }
        StringBuilder sb = new StringBuilder();
        if (level > priority) {
            sb.append('(');
        }
        sb.append(expression(ast(node.field("left")), priority + (rightAssociative ? 1 : 0)));
        sb.append(operator);
        sb.append(expression(ast(node.field("right")), priority + (rightAssociative ? 0 : 1)));
        if (level > priority) {
            sb.append(')');
        }
        return sb.toString();
    }

    private static void elements(StringBuilder sb, Object raw) {
        List<Object> values = seq(raw);
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(expression(ast(values.get(i)), PR_TEST));
        }
    }

    private static String arguments(Ast args) {
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        List<Object> posonly = seq(args.field("posonlyargs"));
        List<Object> positional = seq(args.field("args"));
        List<Object> defaults = seq(args.field("defaults"));
        int positionalCount = posonly.size() + positional.size();
        for (int i = 0; i < positionalCount; i++) {
            if (!first) {
                sb.append(", ");
            }
            first = false;
            Ast argument = i < posonly.size()
                    ? ast(posonly.get(i))
                    : ast(positional.get(i - posonly.size()));
            sb.append(argumentText(argument));
            int defaultIndex = i - positionalCount + defaults.size();
            if (defaultIndex >= 0) {
                sb.append('=').append(expression(ast(defaults.get(defaultIndex)), PR_TEST));
            }
            if (!posonly.isEmpty() && i + 1 == posonly.size()) {
                sb.append(", /");
            }
        }
        List<Object> kwonly = seq(args.field("kwonlyargs"));
        if (args.field("vararg") != null || !kwonly.isEmpty()) {
            if (!first) {
                sb.append(", ");
            }
            first = false;
            sb.append('*');
            if (args.field("vararg") != null) {
                sb.append(argumentText(ast(args.field("vararg"))));
            }
        }
        List<Object> kwDefaults = seq(args.field("kw_defaults"));
        for (int i = 0; i < kwonly.size(); i++) {
            if (!first) {
                sb.append(", ");
            }
            first = false;
            sb.append(argumentText(ast(kwonly.get(i))));
            Object value = i - kwonly.size() + kwDefaults.size() >= 0
                    ? kwDefaults.get(i - kwonly.size() + kwDefaults.size())
                    : null;
            if (value != null) {
                sb.append('=').append(expression(ast(value), PR_TEST));
            }
        }
        if (args.field("kwarg") != null) {
            if (!first) {
                sb.append(", ");
            }
            sb.append("**").append(argumentText(ast(args.field("kwarg"))));
        }
        return sb.toString();
    }

    private static String argumentText(Ast argument) {
        String text = (String) argument.field("arg");
        if (argument.field("annotation") != null) {
            text += ": " + expression(ast(argument.field("annotation")), PR_TEST);
        }
        return text;
    }

    private static String comprehensions(Object raw) {
        StringBuilder sb = new StringBuilder();
        for (Object item : seq(raw)) {
            Ast comprehension = ast(item);
            boolean async = truth(comprehension.field("is_async"));
            sb.append(async ? " async for " : " for ");
            sb.append(expression(ast(comprehension.field("target")), PR_TUPLE));
            sb.append(" in ").append(expression(ast(comprehension.field("iter")), PR_TEST + 1));
            for (Object condition : seq(comprehension.field("ifs"))) {
                sb.append(" if ").append(expression(ast(condition), PR_TEST + 1));
            }
        }
        return sb.toString();
    }

    private static String compareOperator(Ast op) {
        return switch (op.kind()) {
            case "Eq" -> " == ";
            case "NotEq" -> " != ";
            case "Lt" -> " < ";
            case "LtE" -> " <= ";
            case "Gt" -> " > ";
            case "GtE" -> " >= ";
            case "Is" -> " is ";
            case "IsNot" -> " is not ";
            case "In" -> " in ";
            case "NotIn" -> " not in ";
            default -> throw unknown("comparison operator", op.kind());
        };
    }

    private static String call(Ast node) {
        List<Object> arguments = seq(node.field("args"));
        List<Object> keywords = seq(node.field("keywords"));
        String function = expression(ast(node.field("func")), PR_ATOM);
        if (arguments.size() == 1 && keywords.isEmpty()
                && ast(arguments.get(0)).kind().equals("GeneratorExp")) {
            // A lone generator expression supplies the call's parentheses.
            return function + expression(ast(arguments.get(0)), PR_TEST);
        }
        StringBuilder sb = new StringBuilder(function).append('(');
        boolean first = true;
        for (Object argument : arguments) {
            if (!first) {
                sb.append(", ");
            }
            first = false;
            sb.append(expression(ast(argument), PR_TEST));
        }
        for (Object keyword : keywords) {
            if (!first) {
                sb.append(", ");
            }
            first = false;
            Ast kw = ast(keyword);
            if (kw.field("arg") == null) {
                sb.append("**");
            } else {
                sb.append((String) kw.field("arg")).append('=');
            }
            sb.append(expression(ast(kw.field("value")), PR_TEST));
        }
        return sb.append(')').toString();
    }

    private static String constant(Ast node) {
        Object value = node.field("value");
        if (value == Ast.ELLIPSIS) {
            return "...";
        }
        StringBuilder sb = new StringBuilder();
        Object kind = node.field("kind");
        if (kind instanceof String prefix) {
            sb.append(prefix);
        }
        sb.append(constant(value));
        return sb.toString();
    }

    private static String constant(Object value) {
        if (value == null) {
            return "None";
        }
        if (value instanceof String text) {
            return Ast.strRepr(text);
        }
        if (value instanceof byte[] bytes) {
            return Ast.bytesRepr(bytes);
        }
        if (value instanceof Boolean flag) {
            return flag ? "True" : "False";
        }
        if (value instanceof Double number) {
            return isInfinite(number) ? substituteInf(Ast.floatRepr(number)) : Ast.floatRepr(number);
        }
        if (value instanceof Ast.Complex number) {
            return substituteInf(Ast.complexRepr(number));
        }
        if (value instanceof BigInteger || value instanceof Integer || value instanceof Long) {
            return value.toString();
        }
        if (value instanceof Ast.TupleConstant tuple) {
            StringBuilder sb = new StringBuilder("(");
            for (int i = 0; i < tuple.items().size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                sb.append(constant(tuple.items().get(i)));
            }
            if (tuple.items().size() == 1) {
                sb.append(',');
            }
            return sb.append(')').toString();
        }
        if (value instanceof Ast.FrozenSetConstant set) {
            StringBuilder sb = new StringBuilder("frozenset({");
            for (int i = 0; i < set.items().size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                sb.append(constant(set.items().get(i)));
            }
            return sb.append("})").toString();
        }
        throw new IllegalStateException("cannot unparse constant " + value.getClass());
    }

    private static String substituteInf(String text) {
        return text.replace("inf", "1e309");
    }

    private static boolean isInfinite(double value) {
        return Double.isInfinite(value);
    }

    private static String joinedString(Ast node, boolean formatSpec) {
        String body = joinedBody(node.field("values"), formatSpec);
        return formatSpec ? body : "f" + Ast.strRepr(body);
    }

    private static String joinedBody(Object raw, boolean formatSpec) {
        StringBuilder sb = new StringBuilder();
        for (Object value : seq(raw)) {
            Ast element = ast(value);
            switch (element.kind()) {
                case "Constant" -> sb.append(escapeBraces((String) element.field("value")));
                case "JoinedStr" -> sb.append(joinedString(element, formatSpec));
                case "TemplateStr" -> sb.append('t')
                        .append(Ast.strRepr(joinedBody(element.field("values"), false)));
                case "FormattedValue" -> sb.append(formattedValue(element));
                case "Interpolation" -> sb.append(interpolation(element));
                default -> throw unknown("expression kind inside f-string or t-string", element.kind());
            }
        }
        return sb.toString();
    }

    private static String escapeBraces(String text) {
        return text.replace("{", "{{").replace("}", "}}");
    }

    private static String formattedValue(Ast node) {
        StringBuilder sb = new StringBuilder();
        interpolationValue(sb, node.field("value"));
        conversion(sb, node.field("conversion"));
        formatSpec(sb, node.field("format_spec"));
        return sb.append('}').toString();
    }

    private static String interpolation(Ast node) {
        StringBuilder sb = new StringBuilder();
        interpolationBraces(sb, (String) node.field("str"));
        conversion(sb, node.field("conversion"));
        formatSpec(sb, node.field("format_spec"));
        return sb.append('}').toString();
    }

    private static void interpolationValue(StringBuilder sb, Object raw) {
        String text = expression(ast(raw), PR_TEST + 1);
        interpolationBraces(sb, text);
    }

    private static void interpolationBraces(StringBuilder sb, String text) {
        sb.append(text.startsWith("{") ? "{ " : "{").append(text);
    }

    private static void conversion(StringBuilder sb, Object raw) {
        int conversion = raw instanceof Integer i ? i : -1;
        switch (conversion) {
            case -1 -> {}
            case 'a' -> sb.append("!a");
            case 'r' -> sb.append("!r");
            case 's' -> sb.append("!s");
            default -> throw unknown("f-value conversion", conversion);
        }
    }

    private static void formatSpec(StringBuilder sb, Object raw) {
        if (raw == null) {
            return;
        }
        sb.append(':');
        Ast spec = ast(raw);
        switch (spec.kind()) {
            case "Constant" -> sb.append(escapeBraces((String) spec.field("value")));
            case "JoinedStr" -> sb.append(joinedString(spec, true));
            case "TemplateStr" -> sb.append('t')
                    .append(Ast.strRepr(joinedBody(spec.field("values"), false)));
            case "FormattedValue" -> sb.append(formattedValue(spec));
            case "Interpolation" -> sb.append(interpolation(spec));
            default -> throw unknown("expression kind inside f-string format spec", spec.kind());
        }
    }

    private static boolean isInteger(Object value) {
        return value instanceof Integer || value instanceof Long || value instanceof BigInteger;
    }

    private static boolean truth(Object value) {
        if (value instanceof Integer number) {
            return number != 0;
        }
        return Boolean.TRUE.equals(value);
    }

    private static Ast ast(Object raw) {
        return (Ast) raw;
    }

    private static List<Object> seq(Object raw) {
        @SuppressWarnings("unchecked")
        List<Object> list = raw instanceof List<?> ? (List<Object>) raw : List.of();
        return list;
    }

    private static IllegalStateException unknown(String what, Object detail) {
        return new IllegalStateException("unknown " + what + ": " + detail);
    }
}
