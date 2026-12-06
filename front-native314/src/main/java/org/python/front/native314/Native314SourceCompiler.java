package org.python.front.native314;

import org.python.core.PyCode;
import org.python.core.SourceCompiler;
import org.python.core.SourceRefused;

/**
 * The native front end as the runtime's {@link SourceCompiler}.
 *
 * <p>It answers what {@code compile()}, {@code eval()}, {@code exec()}, {@code ast.parse} and
 * {@code _symtable.symtable} ask for: source or bytes in {@code exec}, {@code eval} or {@code single}
 * mode, as a {@link NativeCode}, a constructor-text tree, or a symbol table. No CPython process is
 * involved.
 *
 * <p>A tree handed back for compilation ({@link #compileAst}) or normalization ({@link #rebuildAst})
 * arrives as the constructor text the runtime writes; {@link TreeSource} reads it, runs the field
 * checks CPython's generated {@code obj2ast_*} functions run and then the structural checks
 * {@code _PyAST_Validate} runs, in that order, with CPython 3.14's sentences.
 *
 * <p>What it does not do is recorded rather than approximated:
 *
 * <ul>
 *   <li>{@code func_type} is refused: the grammar has no entry for it.
 *   <li>{@code _feature_version} is refused: the grammar is 3.14's.
 *   <li>{@code PyCF_TYPE_COMMENTS} is ignored, as in {@link Native314AstParser}: comments are not
 *       retained, so {@code type_comment} stays {@code None}.
 *   <li>{@code optimize > 0} is ignored: {@code __debug__} is not folded and {@code assert} is kept.
 *   <li>{@code SyntaxWarning}s are collected by the code generator but have no channel here: this
 *       interface's reference implementation prints them in its own process, and the runtime does not
 *       model them at compile time.
 *   <li>The {@code except*}-exit refusal is a {@code CompileError} in the generator; it is turned
 *       into a {@code SyntaxError} with the same message, but its position is the node's byte column
 *       rather than CPython's character column.
 * </ul>
 */
public final class Native314SourceCompiler implements SourceCompiler {

    /** The one instance; the parser, symbol table builder and generator are stateless. */
    public static final Native314SourceCompiler INSTANCE = new Native314SourceCompiler();

    private Native314SourceCompiler() {}

    @Override
    public PyCode compile(String source, String fileName) {
        return compile(source, fileName, "exec", 0, -1, -1);
    }

    @Override
    public PyCode compileExpression(String source, String fileName) {
        return compile(source, fileName, "eval", 0, -1, -1);
    }

    @Override
    public PyCode compile(
            String source,
            String fileName,
            String mode,
            int flags,
            int optimize,
            int featureVersion) {
        return compile(source, fileName, mode, flags, optimize, featureVersion, false);
    }

    private PyCode compile(
            String source,
            String fileName,
            String mode,
            int flags,
            int optimize,
            int featureVersion,
            boolean fileInput) {
        checkMode(mode, fileName);
        checkFeatureVersion(featureVersion, fileName);
        Ast root;
        try {
            root = Native314AstParser.parseTree(
                    source, fileName, mode, flags, Math.max(optimize, 0), featureVersion,
                    fileInput);
        } catch (ParseError error) {
            throw Native314AstParser.refuse(error, source);
        }
        return codeOf(root, fileName, flags, optimize, source);
    }

    @Override
    public PyCode compileBytes(
            byte[] source,
            String fileName,
            String mode,
            int flags,
            int optimize,
            int featureVersion) {
        return compile(decode(source, null), fileName, mode, flags, optimize, featureVersion);
    }

    /**
     * {@code compileBytes} for a script the launcher will run, which CPython feeds through its file
     * tokenizer rather than its string one.
     */
    @Override
    public PyCode compileFileBytes(
            byte[] source,
            String fileName,
            String mode,
            int flags,
            int optimize,
            int featureVersion) {
        return compile(decode(source, fileName), fileName, mode, flags, optimize, featureVersion, true);
    }

    @Override
    public String parseAst(
            String source,
            String fileName,
            String mode,
            int flags,
            int optimize,
            int featureVersion) {
        return Native314AstParser.INSTANCE.parseAst(
                source, fileName, mode, flags, optimize, featureVersion);
    }

    @Override
    public String parseAstBytes(
            byte[] source,
            String fileName,
            String mode,
            int flags,
            int optimize,
            int featureVersion) {
        return Native314AstParser.INSTANCE.parseAstBytes(
                source, fileName, mode, flags, optimize, featureVersion);
    }

    @Override
    public PyCode compileAst(
            String tree,
            String fileName,
            String mode,
            int flags,
            int optimize,
            int featureVersion) {
        checkMode(mode, fileName);
        checkFeatureVersion(featureVersion, fileName);
        return codeOf(TreeSource.compile(tree, fileName, mode), fileName, flags, optimize, null);
    }

    @Override
    public String rebuildAst(
            String tree,
            String fileName,
            String mode,
            int flags,
            int optimize,
            int featureVersion) {
        checkMode(mode, fileName);
        checkFeatureVersion(featureVersion, fileName);
        return TreeSource.rebuild(tree, fileName, mode, flags, optimize);
    }

    @Override
    public String symtable(String source, String fileName, String mode) {
        checkMode(mode, fileName);
        Ast root;
        try {
            root = Native314AstParser.parseTree(source, fileName, mode);
        } catch (ParseError error) {
            throw Native314AstParser.refuse(error, source);
        }
        try {
            // Building the table is where the reference's second wave of syntax errors comes from
            // (`name 'x' is parameter and global`), so its refusal has to be translated like the
            // parser's.
            return Symtable.build(root, fileName).text();
        } catch (ParseError error) {
            throw Native314AstParser.refuse(error, source);
        }
    }

    @Override
    public String symtableBytes(byte[] source, String fileName, String mode) {
        return symtable(decode(source, null), fileName, mode);
    }

    /**
     * Generates code for a root and gives the runtime the exception CPython would raise.
     *
     * <p>The parser reports its own errors as {@link ParseError}; the code generator's compile-time
     * {@code SyntaxError}s are also {@code ParseError}, while its remaining {@link CompileError}s are
     * the constructs it still refuses.
     */
    private static PyCode codeOf(Ast root, String fileName, int flags, int optimize, String source) {
        try {
            return Compiler.compile(root, fileName, null, flags, Math.max(optimize, 0));
        } catch (ParseError error) {
            throw Native314AstParser.refuse(error, source);
        } catch (CompileError error) {
            // A construct the generator does not compile yet is not a syntax error the reference
            // interpreter would raise; the except*-exit refusal is.
            String type = error.getMessage().endsWith(" is not implemented until slice 5b")
                    ? "NotImplementedError" : "SyntaxError";
            throw new SourceRefused(
                    type + ": " + error.getMessage(),
                    type,
                    error.getMessage(),
                    fileName,
                    error.lineno(),
                    error.offset(),
                    programText(fileName, error.lineno()),
                    error.endLineno(),
                    error.endOffset());
        } catch (IllegalStateException error) {
            // A code-generation invariant the generator cannot satisfy is this runtime's problem, not
            // the program's: leaving it as a Java failure would abort the interpreter before Python
            // could catch anything. It arrives as `SystemError`, the class the reference reserves for
            // internal errors, with the invariant's own sentence.
            String message =
                    error.getMessage() == null ? "compiler invariant failed" : error.getMessage();
            throw new SourceRefused(
                    "SystemError: " + message,
                    "SystemError",
                    message,
                    fileName,
                    SourceRefused.ABSENT,
                    SourceRefused.ABSENT,
                    null,
                    SourceRefused.ABSENT,
                    SourceRefused.ABSENT);
        }
    }

    /**
     * {@code PyErr_ProgramTextObject}: the source line a compile-time {@code SyntaxError} points at,
     * read back from {@code filename} — which is why a real file shows the line and a pseudo name
     * such as {@code <string>} leaves {@code text} as {@code None}.
     */
    private static String programText(String fileName, int lineno) {
        return Native314AstParser.programText(fileName, lineno);
    }

    private static String decode(byte[] source, String fileName) {
        try {
            SourceEncoding.Detection detection = SourceEncoding.detect(source);
            return SourceEncoding.decode(detection, fileName);
        } catch (TokenizerException error) {
            throw Native314AstParser.refuse(ParseError.fromTokenizer(error, null, fileName));
        }
    }

    private static void checkMode(String mode, String fileName) {
        if (!"exec".equals(mode) && !"eval".equals(mode) && !"single".equals(mode)
                && !"func_type".equals(mode)) {
            throw new SourceRefused(
                    "ValueError: compile() mode must be 'exec', 'eval', 'single' or 'func_type'",
                    "ValueError",
                    "compile() mode must be 'exec', 'eval', 'single' or 'func_type'",
                    fileName,
                    SourceRefused.ABSENT,
                    SourceRefused.ABSENT,
                    null,
                    SourceRefused.ABSENT,
                    SourceRefused.ABSENT);
        }
    }

    private static void checkFeatureVersion(int featureVersion, String fileName) {
        if (featureVersion != -1) {
            throw new SourceRefused(
                    "ValueError: _feature_version is not supported by the native compiler yet",
                    "ValueError",
                    "_feature_version is not supported by the native compiler yet",
                    fileName,
                    SourceRefused.ABSENT,
                    SourceRefused.ABSENT,
                    null,
                    SourceRefused.ABSENT,
                    SourceRefused.ABSENT);
        }
    }
}
