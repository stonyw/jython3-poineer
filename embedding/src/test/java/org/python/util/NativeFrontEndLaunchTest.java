package org.python.util;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.python.util.Jy3Process.Result;

/**
 * M5.1 slice 10: the launcher's two remaining program forms, run with the native front end.
 *
 * <p>{@code -m} and the prompt are the places where the launcher itself compiles rather than handing
 * a file to an import. Both now go through the runtime's installed compiler, so the same binary can
 * be measured on either front end — these two tests pass {@code -Djy3.compiler=native} and compare
 * against the reference interpreter on the same session, which is what makes the "offline" part of
 * the milestone's criterion mean something: no {@code python3.14} is asked to compile anything.
 *
 * <p>The prompt comparison is on stdout and the exit status. The reference writes its {@code >>> }
 * prompts and the traceback of an error it recovers from to stderr, and this launcher writes no
 * prompt at all, so comparing stderr would compare a line editor with its absence. The values the
 * session produced, and that it kept producing them after the error, are the observable under test.
 *
 * <p>M5.3 made this front end the launcher's default, so {@link Jy3Process#jy3Command()} measures it
 * too. The launcher tests at the end pin the availability-based assembly itself: the default needs
 * no reference interpreter, an explicit {@code stage-a} is where {@code CompilerUnavailable}
 * belongs, a class path with neither front end says so in one line, and Stage A's jar can be taken
 * out of the default while an explicit {@code stage-a} then reports the missing jar in one line.
 */
class NativeFrontEndLaunchTest {

    /** Where the reference keeps the pure-Python standard library, which {@code runpy} lives in. */
    private static final String REFERENCE_STDLIB =
            "/opt/homebrew/Cellar/python@3.14/3.14.10/Frameworks/Python.framework/Versions/3.14/lib/python3.14";

    @TempDir
    Path work;

    @Test
    void thePromptRunsBlocksAndKeepsGoingAfterAnError() throws Exception {
        String session = String.join("\n", List.of(
                "1 + 1",
                "if True:",
                "    2 + 2",
                "",
                "class CM:",
                "    def __enter__(self):",
                "        print('enter')",
                "        return self",
                "    def __exit__(self, *exc):",
                "        print('exit')",
                "",
                "with CM():",
                "    print('body')",
                "",
                "def gen(n):",
                "    for i in range(n):",
                "        yield i",
                "",
                "list(gen(3))",
                "1 / 0",
                "'still here'",
                "try:",
                "    1 / 0",
                "except ZeroDivisionError:",
                "    print('caught')",
                "",
                "match 2:",
                "    case 2:",
                "        print('two')",
                ""));

        List<String> arguments = List.of("-q", "-i", "-c", "pass");
        Result reference = Jy3Process.run(work, cpythonCommand(), arguments, session);
        Result native314 = Jy3Process.run(work, Jy3Process.jy3CommandNative(), arguments, session);

        assertThat(native314.exit()).as("prompt exit").isEqualTo(reference.exit());
        assertThat(native314.out()).as("prompt stdout").isEqualTo(reference.out());
    }

    @Test
    void mFindsAModuleAndAPackagesMain() throws Exception {
        Files.writeString(work.resolve("nativemod.py"), String.join("\n", List.of(
                "import sys",
                "print(__name__, __spec__.name)",
                "print(__file__.endswith('nativemod.py'))",
                "print(sys.argv[1:])",
                "")));
        Path pkg = Files.createDirectory(work.resolve("pkg"));
        Files.writeString(pkg.resolve("__init__.py"), "");
        Files.writeString(pkg.resolve("__main__.py"), String.join("\n", List.of(
                "import sys",
                "print(__name__, __spec__.name)",
                "print(__file__.endswith('__main__.py'))",
                "print(sys.argv)",
                "")));

        Map<String, String> environment = Map.of(
                "PYTHONPATH", work + File.pathSeparator + REFERENCE_STDLIB);
        List<List<String>> runs = List.of(
                List.of("-q", "-m", "nativemod", "a", "b"),
                List.of("-q", "-m", "pkg"));
        for (List<String> arguments : runs) {
            Result reference = Jy3Process.run(work, cpythonCommand(), arguments, null, environment);
            Result native314 = Jy3Process.run(
                    work, Jy3Process.jy3CommandNative(), arguments, null, environment);

            assertThat(native314.exit()).as("%s exit", arguments).isEqualTo(reference.exit());
            assertThat(native314.out()).as("%s stdout", arguments).isEqualTo(reference.out());
            assertThat(native314.err()).as("%s stderr", arguments).isEqualTo(reference.err());
        }
    }

    @Test
    void aCompilerNameThisBuildDoesNotHaveIsRefused() throws Exception {
        List<String> command = new ArrayList<>(Jy3Process.jy3Command());
        command.add(command.indexOf("-cp"), "-Djy3.compiler=pegen");

        Result result = Jy3Process.run(work, command, List.of("-c", "print('ran')"), null);

        assertThat(result.exit()).isEqualTo(2);
        assertThat(result.out()).isEmpty();
        assertThat(result.err()).contains("unknown compiler 'pegen'");
    }

    @Test
    void theDefaultLauncherRunsWithoutAReferenceInterpreter() throws Exception {
        // No -D at all: this is the binary as installed, and the reference interpreter is pointed at
        // a path that does not exist so that only a front end needing no subprocess can pass.
        Result result = Jy3Process.run(
                work,
                Jy3Process.jy3Command(),
                List.of("-c", "print(1 + 1)"),
                null,
                withoutReferenceInterpreter());

        assertThat(result.exit()).as(result.err()).isZero();
        assertThat(result.out()).isEqualTo("2\n");
        assertThat(result.err()).isEmpty();
    }

    @Test
    void stageANamedExplicitlyStillReportsCompilerUnavailable() throws Exception {
        List<String> command = new ArrayList<>(Jy3Process.jy3Command());
        command.add(command.indexOf("-cp"), "-Djy3.compiler=stage-a");

        Result result = Jy3Process.run(
                work,
                command,
                List.of("-c", "print('ran')"),
                null,
                withoutReferenceInterpreter());

        // Criterion 5: the explicit choice is the only place this report belongs.
        assertThat(result.exit()).isEqualTo(70);
        assertThat(result.out()).isEmpty();
        assertThat(result.err())
                .startsWith("jy3: cannot run '/nonexistent/python3.14' as the Stage A compiler")
                .contains("Install CPython 3.14");
    }

    @Test
    void withoutEitherFrontEndTheDefaultSaysSoInOneLine() throws Exception {
        Result result = Jy3Process.run(
                work,
                commandWithout("front-native314"),
                List.of("-c", "print('ran')"),
                null,
                withoutReferenceInterpreter());

        assertThat(result.exit()).isEqualTo(70);
        assertThat(result.out()).isEmpty();
        assertThat(result.err())
                .startsWith("jy3: no source compiler is available:")
                .contains("front-native314")
                .contains("/nonexistent/python3.14");
        assertThat(result.err().strip()).doesNotContain("\n");
    }

    @Test
    void theDefaultRunsWithTheStageAJarTakenOut() throws Exception {
        // M5.3 slice 4: Stage A is optional. Nothing on the default path may name its classes, so a
        // class path that leaves the jar out still answers with the native front end.
        Result result = Jy3Process.run(
                work,
                commandWithout("front-cpython314"),
                List.of("-c", "print(1 + 1)"),
                null,
                withoutReferenceInterpreter());

        assertThat(result.exit()).as(result.err()).isZero();
        assertThat(result.out()).isEqualTo("2\n");
        assertThat(result.err()).isEmpty();
    }

    @Test
    void stageANamedExplicitlyWithoutItsJarSaysItIsMissing() throws Exception {
        List<String> command = commandWithout("front-cpython314");
        command.add(command.indexOf("-cp"), "-Djy3.compiler=stage-a");

        Result result = Jy3Process.run(
                work, command, List.of("-c", "print('ran')"), null, withoutReferenceInterpreter());

        assertThat(result.exit()).isEqualTo(70);
        assertThat(result.out()).isEmpty();
        assertThat(result.err())
                .isEqualTo("jy3: the Stage A front end is not on this classpath:"
                        + " front-cpython314 is missing, and `jy3.compiler=stage-a` needs it\n");
    }

    private static Map<String, String> withoutReferenceInterpreter() {
        Map<String, String> environment = new HashMap<>();
        environment.put("JY3_COMPILER", null);
        environment.put("JY3_REF_PYTHON", "/nonexistent/python3.14");
        environment.put("PYTHONPATH", null);
        environment.put("PYTHONHOME", null);
        return environment;
    }

    /** The launcher's class path with one module's jar taken out, so the rest must answer. */
    private static List<String> commandWithout(String module) {
        List<String> command = new ArrayList<>(Jy3Process.jy3Command());
        int classpath = command.indexOf("-cp");
        command.set(classpath + 1, Arrays.stream(command.get(classpath + 1).split(File.pathSeparator))
                .filter(entry -> !entry.contains(module))
                .collect(Collectors.joining(File.pathSeparator)));
        return command;
    }

    private static List<String> cpythonCommand() {
        String configured = System.getProperty("jython3.refPython");
        if (configured == null || configured.isEmpty()) {
            configured = System.getenv("JY3_REF_PYTHON");
        }
        return List.of(configured == null || configured.isEmpty() ? "python3.14" : configured);
    }
}
