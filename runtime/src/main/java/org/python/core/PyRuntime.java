package org.python.core;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The state one interpreter process owns: the builtins namespace, the {@code sys} module, the two text
 * streams, and the modules that have been imported.
 *
 * This is deliberately the only global in the runtime. It is what {@code LOAD_NAME}'s fallback to
 * builtins reads, what {@code import} answers from, and what {@code print} writes through — so it has
 * to exist before the first frame does, and be the same one for every frame after.
 *
 * <p>One process runs one interpreter, single-threaded, as CPython's own {@code PyRuntimeState} still
 * assumes. Free-threading changes this class and nothing above it.
 */
public final class PyRuntime {

    /** The version of Python this runtime aims at, as {@code sys.hexversion} encodes it. */
    private static final int VERSION_MAJOR = 3;
    private static final int VERSION_MINOR = 14;
    private static final int VERSION_MICRO = 0;

    /**
     * How far into that release this runtime claims to be: a final one, of no serial.
     *
     * <p>Both halves are kept because {@code sys.version_info} reads them as a name and a count while
     * {@code sys.hexversion} packs them into its low byte as CPython's {@code PY_RELEASE_LEVEL_FINAL}
     * nibble over the serial.
     */
    private static final String RELEASE_LEVEL = "final";
    private static final int RELEASE_SERIAL = 0;

    /**
     * The modules this runtime builds itself, and therefore the ones {@link BuiltinImporter} claims.
     *
     * <p>Until M4 there is no finder and no {@code sys.path}, so the answer to "is this a built-in
     * module?" is exactly this list; the reference interpreter's is longer because it also holds the
     * extension modules, which are imports this runtime answers in Java instead.
     */
    private static final String[] BUILTIN_MODULE_NAMES =
            {"builtins", "sys", "_abc", "_ast", "_datetime", "_socket", "_io", "_tokenize", "_opcode", "_signal",
                "_string", "_types", "_weakref", "itertools", "_thread", "atexit", "_imp", "_random",
                "_struct", "binascii", "zlib", "_bz2", "_lzma", "array", "mmap", "_hashlib", "_md5", "_sha1", "_sha2", "_sha3",
                "_blake2", "_codecs", "_multibytecodec", "_codecs_cn", "_codecs_hk", "_codecs_jp",
                "_codecs_kr", "_codecs_tw", "_codecs_iso2022", "errno", "math", "time", "posix", "termios",
                "_collections",
                "unicodedata", "resource", "_typing", "_testinternalcapi", "_warnings", "_operator",
                "_sre",
                "_csv", "_stat", "_symtable", "_json", "_statistics", "_functools", "_queue", "zxJDBC",
                "_elementtree", "_sysconfig", "_suggestions", "cmath", "_bisect", "_heapq", "_uuid", "_hmac",
                "_locale", "_asyncio", "_scproxy", "_pickle", "_lsprof", "_zoneinfo"};

    /** Whether {@code name} is one of the modules this runtime builds itself. */
    static boolean isBuiltinModuleName(String name) {
        // `_scproxy` is the SystemConfiguration proxy bridge, which only macOS has; the reference
        // builds its C file only on darwin, and this runtime follows that.
        if ("_scproxy".equals(name)) {
            return platform().equals("darwin");
        }
        for (String builtIn : BUILTIN_MODULE_NAMES) {
            if (builtIn.equals(name)) {
                return true;
            }
        }
        return false;
    }

    private static PyDict builtins;
    private static PyModule sysModule;
    /** The namespace {@code sys.flags} names, kept so a setter can update a member in place. */
    private static PyStructSeq sysFlags;
    private static PyModule main;
    private static PyStream stdout;
    private static PyStream stderr;
    private static PyStream stdin;
    /**
     * What {@code sys.modules} starts out as, and the one mapping the import machinery reads.
     *
     * <p>It is a real dict because the reference interpreter's is: {@code sys.modules} answers every
     * dict question and a script may write into it. The field and the attribute are the same object
     * only until a script rebinds {@code sys.modules}, which in CPython replaces the attribute without
     * touching the interpreter's own mapping — {@code import} keeps reading this field either way.
     */
    private static PyDict modules;

    /**
     * The initialized built-in modules, which is what {@code _imp.create_builtin} answers from.
     *
     * <p>It is a table of its own rather than a view of {@link #modules} because the reference's is:
     * {@code sys.modules} holds the names a program can evict, while the interpreter's table holds the
     * modules themselves, so {@code del sys.modules['_types']} leaves the next {@code create_module}
     * with a module to hand back rather than a finder to call again.
     */
    private static final PyDict builtinModules = PyDict.empty();

    /**
     * The directories {@code import} searches, as the launcher set them: the script's directory first,
     * then {@code PYTHONPATH}. {@code sys.path} is a list over this same value, so a program that
     * rewrites the list is honoured and a program that reads it sees what this process started with.
     */
    private static List<String> sysPath = List.of("");

    /**
     * The switches the launcher read from its own command line, before {@code sys} was built.
     *
     * <p>The launcher owns the option surface, so it also owns the decision of which switches it can
     * honour. What it hands over here is only the part {@code sys} has to answer for: the {@code -W}
     * options in the order they were given, the members of {@code sys.flags} that a switch really
     * changes, and the {@code -X} keys that were accepted so {@code sys._xoptions} can list them.
     */
    public record CommandLine(
            List<String> warnOptions,
            List<String> xOptions,
            boolean devMode,
            boolean quiet,
            boolean dontWriteBytecode,
            boolean noSite,
            boolean noUserSite,
            int optimize,
            boolean isolated,
            boolean ignoreEnvironment,
            boolean utf8Mode,
            boolean warnDefaultEncoding,
            int verbose,
            int bytesWarning,
            boolean safePath,
            List<String> origArgv,
            boolean debug,
            String pycachePrefix,
            int intMaxStrDigits,
            int cpuCount) {

        /** What a launcher given no switches at all reports. */
        public static final CommandLine NONE =
                new CommandLine(
                        List.of(), List.of(), false, false, false, false, false, 0, false, false,
                        true, false, 0, 0, false, List.of("jy3"), false, null, -1, -1);
    }

    private static CommandLine commandLine = CommandLine.NONE;

    /**
     * Record what the launcher parsed; called once, before {@link #startup()}.
     *
     * <p>The decimal digit limit is applied here rather than read back later, because the runtime
     * enforces it before any Python code runs. {@code intMaxStrDigits} is -1 when neither {@code -X
     * int_max_str_digits} nor {@code PYTHONINTMAXSTRDIGITS} named one, which leaves the default.
     */
    public static void setCommandLine(CommandLine switches) {
        commandLine = switches;
        if (switches.intMaxStrDigits() >= 0) {
            Numbers.setMaxStrDigits(switches.intMaxStrDigits());
        }
    }

    /**
     * The switches the launcher recorded.
     *
     * <p>Startup reads {@code no_site} and {@code isolated} back out of {@code sys.flags}, but the
     * launcher also uses this to decide whether {@code site} should be imported at all, and the
     * harness entry point has no switches of its own to ask.
     */
    public static CommandLine commandLine() {
        return commandLine;
    }

    /**
     * The {@code -W} switches the launcher read, in order, after {@code PYTHONWARNINGS}.
     *
     * <p>The launcher asks for them when it decides whether to import {@code warnings} before user
     * code runs: the reference loads the module during startup whenever it has options to replay,
     * which is what makes {@code sys.modules['warnings']} exist under {@code -Wi} and what prints the
     * complaint about an option the filter syntax cannot parse.
     */
    public static List<String> warnOptions() {
        return commandLine.warnOptions();
    }

    /**
     * What {@code sys.getrecursionlimit} answers and what {@link Interpreter} enforces: the number of
     * Python frames a thread may stack before a call raises {@code RecursionError}. The reference's
     * default is 1000, and it is what a program reads here until it sets another.
     */
    private static int recursionLimit = 1000;

    /** The limit a call compares its frame count against. */
    static int recursionLimit() {
        return recursionLimit;
    }

    /**
     * The pair {@code sys.get_asyncgen_hooks} answers and {@code sys.set_asyncgen_hooks} replaces.
     *
     * <p>{@code asyncio.base_events} saves these around {@code run_forever} and restores them after, and
     * {@code asyncio.runners} reads them to decide whether it is the owner of the hooks. They are read
     * at the two moments the reference reads them: {@link PyAsyncGenerator} reports a body to
     * {@code firstiter} when the hooks are initialized, and captures {@code finalizer} then so the
     * object can owe it at collection time.
     */
    private static PyObject asyncgenFirstiter = PyNone.INSTANCE;

    private static PyObject asyncgenFinalizer = PyNone.INSTANCE;

    /** The firstiter hook a new async generator reports itself to, or {@code None}. */
    static PyObject asyncgenFirstiter() {
        return asyncgenFirstiter;
    }

    /** The finalizer an async generator captures when its hooks are first initialized, or {@code None}. */
    static PyObject asyncgenFinalizer() {
        return asyncgenFinalizer;
    }

    /**
     * What {@code sys.get_coroutine_origin_tracking_depth} answers and {@code
     * sys.set_coroutine_origin_tracking_depth} replaces.
     *
     * <p>{@code asyncio.base_events._set_coroutine_origin_tracking} saves this around
     * {@code run_forever} and restores it afterwards, so an event loop in debug mode can attribute a
     * coroutine to the instruction that created it. This runtime's coroutine values do not carry a
     * {@code cr_origin} — a coroutine here is a frame this runtime steps, with no creation site
     * recorded — so the number is stored and handed back and nothing reads it. The milestone notes
     * record the gap rather than pretend an origin was captured.
     */
    private static int coroutineOriginTrackingDepth;

    /**
     * The compiler an imported source file goes through, installed by the layer that owns one.
     *
     * <p>The design rule that keeps {@code runtime} below {@code front} lives here: a finder can find
     * a {@code .py} file and a loader can read it, but only the embedding layer can turn its text into
     * code, so it hands that ability in rather than the runtime reaching up for it.
     */
    private static SourceCompiler sourceCompiler;

    /**
     * A parser handed in on its own, for {@code ast.parse} while the installed compiler cannot yet
     * answer a tree.
     *
     * <p>The native front end grows from a tokenizer to a parser before it can produce code, and
     * {@code ast.parse} only ever wants the tree. Installing one narrow object therefore lets the
     * AST seam be exercised without pretending a compiler exists; when a compiler is installed it
     * is still the one that evaluates the constructor text against {@code _ast}.
     */
    private static AstParser astParser;

    /**
     * The format the installed front end writes its code objects as, for the caches {@code py_compile}
     * and {@code compileall} write and {@code SourcelessFileLoader} reads.
     *
     * <p>Installed beside {@link #sourceCompiler} and for the same design reason: only the layer that
     * built a code object knows how to put it back into bytes, so that ability is handed down rather
     * than reached up for.
     */
    private static CodeCacheFormat codeCacheFormat;

    /** The builder for a marshal {@code TYPE_CODE} record, when the handed-in format also owns that. */
    private static CodeMarshalFormat codeMarshalFormat;

    /**
     * One item of {@code tstate->exc_info}: the exception a handler is running for, and the item the
     * handler outside it was running for.
     *
     * <p>The chain is there because CPython's two reads of it differ. Every ordinary one — {@code
     * sys.exc_info()}, a bare {@code raise}, the implicit {@code __context__} — goes through {@code
     * _PyErr_GetTopmostException}, which steps past the items holding nothing. {@code PUSH_EXC_INFO} and
     * {@code _PyErr_ChainStackItem} read the head itself, and that is what lets a generator which is
     * handling nothing at all chain nothing onto a {@code throw}, even though the code that stepped it is
     * standing in a handler of its own.
     */
    private static final class Handled {
        private PyObject value;
        private final Handled outer;

        Handled(PyObject value, Handled outer) {
            this.value = value;
            this.outer = outer;
        }
    }

    /**
     * The head of that chain — per thread, because CPython's is per thread state.
     *
     * <p>The bottom item belongs to the thread and is never taken off; {@code None} in it is CPython's
     * "no handler here", which the walking read above moves straight past.
     */
    private static final ThreadLocal<Handled> handledException =
            ThreadLocal.withInitial(() -> new Handled(PyNone.INSTANCE, null));

    /** What a milestone has installed to answer imports the runtime cannot. */
    private static final List<ModuleFinder> finders = new ArrayList<>();

    private PyRuntime() {
    }

    /** Build the namespaces. Idempotent, because a caller may not know whether it is first. */
    public static synchronized void startup() {
        if (builtins != null) {
            return;
        }
        // The streams exist before sys, because sys's dictionary holds them. `LC_CTYPE` decides what
        // they report, exactly as it does in the reference: PEP 538's coercion runs first (a C
        // locale becomes C.UTF-8 unless `LC_ALL` pins it or `PYTHONCOERCECLOCALE=0`, rewriting the
        // environment and, on request, printing a warning), then the C locale — the one coercion
        // could not reach — leaves reading and writing on `ascii`, while every other locale keeps
        // the `utf-8` this runtime reads and writes throughout. Reading and writing default to
        // `surrogateescape` in the C and
        // coercion-target locales and in UTF-8 mode, and to `strict` elsewhere — measured,
        // `sys.stdin.errors`. The report on stderr keeps `backslashreplace` either way, so writing
        // the exception text cannot itself fail. `reconfigure` writes this same pair into the two
        // writable streams when it is asked without an `errors`. PYTHONIOENCODING replaces both
        // facts: a non-empty encoding names all three streams (and an absent or empty `:errors`
        // part means `strict`), while an encoding that is left out, as in `:ignore` or `:`, keeps
        // the locale's encoding and only an explicit non-empty errors part overrides its handler.
        LocaleModule.Startup locale = LocaleModule.startupLocale(commandLine.ignoreEnvironment());
        if (locale.coerced()) {
            PosixModule.startupEnvironment("LC_CTYPE", locale.ctype());
        }
        if (locale.warning() != null) {
            System.err.print(locale.warning());
            System.err.flush();
        }
        String ioEncoding = locale.ascii() ? "ascii" : null;
        String ioErrors =
                commandLine.utf8Mode() || locale.surrogateEscape() ? "surrogateescape" : "strict";
        if (!commandLine.ignoreEnvironment()) {
            String spelled = System.getenv("PYTHONIOENCODING");
            if (spelled != null && !spelled.isEmpty()) {
                int colon = spelled.indexOf(':');
                String encoding = colon < 0 ? spelled : spelled.substring(0, colon);
                String errors = colon < 0 ? "strict" : spelled.substring(colon + 1);
                if (!encoding.isEmpty()) {
                    ioEncoding = CodecsModule.displayName(encoding);
                    ioErrors = errors.isEmpty() ? "strict" : errors;
                } else if (!errors.isEmpty()) {
                    ioErrors = errors;
                }
            }
        }
        stdout = new PyStream("<stdout>",
                new FileOutputStream(FileDescriptor.out), 1,
                ioEncoding, ioErrors, System.console() != null);
        stderr = new PyStream("<stderr>",
                new FileOutputStream(FileDescriptor.err), 2,
                ioEncoding, "backslashreplace", true);
        // `input` reads this one, and `PyFile_GetLine` asks it for a line rather than the descriptor.
        stdin = new PyStream("<stdin>", System.in, 0, ioEncoding, ioErrors);

        modules = PyDict.empty();
        builtins = Builtins.namespace();
        sysModule = buildSys();
        PyModule home = new PyModule("builtins", builtins);
        // The C half of `functools`: `functools.py` swaps its Python `partial` for this module's when
        // the import succeeds, and the sentence a bare `partial()` raises is part of what a program
        // reads. The two placeholder names travel with it because the reference's import asks for all
        // three at once; `reduce`, `cmp_to_key` and `_lru_cache_wrapper` stay absent, so `functools`
        // keeps the Python bodies it defines for them.
        PyModule functoolsModule = FunctoolsModule.newAccelerator();
        // `annotationlib` stays filed here even when a standard library is present: the reference's
        // file leans on a dict-subclass `globals` every function accepts and on `function.__builtins__`,
        // neither of which this runtime has yet, so the module it loads is the built-in one. The
        // module-metadata corpus compares it against the reference by shape (`__name__`, parent, loader
        // identity, the spec's fields), which the built-in answers the same way a file would. Filing it
        // at startup is what `test_functools`'s `@cpython_only` lazy-import probe measures as a
        // deviation; the built-in module is the answer every other reader needs.
        PyModule annotationLib = AnnotationLib.newModule();
        // `string.templatelib` is deliberately not filed here: it is a Python module in the reference,
        // so a reachable standard library supplies it, and only a run with no such library falls back
        // on the stub `rebuild` builds. Filing the stub at startup would put it in `sys.modules` ahead
        // of the file and keep `import string.templatelib` from binding the child on its parent, which
        // is what the module-metadata corpus measures.
        // `importlib.util` is a submodule of `importlib`, so the parent holds it as an attribute
        // before either is filed: `import importlib.util` then reads the one this runtime built.
        PyModule importLib = Importlib.newModule();
        // The file-naming half of the import machinery, which `py_compile` imports at module scope
        // and whose four names `importlib.util` re-publishes, so it is built before util is.
        PyModule bootstrapExternal = ImportlibExternal.newModule();
        PyModule importLibUtil = Importlib.newUtil(bootstrapExternal);
        PyModule machinery = Importlib.newMachinery();
        PyModule zipImport = ZipImport.newModule();
        importLib.set("util", importLibUtil);
        importLib.set("machinery", machinery);
        importLib.set("_bootstrap_external", bootstrapExternal);
        // The module whose classes and functions predate it: `_io` gathers the streams under the
        // names the reference files them with.
        PyModule ioModule = Io.newModule();
        // The one name `tokenize.py` takes from C, which is what `traceback.py` imports at module scope.
        PyModule tokenizeModule = TokenizeModule.newModule();
        // The C half of `opcode`, which `dis` imports and `inspect` reaches through it.
        PyModule opcodeModule = OpcodeModule.newModule();
        // The C half of `signal`, which `unittest` reaches through `unittest.signals`.
        PyModule signalModule = SignalModule.newModule();
        // The two helpers `string.Formatter` is built on, which the `string` package imports at module
        // scope — the first import of `logging`, and so of `test.support`.
        PyModule stringModule = StringModule.newModule();
        // The two module objects whose names are types this runtime already had, and the seven the
        // class system cannot make yet: they are gathered here so that a program can ask a type's name
        // and module without importing the Python wrapper, `types` or `weakref`.
        PyModule typesModule = TypesModule.newModule();
        PyModule weakrefModule = Weakref.newModule();
        // The two extension modules `reprlib` imports at its top, and the ones that let the first
        // standard-library module written in Python run on top of this runtime's own machinery.
        PyModule itertoolsModule = Itertools.newModule();
        PyModule threadModule = ThreadModule.newModule();
        // `atexit` is not filed at startup: the reference builds it on first import, and a startup
        // with `-S` must not show it in `sys.modules`. `builtinModule` builds it on demand.
        // `test.support.import_helper` imports it at module scope; what it asks for is answered
        // against this runtime's own module tables.
        PyModule impModule = ImpModule.newModule();
        // The frozen half of the import machinery. `pydoc` imports it by its private name for one
        // function, `_load`, and the reference publishes the same module object under two names:
        // `importlib._bootstrap` and `_frozen_importlib`.
        PyModule bootstrap = ImportlibBootstrap.newModule(
                bootstrapExternal, importLibUtil, impModule, threadModule, weakrefModule);
        importLib.set("_bootstrap", bootstrap);
        // `random.py` is written as `class Random(_random.Random)`, so the whole module is the base
        // type and the six rows it files.
        PyModule randomModule = RandomModule.newModule();
        // `test.support.os_helper` normalizes a file name with this module on `darwin`, and every
        // test target imports that helper at module scope.
        PyModule unicodeDataModule = UnicodeDataModule.newModule();
        // `test.support` reads and lowers the core-file and stack limits at import time, and every one
        // of the seven criterion targets imports it.
        PyModule resourceModule = ResourceModule.newModule();
        // The C half of `typing`, which `typing.py` imports on its first line: `TypeVar` and the rest
        // of the type-parameter family are types this runtime declares, `Generic` included.
        PyModule typingModule = TypingModule.newModule();
        PyModule structModule = StructModule.newModule();
        PyModule binasciiModule = BinasciiModule.newModule();
        // The two compression/hash extension modules the standard library writes against: `zipfile`
        // and `shutil` reach `zlib` directly, and `hashlib.py` is a wrapper that needs `_hashlib`
        // plus the four constructor families it can fall back to.
        PyModule zlibModule = ZlibModule.newModule();
        PyModule bz2Module = Bz2Module.newModule();
        PyModule lzmaModule = LzmaModule.newModule();
        // The frame codec `compression.zstd` is written over; the Python layer, `_zstdfile.py` and
        // `tarfile`'s zstd branch all reach it through this one module.
        PyModule zstdModule = ZstdModule.newModule();
        // The collector `cProfile` is written against: it claims `sys.monitoring`'s own profiler slot
        // (tool 2, named "cProfile") and records through the events the interpreter fires.
        PyModule lsprofModule = LsprofModule.newModule();
        // `test_hashlib` imports this before any of its hashing: the reference's own `array` is a
        // C module, and the tests use it as a bytes-like sink for the digest constructors. It is built
        // on first import rather than here because its module exec registers the type with
        // `collections.abc`, which is a Python module and cannot be reached while sys is still being put
        // together; see `builtinModule`.
        PyModule[] hashlibModules = HashlibModule.newModules();
        PyModule errnoModule = ErrnoModule.newModule();
        PyModule codecsModule = CodecsModule.newModule();
        PyModule operatorModule = OperatorModule.newModule();
        PyModule mathModule = MathModule.newModule();
        PyModule timeModule = TimeModule.newModule();
        // The two modules `re` needs before any of its own Python code can run: the engine boundary
        // and the one decorator `re/__init__.py` imports at module scope.
        // `_sre` is not filed at startup either: `re` imports it when it needs the engine, and a
        // startup must not carry the name. `builtinModule` builds and keeps it on demand.
        // The one module `warnings` needs at module scope, under both the private and the public
        // name: `_py_warnings` asks for `_contextvars` and a program imports `contextvars`.
        PyModule contextvarsModule = ContextvarsModule.newModule();
        // The filesystem and environment calls `os` re-exports, and the one container `collections`
        // cannot import without: `contextlib` imports `deque` from there at module scope.
        PyModule posixModule = PosixModule.newModule();
        // The terminal line-discipline calls `tty.py` and `pty.py` are written against. The JVM has no
        // line discipline, so the module answers the errno the reference's own ioctl gives here and
        // refuses the terminal itself by name: see `TermiosModule`.
        PyModule termiosModule = TermiosModule.newModule();
        // The raw symbol-table entries `symtable.py` wraps. The parser is the compiler's, so the tree
        // crosses the compiler seam as text; see `SymtableModule` and `SourceCompiler#symtable`.
        PyModule symtableModule = SymtableModule.newModule();
        // The C half of `stat`: the constants `stat.py` falls back on, whose macOS values differ from
        // the Python ones, and `filemode`, which the fallback spells in Python. `stat.py` imports it
        // last with `from _stat import *`, so these values win when the module exists.
        PyModule statModule = StatModule.newModule();
        // `csv.py` imports `_csv` at module scope, and `csv` is imported by `test_csv` and by much of
        // the tooling the tests reach for.
        PyModule csvModule = CsvModule.newModule();
        // `queue.py` takes `SimpleQueue` and `Empty` from `_queue`; the rest of `queue` is Python.
        PyModule queueModule = QueueModule.newModule();
        // `json` takes `scanstring` and the two escapers from `_json` when it is importable and keeps
        // its Python scanner and encoder until `make_scanner` and `make_encoder` exist here.
        PyModule jsonModule = JsonModule.newModule();
        // The one accelerator `statistics.py` reaches for at the end of the file, replacing its own
        // Wichura approximation when the import succeeds.
        PyModule statisticsModule = StatisticsModule.newModule();
        // `sysconfig` reads both build flags from here, and `traceback` asks the chooser this
        // runtime already uses for its own suggestions.
        PyModule sysconfigModule = SysconfigModule.newModule();
        PyModule suggestionsModule = SuggestionsModule.newModule();
        // `cmath` is written in C in the reference; here it is a transcription of the same tables.
        PyModule cmathModule = CmathModule.newModule();
        // The C accelerators `bisect` and `heapq` import when they are available.
        PyModule bisectModule = BisectModule.newModule();
        PyModule heapqModule = HeapqModule.newModule();
        // The built-in halves `uuid` and `hmac` probe before their pure-Python fallbacks.
        PyModule uuidModule = UuidModule.newModule();
        PyModule hmacModule = HmacModule.newModule();
        // `locale.py` takes the constants, the six functions and `Error` from `_locale` at module scope.
        PyModule localeModule = LocaleModule.newModule();
        // The two modules `subprocess` imports: the C fork/exec half, which this runtime answers over
        // ProcessBuilder, and the readiness call `selectors` needs before `communicate` can loop.
        PyModule posixSubprocessModule = PosixSubprocessModule.newModule();
        PyModule selectModule = SelectModule.newModule();
        PyModule collectionsModule = CollectionsModule.newModule();
        // The collector's control surface, which `test_generators` and `test_descr` import first.
        PyModule gcModule = GcModule.newModule();
        // The byte format `test_exceptions` asks for by name and `importlib` reaches for when it
        // caches code.
        PyModule marshalModule = MarshalModule.newModule();
        // The probes `test_class` imports at module scope and the ones `test.support` reaches for by
        // name, and none of the rest of the reference's internal C API: see `InternalCapiModule` for
        // why each absent name is absent.
        PyModule internalCapiModule = InternalCapiModule.newModule();
        // The accelerated Future and Task `asyncio` swaps in when the module imports. `futures.py` and
        // `tasks.py` each take every name they need in one `from _asyncio import ...`, so the module has
        // to be complete: the two types and the module functions are filed together here.
        PyModule asyncioModule = AsyncioModule.newModule();
        modules.put(PyStr.interned("sys"), sysModule);
        modules.put(PyStr.interned("builtins"), home);
        modules.put(PyStr.interned("_functools"), functoolsModule);
        modules.put(PyStr.interned("annotationlib"), annotationLib);
        modules.put(PyStr.interned("importlib"), importLib);
        modules.put(PyStr.interned("importlib.util"), importLibUtil);
        modules.put(PyStr.interned("importlib.machinery"), machinery);
        modules.put(PyStr.interned("importlib._bootstrap_external"), bootstrapExternal);
        // The three frozen names the reference files at startup. The two bootstrap names are one
        // module object: `importlib._bootstrap.__name__` is `importlib._bootstrap` and its
        // `__spec__.name` is `_frozen_importlib`, exactly as the reference publishes them.
        modules.put(PyStr.interned("importlib._bootstrap"), bootstrap);
        modules.put(PyStr.interned("_frozen_importlib"), bootstrap);
        modules.put(PyStr.interned("_frozen_importlib_external"), bootstrapExternal);
        modules.put(PyStr.interned("zipimport"), zipImport);
        modules.put(PyStr.interned("_io"), ioModule);
        modules.put(PyStr.interned("_tokenize"), tokenizeModule);
        modules.put(PyStr.interned("_opcode"), opcodeModule);
        modules.put(PyStr.interned("_signal"), signalModule);
        modules.put(PyStr.interned("_string"), stringModule);
        modules.put(PyStr.interned("_types"), typesModule);
        modules.put(PyStr.interned("_weakref"), weakrefModule);
        modules.put(PyStr.interned("itertools"), itertoolsModule);
        modules.put(PyStr.interned("_thread"), threadModule);
        modules.put(PyStr.interned("_imp"), impModule);
        modules.put(PyStr.interned("_random"), randomModule);
        modules.put(PyStr.interned("unicodedata"), unicodeDataModule);
        modules.put(PyStr.interned("resource"), resourceModule);
        modules.put(PyStr.interned("_posixsubprocess"), posixSubprocessModule);
        modules.put(PyStr.interned("select"), selectModule);
        modules.put(PyStr.interned("_typing"), typingModule);
        modules.put(PyStr.interned("_struct"), structModule);
        modules.put(PyStr.interned("_csv"), csvModule);
        modules.put(PyStr.interned("_queue"), queueModule);
        modules.put(PyStr.interned("_json"), jsonModule);
        modules.put(PyStr.interned("_statistics"), statisticsModule);
        modules.put(PyStr.interned("_sysconfig"), sysconfigModule);
        modules.put(PyStr.interned("_suggestions"), suggestionsModule);
        modules.put(PyStr.interned("cmath"), cmathModule);
        modules.put(PyStr.interned("_bisect"), bisectModule);
        modules.put(PyStr.interned("_heapq"), heapqModule);
        modules.put(PyStr.interned("_uuid"), uuidModule);
        modules.put(PyStr.interned("_hmac"), hmacModule);
        modules.put(PyStr.interned("_locale"), localeModule);
        modules.put(PyStr.interned("binascii"), binasciiModule);
        modules.put(PyStr.interned("zlib"), zlibModule);
        modules.put(PyStr.interned("_bz2"), bz2Module);
        modules.put(PyStr.interned("_lzma"), lzmaModule);
        modules.put(PyStr.interned("_zstd"), zstdModule);
        modules.put(PyStr.interned("_lsprof"), lsprofModule);
        for (PyModule hashlibModule : hashlibModules) {
            modules.put(PyStr.interned(((PyStr) hashlibModule.get("__name__")).getValue()), hashlibModule);
        }
        modules.put(PyStr.interned("errno"), errnoModule);
        modules.put(PyStr.interned("_codecs"), codecsModule);
        // The CJK codec family. `_multibytecodec` holds the four base types and the six language
        // modules answer `getcodec`, which is what every `encodings/*.py` in this family imports.
        for (String cjk : MultibyteCodecModule.MODULES) {
            modules.put(PyStr.interned(cjk), MultibyteCodecModule.newModule(cjk));
        }
        modules.put(PyStr.interned("_operator"), operatorModule);
        modules.put(PyStr.interned("math"), mathModule);
        modules.put(PyStr.interned("time"), timeModule);
        // `functools` itself is deliberately not filed: a reachable standard library supplies its
        // `functools.py`, and only a run with no such library reaches `rebuild`'s built-in shape.
        // The `_functools` accelerator it imports is filed above, so that module's C-level `partial`
        // is the one a program gets in either case.
        modules.put(PyStr.interned("_contextvars"), contextvarsModule);
        // `contextvars` is not filed here: the reachable standard library supplies its `contextvars.py`,
        // whose last statement registers `Context` as a `collections.abc.Mapping`.
        modules.put(PyStr.interned("posix"), posixModule);
        modules.put(PyStr.interned("termios"), termiosModule);
        modules.put(PyStr.interned("_symtable"), symtableModule);
        modules.put(PyStr.interned("_stat"), statModule);
        modules.put(PyStr.interned("_collections"), collectionsModule);
        modules.put(PyStr.interned("gc"), gcModule);
        modules.put(PyStr.interned("marshal"), marshalModule);
        modules.put(PyStr.interned("_testinternalcapi"), internalCapiModule);
        modules.put(PyStr.interned("_asyncio"), asyncioModule);
        // The SystemConfiguration proxy dictionary `urllib.request` reads while it imports on macOS.
        // Only macOS builds this in the reference; see `ScproxyModule` for how it is read.
        if (platform().equals("darwin")) {
            modules.put(PyStr.interned("_scproxy"), ScproxyModule.newModule());
        }
        // `_imp.create_builtin` answers from a table of its own rather than from `sys.modules`, so a
        // program that evicts a name — `import_fresh_module` does exactly that with
        // `del sys.modules['_types']` — does not unbuild the module; the next `create_module` still
        // finds it. This is that table. The three names built on first import are added when they are
        // built, in `builtinModule`.
        for (String builtIn : BUILTIN_MODULE_NAMES) {
            // `atexit` is deliberately not cached here: the reference builds a new module object on
            // every import after an eviction, while the callbacks live in interpreter state and are
            // therefore shared. `builtinModule` builds that fresh object on demand.
            if (builtIn.equals("atexit")) {
                continue;
            }
            PyObject module = modules.get(PyStr.interned(builtIn));
            if (module != null) {
                builtinModules.put(PyStr.interned(builtIn), module);
            }
        }
        // `string` itself is deliberately not filed here: when a standard library is reachable its
        // `string/__init__.py` is the package every caller means, and only a run with no `string`
        // module anywhere gets the stub {@link #buildStringPackage()} builds, through `rebuild`.
        // The two modules CPython builds during initialization are imported from built-in code, so
        // their loader is the one loader that answers without a finder, and their spec says the same:
        // origin 'built-in', no search locations. The order of the three writes is the order the
        // reference's dictionaries are measured in.
        for (PyModule builtIn : new PyModule[] {home, sysModule}) {
            String name = ((PyStr) builtIn.get("__name__")).getValue();
            markBuiltIn(builtIn, name);
        }
        belongTo(home);
        belongTo(sysModule);
        belongTo(functoolsModule);
        belongTo(annotationLib);
        belongTo(importLib);
        belongTo(importLibUtil);
        belongTo(machinery);
        belongTo(bootstrapExternal);
        belongTo(bootstrap);
        belongTo(zipImport);
        belongTo(ioModule);
        belongTo(tokenizeModule);
        belongTo(signalModule);
        belongTo(stringModule);
        belongTo(typesModule);
        belongTo(weakrefModule);
        belongTo(itertoolsModule);
        belongTo(threadModule);
        belongTo(impModule);
        belongTo(randomModule);
        belongTo(unicodeDataModule);
        belongTo(resourceModule);
        belongTo(typingModule);
        belongTo(structModule);
        belongTo(binasciiModule);
        belongTo(zlibModule);
        belongTo(zstdModule);
        for (PyModule hashlibModule : hashlibModules) {
            belongTo(hashlibModule);
        }
        belongTo(errnoModule);
        belongTo(codecsModule);
        belongTo(mathModule);
        belongTo(timeModule);
        belongTo(contextvarsModule);
        belongTo(marshalModule);
        belongTo(posixModule);
        belongTo(csvModule);
        belongTo(queueModule);
        belongTo(jsonModule);
        belongTo(statisticsModule);
        belongTo(bisectModule);
        belongTo(heapqModule);
        belongTo(uuidModule);
        belongTo(hmacModule);
        belongTo(localeModule);
        belongTo(collectionsModule);
        belongTo(gcModule);
        belongTo(asyncioModule);
    }

    /**
     * The three metadata writes every built-in module carries, in the order the reference makes them.
     *
     * <p>Called from a module's own builder right after its {@code __doc__}, because a dictionary keeps
     * insertion order and the reference lists {@code __package__}, {@code __loader__} and {@code __spec__}
     * before any of the module's own names.
     */
    static void markBuiltIn(PyModule module, String name) {
        module.set("__package__", PyStr.of(""));
        module.set("__loader__", BuiltinImporter.type());
        module.set("__spec__", PyModuleSpec.builtin(name, BuiltinImporter.type()));
    }

    /**
     * Where the modules this runtime builds for itself are said to live.
     *
     * <p>Nothing is read from here: those modules exist because this runtime implements them, and a
     * {@code SourceFileLoader} spec still has to name an origin for {@code __file__},
     * {@code __spec__.origin} and the {@code __cached__} derived from them. The prefix is the only
     * part a script could tell apart from an installed interpreter's, so the corpus reads the tail.
     */
    static final String STDLIB = "/usr/local/lib/python3.14";

    /**
     * The directory a module this runtime builds should report as its own.
     *
     * <p>When a standard library is reachable, that directory is the one on {@code sys.path} holding
     * {@code os.py}, so a module built here and the same module loaded from a file afterward share an
     * origin: `del sys.modules['annotationlib']; import annotationlib` then finds the file where the
     * built-in said it was. A run with no library keeps the fixed prefix.
     */
    private static String stdlib() {
        for (String entry : sysPath) {
            if (!entry.isEmpty() && Files.isRegularFile(Path.of(entry, "os.py"))) {
                return entry;
            }
        }
        return STDLIB;
    }

    /** The same directory, for the module builders that live in classes of their own. */
    static String stdlibRoot() {
        return stdlib();
    }

    /**
     * {@code string}: the package whose {@code templatelib} this runtime answers for itself.
     *
     * <p>Only what a script can see is here. The package's own constants and functions are not
     * carried yet; {@code __file__}, {@code __cached__} and the spec are, because
     * {@code string.templatelib}'s parent has to exist before the child can be found again.
     */
    private static PyModule buildStringPackage() {
        String directory = stdlib() + "/string";
        String origin = directory + "/__init__.py";
        PySourceFileLoader loader = new PySourceFileLoader("string", origin);
        PyModuleSpec spec = PyModuleSpec.source("string", loader, origin, directory);
        PyModule module = new PyModule("string");
        module.set("__doc__", PyStr.of("A collection of string constants."));
        module.set("__package__", PyStr.of("string"));
        module.set("__loader__", loader);
        module.set("__spec__", spec);
        module.set("__file__", Slots.getAttr(spec, "origin"));
        module.set("__cached__", Slots.getAttr(spec, "cached"));
        module.set("__path__", Slots.getAttr(spec, "submodule_search_locations"));
        // Bound here as `import string.templatelib` would bind it on the parent, unless a program
        // dropped the child from `sys.modules` and has not asked for it again.
        PyObject child = modules.get(PyStr.interned("string.templatelib"));
        if (child != null) {
            module.set("templatelib", child);
        }
        return namespace(module);
    }

    /**
     * {@code string.templatelib}: the two types a t-string literal produces and the two helpers PEP 750
     * files beside them.
     *
     * <p>The module is built here rather than read from disk, but it reports the metadata a
     * {@code SourceFileLoader} would give it: an origin under {@link #STDLIB}, the bytecode path
     * derived from that origin, and a loader whose {@code name} is the dotted name. Without those, a
     * script that compares {@code __spec__.origin} with {@code __file__} would see a module no loader
     * could have produced.
     */
    private static PyModule buildTemplateLib() {
        String directory = stdlib() + "/string";
        String origin = directory + "/templatelib.py";
        PySourceFileLoader loader = new PySourceFileLoader("string.templatelib", origin);
        PyModuleSpec spec = PyModuleSpec.source("string.templatelib", loader, origin, null);
        PyModule module = new PyModule("string.templatelib");
        module.set("__doc__", PyStr.of("Support for template string literals (t-strings)."));
        module.set("__package__", PyStr.of("string"));
        module.set("__loader__", loader);
        module.set("__spec__", spec);
        module.set("__file__", Slots.getAttr(spec, "origin"));
        module.set("__cached__", Slots.getAttr(spec, "cached"));
        module.set("Template", PyType.TEMPLATE);
        module.set("Interpolation", PyType.INTERPOLATION);
        module.set("convert", new PyNativeFunction("convert", PyRuntime::templateConvert)
                .documented("Convert *obj* using formatted string literal semantics."));
        module.set("_template_unpickle",
                new PyNativeFunction("_template_unpickle", PyRuntime::templateUnpickle));
        return namespace(module);
    }

    /**
     * {@code convert(obj, conversion, /)}: the {@code !s}, {@code !r} and {@code !a} applied by hand.
     *
     * <p>The argument errors are a Python function's rather than a clinic's, because the reference
     * writes this one in {@code string/templatelib.py}; the shapes below are the ones its binder gives.
     */
    private static PyObject templateConvert(PyObject[] args, String[] kwNames) {
        int keywords = kwNames == null ? 0 : kwNames.length;
        int positional = Arguments.positional(args, kwNames);
        boolean objByKeyword = false;
        boolean conversionByKeyword = false;
        PyObject conversionValue = null;
        for (int i = 0; i < keywords; i++) {
            if (kwNames[i].equals("obj")) {
                objByKeyword = true;
            } else if (kwNames[i].equals("conversion")) {
                conversionByKeyword = true;
                conversionValue = args[positional + i];
            } else {
                throw Slots.typeError(
                        "convert() got an unexpected keyword argument '%s'", kwNames[i]);
            }
        }
        if (objByKeyword) {
            throw Slots.typeError(
                    "convert() got some positional-only arguments passed as keyword arguments: 'obj'");
        }
        if (positional > 2) {
            throw Slots.typeError(
                    "convert() takes 2 positional arguments but %d were given", positional);
        }
        if (positional == 2 && conversionByKeyword) {
            throw Slots.typeError("convert() got multiple values for argument 'conversion'");
        }
        if (positional == 0 && !conversionByKeyword) {
            throw Slots.typeError(
                    "convert() missing 2 required positional arguments: 'obj' and 'conversion'");
        }
        if (positional == 0) {
            throw Slots.typeError("convert() missing 1 required positional argument: 'obj'");
        }
        if (positional == 1 && !conversionByKeyword) {
            throw Slots.typeError("convert() missing 1 required positional argument: 'conversion'");
        }
        PyObject obj = args[0];
        PyObject conversion = positional == 2 ? args[1] : conversionValue;
        if (conversion == PyNone.INSTANCE) {
            return obj;
        }
        if (conversion instanceof PyStr spec) {
            switch (spec.getValue()) {
                case "s":
                    return PyStr.of(Slots.str(obj));
                case "r":
                    return PyStr.of(Slots.repr(obj));
                case "a":
                    return PyStr.of(Percent.ascii(Slots.repr(obj)));
                default:
                    break;
            }
        }
        throw Slots.valueError("invalid conversion specifier: %s", Slots.str(conversion));
    }

    /**
     * {@code _template_unpickle(*args)}: the halves a {@code Template.__reduce__} handed out, zipped
     * back into constructor arguments.
     *
     * <p>It is a Python function in the reference, so a wrong number of arguments is its own
     * {@code ValueError}; each half is any iterable, and the shorter one is padded with nothing.
     */
    private static PyObject templateUnpickle(PyObject[] args, String[] kwNames) {
        if (kwNames != null && kwNames.length > 0) {
            throw Slots.typeError(
                    "_template_unpickle() got an unexpected keyword argument '%s'", kwNames[0]);
        }
        if (args.length != 2) {
            throw Slots.valueError("Template expects tuple of length 2 to unpickle");
        }
        PyIterator strings = Slots.iterator(args[0]);
        PyIterator interpolations = Slots.iterator(args[1]);
        ArrayList<PyObject> parts = new ArrayList<>();
        while (true) {
            PyObject text = strings.nextOrNull();
            PyObject interpolation = interpolations.nextOrNull();
            if (text == null && interpolation == null) {
                break;
            }
            if (text != null) {
                parts.add(text);
            }
            if (interpolation != null) {
                parts.add(interpolation);
            }
        }
        return PyTemplate.merged(parts.toArray(new PyObject[0]));
    }

    /**
     * {@code PyModule_AddFunctions}: the module a function's dictionary is becomes the function's owner,
     * and its name the value {@code __module__} reads.
     *
     * <p>Run here rather than as each function was registered, because this runtime writes the built-in
     * table before the dictionary it lives in is wrapped in the module that owns it. Both fields show
     * through reads and nowhere through a call: {@code all.__self__} is the module and {@code all.__module__}
     * is {@code 'builtins'}, while {@code all}'s one-argument body never sees either, which is what
     * {@code ($module, iterable, /)} of its own argument table is recording.
     */
    private static void belongTo(PyModule home) {
        for (PyObject entry : home.dictionary().getItems().values()) {
            if (entry instanceof PyNativeFunction function) {
                function.belongingTo(home);
            }
        }
    }

    /** The dictionary a module frame falls back to for a name it does not define. */
    public static PyDict builtins() {
        startup();
        return builtins;
    }

    /**
     * Replay one compile-time warning at the position the reference parser reported.
     *
     * <p>Stage A compiles in another process, so a {@code SyntaxWarning} the parser raises arrives with
     * the compile request rather than from a frame here; the compiler hands it back through this door
     * and the runtime issues it where {@code compile()} was called, which is what the reference's
     * {@code PyErr_WarnExplicitObject} does. A category this runtime does not have is dropped rather
     * than invented.
     */
    public static void issueCompileWarning(
            String filename, int lineno, String category, String message) {
        issueCompileWarning(filename, lineno, category, message, null, 1, 1);
    }

    /**
     * The same, with the position the reference keeps for the warning: the physical line, the 1-based
     * column where the offending span starts, and the column just past it. A warning that the filter
     * turns into an error is reported at that span, source line and caret included.
     */
    public static void issueCompileWarning(
            String filename,
            int lineno,
            String category,
            String message,
            String text,
            int offset,
            int endOffset) {
        // The reference's warning path imports `warnings` on demand; a compile that raises the first
        // warning of a run therefore has to do the same, before a filter list exists to consult.
        if (!WarningsModule.installed() && !ensuringWarnings) {
            ensuringWarnings = true;
            try {
                importModule("warnings");
            } catch (PyRaise absent) {
                return;
            } finally {
                ensuringWarnings = false;
            }
        }
        if (!WarningsModule.installed()) {
            return;
        }
        PyObject type = builtins().get(PyStr.interned(category));
        if (type == null) {
            return;
        }
        try {
            WarningsModule.issueWarningExplicit(message, type, filename, lineno);
        } catch (PyRaise raised) {
            throw compileWarningAsSyntaxError(filename, lineno, message, text, offset, endOffset);
        }
    }

    /**
     * The reference tokenizer turns a warning filter of {@code "error"} into a {@code SyntaxError}
     * instead of letting the warning itself escape: {@code _PyTokenizer_warn_invalid_escape_sequence}
     * builds the error with the warning's message at the literal's line and span.
     */
    private static PyRaise compileWarningAsSyntaxError(
            String filename, int lineno, String message, String text, int offset, int endOffset) {
        // The tokenizer's warning carries a second sentence ("Such sequences will not work in the
        // future.") that the error it raises when the filter is "error" does not.
        String shortMessage =
                message.replace(" Such sequences will not work in the future.", "");
        PyObject where = PyStr.of(filename);
        PyObject line = PyInt.of(lineno);
        PyObject start = PyInt.of(offset);
        PyObject quoted = text == null ? PyNone.INSTANCE : PyStr.of(text);
        PyObject endLine = text == null ? PyNone.INSTANCE : line;
        PyObject end = text == null ? PyNone.INSTANCE : PyInt.of(endOffset);
        PyObject[] info = {where, line, start, quoted, endLine, end};
        PyBaseException failure = new PyBaseException(
                ExceptionTypes.SYNTAX_ERROR,
                new PyObject[]{PyStr.of(shortMessage), PyTuple.of(info)});
        failure.writeMemberField("msg", PyStr.of(shortMessage));
        failure.writeMemberField("filename", where);
        failure.writeMemberField("lineno", line);
        failure.writeMemberField("offset", start);
        failure.writeMemberField("text", quoted);
        failure.writeMemberField("end_lineno", endLine);
        failure.writeMemberField("end_offset", end);
        return PyRaise.of(failure);
    }

    /** Guards the on-demand import of {@code warnings} against a compile it would itself start. */
    private static boolean ensuringWarnings;

    /**
     * {@code _PyEval_GetBuiltin} for one of the names CPython writes as {@code &_Py_ID(name)}.
     *
     * <p>Read at the call rather than held from here, which is what lets a program rebind {@code iter} and
     * have a cursor's {@code __reduce__} name the replacement — {@code listiter_reduce_general} calls this
     * before it touches the iterator's own pointers for exactly that reason (issue {@code #101765}). A name
     * that is not in the dictionary is refused the way the C function refuses it: an {@code AttributeError}
     * carrying the name and nothing else, so {@code str(exc)} is the name and {@code exc.name} is
     * {@code None}, because {@code _PyEval_GetBuiltin} writes that error only when the lookup left none.
     */
    static PyObject builtin(String name) {
        Frame frame = Interpreter.currentFrame();
        PyObject table = frame == null ? builtins() : frame.builtins();
        PyStr key = PyStr.interned(name);
        PyObject callable;
        if (table instanceof PyDict dict) {
            callable = dict.get(key);
        } else {
            try {
                callable = Slots.getItem(table, key);
            } catch (PyRaise missing) {
                if (missing.value().exceptionType().matches(ExceptionTypes.KEY_ERROR)) {
                    callable = null;
                } else {
                    throw missing;
                }
            }
        }
        if (callable == null) {
            throw Slots.attributeError("%s", name);
        }
        return callable;
    }

    public static PyStream stdout() {
        startup();
        return stdout;
    }

    public static PyStream stderr() {
        startup();
        return stderr;
    }

    public static PyStream stdin() {
        startup();
        return stdin;
    }

    /**
     * {@code import name}.
     *
     * <p>The answer, in the order the reference asks it: a module already in {@code sys.modules},
     * then {@code sys.meta_path} — each finder's {@code find_spec}, and the first spec that comes back
     * is loaded — and only then whatever a milestone installed through {@link #addModuleFinder}. A name
     * no finder owns is reported as missing rather than answered with an empty module.
     *
     * <p>{@code sys.meta_path} is read on every import rather than captured at startup, because a
     * program is allowed to put a finder of its own there and expects it to be consulted.
     */
    public static PyObject importModule(String dotted) {
        startup();
        PyObject module = modules.get(PyStr.interned(dotted));
        if (module != null) {
            return cached(module, dotted);
        }
        // The reference raises `import` from `import_find_and_load` before any finder is consulted, and
        // a hook that raises refuses the import. `filename` is only filled for extension modules.
        raiseAuditEvent(
                "import",
                PyStr.of(dotted),
                PyNone.INSTANCE,
                sysAttribute("path"),
                sysAttribute("meta_path"),
                sysAttribute("path_hooks"));
        // `_ast` is a built-in that cannot be built at startup: its node classes are written in Python
        // and need the injected compiler, which is handed in after `startup()` runs. The first import
        // builds it, and every later one reads the mapping like any other module.
        if (dotted.equals("_ast")) {
            // An import after `del sys.modules['_ast']` asks the cached module for its classes and
            // records it again, so a second `del` finds the entry. Compile-time uses of the classes
            // go through `install()` directly and stay out of the mapping, which is what
            // `test_sys_modules` observes.
            PyModule astModule = AstModule.install();
            registerBuiltInModule("_ast", astModule);
            return cached(astModule, dotted);
        }
        // `_abc` is a C module in the reference; here its helpers are Python source beside the Java
        // class, so `abc.py` takes its C-shaped path (the wrapper frame that lets typing's reckless
        // protocol checks through) instead of falling back to `_py_abc`.
        if (dotted.equals("_abc")) {
            return cached(AbcModule.install(), dotted);
        }
        // `_datetime` is in the same position and for the same reason: its six types are written in
        // Python and compiled on first import, and `datetime.py` imports it from module scope.
        if (dotted.equals("_datetime")) {
            return cached(DatetimeModule.install(), dotted);
        }
        // `_socket` is built the same way: `socket.py` subclasses `_socket.socket` at module scope and
        // declares `__slots__`, so the base has to be a Python class with slots and no `__dict__`.
        if (dotted.equals("_socket")) {
            return cached(SocketModule.install(), dotted);
        }
        // `_ssl` is written the same way: the module state is a Python source beside the Java
        // class, and the JSSE calls are injected into it.
        if (dotted.equals("_ssl")) {
            return cached(SslModule.install(), dotted);
        }
        // `pyexpat` is the same shape: `xml.parsers.expat` is a one-line re-export of it, and
        // `xml.etree.ElementTree` cannot parse anything until it is there.
        if (dotted.equals("pyexpat")) {
            return cached(PyexpatModule.install(), dotted);
        }
        int dot = dotted.lastIndexOf('.');
        if (dot <= 0) {
            return find(dotted, PyNone.INSTANCE);
        }
        // A dotted name is found from the outside in: the parent is imported first, and only then is the
        // child looked for in the parent's `__path__`. That order is what makes `pkg` answer for itself
        // when `pkg.sub` is what was asked for, and what makes the parent's own code see a child it
        // imported itself rather than a second copy.
        String parentName = dotted.substring(0, dot);
        String tail = dotted.substring(dot + 1);
        PyObject parent = importModule(parentName);
        // Crazy side-effects: the parent may have run the child's import while it was being loaded, so
        // the mapping is asked again before anything is found.
        PyObject loaded = modules.get(PyStr.interned(dotted));
        if (loaded != null) {
            return cached(loaded, dotted);
        }
        PyObject path = Slots.findAttr(parent, "__path__");
        if (path == null) {
            throw missingModule(
                    "No module named '" + dotted + "'; '" + parentName + "' is not a package",
                    dotted);
        }
        PyObject child = find(dotted, path);
        // The name is bound on the package as an attribute, which is what `import a.b` then reads and
        // what makes `a.b` reachable without a second import.
        Slots.setAttr(parent, tail, child);
        return child;
    }

    /**
     * {@code _imp.create_builtin}: the module this runtime already built for a name in the built-in
     * table, answered without asking the import system again.
     *
     * <p>{@link #importModule} reads {@code sys.modules} and, on a miss, consults {@code sys.meta_path}.
     * A program that has just evicted a name from the mapping — {@code import_fresh_module} does it with
     * {@code del sys.modules['_types']} — therefore reaches the finder that is asking the question, and
     * the question repeats until the JVM stack ends. The reference does not ask either:
     * {@code create_builtin} reads a C table of modules that were initialized at startup. The three
     * names built on first import are built here, which cannot recurse because {@link #importModule}
     * answers them before any finder is consulted.
     *
     * <p>{@code null} means the table does not hold the name; every caller has already checked.
     */
    static PyObject builtinModule(String name) {
        PyObject module = builtinModules.get(PyStr.interned(name));
        if (module != null) {
            return module;
        }
        if (name.equals("_ast")) {
            return keep(AstModule.install(), name);
        }
        if (name.equals("_abc")) {
            return keep(AbcModule.install(), name);
        }
        if (name.equals("_datetime")) {
            return keep(DatetimeModule.install(), name);
        }
        // `_zoneinfo` is the C accelerator's name; the class is the pure-Python implementation, and
        // the module only marks which of the two identities `import zoneinfo` took.
        if (name.equals("_zoneinfo")) {
            return keep(ZoneinfoModule.install(), name);
        }
        // `_pickle` answers with the reference engine's classes, which `pickle` is halfway through
        // defining when it imports this module, so it is built on first import rather than at startup.
        if (name.equals("_pickle")) {
            return keep(PickleModule.install(), name);
        }
        if (name.equals("_socket")) {
            return keep(SocketModule.install(), name);
        }
        if (name.equals("_ssl")) {
            return keep(SslModule.install(), name);
        }
        if (name.equals("pyexpat")) {
            return keep(PyexpatModule.install(), name);
        }
        // `_elementtree` is built on first import and only then: its classes stand in for CPython's C
        // types, so they are declared as subclasses of the ones `xml.etree.ElementTree` has just
        // written, which does not exist until that module is halfway through executing.
        if (name.equals("_elementtree")) {
            return keep(ElementTreeModule.newModule(), name);
        }
        // `array` is built on first import for the same reason, one step further: its module exec
        // registers the type with `collections.abc.MutableSequence` (gh-153210 in 3.14 has no
        // `__subclasshook__` to answer for a C type), and `collections.abc` is Python that cannot be
        // imported while `sys` is still being assembled.
        if (name.equals("array")) {
            return keep(ArrayModule.newModule(), name);
        }
        // `mmap` is built on first import as well: its class is a type this runtime installs, and the
        // constants are read from the C header once rather than held in an interpreter.
        if (name.equals("mmap")) {
            return keep(MmapModule.newModule(), name);
        }
        // `_warnings` is built on first import for the same reason plus one of its own: its default
        // filters are `re` patterns, and `re` is Python that cannot be imported at startup.
        if (name.equals("_warnings")) {
            return keep(WarningsModule.install(), name);
        }
        // `zxJDBC` is built on first import: its type codes come from the JDK's `java.sql` classes, and
        // its two value types are registered with `Members` as they are built.
        if (name.equals("zxJDBC")) {
            return keep(ZxJdbcModule.newModule(), name);
        }
        // `atexit` is built fresh on every import after an eviction. The callbacks themselves stay in
        // `AtexitModule`'s interpreter-level list, so the new module object and the old one register
        // into the same queue, exactly as the reference's interpreter state does.
        if (name.equals("atexit")) {
            PyModule fresh = AtexitModule.newModule();
            belongTo(fresh);
            return fresh;
        }
        if (name.equals("_sre")) {
            PyModule fresh = SreModule.newModule();
            belongTo(fresh);
            return keep(fresh, name);
        }
        return null;
    }

    /** File a module built on first import in the built-in table, so evicting it rebuilds nothing. */
    private static PyObject keep(PyObject module, String name) {
        builtinModules.put(PyStr.interned(name), module);
        return module;
    }

    /**
     * What {@code sys.modules} answered, or the complaint for a module a program filed as {@code None}.
     *
     * <p>A {@code None} entry is how the reference blocks an import without removing the name, so the
     * answer is a failure rather than the value.
     */
    private static PyObject cached(PyObject module, String dotted) {
        if (module instanceof PyNone) {
            throw missingModule("import of " + dotted + " halted; None in sys.modules", dotted);
        }
        return module;
    }

    /**
     * The search itself: every finder on {@code sys.meta_path} in turn, then the ones a milestone
     * installed, and a sentence naming the module when none of them answers.
     *
     * @param path the parent package's {@code __path__} for a dotted name, {@code None} for a top-level one
     */
    private static PyObject find(String dotted, PyObject path) {
        PyObject metaPath = sysAttribute("meta_path");
        long findersInPath = Numbers.size(Slots.length(metaPath));
        for (long i = 0; i < findersInPath; i++) {
            PyObject finder = metaPath.getItem(PyInt.of(i));
            PyObject found = Slots.call(
                    Slots.getAttr(finder, "find_spec"),
                    new PyObject[] {PyStr.of(dotted), path, PyNone.INSTANCE},
                    null);
            if (found instanceof PyModuleSpec spec) {
                return load(spec);
            }
        }
        for (ModuleFinder finder : finders) {
            PyObject found = finder.find(dotted);
            if (found != null) {
                // Cached like any other module, because a second import must be the same object:
                // a package holds its loaded classes, and two copies would hold two states.
                modules.put(PyStr.interned(dotted), found);
                return found;
            }
        }
        PyModule rebuilt = rebuild(dotted);
        if (rebuilt != null) {
            modules.put(PyStr.interned(dotted), rebuilt);
            return rebuilt;
        }
        throw missingModule("No module named '" + dotted + "'", dotted);
    }

    /**
     * {@code _find_spec}: what the finders answer for a name, without loading anything.
     *
     * <p>The walk is {@link #find}'s, and the difference is what the caller does with the answer: this
     * one is handed back to Python, so a name nothing owns is {@code null} here rather than a raised
     * error. A name already in {@code sys.modules} keeps the spec it was loaded from — that spec is
     * the only one {@code reload} may reuse.
     *
     * @param path the parent package's {@code __path__} for a dotted name, {@code None} for a top-level one
     * @param target the module being reloaded, or {@code null} when nothing is being reloaded
     */
    static PyModuleSpec findSpec(String dotted, PyObject path, PyObject target) {
        PyObject metaPath = sysAttribute("meta_path");
        long findersInPath = Numbers.size(Slots.length(metaPath));
        boolean isReload = existingModule(dotted) != null;
        for (long i = 0; i < findersInPath; i++) {
            PyObject finder = metaPath.getItem(PyInt.of(i));
            PyObject found = Slots.call(
                    Slots.getAttr(finder, "find_spec"),
                    new PyObject[] {
                        PyStr.of(dotted), path, target == null ? PyNone.INSTANCE : target
                    },
                    null);
            if (found instanceof PyModuleSpec spec) {
                if (!isReload) {
                    PyObject loaded = existingModule(dotted);
                    if (loaded != null) {
                        PyObject filed = Slots.findAttr(loaded, "__spec__");
                        if (filed instanceof PyModuleSpec existing) {
                            return existing;
                        }
                    }
                }
                return spec;
            }
        }
        PyModule rebuilt = rebuild(dotted);
        if (rebuilt == null) {
            return null;
        }
        PyObject spec = rebuilt.get("__spec__");
        return spec instanceof PyModuleSpec answer ? answer : null;
    }

    /**
     * Build again a module this runtime answers for itself, by name, or {@code null}.
     *
     * <p>These modules are filed at startup, so an ordinary import finds them in {@code sys.modules}
     * and never asks a finder. Once a program deletes one, the finder walk has no file to find — the
     * origin in each spec names a module this runtime builds, not one it reads — so the answer comes
     * from the same place the module first came from. CPython's own finders do this for its frozen and
     * built-in modules. {@code sys} and {@code builtins} are deliberately not here: a second import of
     * those answers a half-initialized shell in the reference, which comes from initialization rather
     * than from a finder, and imitating it would leave a program with a {@code sys} it cannot use.
     */
    private static PyModule rebuild(String dotted) {
        switch (dotted) {
            case "string":
                return buildStringPackage();
            case "functools":
                return FunctoolsModule.newModule();
            case "string.templatelib": {
                PyModule built = buildTemplateLib();
                belongTo(built);
                return built;
            }
            case "annotationlib": {
                PyModule built = AnnotationLib.newModule();
                belongTo(built);
                return built;
            }
            case "_functools":
                return FunctoolsModule.newAccelerator();
            case "importlib":
                return Importlib.newModule();
            case "importlib.util":
                return Importlib.newUtil(ImportlibExternal.newModule());
            case "importlib.machinery":
                return Importlib.newMachinery();
            case "importlib._bootstrap_external":
            case "_frozen_importlib_external":
                return ImportlibExternal.newModule();
            case "importlib._bootstrap":
            case "_frozen_importlib":
                return rebuildBootstrap();
            case "zipimport":
                return ZipImport.newModule();
            default:
                return null;
        }
    }

    /**
     * Build the frozen bootstrap module again, from the modules it holds references to.
     *
     * <p>{@code _bootstrap} keeps {@code _imp}, {@code _thread}, {@code _weakref}, {@code
     * _bootstrap_external} and {@code importlib.util}'s {@code module_from_spec} in names of its own,
     * so the rebuild reads them from the module table rather than building a second copy. A missing
     * one means the third-party code that evicted the bootstrap also evicted its dependencies, and
     * the answer is {@code null} — the finder reports the name missing.
     */
    private static PyModule rebuildBootstrap() {
        PyObject[] parts = {
            modules.get(PyStr.interned("importlib._bootstrap_external")),
            modules.get(PyStr.interned("importlib.util")),
            modules.get(PyStr.interned("_imp")),
            modules.get(PyStr.interned("_thread")),
            modules.get(PyStr.interned("_weakref"))
        };
        for (PyObject part : parts) {
            if (!(part instanceof PyModule)) {
                return null;
            }
        }
        return ImportlibBootstrap.newModule(
                (PyModule) parts[0], (PyModule) parts[1], (PyModule) parts[2],
                (PyModule) parts[3], (PyModule) parts[4]);
    }

    /** A {@code ModuleNotFoundError} that names the module a program can read back from {@code e.name}. */
    private static PyRaise missingModule(String message, String name) {
        PyBaseException error = (PyBaseException) Slots.call(
                ExceptionTypes.MODULE_NOT_FOUND_ERROR,
                new PyObject[] {PyStr.of(message), PyStr.of(name)},
                PyBoundMethod.keywordTuple(new String[] {"name"}));
        return PyRaise.of(error);
    }

    /**
     * {@code _load_unlocked}: build the module from the spec, file it, fill in the names every module
     * carries, and run it.
     *
     * <p>The module is filed before it runs, which is what makes a module that imports itself answer
     * rather than recurse. The attribute order is the reference's — {@code __package__},
     * {@code __loader__}, {@code __spec__}, then the optional {@code __path__}, {@code __file__} and
     * {@code __cached__} — because {@code dir()} and {@code __dict__} show it.
     */
    private static PyObject load(PyModuleSpec spec) {
        String name = ((PyStr) Slots.getAttr(spec, "name")).getValue();
        PyObject loader = Slots.getAttr(spec, "loader");
        if (loader instanceof PyNone) {
            // A spec with no loader but with search locations is a namespace package, and the
            // reference gives it a NamespaceLoader of its own before `create_module` is asked.
            PyObject locations = Slots.getAttr(spec, "submodule_search_locations");
            if (!(locations instanceof PyNone)) {
                loader = new PyNamespaceLoader(locations);
                spec.setAttr("loader", loader);
            }
        }
        PyObject created = Slots.call(
                Slots.getAttr(loader, "create_module"), new PyObject[] {spec}, null);
        PyModule module = created instanceof PyModule made ? made : new PyModule(name);
        modules.put(PyStr.interned(name), module);
        initialiseAttributes(module, spec);
        module.setExecuting(true);
        try {
            Slots.call(Slots.getAttr(loader, "exec_module"), new PyObject[] {module}, null);
        } catch (PyRaise failure) {
            // `_load_unlocked` takes the name back out when the module's body raises, so that a failed
            // import leaves no half-built module for the next one to find. A package whose child failed
            // keeps its own entry: only the name being loaded is removed.
            modules.remove(PyStr.interned(name));
            throw failure;
        } finally {
            module.setExecuting(false);
        }
        // A module may replace itself while its body runs — `decimal` does exactly that, handing back
        // `_pydecimal` — so the answer is the entry the mapping holds now, not the object built here.
        // The reference reads `sys.modules[spec.name]` again for this reason.
        PyObject answer = modules.get(PyStr.interned(name));
        return answer != null ? answer : module;
    }

    /** {@code _init_module_attrs}: the six names a freshly built module takes from its spec. */
    static void initialiseAttributes(PyModule module, PyModuleSpec spec) {
        if (module.get("__package__") == null) {
            module.set("__package__", Slots.getAttr(spec, "parent"));
        }
        if (module.get("__loader__") == null) {
            module.set("__loader__", Slots.getAttr(spec, "loader"));
        }
        if (module.get("__spec__") == null) {
            module.set("__spec__", spec);
        }
        PyObject locations = Slots.getAttr(spec, "submodule_search_locations");
        if (module.get("__path__") == null && !(locations instanceof PyNone)) {
            // The list the spec holds, not a copy: `module.__path__ is spec.submodule_search_locations`
            // is true in the reference, and a package that appends to one must move the other.
            module.set("__path__", locations);
        }
        if (Slots.truth(Slots.getAttr(spec, "has_location"))) {
            if (module.get("__file__") == null) {
                module.set("__file__", Slots.getAttr(spec, "origin"));
            }
            PyObject cached = Slots.getAttr(spec, "cached");
            if (module.get("__cached__") == null && !(cached instanceof PyNone)) {
                module.set("__cached__", cached);
            }
        }
        if (Slots.getAttr(spec, "loader") instanceof PyNamespaceLoader
                && module.get("__file__") == null) {
            // A namespace package has no file, but the reference still binds the name, to None.
            module.set("__file__", PyNone.INSTANCE);
        }
    }

    /**
     * The module already filed under {@code dotted}, or {@code null}.
     *
     * <p>{@code get_annotations(..., eval_str=True)} reads a class's globals through {@code sys.modules},
     * and a name that was never imported must not be created by that read.
     */
    static PyObject existingModule(String dotted) {
        startup();
        return modules.get(PyStr.interned(dotted));
    }

    /**
     * The {@code sys} module itself, which {@code importlib._bootstrap} keeps in a name of its own.
     *
     * <p>{@code sys} is built before any other module, so a bootstrap module built during startup can
     * hold this reference rather than reach for the mapping.
     */
    static PyModule sysModule() {
        startup();
        return sysModule;
    }

    /**
     * The interpreter's own {@code sys.modules} mapping.
     *
     * <p>{@code importlib._bootstrap._exec} files a module before running its body and moves the entry
     * to the end afterwards; both writes are this table, not the attribute a program may have rebound.
     */
    static PyDict moduleTable() {
        startup();
        return modules;
    }

    /** {@code _load_unlocked} at Java level: the loader's work for a spec, which is {@link #load}. */
    static PyObject loadSpec(PyModuleSpec spec) {
        startup();
        return load(spec);
    }

    /**
     * The directories {@code importlib.__path__} carries: the standard library's own {@code importlib}
     * package, so its submodules this runtime does not build — {@code importlib.abc},
     * {@code importlib.resources} — are found on disk.
     *
     * <p>The reference's {@code importlib} is a package executed from {@code importlib/__init__.py},
     * and its {@code __path__} is that one directory. This runtime builds the package object instead,
     * so the directory has to be worked out: every {@code sys.path} entry that holds an
     * {@code importlib/__init__.py}. When none does, the relative spelling {@code ["importlib"]} is
     * kept and the submodules stay missing, which is the honest answer for a run with no standard
     * library.
     */
    static PyList importlibSearchPath() {
        List<PyObject> found = new ArrayList<>();
        for (String directory : sysPath) {
            Path root = Path.of(directory.isEmpty() ? "." : directory, "importlib");
            if (Files.isRegularFile(root.resolve("__init__.py"))) {
                found.add(PyStr.of(root.toString()));
            }
        }
        if (found.isEmpty()) {
            found.add(PyStr.of("importlib"));
        }
        return PyList.of(found.toArray(new PyObject[0]));
    }

    /** Install a finder, in order of preference: the first that answers wins. */
    public static synchronized void addModuleFinder(ModuleFinder finder) {
        startup();
        if (!finders.contains(finder)) {
            finders.add(finder);
        }
    }

    // --- the exception a handler is running for -----------------------------------------

    /**
     * The exception the innermost handler that has one is running for: {@code
     * _PyErr_GetTopmostException}.
     *
     * <p>Items holding nothing are stepped over rather than reported, which is what lets a generator
     * parked with no handler of its own leave the caller's exception as the answer both to {@code
     * sys.exc_info()} and to where an error raised inside it gets chained.
     */
    public static PyObject handledException() {
        Handled item = handledException.get();
        while (item.value == PyNone.INSTANCE && item.outer != null) {
            item = item.outer;
        }
        return item.value;
    }

    /** The head of the chain, which is what {@code PUSH_EXC_INFO} and a {@code throw} are read from. */
    static PyObject handlerValue() {
        return handledException.get().value;
    }

    /**
     * Store the exception the innermost handler is running for, as {@code PUSH_EXC_INFO} and
     * {@code POP_EXCEPT} do.
     */
    public static void setHandledException(PyObject value) {
        handledException.get().value = value;
    }

    /**
     * Put a generator's own record at the head of the chain for the length of one step.
     *
     * <p>A new item rather than a swap of the head's value: CPython's {@code gi_exc_state} is an item with
     * a {@code previous_item} link, so the caller's handler stays underneath it — out of reach of the two
     * reads above, and back in reach the moment the step is over.
     */
    static void openHandlerItem(PyObject value) {
        handledException.set(new Handled(value, handledException.get()));
    }

    /** Take the head off and hand back what it was holding, which is the generator's record to keep. */
    static PyObject closeHandlerItem() {
        Handled item = handledException.get();
        handledException.set(item.outer);
        return item.value;
    }

    // --- running code --------------------------------------------------------------------

    /**
     * {@code __main__}: the namespace a script runs in, and the one an embedding caller shares with it.
     *
     * <p>Created on first use and kept for the life of the process, because the point of this module is
     * that names written into it are readable afterwards — by the next line the same caller executes,
     * and by the next caller in the same JVM.
     */
    public static synchronized PyModule mainModule() {
        startup();
        if (main == null) {
            main = namespace(new PyModule("__main__"));
            // `__main__` is the one module CPython gives the builtins module itself for
            // `__builtins__`; every other module carries the builtins dictionary.
            main.set("__builtins__", modules.get(PyStr.interned("builtins")));
            modules.put(PyStr.interned("__main__"), main);
        }
        return main;
    }

    /**
     * Prepare a module the runtime has been handed for its top level, as {@code import} would.
     *
     * <p>The names CPython's {@code _init_module_attrs} gives every module it loads are given here too,
     * because {@code dir()} and {@code globals()} of a script are measured against the reference
     * interpreter's and answer with the names a module holds rather than with the ones a script wrote.
     * Three of them really are {@code None} for a script run by its path — {@code __package__},
     * {@code __spec__} and {@code __cached__} — {@code __doc__} is the module's own docstring and only
     * stays {@code None} when it has none, and {@code __loader__} is the placeholder a module has
     * before anything says where it came from. The launcher fills that last one in for
     * {@code __main__} through {@link #execMain}, which is where the three ways a program can be
     * named start to differ.
     */
    public static PyModule namespace(PyModule module) {
        startup();
        if (module.get("__builtins__") == null) {
            module.set("__builtins__", builtins);
        }
        for (String prepared : PREPARED_NAMES) {
            if (module.get(prepared) == null) {
                module.set(prepared, PyNone.INSTANCE);
            }
        }
        return module;
    }

    /** The module attributes {@code import} writes before a module's code runs. */
    private static final String[] PREPARED_NAMES = {
        "__doc__", "__package__", "__loader__", "__spec__", "__cached__"
    };

    /**
     * Run a module's top-level code object in {@code module}.
     *
     * @param fileName what {@code __file__} reports; a script's own path, or null for code with no
     *     file, which is how CPython leaves {@code -c}, stdin and an embedded snippet
     */
    public static void exec(PyCode code, PyModule module, String fileName) {
        if (fileName != null) {
            namespace(module).set("__file__", PyStr.of(fileName));
        }
        // A module's top level returns None; what a script means is the namespace it leaves behind.
        Interpreter.run(frame(code, namespace(module)));
    }

    /**
     * Run the top-level code of the program a launcher was handed, in {@code __main__}.
     *
     * <p>The three ways CPython can be named differ only in what {@code __main__} says about itself,
     * and the difference is made here: a script has its own path in {@code __file__} and a
     * {@code SourceFileLoader} over that path; standard input has {@code '<stdin>'} there and the
     * built-in importer in the loader slot; a {@code -c} command has neither {@code __file__} nor
     * {@code __cached__}, because it has no file at all. {@code __spec__} is {@code None} in all
     * three — the top level is run, not imported — and {@code __cached__}, wherever it exists, is
     * {@code None} because nothing is written beside the source.
     *
     * @param fileName the script's resolved path, {@code "<stdin>"} for standard input, or null for
     *     {@code -c}
     */
    public static void execMain(PyCode code, String fileName) {
        execMain(code, fileName, false);
    }

    /**
     * Run a program whose only copy is this runtime's bytecode cache, the way {@code run_pyc_file}
     * runs one: {@code __main__} names the cache path and carries a {@code SourcelessFileLoader}.
     */
    public static void execMainFromCache(PyCode code, String fileName) {
        execMain(code, fileName, true);
    }

    private static void execMain(PyCode code, String fileName, boolean sourceless) {
        PyModule module = mainModule();
        namespace(module);
        if (fileName == null) {
            module.set("__loader__", BuiltinImporter.type());
            module.dictionary().remove(PyStr.interned("__file__"));
            module.dictionary().remove(PyStr.interned("__cached__"));
        } else {
            module.set("__file__", PyStr.of(fileName));
            module.set("__cached__", PyNone.INSTANCE);
            module.set("__loader__", fileName.equals("<stdin>")
                    ? BuiltinImporter.type()
                    : sourceless
                            ? new PySourcelessFileLoader("__main__", fileName)
                            : new PySourceFileLoader("__main__", fileName));
        }
        Interpreter.run(frame(code, module));
    }

    /**
     * Run one expression's code object in {@code module} and give back what it evaluated to.
     *
     * <p>Only an {@code eval}-mode code object returns a value, which is why this takes a different
     * code object from {@link #exec} rather than a flag.
     */
    public static PyObject eval(PyCode code, PyModule module) {
        return Interpreter.run(frame(code, namespace(module)));
    }

    private static Frame frame(PyCode code, PyModule module) {
        return new Frame(code, module.dictionary(), new PyObject[code.localCount()]);
    }

    /**
     * {@code sys.argv}, as the launcher sets it after parsing its own options.
     *
     * <p>Element 0 is how the program was invoked, not what the OS handed over: {@code -c} for a
     * command, {@code -} for stdin, and for a script the path exactly as the user typed it.
     */
    public static void setArgv(String programName, List<String> rest) {
        startup();
        PyObject[] values = new PyObject[rest.size() + 1];
        values[0] = PyStr.of(programName);
        for (int i = 0; i < rest.size(); i++) {
            values[i + 1] = PyStr.of(rest.get(i));
        }
        sysModule.set("argv", PyList.of(values));
    }

    /**
     * {@code sys.name}, or null where the module has no such entry.
     *
     * <p>{@code _PySys_GetAttrString} is how CPython reaches {@code sys.tracebacklimit} from the
     * traceback printer, and this is the same read: a knob a script sets, not a name the runtime may
     * assume is there.
     */
    public static PyObject sysAttribute(String name) {
        startup();
        return sysModule.get(name);
    }

    /**
     * {@code sys.<name> = value}, which is how the launcher files the four {@code last_} names.
     *
     * <p>CPython's {@code _PyErr_PrintEx} sets them with {@code _PySys_SetAttr} before it reads the hook,
     * and none of the four exists until an exception escapes a program: nothing here creates them at
     * startup.
     */
    public static void setSysAttribute(String name, PyObject value) {
        startup();
        sysModule.set(name, value);
    }

    /**
     * The directories this process searches for imports, in order.
     *
     * <p>The launcher calls this before {@link #startup()}: the first entry is the script's directory
     * (or the empty string, which means the working directory, for {@code -c} and stdin), and
     * {@code PYTHONPATH} follows. A later call is honoured too, because an embedder may have its own
     * idea of where modules live.
     */
    public static void setSysPath(List<String> directories) {
        sysPath = List.copyOf(directories);
        if (sysModule != null) {
            sysModule.set("path", pathList());
        }
    }

    private static PyList pathList() {
        PyObject[] entries = new PyObject[sysPath.size()];
        for (int i = 0; i < entries.length; i++) {
            entries[i] = PyStr.of(sysPath.get(i));
        }
        return PyList.of(entries);
    }

    /**
     * Put the program's own directory at {@code sys.path[0]}, after startup has finished with the
     * list.
     *
     * <p>The reference inserts this entry <em>after</em> {@code site} has run, which is what keeps
     * {@code ''} as {@code ''}: {@code site.removeduppaths} makes every entry absolute, and it never
     * sees the one the program is about to add. The same ordering here means an already-imported
     * {@code sys.path} list keeps its identity and only grows by one element, while the runtime's own
     * copy of the path — the one the importlib search path and the module origins are derived from —
     * stays in step.
     */
    public static void insertSysPathFirst(String entry) {
        List<String> updated = new ArrayList<>(sysPath.size() + 1);
        updated.add(entry);
        updated.addAll(sysPath);
        sysPath = List.copyOf(updated);
        PyObject path = sysModule == null ? null : sysModule.get("path");
        if (path instanceof PyList list) {
            list.insert(0, PyStr.of(entry));
        }
    }

    /**
     * Install the compiler that turns an imported file's text into code.
     *
     * <p>Package-private in spirit but public in fact because the embedding module is another package;
     * it is the one upward edge {@code runtime} is allowed, and it is a value handed down, not a type
     * depended on.
     */
    public static void setSourceCompiler(SourceCompiler compiler) {
        sourceCompiler = compiler;
    }

    /**
     * Install a parser that answers trees without answering code.
     *
     * <p>When both are installed, {@code ast.parse} asks this one and the compiler is used only to
     * evaluate the constructor text it answers; {@code compile()} and {@code import} keep asking the
     * compiler. Passing {@code null} restores the compiler as the parser too.
     */
    public static void setAstParser(AstParser parser) {
        astParser = parser;
    }

    /**
     * The bytes this runtime writes into a {@code .pyc} file, and the code objects they carry.
     *
     * <p>It is installed the same way and for the same reason the compiler is: the format of a code
     * object belongs to whatever front end built it, and a layer below that front end can neither
     * write one nor read one back. What {@code importlib._bootstrap_external._code_to_*_pyc} writes
     * is therefore this runtime's own cache form, not CPython's marshal stream — a file the reference
     * interpreter cannot execute — and {@code SourcelessFileLoader} reads that form back with the same
     * hand-in.
     */
    public static void setCodeCacheFormat(CodeCacheFormat format) {
        codeCacheFormat = format;
        // The same hand-in answers the marshal half when it can: a front end that writes its own
        // cache payload also owns the one way to build a body from a TYPE_CODE record's values.
        codeMarshalFormat = format instanceof CodeMarshalFormat marshal ? marshal : null;
    }

    /**
     * The cache payload for {@code code}, or {@code null} when the installed format does not describe
     * this object — which is what {@code _code_to_timestamp_pyc} reports rather than writing a header
     * over nothing.
     */
    static byte[] cachePayload(PyCode code) {
        return codeCacheFormat == null ? null : codeCacheFormat.encode(code);
    }

    /**
     * The code object a cache payload carries, or {@code null} when the payload is not this runtime's
     * own form — CPython's marshal bytes, for instance, which are refused by name further up.
     */
    static PyCode readCachePayload(byte[] payload) {
        return codeCacheFormat == null ? null : codeCacheFormat.decode(payload);
    }

    /** The 16-byte header of this runtime's cache file: magic, flags, timestamp and source size. */
    public static final int CACHE_HEADER_SIZE = 16;

    /**
     * The code object a whole cache file carries, or {@code null} when the bytes are not this runtime's
     * cache at all.
     *
     * <p>One reader for the three places a cache file can be entered — a sourceless import, an entry
     * inside an archive, and a script the launcher was handed. A file whose marker is this runtime's but
     * whose payload does not decode is the caller's to report: the
     * {@link IllegalArgumentException} is thrown rather than folded into the null "not ours".
     */
    public static PyCode readCacheFile(byte[] data) {
        if (data.length < CACHE_HEADER_SIZE) {
            return null;
        }
        byte[] magic = ImportlibExternal.MAGIC_NUMBER;
        for (int i = 0; i < magic.length; i++) {
            if (data[i] != magic[i]) {
                return null;
            }
        }
        return readCachePayload(
                java.util.Arrays.copyOfRange(data, CACHE_HEADER_SIZE, data.length));
    }

    /**
     * The builder for a marshal {@code TYPE_CODE} record, or {@code null} when the installed front end
     * does not answer that question — which is what {@code marshal.loads} reports rather than guessing
     * which front end's instruction stream the record holds.
     */
    static CodeMarshalFormat codeMarshalFormat() {
        return codeMarshalFormat;
    }

    /** Whether a compiler has been handed in, which {@code _ast} needs to build its node classes. */
    static boolean hasSourceCompiler() {
        return sourceCompiler != null;
    }

    /**
     * File a module this runtime built for itself, so later imports answer from the mapping.
     *
     * <p>{@code _ast} is built on first import rather than at startup, and this is where that build
     * lands: one write, the same one {@code startup()} makes for every module it builds eagerly.
     */
    static void registerBuiltInModule(String name, PyModule module) {
        modules.put(PyStr.interned(name), module);
    }

    /**
     * Parse {@code source} into the tree of {@code _ast} nodes, rebuilding it on this side of the seam.
     *
     * <p>The compiler answers a constructor expression — {@code Module(body=[Assign(...)])} — written
     * against the node classes this runtime defines. Compiling and running it here is what makes the
     * objects runtime-owned: nothing in {@code runtime} knows how the reference parser lays out a
     * tree, and nothing in the reference interpreter knows what these node objects are.
     *
     * @param mode the {@code ast.parse} mode: {@code exec}, {@code eval}, {@code single} or
     *     {@code func_type}
     */
    static PyObject parseAst(
            String source,
            String fileName,
            String mode,
            int flags,
            int optimize,
            int featureVersion) {
        requireCompiler("ast needs a compiler (setSourceCompiler)");
        AstParser parser = astParser;
        try {
            String tree = parser == null
                    ? sourceCompiler.parseAst(
                            source, fileName, mode, flags,
                            optimize == -1 ? optimizeLevel() : optimize, featureVersion)
                    : parser.parseAst(
                            source, fileName, mode, flags,
                            optimize == -1 ? optimizeLevel() : optimize, featureVersion);
            return evaluateAst(tree);
        } catch (SourceRefused refused) {
            throw refused.python();
        }
    }

    /** Parse bytes into an {@code _ast} tree, the encoding declaration deciding how they read. */
    static PyObject parseAstBytes(
            byte[] source,
            String fileName,
            String mode,
            int flags,
            int optimize,
            int featureVersion) {
        requireCompiler("ast needs a compiler (setSourceCompiler)");
        AstParser parser = astParser;
        try {
            String tree = parser == null
                    ? sourceCompiler.parseAstBytes(
                            source, fileName, mode, flags,
                            optimize == -1 ? optimizeLevel() : optimize, featureVersion)
                    : parser.parseAstBytes(
                            source, fileName, mode, flags,
                            optimize == -1 ? optimizeLevel() : optimize, featureVersion);
            return evaluateAst(tree);
        } catch (SourceRefused refused) {
            throw refused.python();
        }
    }

    /**
     * Compile a tree of {@code _ast} nodes into a code object.
     *
     * <p>The tree is written back as constructor text and handed to the reference, which rebuilds its
     * own nodes and applies its own checks: a missing field, a wrong root kind for the mode, a bad
     * position or a non-node where a node belongs is refused there, with the sentence CPython uses.
     */
    static PyCode compileAst(
            PyObject tree,
            String fileName,
            String mode,
            int flags,
            int optimize,
            int featureVersion) {
        requireCompiler("ast needs a compiler (setSourceCompiler)");
        try {
            return sourceCompiler.compileAst(
                    AstSource.write(tree), fileName, mode, flags,
                    optimize == -1 ? optimizeLevel() : optimize, featureVersion);
        } catch (SourceRefused refused) {
            throw refused.python();
        }
    }

    /** Validate a tree and hand back the normalized one, for an AST answer from {@code compile()}. */
    static PyObject rebuildAst(
            PyObject tree,
            String fileName,
            String mode,
            int flags,
            int optimize,
            int featureVersion) {
        requireCompiler("ast needs a compiler (setSourceCompiler)");
        try {
            return evaluateAst(sourceCompiler.rebuildAst(
                    AstSource.write(tree), fileName, mode, flags,
                    optimize == -1 ? optimizeLevel() : optimize, featureVersion));
        } catch (SourceRefused refused) {
            throw refused.python();
        }
    }

    private static void requireCompiler(String what) {
        if (sourceCompiler == null) {
            throw Slots.notImplemented(what);
        }
    }

    /** Run a constructor expression against the {@code _ast} node classes it names. */
    private static PyObject evaluateAst(String text) {
        // The classes are needed here, not an import: `compile(..., PyCF_ONLY_AST)` must work even
        // with `_ast` deleted from `sys.modules`, and must not put it back (`test_sys_modules`).
        PyModule ast = AstModule.install();
        PyDict globals = ast.dictionary();
        return runIn(compileExpression(text, "<ast>"), globals, globals);
    }

    /** Compile the text of an imported file with the installed compiler. */
    static PyCode compileSource(String source, String fileName) {
        return compileUnit(source, fileName, "exec", 0, -1, -1);
    }

    /**
     * Compile one unit for the launcher: {@code -c}, a script read from stdin, or a prompt line.
     *
     * <p>The launcher names no front end of its own. Every program form it runs arrives here, so the
     * unit is compiled by whichever compiler the embedding layer installed — the same one that serves
     * {@code import} and {@code compile()}. {@code optimize} is passed through as the command line
     * read it, {@code -1} meaning "the interpreter's own level".
     */
    public static PyCode compileLauncherUnit(
            String source, String fileName, String mode, int optimize) {
        return compileUnit(source, fileName, mode, 0, optimize, -1);
    }

    /** The same, with the {@code __future__} bits a prompt session has already seen. */
    public static PyCode compileLauncherUnit(
            String source, String fileName, String mode, int flags, int optimize) {
        return compileUnit(source, fileName, mode, flags, optimize, -1);
    }

    /** The same for bytes, so that a script's encoding declaration decodes itself. */
    public static PyCode compileLauncherBytes(
            byte[] source, String fileName, String mode, int optimize) {
        return compileFileBytesUnit(source, fileName, mode, 0, optimize, -1);
    }

    /**
     * Compile bytes a launcher read from a script file.
     *
     * <p>A script on the command line goes through CPython's file tokenizer, which differs from the
     * string one only in the column a line-continuation at end of input reports.
     */
    static PyCode compileFileBytesUnit(
            byte[] source,
            String fileName,
            String mode,
            int flags,
            int optimize,
            int featureVersion) {
        if (sourceCompiler == null) {
            throw Slots.notImplemented(
                    "importing a source file needs a compiler (setSourceCompiler)");
        }
        try {
            return sourceCompiler.compileFileBytes(
                    source, fileName, mode, flags,
                    optimize == -1 ? optimizeLevel() : optimize, featureVersion);
        } catch (SourceRefused refused) {
            throw refused.python();
        }
    }

    /**
     * Compile one unit with the options {@code compile()} takes: the mode, the checked
     * {@code PyCF_*} bits, an optimization level ({@code -1} meaning
     * {@link #optimizeLevel()}), and {@code _feature_version}.
     */
    static PyCode compileUnit(
            String source,
            String fileName,
            String mode,
            int flags,
            int optimize,
            int featureVersion) {
        if (sourceCompiler == null) {
            throw Slots.notImplemented(
                    "importing a source file needs a compiler (setSourceCompiler)");
        }
        try {
            return sourceCompiler.compile(
                    source, fileName, mode, flags,
                    optimize == -1 ? optimizeLevel() : optimize, featureVersion);
        } catch (SourceRefused refused) {
            throw refused.python();
        }
    }

    /** Compile bytes, leaving the encoding declaration in them to the compiler. */
    static PyCode compileBytesUnit(
            byte[] source,
            String fileName,
            String mode,
            int flags,
            int optimize,
            int featureVersion) {
        if (sourceCompiler == null) {
            throw Slots.notImplemented(
                    "importing a source file needs a compiler (setSourceCompiler)");
        }
        try {
            return sourceCompiler.compileBytes(
                    source, fileName, mode, flags,
                    optimize == -1 ? optimizeLevel() : optimize, featureVersion);
        } catch (SourceRefused refused) {
            throw refused.python();
        }
    }

    /** The level {@code -O} and {@code -OO} asked for, which is also {@code sys.flags.optimize}. */
    public static int optimizeLevel() {
        return commandLine.optimize();
    }

    /**
     * Parse one unit and answer its symbol table, which {@code _symtable.symtable} rebuilds.
     *
     * <p>The compiler owns the parser, so this crosses the same seam: the answer is the line-oriented
     * text {@link SourceCompiler#symtable} describes, never an object the front end defined.
     */
    static String symtableText(String source, String fileName, String mode) {
        if (sourceCompiler == null) {
            throw Slots.notImplemented("symtable() needs a compiler (setSourceCompiler)");
        }
        try {
            return sourceCompiler.symtable(source, fileName, mode);
        } catch (SourceRefused refused) {
            throw refused.python();
        }
    }

    /** Parse bytes the way {@link #symtableText} parses text, encoding declaration and all. */
    static String symtableBytes(byte[] source, String fileName, String mode) {
        if (sourceCompiler == null) {
            throw Slots.notImplemented("symtable() needs a compiler (setSourceCompiler)");
        }
        try {
            return sourceCompiler.symtableBytes(source, fileName, mode);
        } catch (SourceRefused refused) {
            throw refused.python();
        }
    }

    /** Compile one expression with the installed compiler, which is what {@code eval()} runs. */
    static PyCode compileExpression(String source, String fileName) {
        if (sourceCompiler == null) {
            throw Slots.notImplemented("eval() needs a compiler (setSourceCompiler)");
        }
        try {
            return sourceCompiler.compileExpression(source, fileName);
        } catch (SourceRefused refused) {
            throw refused.python();
        }
    }

    /**
     * Run a code object in the pair of namespaces a caller supplied, as {@code exec()} and {@code eval()}
     * do.
     *
     * <p>Only an {@code eval}-mode code object returns a value; a module's and a {@code single} one's
     * answer is {@code None} by construction.
     */
    static PyObject runIn(PyCode code, PyObject globals, PyObject locals) {
        return runIn(code, globals, locals, null);
    }

    /**
     * The same, with the cells a code object's free variables read from.
     *
     * <p>{@code exec(code, ..., closure=cells)} runs a function's code object at top level; its free
     * variables have no function to copy them from, so the trailing slots start out holding the cells
     * the caller gave. Null for code that has none.
     */
    static PyObject runIn(PyCode code, PyObject globals, PyObject locals, PyCell[] closure) {
        PyObject[] slots = new PyObject[code.localCount()];
        if (closure != null) {
            System.arraycopy(closure, 0, slots, slots.length - closure.length, closure.length);
        }
        return Interpreter.run(new Frame(code, globals, locals, slots));
    }

    /**
     * Run the callbacks {@code atexit.register} collected, newest first.
     *
     * <p>This runtime has no separate finalization step, so the launcher calls this at the one moment
     * there is for it, just before the process exits — which is also the moment {@code logging} expects
     * its handlers to be flushed.
     */
    public static void runExitFunctions() {
        AtexitModule.runExitFunctions();
    }

    /**
     * Wait for the non-daemon Python threads, which the reference does from {@code threading._shutdown}
     * before {@code atexit} callbacks run. A launcher calls this once, after the program has finished.
     */
    public static void awaitThreads() {
        ThreadModule.shutdownAtExit();
    }

    /** Drain both streams, which a process about to exit must do because stdout is block-buffered. */
    public static void flushStreams() {
        if (stdout != null) {
            stdout.flush();
        }
        if (stderr != null) {
            stderr.flush();
        }
    }

    // --- sys -----------------------------------------------------------------------------

    /** The Python level this runtime aims at, as {@code sys.version_info} also reports it. */
    public static String pythonVersion() {
        return VERSION_MAJOR + "." + VERSION_MINOR + "." + VERSION_MICRO;
    }

    /**
     * {@code sys.get_int_max_str_digits()}, for the parser's own literal bound.
     *
     * <p>The native front end converts a decimal literal before any runtime call sees it, so the
     * limit {@code sys.set_int_max_str_digits} sets has to be readable from there; this is the
     * public seam, since the setting lives in a package-private class.
     */
    public static int intMaxStrDigits() {
        return Numbers.maxStrDigits();
    }

    /**
     * {@code sys.executable}: the absolute path of the program that started this run.
     *
     * <p>The launcher script is the only thing that knows where it is, so it hands the path over as
     * {@code -Djy3.executable}, the way CPython's {@code calculate_path} resolves its own binary. A JVM
     * entered some other way — an embedding, or a test's {@code java -cp ... org.python.util.jy3} — has
     * no launcher to name, and the bare {@code jy3} is the honest answer there: {@code subprocess} will
     * then look for it on {@code PATH} rather than be told a path that does not run this runtime.
     */
    private static String executable() {
        // A framework build on macOS lets PYTHONEXECUTABLE say what the program should be called; the
        // value is used as written, which is what the reference's getpath does.
        if (!commandLine.ignoreEnvironment()
                && "Mac OS X".equals(System.getProperty("os.name"))) {
            String spelled = System.getenv("PYTHONEXECUTABLE");
            if (spelled != null && !spelled.isEmpty()) {
                return spelled;
            }
        }
        String configured = System.getProperty("jy3.executable", "");
        if (configured.isEmpty()) {
            return "jy3";
        }
        return java.nio.file.Path.of(configured).toAbsolutePath().normalize().toString();
    }

    /**
     * {@code sys._stdlib_dir}: the directory the standard library was loaded from.
     *
     * <p>An installed launcher publishes it as {@code jy3.stdlib} beside the prefixes, because the
     * directory it added to {@code sys.path} is the one its own {@code os.py} belongs to. An embedding
     * that never published it is answered from {@code sys.path} instead: the first entry that holds an
     * {@code os.py} is the standard library by the same landmark the launcher's own search uses.
     */
    private static String stdlibDir() {
        String configured = System.getProperty("jy3.stdlib", "");
        if (!configured.isEmpty()) {
            return configured;
        }
        for (String entry : sysPath) {
            if (entry == null || entry.isEmpty()) {
                continue;
            }
            try {
                if (Files.isRegularFile(Path.of(entry, "os.py"))) {
                    return entry;
                }
            } catch (RuntimeException unusable) {
                // A malformed path cannot be the standard library; the next entry may still be it.
            }
        }
        return "";
    }

    /**
     * The items of {@code sys.version_info}, in the order its type files its fields.
     *
     * <p>Kept here rather than in {@link PyVersionInfo} because the three numbers are the ones this
     * class already owns and {@code hexversion} is a fourth reading of the same decision. A release
     * level and a serial go with them, and both are fixed: this runtime emulates a final release and
     * no candidate of one.
     */
    static PyObject[] versionItems() {
        return new PyObject[] {
            PyInt.of(VERSION_MAJOR),
            PyInt.of(VERSION_MINOR),
            PyInt.of(VERSION_MICRO),
            PyStr.of(RELEASE_LEVEL),
            PyInt.of(RELEASE_SERIAL)
        };
    }

    /**
     * {@code sys.flags}: the interpreter's start-up switches, all eighteen the reference answers.
     *
     * <p>Each member says what this runtime really does rather than what a switch asked for, because a
     * flag that is accepted and not applied must not claim otherwise. {@code ignore_environment}
     * reports {@code -E}, which keeps {@code PYTHONPATH}, {@code PYTHONHOME} and
     * {@code PYTHONWARNINGS} out of the configuration; {@code isolated}, {@code safe_path} and
     * {@code no_user_site} report {@code -I}, which adds {@code -E} and keeps the first entry off
     * {@code sys.path}. {@code hash_randomization} is 0 only when {@code PYTHONHASHSEED=0} pinned
     * the secret to zero; an unset, {@code random} or numeric seed leaves it randomized, {@code -R}
     * asks for randomization even over a zero seed, and {@code -E}/{@code -I} keep the variable out
     * of the decision entirely. {@code optimize} is what {@code -O} or
     * {@code -OO} asked for, because the level really does reach the code objects.
     * {@code dev_mode}, {@code safe_path} and {@code isolated} are booleans in the reference.
     *
     * <p>{@code utf8_mode} is what the launcher resolved from {@code -X utf8}, {@code PYTHONUTF8}
     * and the POSIX locale (PEP 540). The runtime itself always decodes and writes UTF-8, so the flag
     * changes the three streams' error handlers rather than their encoding: in UTF-8 mode reading and
     * writing use {@code surrogateescape}, which is what makes a byte the decoder cannot name
     * round-trip. {@code context_aware_warnings} stays 0, which is what {@code _py_warnings} reads to
     * decide whether {@code catch_warnings} keeps its filters in a context variable or in the global
     * list. {@code int_max_str_digits} reports the decimal digit limit the runtime enforces.
     */
    private static PyStructSeq flags() {
        // The eighteen items below are the sequence a program loops over, in CPython's order. Three
        // more names are filed on the type but are not items — `len(sys.flags)` stays eighteen while
        // `sys.flags.gil` answers — which is how the reference's structseq holds them.
        String[] names = {
            "debug", "inspect", "interactive", "optimize", "dont_write_bytecode", "no_user_site",
            "no_site", "ignore_environment", "verbose", "bytes_warning", "quiet",
            "hash_randomization", "isolated", "dev_mode", "utf8_mode", "warn_default_encoding",
            "safe_path", "int_max_str_digits"
        };
        PyObject[] items = {
            PyInt.of(commandLine.debug() ? 1 : 0),
            PyInt.of(0), // inspect
            PyInt.of(0), // interactive
            PyInt.of(commandLine.optimize()),
            // The startup snapshot `-B` sets, and only that: like the reference's, it does not follow
            // a later assignment to `sys.dont_write_bytecode`.
            PyInt.of(commandLine.dontWriteBytecode() ? 1 : 0),
            PyInt.of(commandLine.noUserSite() ? 1 : 0),
            PyInt.of(commandLine.noSite() ? 1 : 0),
            PyInt.of(commandLine.ignoreEnvironment() ? 1 : 0),
            PyInt.of(commandLine.verbose()),
            PyInt.of(commandLine.bytesWarning()),
            PyInt.of(commandLine.quiet() ? 1 : 0),
            PyInt.of(PyHash.randomized() ? 1 : 0),
            PyInt.of(commandLine.isolated() ? 1 : 0),
            PyBool.of(commandLine.devMode()),
            PyInt.of(commandLine.utf8Mode() ? 1 : 0),
            PyInt.of(commandLine.warnDefaultEncoding() ? 1 : 0),
            PyBool.of(commandLine.safePath()),
            PyInt.of(Numbers.maxStrDigits())
        };
        PyStructSeq value = PyStructSeq.of(PyType.SYS_FLAGS, names, items);
        Members table = Members.tableOf(PyType.SYS_FLAGS);
        // 3.14 answers these three names on the same value without counting them as items. The GIL
        // this runtime runs under is always enabled, threading is not supported well enough to
        // inherit a context into a thread, and warnings use the global filter list.
        table.addValue("gil", PyInt.of(1));
        table.addValue("thread_inherit_context", PyInt.of(0));
        table.addValue("context_aware_warnings", PyInt.of(0));
        return value;
    }

    /**
     * {@code sys.hash_info}: what the hash functions are built on.
     *
     * <p>The numeric members are this runtime's actual constants — {@link PyHash#MODULUS},
     * {@link PyHash#INF}, {@link PyHash#IMAG}, and 0 for NaN — so they answer the same questions the
     * reference's do. {@code algorithm} is the reference's {@code siphash13}: text and byte hashes
     * run SipHash13 keyed from the same 24-byte secret CPython derives, which is why {@code
     * seed_bits} is 128. {@code cutoff} is 0, as in a default 64-bit build: no string is short
     * enough to take the DJBX33A shortcut.
     */
    private static PyStructSeq hashInfo() {
        String[] names = {
            "width", "modulus", "inf", "nan", "imag", "algorithm", "hash_bits", "seed_bits", "cutoff"
        };
        return PyStructSeq.of(PyType.HASH_INFO, names, new PyObject[] {
            PyInt.of(64),
            PyInt.of(PyHash.MODULUS.longValue()),
            PyInt.of(PyHash.INF),
            PyInt.of(0),
            PyInt.of(PyHash.IMAG),
            PyStr.of("siphash13"),
            PyInt.of(64),
            PyInt.of(128),
            PyInt.of(0)
        });
    }

    /**
     * {@code sys.int_info}: the shape of a decimal digit inside this runtime's integers.
     *
     * <p>An int here is a Java {@code BigInteger}, not CPython's array of 30-bit digits, so the two
     * counts are the reference's own answers rather than a measurement; they exist because
     * {@code test_sys} and the decimal conversion tests read them. The two digit limits are the ones
     * {@link Numbers} enforces.
     */
    private static PyStructSeq intInfo() {
        String[] names = {
            "bits_per_digit", "sizeof_digit", "default_max_str_digits", "str_digits_check_threshold"
        };
        return PyStructSeq.of(PyType.INT_INFO, names, new PyObject[] {
            PyInt.of(30), PyInt.of(4), PyInt.of(4300), PyInt.of(640)
        });
    }

    /**
     * {@code sys.thread_info}: the thread implementation this runtime runs on.
     *
     * <p>The JVM schedules the threads, so the answer is the pthread shape a POSIX build reports; the
     * third item is the pthread version, which CPython leaves {@code None}.
     */
    private static PyStructSeq threadInfo() {
        String[] names = {"name", "lock", "version"};
        return PyStructSeq.of(PyType.THREAD_INFO, names, new PyObject[] {
            PyStr.of("pthread"), PyStr.of("mutex+cond"), PyNone.INSTANCE
        });
    }

    /**
     * {@code sys.float_info}: the shape of the C {@code double} this runtime computes in.
     *
     * <p>Every member is the IEEE-754 binary64 answer — the same ones the reference reports on any
     * platform whose {@code double} is binary64, which is what Java's {@code double} is. {@code dig} is
     * the number of decimal digits that survive a round trip and {@code rounds} is 1 for "to nearest".
     * {@code statistics} reads {@code mant_dig} at module scope to size its exact-arithmetic window.
     */
    private static PyStructSeq floatInfo() {
        String[] names = {
            "epsilon", "dig", "mant_dig", "max", "max_exp", "max_10_exp", "min", "min_exp",
            "min_10_exp", "radix", "rounds"
        };
        return PyStructSeq.of(PyType.FLOAT_INFO, names, new PyObject[] {
            PyFloat.of(Math.ulp(1.0)),
            PyInt.of(15),
            PyInt.of(53),
            PyFloat.of(Double.MAX_VALUE),
            PyInt.of(1024),
            PyInt.of(308),
            PyFloat.of(Double.MIN_NORMAL),
            PyInt.of(-1021),
            PyInt.of(-307),
            PyInt.of(2),
            PyInt.of(1)
        });
    }

    /**
     * {@code sys._jit}: the observation point for a just-in-time compiler.
     *
     * <p>This runtime has no JIT, so all three answers are False — which is what the reference answers
     * for a build without one, and what {@code test.support} reads once at module scope to decide
     * whether the JIT-only tests run.
     */
    private static PyModule jitModule() {
        PyModule module = new PyModule("sys._jit");
        module.set("__doc__", PyStr.of("Utilities for observing just-in-time compilation."));
        module.set("__package__", PyNone.INSTANCE);
        module.set("__loader__", PyNone.INSTANCE);
        module.set("__spec__", PyNone.INSTANCE);
        module.set(
                "is_active",
                PyNativeFunction.positional("is_active", args -> {
                    Arguments.none("is_active()", args, null);
                    return PyBool.FALSE;
                }).documented(
                        "is_active($module, /)\n"
                                + "--\n"
                                + "\n"
                                + "Return True if the topmost Python frame is currently executing JIT code "
                                + "(implies sys._jit.is_enabled()), and False otherwise."));
        module.set(
                "is_available",
                PyNativeFunction.positional("is_available", args -> {
                    Arguments.none("is_available()", args, null);
                    return PyBool.FALSE;
                }).documented(
                        "is_available($module, /)\n"
                                + "--\n"
                                + "\n"
                                + "Return True if the current Python executable supports JIT compilation, "
                                + "and False otherwise."));
        module.set(
                "is_enabled",
                PyNativeFunction.positional("is_enabled", args -> {
                    Arguments.none("is_enabled()", args, null);
                    return PyBool.FALSE;
                }).documented(
                        "is_enabled($module, /)\n"
                                + "--\n"
                                + "\n"
                                + "Return True if JIT compilation is enabled for the current Python process "
                                + "(implies sys._jit.is_available()), and False otherwise."));
        return module;
    }

    /**
     * {@code sys.implementation}: the namespace a program reads this implementation's identity from.
     *
     * <p>The six names are CPython 3.14's and in its order, because the order is what {@code repr} prints.
     * {@code name} and {@code cache_tag} claim CPython 3.14 on purpose: that is the behaviour this
     * runtime reproduces and what the standard library branches on. {@code version} is the same object
     * {@code sys.version_info} is, so the identity a program can rely on holds here as it does there —
     * the numbers themselves are this runtime's, which is why the two differ from the reference's build.
     *
     * <p>{@code supports_isolated_interpreters} is true, as it is in the reference's default build:
     * the runtime has no sub-interpreters of its own, but the value a program reads must be the one
     * the reference reports, because {@code test_sys} asserts it on every non-Emscripten build.
     */
    private static PyNamespace implementation() {
        PyNamespace namespace = new PyNamespace();
        namespace.set("name", PyStr.of("cpython"));
        namespace.set("cache_tag", PyStr.of(cacheTag()));
        namespace.set("version", PyVersionInfo.current());
        namespace.set("hexversion", PyInt.of(hexVersion()));
        namespace.set("_multiarch", PyStr.of(multiarch()));
        namespace.set("supports_isolated_interpreters", PyBool.TRUE);
        return namespace;
    }

    /**
     * {@code sys.implementation.cache_tag}, and the tag {@code __pycache__} names carry.
     *
     * <p>One string in one place because two modules build names from it: {@link #implementation()}
     * publishes it and {@link ImportlibExternal#newModule()} interpolates it into a cache filename.
     */
    static String cacheTag() {
        return "cpython-" + VERSION_MAJOR + VERSION_MINOR;
    }

    /**
     * {@code sys.implementation._multiarch}: the platform spelling CPython's build records.
     *
     * <p>Only the macOS value is reproduced, because that is the platform this runtime is measured on;
     * elsewhere the name is empty rather than a guess, and the milestone notes name the gap.
     */
    private static String multiarch() {
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        return os.startsWith("mac") ? "darwin" : "";
    }

    /**
     * {@code sys.platform}: the short spelling CPython records for the host, which is not the JVM's
     * {@code os.name} — macOS is {@code mac os x} there and {@code darwin} here.
     *
     * <p>Only the three platforms this runtime is measured on are spelled out; elsewhere the JVM's own
     * name is the honest answer rather than a guess.
     */
    private static String platform() {
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        if (os.startsWith("mac")) {
            return "darwin";
        }
        if (os.startsWith("windows")) {
            return "win32";
        }
        if (os.startsWith("linux")) {
            return "linux";
        }
        return os;
    }

    /**
     * The text {@code sys.copyright} carries, transcribed from the reference's {@code COPYRIGHT}.
     *
     * <p>{@code site.setcopyright} hands this string to {@code builtins.copyright}, whose
     * {@code _Printer} writes it out verbatim; 3.14.10's own {@code repr(sys.copyright)} is the source
     * of these four paragraphs, with no trailing newline.
     */
    private static final String COPYRIGHT =
            "Copyright (c) 2001 Python Software Foundation.\n"
                    + "All Rights Reserved.\n"
                    + "\n"
                    + "Copyright (c) 2000 BeOpen.com.\n"
                    + "All Rights Reserved.\n"
                    + "\n"
                    + "Copyright (c) 1995-2001 Corporation for National Research Initiatives.\n"
                    + "All Rights Reserved.\n"
                    + "\n"
                    + "Copyright (c) 1991-1995 Stichting Mathematisch Centrum, Amsterdam.\n"
                    + "All Rights Reserved.";

    private static PyModule buildSys() {
        PyModule sys = new PyModule("sys");
        // COPY_SYS_ATTR gives the three standard files a second name each, and the second name is the
        // same object: `sys.stdin is sys.__stdin__` reads true at startup and keeps reading true of the
        // second name after a program has replaced the first.
        sys.set("stdin", stdin);
        sys.set("__stdin__", stdin);
        sys.set("stdout", stdout);
        sys.set("__stdout__", stdout);
        sys.set("stderr", stderr);
        sys.set("__stderr__", stderr);
        sys.set("platform", PyStr.of(platform()));
        if (platform().equals("darwin")) {
            // `sysconfig` and `site` read this name before choosing where per-user packages live: a
            // truthy value selects the framework layout (`~/Library/Python/3.x`), the empty string the
            // `.local` road. The reference this runtime is measured against is a framework build, so
            // report the name it reports; a value of `""` would put a different directory on `sys.path`.
            sys.set("_framework", PyStr.of("Python"));
        }
        sys.set("maxsize", PyInt.of(Long.MAX_VALUE));
        sys.set("maxunicode", PyInt.of(0x10FFFF));
        // `repr(float)` here is the shortest text that reads back as the same number, which is what the
        // reference calls the `short` style; `test_builtin` only adds its `builtins` doctests when this
        // says so, and the doctests are what most of that test runs.
        sys.set("float_repr_style", PyStr.of("short"));
        sys.set("hexversion", PyInt.of(hexVersion()));
        sys.set("api_version", PyInt.of(1013));
        sys.set("byteorder", PyStr.of("little"));
        // This runtime builds no ABI flags of its own; `sysconfig` splices the name into the
        // `_sysconfigdata_*` module it looks for, and the reference's macOS build spells it empty.
        sys.set("abiflags", PyStr.of(""));
        // The trailing bracket is the field `platform._sys_version` parses as the compiler; CPython's
        // own string always carries one, and without it `platform.python_implementation()` raises, which
        // `wsgiref.simple_server` — imported by `test.test_asyncio.utils` — hits at module scope.
        sys.set("version", PyStr.of(pythonVersion() + " (Jython3 on the JVM) [Java]"));
        // `site.setcopyright` copies this into `builtins.copyright` at import time, which is what
        // `site` reads before it can finish and what `copyright` prints.
        sys.set("copyright", PyStr.of(COPYRIGHT));
        sys.set("executable", PyStr.of(executable()));
        // A venv keeps the interpreter it was made from here, which is what `venv` copies into a new
        // environment; the launcher separates the two, and outside a venv both answer the same path.
        sys.set("_base_executable",
                PyStr.of(System.getProperty("jy3.base_executable", executable())));
        String prefix = System.getProperty("jy3.prefix", "");
        sys.set("prefix", PyStr.of(prefix));
        sys.set("base_prefix",
                PyStr.of(System.getProperty("jy3.base_prefix", prefix)));
        // A normal installation keeps both pairs equal, and `sysconfig` reads all four at module scope.
        // `PYTHONHOME` may name the executable prefix separately, which the launcher keeps apart.
        String execPrefix = System.getProperty("jy3.exec_prefix", prefix);
        sys.set("exec_prefix", PyStr.of(execPrefix));
        sys.set("base_exec_prefix",
                PyStr.of(System.getProperty("jy3.base_exec_prefix", execPrefix)));
        sys.set("platlibdir", PyStr.of("lib"));
        sys.set("version_info", PyVersionInfo.current());
        sys.set("hash_info", hashInfo());
        sys.set("int_info", intInfo());
        sys.set("thread_info", threadInfo());
        sys.set("float_info", floatInfo());
        sys.set("_jit", jitModule());
        sys.set("implementation", implementation());
        // `_py_warnings` reads both at module scope: the flags to choose between the context-variable
        // and the global filter list, and the option list to replay `-W` switches. It replays them
        // itself, which is why the strings are handed over verbatim rather than interpreted here.
        sys.set("flags", sysFlags = flags());
        // The live flag, which a program may flip. It starts at the reference's default — false, or
        // true under `-B` — and this runtime honours the assignment by reporting it, not by starting to
        // write caches: it still writes none of its own accord, which is the named deviation in
        // `PLAN.md`. A program that guards a cache write with this flag therefore sees the branch the
        // reference sees, even though the write that branch authorises is not one this runtime makes.
        sys.set("dont_write_bytecode", PyBool.of(commandLine.dontWriteBytecode()));
        PyList warningOptions = PyList.empty();
        for (String option : commandLine.warnOptions()) {
            warningOptions.add(PyStr.of(option));
        }
        sys.set("warnoptions", warningOptions);
        // Only the `-X` keys the launcher accepted appear here, with the value the reference gives a
        // key that stands alone. A refused key never reaches this far.
        PyDict xOptions = PyDict.empty();
        for (String option : commandLine.xOptions()) {
            int equals = option.indexOf('=');
            String key = equals < 0 ? option : option.substring(0, equals);
            PyObject value =
                    equals < 0
                            ? PyBool.TRUE
                            : PyStr.of(option.substring(equals + 1));
            xOptions.put(PyStr.interned(key), value);
        }
        sys.set("_xoptions", xOptions);
        // `importlib._bootstrap_external.cache_from_source` reads this: `-X pycache_prefix` and
        // `PYTHONPYCACHEPREFIX` redirect the cache directory, and `None` leaves it in the
        // `__pycache__` beside its source.
        String pycachePrefix = commandLine.pycachePrefix();
        sys.set(
                "pycache_prefix",
                pycachePrefix == null ? PyNone.INSTANCE : PyStr.of(pycachePrefix));
        // `test_platform` reads this in `setUp` and restores it after every test; the reference's own
        // build reports its git identity here, and this runtime has no such build. The three items are
        // the names `platform` reads, and the empty branch and revision say the same thing an official
        // release build's would.
        sys.set("_git", PyTuple.of(PyStr.of("CPython"), PyStr.of(""), PyStr.of("")));
        // The command line as the process received it, before the launcher interpreted any switch.
        // `sys.argv` is the program's view; this is the one `subprocess` and `-m` runners echo back.
        PyList origArgv = PyList.empty();
        for (String argument : commandLine.origArgv()) {
            origArgv.add(PyStr.of(argument));
        }
        sys.set("orig_argv", origArgv);
        // `test_sys` compares this with the directory `os.__file__` lives in, and `site` uses it to
        // find the standard library after a venv split. The launcher knows the answer; an embedding
        // that never published it falls back to the directory that holds `os.py` on `sys.path`.
        sys.set("_stdlib_dir", PyStr.of(stdlibDir()));
        sys.set("argv", PyList.of(PyStr.of("jy3")));
        sys.set("path", pathList());
        // The reference's meta_path has three entries; this runtime has no frozen importer because it
        // has no frozen modules, and names that omission in the milestone notes. The other two are the
        // order the reference searches them in, which is what `import` walks below.
        sys.set("meta_path", PyList.of(BuiltinImporter.type(), PathFinder.type()));
        // The reference's two hooks, in its order: zip archives first, then directories. A zip file
        // is only refused for now, so every real entry falls through to the directory hook.
        sys.set("path_hooks", PyList.of(PyType.ZIP_IMPORTER, PyFileFinder.defaultHook()));
        sys.set("path_importer_cache", PyDict.empty());
        sys.set("modules", modules);
        sys.set("builtin_module_names",
                PyTuple.of(
                        PyStr.of("builtins"),
                        PyStr.of("sys"),
                        PyStr.of("_ast"),
                        PyStr.of("_datetime"),
                        PyStr.of("_socket"),
                        PyStr.of("_io"),
                        PyStr.of("_tokenize"),
                        PyStr.of("_opcode"),
                        PyStr.of("_signal"),
                        PyStr.of("_string"),
                        PyStr.of("_types"),
                        PyStr.of("_weakref"),
                        PyStr.of("itertools"),
                        PyStr.of("posix"),
                        PyStr.of("_collections"),
                        PyStr.of("gc"),
                        PyStr.of("marshal"),
                        PyStr.of("atexit"),
                        PyStr.of("_imp"),
                        PyStr.of("_random"),
                        PyStr.of("unicodedata"),
                        PyStr.of("resource"),
                        PyStr.of("_posixsubprocess"),
                        PyStr.of("select"),
                        PyStr.of("_sre"),
                        PyStr.of("_typing")));
        sys.set("defaultencoding", PyStr.of("utf-8"));
        // `traceback.TracebackException` asks this before it suggests a forgotten import, and the report
        // cannot format any failure without it.
        sys.set("stdlib_module_names", Suggestions.stdlibModuleNames());
        // `bdb.py` reads `sys.monitoring.events` at module scope and registers itself as a tool when the
        // attribute exists, so a debugger cannot be imported without it.
        sys.set("monitoring", Monitoring.newModule());
        // `test.support.catch_unraisable_exception` saves and replaces this hook, so the name has to
        // exist and be the same object under both spellings, as the reference has it. Where an
        // unraisable exception is reported from is a fact about finalization: see `Unraisable`.
        PyObject unraisableHook = Unraisable.defaultHook();
        sys.set("unraisablehook", unraisableHook);
        sys.set("__unraisablehook__", unraisableHook);
        // `subprocess` audits every spawn before it forks, and `pip` registers a hook that refuses
        // imports made after installation starts. The hooks are kept and called the way the reference
        // calls them; no event of the runtime's own is raised, which is named in the sys section of
        // `docs/plan/hard-walls-and-deviations.md`.
        sys.set("audit", new PyNativeFunction("audit", PyRuntime::audit)
                .documented("audit(event, /, *args)\n--\n\n"
                        + "Passes the event and arguments to all audit hooks."));
        sys.set("addaudithook", new PyNativeFunction("addaudithook", PyRuntime::addAuditHook)
                .documented("addaudithook(hook)\n--\n\n"
                        + "Adds a new audit hook callback."));
        sys.set("getdefaultencoding", noArguments(
                "getdefaultencoding", () -> PyStr.of("utf-8"),
                "getdefaultencoding($module, /)\n"
                        + "--\n"
                        + "\n"
                        + "Return the current default encoding used by the Unicode implementation."));
        // `os` builds `fsencode`/`fsdecode` out of these two at import time, so both must answer before
        // the first `import os` runs: names this runtime hands to Java are UTF-8, and the reference's
        // escape hatch for bytes that are not is the same handler.
        sys.set("getfilesystemencoding", noArguments(
                "getfilesystemencoding", () -> PyStr.of("utf-8"),
                "getfilesystemencoding($module, /)\n"
                        + "--\n"
                        + "\n"
                        + "Return the encoding used to convert Unicode filenames to OS filenames."));
        sys.set("getfilesystemencodeerrors", noArguments(
                "getfilesystemencodeerrors", () -> PyStr.of("surrogateescape"),
                "getfilesystemencodeerrors($module, /)\n"
                        + "--\n"
                        + "\n"
                        + "Return the error mode used to convert Unicode filenames to OS filenames."));
        // `collections.namedtuple` interns the typename before it builds the class, and `tokenize.py`
        // calls it at module scope, so the name has to answer before `unittest` can import.
        sys.set("intern", new PyNativeFunction(
                        "intern",
                        (args, kwNames) -> {
                            Arguments.exactlyOne("intern", args, kwNames);
                            if (!(args[0] instanceof PyStr text)) {
                                throw Slots.typeError("intern() argument must be str, not %s",
                                        args[0].getType().name());
                            }
                            if (text.getType() != PyType.STR) {
                                // A subclass carries its own `__hash__` and equality, so the reference
                                // refuses it rather than let one value stand for two behaviours.
                                throw Slots.typeError("can't intern subclass of string");
                            }
                            return text.internInPlace();
                        })
                .documented("intern($module, string, /)\n"
                        + "--\n"
                        + "\n"
                        + "\"\"Intern'' the given string.\n"
                        + "\n"
                        + "This enters the string in the (global) table of interned strings whose\n"
                        + "purpose is to speed up dictionary lookups."));
        // The probe `test_sys.test_intern` uses to see whether interning happened. A str subclass is
        // never interned, which is why the check is the flag rather than the type.
        sys.set("_is_interned", new PyNativeFunction(
                        "_is_interned",
                        (args, kwNames) -> {
                            Arguments.exactlyOne("_is_interned()", args, kwNames);
                            if (!(args[0] instanceof PyStr text)) {
                                throw Slots.typeError("must be str");
                            }
                            return PyBool.of(text.isInterned());
                        })
                .documented("_is_interned($module, string, /)\n"
                        + "--\n"
                        + "\n"
                        + "Return True if string is interned, otherwise False."));
        // `test_sys` asks whether each singleton is one the interpreter keeps forever; the answer is
        // the same set `getrefcount` gives the immortal sentinel for.
        sys.set("_is_immortal", new PyNativeFunction(
                        "_is_immortal",
                        (args, kwNames) -> {
                            Arguments.exactlyOne("_is_immortal()", args, kwNames);
                            return PyBool.of(isImmortal(args[0]));
                        })
                .documented("_is_immortal($module, object, /)\n"
                        + "--\n"
                        + "\n"
                        + "Return True if the object is immortal."));
        // There is one interpreter and one thread at a time in this runtime, so the GIL it emulates is
        // always enabled and never released.
        sys.set("_is_gil_enabled", noArguments(
                "_is_gil_enabled", () -> PyBool.TRUE,
                "_is_gil_enabled($module, /)\n"
                        + "--\n"
                        + "\n"
                        + "Return True if the GIL is currently enabled and False otherwise."));
        // Deprecated in 3.14; the cache it used to clear is not a thing this runtime keeps, so the
        // call warns exactly as the reference does and has nothing left to do.
        sys.set("_clear_type_cache", new PyNativeFunction(
                        "_clear_type_cache",
                        (args, kwNames) -> {
                            Arguments.none("_clear_type_cache()", args, kwNames);
                            WarningsModule.deprecate(
                                    "sys._clear_type_cache() is deprecated and will be removed in a"
                                            + " future version. Use sys._clear_type_descriptors()"
                                            + " instead.");
                            return PyNone.INSTANCE;
                        })
                .documented("_clear_type_cache($module, /)\n"
                        + "--\n"
                        + "\n"
                        + "Clear the internal type lookup cache."));
        // `dataclasses._add_slots` clears the two storage descriptors off the original class before it
        // copies the dictionary to a slotted replacement: the copy would otherwise carry a `__dict__`
        // getset and a `__weakref__` getset that name the old class's storage. CPython's clear also
        // invalidates the version tag that its method cache keys on; this runtime has no such cache —
        // every lookup walks the mro — so removing the two entries from the class dictionary is the
        // whole effect, not an approximation of it.
        sys.set("_clear_type_descriptors", new PyNativeFunction(
                        "_clear_type_descriptors",
                        (args, kwNames) -> {
                            Arguments.exactlyOne("sys._clear_type_descriptors()", args, kwNames);
                            if (!(args[0] instanceof PyType kind)) {
                                // The name is the type's `__name__`, the half of a dotted `tp_name` after
                                // the dot — and the None singleton's type is the one place where that is
                                // still not what CPython prints: its sentence says "None", measured.
                                PyType met = args[0].getType();
                                throw Slots.typeError(
                                        "_clear_type_descriptors() argument must be type, not %s",
                                        met == PyType.NONE ? "None" : met.name());
                            }
                            if (!(kind instanceof PyClass declared)) {
                                // A compiled-in type's dictionary is not a heap dictionary, which is the
                                // one thing CPython says about it that a caller can act on.
                                throw Slots.typeError("argument is immutable");
                            }
                            PyDict namespace = declared.namespace();
                            namespace.remove(PyStr.interned("__dict__"));
                            namespace.remove(PyStr.interned("__weakref__"));
                            return PyNone.INSTANCE;
                        })
                .documented("_clear_type_descriptors($module, type, /)\n"
                        + "--\n"
                        + "\n"
                        + "Private function for clearing certain descriptors from a type's dictionary.\n"
                        + "\n"
                        + "See gh-135228 for context."));
        // The JVM keeps no reference counts, so there is no number to answer for an ordinary object.
        // The reference's immortal objects are the one case where its answer is not a count either:
        // 3.14 reports `_Py_IMMORTAL_REFCNT` (3 << 30) for them however the program uses them. This
        // runtime keeps the same singleton set for the process lifetime, so reporting the same
        // sentinel says exactly what it says in the reference — "this object is never collected".
        // Every other object is refused rather than given an invented count.
        sys.set("getrefcount", new PyNativeFunction(
                        "getrefcount",
                        (args, kwNames) -> {
                            Arguments.exactlyOne("getrefcount", args, kwNames);
                            if (!isImmortal(args[0])) {
                                throw Slots.notImplemented("sys.getrefcount of a mortal object"
                                        + " (the JVM keeps no reference counts)");
                            }
                            return PyInt.of(IMMORTAL_REFCNT);
                        })
                .documented("getrefcount($module, object, /)\n"
                        + "--\n"
                        + "\n"
                        + "Return the reference count of object.\n"
                        + "\n"
                        + "The count returned is generally one higher than you might expect,\n"
                        + "because it includes the (temporary) reference as an argument to\n"
                        + "getrefcount().\n"
                        + "\n"
                        + "The JVM keeps no reference counts.  Only objects this runtime keeps for\n"
                        + "the process lifetime are answered, with the reference's immortal\n"
                        + "sentinel; every other object is refused with NotImplementedError."));
        // The monitoring tests use this only to make a C call; the numbers follow CPython's per-type
        // overheads closely enough for the cases programs actually look at, and an unsupported type
        // answers the optional default the way the reference does.
        sys.set("getsizeof", new PyNativeFunction("getsizeof", PyRuntime::getsizeof)
                .documented("getsizeof($module, object, default=None, /)\n"
                        + "--\n"
                        + "\n"
                        + "Return the size of object in bytes."));
        // `inspect.unwrap` reads this while `dataclasses` builds a class, which is the first thing
        // `unittest` imports that asks. The interpreter's stack is Java's, so the number is bookkeeping:
        // a program that raises it may still overflow where the reference would not, and the milestone
        // notes say so.
        sys.set("getrecursionlimit", noArguments(
                "getrecursionlimit", () -> PyInt.of(recursionLimit),
                "getrecursionlimit($module, /)\n"
                        + "--\n"
                        + "\n"
                        + "Return the current value of the recursion limit.\n"
                        + "\n"
                        + "The recursion limit is the maximum depth of the Python interpreter\n"
                        + "stack.  This limit prevents infinite recursion from causing an overflow\n"
                        + "of the C stack and crashing Python."));
        sys.set("setrecursionlimit", new PyNativeFunction(
                        "setrecursionlimit",
                        (args, kwNames) -> {
                            Arguments.exactlyOne("setrecursionlimit", args, kwNames);
                            BigInteger asked = Numbers.asIndex(args[0]);
                            if (asked.bitLength() > 31) {
                                throw Slots.overflowError(
                                        "Python int too large to convert to C int");
                            }
                            if (asked.signum() <= 0) {
                                throw Slots.valueError(
                                        "recursion limit must be greater or equal than 1");
                            }
                            // The reference refuses a limit below the frames the caller already has:
                            // `sys.setrecursionlimit(1)` from inside a deep call is not a reset.
                            int depth = Interpreter.recursionDepth();
                            if (asked.intValue() < depth) {
                                throw PyRaise.raise(
                                        ExceptionTypes.RECURSION_ERROR,
                                        "cannot set the recursion limit to "
                                                + asked
                                                + " at the recursion depth "
                                                + depth
                                                + ": the limit is too low");
                            }
                            recursionLimit = asked.intValue();
                            return PyNone.INSTANCE;
                        })
                .documented("setrecursionlimit($module, limit, /)\n"
                        + "--\n"
                        + "\n"
                        + "Set the maximum depth of the Python interpreter stack to n.\n"
                        + "\n"
                        + "This limit prevents infinite recursion from causing an overflow of the C\n"
                        + "stack and crashing Python.  The highest possible limit is platform-\n"
                        + "dependent."));
        // `os.py` asks this before defining `process_cpu_count`: a value the launcher configured
        // through `-X cpu_count` or `PYTHON_CPU_COUNT` makes that name an alias of `cpu_count`,
        // and -1 means no override, so the affinity answer is used instead.
        sys.set("_get_cpu_count_config", noArguments(
                "_get_cpu_count_config", () -> PyInt.of(commandLine.cpuCount()),
                "_get_cpu_count_config($module, /)\n"
                        + "--\n"
                        + "\n"
                        + "Return the configured CPU count, or -1 if not configured."));
        // Both directions of decimal int/str conversion read this limit; `test.test_decimal` and
        // `test_json` save and restore it around their long-digit cases.
        sys.set("get_int_max_str_digits", noArguments(
                "get_int_max_str_digits", () -> PyInt.of(Numbers.maxStrDigits()),
                "get_int_max_str_digits($module, /)\n"
                        + "--\n"
                        + "\n"
                        + "Return the maximum number of digits allowed in the integer string\n"
                        + "conversion.\n"
                        + "\n"
                        + "If no limit is set, returns 0."));
        sys.set("set_int_max_str_digits", new PyNativeFunction(
                        "set_int_max_str_digits",
                        (args, kwNames) -> {
                            Arguments.exactlyOne("set_int_max_str_digits", args, kwNames);
                            BigInteger asked = Numbers.asIndex(args[0]);
                            if (asked.bitLength() > 31) {
                                throw Slots.overflowError(
                                        "Python int too large to convert to C int");
                            }
                            int digits = asked.intValue();
                            if (digits != 0 && digits < 640) {
                                throw Slots.valueError(
                                        "maxdigits must be >= 640 or 0 for unlimited");
                            }
                            Numbers.setMaxStrDigits(digits);
                            // `sys.flags.int_max_str_digits` is the same setting seen through the
                            // sequence, which the reference updates in place.
                            sysFlags.set(17, PyInt.of(digits));
                            return PyNone.INSTANCE;
                        })
                .documented("set_int_max_str_digits($module, maxdigits, /)\n"
                        + "--\n"
                        + "\n"
                        + "Set the maximum number of digits allowed in the integer string\n"
                        + "conversion.\n"
                        + "\n"
                        + "If maxdigits is 0, the limit is disabled."));
        // 3.14 added `sys.is_remote_debug_enabled()` for the remote-debugging hooks a build may
        // carry. This runtime compiles none, so the answer is False; `test_sys`, `test_audit` and
        // `test_remote_pdb` all read it at module scope before deciding what to test.
        sys.set("is_remote_debug_enabled", noArguments(
                "is_remote_debug_enabled", () -> PyBool.FALSE,
                "is_remote_debug_enabled($module, /)\n"
                        + "--\n"
                        + "\n"
                        + "Return True if the interpreter was built with remote debugging support."));
        // `asyncio.base_events` reads this pair around `run_forever`; the value is bookkeeping here for
        // the reason the field comment gives.
        sys.set("get_coroutine_origin_tracking_depth", noArguments(
                "get_coroutine_origin_tracking_depth",
                () -> PyInt.of(coroutineOriginTrackingDepth),
                "get_coroutine_origin_tracking_depth($module, /)\n"
                        + "--\n"
                        + "\n"
                        + "Return the current coroutine origin tracking depth,\n"
                        + "the argument of set_coroutine_origin_tracking_depth()."));
        sys.set("set_coroutine_origin_tracking_depth", new PyNativeFunction(
                        "set_coroutine_origin_tracking_depth",
                        (args, kwNames) -> {
                            Arguments.exactlyOne(
                                    "set_coroutine_origin_tracking_depth", args, kwNames);
                            BigInteger asked = Numbers.asIndex(args[0]);
                            if (asked.bitLength() > 31) {
                                throw Slots.overflowError(
                                        "Python int too large to convert to C int");
                            }
                            coroutineOriginTrackingDepth = asked.intValue();
                            return PyNone.INSTANCE;
                        })
                .documented("set_coroutine_origin_tracking_depth($module, depth, /)\n"
                        + "--\n"
                        + "\n"
                        + "Set the current coroutine origin tracking depth.\n"
                        + "\n"
                        + "Has no effect other than storing the depth: coroutine objects in this\n"
                        + "runtime do not carry cr_origin."));
        // `asyncio.base_events` saves this pair around `run_forever` and restores it afterwards, and
        // `asyncio.runners` reads it to know whether the hooks it wants to install are already its own.
        // The pair is stored and handed back; neither hook is ever called, because an async generator in
        // this runtime has no finalizer to run one from (see the field comment above).
        sys.set("get_asyncgen_hooks", noArguments(
                "get_asyncgen_hooks",
                () -> new PyAsyncGenHooks(asyncgenFirstiter, asyncgenFinalizer),
                "get_asyncgen_hooks($module, /)\n"
                        + "--\n"
                        + "\n"
                        + "Return the installed asynchronous generators hooks.\n"
                        + "\n"
                        + "This returns a namedtuple of the form (firstiter, finalizer)."));
        sys.set("set_asyncgen_hooks", new PyNativeFunction(
                        "set_asyncgen_hooks",
                        (args, kwNames) -> {
                            int positional = Arguments.positional(args, kwNames);
                            int keywords = kwNames == null ? 0 : kwNames.length;
                            if (positional + keywords > 2) {
                                // The legacy parser's sentence, which names the function "function" and
                                // counts keywords with positionals.
                                throw Slots.typeError(
                                        "function takes at most 2 arguments (%d given)",
                                        positional + keywords);
                            }
                            PyObject firstiter = positional > 0 ? args[0] : null;
                            PyObject finalizer = positional > 1 ? args[1] : null;
                            boolean firstiterGiven = positional > 0;
                            boolean finalizerGiven = positional > 1;
                            for (int i = 0; i < keywords; i++) {
                                String name = kwNames[i];
                                PyObject value = args[positional + i];
                                if (name.equals("firstiter")) {
                                    if (firstiterGiven) {
                                        throw Slots.typeError(
                                                "argument for function given by name ('firstiter')"
                                                        + " and position (1)");
                                    }
                                    firstiter = value;
                                    firstiterGiven = true;
                                } else if (name.equals("finalizer")) {
                                    if (finalizerGiven) {
                                        throw Slots.typeError(
                                                "argument for function given by name ('finalizer')"
                                                        + " and position (2)");
                                    }
                                    finalizer = value;
                                    finalizerGiven = true;
                                } else {
                                    throw Slots.typeError(
                                            "this function got an unexpected keyword argument '%s'",
                                            name);
                                }
                            }
                            // A hook that was not named keeps its current value; only an explicit
                            // None clears one, which is what `set_asyncgen_hooks(finalizer=f)` does.
                            PyObject validatedFirstiter =
                                    firstiterGiven ? hook("firstiter", firstiter) : asyncgenFirstiter;
                            PyObject validatedFinalizer =
                                    finalizerGiven ? hook("finalizer", finalizer) : asyncgenFinalizer;
                            asyncgenFirstiter = validatedFirstiter;
                            asyncgenFinalizer = validatedFinalizer;
                            return PyNone.INSTANCE;
                        })
                .documented("set_asyncgen_hooks([firstiter] [, finalizer])\n"
                        + "\n"
                        + "Set a finalizer for async generators objects."));
        sys.set("is_finalizing", noArguments(
                "is_finalizing",
                () -> PyBool.FALSE,
                "is_finalizing($module, /)\n"
                        + "--\n"
                        + "\n"
                        + "Return True if Python is exiting."));
        // `doctest` saves and restores the trace function around every example it runs, so both
        // names exist and answer what `Tracing` holds: the per-thread hook, or the one the
        // all-threads form installed for a thread without its own.
        sys.set("gettrace", noArguments(
                "gettrace",
                Tracing::gettrace,
                "gettrace($module, /)\n"
                        + "--\n"
                        + "\n"
                        + "Return the current global trace function."));
        sys.set("settrace", new PyNativeFunction(
                        "settrace",
                        (args, kwNames) -> {
                            Arguments.exactlyOne("settrace", args, kwNames);
                            return Tracing.settrace(args[0]);
                        })
                .documented("settrace($module, function, /)\n"
                        + "--\n"
                        + "\n"
                        + "Set the global trace function."));
        // The profiling hook is the one the dispatch loop calls on every frame entry and exit; the
        // all-threads form `threading.setprofile_all_threads` writes is the fallback for a thread that
        // never installed one of its own. Both live in `Tracing`, where the evaluator reads them.
        sys.set("getprofile", noArguments(
                "getprofile",
                Tracing::getprofile,
                "getprofile($module, /)\n"
                        + "--\n"
                        + "\n"
                        + "Return the profiling function set with sys.setprofile()."));
        sys.set("setprofile", new PyNativeFunction(
                        "setprofile",
                        (args, kwNames) -> {
                            Arguments.exactlyOne("setprofile", args, kwNames);
                            PyObject function = args[0];
                            if (function != PyNone.INSTANCE && !Slots.isCallable(function)) {
                                throw Slots.typeError(
                                        "setprofile() argument must be callable or None");
                            }
                            Tracing.setprofile(function);
                            return PyNone.INSTANCE;
                        })
                .documented("setprofile($module, function, /)\n"
                        + "--\n"
                        + "\n"
                        + "Set the profiling function.  It will be called on each function call\n"
                        + "and return."));
        sys.set("_settraceallthreads", new PyNativeFunction(
                        "_settraceallthreads",
                        (args, kwNames) -> {
                            Arguments.exactlyOne("_settraceallthreads", args, kwNames);
                            PyObject function = args[0];
                            if (function != PyNone.INSTANCE && !Slots.isCallable(function)) {
                                throw Slots.typeError(
                                        "_settraceallthreads() argument must be callable or None");
                            }
                            // Every thread without a hook of its own inherits this one, and the caller
                            // drops its own so that the all-threads form applies to it too.
                            Tracing.setTraceAllThreads(function);
                            return PyNone.INSTANCE;
                        })
                .documented("_settraceallthreads($module, func, /)\n"
                        + "--\n"
                        + "\n"
                        + "Set the tracing function for all currently running threads."));
        sys.set("_setprofileallthreads", new PyNativeFunction(
                        "_setprofileallthreads",
                        (args, kwNames) -> {
                            Arguments.exactlyOne("_setprofileallthreads", args, kwNames);
                            PyObject function = args[0];
                            if (function != PyNone.INSTANCE && !Slots.isCallable(function)) {
                                throw Slots.typeError(
                                        "_setprofileallthreads() argument must be callable or None");
                            }
                            // Every thread without a function of its own sees this one; the calling
                            // thread drops its override so that it sees it too, which is what keeps
                            // the restore in `setprofile_all_threads`'s `finally` visible here.
                            Tracing.setProfileAllThreads(function);
                            return PyNone.INSTANCE;
                        })
                .documented("_setprofileallthreads($module, func, /)\n"
                        + "--\n"
                        + "\n"
                        + "Set the profiling function for all currently running threads."));
        sys.set("getswitchinterval", noArguments(
                "getswitchinterval",
                () -> PyFloat.of(Gil.switchInterval()),
                "getswitchinterval($module, /)\n"
                        + "--\n"
                        + "\n"
                        + "Return the current thread switch interval; see setswitchinterval()."));
        sys.set("setswitchinterval", new PyNativeFunction(
                        "setswitchinterval",
                        (args, kwNames) -> {
                            Arguments.exactlyOne("setswitchinterval", args, kwNames);
                            Double seconds = Numbers.floatOf(args[0]);
                            if (seconds == null) {
                                throw Slots.typeError(
                                        "must be real number, not %s",
                                        args[0].getType().name());
                            }
                            Gil.setSwitchInterval(seconds);
                            return PyNone.INSTANCE;
                        })
                .documented("setswitchinterval($module, interval, /)\n"
                        + "--\n"
                        + "\n"
                        + "Set the current thread switch interval; see getswitchinterval()."));
        sys.set(
                "exc_info",
                noArguments(
                        "exc_info",
                        PyRuntime::excInfo,
                        "exc_info($module, /)\n"
                                + "--\n"
                                + "\n"
                                + "Return current exception information: (type, value, traceback).\n"
                                + "\n"
                                + "Return information about the most recent exception caught by an except\n"
                                + "clause in the current stack frame or in an older stack frame."));
        sys.set(
                "exception",
                noArguments(
                        "exception",
                        PyRuntime::handledValue,
                        "exception($module, /)\n"
                                + "--\n"
                                + "\n"
                                + "Return the current exception.\n"
                                + "\n"
                                + "Return the exception currently being handled, or None if no exception\n"
                                + "is currently being handled."));
        sys.set(
                "_getframe",
                new PyNativeFunction("_getframe", PyRuntime::getframe)
                        .documented(
                                "_getframe($module, depth=0, /)\n"
                                        + "--\n"
                                        + "\n"
                                        + "Return a frame object from the call stack.\n"
                                        + "\n"
                                        + "If optional integer depth is given, return the frame object"
                                        + " that many\n"
                                        + "calls below the top of the stack.  If that is deeper than the"
                                        + " call\n"
                                        + "stack, ValueError is raised.  The default for depth is zero,"
                                        + " returning\n"
                                        + "the frame at the top of the call stack.\n"
                                        + "\n"
                                        + "This function should be used for internal and specialized"
                                        + " purposes\n"
                                        + "only."));
        // The module a frame runs in, which is a read of its `__name__` global. Running off the end
        // of the stack answers None rather than raising, unlike `_getframe`.
        sys.set(
                "_getframemodulename",
                new PyNativeFunction("_getframemodulename", PyRuntime::getframemodulename)
                        .documented(
                                "_getframemodulename($module, depth=0, /)\n"
                                        + "--\n"
                                        + "\n"
                                        + "Return the name of the module the frame is running in.\n"
                                        + "\n"
                                        + "If optional integer depth is given, return the module name of"
                                        + " the frame\n"
                                        + "that many calls below the top of the stack.  If that is deeper"
                                        + " than the call\n"
                                        + "stack, None is returned."));
        // COPY_SYS_ATTR files the original a second time under the doubled name, and files the very same
        // object: `sys.__displayhook__ is sys.displayhook` reads true at startup, and keeps reading true of
        // the second name after a program has replaced the first.
        PyObject displayhook =
                new PyNativeFunction("displayhook", PyRuntime::displayhook)
                        .documented(
                                "displayhook($module, object, /)\n"
                                        + "--\n"
                                        + "\n"
                                        + "Print an object to sys.stdout and also save it in builtins._");
        sys.set("displayhook", displayhook);
        sys.set("__displayhook__", displayhook);
        sys.set(
                "exit",
                new PyNativeFunction("exit", PyRuntime::systemExit)
                        .documented(
                                "exit($module, status=None, /)\n"
                                        + "--\n"
                                        + "\n"
                                        + "Exit the interpreter by raising SystemExit(status).\n"
                                        + "\n"
                                        + "If the status is omitted or None, it defaults to zero (i.e.,"
                                        + " success).\n"
                                        + "If the status is an integer, it will be used as the system exit"
                                        + " status.\n"
                                        + "If it is another kind of object, it will be printed and the"
                                        + " system\n"
                                        + "exit status will be one (i.e., failure)."));
        // COPY_SYS_ATTR gives the two names the one object, so `sys.excepthook is sys.__excepthook__`
        // reads true until a script replaces the first of them — and then keeps reading true of the
        // second, which still holds this object.
        PyObject excepthook =
                new PyNativeFunction("excepthook", PyRuntime::excepthook)
                        .documented(
                                "excepthook($module, exctype, value, traceback, /)\n"
                                        + "--\n"
                                        + "\n"
                                        + "Handle an exception by displaying it with a traceback on"
                                        + " sys.stderr.");
        sys.set("excepthook", excepthook);
        sys.set("__excepthook__", excepthook);
        // The same two-name filing, for the hook builtins.breakpoint reaches. Replacement and deletion
        // are the point: a program may install its own hook or remove the name, so this is a plain
        // module attribute and not a field the runtime consults.
        PyObject breakpointhook =
                new PyNativeFunction("breakpointhook", PyRuntime::breakpointHook)
                        .documented(
                                "breakpointhook($module, /, *args, **kwargs)\n"
                                        + "--\n"
                                        + "\n"
                                        + "This hook function is called by built-in breakpoint().\n");
        sys.set("breakpointhook", breakpointhook);
        sys.set("__breakpointhook__", breakpointhook);
        return sys;
    }

    /**
     * {@code sys.breakpointhook}: the default behind {@code breakpoint()}, PEP 553's one switch.
     *
     * <p>{@code PYTHONBREAKPOINT} is read the way a program has set it — through {@code os.environ}, which
     * is where {@code EnvironmentVarGuard} and every script's {@code os.environ[...] = ...} land. An unset
     * or empty value means the reference default: import {@code pdb} and call its {@code set_trace} with
     * the arguments. {@code "0"} means do nothing at all. Anything else names one callable in the
     * reference's {@code module.attr} spelling — a bare name looks in {@code builtins} — and an
     * unimportable name is a {@code RuntimeWarning} rather than an exception, after which the hook answers
     * {@code None}.
     */
    private static PyObject breakpointHook(PyObject[] args, String[] kwNames) {
        String setting = breakpointSetting();
        if (setting == null || setting.isEmpty()) {
            PyObject pdb = PyRuntime.importModule("pdb");
            return Slots.getAttr(pdb, "set_trace").call(args, PyBoundMethod.keywordTuple(kwNames));
        }
        if (setting.equals("0")) {
            return PyNone.INSTANCE;
        }
        int dot = setting.lastIndexOf('.');
        String moduleName = dot < 0 ? "builtins" : setting.substring(0, dot);
        String attribute = dot < 0 ? setting : setting.substring(dot + 1);
        PyObject hook = null;
        if (!moduleName.isEmpty() && !attribute.isEmpty()) {
            try {
                hook = Slots.getAttr(PyRuntime.importModule(moduleName), attribute);
            } catch (PyRaise missing) {
                hook = null;
            }
        }
        if (hook == null) {
            ignoreBreakpointSetting(setting);
            return PyNone.INSTANCE;
        }
        return hook.call(args, PyBoundMethod.keywordTuple(kwNames));
    }

    /** {@code PYTHONBREAKPOINT} as the program sees it: {@code os.environ}, not the JVM's own map. */
    private static String breakpointSetting() {
        PyObject environ = Slots.getAttr(PyRuntime.importModule("os"), "environ");
        PyObject value = Slots.call(
                Slots.getAttr(environ, "get"), new PyObject[] {PyStr.of("PYTHONBREAKPOINT")}, null);
        return value == PyNone.INSTANCE ? null : value.str();
    }

    /** CPython's one warning for a name it cannot import; a warning promoted to an error propagates. */
    private static void ignoreBreakpointSetting(String setting) {
        warn("Ignoring unimportable $PYTHONBREAKPOINT: \"" + setting + "\"", "RuntimeWarning");
    }

    /**
     * {@code PyErr_WarnEx}: report a warning raised from a Java-implemented operation.
     *
     * <p>The caller has no Python frame of its own, so {@code warnings.warn} with the default
     * {@code stacklevel} attributes the warning to the frame that called into this runtime — which is
     * what the C function does when its {@code stacklevel} is 1.
     *
     * <p>{@code warnings} is the reference's own {@code warnings.py}; a run with no standard library
     * reachable has none to import, and that run keeps going rather than turning a warning into an
     * error the reference never raises.
     */
    static void warn(String message, String categoryName) {
        warn(message, categoryName, 1);
    }

    /** The same warning at a chosen {@code stacklevel}, as {@code io.text_encoding} needs. */
    static void warn(String message, String categoryName, int stacklevel) {
        PyObject warnings;
        try {
            warnings = importModule("warnings");
        } catch (PyRaise missing) {
            if (missing.value().exceptionType().matches(ExceptionTypes.MODULE_NOT_FOUND_ERROR)) {
                return;
            }
            throw missing;
        }
        PyObject category = Slots.getAttr(importModule("builtins"), categoryName);
        Slots.call(
                Slots.getAttr(warnings, "warn"),
                new PyObject[] {PyStr.of(message), category, PyInt.of(stacklevel)},
                null);
    }

    /**
     * {@code sys.excepthook}: the printer CPython installs as the default, with its argument table in
     * front.
     *
     * <p>Two of the three arguments are what the display uses and one is not. The type is ignored —
     * {@code sys_excepthook_impl} hands the value to {@code PyErr_Display} and lets the value's own class
     * name the complaint, which is why {@code sys.excepthook(TypeError, ValueError('a'), None)} reads
     * {@code ValueError: a}. The traceback has one use: {@code _PyErr_Display} hangs it on the value where
     * the value carries none, because otherwise nothing would show it (CPython's issue 18776). Where the
     * value already travelled with its own, the argument is dropped.
     *
     * <p>A value that is not an exception is not refused by the table — the arguments are never type
     * checked. The Python printer rejects it, the display falls back to the C one, and the C one writes
     * its one line of complaint and shows nothing else; {@link TracebackReport} transcribes the Python
     * printer, so this is where that fallback has to be written out.
     */
    private static PyObject excepthook(PyObject[] args, String[] kwNames) {
        // The keyword refusal comes from the call machinery, before the body is entered, and it spells
        // the function as module and name: cfunction_check_kwargs formats _PyObject_FunctionStr(func).
        Arguments.noKeywords("sys.excepthook()", kwNames);
        Arguments.exactly("excepthook", args, kwNames, 3);
        if (!(args[1] instanceof PyBaseException value)) {
            stderr().writeText(
                    "TypeError: print_exception(): Exception expected for value, "
                            + args[1].getType().name()
                            + " found\n");
            return PyNone.INSTANCE;
        }
        if (args[2] instanceof PyTraceback handed && value.traceback() == PyNone.INSTANCE) {
            value.setTraceback(handed);
        }
        TracebackReport.print(value);
        return PyNone.INSTANCE;
    }

    /**
     * {@code sys._getframe}: the frame {@code depth} calls above the one that asked for it.
     *
     * <p>The argument is a C {@code int} read through {@code _PyLong_AsInt}, which is why a {@code str} gets
     * the index refusal and {@code 2 ** 100} overflows; a keyword is refused by the call machinery before
     * the body, and the count says {@code _getframe expected at most 1 argument, got 2} — bare, without the
     * module qualifier. A negative depth is not an error in the reference: the walk only runs while depth is
     * positive, so the top frame comes back. Only running off the end of the chain is a {@code ValueError}.
     */
    private static PyObject getframe(PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("sys._getframe()", kwNames);
        Arguments.atMost("_getframe", args, kwNames, 1);
        int depth = args.length == 0 ? 0 : Numbers.cInteger(args[0]);
        Frame frame = Interpreter.currentFrame();
        while (depth > 0 && frame != null) {
            frame = frame.back();
            depth--;
        }
        if (frame == null) {
            throw Slots.valueError("call stack is not deep enough");
        }
        PyObject found = frame.frameObject();
        raiseAuditEvent("sys._getframe", found);
        return found;
    }

    /** {@code sys._getframemodulename}: the {@code __name__} global of the frame {@code depth} above. */
    private static PyObject getframemodulename(PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("sys._getframemodulename()", kwNames);
        Arguments.atMost("_getframemodulename", args, kwNames, 1);
        int depth = args.length == 0 ? 0 : Numbers.cInteger(args[0]);
        raiseAuditEvent("sys._getframemodulename", PyInt.of(depth));
        Frame frame = Interpreter.currentFrame();
        while (depth > 0 && frame != null) {
            frame = frame.back();
            depth--;
        }
        if (frame == null) {
            return PyNone.INSTANCE;
        }
        PyObject name = Slots.mappingGet(frame.globals(), PyStr.interned("__name__"));
        return name == null ? PyNone.INSTANCE : name;
    }

    /**
     * {@code sys.displayhook}: what the interpreter shows for the last expression, asked for by name.
     *
     * <p>{@code sys_displayhook} (Python/sysmodule.c:751) does five things, in an order a program can see.
     * It reads the builtins module first, before it looks at the value at all. {@code None} is not a result
     * worth showing, and a {@code None} leaves both the stream and the saved name untouched. Any other value
     * is saved as {@code None} first — the C comment gives the reason, "Before, set '_' to None to avoid
     * recursion", for a value whose own {@code __repr__} reads {@code _} back — and only then is {@code
     * sys.stdout} required: a stdout deleted, or replaced by {@code None}, is the same refusal rather than
     * silence. The repr and the newline are two separate calls to {@code write}, and the value is saved last,
     * which is why a value whose repr refuses is the one value {@code _} never gets.
     */
    private static PyObject displayhook(PyObject[] args, String[] kwNames) {
        Arguments.exactlyOne("sys.displayhook()", args, kwNames);
        PyObject builtins = importModule("builtins");
        PyObject value = args[0];
        if (value == PyNone.INSTANCE) {
            return PyNone.INSTANCE;
        }
        Slots.setAttr(builtins, "_", PyNone.INSTANCE);
        PyObject stream = sysAttribute("stdout");
        if (stream == null || stream == PyNone.INSTANCE) {
            throw Slots.runtimeError("lost sys.stdout");
        }
        // `PyFile_WriteObject(o, outf, 0)` writes the repr — quoted, for a string — and the newline that
        // follows it is a second, separate call with the one character printed raw. A repr the stream's own
        // encoding and handler refuse is not a failed display: the reference clears that error and writes
        // the same repr through `backslashreplace`, so an ASCII terminal still shows `\xe9` for `é`.
        try {
            write(stream, value.repr());
        } catch (PyRaise refusal) {
            if (!refusal.value().exceptionType().matches(ExceptionTypes.UNICODE_ENCODE_ERROR)) {
                throw refusal;
            }
            displayhookUnencodable(stream, value);
        }
        write(stream, "\n");
        Slots.setAttr(builtins, "_", value);
        return PyNone.INSTANCE;
    }

    /**
     * {@code sys_displayhook_unencodable} (Python/sysmodule.c:684): the repr again, encoded under the
     * stream's own {@code encoding} with {@code backslashreplace}.
     *
     * <p>The reference prefers the stream's binary layer: the escaped octets are already what the terminal
     * should receive, so they go to {@code buffer.write} when that row exists. A stream with no buffer
     * re-decodes the octets strictly and writes the resulting text through its own {@code write}.
     */
    private static void displayhookUnencodable(PyObject stream, PyObject value) {
        PyObject spelling = Slots.getAttr(stream, "encoding");
        String encoding = spelling instanceof PyStr name ? name.getValue() : Slots.str(spelling);
        PyBytes encoded = Encoder.encode(Slots.repr(value), encoding, "backslashreplace");
        PyObject buffer;
        try {
            buffer = Slots.getAttr(stream, "buffer");
        } catch (PyRaise missing) {
            if (!missing.value().exceptionType().matches(ExceptionTypes.ATTRIBUTE_ERROR)) {
                throw missing;
            }
            buffer = null;
        }
        if (buffer != null) {
            Slots.call(Slots.getAttr(buffer, "write"), new PyObject[] {encoded}, null);
            return;
        }
        write(stream, Decoder.decode(encoded.getValue(), encoding, "strict"));
    }

    /** One {@code sys.stdout.write} of a line of text, reached through the stream's own member. */
    private static void write(PyObject stream, String text) {
        Slots.call(Slots.getAttr(stream, "write"), new PyObject[] {PyStr.of(text)}, null);
    }

    /** One half of {@code sys.set_asyncgen_hooks}: {@code None} clears it, a callable replaces it. */
    private static PyObject hook(String name, PyObject value) {
        if (value == null || value == PyNone.INSTANCE) {
            return PyNone.INSTANCE;
        }
        if (!Slots.isCallable(value)) {
            throw Slots.typeError("callable %s expected, got %s", name, value.getType().name());
        }
        return value;
    }

    /** The audit hooks {@code sys.addaudithook} filed, in the order they were added. */
    private static final List<PyObject> auditHooks = new ArrayList<>();

    /** {@code sys.addaudithook(hook)}: raise the event, then file the hook. */
    private static PyObject addAuditHook(PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("addaudithook()", kwNames);
        if (args.length < 1) {
            throw Slots.typeError("addaudithook() missing required argument 'hook' (pos 1)");
        }
        if (args.length > 1) {
            throw Slots.typeError("addaudithook() takes at most 1 argument (%d given)", args.length);
        }
        // The reference announces the addition to the hooks already filed, and only then files the
        // new one, so the hook being added never sees its own event. An `Exception` a hook raises
        // refuses the addition but is swallowed; only a `BaseException` escapes (sysmodule.c
        // `sys_addaudithook_impl`).
        try {
            audit(PyStr.of("sys.addaudithook"), new PyObject[0]);
        } catch (PyRaise refused) {
            if (!Classes.subclassOf(refused.value().getType(), ExceptionTypes.EXCEPTION)) {
                throw refused;
            }
            return PyNone.INSTANCE;
        }
        auditHooks.add(args[0]);
        return PyNone.INSTANCE;
    }

    /** {@code sys.audit(event, *args)}: hand the event to every hook in the order they were added. */
    private static PyObject audit(PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("audit()", kwNames);
        if (args.length < 1) {
            throw Slots.typeError("audit expected at least 1 argument, got 0");
        }
        if (!(args[0] instanceof PyStr)) {
            // The event name is a clinic `str`, so a non-string is refused before any hook runs.
            throw Slots.typeError(
                    "audit() argument 1 must be str, not %s", args[0].getType().name());
        }
        PyObject[] eventArgs = new PyObject[args.length - 1];
        System.arraycopy(args, 1, eventArgs, 0, eventArgs.length);
        audit(args[0], eventArgs);
        return PyNone.INSTANCE;
    }

    /**
     * Raises an event this runtime itself emits, the way {@code PySys_Audit} does from C.
     *
     * <p>{@code open} and {@code import} are the two the reference raises inside the interpreter, and
     * a hook that raises refuses the operation, so callers raise this before the work begins.
     */
    public static void raiseAuditEvent(String event, PyObject... eventArgs) {
        audit(PyStr.of(event), eventArgs);
    }

    static void audit(PyObject event, PyObject[] eventArgs) {
        if (auditHooks.isEmpty()) {
            return;
        }
        PyTuple arguments = PyTuple.of(eventArgs);
        // A hook may add another hook, so the iteration runs over the list as it stood.
        for (PyObject hook : new ArrayList<>(auditHooks)) {
            Slots.call(hook, new PyObject[] {event, arguments}, null);
        }
    }

    /**
     * A {@code METH_NOARGS} member of {@code sys}, with the sentence its clinic row carries.
     *
     * <p>The calling convention refuses both kinds of argument before the body is entered, and names the
     * function as module and name while doing it: {@code sys.exc_info(1)} is "takes no arguments (1 given)"
     * and {@code sys.exc_info(x=1)} is "takes no keyword arguments". {@link
     * PyNativeFunction#positional} files only the second of those, and a row whose table is {@code
     * ($module, /)} has no room for the first either.
     */
    private static PyNativeFunction noArguments(
            String name, java.util.function.Supplier<PyObject> body, String internal) {
        return new PyNativeFunction(
                        name,
                        (args, kwNames) -> {
                            Arguments.none("sys." + name + "()", args, kwNames);
                            return body.get();
                        })
                .documented(internal);
    }

    /** The saturated refcount 3.14 reports for an immortal object — a sentinel, not a count. */
    private static final long IMMORTAL_REFCNT = 3L << 30;

    /** Whether this runtime keeps {@code value} for the whole process lifetime, as 3.14 does. */
    private static boolean isImmortal(PyObject value) {
        return value == PyNone.INSTANCE
                || value == PyBool.TRUE
                || value == PyBool.FALSE
                || value == PyEllipsis.INSTANCE
                || value == PyNotImplemented.INSTANCE
                || value == PyTuple.EMPTY
                || (value instanceof PyInt number && number.isImmortal())
                || (value instanceof PyStr text
                        && (text.isInterned() || isLatin1Singleton(text.getValue())))
                || (value instanceof PyBytes bytes && bytes.getValue().length <= 1)
                // A compiled-in type lives as long as the interpreter does; only a class Python
                // wrote is collectable.
                || (value instanceof PyType type && !TypeLayout.heap(type));
    }

    /** The 0- and 1-character latin1 strings CPython shares and immortalizes. */
    private static boolean isLatin1Singleton(String value) {
        return value.length() <= 1 && (value.isEmpty() || value.charAt(0) < 0x100);
    }

    /**
     * {@code sys.getsizeof}: the bytes a value really occupies.
     *
     * <p>The reference asks the value's own {@code __sizeof__} and adds the collector's header when
     * the type is GC-tracked. This runtime's built-in types report a C struct size that does not
     * describe the JVM's storage, so the handful a program looks at most are answered from the table
     * below — the same numbers the reference reports on this platform — and everything else walks the
     * reference's route: the method if there is one, the optional default if there is not.
     */
    private static PyObject getsizeof(PyObject[] args, String[] kwNames) {
        Arguments.between("getsizeof", args, kwNames, 1, 2);
        PyObject value = args[0];
        Long known = builtinSize(value);
        if (known != null) {
            return PyInt.of(known);
        }
        PyObject method = Dirs.lookupSpecial(value, "__sizeof__");
        if (method == null) {
            if (args.length > 1) {
                return args[1];
            }
            throw Slots.typeError(
                    "Type %.100s doesn't define __sizeof__", value.getType().filedName());
        }
        try {
            PyObject answered = method.call(new PyObject[0], null);
            if (!(answered instanceof PyInt)) {
                throw Slots.typeError("__sizeof__() should return an int");
            }
            BigInteger size = Numbers.asInteger(answered);
            if (size.signum() < 0) {
                throw Slots.valueError("__sizeof__() should return >= 0");
            }
            if (size.bitLength() > 63) {
                throw Slots.overflowError("Python int too large to convert to C ssize_t");
            }
            long bytes = size.longValue();
            if ((TypeLayout.flags(value.getType()) & TypeLayout.HAVE_GC) != 0) {
                // A GC-managed value carries the collector's header ahead of it. The addition is
                // arbitrary precision: the reference answers sys.maxsize + 16 as an int, and only
                // the method's own answer has to fit in a ssize_t.
                return PyInt.of(BigInteger.valueOf(bytes).add(BigInteger.valueOf(16)));
            }
            return PyInt.of(bytes);
        } catch (PyRaise failure) {
            if (args.length > 1) {
                return args[1];
            }
            throw failure;
        }
    }

    /** The reference's per-type answers for the built-in types, or null for everything else. */
    private static Long builtinSize(PyObject value) {
        PyType type = value.getType();
        if (type == PyType.BOOL) {
            return 28L;
        }
        if (type == PyType.BYTES) {
            return 33L + ((PyBytes) value).getValue().length;
        }
        if (type == PyType.STR) {
            return 49L + (long) ((PyStr) value).getValue().length() * 2;
        }
        if (type == PyType.INT) {
            return 28L;
        }
        if (type == PyType.FLOAT) {
            return 24L;
        }
        if (type == PyType.LIST) {
            return 56L + 8L * ((PyList) value).size();
        }
        if (type == PyType.TUPLE) {
            return 40L + 8L * ((PyTuple) value).getArray().length;
        }
        if (type == PyType.DICT) {
            return 64L + 24L * ((PyDict) value).size();
        }
        if (type == PyType.SET) {
            return 216L + 24L * ((PySet) value).size();
        }
        return null;
    }

    /**
     * {@code sys.exc_info()}: the handled exception as a {@code (type, value, traceback)} triple.
     *
     * <p>The third is the traceback the exception travelled in on, which is the one thing a handler can
     * report that a fresh exception could not: it names the frames above the raise, including this handler's
     * own frame at the call that failed. Type and value are exactly what {@code PUSH_EXC_INFO} stored.
     */
    private static PyObject excInfo() {
        if (!(handledException() instanceof PyBaseException error)) {
            return PyTuple.of(PyNone.INSTANCE, PyNone.INSTANCE, PyNone.INSTANCE);
        }
        return PyTuple.of(error.getType(), error, error.traceback());
    }

    /**
     * {@code sys.exception()}: the value of the handled exception, or None.
     *
     * <p>That is the second item of {@link #excInfo()} and nothing else — the sentence CPython 3.11
     * added for the common case of wanting only the instance.
     */
    private static PyObject handledValue() {
        return handledException() instanceof PyBaseException error ? error : PyNone.INSTANCE;
    }

    /**
     * {@code sys.hexversion}'s last byte: the release level this runtime claims, shifted up against its
     * serial. {@code 0xF0} is final, serial zero.
     */
    private static int hexVersion() {
        return (VERSION_MAJOR << 24) | (VERSION_MINOR << 16) | (VERSION_MICRO << 8) | 0xF0;
    }

    /**
     * {@code sys.exit(n)}, whose whole meaning is the exception the launcher catches.
     *
     * <p>The value is made by calling the class rather than by building one, because that is what {@code
     * PyErr_SetObject} does — {@code _PyErr_CreateExc} runs {@code SystemExit}'s creator and then its
     * initialiser, and the initialiser is the only thing that fills {@code e.code}. No argument and {@code
     * None} are the same exit and both hand the class nothing, which is why a call of {@code sys.exit(None)}
     * has empty arguments while {@code sys.exit((1, 2))} keeps the pair as one.
     */
    private static PyObject systemExit(PyObject[] args, String[] kwNames) {
        // `METH_FASTCALL` with no keyword flag: the calling machine refuses the named argument before
        // `sys_exit` ever runs `_PyArg_CheckPositional`, so `sys.exit(x=1)` never reaches the exit at all.
        Arguments.noKeywords("sys.exit()", kwNames);
        Arguments.atMost("exit", args, kwNames, 1);
        PyObject[] given = args.length == 0 || args[0] == PyNone.INSTANCE ? new PyObject[0] : args;
        throw PyRaise.of((PyBaseException) Slots.call(ExceptionTypes.SYSTEM_EXIT, given, null));
    }
}
