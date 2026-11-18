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
 * Differential test of the constructor text the AST seam hands to {@code runtime}.
 *
 * <p>The reference writes each expected line with the compiler driver's own {@code write()}: every
 * {@code _fields} entry, including the {@code None} ones {@code ast.dump} hides, then the attributes.
 * That is the text {@code PyRuntime} evaluates against {@code _ast}, so a difference here is a field
 * a rebuilt node would be missing or hold wrongly. Expected files come from
 * {@code tools/generate_parser_expected.py}; the test itself needs no Python.
 */
class AstTextDifferentialTest {

    @TestFactory
    Stream<DynamicTest> okCorpus() throws IOException, URISyntaxException {
        Path corpus = resourceDir("/parser/corpus/ok");
        Path expected = resourceDir("/parser/expected_ast/ok");
        List<Path> sources = listPyFiles(corpus);
        assertThat(sources).as("parser/corpus/ok must not be empty").isNotEmpty();
        return sources.stream().map(source -> DynamicTest.dynamicTest(
                "ok/" + source.getFileName(),
                () -> assertMatches(source, expected.resolve(stem(source) + ".txt"))));
    }

    private static void assertMatches(Path source, Path expectedFile) throws IOException {
        String expected = Files.readString(expectedFile, StandardCharsets.UTF_8).stripTrailing();
        String text = Files.readString(source, StandardCharsets.UTF_8);
        String actual;
        try {
            actual = Parser.parse(text).constructorText();
        } catch (ParseError error) {
            fail(String.format("%s: reference built a tree, the parser refused it with %s: %s",
                    source.getFileName(), error.typeName(), error.msg()));
            return;
        }
        if (!expected.equals(actual)) {
            fail(String.format("%s differs at %s%n expected: %s%n   actual: %s",
                    source.getFileName(), DumpDiff.describe(expected, actual), expected, actual));
        }
    }

    private static List<Path> listPyFiles(Path dir) throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(p -> p.getFileName().toString().endsWith(".py")).sorted().toList();
        }
    }

    private static Path resourceDir(String name) throws URISyntaxException {
        return Path.of(AstTextDifferentialTest.class.getResource(name).toURI());
    }

    private static String stem(Path path) {
        String name = path.getFileName().toString();
        return name.substring(0, name.length() - ".py".length());
    }
}
