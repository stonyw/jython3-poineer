package org.python.front.native314;

import static org.assertj.core.api.Assertions.assertThat;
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
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.python.core.PyModule;
import org.python.core.PyRaise;
import org.python.core.PyRuntime;
import org.python.core.Slots;

/**
 * Differential test of the {@link Native314SourceCompiler} seam against CPython 3.14.
 *
 * <p>Each corpus module is compiled natively and then executed by the runtime interpreter with the
 * native compiler installed as {@link PyRuntime}'s {@code SourceCompiler}. The module's own
 * {@code compile}, {@code eval}, {@code exec} and {@code _symtable} calls therefore cross the seam
 * under test, while the module itself exercises it from Python code the ordinary corpus already
 * covers. The reference records come from {@code tools/generate_compile_expected.py}.
 *
 * <p>The class installs the compiler only for its own tests and removes it afterwards, so the
 * default Stage A chain is untouched for every other test in the build.
 */
class CompileSurfaceDifferentialTest {

    private static final String CORPUS_NAME = "<corpus>";

    private static final Pattern PROBES = Pattern.compile("^#\\s*probes:\\s*(.*)$");

    @BeforeAll
    static void installCompiler() {
        PyRuntime.setSourceCompiler(Native314SourceCompiler.INSTANCE);
    }

    @AfterAll
    static void restoreCompiler() {
        PyRuntime.setSourceCompiler(null);
    }

    @TestFactory
    Stream<DynamicTest> okCorpus() throws IOException, URISyntaxException {
        return corpusTests("ok");
    }

    @TestFactory
    Stream<DynamicTest> errCorpus() throws IOException, URISyntaxException {
        return corpusTests("err");
    }

    private Stream<DynamicTest> corpusTests(String batch) throws IOException, URISyntaxException {
        Path corpus = resourceDir("/compile/corpus/" + batch);
        Path expected = resourceDir("/compile/expected/" + batch);
        List<Path> sources = listPyFiles(corpus);
        if (sources.isEmpty()) {
            fail("compile/corpus/%s must not be empty", batch);
        }
        return sources.stream()
                .map(source -> DynamicTest.dynamicTest(
                        batch + "/" + source.getFileName(),
                        () -> assertMatches(
                                batch, source, expected.resolve(stem(source) + ".jsonl"))));
    }

    @SuppressWarnings("unchecked")
    private static void assertMatches(String batch, Path source, Path expectedFile)
            throws IOException {
        String fileName = source.getFileName().toString();
        String shown = "compile/corpus/" + batch + "/" + fileName;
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
        assertThat(gotType + ": " + gotMessage)
                .as("%s: raised exception", shown)
                .isEqualTo(wantType + ": " + wantMessage);
    }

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

    private static List<Path> listPyFiles(Path dir) throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(p -> p.getFileName().toString().endsWith(".py")).sorted().toList();
        }
    }

    private static Path resourceDir(String name) throws URISyntaxException {
        return Path.of(CompileSurfaceDifferentialTest.class.getResource(name).toURI());
    }

    private static String stem(Path path) {
        String name = path.getFileName().toString();
        return name.substring(0, name.length() - ".py".length());
    }
}
