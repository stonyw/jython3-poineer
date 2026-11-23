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
 * The {@code _bisect} boundaries {@code test_bisect} does not reach, checked against the reference.
 *
 * <p>Two behaviours here are invisible to the standard suite: {@code insort} clamps the index it gets
 * from a search whose {@code lo} is past the end ({@code lo > hi} is legal, and the insert appends),
 * and the slow path is a real {@code getattr(a, "insert")}, so a tuple or str that can be searched
 * still refuses with {@code AttributeError} rather than doing nothing. Both were found by running the
 * same script under CPython 3.14.10 and this runtime and diffing the output, so the test keeps the
 * script.
 */
class BisectModuleTest {

    @TempDir
    Path work;

    @Test
    void theUncoveredBoundariesMatchTheReference() throws Exception {
        String program = String.join("\n",
                "import _bisect",
                "from collections import UserList",
                "",
                "def attempt(tag, action):",
                "    try:",
                "        value = action()",
                "    except Exception as error:",
                "        print(tag, 'ERR', type(error).__name__, error)",
                "    else:",
                "        print(tag, 'OK', value)",
                "",
                "base = [0, 1, 2, 2, 2, 5]",
                "",
                "def inserted(name, *args, **kwargs):",
                "    target = list(kwargs.pop('target', base))",
                "    getattr(_bisect, name)(target, *args, **kwargs)",
                "    return target",
                "",
                "attempt('past-end-left', lambda: inserted('insort_left', 5, 7))",
                "attempt('past-end-right', lambda: inserted('insort_right', 5, 7))",
                "attempt('past-end-key', lambda: inserted('insort_left', 5, 7, key=lambda v: -v))",
                "attempt('hi-past-end', lambda: _bisect.bisect_left(base, 5, 0, 8))",
                "attempt('tuple', lambda: _bisect.insort_left((1, 2), 3))",
                "attempt('str', lambda: _bisect.insort_left('ab', 'c'))",
                "attempt('userlist', lambda: inserted('insort_left', 2, target=UserList([1, 3])))",
                "attempt('dict', lambda: _bisect.bisect_left({}, 1))",
                "",
                "class GetItem:",
                "    def __init__(self, values):",
                "        self.values = list(values)",
                "    def __getitem__(self, index):",
                "        return self.values[index]",
                "",
                "class LenOnly:",
                "    def __len__(self):",
                "        return 3",
                "",
                "attempt('getitem-no-len', lambda: _bisect.bisect_left(GetItem([1, 2, 4]), 2))",
                "attempt('len-no-getitem', lambda: _bisect.bisect_left(LenOnly(), 2))");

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
