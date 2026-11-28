package org.python.front.native314;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.python.core.SourceRefused;

/**
 * Compiles a tree the runtime hands over as constructor text, and normalizes one back to text.
 *
 * <p>The runtime writes an {@code _ast} tree as the expression it would take to rebuild it — the
 * format the reference driver reads. As the compiler, this class has to read that expression, run the
 * same field checks CPython's generated {@code obj2ast_*} code runs, and then the same structural
 * checks {@code _PyAST_Validate} runs in {@code Python/ast.c}. Nothing here trusts the tree: a field
 * of the wrong type, a missing required field, a list where a scalar belongs, or an empty body is
 * refused with the sentence CPython would have used, at the point CPython would have used it.
 *
 * <p>The text is a Python expression, so it is parsed by {@link Parser#parseExpression}; the resulting
 * syntax tree is then interpreted as a small value language: nodes, opaque objects, tuples, lists,
 * dicts, sets, bytes and constants. That keeps one parser in the build instead of writing a second.
 */
final class TreeSource {

    private TreeSource() {
    }

    /** Reads {@code text}, validates it as {@code mode}'s root and returns the native tree. */
    static Ast compile(String text, String fileName, String mode) {
        Ast root = root(interpret(text), mode);
        validate(root);
        return root;
    }

    /** Reads and validates {@code text}, then writes the normalized constructor expression back. */
    static String rebuild(String text, String fileName, String mode) {
        return rebuild(text, fileName, mode, 0, 0);
    }

    /**
     * {@link #rebuild(String, String, String)} with the preprocessor applied when the caller asked
     * for an optimized tree ({@code ast.parse(tree, optimize=...)} goes through here).
     */
    static String rebuild(String text, String fileName, String mode, int flags, int optimize) {
        Ast root = root(interpret(text), mode);
        validate(root);
        if ((flags & Native314AstParser.OPTIMIZED_AST) != 0) {
            AstOptimizer.fold(root, Math.max(optimize, 0), false);
        }
        return root.constructorText();
    }

    // ---------------------------------------------------------------- reading the text

    private static Object interpret(String text) {
        Ast expression;
        try {
            expression = Parser.parseExpression(text, "<ast>");
        } catch (ParseError error) {
            throw new IllegalStateException("tree text is not an expression: " + error.getMessage(), error);
        }
        return value((Ast) expression.field("body"));
    }

    private static Object value(Ast expression) {
        return switch (expression.kind()) {
            case "Constant" -> constant(expression.field("value"));
            case "Name" -> {
                String id = (String) expression.field("id");
                yield "Ellipsis".equals(id) ? Ast.ELLIPSIS : new TypeRef(id);
            }
            case "Tuple" -> new TupleValue(values(expression, "elts"));
            case "List" -> new ListValue(values(expression, "elts"));
            case "Set" -> new SetValue(values(expression, "elts"));
            case "Dict" -> dict(expression);
            case "UnaryOp" -> unary(expression);
            case "BinOp" -> binary(expression);
            case "Attribute" -> attribute(expression);
            case "Call" -> call(expression);
            default -> throw new IllegalStateException("unexpected " + expression.kind() + " in tree text");
        };
    }

    private static Object constant(Object value) {
        if (value instanceof Integer number) {
            return BigInteger.valueOf(number);
        }
        if (value instanceof Long number) {
            return BigInteger.valueOf(number);
        }
        return value;
    }

    private static List<Object> values(Ast node, String name) {
        List<?> raw = (List<?>) node.field(name);
        List<Object> out = new ArrayList<>(raw.size());
        for (Object item : raw) {
            out.add(value((Ast) item));
        }
        return out;
    }

    private static Object dict(Ast node) {
        List<Object> keys = values(node, "keys");
        List<Object> items = values(node, "values");
        LinkedHashMap<Object, Object> out = new LinkedHashMap<>();
        for (int i = 0; i < keys.size(); i++) {
            out.put(keys.get(i), items.get(i));
        }
        return new DictValue(out);
    }

    private static Object unary(Ast node) {
        Object operand = value((Ast) node.field("operand"));
        String op = ((Ast) node.field("op")).kind();
        if (operand instanceof BigInteger integer) {
            return "USub".equals(op) ? integer.negate() : integer;
        }
        if (operand instanceof Double number) {
            return "USub".equals(op) ? -number : number;
        }
        throw new IllegalStateException("unexpected unary operand in tree text");
    }

    private static Object binary(Ast node) {
        Object left = value((Ast) node.field("left"));
        Object right = value((Ast) node.field("right"));
        String op = ((Ast) node.field("op")).kind();
        if (left instanceof Double a && right instanceof Double b) {
            return "Sub".equals(op) ? a - b : a + b;
        }
        if (left instanceof BigInteger a && right instanceof BigInteger b) {
            return "Sub".equals(op) ? a.subtract(b) : a.add(b);
        }
        throw new IllegalStateException("unexpected binary operands in tree text");
    }

    private static Object attribute(Ast node) {
        Object owner = value((Ast) node.field("value"));
        String name = (String) node.field("attr");
        if (owner instanceof TypeRef type && "float".equals(type.name()) && "fromhex".equals(name)) {
            return new FromHex();
        }
        throw new IllegalStateException("unexpected attribute in tree text");
    }

    private static Object call(Ast node) {
        Object callee = value((Ast) node.field("func"));
        List<Object> args = values(node, "args");
        LinkedHashMap<String, Object> keywords = new LinkedHashMap<>();
        for (Object item : (List<?>) node.field("keywords")) {
            Ast keyword = (Ast) item;
            String name = (String) keyword.field("arg");
            if (name == null) {
                throw new IllegalStateException("unexpected ** call in tree text");
            }
            keywords.put(name, value((Ast) keyword.field("value")));
        }
        if (callee instanceof TypeRef type) {
            String name = type.name();
            if ("set".equals(name) && args.isEmpty()) {
                return new SetValue(List.of());
            }
            if ("frozenset".equals(name) && args.size() == 1 && args.get(0) instanceof SetValue set) {
                return new FrozenSetValue(set.items());
            }
            if ("complex".equals(name) && args.size() == 2) {
                return new Ast.Complex(number(args.get(0)), number(args.get(1)));
            }
            if ("_jy3_complex".equals(name)) {
                return new Ast.Complex(hexFloat((String) args.get(0)), hexFloat((String) args.get(1)));
            }
            if ("_jy3_bytes".equals(name)) {
                return java.util.Base64.getDecoder().decode((String) args.get(0));
            }
            if ("_jy3_bytearray".equals(name)) {
                return new ByteArrayValue(java.util.Base64.getDecoder().decode((String) args.get(0)));
            }
            if ("_jy3_opaque".equals(name)) {
                return new Opaque((String) args.get(0));
            }
            if ("_jy3_node".equals(name)) {
                String typeName = (String) args.get(0);
                String base = ((TypeRef) args.get(1)).name();
                LinkedHashMap<String, Object> fields = new LinkedHashMap<>();
                for (Map.Entry<Object, Object> entry : ((DictValue) args.get(2)).entries().entrySet()) {
                    fields.put((String) entry.getKey(), entry.getValue());
                }
                return new Node(base, typeName, fields);
            }
            if (keywords.isEmpty() && args.isEmpty()) {
                // A bare AST constructor keeps its own name as the kind.
                return new Node(name, name, new LinkedHashMap<>());
            }
            return new Node(name, name, keywords);
        }
        if (callee instanceof FromHex) {
            return hexFloat((String) args.get(0));
        }
        throw new IllegalStateException("unexpected call in tree text");
    }

    private static double number(Object value) {
        if (value instanceof BigInteger integer) {
            return integer.doubleValue();
        }
        return (Double) value;
    }

    private static double hexFloat(String text) {
        return switch (text) {
            case "nan" -> Double.NaN;
            case "inf" -> Double.POSITIVE_INFINITY;
            case "-inf" -> Double.NEGATIVE_INFINITY;
            default -> Double.parseDouble(text);
        };
    }

    private record Node(String kind, String typeName, LinkedHashMap<String, Object> fields) {
    }

    private record Opaque(String typeName) {
    }

    private record TypeRef(String name) {
    }

    private record TupleValue(List<Object> items) {
    }

    private record ListValue(List<Object> items) {
    }

    private record SetValue(List<Object> items) {
    }

    private record FrozenSetValue(List<Object> items) {
    }

    private record DictValue(LinkedHashMap<Object, Object> entries) {
    }

    private record ByteArrayValue(byte[] bytes) {
    }

    private record FromHex() {
    }

    // ---------------------------------------------------------------- conversion

    private static Ast root(Object value, String mode) {
        String expected =
                switch (mode) {
                    case "exec" -> "Module";
                    case "eval" -> "Expression";
                    case "single" -> "Interactive";
                    case "func_type" -> "FunctionType";
                    default -> throw new IllegalStateException("unexpected mode " + mode);
                };
        if (!(value instanceof Node node) || !expected.equals(node.kind())) {
            throw typeError("expected " + expected + " node, got " + typeName(value));
        }
        return buildNode(value, def(expected), null);
    }

    /**
     * One node of a sum family: attributes first, then the family test, then the fields, exactly as
     * the generated {@code obj2ast_} functions order their checks.
     */
    private static Ast family(Object value, String family) {
        Position position = positioned(family) ? position(value, family) : null;
        if (!(value instanceof Node node) || !family.equals(familyOf(node.kind()))) {
            throw typeError("expected some sort of " + family + ", but got " + repr(value));
        }
        return buildNode(value, def(node.kind()), position);
    }

    /** One product type: read its fields off whatever object was handed over, as CPython does. */
    private static Ast product(Object value, String family) {
        Position position = positioned(family) ? position(value, family) : null;
        return buildNode(value, def(canonical(family)), position);
    }

    private static Ast buildNode(Object source, NodeDef definition, Position position) {
        Map<String, Object> fields =
                source instanceof Node node ? node.fields() : Map.of();
        List<Field> declared = definition.fields;
        Object[] converted = new Object[declared.size()];
        for (int i = 0; i < declared.size(); i++) {
            Field field = declared.get(i);
            converted[i] = field(field, fields, definition.kind);
        }
        for (int i = 0; i < declared.size(); i++) {
            Field field = declared.get(i);
            if (requiredPointer(field.type) && converted[i] == null) {
                throw valueError("field '" + field.name + "' is required for " + definition.kind);
            }
        }
        Object[] pairs = new Object[declared.size() * 2];
        for (int i = 0; i < declared.size(); i++) {
            pairs[i * 2] = declared.get(i).name;
            pairs[i * 2 + 1] = converted[i];
        }
        Ast out = Ast.node(definition.kind, pairs);
        if (position != null) {
            out.at(position.lineno, position.colOffset, position.endLineno, position.endColOffset);
        }
        return out;
    }

    private static Object field(Field field, Map<String, Object> fields, String kind) {
        boolean present = fields.containsKey(field.name);
        Object value = fields.get(field.name);
        return switch (field.type) {
            case IDENTIFIER -> {
                if (!present) {
                    throw missing(field, kind);
                }
                yield identifier(value);
            }
            case IDENTIFIER_OPT -> present ? identifier(value) : null;
            case IDENTIFIER_LIST -> list(field, fields, kind, item -> identifier(item), true);
            case INT -> {
                if (!present) {
                    throw missing(field, kind);
                }
                yield toInt(value);
            }
            // CPython's obj2ast stores 0 for an absent optional int, so the C struct never holds
            // "no value"; the only int? field is ImportFrom.level.
            case INT_OPT -> present && value != null ? Integer.valueOf(toInt(value)) : Integer.valueOf(0);
            case STRING -> {
                if (!present) {
                    throw missing(field, kind);
                }
                yield string(value);
            }
            case STRING_OPT -> present ? string(value) : null;
            case CONSTANT -> {
                if (!present) {
                    throw missing(field, kind);
                }
                yield constantValue(value);
            }
            case EXPR -> {
                if (!present) {
                    throw missing(field, kind);
                }
                yield value == null ? null : family(value, "expr");
            }
            case EXPR_OPT -> present && value != null ? family(value, "expr") : null;
            case EXPR_LIST -> list(field, fields, kind, item -> item == null ? null : family(item, "expr"), true);
            case EXPR_OPT_LIST ->
                    list(field, fields, kind, item -> item == null ? null : family(item, "expr"), true);
            case STMT -> {
                if (!present) {
                    throw missing(field, kind);
                }
                yield value == null ? null : family(value, "stmt");
            }
            case STMT_LIST -> list(field, fields, kind, item -> item == null ? null : family(item, "stmt"), true);
            case PATTERN -> {
                if (!present) {
                    throw missing(field, kind);
                }
                yield value == null ? null : family(value, "pattern");
            }
            case PATTERN_OPT -> present && value != null ? family(value, "pattern") : null;
            case PATTERN_LIST -> list(field, fields, kind, TreeSource::patternItem, false);
            case TYPE_PARAM_LIST -> list(field, fields, kind, TreeSource::typeParamItem, false);
            case TYPE_IGNORE_LIST -> list(field, fields, kind, item -> product(item, "type_ignore"), false);
            case ALIAS_LIST -> list(field, fields, kind, item -> product(item, "alias"), false);
            case KEYWORD_LIST -> list(field, fields, kind, item -> product(item, "keyword"), false);
            case WITHITEM_LIST -> list(field, fields, kind, item -> product(item, "withitem"), false);
            case COMPREHENSION_LIST -> list(field, fields, kind, item -> product(item, "comprehension"), false);
            case MATCH_CASE_LIST -> list(field, fields, kind, item -> product(item, "match_case"), false);
            case EXCEPT_HANDLER_LIST -> list(field, fields, kind, TreeSource::handlerItem, false);
            case ARG_LIST -> list(field, fields, kind, item -> product(item, "arg"), false);
            case ARG -> {
                if (!present) {
                    throw missing(field, kind);
                }
                yield product(value, "arg");
            }
            case ARG_OPT -> present && value != null ? product(value, "arg") : null;
            case ARGUMENTS -> {
                if (!present) {
                    throw missing(field, kind);
                }
                yield product(value, "arguments");
            }
            case BOOLOP -> enumField(field, fields, kind, "boolop");
            case OPERATOR -> enumField(field, fields, kind, "operator");
            case UNARYOP -> enumField(field, fields, kind, "unaryop");
            case CMPOP -> enumField(field, fields, kind, "cmpop");
            case EXPR_CONTEXT -> enumField(field, fields, kind, "expr_context");
            case CMPOP_LIST -> list(field, fields, kind, item -> enumValue(item, "cmpop"), false);
        };
    }

    private static Object enumField(Field field, Map<String, Object> fields, String kind, String family) {
        if (!fields.containsKey(field.name)) {
            throw missing(field, kind);
        }
        return enumValue(fields.get(field.name), family);
    }

    private static Ast enumValue(Object value, String family) {
        if (!(value instanceof Node node) || !family.equals(familyOf(node.kind()))) {
            throw typeError("expected some sort of " + family + ", but got " + repr(value));
        }
        return Ast.node(node.kind());
    }

    private static Ast patternItem(Object item) {
        if (item == null) {
            throw typeError("expected some sort of pattern, but got None");
        }
        return family(item, "pattern");
    }

    private static Ast typeParamItem(Object item) {
        if (item == null) {
            throw typeError("expected some sort of type_param, but got None");
        }
        return family(item, "type_param");
    }

    private static Ast handlerItem(Object item) {
        if (item == null) {
            throw typeError("expected some sort of excepthandler, but got None");
        }
        return family(item, "excepthandler");
    }

    private static List<Object> list(
            Field field, Map<String, Object> fields, String kind, ItemReader reader, boolean nullAllowed) {
        if (!fields.containsKey(field.name)) {
            return new ArrayList<>();
        }
        Object value = fields.get(field.name);
        if (!(value instanceof ListValue list)) {
            throw typeError(
                    kind + " field \"" + field.name + "\" must be a list, not a " + typeName(value));
        }
        List<Object> out = new ArrayList<>(list.items().size());
        for (Object item : list.items()) {
            if (item == null && nullAllowed) {
                out.add(null);
            } else {
                out.add(reader.read(item));
            }
        }
        return out;
    }

    private interface ItemReader {
        Object read(Object item);
    }

    private static String identifier(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof String text) {
            return text;
        }
        throw typeError("AST identifier must be of type str");
    }

    private static String string(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof String text) {
            return text;
        }
        if (value instanceof byte[] bytes) {
            return new String(bytes, StandardCharsets.UTF_8);
        }
        throw typeError("AST string must be of type str");
    }

    private static int toInt(Object value) {
        BigInteger integer;
        if (value instanceof BigInteger big) {
            integer = big;
        } else if (value instanceof Boolean flag) {
            return flag ? 1 : 0;
        } else if (value instanceof Integer number) {
            integer = BigInteger.valueOf(number);
        } else if (value instanceof Long number) {
            integer = BigInteger.valueOf(number);
        } else {
            throw valueError("invalid integer value: " + repr(value));
        }
        if (integer.bitLength() > 31) {
            throw refused("OverflowError", "Python int too large to convert to C int");
        }
        return integer.intValue();
    }

    private static Object constantValue(Object value) {
        if (value instanceof TupleValue tuple) {
            List<Object> items = new ArrayList<>(tuple.items().size());
            for (Object item : tuple.items()) {
                items.add(constantValue(item));
            }
            return new Ast.TupleConstant(items);
        }
        if (value instanceof FrozenSetValue set) {
            List<Object> items = new ArrayList<>(set.items().size());
            for (Object item : set.items()) {
                items.add(constantValue(item));
            }
            return new Ast.FrozenSetConstant(items);
        }
        return value;
    }

    private static boolean requiredPointer(Type type) {
        return switch (type) {
            case IDENTIFIER, STRING, EXPR, STMT, PATTERN, ARGUMENTS, ARG, BOOLOP, OPERATOR, UNARYOP,
                    CMPOP, EXPR_CONTEXT -> true;
            default -> false;
        };
    }

    private static SourceRefused missing(Field field, String kind) {
        return typeError("required field \"" + field.name + "\" missing from " + kind);
    }

    private static boolean positioned(String family) {
        return switch (family) {
            case "stmt", "expr", "pattern", "type_param", "excepthandler", "arg", "keyword", "alias" ->
                    true;
            default -> false;
        };
    }

    private static boolean endRequired(String family) {
        return "pattern".equals(family) || "type_param".equals(family);
    }

    private static String canonical(String family) {
        return "type_ignore".equals(family) ? "TypeIgnore" : family;
    }

    private static String familyOf(String kind) {
        NodeDef definition = DEFS.get(kind);
        return definition == null ? null : definition.family;
    }

    private record Position(int lineno, int colOffset, int endLineno, int endColOffset) {
    }

    private static Position position(Object value, String family) {
        int lineno = requiredInt(value, "lineno", family);
        int col = requiredInt(value, "col_offset", family);
        int endLineno;
        int endCol;
        if (endRequired(family)) {
            endLineno = requiredInt(value, "end_lineno", family);
            endCol = requiredInt(value, "end_col_offset", family);
        } else {
            endLineno = optionalInt(value, "end_lineno", lineno);
            endCol = optionalInt(value, "end_col_offset", col);
        }
        return new Position(lineno, col, endLineno, endCol);
    }

    private static int requiredInt(Object value, String name, String family) {
        if (!(value instanceof Node node) || !node.fields().containsKey(name)) {
            throw typeError("required field \"" + name + "\" missing from " + family);
        }
        return toInt(node.fields().get(name));
    }

    private static int optionalInt(Object value, String name, int fallback) {
        if (!(value instanceof Node node) || !node.fields().containsKey(name)
                || node.fields().get(name) == null) {
            return fallback;
        }
        return toInt(node.fields().get(name));
    }

    // ---------------------------------------------------------------- reporting

    private static String typeName(Object value) {
        if (value == null) {
            return "NoneType";
        }
        if (value instanceof Node node) {
            return node.typeName();
        }
        if (value instanceof Opaque opaque) {
            return opaque.typeName();
        }
        if (value instanceof TypeRef) {
            return "type";
        }
        if (value instanceof String) {
            return "str";
        }
        if (value instanceof Boolean) {
            return "bool";
        }
        if (value instanceof BigInteger) {
            return "int";
        }
        if (value instanceof Double) {
            return "float";
        }
        if (value instanceof Ast.Complex) {
            return "complex";
        }
        if (value instanceof byte[]) {
            return "bytes";
        }
        if (value instanceof ByteArrayValue) {
            return "bytearray";
        }
        if (value instanceof TupleValue) {
            return "tuple";
        }
        if (value instanceof ListValue) {
            return "list";
        }
        if (value instanceof SetValue) {
            return "set";
        }
        if (value instanceof FrozenSetValue) {
            return "frozenset";
        }
        if (value instanceof DictValue) {
            return "dict";
        }
        if (value == Ast.ELLIPSIS) {
            return "ellipsis";
        }
        return value.getClass().getSimpleName();
    }

    /** Python {@code repr}, for the messages that quote the offending value. */
    private static String repr(Object value) {
        return repr(value, 0);
    }

    private static String repr(Object value, int depth) {
        if (value == null) {
            return "None";
        }
        if (value instanceof Node node) {
            if (depth >= 3) {
                return node.typeName() + "(...)";
            }
            StringBuilder sb = new StringBuilder(node.typeName()).append('(');
            NodeDef definition = DEFS.get(node.kind());
            boolean first = true;
            if (definition != null) {
                for (Field field : definition.fields) {
                    if (!node.fields().containsKey(field.name)) {
                        continue;
                    }
                    if (!first) {
                        sb.append(", ");
                    }
                    first = false;
                    sb.append(field.name).append('=').append(repr(node.fields().get(field.name), depth + 1));
                }
            }
            return sb.append(')').toString();
        }
        if (value instanceof Opaque opaque) {
            return "<" + opaque.typeName() + " object>";
        }
        if (value instanceof TypeRef type) {
            return "<class '" + type.name() + "'>";
        }
        if (value instanceof String text) {
            return Ast.strRepr(text);
        }
        if (value instanceof Boolean flag) {
            return flag ? "True" : "False";
        }
        if (value instanceof BigInteger integer) {
            return integer.toString();
        }
        if (value instanceof Double number) {
            return Ast.floatRepr(number);
        }
        if (value instanceof Ast.Complex complex) {
            return Ast.complexRepr(complex);
        }
        if (value instanceof byte[] bytes) {
            return Ast.bytesRepr(bytes);
        }
        if (value instanceof ByteArrayValue array) {
            return "bytearray(" + Ast.bytesRepr(array.bytes()) + ")";
        }
        if (value == Ast.ELLIPSIS) {
            return "Ellipsis";
        }
        if (value instanceof TupleValue tuple) {
            return sequence(tuple.items(), '(', ')', depth);
        }
        if (value instanceof ListValue list) {
            return sequence(list.items(), '[', ']', depth);
        }
        if (value instanceof SetValue set) {
            return set.items().isEmpty() ? "set()" : sequence(set.items(), '{', '}', depth);
        }
        if (value instanceof FrozenSetValue set) {
            return set.items().isEmpty()
                    ? "frozenset()"
                    : "frozenset(" + sequence(set.items(), '{', '}', depth) + ")";
        }
        if (value instanceof DictValue dict) {
            StringBuilder sb = new StringBuilder("{");
            boolean first = true;
            for (Map.Entry<Object, Object> entry : dict.entries().entrySet()) {
                if (!first) {
                    sb.append(", ");
                }
                first = false;
                sb.append(repr(entry.getKey(), depth + 1))
                        .append(": ")
                        .append(repr(entry.getValue(), depth + 1));
            }
            return sb.append('}').toString();
        }
        return "<object>";
    }

    private static String sequence(List<Object> items, char open, char close, int depth) {
        StringBuilder sb = new StringBuilder().append(open);
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(repr(items.get(i), depth + 1));
        }
        if (open == '(' && items.size() == 1) {
            sb.append(',');
        }
        return sb.append(close).toString();
    }

    private static SourceRefused typeError(String message) {
        return refused("TypeError", message);
    }

    private static SourceRefused valueError(String message) {
        return refused("ValueError", message);
    }

    private static SourceRefused refused(String type, String message) {
        return new SourceRefused(
                type + ": " + message,
                type,
                message,
                null,
                SourceRefused.ABSENT,
                SourceRefused.ABSENT,
                null,
                SourceRefused.ABSENT,
                SourceRefused.ABSENT);
    }

    // ---------------------------------------------------------------- field table

    private enum Type {
        IDENTIFIER,
        IDENTIFIER_OPT,
        IDENTIFIER_LIST,
        INT,
        INT_OPT,
        STRING,
        STRING_OPT,
        CONSTANT,
        EXPR,
        EXPR_OPT,
        EXPR_LIST,
        EXPR_OPT_LIST,
        STMT,
        STMT_LIST,
        PATTERN,
        PATTERN_OPT,
        PATTERN_LIST,
        TYPE_PARAM_LIST,
        TYPE_IGNORE_LIST,
        ALIAS_LIST,
        KEYWORD_LIST,
        WITHITEM_LIST,
        COMPREHENSION_LIST,
        MATCH_CASE_LIST,
        EXCEPT_HANDLER_LIST,
        ARG_LIST,
        ARG,
        ARG_OPT,
        ARGUMENTS,
        BOOLOP,
        OPERATOR,
        UNARYOP,
        CMPOP,
        CMPOP_LIST,
        EXPR_CONTEXT
    }

    private record Field(String name, Type type) {
    }

    private record NodeDef(String kind, String family, List<Field> fields) {
    }

    private static final Map<String, NodeDef> DEFS = new LinkedHashMap<>();

    private static NodeDef def(String kind) {
        NodeDef definition = DEFS.get(kind);
        if (definition == null) {
            throw new IllegalStateException("unknown tree node " + kind);
        }
        return definition;
    }

    private static Field f(String name, Type type) {
        return new Field(name, type);
    }

    private static void node(String kind, String family, Field... fields) {
        DEFS.put(kind, new NodeDef(kind, family, List.of(fields)));
    }

    static {
        node("Module", "mod", f("body", Type.STMT_LIST), f("type_ignores", Type.TYPE_IGNORE_LIST));
        node("Interactive", "mod", f("body", Type.STMT_LIST));
        node("Expression", "mod", f("body", Type.EXPR));
        node("FunctionType", "mod",
                f("argtypes", Type.EXPR_LIST), f("returns", Type.EXPR));

        node("FunctionDef", "stmt",
                f("name", Type.IDENTIFIER), f("args", Type.ARGUMENTS), f("body", Type.STMT_LIST),
                f("decorator_list", Type.EXPR_LIST), f("returns", Type.EXPR_OPT),
                f("type_comment", Type.STRING_OPT), f("type_params", Type.TYPE_PARAM_LIST));
        node("AsyncFunctionDef", "stmt",
                f("name", Type.IDENTIFIER), f("args", Type.ARGUMENTS), f("body", Type.STMT_LIST),
                f("decorator_list", Type.EXPR_LIST), f("returns", Type.EXPR_OPT),
                f("type_comment", Type.STRING_OPT), f("type_params", Type.TYPE_PARAM_LIST));
        node("ClassDef", "stmt",
                f("name", Type.IDENTIFIER), f("bases", Type.EXPR_LIST),
                f("keywords", Type.KEYWORD_LIST), f("body", Type.STMT_LIST),
                f("decorator_list", Type.EXPR_LIST), f("type_params", Type.TYPE_PARAM_LIST));
        node("Return", "stmt", f("value", Type.EXPR_OPT));
        node("Delete", "stmt", f("targets", Type.EXPR_LIST));
        node("Assign", "stmt",
                f("targets", Type.EXPR_LIST), f("value", Type.EXPR),
                f("type_comment", Type.STRING_OPT));
        node("TypeAlias", "stmt",
                f("name", Type.EXPR), f("type_params", Type.TYPE_PARAM_LIST), f("value", Type.EXPR));
        node("AugAssign", "stmt",
                f("target", Type.EXPR), f("op", Type.OPERATOR), f("value", Type.EXPR));
        node("AnnAssign", "stmt",
                f("target", Type.EXPR), f("annotation", Type.EXPR), f("value", Type.EXPR_OPT),
                f("simple", Type.INT));
        node("For", "stmt",
                f("target", Type.EXPR), f("iter", Type.EXPR), f("body", Type.STMT_LIST),
                f("orelse", Type.STMT_LIST), f("type_comment", Type.STRING_OPT));
        node("AsyncFor", "stmt",
                f("target", Type.EXPR), f("iter", Type.EXPR), f("body", Type.STMT_LIST),
                f("orelse", Type.STMT_LIST), f("type_comment", Type.STRING_OPT));
        node("While", "stmt",
                f("test", Type.EXPR), f("body", Type.STMT_LIST), f("orelse", Type.STMT_LIST));
        node("If", "stmt",
                f("test", Type.EXPR), f("body", Type.STMT_LIST), f("orelse", Type.STMT_LIST));
        node("With", "stmt",
                f("items", Type.WITHITEM_LIST), f("body", Type.STMT_LIST),
                f("type_comment", Type.STRING_OPT));
        node("AsyncWith", "stmt",
                f("items", Type.WITHITEM_LIST), f("body", Type.STMT_LIST),
                f("type_comment", Type.STRING_OPT));
        node("Match", "stmt",
                f("subject", Type.EXPR), f("cases", Type.MATCH_CASE_LIST));
        node("Raise", "stmt", f("exc", Type.EXPR_OPT), f("cause", Type.EXPR_OPT));
        node("Try", "stmt",
                f("body", Type.STMT_LIST), f("handlers", Type.EXCEPT_HANDLER_LIST),
                f("orelse", Type.STMT_LIST), f("finalbody", Type.STMT_LIST));
        node("TryStar", "stmt",
                f("body", Type.STMT_LIST), f("handlers", Type.EXCEPT_HANDLER_LIST),
                f("orelse", Type.STMT_LIST), f("finalbody", Type.STMT_LIST));
        node("Assert", "stmt", f("test", Type.EXPR), f("msg", Type.EXPR_OPT));
        node("Import", "stmt", f("names", Type.ALIAS_LIST));
        node("ImportFrom", "stmt",
                f("module", Type.IDENTIFIER_OPT), f("names", Type.ALIAS_LIST),
                f("level", Type.INT_OPT));
        node("Global", "stmt", f("names", Type.IDENTIFIER_LIST));
        node("Nonlocal", "stmt", f("names", Type.IDENTIFIER_LIST));
        node("Expr", "stmt", f("value", Type.EXPR));
        node("Pass", "stmt");
        node("Break", "stmt");
        node("Continue", "stmt");

        node("BoolOp", "expr", f("op", Type.BOOLOP), f("values", Type.EXPR_LIST));
        node("NamedExpr", "expr", f("target", Type.EXPR), f("value", Type.EXPR));
        node("BinOp", "expr",
                f("left", Type.EXPR), f("op", Type.OPERATOR), f("right", Type.EXPR));
        node("UnaryOp", "expr", f("op", Type.UNARYOP), f("operand", Type.EXPR));
        node("Lambda", "expr", f("args", Type.ARGUMENTS), f("body", Type.EXPR));
        node("IfExp", "expr",
                f("test", Type.EXPR), f("body", Type.EXPR), f("orelse", Type.EXPR));
        node("Dict", "expr", f("keys", Type.EXPR_OPT_LIST), f("values", Type.EXPR_LIST));
        node("Set", "expr", f("elts", Type.EXPR_LIST));
        node("ListComp", "expr",
                f("elt", Type.EXPR), f("generators", Type.COMPREHENSION_LIST));
        node("SetComp", "expr",
                f("elt", Type.EXPR), f("generators", Type.COMPREHENSION_LIST));
        node("DictComp", "expr",
                f("key", Type.EXPR), f("value", Type.EXPR),
                f("generators", Type.COMPREHENSION_LIST));
        node("GeneratorExp", "expr",
                f("elt", Type.EXPR), f("generators", Type.COMPREHENSION_LIST));
        node("Await", "expr", f("value", Type.EXPR));
        node("Yield", "expr", f("value", Type.EXPR_OPT));
        node("YieldFrom", "expr", f("value", Type.EXPR));
        node("Compare", "expr",
                f("left", Type.EXPR), f("ops", Type.CMPOP_LIST),
                f("comparators", Type.EXPR_LIST));
        node("Call", "expr",
                f("func", Type.EXPR), f("args", Type.EXPR_LIST), f("keywords", Type.KEYWORD_LIST));
        node("FormattedValue", "expr",
                f("value", Type.EXPR), f("conversion", Type.INT), f("format_spec", Type.EXPR_OPT));
        node("Interpolation", "expr",
                f("value", Type.EXPR), f("str", Type.CONSTANT), f("conversion", Type.INT),
                f("format_spec", Type.EXPR_OPT));
        node("JoinedStr", "expr", f("values", Type.EXPR_LIST));
        node("TemplateStr", "expr", f("values", Type.EXPR_LIST));
        node("Constant", "expr", f("value", Type.CONSTANT), f("kind", Type.STRING_OPT));
        node("Attribute", "expr",
                f("value", Type.EXPR), f("attr", Type.IDENTIFIER), f("ctx", Type.EXPR_CONTEXT));
        node("Subscript", "expr",
                f("value", Type.EXPR), f("slice", Type.EXPR), f("ctx", Type.EXPR_CONTEXT));
        node("Starred", "expr", f("value", Type.EXPR), f("ctx", Type.EXPR_CONTEXT));
        node("Name", "expr", f("id", Type.IDENTIFIER), f("ctx", Type.EXPR_CONTEXT));
        node("List", "expr", f("elts", Type.EXPR_LIST), f("ctx", Type.EXPR_CONTEXT));
        node("Tuple", "expr", f("elts", Type.EXPR_LIST), f("ctx", Type.EXPR_CONTEXT));
        node("Slice", "expr",
                f("lower", Type.EXPR_OPT), f("upper", Type.EXPR_OPT), f("step", Type.EXPR_OPT));

        node("Load", "expr_context");
        node("Store", "expr_context");
        node("Del", "expr_context");

        node("And", "boolop");
        node("Or", "boolop");

        node("Add", "operator");
        node("Sub", "operator");
        node("Mult", "operator");
        node("MatMult", "operator");
        node("Div", "operator");
        node("Mod", "operator");
        node("Pow", "operator");
        node("LShift", "operator");
        node("RShift", "operator");
        node("BitOr", "operator");
        node("BitXor", "operator");
        node("BitAnd", "operator");
        node("FloorDiv", "operator");

        node("Invert", "unaryop");
        node("Not", "unaryop");
        node("UAdd", "unaryop");
        node("USub", "unaryop");

        node("Eq", "cmpop");
        node("NotEq", "cmpop");
        node("Lt", "cmpop");
        node("LtE", "cmpop");
        node("Gt", "cmpop");
        node("GtE", "cmpop");
        node("Is", "cmpop");
        node("IsNot", "cmpop");
        node("In", "cmpop");
        node("NotIn", "cmpop");

        node("comprehension", "comprehension",
                f("target", Type.EXPR), f("iter", Type.EXPR), f("ifs", Type.EXPR_LIST),
                f("is_async", Type.INT));
        node("ExceptHandler", "excepthandler",
                f("type", Type.EXPR_OPT), f("name", Type.IDENTIFIER_OPT), f("body", Type.STMT_LIST));
        node("arguments", "arguments",
                f("posonlyargs", Type.ARG_LIST), f("args", Type.ARG_LIST),
                f("vararg", Type.ARG_OPT), f("kwonlyargs", Type.ARG_LIST),
                f("kw_defaults", Type.EXPR_OPT_LIST), f("kwarg", Type.ARG_OPT),
                f("defaults", Type.EXPR_LIST));
        node("arg", "arg",
                f("arg", Type.IDENTIFIER), f("annotation", Type.EXPR_OPT),
                f("type_comment", Type.STRING_OPT));
        node("keyword", "keyword", f("arg", Type.IDENTIFIER_OPT), f("value", Type.EXPR));
        node("alias", "alias", f("name", Type.IDENTIFIER), f("asname", Type.IDENTIFIER_OPT));
        node("withitem", "withitem",
                f("context_expr", Type.EXPR), f("optional_vars", Type.EXPR_OPT));
        node("match_case", "match_case",
                f("pattern", Type.PATTERN), f("guard", Type.EXPR_OPT), f("body", Type.STMT_LIST));

        node("MatchValue", "pattern", f("value", Type.EXPR));
        node("MatchSingleton", "pattern", f("value", Type.CONSTANT));
        node("MatchSequence", "pattern", f("patterns", Type.PATTERN_LIST));
        node("MatchMapping", "pattern",
                f("keys", Type.EXPR_LIST), f("patterns", Type.PATTERN_LIST),
                f("rest", Type.IDENTIFIER_OPT));
        node("MatchClass", "pattern",
                f("cls", Type.EXPR), f("patterns", Type.PATTERN_LIST),
                f("kwd_attrs", Type.IDENTIFIER_LIST), f("kwd_patterns", Type.PATTERN_LIST));
        node("MatchStar", "pattern", f("name", Type.IDENTIFIER_OPT));
        node("MatchAs", "pattern", f("pattern", Type.PATTERN_OPT), f("name", Type.IDENTIFIER_OPT));
        node("MatchOr", "pattern", f("patterns", Type.PATTERN_LIST));

        node("TypeIgnore", "type_ignore", f("lineno", Type.INT), f("tag", Type.STRING));

        node("TypeVar", "type_param",
                f("name", Type.IDENTIFIER), f("bound", Type.EXPR_OPT),
                f("default_value", Type.EXPR_OPT));
        node("ParamSpec", "type_param",
                f("name", Type.IDENTIFIER), f("default_value", Type.EXPR_OPT));
        node("TypeVarTuple", "type_param",
                f("name", Type.IDENTIFIER), f("default_value", Type.EXPR_OPT));
    }

    // ---------------------------------------------------------------- validation

    private static void validate(Ast root) {
        switch (root.kind()) {
            case "Module" -> validateStmts(seq(root, "body"));
            case "Interactive" -> validateStmts(seq(root, "body"));
            case "Expression" -> validateExpr(child(root, "body"), "Load");
            case "FunctionType" -> {
                validateExprs(seq(root, "argtypes"), "Load", false);
                validateExpr(child(root, "returns"), "Load");
            }
            default -> throw new IllegalStateException("unexpected root " + root.kind());
        }
    }

    private static void validateStmts(List<Object> body) {
        for (Object item : body) {
            if (item == null) {
                throw valueError("None disallowed in statement list");
            }
            validateStmt((Ast) item);
        }
    }

    private static void validateStmt(Ast stmt) {
        positions(stmt);
        switch (stmt.kind()) {
            case "FunctionDef", "AsyncFunctionDef" -> {
                validateBody(seq(stmt, "body"), stmt.kind());
                validateName(text(stmt, "name"));
                validateTypeParams(seq(stmt, "type_params"));
                validateArguments(child(stmt, "args"));
                validateExprs(seq(stmt, "decorator_list"), "Load", false);
                Ast returns = child(stmt, "returns");
                if (returns != null) {
                    validateExpr(returns, "Load");
                }
            }
            case "ClassDef" -> {
                validateBody(seq(stmt, "body"), "ClassDef");
                validateName(text(stmt, "name"));
                validateTypeParams(seq(stmt, "type_params"));
                validateExprs(seq(stmt, "bases"), "Load", false);
                validateKeywords(seq(stmt, "keywords"));
                validateExprs(seq(stmt, "decorator_list"), "Load", false);
            }
            case "Return" -> {
                Ast value = child(stmt, "value");
                if (value != null) {
                    validateExpr(value, "Load");
                }
            }
            case "Delete" -> validateAssignList(seq(stmt, "targets"), "Del");
            case "Assign" -> {
                validateAssignList(seq(stmt, "targets"), "Store");
                validateExpr(child(stmt, "value"), "Load");
            }
            case "AugAssign" -> {
                validateExpr(child(stmt, "target"), "Store");
                validateExpr(child(stmt, "value"), "Load");
            }
            case "AnnAssign" -> {
                if (!"Name".equals(child(stmt, "target").kind()) && number(stmt, "simple") != 0) {
                    throw typeError("AnnAssign with simple non-Name target");
                }
                validateExpr(child(stmt, "target"), "Store");
                Ast value = child(stmt, "value");
                if (value != null) {
                    validateExpr(value, "Load");
                }
                validateExpr(child(stmt, "annotation"), "Load");
            }
            case "TypeAlias" -> {
                if (!"Name".equals(child(stmt, "name").kind())) {
                    throw typeError("TypeAlias with non-Name name");
                }
                validateExpr(child(stmt, "name"), "Store");
                validateTypeParams(seq(stmt, "type_params"));
                validateExpr(child(stmt, "value"), "Load");
            }
            case "For", "AsyncFor" -> {
                validateExpr(child(stmt, "target"), "Store");
                validateExpr(child(stmt, "iter"), "Load");
                validateBody(seq(stmt, "body"), stmt.kind());
                validateStmts(seq(stmt, "orelse"));
            }
            case "While", "If" -> {
                validateExpr(child(stmt, "test"), "Load");
                validateBody(seq(stmt, "body"), stmt.kind());
                validateStmts(seq(stmt, "orelse"));
            }
            case "With", "AsyncWith" -> {
                List<Object> items = seq(stmt, "items");
                validateNonEmpty(items, "items", stmt.kind());
                for (Object item : items) {
                    Ast with = (Ast) item;
                    validateExpr(child(with, "context_expr"), "Load");
                    Ast optional = child(with, "optional_vars");
                    if (optional != null) {
                        validateExpr(optional, "Store");
                    }
                }
                validateBody(seq(stmt, "body"), stmt.kind());
            }
            case "Match" -> {
                validateExpr(child(stmt, "subject"), "Load");
                List<Object> cases = seq(stmt, "cases");
                validateNonEmpty(cases, "cases", "Match");
                for (Object item : cases) {
                    Ast matchCase = (Ast) item;
                    validatePattern(child(matchCase, "pattern"), false);
                    Ast guard = child(matchCase, "guard");
                    if (guard != null) {
                        validateExpr(guard, "Load");
                    }
                    validateBody(seq(matchCase, "body"), "match_case");
                }
            }
            case "Raise" -> {
                Ast exc = child(stmt, "exc");
                Ast cause = child(stmt, "cause");
                if (exc != null) {
                    validateExpr(exc, "Load");
                    if (cause != null) {
                        validateExpr(cause, "Load");
                    }
                } else if (cause != null) {
                    throw valueError("Raise with cause but no exception");
                }
            }
            case "Try", "TryStar" -> validateTry(stmt);
            case "Assert" -> {
                validateExpr(child(stmt, "test"), "Load");
                Ast msg = child(stmt, "msg");
                if (msg != null) {
                    validateExpr(msg, "Load");
                }
            }
            case "Import" -> validateImportNames(seq(stmt, "names"), "names", "Import");
            case "ImportFrom" -> {
                if (number(stmt, "level") < 0) {
                    throw valueError("Negative ImportFrom level");
                }
                validateImportNames(seq(stmt, "names"), "names", "ImportFrom");
            }
            case "Global" -> validateNonEmpty(seq(stmt, "names"), "names", "Global");
            case "Nonlocal" -> validateNonEmpty(seq(stmt, "names"), "names", "Nonlocal");
            case "Expr" -> validateExpr(child(stmt, "value"), "Load");
            case "Pass", "Break", "Continue" -> {
            }
            default -> throw new IllegalStateException("unexpected statement " + stmt.kind());
        }
    }

    private static void validateTry(Ast stmt) {
        String owner = stmt.kind();
        validateBody(seq(stmt, "body"), owner);
        List<Object> handlers = seq(stmt, "handlers");
        List<Object> orelse = seq(stmt, "orelse");
        List<Object> finalbody = seq(stmt, "finalbody");
        if (handlers.isEmpty() && finalbody.isEmpty()) {
            throw valueError(owner + " has neither except handlers nor finalbody");
        }
        if (handlers.isEmpty() && !orelse.isEmpty()) {
            throw valueError(owner + " has orelse but no except handlers");
        }
        for (Object item : handlers) {
            Ast handler = (Ast) item;
            positions(handler);
            Ast type = child(handler, "type");
            if (type != null) {
                validateExpr(type, "Load");
            }
            if ("Try".equals(owner)) {
                String name = text(handler, "name");
                if (name != null) {
                    validateName(name);
                }
            }
            validateBody(seq(handler, "body"), "ExceptHandler");
        }
        validateStmts(finalbody);
        validateStmts(orelse);
    }

    private static void validateExprs(List<Object> exprs, String ctx, boolean nullOk) {
        for (Object item : exprs) {
            if (item == null) {
                if (!nullOk) {
                    throw valueError("None disallowed in expression list");
                }
            } else {
                validateExpr((Ast) item, ctx);
            }
        }
    }

    private static void validateExpr(Ast exp, String ctx) {
        positions(exp);
        String actual;
        boolean check = true;
        switch (exp.kind()) {
            case "Attribute", "Subscript", "Starred", "List", "Tuple" -> actual = context(exp);
            case "Name" -> {
                validateName(text(exp, "id"));
                actual = context(exp);
            }
            default -> {
                if (!"Load".equals(ctx)) {
                    throw valueError(
                            "expression which can't be assigned to in " + ctx + " context");
                }
                check = false;
                actual = "Load";
            }
        }
        if (check && !actual.equals(ctx)) {
            throw valueError(
                    "expression must have " + ctx + " context but has " + actual + " instead");
        }

        switch (exp.kind()) {
            case "BoolOp" -> {
                List<Object> values = seq(exp, "values");
                if (values.size() < 2) {
                    throw valueError("BoolOp with less than 2 values");
                }
                validateExprs(values, "Load", false);
            }
            case "BinOp" -> {
                validateExpr(child(exp, "left"), "Load");
                validateExpr(child(exp, "right"), "Load");
            }
            case "UnaryOp" -> validateExpr(child(exp, "operand"), "Load");
            case "Lambda" -> {
                validateArguments(child(exp, "args"));
                validateExpr(child(exp, "body"), "Load");
            }
            case "IfExp" -> {
                validateExpr(child(exp, "test"), "Load");
                validateExpr(child(exp, "body"), "Load");
                validateExpr(child(exp, "orelse"), "Load");
            }
            case "Dict" -> {
                List<Object> keys = seq(exp, "keys");
                List<Object> values = seq(exp, "values");
                if (keys.size() != values.size()) {
                    throw valueError("Dict doesn't have the same number of keys as values");
                }
                validateExprs(keys, "Load", true);
                validateExprs(values, "Load", false);
            }
            case "Set" -> validateExprs(seq(exp, "elts"), "Load", false);
            case "ListComp", "SetComp", "GeneratorExp" -> {
                validateComprehension(seq(exp, "generators"));
                validateExpr(child(exp, "elt"), "Load");
            }
            case "DictComp" -> {
                validateComprehension(seq(exp, "generators"));
                validateExpr(child(exp, "key"), "Load");
                validateExpr(child(exp, "value"), "Load");
            }
            case "Yield" -> {
                Ast value = child(exp, "value");
                if (value != null) {
                    validateExpr(value, "Load");
                }
            }
            case "YieldFrom" -> validateExpr(child(exp, "value"), "Load");
            case "Await" -> validateExpr(child(exp, "value"), "Load");
            case "Compare" -> {
                List<Object> comparators = seq(exp, "comparators");
                if (comparators.isEmpty()) {
                    throw valueError("Compare with no comparators");
                }
                if (comparators.size() != seq(exp, "ops").size()) {
                    throw valueError("Compare has a different number of comparators and operands");
                }
                validateExprs(comparators, "Load", false);
                validateExpr(child(exp, "left"), "Load");
            }
            case "Call" -> {
                validateExpr(child(exp, "func"), "Load");
                validateExprs(seq(exp, "args"), "Load", false);
                validateKeywords(seq(exp, "keywords"));
            }
            case "Constant" -> validateConstant(exp.field("value"));
            case "JoinedStr", "TemplateStr" -> validateExprs(seq(exp, "values"), "Load", false);
            case "FormattedValue", "Interpolation" -> {
                validateExpr(child(exp, "value"), "Load");
                Ast spec = child(exp, "format_spec");
                if (spec != null) {
                    validateExpr(spec, "Load");
                }
            }
            case "Attribute" -> validateExpr(child(exp, "value"), "Load");
            case "Subscript" -> {
                validateExpr(child(exp, "slice"), "Load");
                validateExpr(child(exp, "value"), "Load");
            }
            case "Starred" -> validateExpr(child(exp, "value"), ctx);
            case "Slice" -> {
                for (String part : new String[] {"lower", "upper", "step"}) {
                    Ast value = child(exp, part);
                    if (value != null) {
                        validateExpr(value, "Load");
                    }
                }
            }
            case "List" -> validateExprs(seq(exp, "elts"), ctx, false);
            case "Tuple" -> validateExprs(seq(exp, "elts"), ctx, false);
            case "NamedExpr" -> {
                if (!"Name".equals(child(exp, "target").kind())) {
                    throw typeError("NamedExpr target must be a Name");
                }
                validateExpr(child(exp, "value"), "Load");
            }
            case "Name" -> {
            }
            default -> throw new IllegalStateException("unexpected expression " + exp.kind());
        }
    }

    private static String context(Ast exp) {
        return ((Ast) exp.field("ctx")).kind();
    }

    private static void validatePattern(Ast pattern, boolean starOk) {
        positions(pattern);
        switch (pattern.kind()) {
            case "MatchValue" -> validatePatternMatchValue(child(pattern, "value"));
            case "MatchSingleton" -> {
                Object value = pattern.field("value");
                if (value != null && !(value instanceof Boolean)) {
                    throw valueError("MatchSingleton can only contain True, False and None");
                }
            }
            case "MatchSequence" -> validatePatterns(seq(pattern, "patterns"), true);
            case "MatchMapping" -> {
                List<Object> keys = seq(pattern, "keys");
                List<Object> patterns = seq(pattern, "patterns");
                if (keys.size() != patterns.size()) {
                    throw valueError(
                            "MatchMapping doesn't have the same number of keys as patterns");
                }
                String rest = text(pattern, "rest");
                if (rest != null) {
                    validateCapture(rest);
                }
                for (Object item : keys) {
                    Ast key = (Ast) item;
                    if ("Constant".equals(key.kind())) {
                        Object literal = key.field("value");
                        if (literal == null || literal instanceof Boolean) {
                            continue;
                        }
                    }
                    validatePatternMatchValue(key);
                }
                validatePatterns(patterns, false);
            }
            case "MatchClass" -> {
                List<Object> attributes = seq(pattern, "kwd_attrs");
                if (attributes.size() != seq(pattern, "kwd_patterns").size()) {
                    throw valueError(
                            "MatchClass doesn't have the same number of keyword attributes as patterns");
                }
                validateExpr(child(pattern, "cls"), "Load");
                Ast cls = child(pattern, "cls");
                while (true) {
                    if ("Name".equals(cls.kind())) {
                        break;
                    }
                    if ("Attribute".equals(cls.kind())) {
                        cls = child(cls, "value");
                        continue;
                    }
                    throw valueError(
                            "MatchClass cls field can only contain Name or Attribute nodes.");
                }
                for (Object item : attributes) {
                    validateName((String) item);
                }
                validatePatterns(seq(pattern, "patterns"), false);
                validatePatterns(seq(pattern, "kwd_patterns"), false);
            }
            case "MatchStar" -> {
                if (!starOk) {
                    throw valueError("can't use MatchStar here");
                }
                String name = text(pattern, "name");
                if (name != null) {
                    validateCapture(name);
                }
            }
            case "MatchAs" -> {
                String name = text(pattern, "name");
                if (name != null) {
                    validateCapture(name);
                }
                Ast inner = child(pattern, "pattern");
                if (inner != null) {
                    if (name == null) {
                        throw valueError(
                                "MatchAs must specify a target name if a pattern is given");
                    }
                    validatePattern(inner, false);
                }
            }
            case "MatchOr" -> {
                List<Object> patterns = seq(pattern, "patterns");
                if (patterns.size() < 2) {
                    throw valueError("MatchOr requires at least 2 patterns");
                }
                validatePatterns(patterns, false);
            }
            default -> throw new IllegalStateException("unexpected pattern " + pattern.kind());
        }
    }

    private static void validatePatterns(List<Object> patterns, boolean starOk) {
        for (Object item : patterns) {
            validatePattern((Ast) item, starOk);
        }
    }

    private static void validatePatternMatchValue(Ast exp) {
        validateExpr(exp, "Load");
        switch (exp.kind()) {
            case "Constant" -> {
                Object literal = exp.field("value");
                if (literal instanceof BigInteger
                        || literal instanceof Double
                        || literal instanceof byte[]
                        || literal instanceof Ast.Complex
                        || literal instanceof String) {
                    return;
                }
                throw valueError("unexpected constant inside of a literal pattern");
            }
            case "Attribute" -> {
            }
            case "UnaryOp" -> {
                if (!ensureLiteralNegative(exp, true, true)) {
                    throw valueError("patterns may only match literals and attribute lookups");
                }
            }
            case "BinOp" -> {
                if (!ensureLiteralComplex(exp)) {
                    throw valueError("patterns may only match literals and attribute lookups");
                }
            }
            case "JoinedStr", "TemplateStr" -> {
            }
            default -> throw valueError("patterns may only match literals and attribute lookups");
        }
    }

    private static boolean ensureLiteralNumber(Ast exp, boolean real, boolean imaginary) {
        if (!"Constant".equals(exp.kind())) {
            return false;
        }
        Object value = exp.field("value");
        return (real && (value instanceof Double || value instanceof BigInteger))
                || (imaginary && value instanceof Ast.Complex);
    }

    private static boolean ensureLiteralNegative(Ast exp, boolean real, boolean imaginary) {
        if (!"UnaryOp".equals(exp.kind()) || !"USub".equals(((Ast) exp.field("op")).kind())) {
            return false;
        }
        Ast operand = child(exp, "operand");
        if (!"Constant".equals(operand.kind())) {
            return false;
        }
        return ensureLiteralNumber(operand, real, imaginary);
    }

    private static boolean ensureLiteralComplex(Ast exp) {
        String op = ((Ast) exp.field("op")).kind();
        if (!"Add".equals(op) && !"Sub".equals(op)) {
            return false;
        }
        Ast left = child(exp, "left");
        boolean leftOk =
                switch (left.kind()) {
                    case "Constant" -> ensureLiteralNumber(left, true, false);
                    case "UnaryOp" -> ensureLiteralNegative(left, true, false);
                    default -> false;
                };
        if (!leftOk) {
            return false;
        }
        Ast right = child(exp, "right");
        return "Constant".equals(right.kind()) && ensureLiteralNumber(right, false, true);
    }

    private static void validateTypeParams(List<Object> params) {
        for (Object item : params) {
            Ast param = (Ast) item;
            positions(param);
            switch (param.kind()) {
                case "TypeVar" -> {
                    validateName(text(param, "name"));
                    Ast bound = child(param, "bound");
                    if (bound != null) {
                        validateExpr(bound, "Load");
                    }
                    Ast defaultValue = child(param, "default_value");
                    if (defaultValue != null) {
                        validateExpr(defaultValue, "Load");
                    }
                }
                case "ParamSpec", "TypeVarTuple" -> {
                    validateName(text(param, "name"));
                    Ast defaultValue = child(param, "default_value");
                    if (defaultValue != null) {
                        validateExpr(defaultValue, "Load");
                    }
                }
                default -> throw new IllegalStateException("unexpected type parameter " + param.kind());
            }
        }
    }

    private static void validateComprehension(List<Object> generators) {
        if (generators.isEmpty()) {
            throw valueError("comprehension with no generators");
        }
        for (Object item : generators) {
            Ast comp = (Ast) item;
            validateExpr(child(comp, "target"), "Store");
            validateExpr(child(comp, "iter"), "Load");
            validateExprs(seq(comp, "ifs"), "Load", false);
        }
    }

    private static void validateKeywords(List<Object> keywords) {
        for (Object item : keywords) {
            validateExpr(child((Ast) item, "value"), "Load");
        }
    }

    private static void validateArgs(List<Object> args) {
        for (Object item : args) {
            Ast arg = (Ast) item;
            positions(arg);
            Ast annotation = child(arg, "annotation");
            if (annotation != null) {
                validateExpr(annotation, "Load");
            }
        }
    }

    private static void validateArguments(Ast args) {
        validateArgs(seq(args, "posonlyargs"));
        validateArgs(seq(args, "args"));
        Ast vararg = child(args, "vararg");
        if (vararg != null) {
            Ast annotation = child(vararg, "annotation");
            if (annotation != null) {
                validateExpr(annotation, "Load");
            }
        }
        validateArgs(seq(args, "kwonlyargs"));
        Ast kwarg = child(args, "kwarg");
        if (kwarg != null) {
            Ast annotation = child(kwarg, "annotation");
            if (annotation != null) {
                validateExpr(annotation, "Load");
            }
        }
        List<Object> defaults = seq(args, "defaults");
        if (defaults.size() > seq(args, "posonlyargs").size() + seq(args, "args").size()) {
            throw valueError("more positional defaults than args on arguments");
        }
        List<Object> kwDefaults = seq(args, "kw_defaults");
        if (kwDefaults.size() != seq(args, "kwonlyargs").size()) {
            throw valueError("length of kwonlyargs is not the same as kw_defaults on arguments");
        }
        validateExprs(defaults, "Load", false);
        validateExprs(kwDefaults, "Load", true);
    }

    private static void validateImportNames(List<Object> names, String what, String owner) {
        validateNonEmpty(names, what, owner);
        for (Object item : names) {
            Ast alias = (Ast) item;
            validateName(text(alias, "name"));
            String asname = text(alias, "asname");
            if (asname != null) {
                validateName(asname);
            }
        }
    }

    private static void validateAssignList(List<Object> targets, String ctx) {
        validateNonEmpty(targets, "targets", "Del".equals(ctx) ? "Delete" : "Assign");
        validateExprs(targets, ctx, false);
    }

    private static void validateBody(List<Object> body, String owner) {
        validateNonEmpty(body, "body", owner);
        validateStmts(body);
    }

    private static void validateNonEmpty(List<Object> seq, String what, String owner) {
        if (seq.isEmpty()) {
            throw valueError("empty " + what + " on " + owner);
        }
    }

    private static void validateName(String name) {
        if ("None".equals(name) || "True".equals(name) || "False".equals(name)) {
            throw valueError("identifier field can't represent '" + name + "' constant");
        }
    }

    private static void validateCapture(String name) {
        if ("_".equals(name)) {
            throw valueError("can't capture name '_' in patterns");
        }
        validateName(name);
    }

    private static void validateConstant(Object value) {
        if (value == null || value == Ast.ELLIPSIS) {
            return;
        }
        if (value instanceof BigInteger
                || value instanceof Double
                || value instanceof Ast.Complex
                || value instanceof Boolean
                || value instanceof String
                || value instanceof byte[]) {
            return;
        }
        if (value instanceof Ast.TupleConstant tuple) {
            for (Object item : tuple.items()) {
                validateConstant(item);
            }
            return;
        }
        if (value instanceof Ast.FrozenSetConstant set) {
            for (Object item : set.items()) {
                validateConstant(item);
            }
            return;
        }
        throw typeError("got an invalid type in Constant: " + typeName(value));
    }

    private static void positions(Ast node) {
        int lineno = node.lineno();
        int endLineno = node.endLineno();
        if (lineno > endLineno) {
            throw valueError(
                    "AST node line range (" + lineno + ", " + endLineno + ") is not valid");
        }
        int col = node.colOffset();
        int endCol = node.endColOffset();
        if ((lineno < 0 && endLineno != lineno) || (col < 0 && col != endCol)) {
            throw valueError(
                    "AST node column range ("
                            + col
                            + ", "
                            + endCol
                            + ") for line range ("
                            + lineno
                            + ", "
                            + endLineno
                            + ") is not valid");
        }
        if (lineno == endLineno && col > endCol) {
            throw valueError(
                    "line " + lineno + ", column " + col + "-" + endCol + " is not a valid range");
        }
    }

    private static Ast child(Ast node, String name) {
        return (Ast) node.field(name);
    }

    @SuppressWarnings("unchecked")
    private static List<Object> seq(Ast node, String name) {
        return (List<Object>) node.field(name);
    }

    private static String text(Ast node, String name) {
        return (String) node.field(name);
    }

    private static int number(Ast node, String name) {
        return (Integer) node.field(name);
    }
}
