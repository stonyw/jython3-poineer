package org.python.front.native314;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import org.python.core.PyRuntime;

/**
 * Expression, literal, target, pattern and type-parameter rules transcribed from
 * {@code Grammar/python.gram} (CPython 3.14).
 *
 * <p>Left-recursive rules are rewritten into loops exactly like the pegen generator does, so the
 * operator levels are left associative. Every node is built with the same field order and span the
 * reference parser uses; spans are UTF-8 byte columns.
 */
abstract class ParserExpr extends Peg {

    // Rule identifiers for the packrat cache. Values are arbitrary but must be unique.
    private static final int R_EXPRESSION = 101;
    private static final int R_DISJUNCTION = 102;
    private static final int R_CONJUNCTION = 103;
    private static final int R_INVERSION = 104;
    private static final int R_COMPARISON = 105;
    private static final int R_BITWISE_OR = 106;
    private static final int R_BITWISE_XOR = 107;
    private static final int R_BITWISE_AND = 108;
    private static final int R_SHIFT = 109;
    private static final int R_SUM = 110;
    private static final int R_TERM = 111;
    private static final int R_FACTOR = 112;
    private static final int R_POWER = 113;
    private static final int R_AWAIT_PRIMARY = 114;
    private static final int R_PRIMARY = 115;
    private static final int R_ATOM = 116;
    private static final int R_NAMED_EXPRESSION = 117;
    private static final int R_STAR_EXPRESSIONS = 118;
    private static final int R_STAR_EXPRESSION = 119;
    private static final int R_STAR_NAMED_EXPRESSION = 120;
    private static final int R_STRINGS = 121;
    private static final int R_PATTERN = 122;
    private static final int R_CLOSED_PATTERN = 123;

    /**
     * Lone unparenthesized string constants, by identity.
     *
     * <p>3.14's grammar tries its {@code invalid_expression} alternative when such a string begins
     * an expression, and that attempt turns a non-parenthesized genexp argument on the right of
     * {@code +}/{@code -} into a plain {@code invalid syntax} at the {@code for} token instead of
     * {@code Generator expression must be parenthesized}. Parenthesizing the string removes it here,
     * which is why {@code ("s") + f(4, x for x in L)} keeps the specific message.
     */
    private final Set<Ast> bareStrings = Collections.newSetFromMap(new IdentityHashMap<>());

    /** Whether the right operand of a {@code +}/{@code -} with a bare string on the left is being parsed. */
    private boolean stringSumRight;

    protected ParserExpr(String source, List<Token> tokens) {
        super(source, tokens);
    }

    // ================================================================ expressions

    protected Ast expression() {
        return (Ast) rule(R_EXPRESSION, () -> {
            int start = mark();
            if (isName("lambda")) {
                return lambdef();
            }
            // `pass if ... else ...` is a statement where an expression was expected; the reference
            // names the statement rather than reporting a bare syntax error.
            if ((isName("pass") || isName("break") || isName("continue"))
                    && text(1).equals("if")) {
                throw error("SyntaxError",
                        "expected expression before 'if', but statement is given", tok());
            }
            Ast body = disjunction();
            if (isName("if")) {
                advance();
                Ast test = disjunction();
                if (!eatWord("else")) {
                    if (isOp(":")) {
                        // `invalid_expression` guards its message with !('else'|':'); a colon here
                        // (e.g. a suite header inside an open call) is a plain syntax error.
                        throw error("SyntaxError", "invalid syntax", tok());
                    }
                    // `invalid_expression`: the reference names the missing 'else' and points at the
                    // expression before `if`.
                    throw errorAt(body, "SyntaxError",
                            "expected 'else' after 'if' expression");
                }
                if (startsStatement()) {
                    throw error("SyntaxError",
                            "expected expression after 'else', but statement is given", tok());
                }
                Ast orelse = expression();
                return at(Ast.node("IfExp", "test", test, "body", body, "orelse", orelse), start);
            }
            return body;
        });
    }

    /** Whether the current token begins a statement, which cannot stand where an expression goes. */
    private boolean startsStatement() {
        String word = text();
        return word.equals("pass") || word.equals("break") || word.equals("continue")
                || word.equals("return") || word.equals("raise") || word.equals("del")
                || word.equals("yield") || word.equals("assert") || word.equals("import")
                || word.equals("from") || word.equals("global") || word.equals("nonlocal");
    }

    protected Ast yieldExpr() {
        int start = mark();
        if (!eatWord("yield")) {
            throw Fail.INSTANCE;
        }
        if (eatWord("from")) {
            Ast value = expression();
            return at(Ast.node("YieldFrom", "value", value), start);
        }
        Ast value = (Ast) optional(this::starExpressions);
        return at(Ast.node("Yield", "value", value), start);
    }

    protected Ast starExpressions() {
        return (Ast) rule(R_STAR_EXPRESSIONS, () -> {
            int start = mark();
            Ast first = starExpression();
            if (!isOp(",")) {
                return first;
            }
            List<Object> elts = new ArrayList<>();
            elts.add(first);
            while (eatOp(",")) {
                if (!startsExpression()) {
                    break;
                }
                elts.add(starExpression());
            }
            return at(Ast.node("Tuple", "elts", elts, "ctx", Ast.node("Load")), start);
        });
    }

    /**
     * {@code expressions}: what {@code eval} accepts, and the one place {@code *x} is rejected.
     *
     * <p>Unlike {@link #starExpressions()} — the assignment right-hand side — the eval grammar has no
     * star entry, so {@code a, b, *rest} fails here exactly as CPython fails it.
     */
    protected Ast expressions() {
        int start = mark();
        Ast first = expression();
        if (!isOp(",")) {
            return first;
        }
        List<Object> elts = new ArrayList<>();
        elts.add(first);
        while (eatOp(",")) {
            if (!startsExpression()) {
                break;
            }
            elts.add(expression());
        }
        return at(Ast.node("Tuple", "elts", elts, "ctx", Ast.node("Load")), start);
    }

    protected Ast starExpression() {
        return (Ast) rule(R_STAR_EXPRESSION, () -> {
            int start = mark();
            if (isOp("*")) {
                advance();
                Ast value = bitwiseOr();
                return at(Ast.node("Starred", "value", value, "ctx", Ast.node("Load")), start);
            }
            return expression();
        });
    }

    protected Ast starNamedExpression() {
        return (Ast) rule(R_STAR_NAMED_EXPRESSION, () -> {
            int start = mark();
            if (isOp("*")) {
                int star = mark();
                advance();
                if (!startsExpression()) {
                    throw error("SyntaxError", "Invalid star expression", tokenAt(star));
                }
                // `starred_expression` — the form calls and displays use — takes a full
                // `expression` after the star, which is why `f(*[] or [2])` parses. The star of an
                // assignment target (`star_expression`) stays at `bitwise_or`.
                Ast value;
                try {
                    value = expression();
                } catch (ParseError | Fail failure) {
                    // A parenthesized slice is the shape a starred subscript gets wrong:
                    // `A[*(1:2)]` is not an expression, and the reference says so by name.
                    throw error("SyntaxError", "Invalid star expression", tokenAt(star));
                }
                return at(Ast.node("Starred", "value", value, "ctx", Ast.node("Load")), start);
            }
            return namedExpression();
        });
    }

    protected Ast namedExpression() {
        return (Ast) rule(R_NAMED_EXPRESSION, () -> {
            int start = mark();
            if (isIdentifier() && isOpAt(1, ":=")) {
                String name = expectName();
                advance();
                Ast value = expression();
                Ast target = Ast.node("Name", "id", name, "ctx", Ast.node("Store"))
                        .at(startRow(start), startCol(start), endRow(start), endCol(start));
                requireFeature(8, "Assignment expressions are");
                return at(Ast.node("NamedExpr", "target", target, "value", value), start);
            }
            Ast value = expression();
            if (isOp(":=")) {
                // invalid_named_expression: an expression other than a NAME cannot be the target.
                throw errorAt(value, "SyntaxError",
                        "cannot use assignment expressions with " + exprName(value));
            }
            return value;
        });
    }

    /** {@code _PyPegen_get_expr_name}, the noun the walrus refusal names its left side with. */
    private static String exprName(Ast expression) {
        switch (expression.kind()) {
            case "Attribute":
                return "attribute";
            case "Subscript":
                return "subscript";
            case "Starred":
                return "starred";
            case "Name":
                return "name";
            case "List":
                return "list";
            case "Tuple":
                return "tuple";
            case "Lambda":
                return "lambda";
            case "Call":
                return "function call";
            case "BoolOp":
            case "BinOp":
            case "UnaryOp":
                return "expression";
            case "GeneratorExp":
                return "generator expression";
            case "Yield":
            case "YieldFrom":
                return "yield expression";
            case "Await":
                return "await expression";
            case "ListComp":
                return "list comprehension";
            case "SetComp":
                return "set comprehension";
            case "DictComp":
                return "dict comprehension";
            case "Dict":
                return "dict literal";
            case "Set":
                return "set display";
            case "JoinedStr":
            case "FormattedValue":
                return "f-string expression";
            case "Constant": {
                Object value = expression.field("value");
                if (value == null) {
                    return "None";
                }
                if (Boolean.TRUE.equals(value)) {
                    return "True";
                }
                if (Boolean.FALSE.equals(value)) {
                    return "False";
                }
                if (value == Ast.ELLIPSIS) {
                    return "ellipsis";
                }
                return "literal";
            }
            case "Compare":
                return "comparison";
            case "IfExp":
                return "conditional expression";
            case "NamedExpr":
                return "named expression";
            default:
                return "expression";
        }
    }

    /** {@code assignment_expression}: only the walrus form, used inside comprehensions. */
    protected Ast assignmentExpression() {
        int start = mark();
        if (isIdentifier() && isOpAt(1, ":=")) {
            String name = expectName();
            advance();
            Ast value = expression();
            Ast target = Ast.node("Name", "id", name, "ctx", Ast.node("Store"))
                    .at(startRow(start), startCol(start), endRow(start), endCol(start));
            requireFeature(8, "Assignment expressions are");
            return at(Ast.node("NamedExpr", "target", target, "value", value), start);
        }
        return expression();
    }

    protected Ast disjunction() {
        return (Ast) rule(R_DISJUNCTION, () -> {
            int start = mark();
            Ast first = conjunction();
            if (!isName("or")) {
                return first;
            }
            List<Object> values = new ArrayList<>();
            values.add(first);
            while (eatWord("or")) {
                values.add(conjunction());
            }
            return at(Ast.node("BoolOp", "op", Ast.node("Or"), "values", values), start);
        });
    }

    private Ast conjunction() {
        return (Ast) rule(R_CONJUNCTION, () -> {
            int start = mark();
            Ast first = inversion();
            if (!isName("and")) {
                return first;
            }
            List<Object> values = new ArrayList<>();
            values.add(first);
            while (eatWord("and")) {
                values.add(inversion());
            }
            return at(Ast.node("BoolOp", "op", Ast.node("And"), "values", values), start);
        });
    }

    private Ast inversion() {
        return (Ast) rule(R_INVERSION, () -> {
            int start = mark();
            if (isName("not")) {
                advance();
                Ast operand = inversion();
                return at(Ast.node("UnaryOp", "op", Ast.node("Not"), "operand", operand), start);
            }
            return comparison();
        });
    }

    private Ast comparison() {
        return (Ast) rule(R_COMPARISON, () -> {
            int start = mark();
            Ast left = bitwiseOr();
            List<Object> ops = new ArrayList<>();
            List<Object> comparators = new ArrayList<>();
            while (true) {
                String op = comparisonOperator();
                if (op == null) {
                    break;
                }
                ops.add(Ast.node(op));
                comparators.add(bitwiseOr());
            }
            if (ops.isEmpty()) {
                return left;
            }
            return at(Ast.node("Compare", "left", left, "ops", ops, "comparators", comparators),
                    start);
        });
    }

    /** Consumes a comparison operator and returns its AST kind, or {@code null}. */
    private String comparisonOperator() {
        if (isOp("==")) {
            advance();
            return "Eq";
        }
        if (isOp("!=")) {
            if (barryAsFlufl) {
                throw errorSpan("SyntaxError",
                        "with Barry as BDFL, use '<>' instead of '!='", tok(), tok());
            }
            advance();
            return "NotEq";
        }
        if (isOp("<") && isDiamondFollow()) {
            // invalid_noteq: an adjacent '<' '>' pair. The lexer splits it into two OP tokens, and
            // only the barry_as_FLUFL future flag makes it a NotEq comparison.
            Token first = tok();
            Token second = tok(1);
            if (!barryAsFlufl) {
                throw errorSpan("SyntaxError",
                        "invalid syntax.  Maybe you meant '!=' instead of '<>'?", first, second);
            }
            advance();
            advance();
            return "NotEq";
        }
        if (isOp("<=")) {
            advance();
            return "LtE";
        }
        if (isOp("<")) {
            advance();
            return "Lt";
        }
        if (isOp(">=")) {
            advance();
            return "GtE";
        }
        if (isOp(">")) {
            advance();
            return "Gt";
        }
        if (isName("not") && isNameAt(1, "in")) {
            advance();
            advance();
            return "NotIn";
        }
        if (isName("in")) {
            advance();
            return "In";
        }
        if (isName("is")) {
            advance();
            if (isName("not")) {
                advance();
                return "IsNot";
            }
            return "Is";
        }
        return null;
    }

    /** Whether the next two tokens are an adjacent {@code '<' '>'} pair, i.e. a diamond. */
    private boolean isDiamondFollow() {
        Token first = tok();
        Token second = tok(1);
        return second.type() == Tokens.OP
                && ">".equals(second.string())
                && first.endRow() == second.startRow()
                && first.endCol() == second.startCol();
    }

    protected Ast bitwiseOr() {
        return (Ast) rule(R_BITWISE_OR, () -> binaryLevel("|", "BitOr", this::bitwiseXor));
    }

    private Ast bitwiseXor() {
        return (Ast) rule(R_BITWISE_XOR, () -> binaryLevel("^", "BitXor", this::bitwiseAnd));
    }

    private Ast bitwiseAnd() {
        return (Ast) rule(R_BITWISE_AND, () -> binaryLevel("&", "BitAnd", this::shift));
    }

    private Ast shift() {
        return (Ast) rule(R_SHIFT, () -> {
            int start = mark();
            Ast left = sum();
            while (true) {
                String op = null;
                if (isOp("<<")) {
                    op = "LShift";
                } else if (isOp(">>")) {
                    op = "RShift";
                }
                if (op == null) {
                    return left;
                }
                advance();
                Ast right = sum();
                left = at(Ast.node("BinOp", "left", left, "op", Ast.node(op), "right", right), start);
            }
        });
    }

    private Ast sum() {
        return (Ast) rule(R_SUM, () -> {
            int start = mark();
            Ast left = term();
            while (true) {
                String op = null;
                if (isOp("+")) {
                    op = "Add";
                } else if (isOp("-")) {
                    op = "Sub";
                }
                if (op == null) {
                    return left;
                }
                advance();
                boolean held = stringSumRight;
                stringSumRight = left.kind().equals("Constant") && bareStrings.contains(left);
                Ast right;
                try {
                    right = term();
                } finally {
                    stringSumRight = held;
                }
                left = at(Ast.node("BinOp", "left", left, "op", Ast.node(op), "right", right), start);
            }
        });
    }

    private Ast term() {
        return (Ast) rule(R_TERM, () -> {
            int start = mark();
            Ast left = factor();
            while (true) {
                String op = null;
                if (isOp("*")) {
                    op = "Mult";
                } else if (isOp("@")) {
                    requireFeature(5, "The '@' operator is");
                    op = "MatMult";
                } else if (isOp("/")) {
                    op = "Div";
                } else if (isOp("%")) {
                    op = "Mod";
                } else if (isOp("//")) {
                    op = "FloorDiv";
                }
                if (op == null) {
                    return left;
                }
                advance();
                Ast right = factor();
                left = at(Ast.node("BinOp", "left", left, "op", Ast.node(op), "right", right), start);
            }
        });
    }

    private Ast binaryLevel(String operator, String kind, java.util.function.Supplier<Ast> operand) {
        int start = mark();
        Ast left = operand.get();
        while (isOp(operator)) {
            advance();
            Ast right = operand.get();
            left = at(Ast.node("BinOp", "left", left, "op", Ast.node(kind), "right", right), start);
        }
        return left;
    }

    /** How many recursive expression entries are on the Java stack, for the reference's limit. */
    private int parseDepth;

    private Ast factor() {
        return (Ast) rule(R_FACTOR, () -> {
            if (++parseDepth > 3500) {
                // The reference overflows its C stack on a long chain of unary operators and reports
                // MemoryError; refusing at the same depth keeps the Java stack from unwinding first.
                int line = tok().startRow();
                throw new ParseError("MemoryError",
                        "Parser stack overflowed - Python source too complex to compile",
                        line, 1, line, 1, null, filename);
            }
            try {
                int start = mark();
                // `not` binds looser than every operator, so reaching an operand position with it
                // means the writer left out the parentheses the reference demands. Only an operator
                // just before it says that; a `not` at the start of the expression is legal and is
                // handled by not_test before factor is asked.
                if (isName("not") && followsOperator()) {
                    throw error("SyntaxError",
                            "'not' after an operator must be parenthesized", tok());
                }
                String op = null;
                if (isOp("+")) {
                    op = "UAdd";
                } else if (isOp("-")) {
                    op = "USub";
                } else if (isOp("~")) {
                    op = "Invert";
                }
                if (op != null) {
                    advance();
                    Ast operand = factor();
                    return at(Ast.node("UnaryOp", "op", Ast.node(op), "operand", operand), start);
                }
                return power();
            } finally {
                parseDepth--;
            }
        });
    }

    /** Whether the token before the current position is an operator an operand may follow. */
    private boolean followsOperator() {
        if (pos == 0) {
            return false;
        }
        Token previous = toks[pos - 1];
        if (previous.type() != Tokens.OP) {
            return false;
        }
        return switch (previous.string()) {
            case "+", "-", "~", "*", "/", "//", "%", "@", "**" -> true;
            default -> false;
        };
    }

    private Ast power() {
        return (Ast) rule(R_POWER, () -> {
            int start = mark();
            Ast left = awaitPrimary();
            if (eatOp("**")) {
                Ast right = factor();
                return at(Ast.node("BinOp", "left", left, "op", Ast.node("Pow"), "right", right),
                        start);
            }
            return left;
        });
    }

    private Ast awaitPrimary() {
        return (Ast) rule(R_AWAIT_PRIMARY, () -> {
            int start = mark();
            if (isName("await")) {
                advance();
                Ast value = primary();
                return at(Ast.node("Await", "value", value), start);
            }
            return primary();
        });
    }

    private Ast primary() {
        return (Ast) rule(R_PRIMARY, () -> {
            int start = mark();
            Ast node = atom();
            while (true) {
                if (isOp(".")) {
                    advance();
                    String attr = expectIdentifier();
                    node = at(Ast.node("Attribute", "value", node, "attr", attr,
                            "ctx", Ast.node("Load")), start);
                    continue;
                }
                if (isOp("(")) {
                    int saved = mark();
                    Ast genexp = null;
                    try {
                        genexp = tryGenexpCall(node, start);
                    } catch (Fail fail) {
                        reset(saved);
                    }
                    if (genexp != null) {
                        node = genexp;
                        continue;
                    }
                    reset(saved);
                    node = call(node, start);
                    continue;
                }
                if (isOp("[")) {
                    advance();
                    Ast slice = slices();
                    expectOp("]");
                    node = at(Ast.node("Subscript", "value", node, "slice", slice,
                            "ctx", Ast.node("Load")), start);
                    continue;
                }
                return node;
            }
        });
    }

    /** {@code genexp} used as a call argument: {@code f(x for x in y)}. */
    private Ast tryGenexpCall(Ast func, int start) {
        int open = mark();
        expectOp("(");
        Ast elt = assignmentExpression();
        if (!startsCompFor()) {
            throw Fail.INSTANCE;
        }
        List<Object> generators = forIfClauses();
        expectOp(")");
        Ast genexp = span(Ast.node("GeneratorExp", "elt", elt, "generators", generators),
                open, pos - 1);
        return at(Ast.node("Call", "func", func, "args", List.of(genexp),
                "keywords", List.of()), start);
    }

    private Ast call(Ast func, int start) {
        expectOp("(");
        List<Object> args = new ArrayList<>();
        List<Object> keywords = new ArrayList<>();
        if (!isOp(")")) {
            callArguments(args, keywords);
        }
        expectOp(")");
        return at(Ast.node("Call", "func", func, "args", args, "keywords", keywords), start);
    }

    protected void callArguments(List<Object> args, List<Object> keywords) {
        boolean sawKeyword = false;
        boolean sawKeywordUnpack = false;
        while (true) {
            if (isOp("**")) {
                int kstart = mark();
                advance();
                // `kwargs` takes a full `expression`, so `f(**{} or {'a': 2})` parses.
                Ast value = expression();
                keywords.add(at(Ast.node("keyword", "arg", null, "value", value), kstart));
                sawKeywordUnpack = true;
            } else if (isOp("*")) {
                int astart = mark();
                advance();
                // The star must carry an expression before any argument-order rule is reported;
                // `f(**x, *)` is an invalid star, not a misplaced iterable unpacking.
                if (!startsExpression()) {
                    throw error("SyntaxError", "Invalid star expression", tokenAt(astart));
                }
                if (sawKeywordUnpack) {
                    throw error("SyntaxError",
                            "iterable argument unpacking follows keyword argument unpacking",
                            tok());
                }
                Ast value;
                try {
                    value = expression();
                } catch (ParseError | Fail failure) {
                    throw error("SyntaxError", "Invalid star expression", tokenAt(astart));
                }
                args.add(at(Ast.node("Starred", "value", value, "ctx", Ast.node("Load")),
                        astart));
            } else if (isIdentifier() && isOpAt(1, "=")) {
                int kstart = mark();
                String name = expectName();
                advance();
                Ast value = expression();
                keywords.add(at(Ast.node("keyword", "arg", name, "value", value), kstart));
                sawKeyword = true;
            } else {
                if (sawKeywordUnpack) {
                    throw error("SyntaxError",
                            "positional argument follows keyword argument unpacking", tok());
                }
                if (sawKeyword) {
                    throw error("SyntaxError",
                            "positional argument follows keyword argument", tok());
                }
                int valueStart = mark();
                Ast value = assignmentExpression();
                if (isOp("=")) {
                    throw error("SyntaxError",
                            "expression cannot contain assignment, perhaps you meant \"==\"?",
                            tokenAt(valueStart));
                }
                if (isName("for")) {
                    int forToken = pos;
                    List<Object> generators = forIfClauses();
                    int afterFor = mark();
                    if (isOp(",")) {
                        advance();
                    }
                    if (args.isEmpty() && type() == Tokens.ENDMARKER) {
                        // The first argument is a parenthesized-less genexp and the call's `(`
                        // was never closed; the reference leaves the unused bracket to the
                        // tokenizer instead of naming this genexp.
                        throw Fail.INSTANCE;
                    }
                    reset(afterFor);
                    if (stringSumRight) {
                        // The reference's invalid_expression attempt gets here without its genexp
                        // rule, so the farthest failure is the bare `for` token.
                        throw error("SyntaxError", "invalid syntax", tokenAt(forToken));
                    }
                    throw errorSpan("SyntaxError", "Generator expression must be parenthesized",
                            tokenAt(valueStart), toks[pos - 1]);
                }
                args.add(value);
            }
            if (!eatOp(",")) {
                return;
            }
            if (isOp(")")) {
                return;
            }
        }
    }

    /** {@code slices}: one slice or a tuple of slices/starred expressions. */
    protected Ast slices() {
        int start = mark();
        Ast first = sliceOrStarred();
        boolean starred = first.kind().equals("Starred");
        if (!starred && !isOp(",")) {
            return first;
        }
        List<Object> elts = new ArrayList<>();
        elts.add(first);
        while (eatOp(",")) {
            if (isOp("]")) {
                break;
            }
            elts.add(sliceOrStarred());
        }
        return at(Ast.node("Tuple", "elts", elts, "ctx", Ast.node("Load")), start);
    }

    private Ast sliceOrStarred() {
        int start = mark();
        if (isOp("*")) {
            int star = mark();
            advance();
            if (!startsExpression()) {
                throw error("SyntaxError", "Invalid star expression", tokenAt(star));
            }
            // `starred_expression` again: the star of a subscript takes an `expression`.
            Ast value;
            try {
                value = expression();
            } catch (ParseError | Fail failure) {
                throw error("SyntaxError", "Invalid star expression", tokenAt(star));
            }
            return at(Ast.node("Starred", "value", value, "ctx", Ast.node("Load")), start);
        }
        return slice();
    }

    private Ast slice() {
        int start = mark();
        Ast lower = null;
        if (!isOp(":")) {
            lower = namedExpression();
            if (!isOp(":")) {
                return lower;
            }
        }
        expectOp(":");
        Ast upper = null;
        if (!isOp(":") && !isOp("]") && !isOp(",")) {
            upper = expression();
        }
        Ast step = null;
        if (eatOp(":")) {
            if (!isOp("]") && !isOp(",")) {
                step = expression();
            }
        }
        return at(Ast.node("Slice", "lower", lower, "upper", upper, "step", step), start);
    }

    // ------------------------------------------------------------------- atoms

    private Ast atom() {
        return (Ast) rule(R_ATOM, () -> {
            int start = mark();
            if (isOp("(")) {
                return parenAtom();
            }
            if (isOp("[")) {
                return listAtom();
            }
            if (isOp("{")) {
                return braceAtom();
            }
            if (isOp("...")) {
                advance();
                return span(Ast.node("Constant", "value", Ast.ELLIPSIS, "kind", null), start, start);
            }
            if (isName("None")) {
                advance();
                return span(Ast.node("Constant", "value", null, "kind", null), start, start);
            }
            if (isName("True")) {
                advance();
                return span(Ast.node("Constant", "value", Boolean.TRUE, "kind", null), start, start);
            }
            if (isName("False")) {
                advance();
                return span(Ast.node("Constant", "value", Boolean.FALSE, "kind", null), start,
                        start);
            }
            if (type() == Tokens.NUMBER) {
                Ast node = Ast.node("Constant", "value", numberValue(tok().string()), "kind", null);
                advance();
                return span(node, start, pos - 1);
            }
            if (type() == Tokens.STRING || type() == Tokens.FSTRING_START
                    || type() == Tokens.TSTRING_START) {
                return strings();
            }
            if (isIdentifier()) {
                String name = expectName();
                return span(Ast.node("Name", "id", name, "ctx", Ast.node("Load")), start, start);
            }
            throw Fail.INSTANCE;
        });
    }

    private Ast parenAtom() {
        int start = mark();
        expectOp("(");
        if (eatOp(")")) {
            return at(Ast.node("Tuple", "elts", List.of(), "ctx", Ast.node("Load")), start);
        }
        if (isOp("*")) {
            List<Object> elts = new ArrayList<>();
            elts.add(starNamedExpression());
            boolean comma = false;
            while (eatOp(",")) {
                comma = true;
                if (isOp(")")) {
                    break;
                }
                elts.add(starNamedExpression());
            }
            expectOp(")");
            if (!comma && elts.size() == 1 && ((Ast) elts.get(0)).kind().equals("Starred")) {
                // `(*x)` is neither a tuple nor a group: the reference refuses a lone star without
                // the comma that would make it a one-element display.
                throw error("SyntaxError", "cannot use starred expression here",
                        tokenAt(start + 1));
            }
            return at(Ast.node("Tuple", "elts", elts, "ctx", Ast.node("Load")), start);
        }
        Ast first = isName("yield") ? yieldExpr() : namedExpression();
        if (isOp(",")) {
            List<Object> elts = new ArrayList<>();
            elts.add(first);
            while (eatOp(",")) {
                if (isOp(")")) {
                    break;
                }
                elts.add(starNamedExpression());
            }
            expectOp(")");
            return at(Ast.node("Tuple", "elts", elts, "ctx", Ast.node("Load")), start);
        }
        if (startsCompFor()) {
            List<Object> generators = forIfClauses();
            expectOp(")");
            return at(Ast.node("GeneratorExp", "elt", first, "generators", generators), start);
        }
        expectOp(")");
        // A parenthesis around the literal is a different expression to the reference's grammar.
        bareStrings.remove(first);
        return first;
    }

    private Ast listAtom() {
        int start = mark();
        expectOp("[");
        if (eatOp("]")) {
            return at(Ast.node("List", "elts", List.of(), "ctx", Ast.node("Load")), start);
        }
        List<Object> elts = new ArrayList<>();
        elts.add(starNamedExpression());
        boolean sawComma = false;
        int lastComma = -1;
        while (eatOp(",")) {
            sawComma = true;
            lastComma = pos - 1;
            if (isOp("]") || startsCompFor()) {
                break;
            }
            elts.add(starNamedExpression());
        }
        if (startsCompFor()) {
            if (elts.size() == 1 && !sawComma) {
                Ast elt = (Ast) elts.get(0);
                if ("Starred".equals(elt.kind())) {
                    throw errorRange("SyntaxError",
                            "iterable unpacking cannot be used in comprehension", elt,
                            elt.endLineno(), elt.endColOffset());
                }
                List<Object> generators = forIfClauses();
                expectOp("]");
                return at(Ast.node("ListComp", "elt", elt, "generators", generators), start);
            }
            throw comprehensionTargetHint(elts, lastComma, sawComma);
        }
        expectOp("]");
        return at(Ast.node("List", "elts", elts, "ctx", Ast.node("Load")), start);
    }

    /** The hint the reference gives a display whose elements are mistaken for a comprehension. */
    private ParseError comprehensionTargetHint(List<Object> elts, int lastComma, boolean sawComma) {
        Ast first = (Ast) elts.get(0);
        if (elts.size() == 1 && sawComma) {
            return errorRange("SyntaxError",
                    "did you forget parentheses around the comprehension target?", first,
                    endRow(lastComma), endCol(lastComma));
        }
        Ast last = (Ast) elts.get(elts.size() - 1);
        return errorRange("SyntaxError",
                "did you forget parentheses around the comprehension target?", first,
                last.endLineno(), last.endColOffset());
    }

    private Ast braceAtom() {
        int start = mark();
        expectOp("{");
        if (eatOp("}")) {
            return at(Ast.node("Dict", "keys", List.of(), "values", List.of()), start);
        }
        if (isOp("**")) {
            int marker = mark();
            advance();
            List<Object> keys = new ArrayList<>();
            List<Object> values = new ArrayList<>();
            keys.add(null);
            values.add(bitwiseOr());
            if (startsCompFor()) {
                throw error("SyntaxError",
                        "dict unpacking cannot be used in dict comprehension", toks[marker]);
            }
            return dictRest(start, keys, values);
        }
        if (isOp("*")) {
            return setRest(start, List.of(starNamedExpression()));
        }
        int elementMark = mark();
        Ast first = expression();
        boolean bareWalrus = isOp(":=");
        if (bareWalrus) {
            // A dict key is `expression`, but a set element may be a walrus.
            reset(elementMark);
            first = namedExpression();
        }
        if (eatOp(":")) {
            if (bareWalrus) {
                throw errorAt(first, "SyntaxError", "invalid syntax");
            }
            Ast value = expression();
            if (startsCompFor()) {
                List<Object> generators = forIfClauses();
                expectOp("}");
                return at(Ast.node("DictComp", "key", first, "value", value,
                        "generators", generators), start);
            }
            List<Object> keys = new ArrayList<>();
            List<Object> values = new ArrayList<>();
            keys.add(first);
            values.add(value);
            return dictRest(start, keys, values);
        }
        if (startsCompFor()) {
            List<Object> generators = forIfClauses();
            expectOp("}");
            return at(Ast.node("SetComp", "elt", first, "generators", generators), start);
        }
        if (isOp("=")) {
            // `{key=value}` is not an assignment; the reference reports the element, not the `=`.
            throw errorAt(first, "SyntaxError", "invalid syntax");
        }
        return setRest(start, List.of(first));
    }

    private Ast dictRest(int start, List<Object> keys, List<Object> values) {
        while (eatOp(",")) {
            if (isOp("}")) {
                break;
            }
            if (isOp("**")) {
                advance();
                keys.add(null);
                values.add(bitwiseOr());
                continue;
            }
            Ast key = expression();
            expectOp(":");
            keys.add(key);
            values.add(expression());
        }
        expectOp("}");
        return at(Ast.node("Dict", "keys", keys, "values", values), start);
    }

    private Ast setRest(int start, List<Object> first) {
        List<Object> elts = new ArrayList<>(first);
        boolean sawComma = false;
        int lastComma = -1;
        while (eatOp(",")) {
            sawComma = true;
            lastComma = pos - 1;
            if (isOp("}") || startsCompFor()) {
                break;
            }
            elts.add(starNamedExpression());
        }
        if (startsCompFor()) {
            if (elts.size() == 1 && !sawComma) {
                Ast elt = (Ast) elts.get(0);
                if ("Starred".equals(elt.kind())) {
                    throw errorRange("SyntaxError",
                            "iterable unpacking cannot be used in comprehension", elt,
                            elt.endLineno(), elt.endColOffset());
                }
                List<Object> generators = forIfClauses();
                expectOp("}");
                return at(Ast.node("SetComp", "elt", elt, "generators", generators), start);
            }
            throw comprehensionTargetHint(elts, lastComma, sawComma);
        }
        expectOp("}");
        return at(Ast.node("Set", "elts", elts), start);
    }

    private boolean startsCompFor() {
        return isName("for") || (isName("async") && isNameAt(1, "for"));
    }

    private List<Object> forIfClauses() {
        List<Object> generators = new ArrayList<>();
        while (true) {
            boolean async = false;
            if (isName("async") && isNameAt(1, "for")) {
                requireFeature(6, "Asynchronous comprehensions are");
                advance();
                async = true;
            }
            if (!eatWord("for")) {
                break;
            }
            Ast target = comprehensionTarget(mark());
            expectWord("in");
            Ast iter = disjunction();
            List<Object> ifs = new ArrayList<>();
            while (isName("if")) {
                advance();
                ifs.add(disjunction());
            }
            generators.add(Ast.node("comprehension", "target", target, "iter", iter,
                    "ifs", ifs, "is_async", async ? 1 : 0));
            if (!startsCompFor()) {
                break;
            }
        }
        if (generators.isEmpty()) {
            throw Fail.INSTANCE;
        }
        return generators;
    }

    /**
     * {@code for_if_clause}'s target. {@code invalid_for_target}/{@code invalid_for_if_clause}
     * re-parse a clause that is not followed by {@code in} as an expression, so `for x() in a`
     * names the function call and `for x if c` names the missing `in`.
     */
    private Ast comprehensionTarget(int start) {
        try {
            Ast target = starTargets();
            if (isName("in")) {
                return target;
            }
            if (isName("if")) {
                throw error("SyntaxError", "'in' expected after for-loop variables", tok());
            }
        } catch (Fail fail) {
            // Not a target list; fall through to the expression scan below.
        }
        reset(start);
        Ast expression = bitwiseOrSequence();
        if (isName("if")) {
            // The clause stopped at its first filter, so the reference reports the missing `in`
            // even when an element of the scanned target is itself invalid.
            throw error("SyntaxError", "'in' expected after for-loop variables", tok());
        }
        Ast invalid = Parser.invalidForTarget(expression);
        if (invalid != null) {
            throw errorAt(invalid, "SyntaxError",
                    "cannot assign to " + Parser.exprName(invalid));
        }
        throw Fail.INSTANCE;
    }

    /**
     * {@code bitwise_or (',' bitwise_or)* [',']}: the target shape {@code invalid_for_if_clause}
     * scans, which deliberately stops below the conditional expression so a trailing `if` is
     * reported as a missing `in` rather than as a conditional without `else`.
     */
    private Ast bitwiseOrSequence() {
        int start = mark();
        List<Object> elts = new ArrayList<>();
        elts.add(bitwiseOr());
        boolean tuple = false;
        while (eatOp(",")) {
            tuple = true;
            if (isName("if") || isName("in") || isOp(")") || isOp("]") || isOp("}")) {
                break;
            }
            elts.add(bitwiseOr());
        }
        if (!tuple) {
            return (Ast) elts.get(0);
        }
        return at(Ast.node("Tuple", "elts", elts, "ctx", Ast.node("Load")), start);
    }

    // ----------------------------------------------------------------- literals

    protected Ast strings() {
        return (Ast) rule(R_STRINGS, () -> {
            int start = mark();
            List<Ast> parts = new ArrayList<>();
            while (type() == Tokens.STRING || type() == Tokens.FSTRING_START
                    || type() == Tokens.TSTRING_START) {
                if (type() == Tokens.STRING) {
                    parts.add(stringConstant());
                } else {
                    parts.add(joinedStr(type() == Tokens.TSTRING_START));
                }
            }
            if (parts.isEmpty()) {
                throw Fail.INSTANCE;
            }
            if (isIdentifier() && stringAheadOnLine()) {
                // `invalid_expression`: a name wedged between two strings almost always means the
                // user forgot a quote or comma; the reference says so instead of "invalid syntax".
                throw error("SyntaxError",
                        "invalid syntax. Is this intended to be part of the string?", tok());
            }
            Ast result = concatenate(parts, start);
            if (parts.size() == 1 && parts.get(0).kind().equals("Constant")) {
                // One plain (or bytes) literal, not a concatenation or an f-string: this is the
                // shape the reference's invalid_expression alternative reacts to.
                bareStrings.add(result);
            }
            return result;
        });
    }

    /** Whether another STRING token appears ahead on this logical line. */
    private boolean stringAheadOnLine() {
        for (int i = pos; i < toks.length; i++) {
            int type = toks[i].type();
            if (type == Tokens.NEWLINE || type == Tokens.ENDMARKER || type == Tokens.DEDENT) {
                return false;
            }
            if (type == Tokens.STRING) {
                return true;
            }
        }
        return false;
    }

    private Ast stringConstant() {
        int start = mark();
        String tokenText = tok().string();
        advance();
        Literal.Value value;
        try {
            value = Literal.parse(tokenText);
        } catch (Literal.Decode e) {
            recordDecode(e, toks[start], start);
            throw Fail.INSTANCE;
        } catch (IllegalArgumentException e) {
            throw Fail.INSTANCE;
        }
        return span(Ast.node("Constant", "value", value.value(), "kind", value.kind()), start,
                pos - 1);
    }

    private static boolean isEscapeChar(char c) {
        return switch (c) {
            case '\\', '\'', '"', 'a', 'b', 'f', 'n', 'r', 't', 'v', 'x', 'u', 'U', 'N',
                 '0', '1', '2', '3', '4', '5', '6', '7' -> true;
            default -> false;
        };
    }

    /**
     * {@code string_parser.c}'s invalid-escape pass: unknown escapes are a SyntaxWarning (a
     * SyntaxError only when warnings are errors) and the backslash survives. Format specifier
     * middles go through the same decoder, so {@code f"{x:¯\_(ツ)_/¯}"} warns here too.
     */
    private void warnInvalidEscapes(String body, Token token, boolean raw) {
        if (raw || body.indexOf('\\') < 0) {
            return;
        }
        int row = token.startRow();
        int col = token.startCol();
        int i = 0;
        while (i < body.length()) {
            char c = body.charAt(i);
            if (c == '\n') {
                row++;
                col = 0;
                i++;
                continue;
            }
            if (c != '\\') {
                col++;
                i++;
                continue;
            }
            if (i + 1 >= body.length()) {
                // The `\{`/`\}` escape leaves a lone trailing backslash; the tokenizer warned.
                return;
            }
            char escape = body.charAt(i + 1);
            if (escape == '\n' || escape == '\r') {
                i += 2;
                if (escape == '\r' && i < body.length() && body.charAt(i) == '\n') {
                    i++;
                }
                row++;
                col = 0;
                continue;
            }
            if (!isEscapeChar(escape) && escape != '{' && escape != '}') {
                PyRuntime.issueCompileWarning(filename, row, "SyntaxWarning",
                        "\"\\" + escape + "\" is an invalid escape sequence. "
                                + "Such sequences will not work in the future. "
                                + "Did you mean \"\\\\" + escape + "\"? A raw string is also an"
                                + " option.");
            }
            i += 2;
            col += 2;
            if (escape == 'x') {
                i += 2;
                col += 2;
            } else if (escape == 'u') {
                i += 4;
                col += 4;
            } else if (escape == 'U') {
                i += 8;
                col += 8;
            } else if (escape == 'N') {
                while (i < body.length() && body.charAt(i) != '}') {
                    if (body.charAt(i) == '\n') {
                        row++;
                        col = 0;
                    } else {
                        col++;
                    }
                    i++;
                }
                if (i < body.length()) {
                    i++;
                    col++;
                }
            }
        }
    }

    private Ast joinedStr(boolean template) {
        if (template) {
            requireFeature(14, "t-strings are");
        }
        int start = mark();
        String prefix = tok().string().toLowerCase();
        boolean raw = prefix.indexOf('r') >= 0;
        int middleType = template ? Tokens.TSTRING_MIDDLE : Tokens.FSTRING_MIDDLE;
        int endType = template ? Tokens.TSTRING_END : Tokens.FSTRING_END;
        advance();
        List<Object> values = new ArrayList<>();
        while (type() != endType) {
            if (atEnd()) {
                throw Fail.INSTANCE;
            }
            if (type() == middleType) {
                Token middle = tok();
                String text;
                try {
                    warnInvalidEscapes(middle.string(), middle, raw);
                    text = Literal.decodeMiddle(middle.string(), raw);
                } catch (Literal.Decode e) {
                    recordDecode(e, middle, pos);
                    throw Fail.INSTANCE;
                } catch (IllegalArgumentException e) {
                    throw Fail.INSTANCE;
                }
                advance();
                if (!text.isEmpty()) {
                    // The C lexer reports a middle part's end as the position reached after
                    // consuming `{{`/`}}`, which is exactly where the next token starts.
                    Token next = tok();
                    Ast constant = Ast.node("Constant", "value", text, "kind", null)
                            .at(middle.startRow(), middle.startCol(),
                                    next.startRow(), next.startCol());
                    values.add(constant);
                }
                continue;
            }
            if (isOp("{")) {
                values.addAll(replacementField(template, raw, template));
                continue;
            }
            if (isOp("}")) {
                advance();
                continue;
            }
            throw Fail.INSTANCE;
        }
        advance();
        Ast node = Ast.node(template ? "TemplateStr" : "JoinedStr", "values", values);
        return at(node, start);
    }

    /**
     * A refusal from {@code invalid_fstring_replacement_field}. The grammar guards these with
     * {@code PyErr_Occurred()}: when the lazy tokenizer has already failed further on, it keeps
     * the tokenizer's error instead, which here means failing the rule.
     */
    private ParseError fieldError(String message) {
        if (lexicalFailureReached()
                || nestedFStringRefusal()
                || (pos >= toks.length && lexicalFailure != null)) {
            throw Fail.INSTANCE;
        }
        return error("SyntaxError", message, tok());
    }

    /**
     * The delimiter refusal, unless the next token starts a second expression. Then the reference
     * reaches {@code invalid_expression}'s "forgot a comma" alternative first.
     */
    private ParseError expectedDelimiter(String message) {
        ParseError hint = fieldDelimiterHint();
        if (hint != null) {
            return hint;
        }
        return fieldError(message);
    }

    /** Replaces a {@code {…}} field; only a t-string's top-level field becomes an Interpolation. */
    private List<Object> replacementField(boolean template, boolean raw, boolean interpolation) {
        String prefix = template ? "t" : "f";
        int brace = mark();
        expectOp("{");
        // invalid_fstring_replacement_field: the first four alternatives name the punctuator
        // the writer left where an expression belongs.
        if (isOp("=") || isOp("!") || isOp(":") || isOp("}")) {
            throw fieldError(
                    prefix + "-string: valid expression required before '" + text() + "'");
        }
        Ast value;
        int valueStart = mark();
        try {
            value = annotatedRhs();
        } catch (Fail fail) {
            throw fieldError(prefix + "-string: expecting a valid expression after '{'");
        }
        if (value.kind().equals("Starred")) {
            // A starred expression only parses at this position, but it has no container to
            // unpack into.
            throw error("SyntaxError", "can't use starred expression here", tokenAt(valueStart));
        }
        boolean debug = eatOp("=");
        int delimiter = -1;
        int conversion = -1;
        if (debug) {
            if (!(isOp("!") || isOp(":") || isOp("}"))) {
                throw expectedDelimiter(prefix + "-string: expecting '!', or ':', or '}'");
            }
        } else if (!(isOp("!") || isOp(":") || isOp("}"))) {
            // invalid_expression's `disjunction expression_without_invalid` alternative fires
            // first for two adjacent expressions, producing the comma hint.
            throw expectedDelimiter(prefix + "-string: expecting '=', or '!', or ':', or '}'");
        }
        if (isOp("!")) {
            delimiter = mark();
            advance();
            if (isOp(":") || isOp("}")) {
                // invalid_fstring_conversion_character: a missing conversion is reported on the
                // following token, which is the one the lookahead filled.
                throw fieldError(prefix + "-string: missing conversion character");
            }
            if (!isIdentifier()) {
                throw fieldError(prefix + "-string: invalid conversion character");
            }
            int conversionToken = mark();
            Token bang = tokenAt(delimiter);
            Token nameToken = tokenAt(conversionToken);
            if (bang.endRow() != nameToken.startRow() || bang.endCol() != nameToken.startCol()) {
                if (lexicalFailureReached()) {
                    throw Fail.INSTANCE;
                }
                throw errorSpan("SyntaxError",
                        prefix + "-string: conversion type must come right after the"
                                + " exclamation mark", bang, nameToken);
            }
            String name = expectName();
            conversion = switch (name) {
                case "s" -> 115;
                case "r" -> 114;
                case "a" -> 97;
                default -> -1;
            };
            if (conversion < 0) {
                if (lexicalFailureReached()) {
                    throw Fail.INSTANCE;
                }
                throw error("SyntaxError",
                        prefix + "-string: invalid conversion character '" + name
                                + "': expected 's', 'r', or 'a'",
                        tokenAt(conversionToken));
            }
            if (!(isOp(":") || isOp("}"))) {
                throw fieldError(prefix + "-string: expecting ':' or '}'");
            }
        }
        Ast format = null;
        if (isOp(":")) {
            if (delimiter < 0) {
                delimiter = mark();
            }
            format = formatSpec(template, raw);
        }
        expectOp("}");
        int rbrace = pos - 1;
        if (delimiter < 0) {
            delimiter = rbrace;
        }
        if (debug && conversion < 0 && format == null) {
            conversion = 114;
        }

        List<Object> result = new ArrayList<>();
        if (debug) {
            String debugText = stripComments(
                    slice(tokenAt(brace).startRow(), tokenAt(brace).startCol() + 1,
                            tokenAt(delimiter).startRow(), tokenAt(delimiter).startCol()));
            Ast constant = Ast.node("Constant", "value", debugText, "kind", null)
                    .at(startRow(brace), startCol(brace) + 1,
                            startRow(delimiter), startCol(delimiter));
            result.add(constant);
        }

        if (interpolation) {
            String text = stripComments(
                    slice(tokenAt(brace).startRow(), tokenAt(brace).startCol() + 1,
                            tokenAt(delimiter).startRow(), tokenAt(delimiter).startCol()));
            if (debug) {
                text = stripDebug(text);
            }
            Ast node = Ast.node("Interpolation",
                    "value", value,
                    "str", text,
                    "conversion", conversion,
                    "format_spec", format);
            result.add(at(node, brace));
        } else {
            Ast formatted = Ast.node("FormattedValue",
                    "value", value,
                    "conversion", conversion,
                    "format_spec", format);
            result.add(at(formatted, brace));
        }
        return result;
    }

    /**
     * Mirrors the {@code #} pass of {@code set_ftstring_expr}: characters after a comment marker
     * are dropped while the line break the comment hid is kept. Quotes and backslash escapes are
     * honoured so a {@code #} inside a string literal survives.
     */
    private static String stripComments(String text) {
        if (text.indexOf('#') < 0) {
            return text;
        }
        StringBuilder out = new StringBuilder(text.length());
        int i = 0;
        int n = text.length();
        boolean inString = false;
        char quote = 0;
        while (i < n) {
            char c = text.charAt(i);
            if (c == '\\') {
                out.append(c);
                i++;
                if (i < n) {
                    out.append(text.charAt(i));
                    i++;
                }
            } else if (c == '"' || c == '\'') {
                if (!inString) {
                    inString = true;
                    quote = c;
                } else if (c == quote) {
                    inString = false;
                }
                out.append(c);
                i++;
            } else if (c == '#' && !inString) {
                while (i < n && text.charAt(i) != '\n') {
                    i++;
                }
                if (i < n) {
                    out.append('\n');
                    i++;
                }
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    /**
     * Mirrors {@code _strip_interpolation_debug_expr}: drop whitespace (and line continuations)
     * after the debug {@code =}, then the {@code =} itself; whitespace before it is preserved.
     */
    private static String stripDebug(String text) {
        int end = text.length();
        while (end > 0) {
            boolean hasNewline = false;
            while (end > 0) {
                char c = text.charAt(end - 1);
                if (!Character.isWhitespace(c)) {
                    break;
                }
                if (c == '\r' || c == '\n') {
                    hasNewline = true;
                }
                end--;
            }
            if (!hasNewline || end == 0 || text.charAt(end - 1) != '\\') {
                break;
            }
            end--;
        }
        if (end == 0 || text.charAt(end - 1) != '=') {
            return text;
        }
        return text.substring(0, end - 1);
    }

    private Ast formatSpec(boolean template, boolean raw) {
        int colon = mark();
        expectOp(":");
        List<Object> values = new ArrayList<>();
        while (!isOp("}")) {
            if (atEnd()) {
                throw fieldError(
                        (template ? "t" : "f") + "-string: expecting '}', or format specs");
            }
            if (type() == (template ? Tokens.TSTRING_MIDDLE : Tokens.FSTRING_MIDDLE)) {
                Token middle = tok();
                String text;
                try {
                    warnInvalidEscapes(middle.string(), middle, raw);
                    text = Literal.decodeMiddle(middle.string(), raw);
                } catch (Literal.Decode e) {
                    recordDecode(e, middle, pos);
                    throw Fail.INSTANCE;
                } catch (IllegalArgumentException e) {
                    throw Fail.INSTANCE;
                }
                advance();
                if (!text.isEmpty()) {
                    Token next = tok();
                    appendConstant(values, Ast.node("Constant", "value", text, "kind", null)
                            .at(middle.startRow(), middle.startCol(),
                                    next.startRow(), next.startCol()));
                }
                continue;
            }
            if (isOp("{")) {
                values.addAll(replacementField(template, raw, false));
                continue;
            }
            // FSTRING_END before the closing brace: the f-string ran out of characters.
            throw fieldError(
                    (template ? "t" : "f") + "-string: expecting '}', or format specs");
        }
        int last = lastNonWhite(pos - 1);
        List<Ast> parts = new ArrayList<>(values.size());
        for (Object value : values) {
            parts.add((Ast) value);
        }
        // `_PyPegen_setup_full_format_spec` folds the spec through the same concatenation the
        // expression level uses, so `f"{x:h1{y=}h2}"` keeps one `h1y=` constant rather than two
        // neighbours and every empty part disappears.
        Ast spec = parts.isEmpty()
                ? Ast.node("JoinedStr", "values", new ArrayList<>())
                : joinedValues(parts);
        return span(spec, colon, last);
    }

    protected Ast annotatedRhs() {
        if (isName("yield")) {
            return yieldExpr();
        }
        return starExpressions();
    }

    private Ast concatenate(List<Ast> parts, int start) {
        boolean anyJoined = false;
        boolean anyTemplate = false;
        for (Ast part : parts) {
            if (part.kind().equals("JoinedStr")) {
                anyJoined = true;
            } else if (part.kind().equals("TemplateStr")) {
                anyTemplate = true;
            }
        }
        if (anyTemplate && parts.size() > 1) {
            // A template string is its own literal kind: it cannot be joined with plain, byte or
            // f-string literals, only with other template strings.
            for (Ast part : parts) {
                if (!part.kind().equals("TemplateStr")) {
                    throw errorSpan("SyntaxError",
                            "cannot mix t-string literals with string or bytes literals",
                            tokenAt(start), tokenAt(lastNonWhite(pos - 1)));
                }
            }
        }
        if (parts.size() == 1 && !anyJoined && !anyTemplate) {
            // A lone plain string keeps its own kind and token span, as
            // _PyPegen_concatenate_strings does when no f-string is involved.
            return parts.get(0);
        }
        if (anyJoined || anyTemplate) {
            for (Ast part : parts) {
                if (part.kind().equals("Constant") && part.field("value") instanceof byte[]) {
                    throw errorSpan("SyntaxError", "cannot mix bytes and nonbytes literals",
                            tokenAt(start), tokenAt(lastNonWhite(pos - 1)));
                }
            }
            return at(joinedValues(parts, anyTemplate ? "TemplateStr" : "JoinedStr"), start);
        }
        boolean bytes = false;
        boolean text = false;
        for (Ast part : parts) {
            if (part.field("value") instanceof byte[]) {
                bytes = true;
            } else {
                text = true;
            }
        }
        if (bytes && text) {
            throw errorSpan("SyntaxError", "cannot mix bytes and nonbytes literals",
                    tokenAt(start), tokenAt(lastNonWhite(pos - 1)));
        }
        Object value;
        if (bytes) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            for (Ast part : parts) {
                byte[] chunk = (byte[]) part.field("value");
                out.write(chunk, 0, chunk.length);
            }
            value = out.toByteArray();
        } else {
            StringBuilder sb = new StringBuilder();
            for (Ast part : parts) {
                sb.append((String) part.field("value"));
            }
            value = sb.toString();
        }
        Object kind = parts.get(0).field("kind");
        Ast constant = Ast.node("Constant", "value", value, "kind", kind);
        return at(constant, start);
    }

    /**
     * The values of a joined string, flattened and folded as {@code _build_concatenated_str}
     * builds them: nested {@code JoinedStr}/{@code TemplateStr} values are spliced in, adjacent
     * text constants are merged, and empty text parts are dropped.
     */
    private Ast joinedValues(List<Ast> parts, String kind) {
        List<Object> values = new ArrayList<>();
        for (Ast part : parts) {
            if (part.kind().equals("JoinedStr") || part.kind().equals("TemplateStr")) {
                Object raw = part.field("values");
                if (raw instanceof List<?> list) {
                    for (Object value : list) {
                        appendConstant(values, (Ast) value);
                    }
                }
            } else {
                appendConstant(values, part);
            }
        }
        return Ast.node(kind, "values", values);
    }

    private Ast joinedValues(List<Ast> parts) {
        return joinedValues(parts, "JoinedStr");
    }

    /**
     * Appends one value to a concatenated string expression. Consecutive string constants are
     * merged with the first one's kind and span, as {@code _build_concatenated_joined_str} does;
     * {@code FormattedValue}/{@code Interpolation} are appended untouched.
     */
    private void appendConstant(List<Object> values, Ast value) {
        if (!(value.field("value") instanceof String text)) {
            values.add(value);
            return;
        }
        if (text.isEmpty()) {
            // A joined string never keeps an empty text part: `_build_concatenated_str` drops every
            // empty constant, so `f"{x}" ""` is the FormattedValue alone.
            return;
        }
        if (!values.isEmpty()) {
            Ast last = (Ast) values.get(values.size() - 1);
            if (last.kind().equals("Constant") && last.field("value") instanceof String) {
                String merged = ((String) last.field("value")) + ((String) value.field("value"));
                Ast constant = Ast.node("Constant", "value", merged, "kind", last.field("kind"))
                        .at(last.lineno(), last.colOffset(), value.endLineno(),
                                value.endColOffset());
                values.set(values.size() - 1, constant);
                return;
            }
        }
        values.add(value);
    }

    // ------------------------------------------------------------------- numbers

    /**
     * The literal's value, refusing a decimal integer longer than the interpreter's conversion
     * limit. The reference makes the same check inside {@code _PyLong_FromString}, so a decimal
     * literal is bounded at parse time while a power-of-two base reads whatever its length.
     */
    private Object numberValue(String text) {
        Object value = number(text);
        int max = PyRuntime.intMaxStrDigits();
        String cleaned = text.replace("_", "");
        boolean decimal = !cleaned.isEmpty()
                && cleaned.chars().allMatch(ParserExpr::isDecimalDigit)
                && cleaned.indexOf('.') < 0
                && cleaned.indexOf('e') < 0
                && cleaned.indexOf('E') < 0;
        if (max > 0 && decimal && cleaned.length() > max) {
            throw error("SyntaxError",
                    "Exceeds the limit (" + max + " digits) for integer string conversion: "
                            + "value has " + cleaned.length() + " digits; "
                            + "use sys.set_int_max_str_digits() to increase the limit "
                            + "- Consider hexadecimal for huge integer literals to avoid "
                            + "decimal conversion limits.",
                    tok());
        }
        return value;
    }

    private static boolean isDecimalDigit(int c) {
        return c >= '0' && c <= '9';
    }

    static Object number(String text) {
        String cleaned = text.replace("_", "");
        if (cleaned.isEmpty()) {
            return BigInteger.ZERO;
        }
        char last = cleaned.charAt(cleaned.length() - 1);
        if (last == 'j' || last == 'J') {
            double imag = Double.parseDouble(cleaned.substring(0, cleaned.length() - 1));
            return new Ast.Complex(0.0, imag);
        }
        // A radix prefix is tested before the exponent marker: `0x1fbe` ends in an `e` that is a
        // hexadecimal digit, not the start of a float's exponent.
        if (cleaned.length() > 2 && cleaned.charAt(0) == '0') {
            char base = cleaned.charAt(1);
            if (base == 'x' || base == 'X') {
                return new BigInteger(cleaned.substring(2), 16);
            }
            if (base == 'o' || base == 'O') {
                return new BigInteger(cleaned.substring(2), 8);
            }
            if (base == 'b' || base == 'B') {
                return new BigInteger(cleaned.substring(2), 2);
            }
        }
        if (cleaned.indexOf('.') >= 0 || cleaned.indexOf('e') >= 0 || cleaned.indexOf('E') >= 0) {
            return Double.parseDouble(cleaned);
        }
        return new BigInteger(cleaned);
    }

    // ------------------------------------------------------------------- targets

    protected Ast starTargets() {
        int start = mark();
        Ast first = starTarget();
        if (!isOp(",")) {
            return first;
        }
        List<Object> elts = new ArrayList<>();
        elts.add(first);
        while (eatOp(",")) {
            if (!startsTarget()) {
                break;
            }
            elts.add(starTarget());
        }
        return at(Ast.node("Tuple", "elts", elts, "ctx", Ast.node("Store")), start);
    }

    protected Ast starTarget() {
        int start = mark();
        if (isOp("*")) {
            advance();
            Ast inner = targetWithStarAtom();
            return at(Ast.node("Starred", "value", setCtx(inner, "Store"),
                    "ctx", Ast.node("Store")), start);
        }
        return targetWithStarAtom();
    }

    /** {@code target_with_star_atom}: attribute/subscript chain or a star atom. */
    private Ast targetWithStarAtom() {
        int start = mark();
        int before = mark();
        try {
            Ast primary = tPrimary();
            if (primary.kind().equals("Attribute") || primary.kind().equals("Subscript")) {
                return setCtx(primary, "Store");
            }
        } catch (Fail fail) {
            reset(before);
        }
        return starAtom();
    }

    private Ast starAtom() {
        int start = mark();
        if (isIdentifier()) {
            String name = expectName();
            return span(Ast.node("Name", "id", name, "ctx", Ast.node("Store")), start, start);
        }
        if (isOp("(")) {
            expectOp("(");
            if (isOp(")")) {
                expectOp(")");
                return at(Ast.node("Tuple", "elts", List.of(), "ctx", Ast.node("Store")),
                        start);
            }
            if (isOp("*")) {
                List<Object> elts = new ArrayList<>();
                elts.add(starTarget());
                while (eatOp(",")) {
                    if (isOp(")")) {
                        break;
                    }
                    elts.add(starTarget());
                }
                expectOp(")");
                return at(Ast.node("Tuple", "elts", elts, "ctx", Ast.node("Store")), start);
            }
            Ast first = setCtx(targetWithStarAtom(), "Store");
            if (isOp(",")) {
                List<Object> elts = new ArrayList<>();
                elts.add(first);
                while (eatOp(",")) {
                    if (isOp(")")) {
                        break;
                    }
                    elts.add(starTarget());
                }
                expectOp(")");
                return at(Ast.node("Tuple", "elts", elts, "ctx", Ast.node("Store")), start);
            }
            expectOp(")");
            return first;
        }
        if (isOp("[")) {
            expectOp("[");
            List<Object> elts = new ArrayList<>();
            if (!isOp("]")) {
                elts.add(starTarget());
                while (eatOp(",")) {
                    if (isOp("]")) {
                        break;
                    }
                    elts.add(starTarget());
                }
            }
            expectOp("]");
            return at(Ast.node("List", "elts", elts, "ctx", Ast.node("Store")), start);
        }
        throw Fail.INSTANCE;
    }

    protected Ast singleTarget() {
        int start = mark();
        int saved = mark();
        try {
            Ast chain = tPrimary();
            if (chain.kind().equals("Attribute") || chain.kind().equals("Subscript")) {
                return setCtx(chain, "Store");
            }
        } catch (Fail fail) {
            reset(saved);
        }
        if (isIdentifier()) {
            String name = expectName();
            return span(Ast.node("Name", "id", name, "ctx", Ast.node("Store")), start, start);
        }
        if (isOp("(")) {
            expectOp("(");
            Ast inner = singleTarget();
            expectOp(")");
            return inner;
        }
        throw Fail.INSTANCE;
    }

    /** {@code t_primary}: an atom followed by at least one trailer, without {@code await}. */
    protected Ast tPrimary() {
        int start = mark();
        Ast node = atom();
        int trailers = 0;
        while (true) {
            if (isOp(".")) {
                advance();
                String attr = expectIdentifier();
                node = at(Ast.node("Attribute", "value", node, "attr", attr,
                        "ctx", Ast.node("Load")), start);
                trailers++;
                continue;
            }
            if (isOp("(")) {
                int saved = mark();
                Ast genexp = null;
                try {
                    genexp = tryGenexpCall(node, start);
                } catch (Fail fail) {
                    reset(saved);
                }
                if (genexp != null) {
                    node = genexp;
                    trailers++;
                    continue;
                }
                reset(saved);
                node = call(node, start);
                trailers++;
                continue;
            }
            if (isOp("[")) {
                advance();
                Ast slice = slices();
                expectOp("]");
                node = at(Ast.node("Subscript", "value", node, "slice", slice,
                        "ctx", Ast.node("Load")), start);
                trailers++;
                continue;
            }
            break;
        }
        if (trailers == 0) {
            throw Fail.INSTANCE;
        }
        return node;
    }

    protected List<Object> delTargets() {
        List<Object> targets = new ArrayList<>();
        targets.add(delTarget());
        while (eatOp(",")) {
            if (!startsTarget()) {
                break;
            }
            targets.add(delTarget());
        }
        return targets;
    }

    private Ast delTarget() {
        // A starred target is legal on the left of `=` but not after `del`; `del *x` is a syntax
        // error the statement-level hint reports as "cannot delete starred".
        return delTAtom();
    }

    private Ast delTAtom() {
        int start = mark();
        int saved = mark();
        try {
            Ast chain = tPrimary();
            if (chain.kind().equals("Attribute") || chain.kind().equals("Subscript")) {
                return setCtx(chain, "Del");
            }
        } catch (Fail fail) {
            reset(saved);
        }
        if (isIdentifier()) {
            String name = expectName();
            return span(Ast.node("Name", "id", name, "ctx", Ast.node("Del")), start, start);
        }
        if (isOp("(")) {
            // `del ()` is an empty tuple target, `del (x)` is the name itself, and `del (x, y)`
            // is a tuple; the reference reads the parentheses as `t_atom`'s optional tuple list.
            expectOp("(");
            if (eatOp(")")) {
                return at(Ast.node("Tuple", "elts", List.of(), "ctx", Ast.node("Del")), start);
            }
            List<Object> elts = new ArrayList<>();
            elts.add(delTarget());
            boolean comma = false;
            while (eatOp(",")) {
                comma = true;
                if (isOp(")")) {
                    break;
                }
                elts.add(delTarget());
            }
            expectOp(")");
            if (!comma && elts.size() == 1 && ((Ast) elts.get(0)).kind().equals("Starred")) {
                // `del (*x)` is a lone starred expression, not the `del (*x,)` tuple target.
                throw error("SyntaxError", "cannot use starred expression here",
                        tokenAt(start + 1));
            }
            if (!comma) {
                return (Ast) elts.get(0);
            }
            return at(Ast.node("Tuple", "elts", elts, "ctx", Ast.node("Del")), start);
        }
        if (isOp("[")) {
            expectOp("[");
            List<Object> elts = new ArrayList<>();
            if (!isOp("]")) {
                elts.add(delTarget());
                while (eatOp(",")) {
                    if (isOp("]")) {
                        break;
                    }
                    elts.add(delTarget());
                }
            }
            expectOp("]");
            return at(Ast.node("List", "elts", elts, "ctx", Ast.node("Del")), start);
        }
        throw Fail.INSTANCE;
    }

    /** Applies {@code _PyPegen_set_expr_context} semantics in place. */
    protected Ast setCtx(Ast node, String ctx) {
        switch (node.kind()) {
            case "Tuple":
            case "List": {
                Object elts = node.field("elts");
                if (elts instanceof List<?> list) {
                    for (Object element : list) {
                        setCtx((Ast) element, ctx);
                    }
                }
                node.set("ctx", Ast.node(ctx));
                return node;
            }
            case "Starred": {
                Object value = node.field("value");
                if (value instanceof Ast inner) {
                    setCtx(inner, ctx);
                }
                node.set("ctx", Ast.node(ctx));
                return node;
            }
            default:
                node.set("ctx", Ast.node(ctx));
                return node;
        }
    }

    private boolean startsTarget() {
        return isOp("*") || isOp("(") || isOp("[") || isIdentifier();
    }

    // ------------------------------------------------------------------ patterns

    protected Ast patterns() {
        int start = mark();
        int saved = mark();
        try {
            Ast first = maybeStarPattern();
            if (isOp(",")) {
                List<Object> elts = new ArrayList<>();
                elts.add(first);
                while (eatOp(",")) {
                    if (isOp(":") || isName("if")) {
                        break;
                    }
                    elts.add(maybeStarPattern());
                }
                return at(Ast.node("MatchSequence", "patterns", elts), start);
            }
        } catch (Fail fail) {
            // fall through to a full pattern
        }
        reset(saved);
        return pattern();
    }

    protected Ast pattern() {
        return (Ast) rule(R_PATTERN, () -> {
            int start = mark();
            Ast inner = orPattern();
            if (isName("as")) {
                advance();
                String name = captureTarget();
                return at(Ast.node("MatchAs", "pattern", inner, "name", name), start);
            }
            return inner;
        });
    }

    private Ast maybeStarPattern() {
        int start = mark();
        if (isOp("*")) {
            advance();
            String name;
            if (isIdentifier() && text().equals("_")) {
                advance();
                name = null;
            } else {
                name = captureTarget();
            }
            return at(Ast.node("MatchStar", "name", name), start);
        }
        return pattern();
    }

    private String captureTarget() {
        if (!isIdentifier() || text().equals("_")) {
            throw Fail.INSTANCE;
        }
        int nameToken = mark();
        String name = expectName();
        if (isOp(".")) {
            // `case x as obj.attr` names a dotted expression where a plain capture is required.
            while (isOp(".")) {
                advance();
                if (isIdentifier()) {
                    advance();
                }
            }
            throw errorSpan("SyntaxError", "cannot use attribute as pattern target",
                    tokenAt(nameToken), toks[pos - 1]);
        }
        if (isOp("(") || isOp("=")) {
            throw Fail.INSTANCE;
        }
        return name;
    }

    private Ast orPattern() {
        int start = mark();
        List<Object> alternatives = new ArrayList<>();
        alternatives.add(closedPattern());
        while (eatOp("|")) {
            alternatives.add(closedPattern());
        }
        if (alternatives.size() == 1) {
            return (Ast) alternatives.get(0);
        }
        return at(Ast.node("MatchOr", "patterns", alternatives), start);
    }

    private Ast closedPattern() {
        return (Ast) rule(R_CLOSED_PATTERN, () -> {
            int start = mark();
            if (isName("None")) {
                advance();
                return span(Ast.node("MatchSingleton", "value", null), start, start);
            }
            if (isName("True")) {
                advance();
                return span(Ast.node("MatchSingleton", "value", Boolean.TRUE), start, start);
            }
            if (isName("False")) {
                advance();
                return span(Ast.node("MatchSingleton", "value", Boolean.FALSE), start, start);
            }
            if (type() == Tokens.NUMBER || isOp("-")) {
                return literalPattern();
            }
            if (type() == Tokens.STRING || type() == Tokens.FSTRING_START
                    || type() == Tokens.TSTRING_START) {
                Ast strings = strings();
                return at(Ast.node("MatchValue", "value", strings), start);
            }
            if (isOp("(")) {
                int saved = mark();
                // `group_pattern` is one choice and `sequence_pattern` the next; a `()` that cannot
                // be a group is a zero-element sequence pattern, which is why the attempt has to
                // give the tokens back rather than end the rule.
                try {
                    expectOp("(");
                    Ast inner = pattern();
                    if (eatOp(")")) {
                        return inner;
                    }
                } catch (Fail fail) {
                    // not a group pattern; fall through to the sequence form
                }
                reset(saved);
                return sequencePattern('(', ')');
            }
            if (isOp("[")) {
                return sequencePattern('[', ']');
            }
            if (isOp("{")) {
                return mappingPattern();
            }
            if (isIdentifier()) {
                if (text().equals("_")) {
                    advance();
                    return span(Ast.node("MatchAs", "pattern", null, "name", null), start, start);
                }
                return namePattern();
            }
            throw Fail.INSTANCE;
        });
    }

    private Ast literalPattern() {
        int start = mark();
        return at(Ast.node("MatchValue", "value", complexNumber()), start);
    }

    /** {@code complex_number}: a signed real part, optionally followed by {@code ± imaginary}. */
    private Ast complexNumber() {
        int start = mark();
        Ast first = signedNumber();
        int afterFirst = mark();
        if (isOp("+") || isOp("-")) {
            String op = isOp("-") ? "Sub" : "Add";
            advance();
            Ast imag = signedNumber();
            int afterImag = mark();
            // A complex literal puts the real part first and an imaginary number after the sign;
            // the two wrong orders are parser refusals, as in the reference.
            if (isImaginaryLiteral(tokenAt(afterFirst - 1))) {
                throw errorSpan("SyntaxError", "real number required in complex literal",
                        tokenAt(start), tokenAt(afterImag - 1));
            }
            if (!isImaginaryLiteral(tokenAt(afterImag - 1))) {
                throw errorSpan("SyntaxError", "imaginary number required in complex literal",
                        tokenAt(start), tokenAt(afterImag - 1));
            }
            return at(Ast.node("BinOp", "left", first, "op", Ast.node(op), "right", imag), start);
        }
        return first;
    }

    /** Whether a number literal's text ends in the imaginary suffix. */
    private static boolean isImaginaryLiteral(Token token) {
        String text = token.string();
        if (text.isEmpty()) {
            return false;
        }
        char last = text.charAt(text.length() - 1);
        return last == 'j' || last == 'J';
    }

    /** {@code signed_number}/{@code signed_real_number}: a NUMBER, optionally prefixed by '-'. */
    private Ast signedNumber() {
        int start = mark();
        if (eatOp("-")) {
            Ast number = numberConstant();
            return at(Ast.node("UnaryOp", "op", Ast.node("USub"), "operand", number), start);
        }
        return numberConstant();
    }

    private Ast numberConstant() {
        if (type() != Tokens.NUMBER) {
            throw Fail.INSTANCE;
        }
        int start = mark();
        Object value = numberValue(tok().string());
        advance();
        return span(Ast.node("Constant", "value", value, "kind", null), start, start);
    }

    private Ast sequencePattern(char open, char close) {
        int start = mark();
        expectOp(String.valueOf(open));
        List<Object> elements = new ArrayList<>();
        boolean sawComma = false;
        if (!isOp(String.valueOf(close))) {
            elements.add(maybeStarPattern());
            while (eatOp(",")) {
                sawComma = true;
                if (isOp(String.valueOf(close))) {
                    break;
                }
                elements.add(maybeStarPattern());
            }
        }
        expectOp(String.valueOf(close));
        // `open_sequence_pattern` needs the comma: `case (*x)` is a parenthesised group whose body is
        // not a pattern, so the reference refuses it, while `case (*x,)` is a one-element sequence.
        if (open == '(' && !sawComma && elements.size() == 1
                && ((Ast) elements.get(0)).kind().equals("MatchStar")) {
            throw error("SyntaxError", "invalid syntax", tokenAt(start));
        }
        return at(Ast.node("MatchSequence", "patterns", elements), start);
    }

    private Ast mappingPattern() {
        int start = mark();
        expectOp("{");
        List<Object> keys = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        String rest = null;
        if (!isOp("}")) {
            if (isOp("**")) {
                advance();
                rest = captureTarget();
                if (isOp(",")) {
                    // `**rest` must be the last subpattern; the reference reports the item after
                    // the comma, not the comma itself.
                    advance();
                    if (!isOp("}")) {
                        throw error("SyntaxError", "invalid syntax", tok());
                    }
                }
            } else {
                keyValuePattern(keys, values);
                while (eatOp(",")) {
                    if (isOp("}")) {
                        break;
                    }
                    if (isOp("**")) {
                        advance();
                        rest = captureTarget();
                        break;
                    }
                    keyValuePattern(keys, values);
                }
            }
        }
        expectOp("}");
        return at(Ast.node("MatchMapping", "keys", keys, "patterns", values, "rest", rest), start);
    }

    private void keyValuePattern(List<Object> keys, List<Object> values) {
        keys.add(patternKey());
        expectOp(":");
        values.add(pattern());
    }

    private Ast patternKey() {
        int start = mark();
        if (isName("None")) {
            advance();
            return span(Ast.node("Constant", "value", null, "kind", null), start, start);
        }
        if (isName("True")) {
            advance();
            return span(Ast.node("Constant", "value", Boolean.TRUE, "kind", null), start, start);
        }
        if (isName("False")) {
            advance();
            return span(Ast.node("Constant", "value", Boolean.FALSE, "kind", null), start, start);
        }
        if (type() == Tokens.NUMBER || isOp("-")) {
            // A mapping key is a `literal_expr`, so a complex literal such as `-0-0j` is a key.
            return complexNumber();
        }
        if (type() == Tokens.STRING || type() == Tokens.FSTRING_START) {
            return strings();
        }
        if (isIdentifier()) {
            return dottedValue(start);
        }
        throw Fail.INSTANCE;
    }

    private Ast namePattern() {
        int start = mark();
        // capture_pattern: NAME !('.' | '(' | '=')
        int saved = mark();
        String name = expectName();
        if (!isOp(".") && !isOp("(") && !isOp("=")) {
            return at(Ast.node("MatchAs", "pattern", null, "name", name), start);
        }
        reset(saved);
        Ast dotted = dottedValue(start);
        if (dotted.kind().equals("Name")) {
            // A bare name followed by '(' or '=' falls through to class_pattern.
            if (isOp("(")) {
                return classPattern(dotted, start);
            }
            throw Fail.INSTANCE;
        }
        if (isOp(".") || isOp("=") || isOp("(")) {
            if (isOp("(")) {
                return classPattern(dotted, start);
            }
            throw Fail.INSTANCE;
        }
        return at(Ast.node("MatchValue", "value", dotted), start);
    }

    private Ast dottedValue(int start) {
        String name = expectIdentifier();
        Ast node = span(Ast.node("Name", "id", name, "ctx", Ast.node("Load")), start, start);
        while (isOp(".")) {
            advance();
            int atIndex = mark();
            String attr = expectIdentifier();
            node = span(Ast.node("Attribute", "value", node, "attr", attr,
                    "ctx", Ast.node("Load")), start, atIndex);
        }
        return node;
    }

    private Ast classPattern(Ast cls, int start) {
        expectOp("(");
        List<Object> positional = new ArrayList<>();
        List<Object> keywordAttrs = new ArrayList<>();
        List<Object> keywordPatterns = new ArrayList<>();
        boolean inKeywords = false;
        while (!isOp(")")) {
            if (isIdentifier() && isOpAt(1, "=")) {
                inKeywords = true;
                keywordAttrs.add(expectName());
                advance();
                keywordPatterns.add(pattern());
            } else {
                if (inKeywords) {
                    throw Fail.INSTANCE;
                }
                positional.add(pattern());
            }
            if (!eatOp(",")) {
                break;
            }
        }
        expectOp(")");
        return at(Ast.node("MatchClass", "cls", cls, "patterns", positional,
                "kwd_attrs", keywordAttrs, "kwd_patterns", keywordPatterns), start);
    }

    // ----------------------------------------------------------- type parameters

    protected List<Object> typeParams() {
        requireFeature(12, "Type parameter lists are");
        expectOp("[");
        List<Object> params = new ArrayList<>();
        while (!isOp("]")) {
            params.add(typeParam());
            if (!eatOp(",")) {
                break;
            }
        }
        expectOp("]");
        for (Object param : params) {
            if (param instanceof Ast node && node.field("default_value") != null) {
                requireFeature(13, "Type parameter defaults are");
            }
        }
        return params;
    }

    private Ast typeParam() {
        int start = mark();
        if (isOp("*")) {
            advance();
            String name = expectIdentifier();
            if (isOp(":")) {
                // The grammar lets the colon be written; the refusal is a named one, the way CPython's
                // `ast.c` reports a bound — or a tuple of them — on a starred parameter.
                advance();
                Ast bound = expression();
                throw error("SyntaxError",
                        ("Tuple".equals(bound.kind())
                                ? "cannot use constraints with TypeVarTuple"
                                : "cannot use bound with TypeVarTuple"), tok());
            }
            Ast default_ = (Ast) optional(() -> {
                expectOp("=");
                return typeParamDefault();
            });
            return at(Ast.node("TypeVarTuple", "name", name, "default_value", default_), start);
        }
        if (isOp("**")) {
            advance();
            String name = expectIdentifier();
            if (isOp(":")) {
                advance();
                Ast bound = expression();
                throw error("SyntaxError",
                        ("Tuple".equals(bound.kind())
                                ? "cannot use constraints with ParamSpec"
                                : "cannot use bound with ParamSpec"), tok());
            }
            Ast default_ = (Ast) optional(() -> {
                expectOp("=");
                return expression();
            });
            return at(Ast.node("ParamSpec", "name", name, "default_value", default_), start);
        }
        String name = expectIdentifier();
        Ast bound = (Ast) optional(() -> {
            expectOp(":");
            return expression();
        });
        Ast default_ = (Ast) optional(() -> {
            expectOp("=");
            return expression();
        });
        return at(Ast.node("TypeVar", "name", name, "bound", bound, "default_value", default_),
                start);
    }

    /**
     * {@code star_expression}, the shape CPython's grammar allows after a {@code TypeVarTuple}'s
     * {@code =}: {@code *tuple[int]} is a default written with the star, and it is the only place a
     * {@code Starred} node is wanted rather than refused.
     */
    private Ast typeParamDefault() {
        int start = mark();
        if (isOp("*")) {
            advance();
            Ast value = expression();
            return at(Ast.node("Starred", "value", value), start);
        }
        return expression();
    }

    // ------------------------------------------------------------------ lambdas

    private Ast lambdef() {
        int start = mark();
        expectWord("lambda");
        Ast args;
        int saved = mark();
        try {
            args = parameters(true);
        } catch (Fail fail) {
            reset(saved);
            if (!isOp(":")) {
                throw Fail.INSTANCE;
            }
            args = emptyArguments();
        }
        expectOp(":");
        // invalid_expression: 'lambda' [lambda_params] ':' &FSTRING_MIDDLE. The tokenizer turns
        // the colon into a format-spec switch, so the body cannot be read here; the reference
        // reports the unparenthesized lambda instead of a format-spec mismatch.
        if (type() == Tokens.FSTRING_MIDDLE || type() == Tokens.TSTRING_MIDDLE) {
            throw errorSpan("SyntaxError",
                    (type() == Tokens.TSTRING_MIDDLE ? "t" : "f")
                            + "-string: lambda expressions are not allowed without parentheses",
                    tokenAt(start), tokenAt(pos - 1));
        }
        Ast body = expression();
        return at(Ast.node("Lambda", "args", args, "body", body), start);
    }

    protected Ast emptyArguments() {
        return Ast.node("arguments", "posonlyargs", List.of(), "args", List.of(),
                "vararg", null, "kwonlyargs", List.of(), "kw_defaults", List.of(),
                "kwarg", null, "defaults", List.of());
    }

    protected Ast parameters(boolean lambda) {
        int start = mark();
        for (int alternative = 0; alternative < 5; alternative++) {
            reset(start);
            try {
                Ast parameters = parametersAlternative(alternative, lambda);
                // A parameter list ends at ')' or, for lambda/def annotations, ':' or '->'.
                // Anything else means this shape stopped early and another may still fit.
                if (isOp(")") || isOp(":") || isOp("->")) {
                    return parameters;
                }
            } catch (Fail fail) {
                // try the next shape
            }
        }
        reset(start);
        diagnoseParameters(lambda);
        throw Fail.INSTANCE;
    }

    /**
     * {@code invalid_parameters}, {@code invalid_star_etc} and {@code invalid_kwds}: the five
     * shapes above refuse the input, and this scan names the first rule the reference would report.
     */
    private void diagnoseParameters(boolean lambda) {
        int start = mark();
        boolean sawDefault = false;
        boolean sawSlash = false;
        boolean sawStar = false;
        boolean sawKwarg = false;
        boolean slashJustSeen = false;
        try {
            if (isOp("/")) {
                throw error("SyntaxError", "at least one argument must precede /", tok());
            }
            for (;;) {
                if (isOp(")") || isOp(":") || isOp("->") || type() == Tokens.ENDMARKER) {
                    break;
                }
                if (isOp(",")) {
                    advance();
                    slashJustSeen = false;
                    continue;
                }
                // Once `**name` has been read nothing may follow it: the reference's grammar moves
                // straight to the closing delimiter.
                if (sawKwarg && (isOp("/") || isOp("*") || isOp("**")
                        || type() == Tokens.NAME)) {
                    throw error("SyntaxError", "arguments cannot follow var-keyword argument",
                            tok());
                }
                if (isOp("/")) {
                    if (sawStar) {
                        throw error("SyntaxError", "/ must be ahead of *", tok());
                    }
                    if (sawSlash) {
                        throw error("SyntaxError", "/ may appear only once", tok());
                    }
                    sawSlash = true;
                    slashJustSeen = true;
                    advance();
                    continue;
                }
                if (isOp("*") || isOp("**")) {
                    boolean keyword = isOp("**");
                    int starToken = mark();
                    if (!keyword && slashJustSeen) {
                        throw error("SyntaxError", "expected comma between / and *", tok());
                    }
                    if (!keyword && sawStar) {
                        throw error("SyntaxError", "* argument may appear only once", tok());
                    }
                    advance();
                    sawStar = true;
                    if (!keyword) {
                        // A bare `*` separates keyword-only parameters; there has to be one after it.
                        int afterStar = mark();
                        if (isOp(",")) {
                            advance();
                        }
                        if (isOp(")") || isOp(":") || isOp("->")
                                || type() == Tokens.ENDMARKER) {
                            throw errorSpan("SyntaxError", "named arguments must follow bare *",
                                    tokenAt(starToken), tokenAt(starToken));
                        }
                        reset(afterStar);
                    }
                    int equals = topLevelEqualsAhead();
                    if (equals >= 0) {
                        throw error("SyntaxError", keyword
                                ? "var-keyword argument cannot have default value"
                                : "var-positional argument cannot have default value",
                                tokenAt(equals));
                    }
                    int saved = mark();
                    try {
                        param(lambda, ParamKind.MAYBE_DEFAULT, null);
                    } catch (Fail fail) {
                        reset(saved);
                        // Skip the malformed parameter so a later slash still gets its own rule.
                        while (!isOp(",") && !isOp(")") && !isOp(":") && !isOp("->")
                                && type() != Tokens.ENDMARKER) {
                            advance();
                        }
                    }
                    if (keyword) {
                        sawKwarg = true;
                    }
                    continue;
                }
                if (isOp("(") || isOp("[")) {
                    throw error("SyntaxError", lambda
                            ? "Lambda expression parameters cannot be parenthesized"
                            : "Function parameters cannot be parenthesized",
                            tok());
                }
                int equals = topLevelEqualsAhead();
                if (equals >= 0) {
                    int after = equals + 1;
                    if (after >= toks.length || isDelimiterAt(after)) {
                        throw error("SyntaxError", "expected default value expression",
                                tokenAt(after < toks.length ? after : equals));
                    }
                }
                int saved = mark();
                Token name = tok();
                try {
                    param(lambda, ParamKind.WITH_DEFAULT, null);
                    sawDefault = true;
                } catch (Fail withDefault) {
                    reset(saved);
                    try {
                        param(lambda, ParamKind.NO_DEFAULT, null);
                        if (sawDefault) {
                            throw errorSpan("SyntaxError",
                                    "parameter without a default follows parameter with a default",
                                    name, name);
                        }
                    } catch (Fail withoutDefault) {
                        break;
                    }
                }
            }
        } finally {
            reset(start);
        }
    }

    /** Whether the token at {@code index} closes a parameter list or ends the line. */
    private boolean isDelimiterAt(int index) {
        if (toks[index].type() == Tokens.NEWLINE || toks[index].type() == Tokens.ENDMARKER) {
            return true;
        }
        if (toks[index].type() != Tokens.OP) {
            return false;
        }
        return switch (toks[index].string()) {
            case ",", ")", ":", "->" -> true;
            default -> false;
        };
    }

    /** The index of a top-level {@code =} before the next comma or closing delimiter, or -1. */
    private int topLevelEqualsAhead() {
        int depth = 0;
        for (int i = pos; i < toks.length; i++) {
            String text = toks[i].string();
            switch (toks[i].type()) {
                case Tokens.OP -> {
                    if (text.equals("(") || text.equals("[") || text.equals("{")) {
                        depth++;
                    } else if (text.equals(")") || text.equals("]") || text.equals("}")) {
                        if (depth == 0) {
                            return -1;
                        }
                        depth--;
                    } else if (depth == 0 && text.equals(",")) {
                        return -1;
                    } else if (depth == 0 && text.equals("=")) {
                        return i;
                    }
                }
                case Tokens.NEWLINE, Tokens.ENDMARKER, Tokens.DEDENT -> {
                    if (depth == 0) {
                        return -1;
                    }
                }
                default -> {
                }
            }
        }
        return -1;
    }

    private Ast parametersAlternative(int alternative, boolean lambda) {
        List<Ast> posonly = new ArrayList<>();
        List<Ast> posonlyDefaults = new ArrayList<>();
        List<Ast> args = new ArrayList<>();
        List<Ast> argDefaults = new ArrayList<>();
        Ast vararg = null;
        List<Ast> kwonly = new ArrayList<>();
        List<Ast> kwDefaults = new ArrayList<>();
        Ast kwarg = null;

        switch (alternative) {
            case 0 -> {
                // slash_no_default param_no_default* param_with_default* [star_etc]
                posonly.add(param(lambda, ParamKind.NO_DEFAULT, posonlyDefaults));
                while (true) {
                    int saved = mark();
                    try {
                        posonly.add(param(lambda, ParamKind.NO_DEFAULT, posonlyDefaults));
                    } catch (Fail fail) {
                        reset(saved);
                        break;
                    }
                }
                expectOp("/");
                requireFeature(8, "Positional-only parameters are");
                expectSlashFollow(lambda);
                while (true) {
                    int saved = mark();
                    try {
                        args.add(param(lambda, ParamKind.NO_DEFAULT, argDefaults));
                    } catch (Fail fail) {
                        reset(saved);
                        break;
                    }
                }
                while (true) {
                    int saved = mark();
                    try {
                        args.add(param(lambda, ParamKind.WITH_DEFAULT, argDefaults));
                    } catch (Fail fail) {
                        reset(saved);
                        break;
                    }
                }
                StarEtc star = optionalStarEtc(lambda);
                vararg = star.vararg;
                kwonly.addAll(star.kwonly);
                kwDefaults.addAll(star.kwDefaults);
                kwarg = star.kwarg;
            }
            case 1 -> {
                // slash_with_default param_with_default* [star_etc]
                while (true) {
                    int saved = mark();
                    try {
                        posonly.add(param(lambda, ParamKind.NO_DEFAULT, posonlyDefaults));
                    } catch (Fail fail) {
                        reset(saved);
                        break;
                    }
                }
                posonly.add(param(lambda, ParamKind.WITH_DEFAULT, posonlyDefaults));
                while (true) {
                    int saved = mark();
                    try {
                        posonly.add(param(lambda, ParamKind.WITH_DEFAULT, posonlyDefaults));
                    } catch (Fail fail) {
                        reset(saved);
                        break;
                    }
                }
                expectOp("/");
                requireFeature(8, "Positional-only parameters are");
                expectSlashFollow(lambda);
                while (true) {
                    int saved = mark();
                    try {
                        args.add(param(lambda, ParamKind.WITH_DEFAULT, argDefaults));
                    } catch (Fail fail) {
                        reset(saved);
                        break;
                    }
                }
                StarEtc star = optionalStarEtc(lambda);
                vararg = star.vararg;
                kwonly.addAll(star.kwonly);
                kwDefaults.addAll(star.kwDefaults);
                kwarg = star.kwarg;
            }
            case 2 -> {
                // param_no_default+ param_with_default* [star_etc]
                args.add(param(lambda, ParamKind.NO_DEFAULT, argDefaults));
                while (true) {
                    int saved = mark();
                    try {
                        args.add(param(lambda, ParamKind.NO_DEFAULT, argDefaults));
                    } catch (Fail fail) {
                        reset(saved);
                        break;
                    }
                }
                while (true) {
                    int saved = mark();
                    try {
                        args.add(param(lambda, ParamKind.WITH_DEFAULT, argDefaults));
                    } catch (Fail fail) {
                        reset(saved);
                        break;
                    }
                }
                StarEtc star = optionalStarEtc(lambda);
                vararg = star.vararg;
                kwonly.addAll(star.kwonly);
                kwDefaults.addAll(star.kwDefaults);
                kwarg = star.kwarg;
            }
            case 3 -> {
                // param_with_default+ [star_etc]
                args.add(param(lambda, ParamKind.WITH_DEFAULT, argDefaults));
                while (true) {
                    int saved = mark();
                    try {
                        args.add(param(lambda, ParamKind.WITH_DEFAULT, argDefaults));
                    } catch (Fail fail) {
                        reset(saved);
                        break;
                    }
                }
                StarEtc star = optionalStarEtc(lambda);
                vararg = star.vararg;
                kwonly.addAll(star.kwonly);
                kwDefaults.addAll(star.kwDefaults);
                kwarg = star.kwarg;
            }
            default -> {
                // star_etc
                StarEtc star = optionalStarEtc(lambda);
                vararg = star.vararg;
                kwonly.addAll(star.kwonly);
                kwDefaults.addAll(star.kwDefaults);
                kwarg = star.kwarg;
            }
        }

        List<Object> defaults = new ArrayList<>();
        defaults.addAll(posonlyDefaults);
        defaults.addAll(argDefaults);
        return Ast.node("arguments",
                "posonlyargs", new ArrayList<Object>(posonly),
                "args", new ArrayList<Object>(args),
                "vararg", vararg,
                "kwonlyargs", new ArrayList<Object>(kwonly),
                "kw_defaults", new ArrayList<Object>(kwDefaults),
                "kwarg", kwarg,
                "defaults", defaults);
    }

    private record StarEtc(Ast vararg, List<Ast> kwonly, List<Ast> kwDefaults, Ast kwarg) {
    }

    private StarEtc optionalStarEtc(boolean lambda) {
        int saved = mark();
        try {
            return starEtc(lambda);
        } catch (Fail fail) {
            reset(saved);
            return new StarEtc(null, List.of(), List.of(), null);
        }
    }

    private StarEtc starEtc(boolean lambda) {
        int start = mark();
        if (isOp("*")) {
            advance();
            if (isOp(",")) {
                advance();
                List<Ast> kwonly = new ArrayList<>();
                List<Ast> kwDefaults = new ArrayList<>();
                kwonly.add(param(lambda, ParamKind.MAYBE_DEFAULT, kwDefaults));
                while (true) {
                    int saved = mark();
                    try {
                        kwonly.add(param(lambda, ParamKind.MAYBE_DEFAULT, kwDefaults));
                    } catch (Fail fail) {
                        reset(saved);
                        break;
                    }
                }
                Ast kwarg = optionalKwds(lambda);
                return new StarEtc(null, kwonly, kwDefaults, kwarg);
            }
            Ast vararg = param(lambda, ParamKind.NO_DEFAULT, null);
            List<Ast> kwonly = new ArrayList<>();
            List<Ast> kwDefaults = new ArrayList<>();
            while (true) {
                int saved = mark();
                try {
                    kwonly.add(param(lambda, ParamKind.MAYBE_DEFAULT, kwDefaults));
                } catch (Fail fail) {
                    reset(saved);
                    break;
                }
            }
            Ast kwarg = optionalKwds(lambda);
            return new StarEtc(vararg, kwonly, kwDefaults, kwarg);
        }
        if (isOp("**")) {
            return new StarEtc(null, List.of(), List.of(), kwds(lambda));
        }
        reset(start);
        throw Fail.INSTANCE;
    }

    private Ast optionalKwds(boolean lambda) {
        if (isOp("**")) {
            return kwds(lambda);
        }
        return null;
    }

    private Ast kwds(boolean lambda) {
        expectOp("**");
        return param(lambda, ParamKind.NO_DEFAULT, null);
    }

    private enum ParamKind {
        NO_DEFAULT,
        WITH_DEFAULT,
        MAYBE_DEFAULT
    }

    /**
     * Parses {@code param} with the requested default rule and records the default value (if any)
     * into {@code defaults}.
     */
    private Ast param(boolean lambda, ParamKind kind, List<Ast> defaults) {
        int start = mark();
        String name = expectIdentifier();
        Ast annotation = null;
        if (!lambda && isOp(":")) {
            advance();
            annotation = annotationExpression();
        }
        Ast node = Ast.node("arg", "arg", name, "annotation", annotation, "type_comment", null);
        node = at(node, start);
        Ast defaultValue = null;
        if (kind != ParamKind.NO_DEFAULT && isOp("=")) {
            advance();
            defaultValue = expression();
        } else if (kind == ParamKind.WITH_DEFAULT) {
            throw Fail.INSTANCE;
        }
        if (defaults != null) {
            if (kind == ParamKind.MAYBE_DEFAULT) {
                // kw_defaults has one entry per keyword-only argument, None when absent.
                defaults.add(defaultValue);
            } else if (defaultValue != null) {
                defaults.add(defaultValue);
            }
        }
        requireParamEnd(lambda);
        return node;
    }

    /** {@code annotation}: an expression that may be a PEP 646 star annotation ({@code *Ts}). */
    private Ast annotationExpression() {
        int start = mark();
        if (isOp("*")) {
            advance();
            Ast value = bitwiseOr();
            return at(Ast.node("Starred", "value", value, "ctx", Ast.node("Load")), start);
        }
        return expression();
    }

    private void requireParamEnd(boolean lambda) {
        if (eatOp(",")) {
            return;
        }
        if (lambda) {
            if (!isOp(":")) {
                throw Fail.INSTANCE;
            }
            return;
        }
        if (!isOp(")") && !isOp(":")) {
            throw Fail.INSTANCE;
        }
    }

    private void expectSlashFollow(boolean lambda) {
        if (eatOp(",")) {
            return;
        }
        if (lambda) {
            if (!isOp(":")) {
                throw Fail.INSTANCE;
            }
            return;
        }
        if (!isOp(")")) {
            throw Fail.INSTANCE;
        }
    }

    // -------------------------------------------------------------- small helpers

    protected boolean startsExpression() {
        // `;` ends a small statement, so `x = 1, ;` is a tuple with a trailing comma and not the
        // start of another element. The grammar lets the optional final comma stand alone.
        if (isOp(")") || isOp("]") || isOp("}") || isOp(",") || isOp(":") || isOp(";")) {
            return false;
        }
        if (type() == Tokens.NEWLINE || type() == Tokens.ENDMARKER
                || type() == Tokens.DEDENT) {
            return false;
        }
        if (isName("as") || isName("if") || isName("else") || isName("for")
                || isName("in")) {
            return false;
        }
        return true;
    }

    protected void expectWord(String word) {
        if (!eatWord(word)) {
            throw Fail.INSTANCE;
        }
    }

    protected boolean eatWord(String word) {
        if (isName(word)) {
            advance();
            return true;
        }
        return false;
    }

    protected boolean isNameAt(int offset, String word) {
        String text = text(offset);
        return text.equals(word) && rawType(offset) == Tokens.NAME;
    }

    protected boolean isOpAt(int offset, String value) {
        int type = type(offset);
        return text(offset).equals(value) && type != Tokens.NAME && type != Tokens.NUMBER
                && type != Tokens.STRING;
    }

    protected String expectIdentifier() {
        if (!isIdentifier()) {
            throw Fail.INSTANCE;
        }
        return expectName();
    }
}
