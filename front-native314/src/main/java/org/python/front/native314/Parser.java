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

    private Parser(String source, List<Token> tokens, String filename, int featureVersion) {
        super(source, tokens);
        this.filename = filename;
        this.featureVersion = featureVersion;
    }

    /** Parses a module; throws {@link ParseError} for anything CPython rejects. */
    public static Ast parse(String source) {
        return parse(source, DEFAULT_FILENAME);
    }

    /** Parses a module, reporting refusals against {@code filename}. */
    public static Ast parse(String source, String filename) {
        return parse(source, filename, -1);
    }

    /** Parses a module against the requested minor version ({@code -1} means this interpreter). */
    public static Ast parse(String source, String filename, int featureVersion) {
        return parse(source, filename, featureVersion, false);
    }

    /** Parses a module, letting a {@code CO_FUTURE_BARRY_AS_BDFL} compile flag switch {@code <>} on. */
    public static Ast parse(
            String source, String filename, int featureVersion, boolean barryAsFlufl) {
        return parse(source, filename, featureVersion, barryAsFlufl, false);
    }

    /**
     * The same, for source the launcher read from a script file.
     *
     * <p>{@code fileInput} selects the reference's file tokenizer, whose only visible difference is
     * where a continuation that ends the input reports its column.
     */
    public static Ast parse(
            String source,
            String filename,
            int featureVersion,
            boolean barryAsFlufl,
            boolean fileInput) {
        Loaded loaded = load(source, filename, featureVersion, true, fileInput);
        loaded.throwLexicalFailure();
        Parser parser = loaded.parser();
        parser.barryAsFlufl |= barryAsFlufl;
        try {
            return parser.module();
        } catch (Fail fail) {
            throw loaded.choose(parser.syntaxError());
        } catch (ParseError error) {
            throw loaded.choose(error);
        }
    }

    /** Parses one expression, the way {@code ast.parse(..., mode="eval")} does. */
    public static Ast parseExpression(String source, String filename) {
        return parseExpression(source, filename, -1);
    }

    public static Ast parseExpression(String source, String filename, int featureVersion) {
        return parseExpression(source, filename, featureVersion, false);
    }

    public static Ast parseExpression(
            String source, String filename, int featureVersion, boolean barryAsFlufl) {
        Loaded loaded = load(source, filename, featureVersion, false, false);
        loaded.throwLexicalFailure();
        Parser parser = loaded.parser();
        parser.barryAsFlufl |= barryAsFlufl;
        try {
            Ast body = parser.expressions();
            parser.expectEndOfInput();
            return Ast.node("Expression", "body", body);
        } catch (Fail fail) {
            throw parser.evalReport(loaded.choose(parser.syntaxError()));
        } catch (ParseError error) {
            throw parser.evalReport(loaded.choose(error));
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
        return parseInteractive(source, filename, -1);
    }

    public static Ast parseInteractive(String source, String filename, int featureVersion) {
        return parseInteractive(source, filename, featureVersion, false);
    }

    public static Ast parseInteractive(
            String source, String filename, int featureVersion, boolean barryAsFlufl) {
        Loaded loaded = load(source, filename, featureVersion, true, false);
        loaded.throwLexicalFailure();
        Parser parser = loaded.parser();
        parser.barryAsFlufl |= barryAsFlufl;
        try {
            List<Object> body = parser.interactive();
            return Ast.node("Interactive", "body", body);
        } catch (Fail fail) {
            throw parser.evalReport(loaded.choose(parser.syntaxError()));
        } catch (ParseError error) {
            throw parser.evalReport(loaded.choose(error));
        }
    }

    /**
     * Parses a type comment signature, the way {@code ast.parse(..., mode="func_type")} does.
     *
     * <p>The grammar is {@code '(' [expression (',' expression)*] ')' '->' expression NEWLINE*
     * ENDMARKER}, with one restriction the production does not spell out: a {@code *} or
     * {@code **} marker makes every following argument starred as well, so {@code (*int, str)} is
     * refused while {@code (int, *str)} is accepted. The markers only group the argument; the node
     * holds the bare expressions.
     */
    public static Ast parseFuncType(String source, String filename) {
        return parseFuncType(source, filename, -1);
    }

    public static Ast parseFuncType(String source, String filename, int featureVersion) {
        Loaded loaded = load(source, filename, featureVersion, false, false);
        loaded.throwLexicalFailure();
        Parser parser = loaded.parser();
        try {
            List<Object> argtypes = parser.funcTypeArguments();
            parser.expectOp("->");
            Ast returns = parser.expression();
            parser.expectEndOfInput();
            return Ast.node("FunctionType", "argtypes", argtypes, "returns", returns);
        } catch (Fail fail) {
            throw parser.evalReport(loaded.choose(parser.syntaxError()));
        } catch (ParseError error) {
            throw parser.evalReport(loaded.choose(error));
        }
    }

    private List<Object> funcTypeArguments() {
        expectOp("(");
        List<Object> args = new ArrayList<>();
        if (isOp(")")) {
            advance();
            return args;
        }
        boolean starred = false;
        boolean keywords = false;
        while (true) {
            if (keywords) {
                // Nothing may follow a `**` marker.
                throw Fail.INSTANCE;
            }
            int marker = 0;
            if (isOp("**")) {
                advance();
                marker = 2;
            } else if (isOp("*")) {
                advance();
                marker = 1;
            }
            if (starred && marker == 1) {
                // A `*` marker already made the rest starred; a second one is malformed.
                throw Fail.INSTANCE;
            }
            if (marker > 0) {
                starred = true;
            }
            if (marker == 2) {
                keywords = true;
            }
            args.add(expression());
            if (!eatOp(",")) {
                break;
            }
        }
        expectOp(")");
        return args;
    }

    private List<Object> interactive() {
        if (type() == Tokens.ENDMARKER) {
            throw Fail.INSTANCE;
        }
        List<Object> body = statement();
        int terminator = pos - 1;
        if (body.size() == 1 && body.get(0) instanceof Ast node && isCompound(node.kind())
                && endsOnFabricatedNewline(terminator)) {
            // `single_compound_stmt NEWLINE`: an inline suite consumes the only NEWLINE on its line.
            // The tokenizer fabricates that NEWLINE when the input does not end in one, so it is
            // empty; a real newline (or a closing DEDENT) leaves the rule the NEWLINE it needs.
            // `def f(): pass` is refused while `def f(): pass\n` is accepted.
            throw Fail.INSTANCE;
        }
        while (type() == Tokens.NEWLINE) {
            advance();
        }
        if (type() != Tokens.ENDMARKER) {
            if (body.size() == 1 && body.get(0) instanceof Ast node && isCompound(node.kind())) {
                // The interactive grammar is `single_compound_stmt NEWLINE`, so the reference
                // parser never accepts a compound statement with something after it: the leftover
                // token is an ordinary syntax error, not the single-statement refusal.
                throw Fail.INSTANCE;
            }
            throw multipleStatements(terminator);
        }
        return body;
    }

    /** Whether the statement ended on the empty {@code NEWLINE} the tokenizer makes at end of input. */
    private boolean endsOnFabricatedNewline(int terminator) {
        if (terminator < 0) {
            return true;
        }
        Token last = toks[terminator];
        return last.type() == Tokens.NEWLINE && last.string().isEmpty();
    }

    /**
     * {@code bad_single_statement}: what is left after the accepted statement is not whitespace or
     * a comment, so the reference refuses it and points at the token that ended the statement.
     *
     * <p>Its {@code NEWLINE} token spans a trailing comment as well as the newline, which is why a
     * line like {@code x = 1  # c} highlights from the {@code #} rather than from the newline.
     */
    private ParseError multipleStatements(int terminator) {
        Token newline = toks[terminator];
        int row = newline.startRow();
        int startCol = newline.startCol();
        int endCol = newline.endCol();
        Token previous = terminator > 0 ? toks[terminator - 1] : null;
        int from = previous != null && previous.endRow() == row ? previous.endCol() : 0;
        List<String> lines = List.of(source.split("\n", -1));
        if (row >= 1 && row <= lines.size()) {
            int comment = lines.get(row - 1).indexOf('#', from);
            if (comment >= 0 && comment < startCol) {
                startCol = comment;
            }
        }
        return new ParseError(
                "SyntaxError",
                "multiple statements found while compiling a single statement",
                row,
                startCol + 1,
                row,
                endCol + 1,
                ParseError.lineText(source, row),
                filename);
    }

    private static boolean isCompound(String kind) {
        return switch (kind) {
            case "FunctionDef", "AsyncFunctionDef", "ClassDef", "If", "While", "For", "AsyncFor",
                 "Try", "TryStar", "With", "AsyncWith", "Match" -> true;
            default -> false;
        };
    }

    /**
     * The token stream plus, when the tokenizer refused, the prefix it produced.
     *
     * <p>CPython parses and only then re-tokenizes the whole source to look for lexical errors, so
     * a tokenizer refusal does not always win: see {@link #choose}.
     */
    private record Loaded(Parser parser, TokenizerException failure) {

        /**
         * Raises a lexical refusal that no parse result can outbid.
         *
         * <p>The reference parser tokenizes lazily, so a bad character, unterminated string or
         * bracket-nesting overflow aborts the parse as soon as it is reached, and the error is then
         * reported even though the parser had its own one. Reproducing that ordering up front also
         * keeps deeply nested prefixes from exhausting the Java stack. End-of-input refusals are
         * excluded: those depend on how far the parser had read, so {@link #choose} decides them.
         */
        void throwLexicalFailure() {
            if (failure == null) {
                return;
            }
            ParseError error = ParseError.fromTokenizer(failure, parser.source, parser.filename);
            // A refusal before any token cannot be outbid: the parser has no prefix to answer from,
            // and an empty stream would read as an empty module. A bad line continuation is also
            // left to `choose`, because the parser may refuse a token it reached first.
            if ((!isEndOfInputRefusal(error) && !isLineContinuationRefusal(error)
                    && !isFStringRefusal(error))
                    || parser.toks.length == 0) {
                throw error;
            }
        }

        ParseError choose(ParseError parserError) {            if (!"SyntaxError".equals(parserError.typeName())) {
                // A non-syntax refusal from the front end (the parser-stack overflow MemoryError)
                // is decided already; only the two generic syntax sources compete below.
                return parserError;
            }
            if (failure == null) {
                return parserError;
            }
            ParseError tokenizerError = ParseError.fromTokenizer(failure, parser.source,
                    parser.filename);
            if (isLineContinuationRefusal(tokenizerError)
                    && parserError.lineno() < tokenizerError.lineno()) {
                // The parser refused a token on an earlier line, as with an unexpected indent
                // followed by a bad continuation; that refusal is the one the reference reports.
                return parserError;
            }
            if (isBracketMismatch(parserError) && !isBracketMismatch(tokenizerError)) {
                // The mismatch is reached while the parser reads the closing token; the f-string
                // end-of-input refusal the tokenizer reports afterwards cannot replace it.
                return parserError;
            }
            if (isFStringExpectingBrace(tokenizerError) && isFStringDiagnostic(parserError)) {
                // The reference discards a tokenizer error found after the parse ended inside an
                // f-string, so the field diagnostic written by the parser survives.
                return parserError;
            }
            if (isFStringExpectingBrace(tokenizerError)
                    && parserError.msg().equals("invalid syntax. Perhaps you forgot a comma?")) {
                // The field's second expression is what the parser refused; the `}` the lazy
                // tokenizer missed afterwards cannot replace that comma hint.
                return parserError;
            }
            if (isTooManyNestedFStrings(tokenizerError)) {
                // This one is raised while still inside the innermost f-string, which is exactly
                // where the reference keeps the parser's own error.
                return parserError;
            }
            if (isBracketMismatch(tokenizerError) && isFStringDiagnostic(parserError)
                    && before(parserError, tokenizerError)) {
                // The parser refused the field on an earlier token; the mismatch the lazy
                // tokenizer would have reached afterwards is not reported.
                return parserError;
            }
            if (!isEndOfInputRefusal(tokenizerError)) {
                // A real lexical error (bad string, bad character, bad indentation, ...) wins
                // unconditionally, as _PyPegen_tokenize_full_source_to_check_for_errors does.
                return tokenizerError;
            }
            boolean atStreamEnd = parser.toks.length > 0
                    && parser.furthest >= parser.toks.length - 1;
            boolean generic = parserError.msg().equals("invalid syntax");
            if (generic && (atStreamEnd || parserError.lineno() > tokenizerError.lineno())) {
                // The generic refusal carries no information of its own; the reference replaces it
                // with the tokenizer's end-of-input shape, which is the unused opening bracket the
                // parser read past.
                return tokenizerError;
            }
            return parserError;
        }

        private static boolean before(ParseError first, ParseError second) {
            return first.lineno() < second.lineno()
                    || (first.lineno() == second.lineno() && first.offset() < second.offset());
        }

        private static boolean isTooManyNestedFStrings(ParseError error) {
            return error.msg().startsWith("too many nested f-strings");
        }

        private static boolean isEndOfInputRefusal(ParseError error) {
            String message = error.msg();
            return message.endsWith("was never closed")
                    || message.equals("unexpected EOF while parsing");
        }

        private static boolean isFStringRefusal(ParseError error) {
            String message = error.msg();
            return message.startsWith("f-string: ") || message.startsWith("t-string: ")
                    || message.startsWith("unterminated f-string")
                    || message.startsWith("unterminated t-string")
                    || message.startsWith("too many nested f-strings");
        }

        private static boolean isLineContinuationRefusal(ParseError error) {
            return error.msg().equals("unexpected character after line continuation character");
        }

        private static boolean isBracketMismatch(ParseError error) {
            String message = error.msg();
            return message.startsWith("closing parenthesis '")
                    || message.endsWith("-string: unmatched ')'")
                    || message.endsWith("-string: unmatched ']'")
                    || message.endsWith("-string: unmatched '}'");
        }

        private static boolean isFStringDiagnostic(ParseError error) {
            String message = error.msg();
            return message.startsWith("f-string: ") || message.startsWith("t-string: ");
        }

        private static boolean isFStringExpectingBrace(ParseError error) {
            String message = error.msg();
            return message.startsWith("f-string: expecting '}'")
                    || message.startsWith("t-string: expecting '}'");
        }
    }

    private static Loaded load(
            String source,
            String filename,
            int featureVersion,
            boolean execInput,
            boolean fileInput) {
        source = Tokenizer.translateNewlines(source);
        Tokenizer.WarningSink warnings =
                (message, line, offset, endOffset, text) -> org.python.core.PyRuntime.issueCompileWarning(
                        filename, line, "SyntaxWarning", message, text, offset, endOffset);
        try {
            return new Loaded(
                    new Parser(
                            source,
                            Tokenizer.tokenize(source, execInput, warnings, fileInput),
                            filename,
                            featureVersion),
                    null);
        } catch (TokenizerException e) {
            Parser parser = new Parser(source, e.tokens(), filename, featureVersion);
            parser.lexicalFailure = e;
            return new Loaded(parser, e);
        }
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
            } catch (ParseError error) {
                // Soft keyword: `match(case, type, _)` is a call. Only when no simple
                // statement parses either does the match-specific refusal stand.
                reset(saved);
                try {
                    return simpleStmts();
                } catch (Fail fail) {
                    throw error;
                }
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
            requireFeature(5, "Async functions and statements are");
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
            requireFeature(5, "Async functions and statements are");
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

    private List<Object> block(String after, int headerLine) {
        if (type() == Tokens.NEWLINE) {
            advance();
            expectIndentedBlock(after, headerLine);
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

    /**
     * {@code NEWLINE !INDENT} in {@code python.gram}: the header ended but no indented block
     * followed. The reference reports the token after the newline (or, at end of input, the
     * header's newline with an unset end position).
     */
    private void expectIndentedBlock(String after, int headerLine) {
        if (type() == Tokens.INDENT) {
            return;
        }
        String message = "expected an indented block after " + after + " on line " + headerLine;
        if (type() == Tokens.ENDMARKER) {
            throw errorAtEnd("IndentationError", message);
        }
        if (type() == Tokens.DEDENT) {
            throw errorWithoutEnd("IndentationError", message, toks[Math.max(0, pos - 1)]);
        }
        throw error("IndentationError", message, tok());
    }

    private void expectNewline() {
        if (type() != Tokens.NEWLINE) {
            throw Fail.INSTANCE;
        }
        advance();
    }

    /**
     * {@code ':'} in a compound header. {@code python.gram}'s invalid rules give the missing colon
     * its own message and point at the newline that ended the header.
     */
    private void expectColon() {
        if (eatOp(":")) {
            return;
        }
        if (type() == Tokens.NEWLINE) {
            Token newline = tok();
            advance();
            throw error("SyntaxError", "expected ':'", newline);
        }
        throw Fail.INSTANCE;
    }

    // ------------------------------------------------------ compound stmts

    private Ast ifStmt() {
        return ifStmt("if");
    }

    private Ast ifStmt(String word) {
        int start = mark();
        expectWord(word);
        Ast test = namedExpression();
        expectColon();
        List<Object> body = block("'" + word + "' statement", startRow(start));
        List<Object> orelse = new ArrayList<>();
        if (isName("elif")) {
            orelse.add(ifStmt("elif"));
        } else if (isName("else")) {
            int elseToken = mark();
            advance();
            expectColon();
            orelse.addAll(block("'else' statement", startRow(elseToken)));
        }
        return at(Ast.node("If", "test", test, "body", body, "orelse", orelse), start);
    }

    private Ast whileStmt() {
        int start = mark();
        expectWord("while");
        Ast test = namedExpression();
        expectColon();
        List<Object> body = block("'while' statement", startRow(start));
        List<Object> orelse = new ArrayList<>();
        if (isName("else")) {
            int elseToken = mark();
            advance();
            expectColon();
            orelse.addAll(block("'else' statement", startRow(elseToken)));
        }
        return at(Ast.node("While", "test", test, "body", body, "orelse", orelse), start);
    }

    private Ast forStmt(boolean async, int start) {
        int forToken = mark();
        expectWord("for");
        Ast target = forTargets(mark());
        expectWord("in");
        Ast iter = starExpressions();
        expectColon();
        List<Object> body = block("'for' statement", startRow(forToken));
        List<Object> orelse = new ArrayList<>();
        if (isName("else")) {
            int elseToken = mark();
            advance();
            expectColon();
            orelse.addAll(block("'else' statement", startRow(elseToken)));
        }
        return at(Ast.node(async ? "AsyncFor" : "For", "target", target, "iter", iter,
                "body", body, "orelse", orelse, "type_comment", null), start);
    }

    private Ast withStmt(boolean async, int start) {
        int withToken = mark();
        expectWord("with");
        List<Object> items = null;
        List<Object> body = null;
        if (isOp("(")) {
            // The parenthesized item list and a parenthesized context expression start with the
            // same token. The grammar tries `'with' '(' ','.with_item+ ','? ')' ':' block` first
            // and falls back to the unparenthesized form, so `with (a) as f:` reads the parentheses
            // as part of the expression.
            int saved = mark();
            try {
                items = parenthesizedWithItems();
                expectColon();
                body = block("'with' statement", startRow(withToken));
            } catch (Fail fail) {
                reset(saved);
                items = null;
                body = null;
            }
        }
        if (items == null) {
            items = withItems();
            expectColon();
            body = block("'with' statement", startRow(withToken));
        }
        return at(Ast.node(async ? "AsyncWith" : "With", "items", items, "body", body,
                "type_comment", null), start);
    }

    /** {@code '(' ','.with_item+ ','? ')'}. */
    private List<Object> parenthesizedWithItems() {
        expectOp("(");
        List<Object> items = new ArrayList<>();
        while (true) {
            items.add(withItem());
            if (!eatOp(",")) {
                break;
            }
            if (isOp(")")) {
                break;
            }
        }
        expectOp(")");
        return items;
    }

    /** {@code ','.with_item+}, the unparenthesized form. */
    private List<Object> withItems() {
        List<Object> items = new ArrayList<>();
        while (true) {
            items.add(withItem());
            if (!eatOp(",")) {
                break;
            }
        }
        return items;
    }

    /** {@code with_item: expression ['as' star_target]}. */
    private Ast withItem() {
        int itemStart = mark();
        Ast context = expression();
        Ast optional = null;
        if (isName("as")) {
            advance();
            optional = withTarget();
        }
        return at(Ast.node("withitem", "context_expr", context, "optional_vars", optional),
                itemStart);
    }

    /** {@code star_target} after `as`; `invalid_with_item` names the bad element on fallback. */
    private Ast withTarget() {
        int start = mark();
        try {
            Ast target = starTarget();
            if (type() == Tokens.NEWLINE || type() == Tokens.ENDMARKER
                    || isOp(",") || isOp(")") || isOp(":")) {
                return target;
            }
        } catch (Fail fail) {
            // Fall through to the expression scan.
        }
        reset(start);
        Ast expression = expression();
        Ast invalid = invalidTarget(expression);
        if (invalid != null) {
            throw cannotAssignError(exprName(invalid), invalid);
        }
        throw Fail.INSTANCE;
    }

    /**
     * {@code for}'s target list. When it is not followed by `in`, `invalid_for_target` re-parses
     * the clause as an expression and names the first element that cannot be stored into.
     */
    private Ast forTargets(int start) {
        try {
            Ast target = starTargets();
            if (isName("in")) {
                return target;
            }
        } catch (Fail fail) {
            // Not a target list; the expression scan below names the offending element.
        }
        if (isName("if")) {
            // `for x if y:` is a bare syntax error, not the comprehension-only `in` message.
            throw Fail.INSTANCE;
        }
        reset(start);
        Ast expression = starExpressions();
        Ast invalid = invalidForTarget(expression);
        if (invalid != null) {
            throw cannotAssignError(exprName(invalid), invalid);
        }
        throw Fail.INSTANCE;
    }

    private Ast tryStmt() {
        int start = mark();
        expectWord("try");
        expectColon();
        List<Object> body = block("'try' statement", startRow(start));
        if (!isName("except") && !isName("finally")) {
            throw expectedExceptOrFinally();
        }
        List<Object> handlers = new ArrayList<>();
        boolean star = false;
        if (isName("except")) {
            int saved = mark();
            advance();
            star = isOp("*");
            reset(saved);
            if (star) {
                requireFeature(11, "Exception groups are");
            }
            while (isName("except")) {
                int handlerStart = mark();
                int lookahead = mark();
                advance();
                boolean handlerStar = isOp("*");
                int starToken = pos;
                reset(lookahead);
                if (handlerStar != star) {
                    // A try block may not mix plain handlers with `except*` ones.
                    throw errorSpan("SyntaxError",
                            "cannot have both 'except' and 'except*' on the same 'try'",
                            tokenAt(handlerStart),
                            handlerStar ? tokenAt(starToken) : tokenAt(handlerStart));
                }
                handlers.add(exceptBlock(star));
            }
        }
        List<Object> orelse = new ArrayList<>();
        if (isName("else")) {
            int elseToken = mark();
            advance();
            expectColon();
            orelse.addAll(block("'else' statement", startRow(elseToken)));
        }
        List<Object> finalbody = new ArrayList<>();
        if (isName("finally")) {
            int finallyToken = mark();
            advance();
            expectColon();
            finalbody.addAll(block("'finally' statement", startRow(finallyToken)));
        }
        return at(Ast.node(star ? "TryStar" : "Try", "body", body, "handlers", handlers,
                "orelse", orelse, "finalbody", finalbody), start);
    }

    /**
     * {@code 'try' ':' block !('except' | 'finally')}: the reference names the missing handler and
     * points at the token that followed the body (or at the body's last newline at end of input).
     */
    private ParseError expectedExceptOrFinally() {
        String message = "expected 'except' or 'finally' block";
        if (type() == Tokens.ENDMARKER) {
            return errorAtEnd("SyntaxError", message);
        }
        if (type() == Tokens.DEDENT) {
            return errorWithoutEnd("SyntaxError", message, toks[Math.max(0, pos - 1)]);
        }
        return error("SyntaxError", message, tok());
    }

    /**
     * {@code 'except' [expression [',' expression]*] ['as' NAME] ':' block}.
     *
     * <p>The comma list is PEP 758's: 3.14 accepts {@code except A, B:} without the parentheses and
     * builds the same {@code Tuple} the parenthesized spelling builds. What it keeps is the refusal —
     * a parenthesized list may take {@code as}, one spelled with commas may not, because the name
     * would bind to the last element rather than the tuple.
     */
    private Ast exceptBlock(boolean star) {
        int start = mark();
        expectWord("except");
        if (star) {
            expectOp("*");
        }
        Ast type = null;
        String name = null;
        if (star && (isOp(":") || type() == Tokens.NEWLINE)) {
            // `except*:` has no exception to split; the reference names the missing types at the
            // colon (or the newline that ends the clause) rather than accepting an empty split.
            throw error("SyntaxError", "expected one or more exception types", tok());
        }
        if (!isOp(":")) {
            if (type() == Tokens.NEWLINE) {
                throw error("SyntaxError", "expected ':'", tok());
            }
            int typeStart = mark();
            Token typeStartToken = tok();
            Ast first = expression();
            boolean bareTuple = false;
            if (isOp(",")) {
                List<Object> elts = new ArrayList<>();
                elts.add(first);
                while (eatOp(",")) {
                    if (!startsExpression()) {
                        break;
                    }
                    elts.add(expression());
                }
                type = at(Ast.node("Tuple", "elts", elts, "ctx", Ast.node("Load")), typeStart);
                bareTuple = true;
                requireFeature(14, "except expressions without parentheses are");
            } else {
                type = first;
            }
            if (isName("as")) {
                advance();
                if (isIdentifier() && isOpAt(1, ".")) {
                    // `except E as obj.attr` names an attribute, which cannot receive the exception.
                    int nameToken = mark();
                    advance();
                    while (isOp(".")) {
                        advance();
                        if (isIdentifier()) {
                            advance();
                        }
                    }
                    throw errorSpan("SyntaxError",
                            "cannot use except statement with attribute",
                            tokenAt(nameToken), toks[pos - 1]);
                }
                name = expectName();
                if (bareTuple) {
                    throw errorSpan(
                            "SyntaxError",
                            "multiple exception types must be parenthesized when using 'as'",
                            typeStartToken,
                            toks[pos - 1]);
                }
            }
        }
        expectColon();
        List<Object> body = block(star ? "'except*' statement" : "'except' statement",
                startRow(start));
        return at(Ast.node("ExceptHandler", "type", type, "name", name, "body", body), start);
    }

    private Ast functionDef(boolean async, List<Object> decorators, int start) {
        int defToken = mark();
        expectWord("def");
        String name = expectIdentifier();
        List<Object> typeParams = isOp("[") ? typeParams() : List.of();
        if (!isOp("(")) {
            throw error("SyntaxError", "expected '('", tok());
        }
        advance();
        Ast args = parameters(false);
        expectOp(")");
        Ast returns = null;
        if (isOp("->")) {
            advance();
            returns = expression();
        }
        expectColon();
        List<Object> body = block("function definition", startRow(defToken));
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
        int classToken = mark();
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
        expectColon();
        List<Object> body = block("class definition", startRow(classToken));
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
        requireFeature(10, "Pattern matching is");
        Ast subject = subjectExpr();
        expectColon();
        expectNewline();
        expectIndentedBlock("'match' statement", startRow(start));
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
        int caseToken = mark();
        expectWord("case");
        Ast pattern = patterns();
        Ast guard = null;
        if (isName("if")) {
            advance();
            guard = namedExpression();
        }
        expectColon();
        List<Object> body = block("'case' statement", startRow(caseToken));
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
            Ast yielded = yieldExpr();
            if (isOp("=")) {
                throw locatedError("SyntaxError",
                        "assignment to yield expression not possible", yielded);
            }
            return at(Ast.node("Expr", "value", yielded), saved);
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
            // `invalid_augassign`: an expression the grammar allows on the left but that cannot be
            // stored into. The message names its shape, e.g. a generator expression.
            Ast candidate = null;
            try {
                candidate = starExpressions();
            } catch (Fail ignored) {
                // Not an expression statement at all; the alternatives below get their chance.
            }
            if (candidate != null) {
                try {
                    augAssignOperator();
                    throw locatedError("SyntaxError",
                            "'" + exprName(candidate)
                                    + "' is an illegal expression for augmented assignment",
                            candidate);
                } catch (Fail ignored) {
                    // The statement is some other assignment form; the alternatives below retry it
                    // from its start.
                    reset(saved);
                }
            } else {
                reset(saved);
            }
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
            ParseError hint = invalidAssignmentHint();
            if (hint != null) {
                throw hint;
            }
            int probe = mark();
            Ast invalid;
            try {
                invalid = starExpressions();
            } catch (Fail fail) {
                reset(saved);
                throw Fail.INSTANCE;
            }
            boolean assigned = isOp("=");
            reset(probe);
            if (assigned) {
                Ast leaf = invalidTarget(invalid);
                if (leaf != null) {
                    throw cannotAssignError(exprName(leaf), leaf);
                }
            }
            reset(saved);
            throw Fail.INSTANCE;
        }
        int valueStart = mark();
        Ast value = annotatedRhs();
        if (isOp("=")) {
            // The grammar stopped collecting targets because the part just parsed as the value is
            // not a target (`x = y = True = z = 3`, `x = y = yield = 1`). The reference reports the
            // first such target, not a bare syntax error.
            ParseError refusal = invalidChainedTarget(value,
                    toks[valueStart].string().equals("yield"));
            if (refusal != null) {
                throw refusal;
            }
        }
        return at(Ast.node("Assign", "targets", targets, "value", value,
                "type_comment", null), start);
    }

    /** The refusal for a chained-assignment element that cannot be stored into, if any. */
    private ParseError invalidChainedTarget(Ast value, boolean bareYield) {
        if (value.kind().equals("Yield") || value.kind().equals("YieldFrom")) {
            // `invalid_assignment` names a bare `yield` differently from a parenthesized one:
            // rule `yield_expr '='` says "not possible", while `(yield)` is just an invalid target.
            return locatedError("SyntaxError", bareYield
                    ? "assignment to yield expression not possible"
                    : "cannot assign to yield expression", value);
        }
        Ast leaf = invalidTarget(value);
        return leaf == null ? null : cannotAssignError(exprName(leaf), leaf);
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
        // `x, y: int`, `[x]: int` and `(x, y): int` cannot be annotated. python.gram's
        // invalid_assignment names the shape; an unparenthesized tuple points at its first element.
        int targetProbe = mark();
        Ast annotatedShape = null;
        try {
            annotatedShape = starExpressions();
        } catch (Fail fail) {
            reset(targetProbe);
        }
        if (annotatedShape != null) {
            boolean parenthesized = toks[targetProbe].string().equals("(");
            boolean annotated = isOp(":");
            reset(targetProbe);
            if (annotated) {
                if (annotatedShape.kind().equals("List")) {
                    throw annotatedTargetError("list", annotatedShape);
                }
                if (annotatedShape.kind().equals("Tuple")) {
                    if (parenthesized) {
                        throw annotatedTargetError("tuple", annotatedShape);
                    }
                    List<?> elts = (List<?>) annotatedShape.field("elts");
                    throw annotatedTargetError("tuple", (Ast) elts.get(0));
                }
                // `f(): int` and friends reach `a=expression ':' expression`; a starred
                // expression does not, and stays a plain syntax error.
                if (!isSimpleTarget(annotatedShape)
                        && !annotatedShape.kind().equals("Starred")) {
                    throw illegalTargetError(annotatedShape);
                }
            }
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
        requireFeature(12, "Type statement is");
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
        if (type() == Tokens.NEWLINE) {
            throw importNamesError(tok());
        }
        List<Object> names = new ArrayList<>();
        names.add(alias());
        while (eatOp(",")) {
            names.add(alias());
        }
        // `import a from b`: the reference recognizes the misordered statement and names the fix.
        if (isName("from")) {
            throw error("SyntaxError",
                    "Did you mean to use 'from ... import ...' instead?", tok());
        }
        return at(Ast.node("Import", "names", names), start);
    }

    /**
     * {@code 'import' NEWLINE} / {@code 'from' ... 'import' NEWLINE}: the reference reports a
     * zero-width span at the newline.
     */
    private ParseError importNamesError(Token newline) {
        return new ParseError("SyntaxError", "Expected one or more names after 'import'",
                newline.startRow(), newline.startCol() + 1,
                newline.startRow(), newline.startCol() + 1,
                ParseError.lineText(source, newline.startRow()), filename);
    }

    private Ast alias() {
        int start = mark();
        String name = dottedName();
        String asname = null;
        if (isName("as")) {
            advance();
            asname = importTarget();
        }
        return at(Ast.node("alias", "name", name, "asname", asname), start);
    }

    /**
     * The name after {@code as}, with the reference's names for the shapes it refuses.
     *
     * <p>{@code from a import (b as c.d)} is not an alias to a dotted name: the grammar wants a bare
     * name, and the reference tells the writer which node it saw instead of the generic message.
     */
    private String importTarget() {
        if (type() == Tokens.OP) {
            String op = tok().string();
            if (op.equals("(")) {
                throw error("SyntaxError", "cannot use tuple as import target", tok());
            }
            if (op.equals("[")) {
                throw error("SyntaxError", "cannot use list as import target", tok());
            }
        }
        if (type() == Tokens.NUMBER || type() == Tokens.STRING) {
            throw error("SyntaxError", "cannot use literal as import target", tok());
        }
        if (type() == Tokens.NAME) {
            Token name = tok();
            switch (name.string()) {
                case "True", "False", "None" -> throw error("SyntaxError",
                        "cannot use literal as import target", name);
                default -> {
                }
            }
            advance();
            if (isOp(".")) {
                throw error("SyntaxError", "cannot use attribute as import target", name);
            }
            if (isOp("(")) {
                throw error("SyntaxError", "cannot use function call as import target", name);
            }
            if (isOp("[")) {
                throw error("SyntaxError", "cannot use subscript as import target", name);
            }
            return name.string();
        }
        return expectName();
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
        if (type() == Tokens.NEWLINE) {
            throw importNamesError(tok());
        }
        List<Object> names;
        if (isOp("*")) {
            int star = mark();
            advance();
            names = List.of(at(Ast.node("alias", "name", "*", "asname", null), star));
        } else if (isOp("(")) {
            advance();
            names = importAsNames(true);
            expectOp(")");
        } else {
            names = importAsNames(false);
        }
        if (level == 0 && "__future__".equals(module)) {
            for (Object alias : names) {
                if ("barry_as_FLUFL".equals(((Ast) alias).field("name"))) {
                    // From here on `<>` means not-equal and `!=` is refused, as in the reference.
                    barryAsFlufl = true;
                }
            }
        }
        return at(Ast.node("ImportFrom", "module", module, "names", names,
                "level", level), start);
    }

    private List<Object> importAsNames(boolean parenthesized) {
        List<Object> names = new ArrayList<>();
        names.add(alias());
        while (isOp(",")) {
            int comma = mark();
            advance();
            if (isOp(")") || type() == Tokens.NEWLINE) {
                if (!parenthesized) {
                    // `from x import y,` outside parentheses is refused; the reference names the
                    // trailing comma rather than the line it ends.
                    throw error("SyntaxError",
                            "trailing comma not allowed without surrounding parentheses",
                            toks[comma]);
                }
                break;
            }
            reset(comma);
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

    private static boolean isSimpleTarget(Ast shape) {
        return switch (shape.kind()) {
            case "Name", "Attribute", "Subscript" -> true;
            default -> false;
        };
    }

    /** {@code _PyPegen_get_invalid_target} for a star-target list: its first non-target leaf. */
    static Ast invalidTarget(Ast expression) {
        switch (expression.kind()) {
            case "Name", "Attribute", "Subscript" -> {
                return null;
            }
            case "Starred" -> {
                return invalidTarget((Ast) expression.field("value"));
            }
            case "List", "Tuple" -> {
                if (expression.field("elts") instanceof List<?> elts) {
                    for (Object element : elts) {
                        Ast invalid = invalidTarget((Ast) element);
                        if (invalid != null) {
                            return invalid;
                        }
                    }
                }
                return null;
            }
            default -> {
                return expression;
            }
        }
    }

    /**
     * The same check for {@code for} targets: `a in b` parses as a comparison, so the left side of
     * a leading `in` is what gets inspected (any other comparison is not a target error).
     */
    static Ast invalidForTarget(Ast expression) {
        switch (expression.kind()) {
            case "Name", "Attribute", "Subscript" -> {
                return null;
            }
            case "Starred" -> {
                return invalidForTarget((Ast) expression.field("value"));
            }
            case "List", "Tuple" -> {
                if (expression.field("elts") instanceof List<?> elts) {
                    for (Object element : elts) {
                        Ast invalid = invalidForTarget((Ast) element);
                        if (invalid != null) {
                            return invalid;
                        }
                    }
                }
                return null;
            }
            case "Compare" -> {
                if (expression.field("ops") instanceof List<?> ops && !ops.isEmpty()
                        && ops.get(0) instanceof Ast op && op.kind().equals("In")) {
                    return invalidForTarget((Ast) expression.field("left"));
                }
                return null;
            }
            default -> {
                return expression;
            }
        }
    }

    /** {@code _PyPegen_get_expr_name}: the noun CPython puts in "cannot assign to ...". */
    static String exprName(Ast expression) {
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
            case "BoolOp", "BinOp", "UnaryOp":
                return "expression";
            case "GeneratorExp":
                return "generator expression";
            case "Yield", "YieldFrom":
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
            case "JoinedStr", "FormattedValue":
                return "f-string expression";
            case "TemplateStr", "Interpolation":
                return "t-string expression";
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

    /** Builds a refusal from an AST node, converting its byte columns to character columns. */
    private ParseError locatedError(String typeName, String message, Ast node) {
        return new ParseError(typeName, message,
                node.lineno(), charCol(node.lineno(), node.colOffset()) + 1,
                node.endLineno(), charCol(node.endLineno(), node.endColOffset()) + 1,
                ParseError.lineText(source, node.lineno()), filename);
    }

    private ParseError cannotAssignError(String name, Ast target) {
        return locatedError("SyntaxError", "cannot assign to " + name, target);
    }

    private ParseError cannotAssignHereError(String name, Ast target) {
        return locatedError("SyntaxError",
                "cannot assign to " + name + " here. Maybe you meant '==' instead of '='?",
                target);
    }

    private ParseError annotatedTargetError(String shape, Ast target) {
        return locatedError("SyntaxError",
                "only single target (not " + shape + ") can be annotated", target);
    }

    private ParseError illegalTargetError(Ast target) {
        return locatedError("SyntaxError", "illegal target for annotation", target);
    }

    /**
     * The {@code a=bitwise_or b='=' bitwise_or !('='|':=')} alternative of
     * {@code invalid_named_expression}, which the second pass tries on every element of the
     * left-hand side. It fires before {@code invalid_assignment}, so e.g. {@code x + y = 1}
     * reports the "maybe you meant '=='" wording while {@code [1] = 2} does not.
     */
    private ParseError invalidAssignmentHint() {
        int saved = mark();
        try {
            while (true) {
                int element = mark();
                if (isOp("*")) {
                    advance();
                    try {
                        bitwiseOr();
                    } catch (Fail fail) {
                        return null;
                    }
                } else if (startsExcludedTarget()) {
                    try {
                        starExpression();
                    } catch (Fail fail) {
                        return null;
                    }
                } else {
                    Ast first = null;
                    try {
                        first = bitwiseOr();
                    } catch (Fail fail) {
                        // A lambda or comparison: this alternative never applies to it.
                    }
                    if (first != null && isOp("=")) {
                        int equals = mark();
                        advance();
                        boolean right = false;
                        try {
                            bitwiseOr();
                            right = !isOp("=") && !isOp(":=");
                        } catch (Fail fail) {
                            right = false;
                        }
                        reset(equals);
                        if (right) {
                            return cannotAssignHereError(exprName(first), first);
                        }
                    }
                    reset(element);
                    try {
                        starExpression();
                    } catch (Fail fail) {
                        return null;
                    }
                }
                if (!isOp(",")) {
                    return null;
                }
                advance();
                if (!startsExpression()) {
                    return null;
                }
            }
        } finally {
            reset(saved);
        }
    }

    /** {@code python.gram}'s {@code !(list|tuple|genexp|'True'|'None'|'False')} lookahead. */
    private boolean startsExcludedTarget() {
        String text = text();
        if (text.equals("True") || text.equals("None") || text.equals("False")
                || text.equals("[")) {
            return true;
        }
        if (!text.equals("(")) {
            return false;
        }
        int depth = 0;
        for (int i = pos; i < toks.length; i++) {
            String token = toks[i].string();
            if (isOpener(token)) {
                depth++;
            } else if (isCloser(token)) {
                depth--;
                if (depth == 0) {
                    return false;
                }
            } else if (depth == 1 && (token.equals(",") || token.equals("for"))) {
                return true;
            }
        }
        return false;
    }

    @Override
    protected ParseError fieldDelimiterHint() {
        return commaHint();
    }

    /** The {@code b} of {@code invalid_expression}: a disjunction followed by an expression. */
    private ParseError commaHint() {
        int index = Math.min(furthest, toks.length - 1);
        int[] levels = bracketLevels();
        if (levels[index] == 0 || insideParameterList(index, levels)) {
            return null;
        }
        if (levels[toks.length - 1] > 0 && !unterminatedBracketIsFStringField()) {
            // A bracket left open to the end of the input is the real problem; the reference
            // reports that unused bracket rather than the two expressions it had read. An
            // f-string's `{` is the exception: the reference prefers the field diagnostic there.
            return null;
        }
        int saved = mark();
        try {
            for (int start = Math.min(index, toks.length - 2); start > 0; start--) {
                if (levels[start] != levels[index]
                        || !isElementBoundary(toks[start - 1].string())) {
                    continue;
                }
                Token first = toks[start];
                if (isSoftKeyword(first.string()) || isSoftKeyword(toks[start + 1].string())) {
                    continue;
                }
                if (first.type() == Tokens.NAME && toks[start + 1].type() == Tokens.STRING) {
                    continue;
                }
                reset(start);
                Ast left;
                try {
                    left = disjunction();
                } catch (Fail fail) {
                    continue;
                }
                Ast right;
                try {
                    right = expression();
                } catch (Fail fail) {
                    continue;
                }
                if (levels[mark() - 1] == 0) {
                    continue;
                }
                return new ParseError("SyntaxError",
                        "invalid syntax. Perhaps you forgot a comma?",
                        left.lineno(), charCol(left.lineno(), left.colOffset()) + 1,
                        right.endLineno(), charCol(right.endLineno(), right.endColOffset()) + 1,
                        ParseError.lineText(source, left.lineno()), filename);
            }
            return null;
        } finally {
            reset(saved);
        }
    }

    private int[] bracketLevels() {
        int[] levels = new int[toks.length];
        int depth = 0;
        for (int i = 0; i < toks.length; i++) {
            levels[i] = depth;
            String text = toks[i].string();
            if (isOpener(text)) {
                depth++;
            } else if (isCloser(text) && depth > 0) {
                depth--;
            }
        }
        return levels;
    }

    /** Whether the input ends inside an f-string replacement field rather than a plain bracket. */
    private boolean unterminatedBracketIsFStringField() {
        int depth = 0;
        for (int i = toks.length - 1; i >= 0; i--) {
            String text = toks[i].string();
            if (isCloser(text)) {
                depth++;
            } else if (isOpener(text)) {
                if (depth > 0) {
                    depth--;
                    continue;
                }
                if (!text.equals("{") || i == 0) {
                    return false;
                }
                int previous = toks[i - 1].type();
                return previous == Tokens.FSTRING_START || previous == Tokens.FSTRING_MIDDLE
                        || previous == Tokens.TSTRING_START || previous == Tokens.TSTRING_MIDDLE;
            }
        }
        return false;
    }

    /** {@code def NAME '('} starts a parameter list, where two names are not a comma hint. */
    private boolean insideParameterList(int index, int[] levels) {
        int depth = levels[index];
        for (int i = index; i >= 0; i--) {
            if (levels[i] == depth - 1 && isOpener(toks[i].string())) {
                return toks[i].string().equals("(") && i >= 2
                        && toks[i - 2].string().equals("def")
                        && toks[i - 1].type() == Tokens.NAME;
            }
        }
        return false;
    }

    private static boolean isElementBoundary(String text) {
        return text.equals("(") || text.equals("[") || text.equals("{")
                || text.equals(",") || text.equals(":");
    }

    private static boolean isSoftKeyword(String text) {
        return text.equals("match") || text.equals("case") || text.equals("type")
                || text.equals("_");
    }

    private static boolean isOpener(String text) {
        return text.equals("(") || text.equals("[") || text.equals("{");
    }

    private static boolean isCloser(String text) {
        return text.equals(")") || text.equals("]") || text.equals("}");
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
        ParseError decoded = decodeFailureAt(index);
        if (decoded != null) {
            return decoded;
        }
        ParseError mismatch = bracketMismatchHint();
        if (mismatch != null) {
            return mismatch;
        }
        ParseError hint = commaHint();
        if (hint != null) {
            return hint;
        }
        hint = legacyPrintHint(index);
        if (hint != null) {
            return hint;
        }
        hint = delTargetHint(index);
        if (hint != null) {
            return hint;
        }
        return new ParseError("SyntaxError", "invalid syntax", token.startRow(),
                token.startCol() + 1, token.endRow(), token.endCol() + 1,
                ParseError.lineText(source, token.startRow()), filename)
                .endingAt(endOfInput(index, type));
    }

    /**
     * The reference's {@code invalid_legacy_expression}: a bare {@code print} or {@code exec}
     * followed by an expression is the Python 2 spelling of that call, and the parser names the
     * call the writer meant instead of saying only {@code invalid syntax}.
     *
     * <p>The hint stands only when what follows the name parses as {@code star_expressions} — the
     * grammar's {@code a=NAME !'(' b=star_expressions} — so {@code print +} keeps the generic
     * refusal and {@code print (} keeps the unclosed bracket. Its span is the name through that
     * expression, which is why {@code print 1 2} underlines {@code print 1} rather than the whole
     * line, and why {@code print 1,} includes the comma.
     */
    private ParseError legacyPrintHint(int failed) {
        int from = failed;
        while (from > 0 && !statementBoundary(toks[from - 1])) {
            from--;
        }
        for (int i = failed; i >= from; i--) {
            Token name = toks[i];
            if (name.type() != Tokens.NAME) {
                continue;
            }
            String word = name.string();
            if (!word.equals("print") && !word.equals("exec")) {
                continue;
            }
            if (i + 1 >= toks.length || toks[i + 1].string().equals("(")) {
                continue;
            }
            int savedPos = pos;
            int savedFurthest = furthest;
            reset(i + 1);
            try {
                starExpressions();
                int last = lastNonWhite(pos - 1);
                return errorSpan("SyntaxError",
                        "Missing parentheses in call to '" + word + "'. Did you mean "
                                + word + "(...)?",
                        name, toks[last]);
            } catch (Fail notAnExpression) {
                reset(savedPos);
                furthest = savedFurthest;
            }
        }
        return null;
    }

    /**
     * The reference's {@code invalid_del_stmt}: when {@code del} cannot take what follows, the
     * refusal names the first thing that is not a delete target instead of saying only
     * {@code invalid syntax}.
     *
     * <p>Unlike assignment, a starred name is itself the complaint — {@code del *x} is
     * "cannot delete starred", not a look through to {@code x} — while a list or tuple is looked
     * through because {@code del [a, b]} is legal. The span is that offending node: {@code del x + 1}
     * underlines the binary expression, {@code del (x, 1)} only the literal.
     */
    private ParseError delTargetHint(int failed) {
        int start = -1;
        int i = failed;
        if (i > 0 && statementBoundary(toks[i])) {
            // `del 1` runs out of statement at the newline, so the refusal's token is the newline
            // itself; the `del` it belongs to is one line back, not out of reach.
            i--;
        }
        for (; i >= 0; i--) {
            Token token = toks[i];
            int type = token.type();
            if (type == Tokens.NEWLINE || type == Tokens.INDENT || type == Tokens.DEDENT
                    || type == Tokens.ENDMARKER) {
                break;
            }
            if (token.string().equals("del") && (i == 0 || startsSimpleStatement(toks[i - 1]))) {
                start = i;
                break;
            }
        }
        if (start < 0 || start >= failed) {
            // In eval mode the refusal lands on `del` itself because the expression grammar never
            // consumes the keyword; the reference then keeps the generic message.
            return null;
        }
        int savedPos = pos;
        int savedFurthest = furthest;
        reset(start + 1);
        try {
            Ast expression = starExpressions();
            Ast invalid = invalidDelTarget(expression);
            return invalid == null
                    ? null
                    : locatedError("SyntaxError", "cannot delete " + exprName(invalid), invalid);
        } catch (Fail notAnExpression) {
            return null;
        } finally {
            reset(savedPos);
            furthest = savedFurthest;
        }
    }

    /** {@code _PyPegen_get_invalid_target} as {@code del} applies it: starred is already invalid. */
    private static Ast invalidDelTarget(Ast expression) {
        switch (expression.kind()) {
            case "Name", "Attribute", "Subscript" -> {
                return null;
            }
            case "List", "Tuple" -> {
                if (expression.field("elts") instanceof List<?> elts) {
                    for (Object element : elts) {
                        Ast invalid = invalidDelTarget((Ast) element);
                        if (invalid != null) {
                            return invalid;
                        }
                    }
                }
                return null;
            }
            default -> {
                return expression;
            }
        }
    }

    /** Whether {@code token} ends one simple statement, in the token stream's terms. */
    private static boolean statementBoundary(Token token) {
        int type = token.type();
        return type == Tokens.NEWLINE || type == Tokens.INDENT || type == Tokens.DEDENT
                || type == Tokens.ENDMARKER || token.string().equals(";");
    }

    /** Whether a simple statement can start after {@code token}, as after {@code :} in a suite. */
    private static boolean startsSimpleStatement(Token token) {
        return statementBoundary(token) || token.string().equals(":");
    }

    /**
     * Whether the generic refusal ran out of tokens.
     *
     * <p>The tokenizer appends a newline to an unterminated last line, so the token the parser
     * tripped over can be {@code ENDMARKER} or that fabricated newline. CPython's refusal reads the
     * token's unresolved column, which is what makes it report zero there; the marker keeps the
     * fact so {@link #evalReport} can apply the same rule without the tokenizer giving it up.
     */
    private ParseError.EndOfInput endOfInput(int index, int type) {
        if (type == Tokens.ENDMARKER) {
            return ParseError.EndOfInput.ENDMARKER;
        }
        if (type == Tokens.NEWLINE && index == toks.length - 2 && !source.endsWith("\n")) {
            return ParseError.EndOfInput.IMPLICIT_NEWLINE;
        }
        return ParseError.EndOfInput.NONE;
    }

    /**
     * The refusal as {@code eval} and {@code single} report it.
     *
     * <p>Those modes tokenize the source exactly as written, so a refusal that ran out of tokens is
     * positioned at the cursor ({@code offset} and {@code end_offset} zero, at the newline count),
     * and the reported line is the physical line, without a newline the tokenizer would have
     * appended. Neither adjustment applies to {@code exec}, which appends the newline as the
     * reference does.
     */
    private ParseError evalReport(ParseError error) {
        int lineno = error.lineno();
        int offset = error.offset();
        int endLineno = error.endLineno();
        int endOffset = error.endOffset();
        String text = error.text();
        switch (error.endOfInput()) {
            case ENDMARKER -> {
                // ENDMARKER sits one row past the last physical line; the refusal names the line
                // it ran out on, which is the newline count.
                lineno = Math.max(0, lineno - 1);
                offset = 0;
                endLineno = lineno;
                endOffset = 0;
                text = physicalLine(lineno);
            }
            case IMPLICIT_NEWLINE -> {
                offset = 0;
                endLineno = lineno;
                endOffset = 0;
                text = physicalLine(lineno);
            }
            case NONE -> {
                if (text != null && unterminatedLastLine(lineno)) {
                    if (text.endsWith("\n")) {
                        text = text.substring(0, text.length() - 1);
                    }
                    if (endOffset == -1 && offset == lastLineLength() + 1) {
                        // No newline closes this line, so the reference's cursor is one column
                        // left of where an appended one would begin.
                        offset--;
                    }
                }
            }
            case AT_END_OF_INPUT -> {
                // A lexical refusal already names the character that opened the construct; the
                // cursor adjustments above only apply to a generic refusal.
            }
        }
        return new ParseError(error.typeName(), error.msg(), lineno, offset, endLineno, endOffset,
                text, error.filename(), error.endOfInput());
    }

    /** Physical line {@code lineno} as written, with a newline only if the source had one. */
    private String physicalLine(int lineno) {
        if (lineno <= 0) {
            return "";
        }
        String[] lines = source.split("\n", -1);
        if (lineno > lines.length) {
            return null;
        }
        boolean terminated = lineno < lines.length || source.endsWith("\n");
        return terminated ? lines[lineno - 1] + "\n" : lines[lineno - 1];
    }

    private boolean unterminatedLastLine(int lineno) {
        return !source.endsWith("\n") && lineno == source.split("\n", -1).length;
    }

    private int lastLineLength() {
        String[] lines = source.split("\n", -1);
        String last = lines[lines.length - 1];
        return last.codePointCount(0, last.length());
    }
}
