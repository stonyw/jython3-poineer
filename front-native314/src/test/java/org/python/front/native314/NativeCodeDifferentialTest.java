package org.python.front.native314;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.fail;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.python.core.CodeInstructions;
import org.python.core.Opcodes;
import org.python.core.PyBytes;
import org.python.core.PyCode;
import org.python.core.PyModule;
import org.python.core.PyObject;
import org.python.core.PyRaise;
import org.python.core.PyRuntime;
import org.python.core.PyTuple;
import org.python.core.Slots;

/**
 * Differential test of {@link Compiler} and {@link NativeCode} against CPython 3.14.
 *
 * <p>Every corpus file is compiled by the native front end and then really executed by the runtime
 * interpreter. The reference records come from {@code tools/generate_code_expected.py}, which runs
 * the same files under CPython 3.14 and writes one JSON object per line: a {@code repr} per probe,
 * or a single {@code error} record when the program raises. The test never needs that interpreter,
 * only the generated files.
 *
 * <p>A failure names the corpus file and the exact probe or error, e.g.
 * {@code code/corpus/ok/03_assign.py: probe 'r2' expected '[2, 1]' but was '[1, 2]'}, so a red test
 * points at one disagreement instead of only saying that the file differs.
 */
class NativeCodeDifferentialTest {

    private static final String CORPUS_NAME = "<corpus>";

    private static final Pattern PROBES = Pattern.compile("^#\\s*probes:\\s*(.*)$");

    /**
     * Every async form now compiles, so nothing is refused on that account any more. The slices
     * that used to be listed here (5b-3, 5b-4) are covered by the corpus instead.
     */
    private static final String[] REFUSED = {};

    @TestFactory
    Stream<DynamicTest> okCorpus() throws IOException, URISyntaxException {
        return corpusTests("ok");
    }

    @TestFactory
    Stream<DynamicTest> errCorpus() throws IOException, URISyntaxException {
        return corpusTests("err");
    }

    private Stream<DynamicTest> corpusTests(String batch) throws IOException, URISyntaxException {
        Path corpus = resourceDir("/code/corpus/" + batch);
        Path expected = resourceDir("/code/expected/" + batch);
        List<Path> sources = listPyFiles(corpus);
        if (sources.isEmpty()) {
            fail("code/corpus/%s must not be empty", batch);
        }
        return sources.stream()
                .map(source -> DynamicTest.dynamicTest(
                        batch + "/" + source.getFileName(),
                        () -> assertMatches(
                                batch, source, expected.resolve(stem(source) + ".jsonl"))));
    }

    @Test
    void refusesConstructsOutsideSlice5b2() {
        for (String source : REFUSED) {
            Ast module;
            try {
                module = Parser.parse(source, CORPUS_NAME);
            } catch (ParseError error) {
                fail("the parser rejected a construct the compiler is meant to refuse:\n"
                        + source + "\n" + error.getMessage());
                continue;
            }
            try {
                Compiler.compile(module, CORPUS_NAME);
                fail("compiled a construct that slice 5b-3a must refuse:\n" + source);
            } catch (CompileError error) {
                if (!error.getMessage().contains("slice 5b-3")
                        && !error.getMessage().contains("slice 5b-4")) {
                    fail("refusal for\n" + source
                            + "\ndid not name slice 5b-3 or 5b-4: " + error.getMessage());
                }
            }
        }
    }

    /**
     * {@code await}, {@code async for} and {@code async with} are only legal inside an async
     * function. CPython reports a {@code SyntaxError} at the parser/symtable boundary; this frontend
     * reaches the same conclusion in {@link Symtable}, which raises {@link ParseError}.
     */
    @Test
    void asyncFormsOutsideAsyncFunctionAreRejected() {
        for (String source : List.of(
                "def f():\n    await g()\n",
                "def f():\n    async with g():\n        pass\n",
                "def f():\n    async for x in g():\n        pass\n",
                "def f():\n    return [x async for x in g()]\n")) {
            assertThatThrownBy(
                            () -> Compiler.compile(Parser.parse(source, CORPUS_NAME), CORPUS_NAME))
                    .as(source)
                    .isInstanceOf(ParseError.class);
        }
    }

    /**
     * A PEP 695 class gets its base through {@code INTRINSIC_SUBSCRIPT_GENERIC}, which the runtime
     * answers with {@code typing.Generic}. The differential corpus cannot run such a class — this
     * harness has no standard library, so {@code typing} is not importable — so the form is checked
     * in the code the compiler emits instead.
     */
    @Test
    void genericClassSubscriptsGenericForItsBase() {
        NativeCode code = Compiler.compile(
                Parser.parse("class C[T]:\n    pass\n", "<t>"), "<t>");
        NativeCode genericParams = null;
        for (PyObject constant : code.constants().getArray()) {
            if (constant instanceof NativeCode nested
                    && nested.name().equals("<generic parameters of C>")) {
                genericParams = nested;
            }
        }
        assertThat(genericParams).as("the generic-parameter code object").isNotNull();

        boolean typeVar = false;
        boolean subscriptsGeneric = false;
        CodeInstructions instructions = genericParams.instructions();
        for (int i = 0; i < instructions.length(); i++) {
            if (instructions.opcodeAt(i) != Opcodes.CALL_INTRINSIC_1) {
                continue;
            }
            typeVar |= instructions.argAt(i) == 7;
            subscriptsGeneric |= instructions.argAt(i) == 10;
        }
        assertThat(typeVar).as("INTRINSIC_TYPEVAR for T").isTrue();
        assertThat(subscriptsGeneric).as("INTRINSIC_SUBSCRIPT_GENERIC for Generic[T]").isTrue();
    }

    @Test
    void relativeImportsCarryTheirLevelAndFromList() {
        assertImport("from . import x\n", "", 1, "('x',)", "x", "x");
        assertImport("from ..pkg import y as z\n", "pkg", 2, "('y',)", "y", "z");
    }

    @Test
    void dottedImportWithAliasBindsTheLastComponent() {
        NativeCode code = Compiler.compile(Parser.parse("import math.sqrt as root\n", "<t>"), "<t>");
        CodeInstructions instructions = code.instructions();
        PyTuple names = code.names();
        int at = -1;
        for (int i = 0; i < instructions.length(); i++) {
            if (instructions.opcodeAt(i) == Opcodes.IMPORT_NAME) {
                at = i;
                break;
            }
        }
        assertThat(at).isGreaterThan(0);
        assertThat(Slots.repr(names.at(instructions.argAt(at)))).isEqualTo("'math.sqrt'");
        assertThat(instructions.opcodeAt(at + 1)).isEqualTo(Opcodes.IMPORT_FROM);
        assertThat(Slots.repr(names.at(instructions.argAt(at + 1)))).isEqualTo("'sqrt'");
        assertThat(instructions.opcodeAt(at + 2)).isEqualTo(Opcodes.STORE_NAME);
        assertThat(Slots.repr(names.at(instructions.argAt(at + 2)))).isEqualTo("'root'");
        assertThat(instructions.opcodeAt(at + 3)).isEqualTo(Opcodes.POP_TOP);
    }

    /**
     * Relative imports cannot run in the corpus — there is no package to be relative to — so their
     * level and from-list are checked in the instruction stream the compiler emitted instead:
     * {@code <level>, LOAD_CONST fromlist, IMPORT_NAME module} is the order the interpreter pops in.
     * A level in {@code 0..255} is an exact small int, so the assembler has already turned its
     * {@code LOAD_CONST} into {@code LOAD_SMALL_INT} with the value in the argument, the same way
     * CPython does; the from-list stays a real tuple constant.
     */
    private static void assertImport(
            String source, String module, int level, String fromList,
            String imported, String bound) {
        NativeCode code = Compiler.compile(Parser.parse(source, "<t>"), "<t>");
        CodeInstructions instructions = code.instructions();
        PyTuple constants = code.constants();
        PyTuple names = code.names();
        int at = -1;
        for (int i = 0; i < instructions.length(); i++) {
            if (instructions.opcodeAt(i) == Opcodes.IMPORT_NAME) {
                at = i;
                break;
            }
        }
        assertThat(at).as("IMPORT_NAME in\n" + source).isGreaterThan(1);
        assertThat(instructions.opcodeAt(at - 2)).isEqualTo(Opcodes.LOAD_SMALL_INT);
        assertThat(instructions.argAt(at - 2)).isEqualTo(level);
        assertThat(instructions.opcodeAt(at - 1)).isEqualTo(Opcodes.LOAD_CONST);
        assertThat(Slots.repr(constants.at(instructions.argAt(at - 1)))).isEqualTo(fromList);
        assertThat(Slots.repr(names.at(instructions.argAt(at)))).isEqualTo("'" + module + "'");
        assertThat(instructions.opcodeAt(at + 1)).isEqualTo(Opcodes.IMPORT_FROM);
        assertThat(Slots.repr(names.at(instructions.argAt(at + 1))))
                .isEqualTo("'" + imported + "'");
        assertThat(instructions.opcodeAt(at + 2)).isEqualTo(Opcodes.STORE_NAME);
        assertThat(Slots.repr(names.at(instructions.argAt(at + 2)))).isEqualTo("'" + bound + "'");
    }

    @Test
    void codeObjectRebuildsFromItsFields() {
        String source = "def f(n):\n    return n * 2\n\nr1 = f(21)\n";
        NativeCode code = Compiler.compile(Parser.parse(source, "<t>"), "<t>");
        assertThat(code.handlerFor(0)).isNull();
        PyCode rebuilt = code.newCode(new PyCode.Fields(
                code.argCount(),
                code.posOnlyArgCount(),
                code.kwOnlyArgCount(),
                code.localCount(),
                code.stackSize(),
                code.flags(),
                (PyBytes) code.getAttr("co_code"),
                code.constants(),
                code.names(),
                code.varNames(),
                code.freeVars(),
                code.cellVars(),
                code.fileName(),
                code.name(),
                code.qualName(),
                code.firstLine(),
                (PyBytes) code.getAttr("co_linetable"),
                (PyBytes) code.getAttr("co_exceptiontable")));
        PyModule module = PyRuntime.namespace(new PyModule("__main__"));
        PyRuntime.exec(rebuilt, module, "<t>");
        assertThat(Slots.repr(module.get("r1"))).isEqualTo("42");
    }

    // ------------------------------------------------------------------
    // Execution and comparison
    // ------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private static void assertMatches(String batch, Path source, Path expectedFile)
            throws IOException {
        String fileName = source.getFileName().toString();
        String shown = "code/corpus/" + batch + "/" + fileName;
        String text = Files.readString(source, StandardCharsets.UTF_8);
        List<String> probes = probesOf(text, shown);
        List<Map<String, Object>> records = records(expectedFile);

        NativeCode code;
        try {
            code = Compiler.compile(Parser.parse(text, CORPUS_NAME), CORPUS_NAME);
        } catch (ParseError | CompileError error) {
            fail("%s: the native front end refused the corpus file: %s", shown, error.getMessage());
            return;
        }

        PyModule module = PyRuntime.namespace(new PyModule("__main__"));
        AtomicReference<PyRaise> raised = new AtomicReference<>();
        try {
            PyRuntime.exec(code, module, CORPUS_NAME);
        } catch (PyRaise error) {
            raised.set(error);
        }

        if (!records.isEmpty() && records.get(0).containsKey("error")) {
            Map<String, Object> reference = (Map<String, Object>) records.get(0).get("error");
            assertRaised(shown, reference, raised.get());
            return;
        }

        if (raised.get() != null) {
            PyRaise error = raised.get();
            fail("%s: probes expected but the program raised %s: %s",
                    shown, error.value().exceptionType().name(), error.value().str());
            return;
        }
        if (records.size() != probes.size()) {
            fail("%s: %d probes but %d reference records", shown, probes.size(), records.size());
            return;
        }
        for (int i = 0; i < probes.size(); i++) {
            String probe = probes.get(i);
            Map<String, Object> reference = records.get(i);
            if (!probe.equals(reference.get("probe"))) {
                fail("%s: probe[%d] expected '%s' but the record names '%s'",
                        shown, i, probe, reference.get("probe"));
                return;
            }
            String want = (String) reference.get("repr");
            String got = Slots.repr(module.get(probe));
            if (!want.equals(got)) {
                fail("%s: probe '%s' expected '%s' but was '%s'", shown, probe, want, got);
                return;
            }
        }
    }

    private static void assertRaised(String shown, Map<String, Object> reference, PyRaise raised) {
        String wantType = (String) reference.get("type");
        String wantMessage = (String) reference.get("message");
        if (raised == null) {
            fail("%s: error expected %s: %s but the program finished",
                    shown, wantType, wantMessage);
            return;
        }
        String gotType = raised.value().exceptionType().name();
        String gotMessage = raised.value().str();
        if (!wantType.equals(gotType) || !wantMessage.equals(gotMessage)) {
            fail("%s: error expected %s: %s but was %s: %s",
                    shown, wantType, wantMessage, gotType, gotMessage);
        }
    }

    // ------------------------------------------------------------------
    // Reference and corpus reading
    // ------------------------------------------------------------------

    private static List<Map<String, Object>> records(Path file) throws IOException {
        List<Map<String, Object>> records = new ArrayList<>();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (!line.isBlank()) {
                records.add(Json.object(line));
            }
        }
        return records;
    }

    private static List<String> probesOf(String text, String shown) {
        for (String line : text.split("\n", -1)) {
            Matcher matcher = PROBES.matcher(line);
            if (matcher.matches()) {
                List<String> probes = new ArrayList<>();
                for (String name : matcher.group(1).split(",")) {
                    if (!name.isBlank()) {
                        probes.add(name.strip());
                    }
                }
                return probes;
            }
        }
        throw new IllegalStateException(shown + " has no '# probes:' header");
    }

    // ------------------------------------------------------------------
    // Corpus discovery
    // ------------------------------------------------------------------

    private static List<Path> listPyFiles(Path dir) throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(p -> p.getFileName().toString().endsWith(".py")).sorted().toList();
        }
    }

    private static Path resourceDir(String name) throws URISyntaxException {
        return Path.of(NativeCodeDifferentialTest.class.getResource(name).toURI());
    }

    private static String stem(Path path) {
        String name = path.getFileName().toString();
        return name.substring(0, name.length() - ".py".length());
    }
}
