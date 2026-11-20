package org.python.util;

import org.python.core.CodeCacheFormat;
import org.python.core.SourceCompiler;

/**
 * The one place a process decides which front end compiles its Python.
 *
 * <p>Both entry points install a compiler the same way: an explicit choice wins, and otherwise the
 * native front end is the default, with Stage A kept as a fallback only for a classpath that does not
 * carry it. Keeping the decision here is what stops {@link PythonInterpreter} and {@link jy3} from
 * drifting apart. The choice is read once per process from {@value #COMPILER_PROPERTY} (or the
 * {@value #COMPILER_ENVIRONMENT} environment variable, when the property is unset or empty).
 *
 * <p>Both front ends are looked up reflectively rather than named in a field, because "is it on this
 * classpath" is the question being answered: a build that leaves either jar out must get one
 * sentence, not a {@code NoClassDefFoundError} out of the first compile. Stage A is a runtime
 * dependency of this module, not a compile-time one, so nothing here needs its classes to exist.
 *
 * <p><b>When neither can run.</b> The default is a choice, not a promise that something exists: if
 * the native jar is absent and no CPython 3.14 answers, {@link #assembly()} throws {@link Unavailable}
 * with one sentence naming both gaps. That is deliberately not {@code CompilerUnavailable}: the
 * Stage A failure belongs to a caller who asked for Stage A, and the default path must not produce
 * it.
 */
final class FrontEnd {

    /** The property a user sets to choose a front end: {@code native} or {@code stage-a}. */
    static final String COMPILER_PROPERTY = "jy3.compiler";

    /** The environment variable that answers the same question when the property does not. */
    static final String COMPILER_ENVIRONMENT = "JY3_COMPILER";

    private static final String NATIVE_COMPILER =
            "org.python.front.native314.Native314SourceCompiler";

    private static final String NATIVE_CACHE = "org.python.front.native314.NativeCodeCache";

    /** Stage A as it is asked for and as it is fallen back to; the reference's own cache form. */
    private static final String STAGE_A_COMPILER =
            "org.python.front.cpython314.Cpython314Compiler";

    private static final String STAGE_A_CACHE = "org.python.front.cpython314.CodeCacheStream";

    private FrontEnd() {}

    /** What this process asked for, or {@code null} when it did not ask. */
    static String requested() {
        String choice = System.getProperty(COMPILER_PROPERTY);
        if (choice == null || choice.isEmpty()) {
            choice = System.getenv(COMPILER_ENVIRONMENT);
        }
        return choice == null || choice.isEmpty() ? null : choice;
    }

    /**
     * The compiler and cache form this process should install.
     *
     * <p>An explicit {@code native} is honoured even if it is missing, so that the answer is the
     * sentence the user needs rather than a silent fallback. An explicit {@code stage-a} is handed
     * over without probing: its interpreter is asked for when the first program is compiled, which is
     * where {@code CompilerUnavailable} is the right report. The default asks availability instead —
     * native first, then a Stage A whose interpreter actually answers — and never selects a front end
     * that cannot run.
     */
    static Assembly assembly() {
        String choice = requested();
        if ("native".equals(choice)) {
            Assembly native314 = nativeOrNull();
            if (native314 == null) {
                throw new Unavailable(
                        "the native front end is not on this classpath: front-native314 is missing,"
                                + " and `" + COMPILER_PROPERTY + "=native` needs it");
            }
            return native314;
        }
        if ("stage-a".equals(choice)) {
            Assembly stageA = stageAOrNull();
            if (stageA == null) {
                throw new Unavailable(
                        "the Stage A front end is not on this classpath: front-cpython314 is missing,"
                                + " and `" + COMPILER_PROPERTY + "=stage-a` needs it");
            }
            return stageA;
        }
        if (choice != null) {
            throw new Unavailable(
                    "unknown compiler '" + choice + "'; expected stage-a or native");
        }
        Assembly native314 = nativeOrNull();
        if (native314 != null) {
            return native314;
        }
        Assembly stageA = stageAOrNull();
        if (stageA != null && stageAAvailable()) {
            return stageA;
        }
        if (stageA == null) {
            throw new Unavailable(
                    "no source compiler is available: neither front-native314 nor front-cpython314"
                            + " is on this classpath");
        }
        throw new Unavailable(
                "no source compiler is available: front-native314 is not on this classpath, and '"
                        + stageAExecutable()
                        + "' is not a CPython 3.14 that Stage A can run"
                        + " (add front-native314, or install CPython 3.14 and set"
                        + " JY3_REF_PYTHON / -Djython3.refPython)");
    }

    private static Assembly nativeOrNull() {
        try {
            return new Assembly(
                    (SourceCompiler) member(NATIVE_COMPILER, "INSTANCE"),
                    (CodeCacheFormat) member(NATIVE_CACHE, "FORMAT"));
        } catch (ReflectiveOperationException | LinkageError absent) {
            return null;
        }
    }

    private static Assembly stageAOrNull() {
        try {
            return new Assembly(
                    (SourceCompiler) member(STAGE_A_COMPILER, "COMPILER"),
                    (CodeCacheFormat) member(STAGE_A_CACHE, "FORMAT"));
        } catch (ReflectiveOperationException | LinkageError absent) {
            return null;
        }
    }

    /** Whether Stage A can find a reference interpreter, asked without linking against its classes. */
    private static boolean stageAAvailable() {
        try {
            return (Boolean) Class.forName(STAGE_A_COMPILER).getMethod("isAvailable").invoke(null);
        } catch (ReflectiveOperationException | LinkageError absent) {
            return false;
        }
    }

    /** The interpreter Stage A would have run, for the sentence that says it does not answer. */
    private static String stageAExecutable() {
        try {
            return (String) Class.forName(STAGE_A_COMPILER).getMethod("executable").invoke(null);
        } catch (ReflectiveOperationException | LinkageError absent) {
            return "python3.14";
        }
    }

    private static Object member(String className, String field) throws ReflectiveOperationException {
        return Class.forName(className).getField(field).get(null);
    }

    /** A compiler and the cache form that pairs with it. */
    record Assembly(SourceCompiler compiler, CodeCacheFormat format) {}

    /** No front end can be run, said in one sentence the launcher and an embedder both can print. */
    static final class Unavailable extends IllegalStateException {

        Unavailable(String message) {
            super(message);
        }
    }
}
