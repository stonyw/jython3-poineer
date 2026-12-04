package org.python.core;

/**
 * The {@code _contextvars} module: the C half of {@code contextvars}.
 *
 * <p>CPython's {@code _contextvars} is a C module and {@code contextvars.py} is nine lines that
 * re-export it and register {@code Context} with {@code _collections_abc.Mapping}. The library file
 * is the one a program gets, so the registration happens there and this class builds only the names
 * the file imports.
 */
final class ContextvarsModule {

    private static final PyNativeFunction COPY_CONTEXT = new PyNativeFunction("copy_context",
            (args, kwNames) -> {
                Arguments.none("_contextvars.copy_context()", args, kwNames);
                return PyContext.current().copy();
            });

    private ContextvarsModule() {
    }

    static PyModule newModule() {
        PyModule module = new PyModule("_contextvars");
        module.set("__doc__", PyStr.of("Context Variables"));
        install(module);
        return module;
    }

    private static void install(PyModule module) {
        module.set("Context", PyType.CONTEXT);
        module.set("ContextVar", PyType.CONTEXT_VAR);
        module.set("Token", PyType.CONTEXT_TOKEN);
        module.set("copy_context", COPY_CONTEXT);
    }
}
