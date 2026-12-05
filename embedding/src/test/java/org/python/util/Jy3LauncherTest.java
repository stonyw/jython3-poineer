package org.python.util;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.python.util.Jy3Process.Result;

/**
 * M1's done criterion, measured rather than declared: the same source, run by CPython 3.14 and by
 * {@code jy3}, answers the same way.
 *
 * <p>Every comparison here is against the reference interpreter that also compiled the source, so a
 * divergence is either the runtime's or the reference's, never a stale expectation somebody wrote
 * down in 2026. That is the whole value of a differential test and the reason these run the launcher
 * as a process: {@code print} reaches the OS descriptor, which is what a user sees.
 *
 * <p>One case compares less than the whole stream on purpose: a usage error is matched on its exit status
 * and on the tail of its message, because the program's own name and the working directory are both in
 * the sentence. Everything else is compared byte for byte, the report an uncaught exception leaves on
 * stderr included — that report is M3 slice 9's, and since slice 99 the reference's own report, anchors
 * and all, is what it is held against.
 */
class Jy3LauncherTest {

    @TempDir
    Path work;

    @Test
    void helloWorldPrintsExactlyWhatCpythonPrints() throws Exception {
        Path script = write("hello.py", resource("m1/hello.py"));

        Result reference = cpython(script);
        Result jy3 = jy3(script);

        assertThat(jy3.out()).isEqualTo(reference.out());
        assertThat(jy3.out()).contains("hello world");
        assertThat(jy3.exit()).isEqualTo(reference.exit());
        assertThat(jy3.err()).isEmpty();
    }

    @Test
    void arithmeticAndControlFlowAgreeOverARangeOfValues() throws Exception {
        Path script = write("numbers.py", """
                for n in range(1, 40):
                    print(n, n * n, 2 ** n, n // 7, n % 7, -n, abs(-n))
                total = 0
                i = 0
                while i < 1000:
                    total += i
                    i += 1
                print("while:", total)
                print("big:", 2 ** 200 + 1, (10 ** 30) // 7, (10 ** 30) % 7)
                print("floats:", 1 / 3, 7 / 2, -7 / 2, 7 // 2, -7 // 2, 2.5 ** 0.5)
                print("bools:", True + True, False == 0, 1 < 2 <= 2 < 3, not 0)
                """);

        assertThat(jy3(script).out()).isEqualTo(cpython(script).out());
    }

    @Test
    void functionCallsAgreeOnReturnValuesAndArguments() throws Exception {
        Path script = write("calls.py", """
                def varargs(a, *rest, **keywords):
                    return (a, rest, tuple(sorted(keywords)))

                def defaults(x, y=2, *, z=3):
                    return x - y * z

                def fib(n):
                    return n if n < 2 else fib(n - 1) + fib(n - 2)

                def make(n):
                    def add(other):
                        return other + n
                    return add

                print(varargs(1, 2, 3, key="v", other=9))
                print(defaults(100), defaults(100, 5), defaults(100, y=5, z=1))
                print(fib(15))
                print(make(3)(4), make(0)(0))
                packed = [1, 2]
                print(defaults(*packed), varargs(*[1], **{"k": 2}))
                print(list(map(abs, [-1, 2, -3])), list(filter(lambda v: v % 2, range(8))))
                print(sorted([defaults(i) for i in range(3)]))
                print("a", "b", sep="|", end="!\\n")
                """);

        assertThat(jy3(script).out()).isEqualTo(cpython(script).out());
    }

    @Test
    void stringsAndContainersPrintAsCPythonPrintsThem() throws Exception {
        Path script = write("containers.py", """
                text = "Hello, World"
                print(text.upper(), text.split(", ")[1], "%-10s|" % text[:5], f"{len(text)=}")
                print("-".join(text.split()))
                listing = [1, [2, {"three": ("four", b"bytes")}]]
                print(listing, listing[1][0], listing[1][1], listing[1][2][::-1][:1])
                del listing[0]
                print(listing, len(listing), 1 in listing, {3, 1, 2}, {"a": 1} | {"b": 2})
                print(tuple(sorted("banana", key=str.lower)), list(enumerate("abc", 3)))
                print({x: x * x for x in range(4)}, sorted({x for x in "aabcc"}))
                """);

        assertThat(jy3(script).out()).isEqualTo(cpython(script).out());
    }

    @Test
    void rangeArithmeticAgreesAtTheBoundaries() throws Exception {
        Path script = write("ranges.py", """
                for spec in [(0,), (1,), (5, 5), (3, 10), (10, 0, -2), (0, 10, 3), (1, 10, 3),
                             (-5, 5, 2), (10, 10, 2), (0, -3, -1), (2 ** 62, 2 ** 62 + 3),
                             (0, 2 ** 70, 2 ** 69)]:
                    r = range(*spec)
                    print(spec, len(r), r[0] if len(r) else "-", r[-1] if len(r) else "-",
                          list(r)[:4], 7 in r, -1 in r, r == range(*spec), str(r))
                """);

        assertThat(jy3(script).out()).isEqualTo(cpython(script).out());
    }

    /**
     * The language surface M1 claims, one file per area, under {@code src/test/resources/m1/corpus}.
     *
     * <p>Each case is a script rather than a Java assertion so that growing M1 means adding a file,
     * not inventing an expectation. Nothing here needs a class body or a generator: {@code class} and a
     * bare {@code (x for x in y)} belong to later M3 slices, and so does {@code try}, whose catching is
     * measured by the corpus below. {@code int.to_bytes} is a further slice still.
     */
    private static final List<String> CORPUS =
            List.of(
                    "01_int_arithmetic.py",
                    "02_float_arithmetic.py",
                    "03_comparison.py",
                    "04_control_flow.py",
                    "05_functions.py",
                    "06_closures.py",
                    "07_strings.py",
                    "08_containers.py",
                    "09_slices_and_range.py",
                    "10_builtins_and_sys.py");

    @ParameterizedTest(name = "{0}")
    @MethodSource("corpus")
    void aCorpusScriptAnswersExactlyAsCpythonAnswers(String scriptName) throws Exception {
        answersExactlyAsCpython("m1/corpus", scriptName);
    }

    private static List<String> corpus() {
        return CORPUS;
    }

    /**
     * M3's language surface, one file per area, under {@code src/test/resources/m3/corpus}.
     *
     * <p>The same rule as M1's corpus: no expectation is written down, the reference interpreter that
     * compiled the script also answers it. Each script here ends on its own two feet; the ones that end on
     * an escaped exception live beside them in {@code m3/uncaught}, where the report is the thing being
     * compared. Nothing here prints a value whose {@code repr} carries an address, which is the one thing
     * the two interpreters can never agree on.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("m3Corpus")
    void anM3CorpusScriptAnswersExactlyAsCpythonAnswers(String scriptName) throws Exception {
        answersExactlyAsCpython("m3/corpus", scriptName);
    }

    /**
     * Slice 105's corpus script, whose two fixtures it now writes itself.
     *
     * <p>The names are removed before each interpreter starts, because a script cannot delete them —
     * this runtime has no {@code os} module. The text fixture carries all three endings and the binary
     * one carries an octet that is not UTF-8, which is what the translation and the descriptor layer
     * are asked about.
     */
    @Test
    void anOpenScriptAnswersExactlyAsCpythonAnswers() throws Exception {
        answersExactlyAsCpythonCleaning(
                "m3/corpus", "174_open.py", "open_text.txt", "open_bin.dat");
    }

    /**
     * Slice 106's corpus script: every writing mode, plus the layers under it.
     *
     * <p>The list is longer for two reasons. A script creates many files, and {@code x} asks whether a
     * name exists, so the leftovers of the reference run would change the answer the second run gets;
     * they are therefore removed before each interpreter starts and before the comparison.
     */
    @Test
    void anOpenWriteScriptAnswersExactlyAsCpythonAnswers() throws Exception {
        answersExactlyAsCpythonCleaning(
                "m3/corpus",
                "175_open_write.py",
                "w_text.txt",
                "x_text.txt",
                "dup_x.bin",
                "lines.txt",
                "w_bin.bin",
                "seed_r.bin",
                "seed_a.bin",
                "seed_w.bin",
                "brand.bin",
                "bare.bin",
                "lined.txt",
                "sized.txt",
                "latin.txt",
                "utf8.txt",
                "ascii.txt",
                "nl_default.txt",
                "nl_keep.txt",
                "nl_lf.txt",
                "nl_cr.txt",
                "nl_crlf.txt",
                "closed.bin",
                "closed.txt",
                "pairs.txt");
    }

    /** The module the M4 corpus asks a path finder to find, before anything imports it. */
    private static final String M4_HELPER = """
            VALUE = "helper"
            """;

    /** The package beside it, whose {@code __path__} is the directory the finder searched. */
    private static final String M4_PACKAGE = """
            VALUE = "package"
            NAME = "pkg-name"
            """;

    /** A plain submodule, reached both by a dotted import and by a from-import that has no attribute. */
    private static final String M4_SIBLING = """
            VALUE = "sibling"
            """;

    /** A module inside the package, written the way the compiler writes a relative import. */
    private static final String M4_RELATIVE = """
            from . import sibling
            from .sibling import VALUE as SIBLING_VALUE
            VALUE = "relative"
            """;

    /** A subpackage, whose own code records that both it and its parent are already in sys.modules. */
    private static final String M4_SUBPACKAGE = """
            import sys
            PARENT_IN_MODULES = "pkg" in sys.modules
            SELF_IN_MODULES = __name__ in sys.modules
            VALUE = "sub"
            """;

    /** A package whose {@code __all__} names submodules, so a star-import has to load them. */
    private static final String M4_ALL_PACKAGE = """
            __all__ = ["one", "two"]
            """;

    private static final String M4_ONE = """
            VALUE = 1
            """;

    private static final String M4_TWO = """
            VALUE = 2
            """;

    /** A package whose {@code __all__} holds something that is not a string. */
    private static final String M4_BAD_ALL = """
            __all__ = ["ok", 1]
            """;

    /** A package whose body records when it ran, so its child can prove the order. */
    private static final String M4_ORDER_PACKAGE = """
            ORDER = ["init"]
            """;

    /** The child that appends to that record while its own module body runs. */
    private static final String M4_ORDER_LEAF = """
            import orderpkg
            orderpkg.ORDER.append("leaf")
            """;

    /** A package that counts its own executions, so a second import can prove it never reran. */
    private static final String M4_ONCE_PACKAGE = """
            RUNS = 0
            RUNS += 1
            """;

    /** A package body that reads the names the import system filled in before it ran. */
    private static final String M4_INIT_PACKAGE = """
            import sys

            print("init-sees:", __name__, repr(__package__), __spec__.name)
            print("init-file:", __file__.endswith("/initpkg/__init__.py"))
            print("init-path:", type(__path__).__name__, __path__[0].endswith("/initpkg"))
            print("init-filed:", __name__ in sys.modules)
            VALUE = "init"
            """;

    /** A plain module of that package, printing the same names from inside its own body. */
    private static final String M4_INIT_CHILD = """
            print("child-sees:", __name__, repr(__package__), __spec__.name)
            print("child-file:", __file__.endswith("/initpkg/child.py"))
            print("child-path:", "__path__" in globals())
            """;

    /** A package that imports one of its own submodules while it is being loaded. */
    private static final String M4_SELF_PACKAGE = """
            from . import helper

            VALUE = helper.VALUE
            """;

    private static final String M4_SELF_HELPER = """
            VALUE = "self-helper"
            """;

    /** A package that loads, with a subpackage beside it whose own body raises. */
    private static final String M4_BAD_PARENT = """
            PARENT = "ok"
            """;

    private static final String M4_BAD_CHILD = """
            raise KeyError("bad child")
            """;

    /** A package whose own body raises, so the import that asked for it leaves no entry. */
    private static final String M4_BAD_PACKAGE = """
            raise ValueError("bad package")
            """;

    private static final String M4_BAD_MODULE = """
            raise RuntimeError("bad submodule")
            """;

    /** A name both spelled as a package and written as a file beside it: the package wins. */
    private static final String M4_DUPE_MODULE = """
            KIND = "module"
            """;

    private static final String M4_DUPE_PACKAGE = """
            KIND = "package"
            """;

    /** The middle package the corpus reaches its leaf module through. */
    private static final String M4_DEEP_PACKAGE = """
            VALUE = "deep"
            """;

    private static final String M4_DEEP_MODULE = """
            VALUE = "mod"
            """;

    /** A module two levels down whose relative imports climb to the package above. */
    private static final String M4_SUB_INNER = """
            from .. import sibling
            from ..sibling import VALUE as SIBLING_VALUE

            VALUE = "inner"
            """;

    /** A module in a directory only reachable once the package's {@code __path__} is extended. */
    private static final String M4_EXTRA_MODULE = """
            VALUE = "extra"
            """;

    /** A plain module that slice 110's script builds a spec and a module from by hand. */
    private static final String M4_LOOSE_MODULE = """
            VALUE = "loose"
            """;

    /** A module that counts its own executions, so a reload can prove the body ran again. */
    private static final String M4_COUNTER_MODULE = """
            RUNS = globals().get("RUNS", 0) + 1
            """;

    /** One portion of the namespace package: the same directory name under two path entries. */
    private static final String M4_NS_ONE = """
            VALUE = "a-one"
            """;

    /** The other portion, which only {@code nsb} holds. */
    private static final String M4_NS_TWO = """
            VALUE = "b-two"
            """;

    /** A regular file that is not an archive, so {@code zipimporter} names it in its refusal. */
    private static final String M4_LOOSE_TEXT = """
            not an archive
            """;

    /**
     * M4's import slices, under {@code src/test/resources/m4/corpus}.
     *
     * <p>The fixtures are written beside each script because a path finder needs a path to find: a plain
     * module, a package with a module and a subpackage, two packages that publish names through
     * {@code __all__}, and from slice 109 the packages the fifth script reads the package object itself
     * from — one that counts its executions, one whose body prints the names it was handed before it
     * ran, one that imports its own submodule, one whose child raises, and one reached only through a
     * directory appended to {@code __path__}. Both interpreters see the same files and the same directory
     * as {@code sys.path[0]}. The last three are not about imports: they are the two gaps slice 112 took
     * out of the deferred criteria, the three descriptor builtins as bases and {@code sys.implementation},
     * and slice 115's PEP 604 unions, which are what turns {@code type | type} from a refusal into a value.
     * Slice 116 adds the first standard-library module written in Python this runtime imports whole:
     * {@code reprlib}, over the two extension modules it opens with, {@code itertools} and {@code _thread}.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("m4Corpus")
    void anM4CorpusScriptAnswersExactlyAsCpythonAnswers(String scriptName) throws Exception {
        write("helper.py", M4_HELPER);
        Files.createDirectories(work.resolve("pkg"));
        write("pkg/__init__.py", M4_PACKAGE);
        write("pkg/sibling.py", M4_SIBLING);
        write("pkg/rel.py", M4_RELATIVE);
        Files.createDirectories(work.resolve("pkg/sub"));
        write("pkg/sub/__init__.py", M4_SUBPACKAGE);
        Files.createDirectories(work.resolve("pkall"));
        write("pkall/__init__.py", M4_ALL_PACKAGE);
        write("pkall/one.py", M4_ONE);
        write("pkall/two.py", M4_TWO);
        Files.createDirectories(work.resolve("pkbad"));
        write("pkbad/__init__.py", M4_BAD_ALL);

        Files.createDirectories(work.resolve("pkg/deep"));
        write("pkg/deep/__init__.py", M4_DEEP_PACKAGE);
        write("pkg/deep/mod.py", M4_DEEP_MODULE);
        write("pkg/dupe.py", M4_DUPE_MODULE);
        Files.createDirectories(work.resolve("pkg/dupe"));
        write("pkg/dupe/__init__.py", M4_DUPE_PACKAGE);
        write("pkg/bad.py", M4_BAD_MODULE);
        write("pkg/sub/inner.py", M4_SUB_INNER);
        Files.createDirectories(work.resolve("orderpkg"));
        write("orderpkg/__init__.py", M4_ORDER_PACKAGE);
        write("orderpkg/leaf.py", M4_ORDER_LEAF);
        Files.createDirectories(work.resolve("oncepkg"));
        write("oncepkg/__init__.py", M4_ONCE_PACKAGE);
        Files.createDirectories(work.resolve("initpkg"));
        write("initpkg/__init__.py", M4_INIT_PACKAGE);
        write("initpkg/child.py", M4_INIT_CHILD);
        Files.createDirectories(work.resolve("selfpkg"));
        write("selfpkg/__init__.py", M4_SELF_PACKAGE);
        write("selfpkg/helper.py", M4_SELF_HELPER);
        Files.createDirectories(work.resolve("badparent/child"));
        write("badparent/__init__.py", M4_BAD_PARENT);
        write("badparent/child/__init__.py", M4_BAD_CHILD);
        Files.createDirectories(work.resolve("badpkg"));
        write("badpkg/__init__.py", M4_BAD_PACKAGE);
        Files.createDirectories(work.resolve("extra"));
        write("extra/extra.py", M4_EXTRA_MODULE);
        write("loose.py", M4_LOOSE_MODULE);
        write("counter.py", M4_COUNTER_MODULE);
        Files.createDirectories(work.resolve("nsa/ns_pkg"));
        write("nsa/ns_pkg/one.py", M4_NS_ONE);
        Files.createDirectories(work.resolve("nsb/ns_pkg"));
        write("nsb/ns_pkg/two.py", M4_NS_TWO);
        write("loose.txt", M4_LOOSE_TEXT);

        answersExactlyAsCpython("m4/corpus", scriptName);
    }

    private static List<String> m4Corpus() {
        return List.of(
                "01_the_foundation.py",
                "02_the_path_finder.py",
                "03_the_import_builtin.py",
                "04_from_imports.py",
                "05_the_package_object.py",
                "06_importlib.py",
                "07_module_metadata.py",
                "08_descriptor_subclasses.py",
                "09_sys_implementation.py",
                "10_io_module.py",
                "11_types_module.py",
                "12_weakref_module.py",
                "13_union_types.py",
                "14_stdlib_reprlib.py",
                "15_stdlib_struct_base64.py",
                "16_dict_subclasses.py",
                "17_enum_types.py",
                "18_stdlib_codecs_errno_math_time.py",
                "19_tuple_subclasses.py",
                "20_codecs_errors.py",
                "21_re.py",
                "22_contextvars.py",
                "23_translate_object.py",
                "24_namespace_machinery.py");
    }

    /**
     * M6-a slice 1: the smallest {@code async def} and {@code await}, without an event loop.
     *
     * <p>The same rule as the corpora above: the reference interpreter that compiled each script also
     * answers it. What these two files pin is what a program can observe of a coroutine it drives
     * itself — the code flags, the object's type and state, suspension through {@code __await__}, the
     * value a finished coroutine carries out, and the refusals for a misused or non-awaitable value.
     * Nothing here prints a bare address, which is the one thing the two interpreters never agree on.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("m6aCorpus")
    void anM6aCorpusScriptAnswersExactlyAsCpythonAnswers(String scriptName) throws Exception {
        if (scriptName.equals("28_warnings_command_line.py")) {
            // One script, one comparison per -W combination: the filters, the default action and the
            // registry all answer differently, and every answer has to agree byte for byte.
            for (List<String> options : List.of(
                    List.<String>of(),
                    List.of("-W", "ignore"),
                    List.of("-W", "once"),
                    List.of("-W", "always"),
                    List.of("-W", "error::UserWarning"),
                    List.of("-W", "module::UserWarning"),
                    List.of("-W", "default::DeprecationWarning"))) {
                answersExactlyAsCpythonWithOptions("m6a/corpus", scriptName, options);
            }
            return;
        }
        answersExactlyAsCpython("m6a/corpus", scriptName);
    }

    private static List<String> m6aCorpus() {
        return List.of(
                "01_async_def_and_coroutines.py",
                "02_await_and_refusals.py",
                "03_posix_filesystem.py",
                "04_os_constants_and_environ.py",
                "05_contextlib_paths.py",
                "06_weakref_ref_subclass.py",
                "07_copy_module.py",
                "08_eval_partial_and_gc.py",
                "09_unittest_minimal.py",
                "10_compile_modes_and_optimize.py",
                "11_testinternalcapi_probes.py",
                "12_compile_ast_inputs.py",
                "13_async_top_level_await.py",
                "14_zlib_streams.py",
                "15_hashlib_digests.py",
                "16_array.py",
                "17_re_unicode_classes.py",
                "18_re_conditionals.py",
                "19_buffer_protocol.py",
                "20_asyncio_subset.py",
                "21_defaultdict_binding.py",
                "22_platform_surface.py",
                "23_asyncio_io.py",
                "24_threads.py",
                "25_decimal.py",
                "26_array_pickle_buffer.py",
                "27_warnings_filters.py",
                "28_warnings_command_line.py",
                "29_scandir.py",
                "30_os_fds_stat.py",
                "31_subprocess_process.py",
                "32_io_subclass.py",
                "33_asyncio_mixing.py");
    }

    /**
     * M5 slice 1: the {@code _ast} module, and the reference {@code ast.py} built on it.
     *
     * <p>One script measures the whole seam: the node classes' {@code _fields} and {@code _attributes},
     * a tree from every statement form {@code ast.parse} takes, the dumps {@code ast.dump} writes with
     * and without positions and indentation, the three modes, {@code literal_eval}, and the walks and
     * position fix-ups {@code ast} writes in Python over {@code _attributes}. The tree itself is parsed
     * by the reference interpreter, so a line here that disagrees is the rebuild's fault, not the
     * parser's.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("m5Corpus")
    void anM5CorpusScriptAnswersExactlyAsCpythonAnswers(String scriptName) throws Exception {
        answersExactlyAsCpython("m5/corpus", scriptName);
    }

    /**
     * M5 slice 80: the two directions a bytecode cache can cross interpreters, which a corpus script
     * cannot compare because each interpreter reads its own file in a differential run.
     *
     * <p>A cache this runtime writes must not be runnable by the reference, even though its header is
     * the header the reference recognises; and a cache the reference wrote must be refused here by
     * name, not skipped in silence. Both are deliberate — this runtime's code objects are its own —
     * so both are checked rather than assumed.
     */
    @Test
    void aBytecodeCacheCrossesInterpretersOnlyAsARefusal() throws Exception {
        write("bcc_subject.py", "VALUE = 80\n");
        Result wrote = jy3(List.of("-c",
                "import sys\n"
                        + "sys.path.insert(0, '" + REFERENCE_STDLIB + "')\n"
                        + "import py_compile\n"
                        + "py_compile.compile('bcc_subject.py', cfile='bcc_ours.pyc', doraise=True)\n"
                        + "print('wrote')\n"));
        assertThat(wrote.exit()).as("jy3 py_compile").isEqualTo(0);
        assertThat(wrote.out()).as("jy3 py_compile").isEqualTo("wrote\n");
        Files.delete(work.resolve("bcc_subject.py"));

        Result reference = cpython(List.of("-c",
                "import sys\n"
                        + "sys.path.insert(0, '.')\n"
                        + "try:\n"
                        + "    import bcc_ours\n"
                        + "except BaseException as problem:\n"
                        + "    print('reference-failed', type(problem).__name__)\n"
                        + "else:\n"
                        + "    print('reference-ran', bcc_ours.VALUE)\n"));
        assertThat(reference.out()).as("the reference reading our cache")
                .startsWith("reference-failed");

        write("bcc_theirs.py", "VALUE = 81\n");
        Result theirs = cpython(List.of("-c",
                "import py_compile\n"
                        + "py_compile.compile('bcc_theirs.py', cfile='bcc_theirs.pyc', doraise=True)\n"));
        assertThat(theirs.exit()).as("reference py_compile").isEqualTo(0);
        Files.delete(work.resolve("bcc_theirs.py"));

        Result ours = jy3(List.of("-c",
                "import sys\n"
                        + "sys.path.insert(0, '.')\n"
                        + "try:\n"
                        + "    import bcc_theirs\n"
                        + "except BaseException as problem:\n"
                        + "    print(type(problem).__name__, problem)\n"));
        assertThat(ours.out()).as("our runtime reading a CPython cache")
                .contains("ImportError")
                .contains("cannot read CPython bytecode cache");
    }

    /** Where the reference keeps the pure-Python standard library this runtime reads as its own. */
    private static final String REFERENCE_STDLIB =
            "/opt/homebrew/Cellar/python@3.14/3.14.10/Frameworks/Python.framework/Versions/3.14/lib/python3.14";

    private static List<String> m5Corpus() {
        return List.of(
                "01_ast_nodes_and_parse.py",
                "02_random_mt19937.py",
                "03_unicodedata_normal_forms.py",
                "04_resource_limits.py",
                "05_monitoring_api.py",
                "06_typing_surface.py",
                "07_subprocess_run.py",
                "08_type_params.py",
                "09_pyc.py",
                "10_compile_syntax_errors.py",
                "11_bytesio_buffer_and_chmod.py",
                "12_mutable_bases.py",
                "13_slots.py",
                "14_attribute_hooks.py",
                "15_type_layout_fields.py",
                "16_raw_unicode_escape_offsets.py",
                "17_pickle_recipes_and_slot_dispatch.py",
                "18_datetime.py",
                "19_socket.py",
                "20_thread_local.py",
                "21_clear_type_descriptors_and_cell.py",
                "22_tokenize.py",
                "23_tokenize_fstring.py",
                "24_import_chain_seams.py",
                "25_simple_namespace.py",
                "26_union_type.py",
                "27_mappingproxy.py",
                "28_breakpoint.py",
                "29_eval_exec_builtins.py",
                "30_fstring_format.py",
                "31_exception_cleanup.py",
                "32_descriptor_protocol.py",
                "33_builtin_subclasses.py",
                "34_float_bytes_subclasses.py",
                "35_bytearray_set_subclasses.py",
                "36_sys_executable.py",
                "37_command_line_options.py",
                "38_generator_frame_locals.py",
                "39_int_max_str_digits.py",
                "40_re_ssize_args.py",
                "41_subprocess_pathlike.py",
                "42_numeric_slot_order.py",
                "43_m_run_module.py",
                "44_stdin_and_interrupt.py",
                "45_zipimport.py",
                "46_importlib_metadata.py",
                "47_bytecode_cache.py");
    }

    private static List<String> m3Corpus() {
        return List.of(
                "01_handlers.py",
                "02_finally_and_reraise.py",
                "03_chaining.py",
                "04_exc_info.py",
                "05_classes.py",
                "06_inheritance.py",
                "07_dunders.py",
                "08_inherited_members.py",
                "09_descriptors.py",
                "10_super.py",
                "11_super_attribute_form.py",
                "12_metaclass.py",
                "13_class_hooks.py",
                "14_with.py",
                "15_exceptions.py",
                "16_traceback.py",
                "17_generators.py",
                "18_generator_send.py",
                "19_generator_throw_close.py",
                "20_generator_exc_state.py",
                "21_except_star.py",
                "22_group_construction.py",
                "23_group_methods.py",
                "24_group_names.py",
                "25_match_mapping.py",
                "26_match_sequence.py",
                "27_match_class.py",
                "28_yield_from_delegation.py",
                "29_yield_from_values.py",
                "30_yield_from_protocols.py",
                "31_class_body_cells.py",
                "32_empty_slots.py",
                "33_error_names.py",
                "34_namespace_builtins.py",
                "35_dir_protocol.py",
                "36_sort_ordering.py",
                "37_code_positions.py",
                "38_class_attribute.py",
                "39_add_note.py",
                "40_default_hook_answers.py",
                "41_hook_replaced_and_removed.py",
                "42_version_info_named.py",
                "43_structseq_members.py",
                "44_bytes_search.py",
                "45_bytes_cut.py",
                "46_range_and_size.py",
                "47_bytes_padding.py",
                "48_bytes_case.py",
                "49_bytes_hex.py",
                "50_bytes_translate.py",
                "51_int_to_bytes.py",
                "52_int_from_bytes.py",
                "53_exception_names.py",
                "54_oserror_fields.py",
                "55_type_namespace.py",
                "56_descriptor_kinds.py",
                "57_class_attribute_writes.py",
                "58_metaclass_side_write.py",
                "59_bytes_dictionary.py",
                "60_str_dictionary.py",
                "61_call_slot.py",
                "62_list_dictionary.py",
                "63_tuple_dictionary.py",
                "64_dict_dictionary.py",
                "65_set_dictionary.py",
                "66_frozenset_dictionary.py",
                "67_int_dictionary.py",
                "68_bool_dictionary.py",
                "69_float_dictionary.py",
                "70_float_slots.py",
                "71_float_methods.py",
                "72_exception_dictionary.py",
                "73_oserror_dictionary.py",
                "74_attributeerror_dictionary.py",
                "75_nameerror_dictionary.py",
                "76_stopiteration_dictionary.py",
                "77_systemexit_dictionary.py",
                "78_importerror_dictionary.py",
                "79_syntaxerror_dictionary.py",
                "80_syntaxerror_fields.py",
                "81_syntaxerror_display.py",
                "82_unicode_dictionary.py",
                "83_unicode_initialisers.py",
                "84_codec_sentence.py",
                "85_group_dictionary.py",
                "86_group_fields.py",
                "87_all_any.py",
                "88_inlined_walk.py",
                "89_function_rows.py",
                "90_builtin_docs.py",
                "91_bytes_docs.py",
                "92_typedict_tables.py",
                "93_str_tables.py",
                "94_set_tables.py",
                "95_list_tuple_tables.py",
                "96_dict_tables.py",
                "97_int_tables.py",
                "98_float_tables.py",
                "99_invented_tables.py",
                "100_descr_tables.py",
                "101_wrapper_tables.py",
                "102_property_table.py",
                "103_method_wrapper_table.py",
                "104_bound_method_table.py",
                "105_complex_table.py",
                "106_dict_view_tables.py",
                "107_not_implemented.py",
                "108_index_protocol.py",
                "109_conversion_slots.py",
                "110_slice_rows.py",
                "111_range_rows.py",
                "112_range_iterators.py",
                "113_descriptor_get.py",
                "114_sequence_iterators.py",
                "115_hash_iterators.py",
                "116_reversed_cursor.py",
                "117_cursor_builtin_types.py",
                "118_constructor_tables.py",
                "119_exception_sentences.py",
                "120_singleton_books.py",
                "121_super_book.py",
                "122_getset_write_half.py",
                "123_code_storage_half.py",
                "124_code_slot_rows.py",
                "125_code_replace.py",
                "126_code_branches.py",
                "127_code_new.py",
                "128_cursor_books.py",
                "129_displayhook_and_sentences.py",
                "130_print_stream_and_pieces.py",
                "131_ascii_repr_rewritten.py",
                "132_input_and_the_line_it_reads.py",
                "133_encode_handlers_and_the_runs_they_answer_for.py",
                "134_decode_handlers_and_the_octets_they_answer_for.py",
                "137_the_four_books_under_every_stream.py",
                "138_textiowrappers_own_book.py",
                "155_length_hint.py",
                "156_bytearray.py",
                "157_bytearray_capacity.py",
                "158_bytearray_readonly.py",
                "159_bytearray_final.py",
                "160_memoryview_first.py", "161_memoryview_slice.py",
                "162_memoryview_compare_iter.py", "163_memoryview_release_context.py",
                "164_memoryview_bytes_list.py", "165_memoryview_cast_buffer.py",
                "166_memoryview_readonly_methods.py",
                "167_utf32_charmap_and_unicode_escape.py",
                "168_namereplace_and_the_name_table.py",
                "169_template_strings.py",
                "170_deferred_annotations.py",
                "171_annotationlib.py", "172_annotationlib.py", "173_module_metadata.py");
    }

    /**
     * M3 slices 85, 86, 89, 90 and 91's stream face: the scripts whose questions are asked of
     * {@code sys.stdin} or answered on {@code sys.stdout}, so both children get the same pipe and the same
     * closed descriptor at the end of it.
     *
     * <p>The pipe is the case, not an accident of plumbing. Asked of a regular file, {@code seek} and
     * {@code tell} answer with a position and this runtime has no raw layer to ask; asked of a pipe both
     * sides refuse in the same words, so the refusals themselves are what is compared — as are the
     * characters a read answers when the octets under them stop halfway through a line, and the number of
     * octets a {@code read} of the descriptor hands back when the reader above it wanted more.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("m3PipeCorpus")
    void anM3CorpusScriptReadsItsPipeExactlyAsCpythonReadsIt(
            String scriptName, byte[] pipe) throws Exception {
        Path script = write(scriptName, resource("m3/corpus/" + scriptName));

        Result reference =
                Jy3Process.runWithOctets(
                        work, cpythonCommand(), List.of(script.toString()), pipe);
        Result jy3 =
                Jy3Process.runWithOctets(
                        work, Jy3Process.jy3Command(), List.of(script.toString()), pipe);

        assertThat(jy3.exit()).as("%s exit", scriptName).isEqualTo(reference.exit());
        assertThat(jy3.out()).as("%s stdout", scriptName).isEqualTo(reference.out());
        assertThat(jy3.err()).as("%s stderr", scriptName).isEqualTo(reference.err());
    }

    private static List<Arguments> m3PipeCorpus() {
        return List.of(
                Arguments.of("135_stream_reads_and_the_position_refusals.py", STDIN_OCTETS),
                Arguments.of("136_the_two_layers_under_a_reading_stream.py", LAYERS_OCTETS),
                Arguments.of("139_reconfigure_newlines_translate_and_the_guard.py", TRANSLATE_OCTETS),
                Arguments.of("140_reconfigure_newlines_keep_and_the_reads_around_them.py", KEEP_OCTETS),
                Arguments.of("141_reconfigure_crlf_and_the_last_character.py", CRLF_OCTETS),
                Arguments.of("142_reconfigure_cr_and_the_lines_it_cuts.py", CR_OCTETS),
                Arguments.of("143_reconfigure_encoding_rebuilds_the_decoder.py", LATIN1_OCTETS),
                Arguments.of("144_reconfigure_utf8_sig_reads_the_mark_once.py", SIG_OCTETS),
                Arguments.of("145_reconfigure_utf16_reads_its_mark_and_holds_a_pair.py", UTF16_OCTETS),
                Arguments.of("146_reconfigure_utf16_le_holds_an_odd_octet.py", UTF16LE_OCTETS),
                Arguments.of("147_reconfigure_names_refused_and_accepted.py", NAMES_OCTETS),
                Arguments.of("148_reconfigure_encoding_writes_with_the_new_codec.py", NO_OCTETS),
                Arguments.of("149_reconfigure_utf16_writes_native_order_without_a_mark.py", NO_OCTETS),
                Arguments.of("150_reconfigure_write_names_refused_and_accepted.py", NO_OCTETS),
                Arguments.of("151_textio_init_rebuilds_the_layer.py", LATIN1_OCTETS),
                Arguments.of("152_textio_init_refusals_before_the_clear.py", LATIN1_OCTETS),
                Arguments.of("153_textio_init_refusals_after_the_clear.py", LATIN1_OCTETS),
                Arguments.of("154_textio_init_calling_convention.py", LATIN1_OCTETS));
    }

    /**
     * The pipe case 135 reads: ten whole lines, and then the end of the descriptor.
     *
     * <p>The six {@code '\r'} characters inside are ordinary text — five of them sit before a line's own
     * terminator and one ends {@code three} in the middle of a line — because the stream was opened with
     * {@code newline='\n'} and translates nothing, and the octet counts differ from the character counts
     * on purpose: a snake is four octets and a backslash-escaped accent two, so the reads that the script
     * makes in four-octet chunks answer in units the chunks cannot cut.
     *
     * <p>It stops on a clean end rather than on a misencoded tail because {@code errors} is {@code strict}:
     * a broken octet raises {@code UnicodeDecodeError}, whose report carries a {@code <frozen codecs>}
     * frame and PEP 657 anchors this runtime does not draw yet, so a misencoded tail would compare the
     * report rather than the reads.
     */
    private static final byte[] STDIN_OCTETS =
            octets(
                    "one\r\n",
                    "two\r\n",
                    "three\rcaf\u00e9\r\n",
                    "\ud83d\udc0dx\n",
                    "abc\ud83d\udc0d\ud83d\udc0ddef\n",
                    "six\r\n",
                    "seven\n",
                    "eight\n",
                    "nine\r\n",
                    "tail\r\n");

    /**
     * The pipe case 136 reads: eight short lines, 41 octets, and no terminator on the last one.
     *
     * <p>Nothing here is astral or misencoded — the text layer reads plain ASCII — because this case is
     * about how the octets are divided rather than what they decode to. The sizes are chosen so that a
     * read of the store and a read of the descriptor answer different numbers: the first {@code read1(4)}
     * asks the descriptor for four octets and answers {@code b'one\r'}, so the {@code raw.read(4)} under
     * it is the *next* four and answers {@code b'\ntwo'}, and the {@code peek(1)} below those reaches the
     * end of the pipe in one trip and answers the 33 octets left. The line with no terminator is what a
     * {@code readall} of a dry descriptor, and an {@code iter} that has nothing to hand back, are asked to
     * agree about.
     */
    private static final byte[] LAYERS_OCTETS =
            octets(
                    "one\r\n",
                    "two\r\n",
                    "three\n",
                    "four\n",
                    "five\n",
                    "six\n",
                    "seven\n",
                    "eight");

    /**
     * The pipe case 139 reads: three endings inside seventeen octets, the last of them a '\r' with nothing
     * after it.
     *
     * <p>The stream is read in three-octet chunks, so the first {@code '\r\n'} is cut in two and the pair
     * only appears once the second chunk is in front of the held character, and the middle {@code '\r\r\n'}
     * is two endings in a row. The trailing '\r' is the one with no next character at all: at the end of the
     * descriptor it is a lone ending rather than half of a pair.
     */
    private static final byte[] TRANSLATE_OCTETS = octets("ab\r\ncd\r\r\nlast\r");

    /**
     * The pipe case 140 reads: the same shorthand without a trailing return, at a two-octet chunk size.
     *
     * <p>The counting reads cross both a chunk boundary and a held '\r', which is where a count in
     * characters and a count in octets part company: the held character is not a character of the answer
     * until the chunk after it says which ending it belongs to.
     */
    private static final byte[] KEEP_OCTETS = octets("a\rb\r\nc\nd");

    /**
     * The pipe case 141 reads: a pair, a lone return before a pair, and a lone return at the end.
     *
     * <p>Only {@code '\r\n'} ends a line here, so the first '\r' of {@code '\r\r\n'} is text and the
     * trailing '\r' of the pipe is text too — the end of the descriptor leaves nothing to pair it with.
     */
    private static final byte[] CRLF_OCTETS = octets("ab\r\ncd\r\r\nef\r");

    /**
     * The pipe case 142 reads: one ending of each kind, at a two-octet chunk size.
     *
     * <p>With {@code '\r'} the only ending, the second line both begins with the '\n' of a pair and ends on
     * a '\r' of its own, which is the shape that tells a single-character mode apart from the pair.
     */
    private static final byte[] CR_OCTETS = octets("a\rb\r\nc\n");

    /**
     * The pipe case 143 reads: seven octets, the fourth of them above ASCII, under {@code latin-1}.
     *
     * <p>{@code 0xe9} is an error to the UTF-8 the stream opens as and a character to the codec it is moved
     * to, which is the whole difference the case is about: the same octets, read before and after the
     * {@code reconfigure}, cannot answer the same way.
     */
    private static final byte[] LATIN1_OCTETS =
            octets("caf", new byte[] {(byte) 0xe9}, "\n");

    /**
     * The pipe case 144 reads: a mark, a letter, a second mark, and one more letter before the ending.
     *
     * <p>The chunk size is two, so the opening mark arrives as {@code b'\xef\xbb'} and {@code b'\xbfa'} and
     * has to be held across the boundary before it can be recognised; the second mark begins a chunk whole
     * and is a character, because the stream's mark is only the one at its start.
     */
    private static final byte[] SIG_OCTETS =
            octets(
                    new byte[] {(byte) 0xef, (byte) 0xbb, (byte) 0xbf},
                    "a",
                    new byte[] {(byte) 0xef, (byte) 0xbb, (byte) 0xbf},
                    "b\n");

    /**
     * The pipe case 145 reads: a little-endian mark, {@code 'ok'}, an astral character, and an ending.
     *
     * <p>Two octets a chunk puts the high surrogate of the astral character in a chunk of its own, which is
     * what makes the segment hold it back rather than hand the handler an unfinished pair.
     */
    private static final byte[] UTF16_OCTETS =
            octets(
                    new byte[] {(byte) 0xff, (byte) 0xfe},
                    new byte[] {0x6f, 0x00, 0x6b, 0x00},
                    new byte[] {0x3d, (byte) 0xd8, 0x00, (byte) 0xde},
                    new byte[] {0x0a, 0x00});

    /**
     * The pipe case 146 reads: the same text without a mark, in three-octet chunks, so every boundary falls
     * inside a unit or inside the pair.
     *
     * <p>Ten octets, and the codec named outright — {@code utf-16-le} decides no order and reads no mark,
     * so the only thing the decoder has to hold is what the chunk cut in half.
     */
    private static final byte[] UTF16LE_OCTETS =
            octets(
                    new byte[] {0x68, 0x00, 0x69, 0x00},
                    new byte[] {0x3d, (byte) 0xd8, 0x00, (byte) 0xde},
                    new byte[] {0x0a, 0x00});

    /**
     * The pipe case 147 reads: two octets of ASCII around one that {@code ascii} refuses.
     *
     * <p>Nothing is read until the last {@code reconfigure}, so every name the script hands over is handed
     * over before the lock; the {@code 0x80} is what finally decides whether the handler that was stored
     * without a lookup is the one the decoder walks.
     */
    private static final byte[] NAMES_OCTETS =
            octets("a", new byte[] {(byte) 0x80}, "b\n");

    /**
     * The pipe cases 148 to 150 read: nothing at all.
     *
     * <p>Those three are about the other direction. What they compare is the octets the script's writes put
     * on {@code sys.stdout}, and a descriptor with nothing on it is what makes the reading half of the
     * stream stay out of the way.
     */
    private static final byte[] NO_OCTETS = new byte[0];

    /** UTF-8 text and raw octets, end to end, which is what a pipe carries. */
    private static byte[] octets(Object... parts) {
        ByteArrayOutputStream pipe = new ByteArrayOutputStream();
        for (Object part : parts) {
            if (part instanceof String text) {
                pipe.writeBytes(text.getBytes(StandardCharsets.UTF_8));
            } else {
                pipe.writeBytes((byte[]) part);
            }
        }
        return pipe.toByteArray();
    }

    private void answersExactlyAsCpython(String folder, String scriptName) throws Exception {
        // M5.3 made the native front end the default. The scripts listed below measure the
        // reference compiler's own surface — code-object bytes, optimize, func_type/_feature_version,
        // type comments, top-level await — all of which M5.1 recorded as outside the native front end,
        // so they keep naming the front end they measure instead of riding the default. m5's
        // `01_ast_nodes_and_parse.py` belongs here too: it asks `ast.parse` for the func_type mode,
        // which the native parser does not offer and does not need to.
        boolean referenceSurface =
                REFERENCE_COMPILE_SURFACE.contains(folder + "/" + scriptName);
        List<String> launcher = referenceSurface
                ? Jy3Process.jy3CommandStageA(work)
                : Jy3Process.jy3Command();
        // `10_compile_modes_and_optimize.py` starts `sys.executable` to measure -O and -OO; the launcher
        // above is the one that child names, and it carries the optional Stage A jar on its class path.
        // `JY3_COMPILER` is still handed over because a child does not see this JVM's -D flags.
        Map<String, String> environment =
                referenceSurface ? Jy3Process.stageAEnvironment() : null;
        answersExactlyAsCpython(folder, scriptName, cpythonCommand(), launcher, environment);
    }

    /**
     * The scripts that print what Stage A produced rather than what a program did: their comparison
     * is byte-for-byte against the reference's own compiler output, which the native front end does not
     * reproduce by design (see M5.1's recorded limitations).
     *
     * <p>Three groups joined the list when M5.3 made the native front end the default. M3's
     * `16_traceback`, `37_code_positions` and `123`–`128` read code objects and PEP 657 offsets back
     * out: the native front end records a position per statement and expression, an exception table
     * in its own four-varint encoding, and a hidden `.native_return` fast local for a return value
     * that has to survive a cleanup — all of it visible through `dis`-style introspection. The seven
     * `m3/uncaught` scripts in the list below compare the `~~~^^^` line of the report, which is that
     * same position table read a second way. And `m5/corpus/38_generator_frame_locals.py` prints
     * `co_varnames`, where the hidden local shows up. None of these is a line-number difference: the
     * frames and their lines agree, only the spans and the slot lists differ.
     */
    private static final Set<String> REFERENCE_COMPILE_SURFACE = Set.of(
            "m6a/corpus/10_compile_modes_and_optimize.py",
            "m6a/corpus/12_compile_ast_inputs.py",
            "m6a/corpus/13_async_top_level_await.py",
            "m5/corpus/01_ast_nodes_and_parse.py",
            "m5/corpus/38_generator_frame_locals.py",
            "m3/corpus/16_traceback.py",
            "m3/corpus/37_code_positions.py",
            "m3/corpus/123_code_storage_half.py",
            "m3/corpus/124_code_slot_rows.py",
            "m3/corpus/125_code_replace.py",
            "m3/corpus/126_code_branches.py",
            "m3/corpus/127_code_new.py",
            "m3/corpus/128_cursor_books.py",
            "m3/uncaught/24_generator_frames.py",
            "m3/uncaught/25_generator_pep479.py",
            "m3/uncaught/27_generator_nested.py",
            "m3/uncaught/43_match_attribute_escape.py",
            "m3/uncaught/44_match_positional_refusal.py",
            "m3/uncaught/46_match_name_that_is_not_a_class.py",
            "m3/uncaught/47_match_duplicate_attribute.py");

    /** The comparison above with interpreter options ahead of the script on both sides. */
    private void answersExactlyAsCpythonWithOptions(
            String folder, String scriptName, List<String> options) throws Exception {
        Path script = write(scriptName, resource(folder + "/" + scriptName));

        List<String> arguments = concat(options, script.toString());
        Result reference = cpython(arguments);
        Result jy3 = jy3(arguments);

        assertThat(jy3.exit()).as("%s exit", scriptName).isEqualTo(reference.exit());
        assertThat(jy3.out()).as("%s stdout", scriptName).isEqualTo(reference.out());
        assertThat(jy3.err()).as("%s stderr", scriptName).isEqualTo(reference.err());
    }

    private static List<String> concat(List<String> head, String tail) {
        List<String> all = new ArrayList<>(head);
        all.add(tail);
        return all;
    }

    /** {@link #answersExactlyAsCpython(String, String)} with the reference's command spelled out. */
    private void answersExactlyAsCpython(String folder, String scriptName, List<String> referenceCommand)
            throws Exception {
        // The uncaught reports go through here, and the ones that differ only in the PEP 657 line are
        // listed in REFERENCE_COMPILE_SURFACE too, so the same routing applies.
        boolean referenceSurface =
                REFERENCE_COMPILE_SURFACE.contains(folder + "/" + scriptName);
        answersExactlyAsCpython(
                folder,
                scriptName,
                referenceCommand,
                referenceSurface ? Jy3Process.jy3CommandStageA() : Jy3Process.jy3Command(),
                referenceSurface ? Jy3Process.stageAEnvironment() : null);
    }

    private void answersExactlyAsCpython(
            String folder, String scriptName, List<String> referenceCommand, List<String> launcher,
            Map<String, String> environment) throws Exception {
        Path script = write(scriptName, resource(folder + "/" + scriptName));

        Result reference = Jy3Process.run(work, referenceCommand, List.of(script.toString()), null);
        Result jy3 =
                Jy3Process.run(work, launcher, List.of(script.toString()), null, environment);

        assertThat(jy3.exit()).as("%s exit", scriptName).isEqualTo(reference.exit());
        assertThat(jy3.out()).as("%s stdout", scriptName).isEqualTo(reference.out());
        assertThat(jy3.err()).as("%s stderr", scriptName).isEqualTo(reference.err());
    }

    /**
     * The comparison above, with the names a corpus script writes removed before each interpreter.
     *
     * <p>Two things need the extra passes. A script cannot remove what it wrote, because this runtime
     * has no {@code os} module, and {@code x} asks whether a name exists, so the reference's leftovers
     * would change the answer the second run gets. The last pass leaves the temporary directory as it
     * began.
     */
    private void answersExactlyAsCpythonCleaning(
            String folder, String scriptName, String... leftovers) throws Exception {
        Path script = write(scriptName, resource(folder + "/" + scriptName));

        deleteLeftovers(leftovers);
        Result reference = Jy3Process.run(work, cpythonCommand(), List.of(script.toString()), null);
        deleteLeftovers(leftovers);
        Result jy3 = jy3(script);
        deleteLeftovers(leftovers);

        assertThat(jy3.exit()).as("%s exit", scriptName).isEqualTo(reference.exit());
        assertThat(jy3.out()).as("%s stdout", scriptName).isEqualTo(reference.out());
        assertThat(jy3.err()).as("%s stderr", scriptName).isEqualTo(reference.err());
    }

    private void deleteLeftovers(String... names) throws Exception {
        for (String name : names) {
            Files.deleteIfExists(work.resolve(name));
        }
    }

    /**
     * M3 slice 9's report: an exception nobody caught, printed the way CPython prints it.
     *
     * <p>The reference runs with its default report, anchors and all: the {@code ~~~^~~~} line of PEP 657
     * is part of the document now that the report reads the position table, so the comparison is the
     * report a person actually sees.
     *
     * <p>Unlike the M3 corpus, every script here ends on an uncaught exception: the report is what is
     * being compared. Stdout is compared alongside it because a script catches and prints before it
     * fails, and the absolute path each frame names is the temp directory's own spelling of itself, so
     * these cases cover that too.
     *
     * <p>From slice 20 the folder also answers who writes that text. A program may replace
     * {@code sys.excepthook}, make it fail, make it exit, or take the name away, and each of those is a
     * different document with a different status beside it — including an interrupt, which leaves at 130
     * whether the program raised it or only the hook did.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("uncaughtReports")
    void anUncaughtExceptionIsReportedAsCpythonReportsIt(String scriptName) throws Exception {
        answersExactlyAsCpython("m3/uncaught", scriptName, cpythonCommand());
    }

    private static List<String> uncaughtReports() {
        return List.of(
                "01_frames.py",
                "02_cause.py",
                "03_handled_then_raise.py",
                "04_context.py",
                "05_operation_in_handler.py",
                "06_from_none.py",
                "07_limit.py",
                "08_repeated_line.py",
                "09_notes.py",
                "10_notes_tuple.py",
                "11_notes_string.py",
                "12_empty_message.py",
                "13_str_fails.py",
                "14_type_names.py",
                "15_deep_chain.py",
                "16_context_of_cause.py",
                "17_zero_limit.py",
                "18_cleared_traceback.py",
                "19_bare_raise_without_an_exception.py",
                "20_exit_status.py",
                "21_limit_that_is_not_a_number.py",
                "22_limit_of_true_is_one_frame.py",
                "23_context_cycle.py",
                "24_generator_frames.py",
                "25_generator_pep479.py",
                "26_generator_throw_escape.py",
                "27_generator_nested.py",
                "28_generator_throw_from_handler.py",
                "29_group_plain.py",
                "30_group_nested.py",
                "31_group_chain.py",
                "32_group_width.py",
                "33_group_depth.py",
                "34_group_notes_lines.py",
                "35_except_star_escape.py",
                "36_group_single_child.py",
                "37_base_exception_group.py",
                "38_group_traceback_limit.py",
                "39_group_context_escape.py",
                "40_group_repeated_child.py",
                "41_group_escape_from_clause.py",
                "42_match_guard_escape.py",
                "43_match_attribute_escape.py",
                "44_match_positional_refusal.py",
                "45_match_comparison_escape.py",
                "46_match_name_that_is_not_a_class.py",
                "47_match_duplicate_attribute.py",
                "48_yield_from_escape.py",
                "49_yield_from_throw_escape.py",
                "50_yield_from_pep479.py",
                "51_yield_from_send_refused.py",
                "52_yield_from_close_refused.py",
                "53_yield_from_depth.py",
                "54_class_body_free_variable.py",
                "55_class_body_cell_emptied.py",
                "56_suggest_a_local_name.py",
                "57_suggest_a_builtin_by_case.py",
                "58_suggest_the_first_of_two.py",
                "59_suggest_an_attribute_of_self.py",
                "60_suggest_a_forgotten_import.py",
                "61_suggest_an_import_and_a_name.py",
                "62_suggest_an_attribute.py",
                "63_suggest_a_private_attribute.py",
                "64_suggest_an_attribute_of_a_class.py",
                "65_suggest_an_attribute_of_an_int.py",
                "66_suggest_nothing_for_an_unbound_local.py",
                "67_suggest_for_an_empty_cell.py",
                "68_suggest_under_a_limit_of_zero.py",
                "69_suggest_nothing_when_too_far.py",
                "70_suggest_an_underscored_member_of_self.py",
                "71_suggest_through_a_written_dir.py",
                "72_suggest_nothing_when_the_dir_fails.py",
                "73_suggest_onto_a_complaint_that_said_nothing.py",
                "74_suggest_nothing_for_another_error_class.py",
                "75_suggest_nothing_without_a_name.py",
                "76_suggest_nothing_once_the_name_is_deleted.py",
                "77_suggest_nothing_for_a_name_that_is_not_text.py",
                "78_dir_that_raises_escapes.py",
                "79_notes_added_one_by_one.py",
                "80_hook_reports_in_its_own_words.py",
                "81_hook_raises_its_own_error.py",
                "82_hook_exits_the_program.py",
                "83_hook_name_is_missing.py",
                "84_hook_that_is_nothing.py",
                "85_uncaught_interrupt_status.py",
                "86_hook_raises_an_interrupt.py",
                "87_last_names_before_the_hook.py",
                "88_traceback_handed_to_the_display.py",
                "89_interrupt_and_a_hook_that_exits.py",
                "90_anchor_binary_operator.py",
                "91_anchor_call.py",
                "92_anchor_subscript.py",
                "93_anchor_suppressed_for_a_returned_call.py",
                "94_anchor_suppressed_for_an_assigned_call.py",
                "95_anchor_in_a_multiline_call.py",
                "96_anchor_after_wide_characters.py",
                "97_anchor_on_the_operators_line.py",
                "98_anchors_in_a_chain.py");
    }

    @Test
    void aCommandOnTheCommandLineRunsAndNamesItselfInArgv() throws Exception {
        List<String> program =
                List.of("import sys; print(sys.argv); print(sum([int(a) for a in sys.argv[1:]]))");
        List<String> arguments = List.of("3", "4");

        Result jy3 = jy3(commandOptions(program, arguments));
        assertThat(jy3.exit()).isZero();
        assertThat(jy3.out()).isEqualTo("['-c', '3', '4']\n7\n");
        assertThat(jy3.out()).isEqualTo(cpython(commandOptions(program, arguments)).out());
    }

    @Test
    void aProgramOnStdinRunsAndReportsStdinInArgv() throws Exception {
        String program = "import sys; print(sys.argv); print('from stdin')\n";
        List<String> arguments = List.of("-", "a", "b");

        Result jy3 = jy3(arguments, program);
        assertThat(jy3.out()).isEqualTo("['-', 'a', 'b']\nfrom stdin\n");
        assertThat(jy3.out()).isEqualTo(cpython(arguments, program).out());
    }

    /**
     * A {@code -c} command has no file at all, so {@code __main__} has neither {@code __file__} nor
     * {@code __cached__}, and the loader slot holds the built-in importer rather than a file loader.
     */
    @Test
    void aCommandHasNoFileMetadataAndTheBuiltinImporter() throws Exception {
        List<String> program = List.of("""
                import sys
                main = sys.modules["__main__"]
                print("__file__" in vars(main), "__cached__" in vars(main))
                print(main.__spec__, main.__package__)
                print(type(main.__loader__).__name__, hasattr(main.__loader__, "name"))
                print(main.__name__)
                """);

        Result jy3 = jy3(commandOptions(program, List.of()));
        Result reference = cpython(commandOptions(program, List.of()));
        assertThat(jy3.exit()).isEqualTo(reference.exit());
        assertThat(jy3.out()).isEqualTo(reference.out());
    }

    /**
     * Standard input is named {@code '<stdin>'} in {@code __file__}, with {@code __cached__} None and
     * the built-in importer as the loader: the pipe is the one form that has a name but no path.
     */
    @Test
    void aProgramOnStdinNamesItselfInFile() throws Exception {
        String program = """
                import sys
                main = sys.modules["__main__"]
                print(main.__file__, main.__cached__)
                print(main.__spec__, main.__package__)
                print(type(main.__loader__).__name__, hasattr(main.__loader__, "name"))
                print(main.__name__)
                """;

        Result jy3 = jy3(List.of("-"), program);
        Result reference = cpython(List.of("-"), program);
        assertThat(jy3.exit()).isEqualTo(reference.exit());
        assertThat(jy3.out()).isEqualTo(reference.out());
    }

    @Test
    void aSyntaxErrorIsTheReferenceInterpretersOwnReport() throws Exception {
        // Kept on Stage A: this asserts the reference compiler's report byte for byte for an input the
        // native front end selects a different error for ("'(' was never closed" where CPython reports
        // "invalid syntax" at the colon). That gap is recorded in docs/plan/native-frontend.md; the
        // test below covers the default front end for the ordinary unclosed-bracket case.
        Path script = write("broken.py", "def f(:\n");

        Result jy3 = Jy3Process.run(
                work, Jy3Process.jy3CommandStageA(), List.of(script.toString()), null);
        Result reference = cpython(script);

        assertThat(jy3.exit()).isEqualTo(reference.exit());
        assertThat(jy3.err()).isEqualTo(reference.err());
    }

    @Test
    void theDefaultFrontEndReportsASyntaxErrorTheWayTheReferenceDoes() throws Exception {
        Path script = write("unclosed.py", "x = (\n");

        Result jy3 = jy3(script);
        Result reference = cpython(script);

        assertThat(jy3.exit()).isEqualTo(reference.exit());
        assertThat(jy3.err()).isEqualTo(reference.err());
    }

    /**
     * The whole report is compared, not the complaint alone.
     *
     * <p>The frame lines above the message are what M3 slice 9 added, and the line under them is the one
     * slice 99 added: a {@code raise} statement records its whole statement as the failing range, so the
     * caret line has nothing to point at and CPython prints none either.
     */
    @Test
    void anUncaughtExceptionNamesItsTypeAndFails() throws Exception {
        Path script = write("raises.py", "raise ValueError('bad value')\n");

        Result jy3 = jy3(script);
        Result reference = cpython(List.of(script.toString()));

        assertThat(jy3.exit()).isEqualTo(1);
        assertThat(jy3.err()).isEqualTo(reference.err());
        assertThat(jy3.err())
                .isEqualTo(
                        "Traceback (most recent call last):\n"
                                + "  File \""
                                + script.toAbsolutePath()
                                + "\", line 1, in <module>\n"
                                + "    raise ValueError('bad value')\n"
                                + "ValueError: bad value\n");
    }

    /**
     * The refusals a call meets before any value exists, each in its own run, worded as the reference
     * words it.
     *
     * <p>A corpus script cannot carry these: one uncaught exception ends the program, so every
     * wording needs a process of its own. The whole report is compared, which makes these the cases that
     * cover a {@code <string>} frame: a command has no file to read a source line from, so the command
     * itself has to be what the report quotes, the way CPython hands the text to {@code linecache}. The
     * passing lines are here for the same reason as the refusals — each one used to answer wrongly rather
     * than loudly.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("signatureCases")
    void aSignatureIsEnforcedAsCpythonEnforcesIt(String program) throws Exception {
        List<String> arguments = commandOptions(List.of(program), List.of());

        Result jy3 = jy3(arguments);
        Result reference = cpython(arguments);

        assertThat(jy3.exit()).as(program).isEqualTo(reference.exit());
        assertThat(jy3.out()).as(program).isEqualTo(reference.out());
        assertThat(jy3.err()).as(program).isEqualTo(reference.err());
    }

    private static List<String> signatureCases() {
        return List.of(
                "def f(a, /): pass\nf(a=1)",
                "def f(a, b=2, /, c=3): pass\nf(a=1, b=2)",
                "def f(a, b=2, /, c=3, **kw): pass\nf(a=1)",
                "def f(a, b=2, /, c=3, **kw): pass\nprint(f(1, a=2))",
                "def f(a): pass\nf(1, 2)",
                "def f(a, b, /, c, d=4, *rest, e, g=6, **kw): pass\nprint(f(1, 2, 3, e=7))",
                "def f(a, b, /, c, d=4, *rest, e, g=6, **kw): pass"
                        + "\nprint(f(*[1, 2, 3], **{'e': 7, 'g': 8}))",
                "def f(a, b, /, c, d=4, *rest, e, g=6, **kw): pass"
                        + "\nprint(f(1, 2, 3, 4, 5, 6, e=7, z=8))",
                "def f(a, b, /, c, d=4, *rest, e, g=6, **kw): pass\nf(1, 2, 3, e=7, g=8, k=9)");
    }

    /**
     * Behaviours whose whole point is a value, not a message: the slice defaults, the folding table,
     * the keyword-only method and the dict comprehension's pair.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("valueCases")
    void aValueIsComputedAsCpythonComputesIt(String program) throws Exception {
        List<String> arguments = commandOptions(List.of(program), List.of());

        Result jy3 = jy3(arguments);
        Result reference = cpython(arguments);

        assertThat(jy3.exit()).as(program).isZero();
        assertThat(jy3.out()).as(program).isEqualTo(reference.out());
    }

    private static List<String> valueCases() {
        return List.of(
                "print([1, 2, 3][::-1], 'abc'[1::-1], (1, 2, 3)[::-1], 'abc'[4::-1])",
                "print([x for x in range(6)][::-2], [1, 2, 3][-1:0], [1, 2, 3][0:-1])",
                "print('ß'.casefold(), 'ﬁ'.casefold(), 'ŉ'.casefold(), 'İ'.casefold())",
                "print('x'.isupper(), 'X'.isupper(), 'x'.islower(), 'A'.islower(), 'a1'.islower())",
                "print('{:>8}|{:<8}|{:^8}|{a:{w}}'.format('a', 'b', 'c', a='z', w=5))",
                "print({k: k * k for k in range(4)}, {k: 'v' for k in 'ab'})",
                "x = [3, 1, 2]\nx.sort(reverse=True)\nprint(x)\nx.sort(key=str, reverse=False)\nprint(x)",
                "print(-7.5 ** 2, (-7.5) ** 3, (-8) ** 0.5 == (-8) ** 0.5, 2 ** -3, (-2) ** -3)",
                "for i, ch in enumerate('abc'):\n    print(i, ch)",
                "a, *b, c = [1, 2, 3, 4]\nprint(a, b, c)\n(x, y), z = (1, 2), 3\nprint(x, y, z)");
    }

    @Test
    void sysExitDecidesTheStatus() throws Exception {
        for (String argument : List.of("()", "(0)", "(3)", "(1,)", "('bye')")) {
            List<String> program = List.of("import sys; sys.exit" + argument);

            Result jy3 = jy3(commandOptions(program, List.of()));
            Result reference = cpython(commandOptions(program, List.of()));

            assertThat(jy3.exit()).as("sys.exit" + argument).isEqualTo(reference.exit());
            assertThat(jy3.err()).as("sys.exit" + argument).isEqualTo(reference.err());
        }
    }

    @Test
    void aScriptThatIsNotThereIsAUsageError() throws Exception {
        Result jy3 = jy3(List.of("nosuch.py"));
        Result reference = cpython(List.of("nosuch.py"));

        // CPython resolves the name before complaining, so the path in the message is the working
        // directory's own spelling of itself; only the tail of the sentence is comparable.
        assertThat(jy3.exit()).isEqualTo(reference.exit());
        assertThat(jy3.exit()).isEqualTo(2);
        assertThat(complaint(jy3.err())).isEqualTo(complaint(reference.err()));
        assertThat(jy3.err()).startsWith("jy3: ");
    }

    @Test
    void aReservedHarnessTargetIsReportedAsNotImplemented() throws Exception {
        Result result = jy3(List.of("--harness", "test_bool"));

        // The protocol the golden harness reads: 0 pass, 1 fail, 2 skip, 3 not implemented.
        assertThat(result.exit()).isEqualTo(3);
        assertThat(result.err()).contains("test_bool").contains("not implemented");
    }

    /**
     * A switch is either honoured or refused by name, never quietly swallowed.
     *
     * <p>An unknown {@code -X} key is the reference's third case: it is recorded in
     * {@code sys._xoptions} even when nothing acts on it. A refusal exits 3, the harness's
     * {@code NOT_IMPLEMENTED} code, which is how a caller tells "I understood the option and cannot
     * honour it" from the usage error a letter it does not know gets.
     * The accepted switches are here because accepting one is a claim, and {@code sys.flags} has to
     * back it up: the check runs in the same child, so the flag and the switch cannot drift apart.
     */
    @Test
    void switchesAreEitherHonouredOrRefusedByName() throws Exception {
        for (String option : List.of("-b", "-bb")) {
            Result result =
                    jy3(List.of(
                            option, "-c",
                            "import sys; print(sys.flags.bytes_warning, sys.warnoptions)"));

            assertThat(result.exit()).as(option).isZero();
            assertThat(result.out())
                    .as(option)
                    .isEqualTo(option.equals("-bb")
                            ? "2 ['error::BytesWarning']\n"
                            : "1 ['default::BytesWarning']\n");
        }
        for (String key : List.of("tracemalloc", "importtime")) {
            Result result = jy3(List.of("-X", key, "-c", "import sys; print(sys._xoptions)"));

            assertThat(result.exit()).as(key).isZero();
            assertThat(result.out()).as(key).isEqualTo("{'" + key + "': True}\n");
        }

        Result digits =
                jy3(List.of(
                        "-X", "int_max_str_digits=640",
                        "-c", "import sys;"
                                + " print(sys._xoptions, sys.flags.int_max_str_digits)"));
        assertThat(digits.exit()).isZero();
        assertThat(digits.out())
                .isEqualTo("{'int_max_str_digits': '640'} 640\n");

        // The reference accepts 0 (unlimited) or a limit of at least 640 digits, and refuses both a
        // bare key and a smaller value while reading the configuration.
        for (String spelling : List.of("int_max_str_digits", "int_max_str_digits=100")) {
            Result refused =
                    jy3(List.of("-X", spelling, "-c", "print('ran')"));
            assertThat(refused.exit()).as(spelling).isEqualTo(2);
            assertThat(refused.err()).as(spelling)
                    .contains("config_init_int_max_str_digits")
                    .contains("must be >= 640 or 0 for unlimited");
        }

        // An unknown `-X` key is recorded rather than refused: the reference reports every key in
        // `sys._xoptions`, so a key this runtime does not act on is still visible to a program.
        Result anyKey = jy3(List.of("-X", "bogus", "-c", "import sys; print(sys._xoptions)"));
        assertThat(anyKey.exit()).isZero();
        assertThat(anyKey.out()).isEqualTo("{'bogus': True}\n");

        Result accepted =
                jy3(
                        List.of(
                                "-B", "-S", "-s", "-q", "-E", "-c",
                                "import sys; f = sys.flags;"
                                        + " print(f.dont_write_bytecode, f.no_site,"
                                        + " f.no_user_site, f.quiet, f.ignore_environment,"
                                        + " f.isolated)"));
        assertThat(accepted.exit()).isZero();
        // `-E` really is applied now that the standard library travels with the distribution:
        // `ignore_environment` reports it, while `isolated` stays off until `-I` asks for it.
        assertThat(accepted.out()).isEqualTo("1 1 1 1 1 0\n");

        Result repeated =
                jy3(
                        List.of(
                                "-vvv", "-b", "-P", "-OOOO", "-c",
                                "import sys; f = sys.flags;"
                                        + " print(f.verbose, f.bytes_warning, f.safe_path,"
                                        + " f.optimize)"));
        assertThat(repeated.exit()).isZero();
        assertThat(repeated.out()).isEqualTo("3 1 True 4\n");

        for (String option : List.of("-O", "-OO")) {
            Result result =
                    jy3(List.of(option, "-c", "import sys; print(__debug__, sys.flags.optimize)"));

            assertThat(result.exit()).as(option).isZero();
            assertThat(result.out()).as(option).isEqualTo(option.equals("-OO") ? "False 2\n" : "False 1\n");
        }

        Result unknown = jy3(List.of("-Z", "-c", "print('ran')"));
        assertThat(unknown.exit()).isEqualTo(2);
        assertThat(unknown.err()).contains("Unknown option: -Z");
    }

    /**
     * {@code -cp} is this launcher's own option: CPython has no JVM class path for the differential
     * oracle to answer about, so the expected answer is the one the fixture class computes in Java.
     *
     * <p>The class is compiled into a directory outside the test class path, then zipped into a jar,
     * and imported by name in every shape the option accepts — directory, jar, {@code --class-path=}
     * and one path-separated list. An import resolves only if both halves of the interop learned
     * about the entry — the package index that says {@code extras.lab} exists, and the loader that
     * fetches {@code Answer}. The same program without the option is the control: it fails with
     * {@code ModuleNotFoundError}, which is what makes the positive runs mean something.
     */
    @Test
    void theClassPathOptionLoadsAClassFromADirectoryAndFromAJar() throws Exception {
        Path classes = compileExtraClass();
        Path jar = jarUp(classes, "extras.jar");
        List<String> program = List.of(
                "-c",
                """
                from extras.lab import Answer
                print(Answer.value(), Answer.twice(21))
                """);

        Result without = jy3(program);
        assertThat(without.out()).isEmpty();
        assertThat(without.exit()).isEqualTo(1);
        assertThat(without.err()).contains("No module named 'extras'");

        for (List<String> given : List.of(
                List.of("-cp", classes.toString()),
                List.of("--class-path", jar.toString()),
                List.of("--class-path=" + jar),
                List.of("-cp", classes + File.pathSeparator + jar))) {
            List<String> arguments = new ArrayList<>(given);
            arguments.addAll(program);

            Result result = jy3(arguments);
            assertThat(result.exit()).as(given.toString()).isZero();
            assertThat(result.out()).as(given.toString()).isEqualTo("42 42\n");
            assertThat(result.err()).as(given.toString()).isEmpty();
        }
    }

    /** A class in a package of its own, compiled where the JVM's class path does not reach it. */
    private Path compileExtraClass() throws IOException {
        Path source = work.resolve("extra-src/extras/lab/Answer.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, """
                package extras.lab;

                public class Answer {
                    public static int value() {
                        return 42;
                    }

                    public static int twice(int n) {
                        return n * 2;
                    }
                }
                """);
        Path classes = Files.createDirectories(work.resolve("extra-classes"));
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertThat(compiler).as("a JDK is running these tests").isNotNull();
        int status = compiler.run(null, null, null, "-d", classes.toString(), source.toString());
        assertThat(status).as("compile the class path fixture").isZero();
        return classes;
    }

    /** The same class files as one jar, which is the other shape {@code -cp} accepts. */
    private Path jarUp(Path classes, String name) throws IOException {
        Path jar = work.resolve(name);
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar));
                Stream<Path> files = Files.walk(classes)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                out.putNextEntry(new JarEntry(
                        classes.relativize(file).toString().replace(File.separatorChar, '/')));
                out.write(Files.readAllBytes(file));
                out.closeEntry();
            }
        }
        return jar;
    }

    // --- running -------------------------------------------------------------------------
    //
    // The process plumbing is Jy3Process, shared with the interop tests: two copies of "start the
    // launcher, drain both streams, refuse to wait forever" drift, and the drift looks like a product
    // bug when it shows up in only one of them.

    private Result jy3(List<String> arguments) throws Exception {
        return Jy3Process.run(work, Jy3Process.jy3Command(), arguments, null);
    }

    private Result jy3(Path script) throws Exception {
        return jy3(List.of(script.toString()));
    }

    private Result jy3(List<String> arguments, String stdin) throws Exception {
        return Jy3Process.run(work, Jy3Process.jy3Command(), arguments, stdin);
    }

    private Result cpython(List<String> arguments) throws Exception {
        return Jy3Process.run(work, cpythonCommand(), arguments, null);
    }

    private Result cpython(Path script) throws Exception {
        return cpython(List.of(script.toString()));
    }

    private Result cpython(List<String> arguments, String stdin) throws Exception {
        return Jy3Process.run(work, cpythonCommand(), arguments, stdin);
    }

    private static List<String> cpythonCommand() {
        return cpythonCommand(List.of());
    }

    /** The reference interpreter, with any interpreter options ahead of the script. */
    private static List<String> cpythonCommand(List<String> options) {
        String configured = System.getProperty("jython3.refPython");
        if (configured == null || configured.isEmpty()) {
            configured = System.getenv("JY3_REF_PYTHON");
        }
        List<String> command =
                new ArrayList<>(
                        List.of(configured == null || configured.isEmpty() ? "python3.14" : configured));
        command.addAll(options);
        return command;
    }

    private static List<String> commandOptions(List<String> program, List<String> arguments) {
        List<String> options = new ArrayList<>();
        options.add("-c");
        options.add(program.get(0));
        options.addAll(arguments);
        return options;
    }

    private Path write(String name, String source) throws IOException {
        return Jy3Process.write(work, name, source);
    }

    /** M1's acceptance script, kept in one place so the test and a human run the same file. */
    private static String resource(String name) {
        return Jy3Process.resource(name);
    }

    /** The part of a launcher complaint that names neither the program nor the working directory. */
    private static String complaint(String stderr) {
        int at = stderr.indexOf("can't open file");
        return at < 0 ? stderr : stderr.substring(at);
    }
}
