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
 * {@code _suggestions} has no table to drift, so the check is the chooser itself against CPython.
 *
 * <p>The module's body is {@code Modules/_suggestions.c}; the ranking it calls is
 * {@code Python/suggestions.c}, already ported as {@link org.python.core.Suggestions#closest} for
 * tracebacks. The program below runs the same candidate/item pairs through both interpreters and
 * prints the answer for each, including the empty candidate list, the 750-name refusal, the
 * UTF-8-byte length limit and the non-ASCII spelling. Any change to the chooser or to the wrapper's
 * type checks shows up as a line that no longer matches the reference.
 */
class SuggestionsModuleTest {

    @TempDir
    Path work;

    @Test
    void theChooserMatchesTheReferenceOnEveryCase() throws Exception {
        String program = String.join("\n",
                "import _suggestions",
                "cases = [",
                "    ([], 'a'),",
                "    (['abc', 'abd', 'xyz'], 'abd'),",
                "    (['abc', 'abd', 'xyz'], 'abx'),",
                "    (['matching'], 'maching'),",
                "    (['matching'], 'zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz'),",
                "    (['foo', 'Foo'], 'FOO'),",
                "    (['\\u00e9\\u00e9\\u00e9', 'eee'], '\\u00e9\\u00e9f'),",
                "    (['x' * 40, 'x' * 41], 'x' * 45),",
                "    (['abc'], ''),",
                "    (['name%d' % i for i in range(749)], 'name1'),",
                "    (['name%d' % i for i in range(750)], 'name1'),",
                "]",
                "for candidates, item in cases:",
                "    print(len(candidates), repr(_suggestions._generate_suggestions(candidates, item)))",
                "for call in (\"_suggestions._generate_suggestions([], 1)\",",
                "             \"_suggestions._generate_suggestions((), 'a')\",",
                "             \"_suggestions._generate_suggestions([1], 'a')\",",
                "             \"_suggestions._generate_suggestions([], 'a', 1)\",",
                "             \"_suggestions._generate_suggestions([], item='a')\"):",
                "    try:",
                "        eval(call)",
                "    except TypeError as error:",
                "        print(type(error).__name__, str(error))",
                "    else:",
                "        print('no error')");

        Result reference = runReference(List.of("-c", program));
        Result jy3 = run(Jy3Process.jy3Command(), List.of("-c", program));

        assertThat(reference.exit()).isZero();
        assertThat(jy3.exit()).isZero();
        assertThat(jy3.err()).isEmpty();
        assertThat(jy3.out()).isEqualTo(reference.out());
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
