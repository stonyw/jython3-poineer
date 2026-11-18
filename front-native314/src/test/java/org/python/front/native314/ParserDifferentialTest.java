package org.python.front.native314;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/**
 * Differential test of the Java parser against CPython 3.14's {@code ast.parse}.
 *
 * <p>The single-line JSON contract is produced by {@code tools/generate_parser_expected.py}:
 * passing files compare {@code ast.dump(tree, include_attributes=True)} byte for byte, failing
 * ones compare the {@code SyntaxError}/{@code IndentationError}/{@code TabError} fields.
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

    private static void assertMatches(Path source, Path expectedFile) throws IOException {
        String expected = Files.readString(expectedFile, StandardCharsets.UTF_8).stripTrailing();
        String actual = render(source);
        if (!expected.equals(actual)) {
            fail(String.format("%s differs%n expected: %s%n   actual: %s",
                    source.getFileName(), expected, actual));
        }
    }

    private static String render(Path source) throws IOException {
        String text = Files.readString(source, StandardCharsets.UTF_8);
        try {
            return Jsonl.ast(Parser.parse(text));
        } catch (ParseError error) {
            return Jsonl.parseError(error);
        }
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
