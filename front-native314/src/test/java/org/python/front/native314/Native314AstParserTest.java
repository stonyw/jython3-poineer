package org.python.front.native314;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.python.core.SourceRefused;

/**
 * The AST seam's own contract, independent of a reference interpreter being installed.
 *
 * <p>{@link Native314AstParser} answers constructor text for {@code runtime} and maps a refusal to
 * {@link SourceRefused}; these tests pin the parts a differential run cannot see on a machine without
 * {@code python3.14}: that {@code exec}, {@code eval} and {@code single} delegate to the parser, that
 * bytes are decoded by their own cookie, and that the modes and switches this slice does not
 * implement are refused by name instead of approximated.
 */
class Native314AstParserTest {

    private final Native314AstParser parser = Native314AstParser.INSTANCE;

    @Test
    void execDelegatesToTheModuleParser() {
        String text = "x = 1\n";

        assertThat(parser.parseAst(text, "<memory>", "exec", 0, 0, -1))
                .isEqualTo(Parser.parse(text).constructorText());
    }

    @Test
    void evalWrapsTheExpression() {
        assertThat(parser.parseAst("1 + 2\n", "<memory>", "eval", 0, 0, -1))
                .startsWith("Expression(body=BinOp(")
                .doesNotContain("type_comment");
    }

    @Test
    void bytesAreDecodedByTheirCodingCookie() {
        byte[] source = "# -*- coding: latin-1 -*-\nx = 'é'\n"
                .getBytes(StandardCharsets.ISO_8859_1);

        assertThat(parser.parseAstBytes(source, "<memory>", "exec", 0, 0, -1))
                .isEqualTo(parser.parseAst(
                        "# -*- coding: latin-1 -*-\nx = 'é'\n", "<memory>", "exec", 0, 0, -1));
    }

    @Test
    void refusalKeepsTheReferenceShape() {
        SourceRefused refused = refusal(() ->
                parser.parseAst("x =\n", "<memory>", "exec", 0, 0, -1));

        assertThat(refused.report())
                .contains("File \"<memory>\", line 1")
                .contains("SyntaxError: invalid syntax");
        assertThat(refused.python().value().toString()).contains("invalid syntax");
    }

    @Test
    void singleModeUsesTheInteractiveGrammar() {
        assertThat(parser.parseAst("pass\n", "<memory>", "single", 0, 0, -1))
                .isEqualTo(Parser.parseInteractive("pass\n", "<memory>").constructorText());
    }

    @Test
    void singleModeKeepsTheOneStatementRule() {
        SourceRefused refused = refusal(() ->
                parser.parseAst("x = 1\ny = 2\n", "<memory>", "single", 0, 0, -1));

        assertThat(refused.report())
                .contains("multiple statements found while compiling a single statement");
    }

    @Test
    void funcTypeModeIsRefusedByName() {
        SourceRefused refused = refusal(() ->
                parser.parseAst("(int) -> int\n", "<memory>", "func_type", 0, 0, -1));

        assertThat(refused.report()).startsWith("ValueError: ")
                .contains("mode 'func_type'");
    }

    @Test
    void featureVersionGatesSyntaxRatherThanBeingIgnored() {
        SourceRefused refused = refusal(() ->
                parser.parseAst("match x:\n    case 1: pass\n", "<memory>", "exec", 0, 0, 9));

        assertThat(refused.report())
                .contains("Pattern matching is only supported in Python 3.10 and greater");

        assertThat(parser.parseAst("match x:\n    case 1: pass\n", "<memory>", "exec", 0, 0, 10))
                .isNotEmpty();
    }

    private static SourceRefused refusal(Executable action) {
        try {
            action.execute();
        } catch (SourceRefused refused) {
            return refused;
        } catch (Throwable other) {
            throw new AssertionError("expected SourceRefused but got " + other, other);
        }
        throw new AssertionError("expected SourceRefused but nothing was thrown");
    }
}
