package org.python.front.native314;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/**
 * Differential test of {@link Symtable} against CPython 3.14's {@code _symtable.symtable}.
 *
 * <p>The reference records are produced by {@code tools/generate_symtable_expected.py}. Passing
 * sources compare the whole {@code B}/{@code S}/{@code V} protocol; failing ones compare the
 * {@code SyntaxError} fields. A mismatch names the corpus file and the block path plus the exact
 * header field, symbol index/name or error field, so a red test points at one disagreement instead
 * of only saying that the file differs.
 *
 * <p>One divergence is exempted on purpose. When CPython propagates free variables it iterates a
 * {@code set}, so the order of symbols whose only bits are {@code FREE << 12} depends on
 * {@code PYTHONHASHSEED}. Those names are compared as a set; every other symbol is compared in
 * order. The generator writes them sorted so the reference files themselves are stable.
 */
class SymtableDifferentialTest {

    /** Flags of a name that was only propagated as free ({@code FREE << SCOPE_OFFSET}). */
    private static final int FREE_ONLY = 4 << 12;

    @TestFactory
    Stream<DynamicTest> execCorpus() throws IOException, URISyntaxException {
        return corpusTests("exec");
    }

    @TestFactory
    Stream<DynamicTest> evalCorpus() throws IOException, URISyntaxException {
        return corpusTests("eval");
    }

    @TestFactory
    Stream<DynamicTest> singleCorpus() throws IOException, URISyntaxException {
        return corpusTests("single");
    }

    @TestFactory
    Stream<DynamicTest> errorCorpus() throws IOException, URISyntaxException {
        return corpusTests("err");
    }

    private Stream<DynamicTest> corpusTests(String batch) throws IOException, URISyntaxException {
        Path corpus = resourceDir("/symtable/corpus/" + batch);
        Path expected = resourceDir("/symtable/expected/" + batch);
        List<Path> sources = listPyFiles(corpus);
        assertThat(sources).as("symtable/corpus/%s must not be empty", batch).isNotEmpty();
        return sources.stream().map(source -> DynamicTest.dynamicTest(
                batch + "/" + source.getFileName(),
                () -> assertMatches(source, expected.resolve(stem(source) + ".jsonl"))));
    }

    @SuppressWarnings("unchecked")
    private static void assertMatches(Path source, Path expectedFile) throws IOException {
        Map<String, Object> record =
                Json.object(Files.readString(expectedFile, StandardCharsets.UTF_8));
        String text = Files.readString(source, StandardCharsets.UTF_8);
        String mode = record.get("mode") instanceof String value ? value : "exec";
        if (record.containsKey("error")) {
            assertRefused(source, mode, (Map<String, Object>) record.get("error"), text);
        } else {
            assertTable(source, mode, (String) record.get("text"), text);
        }
    }

    private static void assertTable(Path source, String mode, String expected, String text) {
        String actual;
        try {
            actual = build(mode, text);
        } catch (ParseError error) {
            fail(String.format("%s: reference produced a symbol table, the native front end "
                            + "refused it with %s: %s",
                    source.getFileName(), error.typeName(), error.msg()));
            return;
        }
        compareBlocks(source.getFileName().toString(), "top", parseBlock(expected), parseBlock(actual));
    }

    private static void assertRefused(
            Path source, String mode, Map<String, Object> expected, String text) {
        Map<String, Object> actual = new LinkedHashMap<>();
        try {
            build(mode, text);
            fail(String.format("%s: expected %s, the symbol table was built",
                    source.getFileName(), expected.get("type")));
            return;
        } catch (ParseError error) {
            actual.put("type", error.typeName());
            actual.put("message", error.msg());
            actual.put("lineno", error.lineno());
            actual.put("offset", error.offset());
            actual.put("end_lineno", error.endLineno());
            actual.put("end_offset", error.endOffset());
            actual.put("text", error.text());
        }
        for (String field : expected.keySet()) {
            if (!Objects.equals(scalar(expected.get(field)), scalar(actual.get(field)))) {
                fail(String.format("%s: error field '%s' expected %s but was %s",
                        source.getFileName(), field,
                        display(scalar(expected.get(field))), display(scalar(actual.get(field)))));
            }
        }
    }

    private static String build(String mode, String text) {
        Ast root = switch (mode) {
            case "exec" -> Parser.parse(text, "<string>");
            case "eval" -> Parser.parseExpression(text, "<string>");
            case "single" -> Parser.parseInteractive(text, "<string>");
            default -> throw new IllegalArgumentException("unsupported mode " + mode);
        };
        return Symtable.build(root, "<string>").text();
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

    // ------------------------------------------------------------------
    // B/S/V protocol
    // ------------------------------------------------------------------

    private record Sym(String name, int flags) {
    }

    private record Block(
            int type,
            int lineno,
            int nested,
            String name,
            int symbolCount,
            int varnameCount,
            int childCount,
            List<Sym> symbols,
            List<String> varnames,
            List<Block> children) {
    }

    private static Block parseBlock(String text) {
        String[] lines = text.split("\n", -1);
        int[] index = {0};
        Block block = readBlock(lines, index);
        for (int i = index[0]; i < lines.length; i++) {
            if (!lines[i].isEmpty()) {
                throw new IllegalStateException("trailing symtable line: " + lines[i]);
            }
        }
        return block;
    }

    private static Block readBlock(String[] lines, int[] index) {
        String[] header = lines[index[0]++].split("\t", -1);
        if (header.length != 8 || !header[0].equals("B")) {
            throw new IllegalStateException("bad block header: " + String.join("\t", header));
        }
        int type = Integer.parseInt(header[1]);
        int lineno = Integer.parseInt(header[2]);
        int nested = Integer.parseInt(header[3]);
        String name = decode(header[4]);
        int symbolCount = Integer.parseInt(header[5]);
        int varnameCount = Integer.parseInt(header[6]);
        int childCount = Integer.parseInt(header[7]);
        List<Sym> symbols = new ArrayList<>(symbolCount);
        for (int i = 0; i < symbolCount; i++) {
            String[] symbol = lines[index[0]++].split("\t", -1);
            if (symbol.length != 3 || !symbol[0].equals("S")) {
                throw new IllegalStateException("bad symbol line: " + String.join("\t", symbol));
            }
            symbols.add(new Sym(decode(symbol[1]), Integer.parseInt(symbol[2])));
        }
        List<String> varnames = new ArrayList<>(varnameCount);
        for (int i = 0; i < varnameCount; i++) {
            String[] varname = lines[index[0]++].split("\t", -1);
            if (varname.length != 2 || !varname[0].equals("V")) {
                throw new IllegalStateException("bad varname line: " + String.join("\t", varname));
            }
            varnames.add(decode(varname[1]));
        }
        List<Block> children = new ArrayList<>(childCount);
        for (int i = 0; i < childCount; i++) {
            children.add(readBlock(lines, index));
        }
        return new Block(type, lineno, nested, name, symbolCount, varnameCount, childCount,
                symbols, varnames, children);
    }

    private static String decode(String base64) {
        return new String(Base64.getDecoder().decode(base64), StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------
    // Comparison
    // ------------------------------------------------------------------

    private static void compareBlocks(String file, String path, Block expected, Block actual) {
        compareHeader(file, path, "type", expected.type(), actual.type());
        compareHeader(file, path, "lineno", expected.lineno(), actual.lineno());
        compareHeader(file, path, "nested", expected.nested(), actual.nested());
        compareHeader(file, path, "name", expected.name(), actual.name());
        compareHeader(file, path, "symbol count", expected.symbolCount(), actual.symbols().size());
        compareHeader(file, path, "varname count", expected.varnameCount(), actual.varnames().size());
        compareHeader(file, path, "child count", expected.childCount(), actual.children().size());

        List<String> expectedVars = expected.varnames();
        List<String> actualVars = actual.varnames();
        for (int i = 0; i < Math.max(expectedVars.size(), actualVars.size()); i++) {
            String left = i < expectedVars.size() ? expectedVars.get(i) : "<missing>";
            String right = i < actualVars.size() ? actualVars.get(i) : "<missing>";
            if (!left.equals(right)) {
                failAt(file, path, "varname[" + i + "]", left, right);
            }
        }

        List<Sym> expectedAnchored = new ArrayList<>();
        Set<String> expectedFree = new TreeSet<>();
        splitSymbols(expected.symbols(), expectedAnchored, expectedFree);
        List<Sym> actualAnchored = new ArrayList<>();
        Set<String> actualFree = new TreeSet<>();
        splitSymbols(actual.symbols(), actualAnchored, actualFree);

        for (int i = 0; i < Math.max(expectedAnchored.size(), actualAnchored.size()); i++) {
            if (i >= expectedAnchored.size() || i >= actualAnchored.size()) {
                Sym extra = i < expectedAnchored.size()
                        ? expectedAnchored.get(i) : actualAnchored.get(i);
                failAt(file, path, "symbol[" + i + "]",
                        i < expectedAnchored.size() ? extra.name() + "=" + extra.flags() : "<missing>",
                        i < actualAnchored.size() ? extra.name() + "=" + extra.flags() : "<missing>");
            }
            Sym left = expectedAnchored.get(i);
            Sym right = actualAnchored.get(i);
            if (!left.name().equals(right.name())) {
                failAt(file, path, "symbol[" + i + "] name", left.name(), right.name());
            }
            if (left.flags() != right.flags()) {
                failAt(file, path, "symbol[" + i + "] '" + left.name() + "' flags",
                        left.flags(), right.flags());
            }
        }

        Set<String> missing = new TreeSet<>(expectedFree);
        missing.removeAll(actualFree);
        Set<String> unexpected = new TreeSet<>(actualFree);
        unexpected.removeAll(expectedFree);
        if (!missing.isEmpty() || !unexpected.isEmpty()) {
            fail(String.format("%s: %s free-only names differ, missing %s, unexpected %s",
                    file, path, missing, unexpected));
        }

        for (int i = 0; i < Math.max(expected.children().size(), actual.children().size()); i++) {
            if (i >= expected.children().size() || i >= actual.children().size()) {
                failAt(file, path, "child[" + i + "]",
                        i < expected.children().size() ? "present" : "<missing>",
                        i < actual.children().size() ? "present" : "<missing>");
            }
            Block left = expected.children().get(i);
            Block right = actual.children().get(i);
            compareBlocks(file, path + "/" + left.name() + "#" + i, left, right);
        }
    }

    private static void splitSymbols(List<Sym> symbols, List<Sym> anchored, Set<String> free) {
        for (Sym symbol : symbols) {
            if (symbol.flags() == FREE_ONLY) {
                free.add(symbol.name());
            } else {
                anchored.add(symbol);
            }
        }
    }

    private static void compareHeader(
            String file, String path, String field, Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) {
            failAt(file, path, "header " + field, expected, actual);
        }
    }

    private static void failAt(
            String file, String path, String what, Object expected, Object actual) {
        fail(String.format("%s: %s %s expected %s but was %s",
                file, path, what, display(expected), display(actual)));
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
        return Path.of(SymtableDifferentialTest.class.getResource(name).toURI());
    }

    private static String stem(Path path) {
        String name = path.getFileName().toString();
        return name.substring(0, name.length() - ".py".length());
    }
}
