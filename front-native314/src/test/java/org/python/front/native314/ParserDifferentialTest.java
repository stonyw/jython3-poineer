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
 * Differential test of the Java parser against CPython 3.14's {@code ast.parse}.
 *
 * <p>The single-line JSON contract is produced by {@code tools/generate_parser_expected.py}:
 * passing files compare {@code ast.dump(tree, include_attributes=True)} byte for byte, failing
 * ones compare the {@code SyntaxError}/{@code IndentationError}/{@code TabError} fields. A mismatch
 * names the corpus file and either the first differing AST field or the exception field, so a red
 * test says where to look rather than only that something differs.
 */
class ParserDifferentialTest {

    @TestFactory
    Stream<DynamicTest> okCorpus() throws IOException, URISyntaxException {
        return corpusTests("ok");
    }

    @TestFactory
    Stream<DynamicTest> errorCorpus() throws IOException, URISyntaxException {
        return corpusTests("err");
    }

    private Stream<DynamicTest> corpusTests(String batch) throws IOException, URISyntaxException {
        Path corpus = resourceDir("/parser/corpus/" + batch);
        Path expected = resourceDir("/parser/expected/" + batch);
        List<Path> sources = listPyFiles(corpus);
        assertThat(sources).as("parser/corpus/%s must not be empty", batch).isNotEmpty();
        return sources.stream().map(source -> DynamicTest.dynamicTest(
                batch + "/" + source.getFileName(),
                () -> assertMatches(source, expected.resolve(stem(source) + ".jsonl"))));
    }

    @SuppressWarnings("unchecked")
    private static void assertMatches(Path source, Path expectedFile) throws IOException {
        Map<String, Object> record =
                Json.object(Files.readString(expectedFile, StandardCharsets.UTF_8));
        String text = Files.readString(source, StandardCharsets.UTF_8);
        if (record.containsKey("error")) {
            assertRefused(source, (Map<String, Object>) record.get("error"), text);
        } else {
            assertTree(source, (String) record.get("dump"), text);
        }
    }

    private static void assertTree(Path source, String expected, String text) {
        Ast tree;
        try {
            tree = Parser.parse(text);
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
            Path source, Map<String, Object> expected, String text) {
        Map<String, Object> actual = new LinkedHashMap<>();
        try {
            Parser.parse(text);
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

    private static String display(Object value) {
        return value instanceof String string ? "'" + string + "'" : String.valueOf(value);
    }

    private static List<Path> listPyFiles(Path dir) throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(p -> p.getFileName().toString().endsWith(".py")).sorted().toList();
        }
    }

    private static Path resourceDir(String name) throws URISyntaxException {
        return Path.of(ParserDifferentialTest.class.getResource(name).toURI());
    }

    private static String stem(Path path) {
        String name = path.getFileName().toString();
        return name.substring(0, name.length() - ".py".length());
    }
}
