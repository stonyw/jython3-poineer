package org.python.front.native314;

import java.util.ArrayList;
import java.util.List;

/**
 * Statement-level grammar: modules, compound statements, simple statements and the public entry
 * point that turns source text into an {@link Ast} shaped like CPython 3.14's {@code ast.parse}.
 *
 * <p>The expression grammar lives in {@link ParserExpr}; this class mirrors the statement rules of
 * {@code Grammar/python.gram} and the context/position logic of {@code Parser/action_helpers.c}.
 */
public final class Parser extends ParserExpr {

    /** The name a refusal reports when the caller has none, as {@code ast.parse}'s default. */
    static final String DEFAULT_FILENAME = "<unknown>";

    private final String filename;

    private Parser(String source, List<Token> tokens, String filename) {
        super(source, tokens);
        this.filename = filename;
    }

    /** Parses a module; throws {@link ParseError} for anything CPython rejects. */
    public static Ast parse(String source) {
        return parse(source, DEFAULT_FILENAME);
    }

    /** Parses a module, reporting refusals against {@code filename}. */
    public static Ast parse(String source, String filename) {
        Parser parser = parserFor(source, filename);
        try {
            return parser.module();
        } catch (Fail fail) {
            throw parser.syntaxError();
        }
    }

    /** Parses one expression, the way {@code ast.parse(..., mode="eval")} does. */
    public static Ast parseExpression(String source, String filename) {
        Parser parser = parserFor(source, filename);
        try {
            Ast body = parser.expressions();
            parser.expectEndOfInput();
            return Ast.node("Expression", "body", body);
        } catch (Fail fail) {
            throw parser.syntaxError();
        }
    }

    /**
     * Parses one interactive statement, the way {@code ast.parse(..., mode="single")} does.
     *
     * <p>The grammar allows a compound statement or one line of simple statements; the reference
     * parser then refuses any remaining input with the message below rather than with a plain syntax
     * error, and this keeps that distinction.
     */
    public static Ast parseInteractive(String source, String filename) {
        Parser parser = parserFor(source, filename);
        try {
            List<Object> body = parser.interactive();
            return Ast.node("Interactive", "body", body);
        } catch (SingleStatementFail fail) {
            throw new ParseError(
                    "SyntaxError",
                    "multiple statements found while compiling a single statement",
                    1,
                    1,
                    1,
                    1,
                    ParseError.lineText(source, 1),
                    filename);
        } catch (Fail fail) {
            throw parser.syntaxError();
        }
    }

    private static final class SingleStatementFail extends RuntimeException {
        SingleStatementFail() {
            super(null, null, false, false);
        }
    }

    private List<Object> interactive() {
        if (type() == Tokens.ENDMARKER) {
            throw Fail.INSTANCE;
        }
        List<Object> body = statement();
        while (type() == Tokens.NEWLINE) {
            advance();
        }
        if (type() != Tokens.ENDMARKER) {
            throw new SingleStatementFail();
        }
        return body;
    }

    private static Parser parserFor(String source, String filename) {
        List<Token> tokens;
        try {
            tokens = Tokenizer.tokenize(source);
        } catch (TokenizerException e) {
            throw ParseError.fromTokenizer(e, source, filename);
        }
        return new Parser(source, tokens, filename);
    }

    /** {@code NEWLINE* ENDMARKER}: the tail shared by every parse mode. */
    private void expectEndOfInput() {
        while (type() == Tokens.NEWLINE) {
            advance();
        }
        if (type() != Tokens.ENDMARKER) {
            throw Fail.INSTANCE;
        }
    }

    // ------------------------------------------------------------- module

    private Ast module() {
        List<Object> body = new ArrayList<>();
        while (true) {
            int type = type();
            if (type == Tokens.ENDMARKER) {
                break;
            }
            if (type == Tokens.INDENT || type == Tokens.DEDENT) {
                throw Fail.INSTANCE;
            }
            if (type == Tokens.NEWLINE) {
                advance();
                continue;
            }
            body.addAll(statement());
        }
        return Ast.node("Module", "body", body, "type_ignores", List.of());
    }

    private List<Object> statement() {
        if (isOp("@") || isName("def") || isName("class") || isName("async") || isName("if")
                || isName("while") || isName("for") || isName("try") || isName("with")) {
            return List.of(compound());
        }
        if (isName("match")) {
            int saved = mark();
            try {
                return List.of(matchStmt());
            } catch (Fail fail) {
                reset(saved);
            }
        }
        return simpleStmts();
    }

    private Ast compound() {
        if (isOp("@")) {
            return decorated();
        }
        if (isName("async")) {
            int start = mark();
            advance();
            if (isName("def")) {
                return functionDef(true, List.of(), start);
            }
            if (isName("for")) {
                return forStmt(true, start);
            }
            if (isName("with")) {
                return withStmt(true, start);
            }
            throw Fail.INSTANCE;
        }
        int start = mark();
        if (isName("def")) {
            return functionDef(false, List.of(), start);
        }
        if (isName("class")) {
            return classDef(List.of(), start);
        }
        if (isName("if")) {
            return ifStmt();
        }
        if (isName("while")) {
            return whileStmt();
        }
        if (isName("for")) {
            return forStmt(false, start);
        }
        if (isName("try")) {
            return tryStmt();
        }
        if (isName("with")) {
            return withStmt(false, start);
        }
        throw Fail.INSTANCE;
    }

    private Ast decorated() {
        List<Object> decorators = new ArrayList<>();
        while (isOp("@")) {
            advance();
            decorators.add(namedExpression());
            expectNewline();
        }
        if (isName("async")) {
            int start = mark();
            advance();
            if (!isName("def")) {
                throw Fail.INSTANCE;
            }
            return functionDef(true, decorators, start);
        }
        int start = mark();
        if (isName("def")) {
            return functionDef(false, decorators, start);
        }
        if (isName("class")) {
            return classDef(decorators, start);
        }
        throw Fail.INSTANCE;
    }

    // ------------------------------------------------------------- blocks

    private List<Object> block() {
        if (type() == Tokens.NEWLINE) {
            advance();
            expectType(Tokens.INDENT);
            List<Object> body = new ArrayList<>();
            while (type() != Tokens.DEDENT) {
                int type = type();
                if (type == Tokens.ENDMARKER || type == Tokens.INDENT) {
                    throw Fail.INSTANCE;
                }
                if (type == Tokens.NEWLINE) {
                    advance();
                    continue;
                }
                body.addAll(statement());
            }
            expectType(Tokens.DEDENT);
            return body;
        }
        return simpleStmts();
    }

    private void expectNewline() {
        if (type() != Tokens.NEWLINE) {
            throw Fail.INSTANCE;
        }
        advance();
    }

    // ------------------------------------------------------ compound stmts

    private Ast ifStmt() {
        return ifStmt("if");
    }

    private Ast ifStmt(String word) {
        int start = mark();
        expectWord(word);
        Ast test = namedExpression();
        expectOp(":");
        List<Object> body = block();
        List<Object> orelse = new ArrayList<>();
        if (isName("elif")) {
            orelse.add(ifStmt("elif"));
        } else if (isName("else")) {
            advance();
            expectOp(":");
            orelse.addAll(block());
        }
        return at(Ast.node("If", "test", test, "body", body, "orelse", orelse), start);
    }

    private Ast whileStmt() {
        int start = mark();
        expectWord("while");
        Ast test = namedExpression();
        expectOp(":");
        List<Object> body = block();
        List<Object> orelse = new ArrayList<>();
        if (isName("else")) {
            advance();
            expectOp(":");
            orelse.addAll(block());
        }
        return at(Ast.node("While", "test", test, "body", body, "orelse", orelse), start);
    }

    private Ast forStmt(boolean async, int start) {
        expectWord("for");
        Ast target = starTargets();
        expectWord("in");
        Ast iter = starExpressions();
        expectOp(":");
        List<Object> body = block();
        List<Object> orelse = new ArrayList<>();
        if (isName("else")) {
            advance();
            expectOp(":");
            orelse.addAll(block());
        }
        return at(Ast.node(async ? "AsyncFor" : "For", "target", target, "iter", iter,
                "body", body, "orelse", orelse, "type_comment", null), start);
    }

    private Ast withStmt(boolean async, int start) {
        expectWord("with");
        List<Object> items = new ArrayList<>();
        boolean parenthesized = false;
        if (isOp("(")) {
            advance();
            parenthesized = true;
        }
        while (true) {
            int itemStart = mark();
            Ast context = expression();
            Ast optional = null;
            if (isName("as")) {
                advance();
                optional = starTarget();
            }
            items.add(at(Ast.node("withitem", "context_expr", context,
                    "optional_vars", optional), itemStart));
            if (!eatOp(",")) {
                break;
            }
            if (parenthesized && isOp(")")) {
                break;
            }
        }
        if (parenthesized) {
            expectOp(")");
        }
        expectOp(":");
        List<Object> body = block();
        return at(Ast.node(async ? "AsyncWith" : "With", "items", items, "body", body,
                "type_comment", null), start);
    }

    private Ast tryStmt() {
        int start = mark();
        expectWord("try");
        expectOp(":");
        List<Object> body = block();
        List<Object> handlers = new ArrayList<>();
        boolean star = false;
        if (isName("except")) {
            int saved = mark();
            advance();
            star = isOp("*");
            reset(saved);
            while (isName("except")) {
                handlers.add(exceptBlock(star));
            }
        }
        List<Object> orelse = new ArrayList<>();
        if (!star && isName("else")) {
            advance();
            expectOp(":");
            orelse.addAll(block());
        }
        List<Object> finalbody = new ArrayList<>();
        if (isName("finally")) {
            advance();
            expectOp(":");
            finalbody.addAll(block());
        }
        if (handlers.isEmpty() && finalbody.isEmpty()) {
            throw Fail.INSTANCE;
        }
        return at(Ast.node(star ? "TryStar" : "Try", "body", body, "handlers", handlers,
                "orelse", orelse, "finalbody", finalbody), start);
    }

    private Ast exceptBlock(boolean star) {
        int start = mark();
        expectWord("except");
        if (star) {
            expectOp("*");
        }
        Ast type = null;
        String name = null;
        if (!isOp(":")) {
            type = expression();
            if (isName("as")) {
                advance();
                name = expectName();
            }
        }
        expectOp(":");
        List<Object> body = block();
        return at(Ast.node("ExceptHandler", "type", type, "name", name, "body", body), start);
    }

    private Ast functionDef(boolean async, List<Object> decorators, int start) {
        expectWord("def");
        String name = expectIdentifier();
        List<Object> typeParams = isOp("[") ? typeParams() : List.of();
        Ast args = emptyArguments();
        if (isOp("(")) {
            advance();
            args = parameters(false);
            expectOp(")");
        }
        Ast returns = null;
        if (isOp("->")) {
            advance();
            returns = expression();
        }
        expectOp(":");
        List<Object> body = block();
        return at(Ast.node(async ? "AsyncFunctionDef" : "FunctionDef",
                "name", name,
                "args", args,
                "body", body,
                "decorator_list", decorators,
                "returns", returns,
                "type_comment", null,
                "type_params", typeParams), start);
    }

    private Ast classDef(List<Object> decorators, int start) {
        expectWord("class");
        String name = expectIdentifier();
        List<Object> typeParams = isOp("[") ? typeParams() : List.of();
        List<Object> bases = new ArrayList<>();
        List<Object> keywords = new ArrayList<>();
        if (isOp("(")) {
            advance();
            if (!isOp(")")) {
                callArguments(bases, keywords);
            }
            expectOp(")");
        }
        expectOp(":");
        List<Object> body = block();
        return at(Ast.node("ClassDef",
                "name", name,
                "bases", bases,
                "keywords", keywords,
                "body", body,
                "decorator_list", decorators,
                "type_params", typeParams), start);
    }

    private Ast matchStmt() {
        int start = mark();
        expectWord("match");
        Ast subject = subjectExpr();
        expectOp(":");
        expectNewline();
        expectType(Tokens.INDENT);
        List<Object> cases = new ArrayList<>();
        while (type() != Tokens.DEDENT) {
            if (atEnd()) {
                throw Fail.INSTANCE;
            }
            cases.add(caseBlock());
        }
        expectType(Tokens.DEDENT);
        if (cases.isEmpty()) {
            throw Fail.INSTANCE;
        }
        return at(Ast.node("Match", "subject", subject, "cases", cases), start);
    }

    private Ast subjectExpr() {
        int start = mark();
        Ast first = starNamedExpression();
        if (!isOp(",")) {
            reset(start);
            return namedExpression();
        }
        List<Object> elts = new ArrayList<>();
        elts.add(first);
        while (eatOp(",")) {
            if (isOp(":") || type() == Tokens.NEWLINE) {
                break;
            }
            elts.add(starNamedExpression());
        }
        return at(Ast.node("Tuple", "elts", elts, "ctx", Ast.node("Load")), start);
    }

    private Ast caseBlock() {
        expectWord("case");
        Ast pattern = patterns();
        Ast guard = null;
        if (isName("if")) {
            advance();
            guard = namedExpression();
        }
        expectOp(":");
        List<Object> body = block();
        return Ast.node("match_case", "pattern", pattern, "guard", guard, "body", body);
    }

    // -------------------------------------------------------- simple stmts

    private List<Object> simpleStmts() {
        List<Object> out = new ArrayList<>();
        out.add(simpleStmt());
        if (isOp(";")) {
            while (eatOp(";")) {
                if (type() == Tokens.NEWLINE) {
                    break;
                }
                out.add(simpleStmt());
            }
        }
        expectNewline();
        return out;
    }

    private Ast simpleStmt() {
        int saved = mark();
        try {
            return assignmentStmt();
        } catch (Fail fail) {
            reset(saved);
        }
        if (isName("type") && rawType(1) == Tokens.NAME) {
            saved = mark();
            try {
                return typeAlias();
            } catch (Fail fail) {
                reset(saved);
            }
        }
        if (isName("return")) {
            return returnStmt();
        }
        if (isName("raise")) {
            return raiseStmt();
        }
        if (isName("import")) {
            return importStmt();
        }
        if (isName("from")) {
            return importFromStmt();
        }
        if (isName("global")) {
            return nameListStmt("Global");
        }
        if (isName("nonlocal")) {
            return nameListStmt("Nonlocal");
        }
        if (isName("del")) {
            return delStmt();
        }
        if (isName("assert")) {
            return assertStmt();
        }
        if (isName("pass")) {
            advance();
            return at(Ast.node("Pass"), saved);
        }
        if (isName("break")) {
            advance();
            return at(Ast.node("Break"), saved);
        }
        if (isName("continue")) {
            advance();
            return at(Ast.node("Continue"), saved);
        }
        if (isName("yield")) {
            return at(Ast.node("Expr", "value", yieldExpr()), saved);
        }
        return at(Ast.node("Expr", "value", starExpressions()), saved);
    }

    private Ast assignmentStmt() {
        int start = mark();
        int saved = mark();
        try {
            return annAssign();
        } catch (Fail fail) {
            reset(saved);
        }
        saved = mark();
        try {
            Ast target = singleTarget();
            Ast op = augAssignOperator();
            Ast value = annotatedRhs();
            return at(Ast.node("AugAssign", "target", target, "op", op, "value", value), start);
        } catch (Fail fail) {
            reset(saved);
        }
        saved = mark();
        List<Object> targets = new ArrayList<>();
        while (true) {
            int iteration = mark();
            try {
                Ast target = starTargets();
                if (!eatOp("=")) {
                    throw Fail.INSTANCE;
                }
                targets.add(target);
            } catch (Fail fail) {
                reset(iteration);
                break;
            }
        }
        if (targets.isEmpty()) {
            reset(saved);
            throw Fail.INSTANCE;
        }
        Ast value = annotatedRhs();
        return at(Ast.node("Assign", "targets", targets, "value", value,
                "type_comment", null), start);
    }

    private Ast annAssign() {
        int start = mark();
        if (isIdentifier()) {
            int beforeName = mark();
            String name = expectName();
            if (isOp(":")) {
                Ast target = nameNode(name, pos - 1, "Store");
                advance();
                Ast annotation = expression();
                Ast value = null;
                if (isOp("=")) {
                    advance();
                    value = annotatedRhs();
                }
                return at(Ast.node("AnnAssign", "target", target, "annotation", annotation,
                        "value", value, "simple", 1), start);
            }
            // `obj.attr: int` and `seq[i]: int` are annotated too, but first the leading name has
            // to be given back to the general target parser.
            reset(beforeName);
        }
        Ast target;
        if (isOp("(")) {
            advance();
            target = singleTarget();
            expectOp(")");
        } else {
            target = singleTarget();
            if (target.kind().equals("Name")) {
                throw Fail.INSTANCE;
            }
        }
        expectOp(":");
        Ast annotation = expression();
        Ast value = null;
        if (isOp("=")) {
            advance();
            value = annotatedRhs();
        }
        return at(Ast.node("AnnAssign", "target", target, "annotation", annotation,
                "value", value, "simple", 0), start);
    }

    private Ast augAssignOperator() {
        String text = text();
        String kind = switch (text) {
            case "+=" -> "Add";
            case "-=" -> "Sub";
            case "*=" -> "Mult";
            case "@=" -> "MatMult";
            case "/=" -> "Div";
            case "%=" -> "Mod";
            case "&=" -> "BitAnd";
            case "|=" -> "BitOr";
            case "^=" -> "BitXor";
            case "<<=" -> "LShift";
            case ">>=" -> "RShift";
            case "**=" -> "Pow";
            case "//=" -> "FloorDiv";
            default -> null;
        };
        if (kind == null || type() == Tokens.NAME) {
            throw Fail.INSTANCE;
        }
        advance();
        return Ast.node(kind);
    }

    private Ast typeAlias() {
        int start = mark();
        expectWord("type");
        String name = expectName();
        Ast target = nameNode(name, pos - 1, "Store");
        List<Object> tparams = isOp("[") ? typeParams() : List.of();
        expectOp("=");
        Ast value = expression();
        return at(Ast.node("TypeAlias", "name", target, "type_params", tparams,
                "value", value), start);
    }

    private Ast returnStmt() {
        int start = mark();
        expectWord("return");
        Ast value = (Ast) optional(this::starExpressions);
        return at(Ast.node("Return", "value", value), start);
    }

    private Ast raiseStmt() {
        int start = mark();
        expectWord("raise");
        Ast exc = (Ast) optional(this::expression);
        Ast cause = null;
        if (exc != null && isName("from")) {
            advance();
            cause = expression();
        }
        return at(Ast.node("Raise", "exc", exc, "cause", cause), start);
    }

    private Ast importStmt() {
        int start = mark();
        expectWord("import");
        List<Object> names = new ArrayList<>();
        names.add(alias());
        while (eatOp(",")) {
            names.add(alias());
        }
        return at(Ast.node("Import", "names", names), start);
    }

    private Ast alias() {
        int start = mark();
        String name = dottedName();
        String asname = null;
        if (isName("as")) {
            advance();
            asname = expectName();
        }
        return at(Ast.node("alias", "name", name, "asname", asname), start);
    }

    private String dottedName() {
        StringBuilder sb = new StringBuilder(expectName());
        while (isOp(".")) {
            advance();
            sb.append('.').append(expectName());
        }
        return sb.toString();
    }

    private Ast importFromStmt() {
        int start = mark();
        expectWord("from");
        int level = 0;
        while (true) {
            if (isOp(".")) {
                advance();
                level++;
            } else if (isOp("...")) {
                advance();
                level += 3;
            } else {
                break;
            }
        }
        String module = null;
        if (!isName("import")) {
            module = dottedName();
        }
        expectWord("import");
        List<Object> names;
        if (isOp("*")) {
            int star = mark();
            advance();
            names = List.of(at(Ast.node("alias", "name", "*", "asname", null), star));
        } else if (isOp("(")) {
            advance();
            names = importAsNames();
            expectOp(")");
        } else {
            names = importAsNames();
        }
        return at(Ast.node("ImportFrom", "module", module, "names", names,
                "level", level), start);
    }

    private List<Object> importAsNames() {
        List<Object> names = new ArrayList<>();
        names.add(alias());
        while (isOp(",")) {
            int saved = mark();
            advance();
            if (isOp(")") || type() == Tokens.NEWLINE) {
                break;
            }
            reset(saved);
            advance();
            names.add(alias());
        }
        return names;
    }

    private Ast nameListStmt(String kind) {
        int start = mark();
        advance();
        List<Object> names = new ArrayList<>();
        names.add(expectName());
        while (eatOp(",")) {
            names.add(expectName());
        }
        return at(Ast.node(kind, "names", names), start);
    }

    private Ast delStmt() {
        int start = mark();
        expectWord("del");
        List<Object> targets = delTargets();
        return at(Ast.node("Delete", "targets", targets), start);
    }

    private Ast assertStmt() {
        int start = mark();
        expectWord("assert");
        Ast test = expression();
        Ast msg = null;
        if (eatOp(",")) {
            msg = expression();
        }
        return at(Ast.node("Assert", "test", test, "msg", msg), start);
    }

    // -------------------------------------------------------------- helpers

    private Ast nameNode(String name, int token, String ctx) {
        return Ast.node("Name", "id", name, "ctx", Ast.node(ctx))
                .at(startRow(token), startCol(token), endRow(token), endCol(token));
    }

    private ParseError syntaxError() {
        int index = Math.min(furthest, toks.length - 1);
        Token token = toks[index];
        int type = token.type();
        if (type == Tokens.INDENT) {
            return new ParseError("IndentationError", "unexpected indent", token.startRow(),
                    token.endCol(), token.endRow(), -1,
                    ParseError.lineText(source, token.startRow()), filename);
        }
        if (type == Tokens.DEDENT) {
            return new ParseError("IndentationError", "unexpected unindent", token.startRow(),
                    0, token.endRow(), -1,
                    ParseError.lineText(source, token.startRow()), filename);
        }
        return new ParseError("SyntaxError", "invalid syntax", token.startRow(),
                token.startCol() + 1, token.endRow(), token.endCol() + 1,
                ParseError.lineText(source, token.startRow()), filename);
    }
}
