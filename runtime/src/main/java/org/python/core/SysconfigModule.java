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
}
