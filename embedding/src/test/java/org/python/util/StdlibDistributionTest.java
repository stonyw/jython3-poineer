package org.python.util;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.python.util.Jy3Process.Result;

/**
 * The standard library travels with the distribution, and the launcher says where from.
 *
 * <p>{@code sys.prefix} is not a string to invent: the reference derives it from the executable, and
 * {@code PYTHONHOME} overrides it. The installed layout here puts the library under
 * {@code lib/python3.14}, the source-tree layout puts it under {@code Lib}, and both are measured as
 * processes so that {@code sys.path} is the one a program really sees.
 *
 * <p>The strongest case compares against CPython itself: point both runtimes at the same
 * {@code PYTHONHOME} — this installation — and the reference's four prefix strings and its
 * standard-library entry have to come back unchanged. The entries the reference has and this runtime
 * does not (its bytecode zip and its {@code lib-dynload}) are filtered out by name, because their
 * absence is a fact about this runtime rather than a prefix this test is measuring.
 */
class StdlibDistributionTest {

    @TempDir
    Path work;

    @Test
    void theInstallationAnswersWithThePrefixTheReferenceDerives() throws Exception {
        Path prefix = installedPrefix();
        String program = String.join("\n",
                "import sys, os",
                "print(sys.prefix)",
                "print(sys.base_prefix)",
                "print(sys.exec_prefix)",
                "print(sys.base_exec_prefix)",
                "print(os.__file__)",
                "print([p for p in sys.path"
                        + " if not p.endswith('python314.zip')"
                        + " and not p.endswith('lib-dynload')])");

        Map<String, String> environment = Map.of("PYTHONHOME", prefix.toString());
        Result reference =
                Jy3Process.run(work, referenceCommand(), List.of("-c", program), null, environment);
        Result jy3 = run(Jy3Process.jy3Command(), List.of("-c", program), environment);

        assertThat(reference.exit()).isZero();
        assertThat(jy3.exit()).isZero();
        assertThat(jy3.err()).isEmpty();
        assertThat(jy3.out()).isEqualTo(reference.out());
        assertThat(jy3.out()).startsWith(prefix + "\n");
    }

    @Test
    void theSourceTreeLayoutReadsLibBesideTheSettingsFile() throws Exception {
        Path checkout = Path.of(System.getProperty("jy3.root"));
        Path lib = checkout.resolve("Lib");
        assertThat(lib.resolve("os.py")).isRegularFile();

        String program = String.join("\n",
                "import sys, os, json",
                "print(sys.prefix)",
                "print(sys.path)",
                "print(os.__file__)");
        List<String> command = new ArrayList<>(Jy3Process.jy3Command());
        command.add(1, "-Djy3.prefix=" + checkout);
        Result result = run(command, List.of("-c", program), Map.of());

        assertThat(result.exit()).isZero();
        assertThat(result.out())
                .isEqualTo(checkout + "\n"
                        + "['', '" + lib + "']\n"
                        + lib.resolve("os.py") + "\n");
    }

    @Test
    void theInstalledLibraryImportsWithoutTheReferenceInterpreter() throws Exception {
        // `PATH` without a `python3.14` is the gap this milestone closes: the modules have to come
        // from the installation, and the native front end has to compile them without a subprocess.
        Map<String, String> environment = new HashMap<>();
        environment.put("PATH", "/usr/bin:/bin");
        environment.put("JY3_REF_PYTHON", null);
        environment.put("JY3_COMPILER", null);
        Result result =
                run(
                        Jy3Process.jy3CommandNative(),
                        List.of(
                                "-c",
                                "import os, json, pathlib, dataclasses, asyncio, sys;"
                                        + " print('ok'); print(os.__file__)"),
                        environment);

        assertThat(result.exit()).isZero();
        assertThat(result.err()).isEmpty();
        assertThat(result.out())
                .isEqualTo("ok\n" + installedPrefix().resolve("lib/python3.14/os.py") + "\n");
    }

    @Test
    void pythonHomeNamesThePrefixAndEKeepsItOut() throws Exception {
        Path home = fakeHome();
        String program = String.join("\n",
                "import sys, zz_probe",
                "print(sys.prefix)",
                "print(zz_probe.VALUE)",
                "print(sys.path)");
        Map<String, String> environment = Map.of("PYTHONHOME", home.toString());

        Result honoured = run(Jy3Process.jy3Command(), List.of("-c", program), environment);

        assertThat(honoured.exit()).isZero();
        assertThat(honoured.out())
                .contains(home + "\n7\n")
                .contains(home.resolve("lib/python3.14").toString())
                .contains(home.resolve("lib/python3.14/site-packages").toString());

        Result ignored =
                run(
                        Jy3Process.jy3Command(),
                        List.of("-E", "-c", "import sys; print(sys.prefix); print(sys.path)"),
                        environment);

        assertThat(ignored.exit()).isZero();
        assertThat(ignored.out())
                .startsWith(installedPrefix() + "\n")
                .doesNotContain(home.toString());
    }

    @Test
    void eAndIDropTheEnvironmentAndIAlsoDropsTheFirstEntry() throws Exception {
        String path = work.resolve("extra").toString();
        Map<String, String> environment =
                Map.of("PYTHONPATH", path, "PYTHONWARNINGS", "always");

        Result ordinary =
                run(
                        Jy3Process.jy3Command(),
                        List.of("-c", "import sys; print(sys.path); print(sys.warnoptions)"),
                        environment);
        assertThat(ordinary.exit()).isZero();
        assertThat(ordinary.out()).contains(path).contains("['always']");

        Result e =
                run(
                        Jy3Process.jy3Command(),
                        List.of(
                                "-E",
                                "-c",
                                "import sys; print(sys.path); print(sys.warnoptions);"
                                        + " print(sys.flags.ignore_environment)"),
                        environment);
        assertThat(e.exit()).isZero();
        assertThat(e.out()).doesNotContain(path).doesNotContain("always").endsWith("1\n");

        Result i =
                run(
                        Jy3Process.jy3Command(),
                        List.of(
                                "-I",
                                "-c",
                                "import sys; print(sys.path);"
                                        + " print(sys.flags.isolated, sys.flags.ignore_environment)"),
                        environment);
        assertThat(i.exit()).isZero();
        assertThat(i.out())
                .startsWith("['" + installedPrefix().resolve("lib/python3.14") + "']\n")
                .endsWith("1 1\n");
    }

    @Test
    void sKeepsSitePackagesOut() throws Exception {
        Path home = fakeHome();
        String program = "import sys; print(sys.path)";
        Map<String, String> environment = Map.of("PYTHONHOME", home.toString());

        Result withSite = run(Jy3Process.jy3Command(), List.of("-c", program), environment);
        Result withoutSite = run(Jy3Process.jy3Command(), List.of("-S", "-c", program), environment);

        assertThat(withSite.out()).contains(home.resolve("lib/python3.14/site-packages").toString());
        assertThat(withoutSite.out())
                .contains(home.resolve("lib/python3.14").toString())
                .doesNotContain("site-packages");
    }

    /**
     * A prefix with the launcher's landmark and one probe module of its own.
     *
     * <p>{@code os.py} is what makes the directory an installation to the launcher, and the probe is
     * what proves an import really came from the prefix the variable named. A probe cannot be
     * mistaken for something the installation already had.
     */
    private Path fakeHome() throws Exception {
        Path stdlib = work.resolve("home/lib/python3.14");
        Files.createDirectories(stdlib.resolve("site-packages"));
        Files.copy(installedPrefix().resolve("lib/python3.14/os.py"), stdlib.resolve("os.py"));
        Files.writeString(stdlib.resolve("zz_probe.py"), "VALUE = 7\n");
        return work.resolve("home");
    }

    private Result run(List<String> command, List<String> arguments, Map<String, String> environment)
            throws Exception {
        Map<String, String> variables = new HashMap<>();
        // The test process may itself be run under a `PYTHONHOME` or `PYTHONPATH`; every case names
        // the environment it measures.
        variables.put("PYTHONHOME", null);
        variables.put("PYTHONPATH", null);
        variables.put("PYTHONWARNINGS", null);
        variables.putAll(environment);
        return Jy3Process.run(work, command, arguments, null, variables);
    }

    private static Path installedPrefix() {
        String launcher = System.getProperty("jy3.launcher");
        assertThat(launcher).as("jy3.launcher").isNotBlank();
        return Path.of(launcher).getParent().getParent();
    }

    private static List<String> referenceCommand() {
        String configured = System.getProperty("jython3.refPython");
        if (configured == null || configured.isEmpty()) {
            configured = System.getenv("JY3_REF_PYTHON");
        }
        return List.of(configured == null || configured.isEmpty() ? "python3.14" : configured);
    }
}
