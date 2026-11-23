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
 * {@code _sysconfig} is only two build flags, and neither is a table to go stale.
 *
 * <p>The C module answers {@code Py_GIL_DISABLED} and {@code Py_DEBUG} from the macros it was
 * compiled with ({@code Modules/_sysconfig.c}); this runtime's {@link org.python.core.SysconfigModule}
 * answers the same two values from one pair of constants. The test therefore measures two things the
 * implementation cannot fake independently: the dictionary has to match CPython's byte for byte, and
 * each value has to agree with the runtime's Python-level {@code sysconfig.get_config_var} — so a
 * debug or free-threaded build that forgets to update the constants fails here rather than
 * disagreeing with {@code sysconfig} in silence.
 */
class SysconfigModuleTest {

    @TempDir
    Path work;

    @Test
    void theBuildFlagsMatchTheReferenceAndTheSysconfigView() throws Exception {
        String program = String.join("\n",
                "import _sysconfig, sysconfig",
                "variables = _sysconfig.config_vars()",
                "print(sorted(variables.items()))",
                "for key in sorted(variables):",
                "    other = sysconfig.get_config_var(key)",
                "    assert variables[key] == other, (key, variables[key], other)",
                "print('consistent')");

        Result reference = runReference(List.of("-c", program));
        Result jy3 = run(Jy3Process.jy3Command(), List.of("-c", program));

        assertThat(reference.exit()).isZero();
        assertThat(jy3.exit()).isZero();
        assertThat(jy3.err()).isEmpty();
        assertThat(jy3.out()).isEqualTo(reference.out());
        assertThat(jy3.out()).endsWith("consistent\n");
    }

    @Test
    void theCallRefusesArgumentsTheWayTheReferenceDoes() throws Exception {
        String program = String.join("\n",
                "import _sysconfig",
                "for call in ('_sysconfig.config_vars(1)', '_sysconfig.config_vars(x=1)'):",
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
