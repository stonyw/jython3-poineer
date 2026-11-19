package org.python.front.native314;

import static org.assertj.core.api.Assertions.fail;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/**
 * Differential test of the compile-time diagnostics: the {@code SyntaxError}s the code generator
 * raises and the {@code SyntaxWarning}s it emits.
 *
 * <p>Each corpus file is one test. The reference records are produced by {@code
 * tools/generate_diagnostics_expected.py} from CPython 3.14's {@code compile}. An {@code err} file
 * must fail with the recorded {@code SyntaxError} fields; a {@code warn} file must compile. Both
 * compare the warning list in emission order, because the {@code finally} warnings come from a
 * pre-processing pass and therefore precede the ones raised while generating code.
 */
class CompileDiagnosticsDifferentialTest {

    @TestFactory
    Stream<DynamicTest> errorCorpus() throws IOException, URISyntaxException {
        return tests("err");
    }

    @TestFactory
    Stream<DynamicTest> warningCorpus() throws IOException, URISyntaxException {
        return tests("warn");
    }

    private Stream<DynamicTest> tests(String batch) throws IOException, URISyntaxException {
        Path corpus = resourceDir("/code/diagnostics/corpus/" + batch);
        Path expected = resourceDir("/code/diagnostics/expected/" + batch);
        List<Path> sources = listPyFiles(corpus);
        return sources.stream().map(source -> DynamicTest.dynamicTest(
                batch + "/" + source.getFileName(),
                () -> assertMatches(batch, source, expected.resolve(stem(source) + ".jsonl"))));
    }

    @SuppressWarnings("unchecked")
    private static void assertMatches(String batch, Path source, Path expectedFile)
            throws IOException {
        Map<String, Object> record =
                Json.object(Files.readString(expectedFile, StandardCharsets.UTF_8));
        String text = Files.readString(source, StandardCharsets.UTF_8);
        Ast root = Parser.parse(text, "<string>");
        List<CompileWarning> warnings = new ArrayList<>();
        ParseError error = null;
        try {
            Compiler.compile(root, "<string>", warnings);
        } catch (ParseError refused) {
            error = refused;
        } catch (CompileError unsupported) {
            fail(String.format("%s: the native code generator does not support this source: %s",
                    source.getFileName(), unsupported.getMessage()));
            return;
        }

        compareWarnings(source, (List<Object>) record.get("warnings"), warnings);

        Object expectedError = record.get("error");
        if (expectedError == null) {
            if (error != null) {
                fail(String.format("%s: reference compiled the source, the native code generator "
                                + "refused it with %s: %s",
                        source.getFileName(), error.typeName(), error.msg()));
            }
            return;
        }
        if (error == null) {
            fail(String.format("%s: expected %s, the source compiled",
                    source.getFileName(),
                    ((Map<String, Object>) expectedError).get("type")));
            return;
        }
        compareError(source, (Map<String, Object>) expectedError, error);
    }

    @SuppressWarnings("unchecked")
    private static void compareWarnings(
            Path source, List<Object> expected, List<CompileWarning> actual) {
        for (int i = 0; i < Math.max(expected.size(), actual.size()); i++) {
            if (i >= expected.size()) {
                fail(String.format("%s: warning[%d] was unexpected: %s",
                        source.getFileName(), i, actual.get(i)));
                return;
            }
            if (i >= actual.size()) {
                Map<String, Object> missing = (Map<String, Object>) expected.get(i);
                fail(String.format("%s: warning[%d] expected %s: %s",
                        source.getFileName(), i, missing.get("type"), missing.get("message")));
                return;
            }
            Map<String, Object> want = (Map<String, Object>) expected.get(i);
            CompileWarning got = actual.get(i);
            Map<String, Object> have = new LinkedHashMap<>();
            have.put("type", got.type());
            have.put("message", got.message());
            have.put("lineno", got.lineno());
            for (String field : want.keySet()) {
                if (!Objects.equals(scalar(want.get(field)), scalar(have.get(field)))) {
                    fail(String.format("%s: warning[%d] field '%s' expected %s but was %s",
                            source.getFileName(), i, field,
                            display(scalar(want.get(field))),
                            display(scalar(have.get(field)))));
                    return;
                }
            }
        }
    }

    private static void compareError(
            Path source, Map<String, Object> expected, ParseError error) {
        Map<String, Object> actual = new LinkedHashMap<>();
        actual.put("type", error.typeName());
        actual.put("message", error.msg());
        actual.put("lineno", error.lineno());
        actual.put("offset", error.offset());
        actual.put("end_lineno", error.endLineno());
        actual.put("end_offset", error.endOffset());
        actual.put("text", error.text());
        for (String field : expected.keySet()) {
            if (!Objects.equals(scalar(expected.get(field)), scalar(actual.get(field)))) {
                fail(String.format("%s: error field '%s' expected %s but was %s",
                        source.getFileName(), field,
                        display(scalar(expected.get(field))),
                        display(scalar(actual.get(field)))));
            }
        }
    }

    private static Object scalar(Object value) {
        if (value instanceof Json.Num num) {
            return num.text();
        }
        if (value instanceof Integer number) {
            return String.valueOf(number);
        }
        return value;
    }

    private static String display(Object value) {
        return value instanceof String string ? "'" + string + "'" : String.valueOf(value);
    }

    private static List<Path> listPyFiles(Path dir) throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(p -> p.getFileName().toString().endsWith(".py")).sorted().toList();
        }
    }

    private static Path resourceDir(String name) throws URISyntaxException {
        return Path.of(CompileDiagnosticsDifferentialTest.class.getResource(name).toURI());
    }

    private static String stem(Path path) {
        String name = path.getFileName().toString();
        return name.substring(0, name.length() - ".py".length());
    }
}
