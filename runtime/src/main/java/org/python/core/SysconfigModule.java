package org.python.core;

/**
 * {@code _sysconfig}: the build flags {@code sysconfig} reads through {@code config_vars()}.
 *
 * <p>Ported from {@code Modules/_sysconfig.c}. The C module is compiled with the interpreter, so its
 * values are the build's own rather than a table copied from somewhere: {@code Py_GIL_DISABLED} is 1
 * only in a free-threaded build and {@code Py_DEBUG} only in a debug build. This runtime is neither,
 * so both are 0, and {@link #DEBUG_BUILD} / {@link #GIL_DISABLED} are the single place to change
 * that. Windows adds {@code EXT_SUFFIX} and {@code SOABI}; this runtime does not build there, so the
 * dictionary carries the two POSIX keys.
 *
 * <p>The drift check lives in {@code embedding}: the same call is run on both interpreters and
 * compared, and each value is also checked against the runtime's Python-level
 * {@code sysconfig.get_config_var} answer, so enabling a debug or free-threaded build without
 * updating this file fails the test instead of silently disagreeing with {@code sysconfig}.
 */
final class SysconfigModule {

    private static final String DOC = "A helper for the sysconfig module.";

    /** {@code Py_DEBUG} of this build; the runtime has no debug build. */
    private static final boolean DEBUG_BUILD = false;

    /** {@code Py_GIL_DISABLED} of this build; the runtime is not free-threaded. */
    private static final boolean GIL_DISABLED = false;

    private SysconfigModule() {
    }

    static PyModule newModule() {
        PyModule module = new PyModule("_sysconfig");
        module.set("__doc__", PyStr.of(DOC));
        PyRuntime.markBuiltIn(module, "_sysconfig");
        module.set("config_vars",
                new PyNativeFunction("config_vars", SysconfigModule::configVars)
                        .documented("config_vars($module, /)\n--\n\n"
                                + "Returns a dictionary containing build variables intended to be "
                                + "exposed by sysconfig."));
        return module;
    }

    /** {@code _sysconfig.config_vars()}: a fresh dict, in the C module's insertion order. */
    private static PyObject configVars(PyObject[] args, String[] kwNames) {
        Arguments.none("_sysconfig.config_vars()", args, kwNames);
        PyDict config = PyDict.empty();
        config.put(PyStr.interned("Py_GIL_DISABLED"), PyInt.of(GIL_DISABLED ? 1 : 0));
        config.put(PyStr.interned("Py_DEBUG"), PyInt.of(DEBUG_BUILD ? 1 : 0));
        return config;
    }

    /**
     * Rewrites {@code sysconfig._INSTALL_SCHEMES} so the install schemes are relative to this
     * runtime's prefix rather than the reference installation's.
     *
     * <p>{@code Lib/} is a copy of the reference standard library, and a macOS framework build writes
     * its own prefix into the {@code osx_framework_library} scheme as absolute paths (Homebrew's copy
     * spells {@code /opt/homebrew/...}); a normal CPython keeps those entries as {@code {base}}
     * templates. Copying the file without the build leaves every path pointing at the reference
     * installation, so {@code pip} would install third-party packages into it. This hook, run once
     * right after {@code sysconfig} executes, replaces the leading build prefix of each absolute
     * entry with {@code {base}}, which is the template form the rest of the file already uses.
     */
    static void relocateInstallSchemes(PyDict namespace) {
        PyObject schemesValue = namespace.get(PyStr.interned("_INSTALL_SCHEMES"));
        if (!(schemesValue instanceof PyDict schemes)) {
            return;
        }
        for (PyObject value : schemes.getItems().values()) {
            if (!(value instanceof PyDict scheme)) {
                continue;
            }
            PyObject dataValue = scheme.get(PyStr.interned("data"));
            if (!(dataValue instanceof PyStr data)) {
                continue;
            }
            String buildPrefix = data.getValue();
            if (!buildPrefix.startsWith("/")) {
                // The reference's own non-framework schemes are already templates.
                continue;
            }
            for (var entry : scheme.getItems().entrySet()) {
                if (!(entry.getValue() instanceof PyStr text)) {
                    continue;
                }
                String path = text.getValue();
                if (path.equals(buildPrefix)) {
                    entry.setValue(PyStr.of("{base}"));
                } else if (path.startsWith(buildPrefix + "/")) {
                    entry.setValue(PyStr.of("{base}" + path.substring(buildPrefix.length())));
                }
            }
        }
    }
}
