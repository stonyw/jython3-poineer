package org.python.front.native314;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/**
 * Differential test of the non-{@code exec} parse modes, against {@code ast.parse(..., mode=...)}.
 *
 * <p>The file name's first segment is the mode — {@code eval_01_arith.py} is parsed as {@code eval},
 * the way {@code ast.parse} would be asked for it. Expected records come from
 * {@code tools/generate_parser_expected.py} and carry the mode next to the dump or the error, so a
 * renamed file shows up as a mode mismatch rather than a silent re-interpretation.
 */
class ParserModeDifferentialTest {

    @TestFactory
    Stream<DynamicTest> okCorpus() throws IOException, URISyntaxException {
        return corpusTests("ok");
    }

    @TestFactory
    Stream<DynamicTest> errorCorpus() throws IOException, URISyntaxException {
        return corpusTests("err");
    }

    private Stream<DynamicTest> corpusTests(String batch) throws IOException, URISyntaxException {
        Path corpus = resourceDir("/parser/corpus/modes/" + batch);
        Path expected = resourceDir("/parser/expected_modes/" + batch);
        List<Path> sources = listPyFiles(corpus);
        assertThat(sources).as("parser/corpus/modes/%s must not be empty", batch).isNotEmpty();
        return sources.stream().map(source -> DynamicTest.dynamicTest(
                "modes/" + batch + "/" + source.getFileName(),
                () -> assertMatches(source, expected.resolve(stem(source) + ".jsonl"))));
    }

    @SuppressWarnings("unchecked")
    private static void assertMatches(Path source, Path expectedFile) throws IOException {
        Map<String, Object> record =
                Json.object(Files.readString(expectedFile, StandardCharsets.UTF_8));
        String mode = stem(source).split("_", 2)[0];
        assertThat(record.get("mode"))
                .as("%s: the file name and the reference record must agree on the mode",
                        source.getFileName())
                .isEqualTo(mode);
        String text = Files.readString(source, StandardCharsets.UTF_8);
        if (record.containsKey("error")) {
            assertRefused(source, (Map<String, Object>) record.get("error"), text, mode);
        } else {
            assertTree(source, (String) record.get("dump"), text, mode);
        }
    }

    private static void assertTree(Path source, String expected, String text, String mode) {
        Ast tree;
        try {
            tree = parse(text, mode);
        } catch (ParseError error) {
            fail(String.format("%s: reference produced a tree, the parser refused it with %s: %s",
                    source.getFileName(), error.typeName(), error.msg()));
            return;
        }
        String actual = tree.dump();
        if (!expected.equals(actual)) {
            fail(String.format("%s differs at %s%n expected: %s%n   actual: %s",
                    source.getFileName(), DumpDiff.describe(expected, actual), expected, actual));
        }
    }

    private static void assertRefused(
            Path source, Map<String, Object> expected, String text, String mode) {
        Map<String, Object> actual = new LinkedHashMap<>();
        try {
            parse(text, mode);
            fail(String.format("%s: expected %s, the parser accepted the file",
                    source.getFileName(), expected.get("type")));
            return;
        } catch (ParseError error) {
            actual.put("type", error.typeName());
            actual.put("message", error.msg());
            actual.put("lineno", new Json.Num(String.valueOf(error.lineno())));
            actual.put("offset", new Json.Num(String.valueOf(error.offset())));
            actual.put("end_lineno", new Json.Num(String.valueOf(error.endLineno())));
            actual.put("end_offset", new Json.Num(String.valueOf(error.endOffset())));
            actual.put("text", error.text());
        }
        for (String field : expected.keySet()) {
            if (!Objects.equals(expected.get(field), actual.get(field))) {
                fail(String.format("%s: error field '%s' expected %s but was %s",
                        source.getFileName(), field,
                        display(expected.get(field)), display(actual.get(field))));
            }
        }
    }

    private static Ast parse(String text, String mode) {
        return mode.equals("eval")
                ? Parser.parseExpression(text, "<unknown>")
                : Parser.parse(text, "<unknown>");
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
        return Path.of(ParserModeDifferentialTest.class.getResource(name).toURI());
    }

    private static String stem(Path path) {
        String name = path.getFileName().toString();
        return name.substring(0, name.length() - ".py".length());
    }
}
