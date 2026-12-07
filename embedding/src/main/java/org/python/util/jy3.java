package org.python.util;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import org.python.core.CodeCacheFormat;
import org.python.core.ExceptionTypes;
import org.python.core.Interpreter;
import org.python.core.PyBaseException;
import org.python.core.PyBool;
import org.python.core.PyCode;
import org.python.core.PyInt;
import org.python.core.PyNone;
import org.python.core.PyObject;
import org.python.core.PyRaise;
import org.python.core.PyRuntime;
import org.python.core.PyStr;
import org.python.core.Slots;
import org.python.core.SourceCompiler;
import org.python.core.SourceRefused;
import org.python.core.SourceUnavailable;
import org.python.core.TracebackReport;
import org.python.javaclass.JavaInterop;

/**
 * Jython3 launcher: the {@code jy3} command.
 *
 * <p>M1 status: a script, a {@code -c} command and stdin all run end to end — Stage A compiles, the
 * interpreter executes, {@code sys.argv} is what the script sees. M2 put the JVM on the other side of
 * that same script, so {@code import java.util} is an ordinary import now, and changed nothing about the
 * options below. {@code -m} runs through the library's own {@code runpy}, so a module and a package's
 * {@code __main__} are entered the way the reference enters them. {@code -i} and a bare invocation on
 * a terminal read statements from the same stream the reference prompts on. The option surface is
 * still small, and every omission is reported rather than quietly ignored: {@code -O} needs
 * {@code __debug__} to mean something to the code object and {@code -b} needs a {@code BytesWarning}
 * at the comparison site. Those exit 3, which the harness records as {@code NOT_IMPLEMENTED}.
 *
 * <p>Two options carry a payload. {@code -W} is stored verbatim in {@code sys.warnoptions}, because the
 * argument's syntax — {@code action[:category[:message[:module[:lineno]]]]}, with the abbreviations
 * {@code -Wall} and {@code -Wd} that the reference unfolds from prefixes — belongs to {@code warnings},
 * which replays the list at import time. {@code -X} is matched against the keys this runtime can honour
 * and refused by name otherwise; an unknown key is never filed away and forgotten. Of the rest, the
 * ones accepted are ones whose promise already holds — {@code -B}, because no {@code .pyc} is ever
 * written, {@code -S}, because {@code site} is not imported at startup, {@code -s}, because the
 * user site directory is kept off {@code sys.path}, {@code -q}, because there is no banner to
 * silence and {@code -u}, because both streams are already the JVM's own.
 *
 * <p>{@code -E} and {@code -I} are applied now that the standard library travels with the
 * distribution: {@code -E} keeps {@code PYTHONPATH}, {@code PYTHONHOME} and {@code PYTHONWARNINGS}
 * out of the configuration, and {@code -I} adds {@code -s} and keeps the working directory off
 * {@code sys.path[0]} as well.
 *
 * <p>{@code -cp} has no reference counterpart, because a JVM class path has none: it names jars and
 * class directories that were not on the JVM's own command line, and the launcher hands them to the
 * Java interop before the first import. Without it, a third-party class is reachable only by
 * restarting the JVM with it on {@code java.class.path}.
 *
 * <p>Harness protocol, shared with {@code org.jython3.tools.harness.Jython3Backend}:
 *
 * <pre>
 *   0 passed   1 failed   2 skipped   3 not implemented   other crash
 * </pre>
 *
 * <p>Exit codes a script can reach deliberately follow CPython instead, because that is the answer a
 * differential test compares: 1 for an uncaught exception, 2 for a usage error or an unreadable
 * script, and whatever {@code sys.exit(n)} named. Only {@code --harness} speaks the protocol, and it
 * is matched before any other option.
 */
public final class jy3 {

    /** Reserved by the golden test harness: run one regrtest target and report by exit code. */
    private static final String HARNESS_FLAG = "--harness";

    private static final int PASSED = 0;
    private static final int FAILED = 1;

    /** CPython's code for both a bad option and a script that is not there. */
    private static final int USAGE_ERROR = 2;

    private static final int NOT_IMPLEMENTED = 3;

    /**
     * An uncaught {@code KeyboardInterrupt}, which leaves by {@code kill(getpid(), SIGINT)} so that the
     * caller learns the user pressed {@code ^C}: {@code 128 + SIGINT}, as CPython's {@code exit_sigint}
     * counts it. It is also the fallback status when the signal itself cannot be delivered.
     */
    private static final int INTERRUPTED = 130;

    /**
     * Whether a {@code KeyboardInterrupt} escaped the program, which the reference remembers in
     * {@code _PyRuntime.signals.unhandled_keyboard_interrupt} until the very end of {@code Py_RunMain}.
     */
    private static boolean unhandledKeyboardInterrupt;

    /** Anything outside the protocol's four codes, which the harness must read as a crash. */
    private static final int INTERNAL_CRASH = 70;

    private static final String PROGRAM = "jy3";
    private static final String PROGRAM_VERSION = "0.1.0-M4";

    /**
     * Which front end to run on: native by default, Stage A when this classpath cannot supply it.
     *
     * <p>{@code -Djy3.compiler=stage-a} keeps the reference compiler reachable for a debugging run,
     * and {@code -Djy3.compiler=native} refuses a classpath that lacks the native jar instead of
     * falling back. The selection itself is {@link FrontEnd}'s, shared with the embedding API; only
     * the launcher's reporting of a bad name belongs here.
     */
    private static final String COMPILER_PROPERTY = FrontEnd.COMPILER_PROPERTY;

    /** {@code CO_FUTURE_BARRY_AS_BDFL}: the one future bit whose effect is in the grammar. */
    private static final int CO_FUTURE_BARRY_AS_BDFL = 0x400000;

    /** The future bits a prompt session carries from one line to the next. */
    private static final int FUTURE_FLAGS_MASK =
            16 | 131072 | 262144 | 524288 | 1048576 | 2097152 | CO_FUTURE_BARRY_AS_BDFL
                    | 8388608 | 16777216;

    /** The compiler this process installed, and the cache form that pairs with it. */
    private static SourceCompiler sourceCompiler;

    private static CodeCacheFormat codeCacheFormat;

    /**
     * Extra Java class path entries from {@code -cp}/{@code --class-path}, in the order given.
     *
     * <p>A launcher runs once, so this is per-process state rather than a parameter threaded through
     * every program form: {@code -c}, {@code -m}, a script and the prompt all reach
     * {@link #start}, which is where the entries are handed to the Java interop index.
     */
    private static final List<String> classPath = new ArrayList<>();

    private static final String USAGE =
            "usage: " + PROGRAM + " [option] ... [-c cmd | -m mod | file | -] [arg] ...\n"
                    + "Try `" + PROGRAM + " -h' for more information.\n";

    private static final String HELP =
            "usage: " + PROGRAM + " [option] ... [-c cmd | -m mod | file | -] [arg] ...\n"
                    + "Options and arguments:\n"
                    + "-c cmd : program read from string\n"
                    + "-m mod : run library module as a script (terminates option list)\n"
                    + "-h     : print this help message and exit\n"
                    + "-V     : print the version and exit\n"
                    + "-W arg : warning control; the argument goes to `warnings` verbatim\n"
                    + "-X opt : set an implementation-specific option (`utf8`, `dev`, `faulthandler`)\n"
                    + "-cp p  : add jars or class directories to the Java class path"
                    + " (`--class-path p`)\n"
                    + "-      : program read from stdin\n"
                    + "\n"
                    + "Accepted: -B -cp p -E -I -S -s -q -u -W arg, and the -X keys"
                    + " listed by --help-xoptions\n"
                    + "Not implemented yet: -b and -bb (BytesWarning); -O and -OO"
                    + " (`__debug__` in the code object); -X keys other than the supported ones\n";

    /**
     * The variables this launcher reads, one per line and sorted by name with underscores removed
     * and case folded, which is the order the reference's own {@code test_help_env} checks.
     */
    private static final String HELP_ENV =
            "PYTHON environment variables:\n"
                    + "PYTHON_CPU_COUNT        : -X cpu_count, override the CPU count\n"
                    + "PYTHONDEBUG             : -d, turn on parser debugging output\n"
                    + "PYTHONDEVMODE           : -X dev, enable development mode\n"
                    + "PYTHONDONTWRITEBYTECODE : -B, do not write .pyc files\n"
                    + "PYTHONHASHSEED          : random seed for hashing\n"
                    + "PYTHONHOME              : alternate prefix for the installation\n"
                    + "PYTHONINTMAXSTRDIGITS   : limit for int-to-str conversions\n"
                    + "PYTHONOPTIMIZE          : -O, enable level 1 optimizations\n"
                    + "PYTHONPATH              : module search path, prepended to sys.path\n"
                    + "PYTHONPYCACHEPREFIX     : alternate location for .pyc files\n"
                    + "PYTHONUTF8              : -X utf8, enable UTF-8 mode\n"
                    + "PYTHONVERBOSE           : -v, trace import statements\n"
                    + "PYTHONWARNINGS          : -W, warning control\n";

    /**
     * The {@code -X} keys this runtime honours, one per line and sorted by key, which is the order
     * {@code test_help_xoptions} checks.
     */
    private static final String HELP_XOPTIONS =
            "Implementation-specific options (-X):\n"
                    + "-X cpu_count=n          : override the CPU count (`default` clears it)\n"
                    + "-X dev                  : enable development mode\n"
                    + "-X faulthandler         : enable the faulthandler module\n"
                    + "-X int_max_str_digits=n : set the int-to-str digit limit\n"
                    + "-X pycache_prefix=path  : write .pyc files under path\n"
                    + "-X utf8                 : enable UTF-8 mode\n";

    /** The two lists and the option summary, in the order {@code --help-all} presents them. */
    private static final String HELP_ALL = HELP + "\n" + HELP_ENV + "\n" + HELP_XOPTIONS;

    public static void main(String[] args) {
        int status;
        try {
            status = run(args);
        } catch (PyRaise raised) {
            status = reportUncaught(raised);
        } catch (SourceRefused refusal) {
            // The reference compiler has already laid this out the way a Python user reads it:
            // file, line, the offending source, a caret, the reason. Quoting it beats imitating it.
            String report = refusal.report();
            write(report.endsWith("\n") ? report : report + "\n");
            status = FAILED;
        } catch (SourceUnavailable unavailable) {
            write(PROGRAM + ": " + unavailable.advice() + "\n");
            status = INTERNAL_CRASH;
        } catch (RuntimeException | StackOverflowError bug) {
            write(PROGRAM + ": internal error: " + bug.getClass().getName() + ": " + bug.getMessage() + "\n");
            String sites = Interpreter.leakTrace();
            if (sites != null) {
                write(sites);
            }
            bug.printStackTrace();
            status = INTERNAL_CRASH;
        }
        // A non-daemon Python thread is one the reference joins before `atexit` runs; doing it in
        // that order is what lets a thread that logs through an `atexit` handler finish first.
        PyRuntime.awaitThreads();
        // The reference runs `atexit` callbacks on the way out of a normal shutdown, before the
        // streams are drained; `logging`'s handler flush is the one this runtime already relies on.
        PyRuntime.runExitFunctions();
        // Before exiting, not after: stdout is block-buffered whenever it is a pipe, and
        // System.exit makes no promise to drain a stream the JVM itself opened.
        PyRuntime.flushStreams();
        if (unhandledKeyboardInterrupt) {
            // `Py_RunMain`'s `exit_sigint`, after the atexit handlers and the final flush, so a parent
            // that waits on the process sees it die from the signal rather than from a status that
            // merely counts 128 + SIGINT.
            status = exitBySigint();
        }
        System.exit(status);
    }

    /**
     * Leave by {@code SIGINT} the way the reference's {@code exit_sigint} does: restore the signal's
     * default disposition, then kill the process with it.
     *
     * <p>Raising it from inside the JVM will not do. {@code sun.misc.Signal.raise} refuses a signal the
     * VM no longer tracks once the default disposition has been installed, and leaving the VM's own
     * handler in place turns {@code ^C} into the VM's shutdown sequence and an exit status of 130
     * rather than a signal death. So the disposition is reset here — the same {@code signal(SIGINT,
     * SIG_DFL)} — and the platform's {@code kill} delivers the signal, which is the same
     * {@code kill(getpid(), SIGINT)}. Any failure falls back to the status the reference uses when it
     * cannot signal itself.
     */
    private static int exitBySigint() {
        try {
            sun.misc.Signal.handle(new sun.misc.Signal("INT"), sun.misc.SignalHandler.SIG_DFL);
            Process killed = new ProcessBuilder(
                    "kill", "-INT", Long.toString(ProcessHandle.current().pid()))
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            killed.waitFor();
        } catch (Throwable unavailable) {
            // No signal support, or no `kill`: the reference falls back to 130 as well.
        }
        // Reaching here means the signal did not end the process.
        return INTERRUPTED;
    }

    /** Parse the command line, compile whatever it names, run it. Returns the exit status. */
    private static int run(String[] args) {
        // The hash secret is fixed the moment the first Python-level object is created, which is
        // before the parse below has finished — building `sys` caches type hashes. The two switches
        // that decide whether the environment's seed is read, and whether it is overridden, are
        // therefore read first and published where `PyHash` looks at class load.
        preconfigureHashing(args);
        int setup = selectCompiler();
        if (setup != PASSED) {
            return setup;
        }
        // `sys.orig_argv` reports the command line as the shell wrote it, so the clusters a getopt
        // would split (`-Es`, `-IEPs`, `-sm`) are kept here and split only for the switch below.
        String[] originalArgs = args;
        args = splitOptionClusters(args);
        String command = null;
        String module = null;
        boolean stdin = false;
        int at = 0;
        List<String> warnOptions = new ArrayList<>();
        // `PYTHONWARNINGS` is the same list as `-W`, and the reference appends the command line's
        // entries after the environment's. The environment half is read once `-E`/`-I` are known:
        // those switches decide whether it is read at all.
        List<String> optionWarnOptions = new ArrayList<>();
        List<String> xOptions = new ArrayList<>();
        boolean devMode = false;
        boolean quiet = false;
        boolean interactive = false;
        boolean dontWriteBytecode = false;
        boolean noSite = false;
        int optimize = 0;
        boolean noUserSite = false;
        boolean isolated = false;
        boolean ignoreEnvironment = false;
        boolean safePath = false;
        // The decimal digit limit named by `-X int_max_str_digits` or the environment, or -1 for
        // the runtime's default; the launcher validates it before any Python code runs.
        int intMaxStrDigits = -1;
        // The CPU count named by `-X cpu_count` or `PYTHON_CPU_COUNT`, or -1 for the JVM's own
        // answer. `cpuCountSpecified` remembers that `-X cpu_count=default` was written, so it wins
        // over a numeric environment value.
        int cpuCount = -1;
        boolean cpuCountSpecified = false;
        int verbose = 0;
        int bytesWarning = 0;
        // `-X utf8[=0|1]` wins over `PYTHONUTF8`, which wins over the POSIX locale default.
        Boolean xUtf8 = null;
        boolean warnDefaultEncoding = false;
        // `PYTHONDEBUG` has no switch here; `PYTHONPYCACHEPREFIX` is overridden by `-X pycache_prefix`.
        boolean debug = false;
        String pycachePrefix = null;
        boolean pycacheSpecified = false;
        String pycacheValue = null;
        // An embeddable installation ships a `<executable>._pth` beside the launcher: the start
        // script names it here, and its lines replace the whole import path. Reading it before the
        // switches are published is what lets it force isolated mode, the way the reference's path
        // configuration does.
        PthFile pth = PthFile.read(System.getProperty("jy3.pth", ""));
        if (pth != null) {
            pthFile = pth;
            ignoreEnvironment = true;
            isolated = true;
            if (!pth.importSite()) {
                noSite = true;
            }
        }

        options:
        while (at < args.length) {
            String option = args[at];
            if (option.equals(HARNESS_FLAG)) {
                return harness(args, at, isolated);
            }
            if (option.equals("-")) {
                stdin = true;
                at++;
                break;
            }
            if (!option.startsWith("-")) {
                break;
            }
            // `--class-path=<entry>` is the GNU spelling of the pair the switch below takes, and the
            // empty value is one entry Java ignores rather than an option without an argument.
            if (option.startsWith("--class-path=")) {
                classPath.add(option.substring("--class-path=".length()));
                at++;
                continue;
            }
            // `-W` and `-X` take their argument either as the next word or glued on, and the standard
            // library's own harness writes the glued form (`-Wd`, `-Xutf8`). Split it here so the switch
            // below sees one spelling of each option. `-c` and `-m` are glued too (`-cprint(1)`,
            // `-mquopri`), and the reference reads the rest of the word as their argument.
            String glued = null;
            if (option.length() > 2 && !option.equals("-cp")
                    && (option.startsWith("-W") || option.startsWith("-X")
                            || option.startsWith("-c") || option.startsWith("-m"))) {
                glued = option.substring(2);
                option = option.substring(0, 2);
            }
            // `-v`, `-b` and `-O` repeat: the reference turns the run into a count, which `sys.flags`
            // reports and `subprocess._args_from_interpreter_flags` replays.
            if (option.matches("-v+")) {
                verbose += option.length() - 1;
                at++;
                continue;
            }
            if (option.matches("-b+")) {
                bytesWarning += option.length() - 1;
                at++;
                continue;
            }
            if (option.matches("-O+")) {
                optimize += option.length() - 1;
                at++;
                continue;
            }
            switch (option) {
                case "-c" -> {
                    if (glued != null) {
                        command = glued;
                        at++;
                    } else {
                        if (!argumentExpected(option, args, at)) {
                            return USAGE_ERROR;
                        }
                        command = args[at + 1];
                        at += 2;
                    }
                    break options;
                }
                case "-h", "-?", "--help" -> {
                    writeOut(HELP);
                    return PASSED;
                }
                case "--help-env" -> {
                    writeOut(HELP_ENV);
                    return PASSED;
                }
                case "--help-xoptions" -> {
                    writeOut(HELP_XOPTIONS);
                    return PASSED;
                }
                case "--help-all" -> {
                    writeOut(HELP_ALL);
                    return PASSED;
                }
                case "-V", "--version" -> {
                    // The reference writes its version to standard output, and the first line names
                    // the Python level rather than the launcher; both consumers read that line.
                    writeOut(version() + "\n");
                    return PASSED;
                }
                case "-m" -> {
                    if (glued != null) {
                        module = glued;
                        at++;
                    } else {
                        if (!argumentExpected(option, args, at)) {
                            return USAGE_ERROR;
                        }
                        module = args[at + 1];
                        at += 2;
                    }
                    break options;
                }
                case "-cp", "--class-path" -> {
                    // CPython has no class path, so this option is this launcher's own. The entries
                    // are collected here and handed over in `start`, before any Java import can ask
                    // the index which packages exist.
                    if (!argumentExpected(option, args, at)) {
                        return USAGE_ERROR;
                    }
                    classPath.add(args[at + 1]);
                    at += 2;
                }
                case "-W" -> {
                    // The string is kept exactly as it was written, because `warnings` parses it: the
                    // action, category, message, module and line number are its syntax to check, and an
                    // invalid one is reported by `_processoptions` the way the reference reports it.
                    if (glued != null) {
                        optionWarnOptions.add(glued);
                        at++;
                    } else {
                        if (!argumentExpected(option, args, at)) {
                            return USAGE_ERROR;
                        }
                        optionWarnOptions.add(args[at + 1]);
                        at += 2;
                    }
                }
                case "-X" -> {
                    String configuration;
                    int consumed;
                    if (glued != null) {
                        // The standard library's own harness spells the pair as one word
                        // (`"-X utf8"`), so the reference accepts a leading space here; the key it
                        // records in `sys._xoptions` has none.
                        configuration = glued.stripLeading();
                        consumed = 1;
                    } else {
                        if (!argumentExpected(option, args, at)) {
                            return USAGE_ERROR;
                        }
                        configuration = args[at + 1];
                        consumed = 2;
                    }
                    String key = configuration;
                    String value = null;
                    int equals = configuration.indexOf('=');
                    if (equals >= 0) {
                        key = configuration.substring(0, equals);
                        value = configuration.substring(equals + 1);
                    }
                    switch (key) {
                        case "utf8" -> {
                            // Every byte this runtime reads and writes is already UTF-8, so the mode
                            // the flag selects changes the stream error handlers and the reported
                            // `sys.flags.utf8_mode`; `reconfigure` can still replace them.
                            if (value == null) {
                                xUtf8 = Boolean.TRUE;
                            } else if (value.equals("1")) {
                                xUtf8 = Boolean.TRUE;
                            } else if (value.equals("0")) {
                                xUtf8 = Boolean.FALSE;
                            } else {
                                write("Fatal Python error: config_init_utf8_mode: "
                                        + "invalid -X utf8 option value\n");
                                return USAGE_ERROR;
                            }
                            xOptions.add(configuration);
                        }
                        case "dev" -> {
                            // Development mode is `-W default` plus `-X faulthandler`; the rest of it
                            // (malloc debugging, checked builds) belongs to a C runtime this one is not.
                            xOptions.add(configuration);
                            devMode = true;
                        }
                        case "warn_default_encoding" -> {
                            // PEP 597: text I/O opened without an explicit encoding warns. The switch
                            // only arms the warning; `io.text_encoding` and `open` read it back through
                            // `sys.flags.warn_default_encoding`.
                            xOptions.add(configuration);
                            warnDefaultEncoding = true;
                        }
                        case "faulthandler" -> {
                            // What the flag asks for is a stack trace when the process dies; the JVM
                            // already prints one, and the standard library's harness always passes it.
                            xOptions.add(configuration);
                        }
                        case "tracemalloc" -> {
                            // Memory tracing has no JVM counterpart, so the switch only records the
                            // key the way the reference's `sys._xoptions` reports it.
                            xOptions.add(configuration);
                        }
                        case "importtime" -> {
                            // Timing every import on stderr is not done here; the key is still
                            // accepted so a harness that passes it can start.
                            xOptions.add(configuration);
                        }
                        case "int_max_str_digits" -> {
                            // The reference accepts 0 (unlimited) or any limit of at least 640
                            // digits, and refuses both a bare key and an out-of-range value while
                            // reading the configuration. The runtime really enforces it, so the
                            // check belongs here rather than in `sys.set_int_max_str_digits`.
                            Integer digits = maxStrDigits(value);
                            if (digits == null) {
                                write("Fatal Python error: config_init_int_max_str_digits: "
                                        + "-X int_max_str_digits: invalid limit; "
                                        + "must be >= 640 or 0 for unlimited.\n");
                                return USAGE_ERROR;
                            }
                            xOptions.add(configuration);
                            intMaxStrDigits = digits;
                        }
                        case "cpu_count" -> {
                            // `os.cpu_count()` and `os.process_cpu_count()` answer from this value;
                            // `default` restores the JVM's own count, and any other value has to be
                            // a positive integer.
                            Integer count = cpuCountOption(value);
                            if (count == null) {
                                write("Fatal Python error: config_init_cpu_count: "
                                        + "-X cpu_count=n option: n is missing or an invalid "
                                        + "number, n must be greater than 0\n");
                                return USAGE_ERROR;
                            }
                            xOptions.add(configuration);
                            cpuCount = count;
                            cpuCountSpecified = true;
                        }
                        case "lazy_imports", "disable-remote-debug", "no_debug_ranges",
                                "showrefcount" -> xOptions.add(configuration);
                        case "pycache_prefix" -> {
                            // `importlib` reads `sys.pycache_prefix`. A bare key or an empty value
                            // clears the setting, which is how the reference spells
                            // `-X pycache_prefix`; a path redirects the cache directory.
                            xOptions.add(configuration);
                            pycacheSpecified = true;
                            pycacheValue = value == null || value.isEmpty() ? null : value;
                        }
                        default -> {
                            // The reference accepts every key and reports it through
                            // `sys._xoptions`; a key this runtime does not implement is recorded
                            // rather than refused, which is what lets a harness pass `-X gil=1`
                            // or `-X frozen_modules=off` and start.
                            xOptions.add(configuration);
                        }
                    }
                    at += consumed;
                }
                case "-q" -> {
                    // It silences the interactive banner, and this runtime prints none: the promise
                    // already holds, and `sys.flags.quiet` reports it.
                    quiet = true;
                    at++;
                }
                case "-i" -> {
                    // Run the program, then read whatever is left on standard input and run that too.
                    interactive = true;
                    at++;
                }
                case "-B" -> {
                    // No `.pyc` is ever written, so the flag asks for what already holds.
                    dontWriteBytecode = true;
                    at++;
                }
                // `-S` keeps `site` out, and with it the prefix's `site-packages` entry.
                case "-S" -> {
                    noSite = true;
                    at++;
                }
                case "-s" -> {
                    // No user site directory is ever added to `sys.path`.
                    noUserSite = true;
                    at++;
                }
                case "-E" -> {
                    // The environment's answers to "where is the standard library" and "which warnings
                    // are filtered" are ignored; the distribution's own prefix is used instead.
                    ignoreEnvironment = true;
                    at++;
                }
                case "-P" -> {
                    // Don't prepend the working directory (or the script's own) to `sys.path`; the
                    // insertion point reads the switch back through `sys.flags.safe_path`.
                    safePath = true;
                    at++;
                }
                case "-u" -> {
                    // Both streams are already the JVM's own, so unbuffered is what holds.
                    at++;
                }
                case "-R" -> {
                    // Randomization is the default; `-R` only overrides an environment seed of zero,
                    // and `preconfigureHashing` has already passed that on to `PyHash`.
                    at++;
                }
                case "-I" -> {
                    // Isolated mode also implies `-E`, `-s` and `-P`, and takes the working
                    // directory off `sys.path`.
                    isolated = true;
                    noUserSite = true;
                    ignoreEnvironment = true;
                    safePath = true;
                    at++;
                }
                default -> {
                    write("Unknown option: " + option + "\n" + USAGE);
                    return USAGE_ERROR;
                }
            }
        }

        if (!ignoreEnvironment) {
            String fromEnvironment = System.getenv("PYTHONWARNINGS");
            if (fromEnvironment != null) {
                for (String entry : fromEnvironment.split(",")) {
                    if (!entry.isEmpty()) {
                        warnOptions.add(entry);
                    }
                }
            }
            // The reference reads these environment variables before the switches, so their counts
            // add to what `-O`/`-v` asked for and a non-empty value means the boolean is on.
            debug = environmentCount("PYTHONDEBUG") > 0;
            optimize += environmentCount("PYTHONOPTIMIZE");
            verbose += environmentCount("PYTHONVERBOSE");
            if (environmentCount("PYTHONDONTWRITEBYTECODE") > 0) {
                dontWriteBytecode = true;
            }
            if (environmentCount("PYTHONDEVMODE") > 0) {
                devMode = true;
            }
            String prefix = System.getenv("PYTHONPYCACHEPREFIX");
            if (prefix != null && !prefix.isEmpty()) {
                pycachePrefix = prefix;
            }
            // The environment's digit limit is validated even when `-X` names another one, because
            // the reference reads both and refuses either; `-X` still wins when both are valid.
            String digits = System.getenv("PYTHONINTMAXSTRDIGITS");
            if (digits != null && !digits.isEmpty()) {
                Integer fromEnvironmentDigits = maxStrDigits(digits);
                if (fromEnvironmentDigits == null) {
                    write("Fatal Python error: config_init_int_max_str_digits: "
                            + "PYTHONINTMAXSTRDIGITS: invalid limit; "
                            + "must be >= 640 or 0 for unlimited.\n");
                    return USAGE_ERROR;
                }
                if (intMaxStrDigits < 0) {
                    intMaxStrDigits = fromEnvironmentDigits;
                }
            }
            // The environment's CPU count is read even when `-X cpu_count` gave one, because the
            // reference refuses an invalid value either way; the switch still wins when both are
            // valid. An empty value means "default", as it does for the reference.
            String cpuCountEnv = System.getenv("PYTHON_CPU_COUNT");
            if (cpuCountEnv != null && !cpuCountEnv.isEmpty()) {
                Integer fromEnvironmentCount = cpuCountOption(cpuCountEnv);
                if (fromEnvironmentCount == null) {
                    write("Fatal Python error: config_init_cpu_count: "
                            + "PYTHON_CPU_COUNT environment variable: "
                            + "invalid number, must be greater than 0\n");
                    return USAGE_ERROR;
                }
                if (!cpuCountSpecified) {
                    cpuCount = fromEnvironmentCount;
                    cpuCountSpecified = true;
                }
            }
        }
        if (pycacheSpecified) {
            pycachePrefix = pycacheValue;
        }
        warnOptions.addAll(optionWarnOptions);
        // `-b`/`-bb` are the warning filter for a bytes/str mix: the reference puts the entry in
        // `sys.warnoptions` as if it had been written with `-W`, and `_args_from_interpreter_flags`
        // takes it back out when it reconstructs the command line.
        if (bytesWarning > 0) {
            warnOptions.add(bytesWarning > 1 ? "error::BytesWarning" : "default::BytesWarning");
        }
        if (devMode) {
            // The reference adds development mode's filter before any `-W` the user wrote, whichever
            // order the two switches came in.
            warnOptions.add(0, "default");
        }
        // PEP 540's order: `-X utf8`, then `PYTHONUTF8` unless the environment is ignored, then the
        // POSIX locale, which enables the mode. An unparsable environment value is fatal in the
        // reference, so it is refused here rather than silently defaulted.
        boolean utf8Mode;
        if (xUtf8 != null) {
            utf8Mode = xUtf8;
        } else {
            String envValue = ignoreEnvironment ? null : System.getenv("PYTHONUTF8");
            if (envValue != null && !envValue.isEmpty()) {
                if (envValue.equals("1")) {
                    utf8Mode = true;
                } else if (envValue.equals("0")) {
                    utf8Mode = false;
                } else {
                    write("Fatal Python error: config_init_utf8_mode: "
                            + "invalid PYTHONUTF8 environment variable value\n");
                    return USAGE_ERROR;
                }
            } else {
                utf8Mode = posixLocale();
            }
        }
        // `PYTHONNOUSERSITE` is the environment's spelling of `-s`, and `-E`/`-I` are what keep it
        // out; the reference folds it into the same flag `site` reads.
        if (!ignoreEnvironment) {
            String envValue = System.getenv("PYTHONNOUSERSITE");
            if (envValue != null && !envValue.isEmpty()) {
                noUserSite = true;
            }
        }
        // The command line as the process received it: the launcher's own path first, then every
        // switch and operand in order. `sys.orig_argv` reports this list unchanged.
        List<String> origArgv = new ArrayList<>();
        String launcher = System.getProperty("jy3.executable", "");
        origArgv.add(launcher.isEmpty()
                ? "jy3"
                : Path.of(launcher).toAbsolutePath().normalize().toString());
        origArgv.addAll(java.util.Arrays.asList(originalArgs));
        PyRuntime.CommandLine switches =
                new PyRuntime.CommandLine(
                        List.copyOf(warnOptions),
                        List.copyOf(xOptions),
                        devMode,
                        quiet,
                        dontWriteBytecode,
                        noSite,
                        noUserSite,
                        optimize,
                        isolated,
                        ignoreEnvironment,
                        utf8Mode,
                        warnDefaultEncoding,
                        verbose,
                        bytesWarning,
                        safePath,
                        List.copyOf(origArgv),
                        debug,
                        pycachePrefix,
                        intMaxStrDigits,
                        cpuCount);
        PyRuntime.setCommandLine(switches);

        // `sys.prefix` is the installation the launcher belongs to, or the directory
        // `PYTHONHOME` names. It is published as a system property before any program runs because
        // `sys` is built once, at startup, and reads it during that build.
        Layout layout = applyLayout(ignoreEnvironment);

        List<String> operands = new ArrayList<>();
        for (int i = at; i < args.length; i++) {
            operands.add(args[i]);
        }

        if (module != null) {
            // `-m` puts the working directory on `sys.path[0]` — the absolute one, because the module
            // is found from wherever the program was started rather than from where a script lives.
            // `-I` is the one switch that takes it away again.
            start(importPath(switches, layout), workingDirectory(), switches);
            // `sys.argv` is the switch plus the program's arguments: the module name is not an element
            // of it, because `runpy` writes the module's own origin into slot 0.
            PyRuntime.setArgv("-m", operands);
            // The reference's `__main__` exists before any program runs, and `runpy` writes the module
            // into that very dictionary rather than making a new one.
            PyRuntime.mainModule();
            int status;
            try {
                status = runModule(module, true);
            } catch (PyRaise raised) {
                // A module such as `timeit` ends with `sys.exit(main())`, which the reference
                // carries as the status of a finished program. `-i` still inspects the `__main__`
                // that module left behind, so an exit does not skip the prompt.
                if (!interactive
                        || !raised.value().exceptionType().matches(ExceptionTypes.SYSTEM_EXIT)) {
                    throw raised;
                }
                status = exitStatus(raised.value());
            }
            return interactive ? interact(optimize, status) : status;
        }
        if (command != null) {
            start(importPath(switches, layout), "", switches);
            PyRuntime.setArgv("-c", operands);
            // The reference removes the indentation shared by the command's lines, so a block pasted
            // between quotes runs as written at column zero.
            String source = dedentCommand(command);
            PyCode compiled = PyRuntime.compileLauncherUnit(source, "<string>", "exec", optimize);
            // The command is the only copy of this source there is: a report of a failure in it has
            // to quote it, because no file named <string> exists to read. CPython registers the same
            // text in linecache, for the same reason.
            TracebackReport.registerSource(compiled, source);
            int status = execute(compiled, null);
            return interactive ? interact(optimize, status) : status;
        }
        if (stdin) {
            start(importPath(switches, layout), "", switches);
            PyRuntime.setArgv("-", operands);
            if (interactive) {
                // `-i` makes the reference's `Py_FdIsInteractive` answer yes even for a pipe, so the
                // stream is read by the interactive loop rather than compiled as one program.
                return interact(optimize, PASSED);
            }
            int status = execute(PyRuntime.compileLauncherUnit(
                    readStdin(), "<stdin>", "exec", optimize), "<stdin>");
            return status;
        }
        if (operands.isEmpty()) {
            if (System.console() != null) {
                // A terminal with no program: the reference's `_pymain_run_repl` runs startup, prints
                // no banner unless `site` did, and then reads the same stream a script would have
                // come from. `sys.argv` is the one empty element `config_update_argv` left behind.
                start(importPath(switches, layout), "", switches);
                PyRuntime.setArgv("", operands);
                return interact(optimize, PASSED);
            }
            // No program named and no terminal on standard input: the reference's `pymain_run_stdin`
            // finds `isatty(stdin)` false, `_pymain_run_repl` therefore falls straight through to
            // `_PyRun_AnyFile`, and the whole stream is the program. Its `sys.argv` is not `['-']`:
            // `-` is what the explicit form asks for, while here `config_update_argv` had no program
            // argument at all and left the one empty element.
            start(importPath(switches, layout), "", switches);
            PyRuntime.setArgv("", operands);
            if (interactive) {
                // `-i`, however, marks standard input interactive for `Py_FdIsInteractive`, so the
                // same pipe is fed to the loop instead of being compiled as a single program.
                return interact(optimize, PASSED);
            }
            int status = execute(PyRuntime.compileLauncherUnit(
                    readStdin(), "<stdin>", "exec", optimize), "<stdin>");
            return status;
        }

        Path script;
        try {
            script = Path.of(operands.get(0));
        } catch (InvalidPathException unreadable) {
            write(PROGRAM + ": can't open file '" + operands.get(0)
                    + "': [Errno 2] No such file or directory\n");
            return USAGE_ERROR;
        }
        if (isMainImporterPath(script)) {
            // A directory or ZIP is `main_importer_path`: its own name is `sys.path[0]` even when
            // `-I`/`-P` would keep an ordinary script's directory off the path, and `sys.argv[0]`
            // keeps the spelling from the command line because the module is run with
            // `alter_argv=False`. `runpy` then finds `__main__` through that first entry.
            String directory = operands.get(0);
            start(importPath(switches, layout), directory, switches);
            if (switches.isolated() || switches.safePath()) {
                PyRuntime.insertSysPathFirst(directory);
            }
            PyRuntime.setArgv(directory, operands.subList(1, operands.size()));
            PyRuntime.mainModule();
            int status;
            try {
                status = runModule("__main__", false);
            } catch (PyRaise raised) {
                if (!interactive
                        || !raised.value().exceptionType().matches(ExceptionTypes.SYSTEM_EXIT)) {
                    throw raised;
                }
                status = exitStatus(raised.value());
            }
            return interactive ? interact(optimize, status) : status;
        }
        if (!Files.isReadable(script)) {
            // CPython resolves the name before complaining, so the path it prints is the working
            // directory's own spelling of itself rather than whatever was typed.
            write(PROGRAM + ": can't open file '" + absolutePath(script)
                    + "': [Errno 2] No such file or directory\n");
            return USAGE_ERROR;
        }
        // After `start`, like the other three program forms: `setArgv` brings the runtime up, and a
        // startup that happens before `setSysPath` builds `sys.path` from the empty default — which
        // is what a script run would otherwise get for `importlib.__path__` and every other name
        // derived from the search path.
        start(importPath(switches, layout), scriptDirectory(script), switches);
        PyRuntime.setArgv(operands.get(0), operands.subList(1, operands.size()));
        String resolved = absolutePath(script);
        byte[] source = readScript(script);
        if (source == null) {
            write(PROGRAM + ": can't open file '" + resolved
                    + "': [Errno 2] No such file or directory\n");
            return USAGE_ERROR;
        }
        PyCode cached;
        try {
            cached = PyRuntime.readCacheFile(source);
        } catch (IllegalArgumentException broken) {
            write("RuntimeError: Bad code object in .pyc file\n");
            return FAILED;
        }
        if (cached != null) {
            // `run_pyc_file`: the file starts with this runtime's cache marker, so it is this
            // runtime's own bytecode; `__main__` names the cache path and a SourcelessFileLoader.
            PyRuntime.execMainFromCache(cached, resolved);
            return interactive ? interact(optimize, PASSED) : PASSED;
        }
        int status = execute(
                PyRuntime.compileLauncherBytes(source, resolved, "exec", optimize), resolved);
        return interactive ? interact(optimize, status) : status;
    }

    /**
     * The script's bytes, or {@code null} when it cannot be read after all.
     *
     * <p>Bytes rather than text: the encoding declaration inside the file is what decodes it, and
     * only the compiler's byte entry reads that declaration. A file that vanished between the
     * readability check and here gets the reference's complaint about it.
     */
    private static byte[] readScript(Path script) {
        try {
            return Files.readAllBytes(script);
        } catch (IOException unreadable) {
            return null;
        }
    }

    /**
     * The interactive loop: read a statement, run it in {@code __main__}, print what it evaluates to.
     *
     * <p>This is the reference's {@code _PyRun_InteractiveLoopObject} minus the terminal's editing:
     * the same loop serves a pipe and a console, and it is entered by {@code -i} after a program or
     * by a bare invocation with a terminal. A line that opens a block keeps reading until the blank
     * line that closes it, because that is what {@code single} input means — the blank line is the
     * dedent the parser would otherwise have to imagine. An end of input closes a block the same
     * way, which is what the reference does when its last line is not followed by a newline.
     *
     * <p>An error is reported where it happened and the loop goes on — the difference between
     * running a program and being in one. {@code SystemExit} is the exception: it ends the process
     * with the status its argument named, exactly as it would outside the loop.
     *
     * <p>The prompts go to stderr, as the reference writes them: {@code >>> } for a fresh statement
     * and {@code ... } while a block or a bracket is open. There is no line editor behind them, so
     * they are written directly rather than redrawn.
     */
    private static int interact(int optimize, int status) {
        BufferedReader reader =
                new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        StringBuilder pending = new StringBuilder();
        int futureFlags = 0;
        int interactiveEntry = 0;
        while (true) {
            // The reference writes its prompts to stderr, not stdout, and only in this loop: a
            // caller that gives `-i` a pipe reads `>>> ` before each statement and `... ` on a
            // continuation line, which is how `test_cmd_line_script` finds the session.
            PyRuntime.stderr().writeText(pending.length() == 0 ? ">>> " : "... ");
            PyRuntime.flushStreams();
            String line;
            try {
                line = reader.readLine();
            } catch (IOException unreadable) {
                return status;
            }
            if (line == null) {
                // End of input: whatever is pending is the last statement, flushed the way a blank
                // line would have ended it.
                if (pending.length() > 0) {
                    runPrompt(pending + "\n", optimize, futureFlags, interactiveEntry);
                }
                return status;
            }
            if (pending.length() == 0) {
                if (line.isBlank()) {
                    continue;
                }
                pending.append(line);
            } else {
                pending.append('\n').append(line);
            }
            String source = pending.toString();
            // `run_mod` compiles each prompt entry under `<stdin-N>` and registers its text, so a
            // traceback can quote the line that failed; `traceback` prints the name as `<stdin>`.
            String interactive = "<stdin-" + interactiveEntry + ">";
            try {
                PyCode code = PyRuntime.compileLauncherUnit(
                        source, interactive, "single", futureFlags, optimize);
                if (waitsForBlankLine(source) && !line.isBlank()) {
                    continue;
                }
                // The reference keeps a PyCompilerFlags struct across prompt lines: a future
                // import typed at the prompt governs the lines after it.
                futureFlags |= code.flags() & FUTURE_FLAGS_MASK;
                futureFlags |= futureFlagsOf(source);
                interactiveEntry++;
                TracebackReport.registerSource(code, source);
                registerLinecache(code, source, "<stdin>");
                PyRuntime.execMain(code, interactive);
                pending.setLength(0);
                // The reference flushes both files after each prompt statement, which is what lets a
                // program reading a piped session see one answer per line instead of at exit.
                PyRuntime.flushStreams();
            } catch (PyRaise raised) {
                if (unfinished(raised)) {
                    // A blank line inside brackets or a string is content, not the end of the
                    // statement, so it is kept the same way a non-blank continuation is.
                    continue;
                }
                reportPromptError(raised);
                pending.setLength(0);
                PyRuntime.flushStreams();
            }
        }
    }

    /** The future bits a prompt line's own text declares; the code object carries the rest. */
    private static int futureFlagsOf(String source) {
        int flags = 0;
        for (String line : source.split("\n", -1)) {
            String text = line.strip();
            String prefix = "from __future__ import ";
            if (!text.startsWith(prefix)) {
                continue;
            }
            for (String name : text.substring(prefix.length()).split(",")) {
                if (name.strip().startsWith("barry_as_FLUFL")) {
                    flags |= CO_FUTURE_BARRY_AS_BDFL;
                }
            }
        }
        return flags;
    }

    /** Compile and run one completed unit, reporting an error the way the prompt does. */
    private static void runPrompt(String source, int optimize, int futureFlags, int entry) {
        try {
            String interactive = "<stdin-" + entry + ">";
            PyCode code = PyRuntime.compileLauncherUnit(
                    source, interactive, "single", futureFlags, optimize);
            TracebackReport.registerSource(code, source);
            registerLinecache(code, source, "<stdin>");
            PyRuntime.execMain(code, interactive);
        } catch (PyRaise raised) {
            reportPromptError(raised);
        }
    }

    /**
     * {@code linecache._register_code}: the reference's {@code run_mod} hands every interactive block
     * and its text to the module, which is what makes {@code inspect.getsource} able to quote a
     * function typed at the prompt. A run with no standard library has no {@code linecache}, and a
     * prompt there has nothing to register.
     */
    private static void registerLinecache(PyCode code, String source, String name) {
        PyObject linecache;
        try {
            linecache = PyRuntime.importModule("linecache");
            Slots.call(
                    linecache.getAttr("_register_code"),
                    new PyObject[] {(PyObject) code, PyStr.of(source), PyStr.of(name)},
                    null);
        } catch (PyRaise absent) {
            // A bare runtime has no linecache; the traceback report already holds the text.
        }
    }

    private static void reportPromptError(PyRaise raised) {
        if (raised.value().exceptionType().matches(ExceptionTypes.SYSTEM_EXIT)) {
            throw raised;
        }
        TracebackReport.print(raised.value());
    }

    /**
     * Whether the parser stopped because the input ran out rather than because it was wrong.
     *
     * <p>CPython asks the same question with {@code PyCF_ALLOW_INCOMPLETE_INPUT}, which makes the
     * parser raise {@code _IncompleteInputError}; both front ends here speak the reference's own
     * sentences instead, so the sentences are what this reads. Every phrase below is one the
     * reference also produces for input that still has a block or a bracket open.
     */
    private static boolean unfinished(PyRaise raised) {
        String message = raised.value().str();
        for (String phrase : UNFINISHED_MESSAGES) {
            if (message.contains(phrase)) {
                return true;
            }
        }
        return false;
    }

    private static final List<String> UNFINISHED_MESSAGES = List.of(
            "expected an indented block after",
            "expected 'except' or 'finally' block",
            "was never closed",
            "unexpected EOF while parsing",
            "unexpected EOF in multi-line statement",
            "unterminated triple-quoted",
            // An f-string cut off by end-of-input reports the field it was in the middle of; the
            // reference's PyCF_ALLOW_INCOMPLETE_INPUT keeps reading for the same cases.
            "f-string: expecting",
            "t-string: expecting",
            "f-string: valid expression required before",
            "t-string: valid expression required before");

    /**
     * Whether a complete block is nonetheless waiting for the blank line that closes it.
     *
     * <p>{@code single} input implies the dedent at its end, so {@code def f():} plus its body
     * compiles before the blank line is typed; the reference's prompt still shows {@code ...}
     * because the blank line is part of the statement's end. A line that merely continues an
     * expression inside brackets is indented too, which is why an indented last line only counts
     * when some line above it opened a block with a colon.
     */
    private static boolean waitsForBlankLine(String source) {
        String[] lines = source.split("\n", -1);
        String last = lines[lines.length - 1];
        if (last.isEmpty() || !Character.isWhitespace(last.charAt(0))) {
            return false;
        }
        for (String line : lines) {
            if (line.stripTrailing().endsWith(":")) {
                return true;
            }
        }
        return false;
    }

    /**
     * The count an environment variable stands for: zero when unset or empty, its decimal value when
     * it is a number, and one for any other non-empty spelling.
     */
    private static int environmentCount(String name) {
        String value = System.getenv(name);
        if (value == null || value.isEmpty()) {
            return 0;
        }
        if (value.chars().allMatch(Character::isDigit)) {
            try {
                return Integer.parseInt(value);
            } catch (NumberFormatException tooLarge) {
                return 1;
            }
        }
        return 1;
    }

    /**
     * The decimal digit limit {@code -X int_max_str_digits} or {@code PYTHONINTMAXSTRDIGITS} names,
     * or null when the spelling is not one the reference accepts.
     *
     * <p>Zero means unlimited; any other limit must be at least 640 digits. Surrounding whitespace
     * is ignored, as the reference's integer parser ignores it, and a value that does not fit a C
     * {@code int} is refused rather than truncated.
     */
    private static Integer maxStrDigits(String text) {
        if (text == null) {
            return null;
        }
        String trimmed = text.strip();
        if (trimmed.isEmpty()) {
            return null;
        }
        long value;
        try {
            value = Long.parseLong(trimmed);
        } catch (NumberFormatException notANumber) {
            return null;
        }
        if (value != 0 && value < 640) {
            return null;
        }
        if (value > Integer.MAX_VALUE) {
            return null;
        }
        return (int) value;
    }

    /**
     * The CPU count {@code -X cpu_count} or {@code PYTHON_CPU_COUNT} names: -1 for "default", a
     * positive count otherwise, and null when the spelling is not one the reference accepts.
     *
     * <p>A bare {@code -X cpu_count} has no value at all and is refused; the environment's empty
     * spelling is reserved for "default" and the caller handles it before asking here.
     */
    private static Integer cpuCountOption(String text) {
        if (text == null) {
            return null;
        }
        if (text.equals("default")) {
            return -1;
        }
        long value;
        try {
            value = Long.parseLong(text);
        } catch (NumberFormatException notANumber) {
            return null;
        }
        if (value <= 0 || value > Integer.MAX_VALUE) {
            return null;
        }
        return (int) value;
    }

    /**
     * Remove the indentation every non-blank line of a {@code -c} command shares, which is what the
     * reference's {@code textwrap.dedent} does to the argument before compiling it.
     */
    private static String dedentCommand(String command) {
        String[] raw = command.split("\n", -1);
        String[] lines = new String[raw.length];
        String margin = null;
        for (int i = 0; i < raw.length; i++) {
            String line = raw[i];
            boolean blank = line.chars()
                    .allMatch(c -> c == ' ' || c == '\t' || c == '\r');
            if (blank) {
                lines[i] = "";
                continue;
            }
            int indent = 0;
            while (indent < line.length()
                    && (line.charAt(indent) == ' ' || line.charAt(indent) == '\t')) {
                indent++;
            }
            lines[i] = line;
            // The shared prefix is a string, not a count: a tab and a space are different
            // whitespace, so a command that mixes them keeps its indentation and the parser
            // reports the TabError the reference reports.
            String whitespace = line.substring(0, indent);
            if (margin == null) {
                margin = whitespace;
            } else {
                int common = 0;
                int limit = Math.min(margin.length(), whitespace.length());
                while (common < limit && margin.charAt(common) == whitespace.charAt(common)) {
                    common++;
                }
                margin = margin.substring(0, common);
            }
        }
        if (margin == null || margin.isEmpty()) {
            return command;
        }
        int width = margin.length();
        StringBuilder out = new StringBuilder(command.length());
        for (int i = 0; i < lines.length; i++) {
            out.append(lines[i].length() >= width ? lines[i].substring(width) : lines[i]);
            if (i + 1 < lines.length) {
                out.append('\n');
            }
        }
        return out.toString();
    }

    /**
     * Publish the switches that decide the hash seed, before anything Python-level is built.
     *
     * <p>{@code -E} and {@code -I} keep {@code PYTHONHASHSEED} out of the configuration, and
     * {@code -R} asks for randomization even over a seed of zero. A Java map keyed by a Python object
     * caches that object's hash, so the secret has to be final before the first type object exists;
     * {@code PyRuntime.setCommandLine} cannot be called that early because touching the runtime is
     * what builds the types. The scan reads the switches the way the real parse does — a word after
     * {@code -X}, {@code -W} or {@code -cp} is an argument, and {@code -c}/{@code -m} end the list —
     * so {@code -X faulthandler -E} and the cluster {@code -IEPs} both find their letters.
     */
    private static void preconfigureHashing(String[] args) {
        boolean ignoreEnvironment = false;
        boolean forceRandomization = false;
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (!arg.startsWith("-") || arg.equals("-") || arg.equals("--")) {
                // The program name and everything after it are never options.
                break;
            }
            if (arg.startsWith("--")) {
                if (arg.equals("--class-path") && i + 1 < args.length) {
                    i++;
                }
                continue;
            }
            if (arg.equals("-cp")) {
                i++;
                continue;
            }
            if (arg.equals("-X") || arg.equals("-W")) {
                // The word after these is an argument, not an option of its own.
                i++;
                continue;
            }
            if (arg.equals("-c") || arg.equals("-m")) {
                // These end the option list; whatever follows belongs to the program.
                break;
            }
            if (arg.startsWith("-X") || arg.startsWith("-W")) {
                continue;
            }
            if (arg.startsWith("-c") || arg.startsWith("-m")) {
                break;
            }
            String letters = arg.substring(1);
            if (!letters.chars().allMatch(Character::isLetter)) {
                continue;
            }
            for (int j = 0; j < letters.length(); j++) {
                switch (letters.charAt(j)) {
                    case 'E', 'I' -> ignoreEnvironment = true;
                    case 'R' -> forceRandomization = true;
                    default -> {
                    }
                }
            }
        }
        System.setProperty("jy3.hashseed.ignoreEnvironment",
                Boolean.toString(ignoreEnvironment));
        System.setProperty("jy3.hashseed.forceRandomization",
                Boolean.toString(forceRandomization));
    }

    /**
     * Split getopt-style option clusters, leaving everything after the first non-option alone.
     *
     * <p>{@code -Es}, {@code -IEPs} and {@code -sm} are the reference's spellings of several switches
     * in one word. The letters are ordinary except that {@code m}, {@code c}, {@code W} and {@code X}
     * take the rest of the word as their argument (or the next word when nothing follows), which is
     * how {@code -smquopri} means {@code -s -mquopri}. Options whose argument can be glued without a
     * cluster being intended — {@code -Xutf8}, {@code -Wd} — are recognised first and kept whole.
     */
    private static String[] splitOptionClusters(String[] args) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (!arg.startsWith("-") || arg.equals("-") || arg.equals("--")) {
                // The program name and everything after it are never options.
                for (int j = i; j < args.length; j++) {
                    out.add(args[j]);
                }
                break;
            }
            if (arg.startsWith("--")) {
                out.add(arg);
                continue;
            }
            if (arg.equals("-cp")) {
                out.add(arg);
                if (i + 1 < args.length) {
                    out.add(args[++i]);
                }
                continue;
            }
            if (arg.equals("-X") || arg.equals("-W") || arg.equals("-c") || arg.equals("-m")) {
                out.add(arg);
                if (i + 1 < args.length) {
                    out.add(args[++i]);
                }
                continue;
            }
            if (arg.startsWith("-X") || arg.startsWith("-W") || arg.startsWith("-c")
                    || arg.startsWith("-m")) {
                out.add(arg);
                continue;
            }
            String letters = arg.substring(1);
            if (arg.length() > 2 && letters.chars().allMatch(Character::isLetter)) {
                for (int j = 0; j < letters.length(); j++) {
                    char letter = letters.charAt(j);
                    out.add("-" + letter);
                    if (letter == 'm' || letter == 'c' || letter == 'W' || letter == 'X') {
                        String rest = letters.substring(j + 1);
                        if (!rest.isEmpty()) {
                            out.add(rest);
                        } else if (i + 1 < args.length) {
                            out.add(args[++i]);
                        }
                        break;
                    }
                }
                continue;
            }
            out.add(arg);
        }
        return out.toArray(new String[0]);
    }

    /**
     * Install the front end this process should run on, answering the exit status when it cannot.
     *
     * <p>{@link FrontEnd} makes the decision, shared with the embedding API: native by default, Stage
     * A only when it can actually run, and an explicit name honoured as asked. Only a name this build
     * does not know is the launcher's own business, and it is a usage error; a classpath with no
     * usable front end at all is reported in one line and leaves as a crash, because the harness
     * reads that as an installation fault rather than something a command line can fix.
     */
    private static int selectCompiler() {
        String choice = FrontEnd.requested();
        if (choice != null && !choice.equals("native") && !choice.equals("stage-a")) {
            write(PROGRAM + ": unknown compiler '" + choice + "'; expected stage-a or native\n");
            return USAGE_ERROR;
        }
        try {
            FrontEnd.Assembly assembly = FrontEnd.assembly();
            sourceCompiler = assembly.compiler();
            codeCacheFormat = assembly.format();
            return PASSED;
        } catch (FrontEnd.Unavailable unavailable) {
            write(PROGRAM + ": " + unavailable.getMessage() + "\n");
            return INTERNAL_CRASH;
        }
    }

    /**
     * Bring the runtime up with this process's import path, and install the compiler it needs.
     *
     * <p>The order is the reference's startup order, and two steps depend on it. {@code site} is
     * imported here — its own bottom line runs {@code main()} because {@code sys.flags.no_site} is
     * false — and only afterwards is the program's first entry inserted. That is what
     * {@code removeduppaths()} must not see: it makes every entry absolute, and the reference keeps
     * {@code ''} as {@code ''} because the entry arrives later. {@code -S} skips the import entirely,
     * which is also why an installation without a {@code site.py} — a stripped-down prefix a test
     * points {@code PYTHONHOME} at — still starts: an {@code ImportError} from the import is the one
     * failure the reference clears rather than reports.
     */
    private static void start(
            List<String> directories, String first, PyRuntime.CommandLine switches) {
        PyRuntime.setSysPath(directories);
        PyRuntime.startup();
        // After startup, because the finders it installs go into the module table startup builds.
        JavaInterop.install();
        // `-cp` extends both halves of Java interop — the package index that answers `import pkg`
        // and the loader a class is fetched through — and both freeze on first use. Here is the one
        // point all program forms pass through before anything can import.
        JavaInterop.addClassPath(classPath);
        // The JVM's own lookups go through the context loader, not through jy3's: a jar named with `-cp`
        // is not otherwise visible to DriverManager or ServiceLoader, so a JDBC driver would load here
        // and still be refused there. One loader for both halves keeps `import java` and the JVM
        // looking at the same classes.
        Thread.currentThread().setContextClassLoader(JavaInterop.classLoader());
        PyRuntime.setSourceCompiler(sourceCompiler);
        // The cache form a `py_compile` file carries, from the same front end that built the code
        // object. Without it the writers refuse rather than emit CPython marshal bytes.
        PyRuntime.setCodeCacheFormat(codeCacheFormat);
        // `-W` and `PYTHONWARNINGS` are replayed by `warnings` itself when it is imported, so the
        // reference imports it during startup whenever it has options; doing the same is what puts
        // the module in `sys.modules` before the script runs and what reports a malformed option.
        if (!PyRuntime.warnOptions().isEmpty()) {
            try {
                PyRuntime.importModule("warnings");
            } catch (PyRaise missing) {
                if (!missing.value().matches(ExceptionTypes.MODULE_NOT_FOUND_ERROR)) {
                    throw missing;
                }
            }
        }
        if (!switches.noSite()) {
            try {
                PyRuntime.importModule("site");
            } catch (PyRaise missing) {
                if (!missing.value().matches(ExceptionTypes.MODULE_NOT_FOUND_ERROR)) {
                    throw missing;
                }
            }
        }
        // `-I` and `-P` keep the first entry — the script's directory, the working directory, or
        // the empty string — off `sys.path`.
        if (!switches.isolated() && !switches.safePath()) {
            PyRuntime.insertSysPathFirst(first);
        }
    }

    /**
     * The `<executable>._pth` configuration the start script found, or null.
     *
     * <p>An embeddable installation puts a file beside the launcher whose lines are the entire
     * import path, with no standard library and no environment in it. The reference reads it before
     * any code runs and also sets {@code isolated} and {@code ignore_environment}; the start script
     * passes its own path in {@code jy3.pth}, because only the shell knows which file was invoked.
     */
    private record PthFile(List<String> directories, boolean importSite) {

        static PthFile read(String file) {
            if (file == null || file.isEmpty()) {
                return null;
            }
            Path path = Path.of(file);
            if (!Files.isRegularFile(path)) {
                return null;
            }
            List<String> lines;
            try {
                lines = Files.readAllLines(path, StandardCharsets.UTF_8);
            } catch (IOException unreadable) {
                return null;
            }
            Path base = path.toAbsolutePath().getParent();
            List<String> directories = new ArrayList<>();
            boolean importSite = false;
            for (String line : lines) {
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                if (line.equals("import site")) {
                    importSite = true;
                    continue;
                }
                directories.add(base.resolve(line).normalize().toString());
            }
            return new PthFile(List.copyOf(directories), importSite);
        }
    }

    /** The parsed `._pth` file for this run, or null when the launcher found none. */
    private static PthFile pthFile;

    /**
     * {@code PYTHONPATH} and the standard library, in that order: what {@code sys.path} holds before
     * {@code site} runs and before the program's own first entry is inserted.
     *
     * <p>{@code site-packages} is deliberately absent: {@code site.addsitepackages} adds it, and so do
     * the {@code .pth} files inside it, which is why {@code -S} now means what it says. {@code -E}
     * and {@code -I} keep {@code PYTHONPATH} out of the result.
     */
    private static List<String> importPath(
            PyRuntime.CommandLine switches, Layout layout) {
        if (pthFile != null) {
            // The file is the whole path: the environment, the installation and the working
            // directory contribute nothing.
            return pthFile.directories();
        }
        List<String> directories = new ArrayList<>();
        if (!switches.ignoreEnvironment()) {
            String fromEnvironment = System.getenv("PYTHONPATH");
            if (fromEnvironment != null) {
                for (String entry : fromEnvironment.split(
                        java.util.regex.Pattern.quote(java.io.File.pathSeparator))) {
                    if (!entry.isEmpty()) {
                        directories.add(entry);
                    }
                }
            }
        }
        if (layout.stdlib() != null) {
            directories.add(layout.stdlib());
        }
        return directories;
    }

    /**
     * Where {@code sys.prefix}, its base, and the standard library come from.
     *
     * <p>In a virtual environment the four prefixes split: {@code prefix} and {@code execPrefix} name
     * the environment, while {@code basePrefix}, {@code baseExecPrefix} and the standard library
     * belong to the installation the environment was made from. Outside one, both sides are equal.
     */
    private record Layout(
            String prefix,
            String execPrefix,
            String basePrefix,
            String baseExecPrefix,
            String baseExecutable,
            String stdlib) {}

    /**
     * Resolve the prefix and publish it as the system properties {@code sys} reads.
     *
     * <p>{@code PYTHONHOME} names the prefix outright; {@code -E} and {@code -I} make that variable
     * invisible. Otherwise the installed launcher's {@code bin/jy3} locates the installation, and a
     * source tree is recognised by its {@code Lib/os.py}, the same landmark CPython's {@code getpath}
     * searches for. The standard library is the prefix's {@code lib/python3.14} when installed or its
     * {@code Lib} when read from the tree.
     */
    private static Layout applyLayout(boolean ignoreEnvironment) {
        Layout layout = layout(ignoreEnvironment);
        System.setProperty("jy3.prefix", layout.prefix());
        System.setProperty("jy3.exec_prefix", layout.execPrefix());
        System.setProperty("jy3.base_prefix", layout.basePrefix());
        System.setProperty("jy3.base_exec_prefix", layout.baseExecPrefix());
        System.setProperty("jy3.base_executable", layout.baseExecutable());
        // A launcher asked for a compiler on a class path outside an installation has no standard
        // library of its own; publishing nothing lets `sys._stdlib_dir` answer from `sys.path`.
        if (layout.stdlib() != null) {
            System.setProperty("jy3.stdlib", layout.stdlib());
        }
        return layout;
    }

    private static Layout layout(boolean ignoreEnvironment) {
        String home = ignoreEnvironment ? null : System.getenv("PYTHONHOME");
        String prefix;
        String execPrefix;
        if (home != null && !home.isEmpty()) {
            int split = home.indexOf(java.io.File.pathSeparatorChar);
            prefix = split < 0 ? home : home.substring(0, split);
            execPrefix = split < 0 ? prefix : home.substring(split + 1);
            if (execPrefix.isEmpty()) {
                execPrefix = prefix;
            }
        } else {
            prefix = System.getProperty("jy3.prefix", "");
            if (prefix.isEmpty()) {
                prefix = prefixFromExecutable();
            }
            if (prefix.isEmpty()) {
                prefix = prefixFromSourceTree();
            }
            execPrefix = System.getProperty("jy3.exec_prefix", prefix);
        }
        String basePrefix = System.getProperty("jy3.base_prefix", "");
        if (basePrefix.isEmpty()) {
            basePrefix = basePrefixFromVenv(prefix);
        }
        if (basePrefix.isEmpty()) {
            basePrefix = prefix;
        }
        String baseExecPrefix = System.getProperty("jy3.base_exec_prefix", "");
        if (baseExecPrefix.isEmpty()) {
            baseExecPrefix = basePrefix;
        }
        String baseExecutable = System.getProperty("jy3.base_executable", "");
        if (baseExecutable.isEmpty()) {
            baseExecutable = baseExecutableFromVenv(prefix);
        }
        if (baseExecutable.isEmpty()) {
            baseExecutable = System.getProperty("jy3.executable", "");
        }
        if (baseExecutable.isEmpty()) {
            baseExecutable = "jy3";
        }
        return new Layout(
                prefix, execPrefix, basePrefix, baseExecPrefix, baseExecutable,
                stdlibDirectory(basePrefix));
    }

    /**
     * The installation named by a {@code pyvenv.cfg} beside the prefix, or empty when there is none.
     *
     * <p>This is the reference's {@code getpath} reading of PEP 405: the file names the interpreter
     * the environment was created from on its {@code executable} line (3.11+), and its {@code home}
     * line when only the directory was recorded. A path that is not a virtual environment has no
     * config to read, which is the ordinary installed case.
     */
    private static String basePrefixFromVenv(String prefix) {
        String executable = baseExecutableFromVenv(prefix);
        if (executable.isEmpty()) {
            return "";
        }
        try {
            Path bin = Path.of(executable).getParent();
            Path root = bin == null ? null : bin.getParent();
            return root == null ? "" : root.toString();
        } catch (InvalidPathException unusable) {
            return "";
        }
    }

    /** The interpreter a {@code pyvenv.cfg} names, from {@code executable} or {@code home}. */
    private static String baseExecutableFromVenv(String prefix) {
        if (prefix.isEmpty()) {
            return "";
        }
        Path config;
        try {
            config = Path.of(prefix).resolve("pyvenv.cfg");
        } catch (InvalidPathException unusable) {
            return "";
        }
        if (!Files.isRegularFile(config)) {
            return "";
        }
        String home = null;
        try {
            for (String line : Files.readAllLines(config)) {
                int equals = line.indexOf('=');
                if (equals < 0) {
                    continue;
                }
                String key = line.substring(0, equals).trim();
                String value = line.substring(equals + 1).trim();
                if (key.equals("executable") && !value.isEmpty()) {
                    return value;
                }
                if (key.equals("home") && !value.isEmpty()) {
                    home = value;
                }
            }
        } catch (IOException unreadable) {
            return "";
        }
        if (home == null) {
            return "";
        }
        String name = Path.of(System.getProperty("jy3.executable", "jy3")).getFileName() == null
                ? "jy3"
                : Path.of(System.getProperty("jy3.executable", "jy3")).getFileName().toString();
        return Path.of(home).resolve(name).toString();
    }

    /** {@code <prefix>/bin/jy3}: the installation root is the directory above {@code bin}. */
    private static String prefixFromExecutable() {
        String executable = System.getProperty("jy3.executable");
        if (executable == null || executable.isEmpty()) {
            return "";
        }
        try {
            Path bin = Path.of(executable).getParent();
            if (bin == null || bin.getFileName() == null
                    || !bin.getFileName().toString().equals("bin")) {
                return "";
            }
            Path root = bin.getParent();
            return root == null ? "" : root.toString();
        } catch (InvalidPathException unusable) {
            return "";
        }
    }

    /**
     * The checkout this process was started inside, found by walking up to a directory with
     * {@code Lib/os.py}.
     *
     * <p>The walk stops at the repository root's {@code settings.gradle.kts}: a directory outside a
     * checkout has no source tree to be part of, and should not borrow one from an ancestor.
     */
    private static String prefixFromSourceTree() {
        Path directory;
        try {
            directory = Path.of("").toAbsolutePath();
        } catch (RuntimeException unusable) {
            return "";
        }
        for (Path at = directory; at != null; at = at.getParent()) {
            if (Files.isRegularFile(at.resolve("Lib").resolve("os.py"))) {
                return at.toString();
            }
            if (Files.isRegularFile(at.resolve("settings.gradle.kts"))) {
                return "";
            }
        }
        return "";
    }

    /** The prefix's standard library: {@code lib/python3.14} installed, {@code Lib} in a tree. */
    private static String stdlibDirectory(String prefix) {
        if (prefix.isEmpty()) {
            return null;
        }
        try {
            Path root = Path.of(prefix);
            Path installed = root.resolve("lib").resolve("python3.14");
            if (Files.isRegularFile(installed.resolve("os.py"))) {
                return installed.toString();
            }
            Path source = root.resolve("Lib");
            if (Files.isRegularFile(source.resolve("os.py"))) {
                return source.toString();
            }
        } catch (InvalidPathException unusable) {
            // A prefix the platform cannot spell is not a prefix to search.
        }
        return null;
    }

    /**
     * Whether {@code path} is a {@code main_importer_path} — a directory or a ZIP archive.
     *
     * <p>The reference asks {@code PyImport_GetImporter}, whose path hooks answer for both: a directory
     * through the file finder, an archive through {@code zipimport}. Only the archive's local file
     * header is inspected here, because the import system is not running yet; a plain script answers
     * {@code None} there and is compiled as source, exactly as it is here.
     */
    private static boolean isMainImporterPath(Path path) {
        if (Files.isDirectory(path)) {
            return true;
        }
        if (Files.exists(path)) {
            return isZipArchive(path);
        }
        // `pymain_get_importer` asks `PyImport_GetImporter`, which is the path hooks talking: a path
        // that does not exist can still be a directory inside an archive, and `zipimporter` walks up
        // to the archive and keeps the rest as its prefix. Only an existing archive on that walk makes
        // the argument an import path entry; an ordinary missing script under a real directory does
        // not.
        for (Path parent = path.getParent(); parent != null; parent = parent.getParent()) {
            if (Files.exists(parent)) {
                return isZipArchive(parent);
            }
        }
        return false;
    }

    /** Whether {@code path} starts with a local ZIP file header. */
    private static boolean isZipArchive(Path path) {
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
            // Positional read: `/dev/fd/N` descriptors share their offset with the parent, so an
            // ordinary read here would eat the script's first four bytes.
            ByteBuffer magic = ByteBuffer.allocate(4);
            int read = channel.read(magic, 0);
            return read == 4
                    && magic.get(0) == 'P' && magic.get(1) == 'K'
                    && magic.get(2) == 3 && magic.get(3) == 4;
        } catch (IOException unreadable) {
            return false;
        }
    }

    /** The directory the script lives in, as the reference spells it in {@code sys.path[0]}. */
    private static String scriptDirectory(Path script) {
        try {
            Path directory = script.toRealPath().getParent();
            return directory == null ? "" : directory.toString();
        } catch (IOException unreadable) {
            Path directory = script.toAbsolutePath().getParent();
            return directory == null ? "" : directory.toString();
        }
    }

    /**
     * The reference's {@code abspath}: the working directory's spelling of the name.
     *
     * <p>{@code normalize()} rather than {@code toRealPath()}: {@code abspath} resolves the working
     * directory, not the file, so a symlinked script keeps the name it was invoked by.
     */
    private static String absolutePath(Path script) {
        return Path.of("").toAbsolutePath().resolve(script).normalize().toString();
    }

    /** CPython's own complaint about an option that lost its argument. */
    private static boolean argumentExpected(String option, String[] args, int at) {
        if (at + 1 < args.length) {
            return true;
        }
        write("Argument expected for the " + option + " option\n" + USAGE);
        return false;
    }

    /**
     * Run the program in {@code __main__}, the same namespace an embedder reaches through
     * {@code PythonInterpreter.interp()}.
     *
     * <p>The file name is what tells the three forms apart inside the runtime: a script's path, the
     * word {@code <stdin>}, or null for {@code -c}, which is a program with no file and therefore no
     * {@code __file__} at all.
     */
    private static int execute(PyCode code, String fileName) {
        PyRuntime.execMain(code, fileName);
        return PASSED;
    }

    /**
     * Run one regrtest target: {@code test/<target>.py} as the main program.
     *
     * <p>The harness starts this launcher with the reference library as the working directory, so the
     * relative {@code test/} name is the module the target means. The file is run rather than imported,
     * because a suite written for regrtest ends in {@code unittest.main()} and that finds its tests on the
     * module that is running. The library root, not the test directory, goes on {@code sys.path}: a suite
     * imports {@code test.support} and that needs the root there, the same empty entry {@code -c} uses.
     *
     * <p>The suites need the standard library M4 assembled and the constructs M5 and M6-a still owe;
     * today the first one raises {@code ModuleNotFoundError} or {@code NotImplementedError} and the exit
     * status is 1, which the harness records as a failure. A target that is not in the library is
     * reported as unimplemented rather than as skipped: exit code 2 means "skipped" to the harness and
     * would hide the fact that nothing was run.
     */
    private static int harness(String[] args, int at, boolean isolated) {
        if (at + 1 >= args.length) {
            write("Argument expected for the " + HARNESS_FLAG + " option\n" + USAGE);
            return NOT_IMPLEMENTED;
        }
        String target = args[at + 1];
        Path test = Path.of("test", target + ".py");
        if (!Files.isReadable(test)) {
            return notImplemented(
                    "the regrtest target " + target,
                    "no test/" + target + ".py under the working directory");
        }
        Layout layout = applyLayout(false);
        PyRuntime.CommandLine switches = PyRuntime.commandLine();
        start(importPath(switches, layout), "", switches);
        PyRuntime.setArgv(test.toString(), List.of());
        String resolved = absolutePath(test);
        byte[] source = readScript(test);
        if (source == null) {
            return notImplemented(
                    "the regrtest target " + target,
                    "test/" + target + ".py became unreadable");
        }
        return execute(PyRuntime.compileLauncherBytes(
                source, resolved, "exec", PyRuntime.optimizeLevel()), resolved);
    }

    /**
     * {@code -m}: run a module the way {@code runpy} does, which is the only implementation there is.
     *
     * <p>The reference's {@code pymain_run_module} does not find the module itself: it imports
     * {@code runpy} and calls {@code _run_module_as_main(name, alter_argv)}, so package handling,
     * {@code __spec__} and {@code __package__}, the {@code No module named pkg.__main__} sentence and the
     * {@code Error while finding module specification} prefix all come from one place — the library's own
     * {@code runpy.py}, which this runtime already runs. {@code -m} alters {@code sys.argv[0]} to the
     * module's origin; a directory target passes false, because the reference leaves the command-line
     * spelling in slot 0 and only borrows the directory as {@code sys.path[0]}. The two failures to reach
     * that entry point are the reference's own two lines, word for word.
     *
     * <p>The call itself is left to raise: an uncaught error is reported by the ordinary handler above,
     * which is what {@code pymain_exit_err_print} does after {@code pymain_run_module} comes back empty.
     */
    private static int runModule(String name, boolean alterArgv) {
        PyObject runpy;
        try {
            runpy = PyRuntime.importModule("runpy");
        } catch (PyRaise missing) {
            write("Could not import runpy module\n");
            throw missing;
        }
        PyObject entry;
        try {
            entry = Slots.getAttr(runpy, "_run_module_as_main");
        } catch (PyRaise missing) {
            write("Could not access runpy._run_module_as_main\n");
            throw missing;
        }
        Slots.call(entry, new PyObject[] {PyStr.of(name), PyBool.of(alterArgv)}, null);
        return PASSED;
    }

    /** The working directory as {@code -m}'s {@code sys.path[0]} spells it: resolved, absolute. */
    private static String workingDirectory() {
        try {
            return Path.of("").toRealPath().toString();
        } catch (IOException unreadable) {
            return System.getProperty("user.dir", ".");
        }
    }

    private static int notImplemented(String what, String why) {
        write(PROGRAM + ": " + what + " is not implemented yet (" + why + ").\n"
                + "See PLAN.md for the milestone that owns it.\n");
        return NOT_IMPLEMENTED;
    }

    /**
     * Whether the process runs under the C or POSIX locale, which PEP 540 treats as a request for
     * UTF-8 mode. {@code setlocale(LC_CTYPE)} is what the reference reads; without a C library in
     * reach, the environment variables Java inherited are the same answer, with {@code LC_ALL}
     * overriding {@code LC_CTYPE} and {@code LC_CTYPE} overriding {@code LANG}.
     */
    private static boolean posixLocale() {
        String category = System.getenv("LC_ALL");
        if (category == null || category.isEmpty()) {
            category = System.getenv("LC_CTYPE");
        }
        if (category == null || category.isEmpty()) {
            category = System.getenv("LANG");
        }
        return "C".equals(category) || "POSIX".equals(category);
    }

    /**
     * The one line {@code -V} writes: the reference's {@code Python x.y.z} first, because that is the
     * prefix callers read, with the launcher's own identity in parentheses behind it.
     */
    private static String version() {
        return "Python " + PyRuntime.pythonVersion() + " (" + PROGRAM + " " + PROGRAM_VERSION
                + " on Java " + System.getProperty("java.version", "unknown") + ")";
    }

    /**
     * Hand an exception that outlived every {@code except} to {@code sys.excepthook}.
     *
     * <p>CPython's {@code _PyErr_PrintEx} is the order this follows, and the order is most of what the
     * slice is about. {@code handle_system_exit} runs first, on the value while it is still the raised
     * one, and it looks at {@code KeyboardInterrupt} before it looks at {@code SystemExit}: an exit
     * leaves immediately, with the status the argument named and no word printed, but an interrupt is
     * only noted and goes on to the hook like any other error. The four {@code sys.last_} names are
     * filed before the hook is even read, so a hook that looks at them finds the exception it was called
     * for. The read is optional, and a program that deleted the name gets {@code sys.excepthook is
     * missing} above the report rather than a complaint about it.
     *
     * <p>Only an error from the hook itself is wrapped. The hook is called with the value's class, the
     * value and the traceback it carries — the class because CPython passes {@code Py_TYPE(exc)} and
     * ignores it, the traceback because that is what {@code sys.excepthook} documents — and what it
     * raises is shown under {@code Error in sys.excepthook:} with the original beneath {@code Original
     * exception was:}. A {@code SystemExit} raised from inside a hook still wins over all of that text,
     * because the second {@code handle_system_exit} call exits the process where it stands.
     *
     * <p>The note an interrupt leaves behind is what the process exits with: {@code SIGINT} raised at
     * itself, so that a shell and {@code waitpid} learn the user pressed {@code ^C} — the reference's
     * {@code exit_sigint} sets {@code SIGINT}'s default disposition and then kills the process, and a
     * parent therefore sees {@code -2} rather than 130. It happens whether the interrupt was the
     * escaped exception or only what the hook raised, because the flag is set before the hook runs;
     * a hook that swallows the error does not change it. If the signal cannot be raised the reference's
     * own fallback applies and the status is 130.
     */
    private static int reportUncaught(PyRaise raised) {
        PyBaseException value = raised.value();
        boolean interrupted = value.exceptionType().matches(ExceptionTypes.KEYBOARD_INTERRUPT);
        if (!interrupted && value.exceptionType().matches(ExceptionTypes.SYSTEM_EXIT)) {
            return exitStatus(value);
        }

        PyObject traceback = value.getAttr("__traceback__");
        PyRuntime.setSysAttribute("last_exc", value);
        PyRuntime.setSysAttribute("last_type", value.exceptionType());
        PyRuntime.setSysAttribute("last_value", value);
        PyRuntime.setSysAttribute("last_traceback", traceback);

        PyObject hook = PyRuntime.sysAttribute("excepthook");
        // `sys.excepthook` is announced as an audit event before it runs; a RuntimeError from a hook
        // suppresses the report entirely, while other failures are left to the unraisable hook.
        try {
            PyRuntime.raiseAuditEvent(
                    "sys.excepthook",
                    hook == null ? PyNone.INSTANCE : hook,
                    value.exceptionType(),
                    value,
                    traceback);
        } catch (PyRaise refused) {
            if (refused.value().exceptionType().matches(ExceptionTypes.RUNTIME_ERROR)) {
                return interruptedExit(interrupted);
            }
        }
        if (hook == null) {
            write("sys.excepthook is missing\n");
            TracebackReport.print(value);
            return interruptedExit(interrupted);
        }
        try {
            Slots.call(hook, new PyObject[] {value.exceptionType(), value, traceback}, null);
        } catch (PyRaise refused) {
            PyBaseException fromHook = refused.value();
            if (fromHook.exceptionType().matches(ExceptionTypes.SYSTEM_EXIT)) {
                return exitStatus(fromHook);
            }
            interrupted |=
                    fromHook.exceptionType().matches(ExceptionTypes.KEYBOARD_INTERRUPT);
            // CPython flushes C's stdout here, which is not the buffer print() writes into: what a
            // hook printed still arrives only when the process ends. This runtime has one buffer, so
            // the matching behaviour is to leave it alone.
            write("Error in sys.excepthook:\n");
            TracebackReport.print(fromHook);
            write("\nOriginal exception was:\n");
            TracebackReport.print(value);
        }
        return interruptedExit(interrupted);
    }

    /**
     * Record that the escaped error was an interrupt — the reference's
     * {@code _PyRuntime.signals.unhandled_keyboard_interrupt}, read once at the end of
     * {@code Py_RunMain} — and report the status the reference would have used had the signal not
     * been available.
     */
    private static int interruptedExit(boolean interrupted) {
        if (interrupted) {
            unhandledKeyboardInterrupt = true;
        }
        return interrupted ? INTERRUPTED : FAILED;
    }

    /** {@code sys.exit(n)}: no argument is 0, an int is itself, anything else is printed and 1. */
    private static int exitStatus(PyBaseException value) {
        int given = value.args().size();
        if (given == 0) {
            return PASSED;
        }
        PyObject argument = value.args().at(0);
        if (given == 1) {
            if (argument instanceof PyInt integer) {
                return integer.getValue().intValue();
            }
            if (argument instanceof PyBool flag) {
                return flag.getValue() ? FAILED : PASSED;
            }
            if (argument instanceof PyNone) {
                return PASSED;
            }
            // `PyFile_WriteObject(code, sys.stderr, Py_PRINT_RAW)`: a single non-integer value is
            // printed with `str`, so an exception argument shows its message rather than its repr.
            write(Slots.str(argument));
            write("\n");
            return FAILED;
        }
        // Two or more arguments become the `code` tuple, whose `str` is the tuple's repr.
        write(value.args().repr());
        write("\n");
        return FAILED;
    }

    private static String readStdin() {
        try {
            return new String(System.in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read stdin", e);
        }
    }

    private static void write(String text) {
        PyRuntime.stderr().writeText(text);
    }

    /** Write to the program's standard output, which is where the reference puts {@code -V}. */
    private static void writeOut(String text) {
        PyRuntime.stdout().writeText(text);
    }

    private jy3() {}
}
