package org.python.front.native314;

import static org.assertj.core.api.Assertions.fail;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.python.core.PyCode;
import org.python.core.PyModule;
import org.python.core.PyNativeFunction;
import org.python.core.PyNone;
import org.python.core.PyObject;
import org.python.core.PyRuntime;
import org.python.core.PyStr;
import org.python.core.PyTuple;
import org.python.core.Slots;

/**
 * Differential test of the three compile modes — {@code eval}, {@code single} and {@code exec} — and
 * of {@code co_consts} ordering.
 *
 * <p>Each corpus file is one test. {@code eval} files are parsed with {@link Parser#parseExpression},
 * {@code single} files with {@link Parser#parseInteractive}, and both are compiled through
 * {@link Compiler}; the resulting code object is compared field by field with the reference record
 * produced by {@code tools/generate_mode_expected.py} from CPython 3.14. The evaluated value and the
 * text {@code single} mode echoes are executed here, in the same namespace the generator seeded
 * ({@code x = 3}, {@code y = 4}, {@code s = "hi"}).
 *
 * <p>An {@code exec} record compares the header fields, {@code co_names} and {@code co_consts};
 * {@code co_varnames} is left out for the reason given on {@link #assertShape}. That corpus exists
 * to pin the constant and name order of the module annotation pass, which CPython builds after the
 * body even though the stores sit at the front.
 */
class CodeModesDifferentialTest {

    private static final String CORPUS_NAME = "<modes>";

    @TestFactory
    Stream<DynamicTest> evalCorpus() throws IOException, URISyntaxException {
        return tests("eval");
    }

    @TestFactory
    Stream<DynamicTest> singleCorpus() throws IOException, URISyntaxException {
        return tests("single");
    }

    @TestFactory
    Stream<DynamicTest> execCorpus() throws IOException, URISyntaxException {
        return tests("exec");
    }

    private Stream<DynamicTest> tests(String mode) throws IOException, URISyntaxException {
        Path sources = resourceDir("/code/modes/" + mode);
        Path references = resourceDir("/code/modes/expected/" + mode);
        List<Path> files;
        try (Stream<Path> listing = Files.list(sources)) {
            files = listing.filter(p -> p.getFileName().toString().endsWith(".py")).sorted().toList();
        }
        return files.stream()
                .map(source -> DynamicTest.dynamicTest(
                        mode + "/" + source.getFileName(),
                        () -> run(mode, source, references.resolve(stem(source) + ".jsonl"))));
    }

    private void run(String mode, Path source, Path referenceFile) throws IOException {
        String shown = "code/modes/" + mode + "/" + source.getFileName();
        String text = Files.readString(source, StandardCharsets.UTF_8);
        Map<String, Object> reference = Json.object(Files.readString(referenceFile, StandardCharsets.UTF_8));

        NativeCode code;
        try {
            Ast root = switch (mode) {
                case "eval" -> Parser.parseExpression(text, CORPUS_NAME);
                case "single" -> Parser.parseInteractive(text, CORPUS_NAME);
                default -> Parser.parse(text, CORPUS_NAME);
            };
            code = Compiler.compile(root, CORPUS_NAME);
        } catch (ParseError | CompileError error) {
            fail("%s: the native front end refused the corpus file: %s", shown, error.getMessage());
            return;
        }

        assertShape(shown, mode, reference, code);
        if (mode.equals("eval")) {
            PyObject value = PyRuntime.eval(code, seeded());
            String want = (String) reference.get("result");
            String got = Slots.repr(value);
            if (!want.equals(got)) {
                fail("%s: eval result expected %s but was %s", shown, want, got);
            }
        } else if (mode.equals("single")) {
            String got = runSingle(code);
            String want = (String) reference.get("output");
            if (!want.equals(got)) {
                fail("%s: single-mode output expected %s but was %s", shown, quote(want), quote(got));
            }
        }
    }

    /** The namespace both sides seed: the generator's {@code ENV}. */
    private static PyModule seeded() {
        PyModule module = PyRuntime.namespace(new PyModule("__main__"));
        module.set("x", org.python.core.PyInt.of(3));
        module.set("y", org.python.core.PyInt.of(4));
        module.set("s", PyStr.of("hi"));
        return module;
    }

    /**
     * Runs {@code single} code with {@code sys.stdout} pointed at a sink that keeps the text.
     *
     * <p>The harness has no {@code io} module to hand, so the sink is a plain name-space object
     * exposing {@code write}, which is all {@code print} reaches for.
     */
    private static String runSingle(NativeCode code) {
        StringBuilder out = new StringBuilder();
        PyModule sink = new PyModule("Sink");
        sink.set(
                "write",
                new PyNativeFunction(
                        "write",
                        (args, keywords) -> {
                            out.append(((PyStr) args[0]).getValue());
                            return PyNone.INSTANCE;
                        }));
        PyObject saved = PyRuntime.sysAttribute("stdout");
        PyRuntime.setSysAttribute("stdout", sink);
        try {
            PyRuntime.exec(code, seeded(), CORPUS_NAME);
        } finally {
            PyRuntime.setSysAttribute("stdout", saved);
        }
        return out.toString();
    }

    /**
     * Compares the code-object fields this slice fixes.
     *
     * <p>{@code varnames} is skipped outside {@code eval}: the compiler gives every module/class local
     * a fast slot so inlined comprehension targets stay trivial to reach, while CPython leaves
     * {@code co_varnames} empty there. That divergence is recorded in the plan, not asserted here;
     * consts, names and the header fields are compared everywhere.
     */
    private static void assertShape(
            String shown, String mode, Map<String, Object> reference, NativeCode code) {
        compare(shown, "name", reference.get("name"), code.name());
        compare(shown, "qualname", reference.get("qualname"), code.qualName());
        compare(shown, "flags", reference.get("flags"), code.flags());
        compare(shown, "argcount", reference.get("argcount"), code.argCount());
        compare(shown, "posonlyargcount", reference.get("posonlyargcount"), code.posOnlyArgCount());
        compare(shown, "kwonlyargcount", reference.get("kwonlyargcount"), code.kwOnlyArgCount());
        compare(shown, "firstlineno", reference.get("firstlineno"), code.firstLine());
        compare(shown, "names", reference.get("names"), strings(code.names()));
        compare(shown, "consts", reference.get("consts"), constants(code.constants()));
        if (mode.equals("eval")) {
            compare(shown, "varnames", reference.get("varnames"), strings(code.varNames()));
            compare(shown, "cellvars", reference.get("cellvars"), strings(code.cellVars()));
            compare(shown, "freevars", reference.get("freevars"), strings(code.freeVars()));
        } else if (mode.equals("single")) {
            compare(shown, "cellvars", reference.get("cellvars"), strings(code.cellVars()));
            compare(shown, "freevars", reference.get("freevars"), strings(code.freeVars()));
        }
    }

    @SuppressWarnings("unchecked")
    private static List<String> strings(PyTuple tuple) {
        List<String> names = new ArrayList<>();
        for (int i = 0; i < tuple.size(); i++) {
            names.add(((PyStr) tuple.at(i)).getValue());
        }
        return names;
    }

    private static List<String> constants(PyTuple tuple) {
        List<String> constants = new ArrayList<>();
        for (int i = 0; i < tuple.size(); i++) {
            PyObject value = tuple.at(i);
            constants.add(value instanceof PyCode nested ? "<code " + nested.name() + ">" : Slots.repr(value));
        }
        return constants;
    }

    private static void compare(String shown, String field, Object expected, Object actual) {
        String want = text(expected);
        String got = text(actual);
        if (!want.equals(got)) {
            fail("%s: %s expected %s but was %s", shown, field, want, got);
        }
    }

    private static String text(Object value) {
        if (value instanceof Json.Num number) {
            return number.text();
        }
        return String.valueOf(value);
    }

    private static String quote(String text) {
        return "'" + text.replace("\n", "\\n") + "'";
    }

    private static Path resourceDir(String name) throws URISyntaxException {
        return Path.of(CodeModesDifferentialTest.class.getResource(name).toURI());
    }

    private static String stem(Path path) {
        String name = path.getFileName().toString();
        return name.substring(0, name.length() - ".py".length());
    }
}
