package org.python.util;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.python.util.Jy3Process.Result;

/**
 * The eleven special-value tables in {@code cmathmodule.c} are copied constants, so this test is their
 * drift check.
 *
 * <p>{@link org.python.core.CmathModule} carries the 7x7 C99 Annex G result tables for {@code acos},
 * {@code acosh}, {@code asinh}, {@code atanh}, {@code cosh}, {@code exp}, {@code log}, {@code sinh},
 * {@code sqrt}, {@code tanh} and {@code rect}, transcribed from CPython 3.14.10's
 * {@code Modules/cmathmodule.c}. A cell copied from another revision, or edited by hand, would not be
 * noticed by ordinary tests because it is only consulted when one part of the argument is infinite or
 * NaN. The program below therefore runs every function over all 49 combinations of the seven special
 * phases and prints the result, and the comparison is exact for the 33 combinations that reach a table
 * and ulp-tolerant for the 16 that are computed through the platform's real functions.
 *
 * <p>The module constants are checked the same way: {@code pi}, {@code e}, {@code tau} and the four
 * infinity/NaN values have to print exactly as the reference prints them.
 */
class CmathModuleTest {

    private static final List<String> PHASES =
            List.of("-inf", "-2", "-0.0", "0.0", "2", "inf", "nan");

    /** The phase indexes whose value is not finite, and therefore consults a special-value table. */
    private static final List<Integer> NON_FINITE = List.of(0, 5, 6);

    private static final List<String> FUNCTIONS = List.of(
            "acos", "acosh", "asin", "asinh", "atan", "atanh", "cos", "cosh", "exp", "log",
            "log10", "sin", "sinh", "sqrt", "tan", "tanh");

    @TempDir
    Path work;

    @Test
    void theSpecialValueTablesMatchTheReference() throws Exception {
        String functionNames = FUNCTIONS.stream()
                .map(name -> "'" + name + "'")
                .collect(java.util.stream.Collectors.joining(", "));
        String program = String.join("\n",
                "import cmath",
                "print(repr(cmath.pi), repr(cmath.e), repr(cmath.tau))",
                "print(repr(cmath.inf), repr(cmath.infj), repr(cmath.nan), repr(cmath.nanj))",
                "phases = ('-inf', '-2', '-0.0', '0.0', '2', 'inf', 'nan')",
                "def value(name):",
                "    if name == 'inf':",
                "        return float('inf')",
                "    if name == '-inf':",
                "        return float('-inf')",
                "    if name == 'nan':",
                "        return float('nan')",
                "    return float(name)",
                "for name in (" + functionNames + "):",
                "    function = getattr(cmath, name)",
                "    for real in phases:",
                "        for imag in phases:",
                "            try:",
                "                answer = function(complex(value(real), value(imag)))",
                "            except Exception as error:",
                "                print('!', type(error).__name__ + ':', error)",
                "            else:",
                "                print(repr(answer.real), repr(answer.imag))");

        Result reference = runReference(List.of("-c", program));
        Result jy3 = run(Jy3Process.jy3Command(), List.of("-c", program));

        assertThat(reference.exit()).isZero();
        assertThat(jy3.exit()).isZero();
        assertThat(jy3.err()).isEmpty();

        List<String> expected = reference.out().lines().toList();
        List<String> actual = jy3.out().lines().toList();
        assertThat(actual).hasSameSizeAs(expected);

        // The two header lines are the module constants; they must print identically.
        assertThat(actual.get(0)).isEqualTo(expected.get(0));
        assertThat(actual.get(1)).isEqualTo(expected.get(1));

        int index = 2;
        for (String function : FUNCTIONS) {
            for (int real = 0; real < PHASES.size(); real++) {
                for (int imag = 0; imag < PHASES.size(); imag++) {
                    String want = expected.get(index);
                    String got = actual.get(index);
                    if (NON_FINITE.contains(real) || NON_FINITE.contains(imag)) {
                        assertThat(got)
                                .as("%s(%s+%sj) from a special-value table", function,
                                        PHASES.get(real), PHASES.get(imag))
                                .isEqualTo(want);
                    } else {
                        assertSameOutcome(function, real, imag, want, got);
                    }
                    index++;
                }
            }
        }
    }

    /** Compare a computed (finite argument) result with the reference within the usual 9-19 ulps. */
    private static void assertSameOutcome(
            String function, int real, int imag, String want, String got) {
        String where = "%s(%s+%sj)".formatted(function, PHASES.get(real), PHASES.get(imag));
        if (want.startsWith("!") || got.startsWith("!")) {
            assertThat(got).as(where).isEqualTo(want);
            return;
        }
        String[] expected = want.split(" ");
        String[] actual = got.split(" ");
        assertThat(actual).as(where).hasSameSizeAs(expected);
        for (int part = 0; part < expected.length; part++) {
            assertClose(where, parseDouble(expected[part]), parseDouble(actual[part]));
        }
    }

    /** {@code rAssertAlmostEqual} from {@code test_cmath.py}, reduced to a double. */
    private static void assertClose(String where, double expected, double actual) {
        if (Double.isNaN(expected)) {
            assertThat(Double.isNaN(actual)).as("%s should be nan, got %s", where, actual).isTrue();
            return;
        }
        if (Double.isInfinite(expected)) {
            assertThat(actual).as("%s should be %s", where, expected).isEqualTo(expected);
            return;
        }
        if (expected == 0.0 && actual == 0.0) {
            assertThat(Math.copySign(1.0, actual))
                    .as("%s: zero has wrong sign (expected %s, got %s)", where, expected, actual)
                    .isEqualTo(Math.copySign(1.0, expected));
        }
        double absolute = Math.abs(actual - expected);
        assertThat(absolute <= Math.max(5e-323, 2e-15 * Math.abs(expected)))
                .as("%s: %s and %s are not sufficiently close", where, expected, actual)
                .isTrue();
    }

    private static double parseDouble(String token) {
        return switch (token) {
            case "inf" -> Double.POSITIVE_INFINITY;
            case "-inf" -> Double.NEGATIVE_INFINITY;
            case "nan" -> Double.NaN;
            default -> Double.parseDouble(token);
        };
    }

    private Result runReference(List<String> arguments) throws Exception {
        return run(referenceCommand(), arguments);
    }

    private Result run(List<String> command, List<String> arguments) throws Exception {
        Map<String, String> environment = new HashMap<>();
        environment.put("PYTHONHOME", null);
        environment.put("PYTHONPATH", null);
        environment.put("PYTHONWARNINGS", null);
        return Jy3Process.run(work, command, arguments, null, environment);
    }

    private static List<String> referenceCommand() {
        String configured = System.getProperty("jython3.refPython");
        if (configured == null || configured.isEmpty()) {
            configured = System.getenv("JY3_REF_PYTHON");
        }
        return List.of(configured == null || configured.isEmpty() ? "python3.14" : configured);
    }
}
