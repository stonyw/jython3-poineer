package org.python.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/**
 * {@code _abc}: the helpers {@code abc.py} imports beside its own {@code ABCMeta}.
 *
 * <p>CPython builds this module in C from {@code Modules/_abc.c}. Having the module at all is what
 * keeps {@code abc.py} on its C-shaped path ({@code ABCMeta} wrapping these helpers) instead of
 * falling back to {@code _py_abc.ABCMeta}: {@code typing} allows a protocol check only when it sees
 * {@code abc}'s wrapper frame on the stack. The state helpers are Python source beside this class —
 * {@code abc-bootstrap.py} — while the two checking helpers are Java bodies, because the reference's
 * are C and contribute no frame of their own; see {@link #instanceCheck}.
 *
 * <p>Like {@code _ast} it is built on first import rather than at startup, because building it needs
 * the injected compiler.
 */
final class AbcModule {

    /** The Python source, a resource so the helpers stay readable as code. */
    private static final String BOOTSTRAP = "/org/python/core/abc-bootstrap.py";

    private static PyModule module;

    private AbcModule() {
    }

    /** The module, built on first use. Synchronized because two frames may import it in one process. */
    static synchronized PyModule install() {
        if (module != null) {
            return module;
        }
        if (!PyRuntime.hasSourceCompiler()) {
            throw Slots.notImplemented("_abc needs a compiler (setSourceCompiler)");
        }
        PyModule built = PyRuntime.namespace(new PyModule("_abc"));
        PyRuntime.markBuiltIn(built, "_abc");
        PyDict globals = built.dictionary();
        PyRuntime.runIn(PyRuntime.compileSource(source(), "<abc>"), globals, globals);
        // The two checking helpers are C functions in the reference, and that matters: they put no
        // Python frame on the stack. `typing._allow_reckless_class_checks` decides whether a protocol
        // may be checked with `isinstance` by reading the module three frames up, and the reference's
        // answer there is `abc` (its wrapper). A Python body here would answer `_abc` instead, and
        // every `isinstance` against a data protocol would be refused. So these two are Java.
        built.set("_abc_instancecheck", new PyNativeFunction(
                "_abc_instancecheck", AbcModule::instanceCheck)
                .documented("Internal ABC helper for instance checks."));
        built.set("_abc_subclasscheck", new PyNativeFunction(
                "_abc_subclasscheck", AbcModule::subclassCheck)
                .documented("Internal ABC helper for subclass checks."));
        built.set("_abc_register", new PyNativeFunction(
                "_abc_register", AbcModule::register)
                .documented("Register a virtual subclass of an ABC."));
        PyRuntime.registerBuiltInModule("_abc", built);
        module = built;
        return built;
    }

    /**
     * {@code _abc_instancecheck(cls, instance)}: the reference's cache walk, including the two calls
     * to {@code __subclasscheck__}.
     *
     * <p>A read of {@code instance.__class__} that fails falls back to {@code type(instance)}, which
     * is what {@code PyObject_GetOptionalAttr} plus the explicit fallback do in {@code Modules/_abc.c}.
     */
    private static PyObject instanceCheck(PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("_abc_instancecheck()", kwNames);
        Arguments.exactly("_abc_instancecheck", args, null, 2);
        PyObject cls = args[0];
        PyObject instance = args[1];
        PyObject subclass = classOf(instance);
        if (Slots.contains(Slots.getAttr(cls, "_abc_cache"), subclass)) {
            return PyBool.TRUE;
        }
        PyType subtype = instance.getType();
        if (subtype == subclass) {
            long version = Numbers.longOf(
                    Slots.getAttr(cls, "_abc_negative_cache_version")).longValue();
            if (version == counter()
                    && Slots.contains(Slots.getAttr(cls, "_abc_negative_cache"), subclass)) {
                return PyBool.FALSE;
            }
            return subclassOf(cls, subclass);
        }
        PyObject first = subclassOf(cls, subclass);
        return Slots.truth(first) ? first : subclassOf(cls, subtype);
    }

    /**
     * {@code _abc_subclasscheck(cls, subclass)}: the hook, the MRO, the registry and the subclasses,
     * in the reference's order.
     *
     * <p>The negative cache is emptied when the module's counter moved past the version the class was
     * stamped with, which is how {@code abc.register()} invalidates answers already given.
     */
    private static PyObject subclassCheck(PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("_abc_subclasscheck()", kwNames);
        Arguments.exactly("_abc_subclasscheck", args, null, 2);
        PyObject cls = args[0];
        PyObject subclass = args[1];
        if (!(subclass instanceof PyType kind)) {
            throw Slots.typeError("issubclass() arg 1 must be a class");
        }
        PyObject cache = Slots.getAttr(cls, "_abc_cache");
        if (Slots.contains(cache, subclass)) {
            return PyBool.TRUE;
        }
        long version = Numbers.longOf(
                Slots.getAttr(cls, "_abc_negative_cache_version")).longValue();
        if (version < counter()) {
            Slots.setAttr(cls, "_abc_negative_cache", newWeakSet());
            Slots.setAttr(cls, "_abc_negative_cache_version", PyInt.of(counter()));
        } else if (Slots.contains(Slots.getAttr(cls, "_abc_negative_cache"), subclass)) {
            return PyBool.FALSE;
        }
        PyObject hook = Slots.call(
                Slots.getAttr(cls, "__subclasshook__"), new PyObject[] {subclass}, null);
        if (hook != PyNotImplemented.INSTANCE) {
            if (hook == PyBool.TRUE) {
                addTo(cache, subclass);
                return PyBool.TRUE;
            }
            if (hook == PyBool.FALSE) {
                addTo(Slots.getAttr(cls, "_abc_negative_cache"), subclass);
                return PyBool.FALSE;
            }
            throw PyRaise.raise(
                    ExceptionTypes.ASSERTION_ERROR,
                    "__subclasshook__ must return either False, True, or NotImplemented");
        }
        if (inMro(kind, cls)) {
            addTo(cache, subclass);
            return PyBool.TRUE;
        }
        PyIterator registered = Slots.iterator(Slots.getAttr(cls, "_abc_registry"));
        for (PyObject each = registered.nextOrNull(); each != null; each = registered.nextOrNull()) {
            if (Classes.subclassOf(subclass, each)) {
                addTo(cache, subclass);
                return PyBool.TRUE;
            }
        }
        PyIterator subclasses = Slots.iterator(
                Slots.call(Slots.getAttr(cls, "__subclasses__"), new PyObject[0], null));
        for (PyObject each = subclasses.nextOrNull(); each != null; each = subclasses.nextOrNull()) {
            if (Classes.subclassOf(subclass, each)) {
                addTo(cache, subclass);
                return PyBool.TRUE;
            }
        }
        addTo(Slots.getAttr(cls, "_abc_negative_cache"), subclass);
        return PyBool.FALSE;
    }

    /**
     * {@code _abc_register(cls, subclass)}: the registry write, the counter bump, and the pattern bits.
     *
     * <p>The reference also sets {@code Py_TPFLAGS_SEQUENCE} or {@code Py_TPFLAGS_MAPPING} on the
     * registered class and on every class already below it, which is what lets a pattern match treat a
     * virtual subclass as a sequence or a mapping. This runtime keeps those bits reachable through
     * {@link PyType#patternBits()}, which reads the MRO, so writing the bit on the registered class
     * covers the classes made before the registration and the ones made after it.
     */
    private static PyObject register(PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("_abc_register()", kwNames);
        Arguments.exactly("_abc_register", args, null, 2);
        PyObject cls = args[0];
        PyObject answer = args[1];
        if (!(answer instanceof PyType registered)) {
            throw Slots.typeError("Can only register classes");
        }
        if (Classes.subclassOf(registered, cls)) {
            return registered;
        }
        if (Classes.subclassOf(cls, registered)) {
            throw PyRaise.raise(
                    ExceptionTypes.RUNTIME_ERROR, "Refusing to create an inheritance cycle");
        }
        addTo(Slots.getAttr(cls, "_abc_registry"), registered);
        module.set("_counter", PyInt.of(counter() + 1));
        if (cls instanceof PyType owner) {
            int bits = owner.patternBits();
            // The reference skips a static type: `_collections_abc` registers `str` and `list` with
            // `Sequence` at import time, and neither becomes a sequence pattern subject.
            if (bits != 0 && TypeLayout.heap(registered)) {
                flagPattern(registered, bits);
            }
        }
        return registered;
    }

    /**
     * {@code set_collection_flag_recursive}: one pattern bit on a class and on every class below it.
     *
     * <p>The walk is over the classes this runtime made and compares MROs, which is the same set the
     * reference reaches through {@code tp_subclasses}; a virtual registration is not an inheritance, so
     * it does not cause a second class to be flagged.
     */
    private static void flagPattern(PyType type, int bits) {
        type.addingFeatures(bits);
        for (PyType child : PyType.children()) {
            if (child != type && inMro(child, type)) {
                child.addingFeatures(bits);
            }
        }
    }

    /** {@code cls.__subclasscheck__(other)}, the call the reference makes in both helpers. */
    private static PyObject subclassOf(PyObject cls, PyObject other) {
        return Slots.call(Slots.getAttr(cls, "__subclasscheck__"), new PyObject[] {other}, null);
    }

    /** {@code instance.__class__}, or its type when the attribute does not exist. */
    private static PyObject classOf(PyObject instance) {
        try {
            return Slots.getAttr(instance, "__class__");
        } catch (PyRaise failure) {
            if (failure.value().exceptionType().matches(ExceptionTypes.ATTRIBUTE_ERROR)) {
                return instance.getType();
            }
            throw failure;
        }
    }

    /** {@code PyType_IsSubtype(subclass, cls)}: {@code cls} among the MRO, without the hook. */
    private static boolean inMro(PyType subclass, PyObject cls) {
        for (PyType base : subclass.mro()) {
            if (base == cls) {
                return true;
            }
        }
        return false;
    }

    /** {@code _add_to_weak_set}: one member more, through the set's own {@code add}. */
    private static void addTo(PyObject weakSet, PyObject value) {
        Slots.call(Slots.getAttr(weakSet, "add"), new PyObject[] {value}, null);
    }

    /**
     * A fresh weak set: the bootstrap's own {@code WeakSet}, not {@code _weakrefset}'s.
     *
     * <p>The reference's {@code _abc} is C and keeps its registries in its own weak sets, so neither
     * importing nor using it drags in {@code _weakrefset} — and through it {@code types}, which an
     * isolated startup must not carry. The bootstrap's class has the same {@code add} surface these
     * helpers use; see {@code abc-bootstrap.py}.
     */
    private static PyObject newWeakSet() {
        return Slots.call(module.get("WeakSet"), new PyObject[0], null);
    }

    /** The module's invalidation counter, which {@code abc.register()} advances. */
    private static long counter() {
        return Numbers.longOf(module.get("_counter")).longValue();
    }

    private static String source() {
        try (InputStream stream = AbcModule.class.getResourceAsStream(BOOTSTRAP)) {
            if (stream == null) {
                throw new IllegalStateException("the runtime is missing " + BOOTSTRAP);
            }
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + BOOTSTRAP, e);
        }
    }
}
