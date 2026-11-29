package org.python.core;

/**
 * The {@code _collections} module: the types {@code collections} cannot write in Python.
 *
 * <p>Two are here. {@code deque} is not replaceable by a fallback — {@code collections} registers it with
 * {@code MutableSequence} and {@code contextlib.ExitStack} is built on it — while {@code defaultdict} is
 * imported without one, so {@code collections.defaultdict} exists only when this module exports it. The
 * reference's module also holds {@code OrderedDict}, the cursor over a deque and {@code _tuplegetter};
 * {@code collections} imports each of those inside a {@code try} and keeps its own Python implementation
 * when the import fails, so their absence costs nothing this round.
 *
 * <p>{@code defaultdict} is built here as a class over {@code dict} rather than as a value class of its
 * own. Its whole protocol is the pair {@code __missing__} and {@code default_factory}, and {@link
 * PyDictInstance} already asks the first when a key is absent — so a class whose namespace files both
 * answers as the reference's does without a new slot anywhere. Only {@code __repr__} has to say
 * {@code defaultdict(...)} rather than the entries alone.
 */
final class CollectionsModule {

    private CollectionsModule() {
    }

    static PyModule newModule() {
        PyModule module = new PyModule("_collections");
        PyRuntime.markBuiltIn(module, "_collections");
        module.set("deque", PyType.DEQUE);
        // `collections` imports this name to register it with `collections.abc`, and `pickle` finds
        // the cursor through `collections._deque_iterator`; the reverse cursor is not re-exported.
        module.set("_deque_iterator", PyType.DEQUE_ITERATOR);
        module.set("_deque_reverse_iterator", PyType.DEQUE_REVERSE_ITERATOR);
        module.set("defaultdict", defaultDictType());
        return module;
    }

    /**
     * {@code collections.defaultdict}: {@code dict} with a factory called for the key that is absent.
     *
     * <p>The class is filed under {@code collections} because that is where the reference names it, and
     * the name is read off the class rather than the module it happens to live in.
     */
    private static PyClass defaultDictType() {
        PyDict namespace = PyDict.empty();
        namespace.put(PyStr.interned("__module__"), PyStr.of("collections"));
        namespace.put(PyStr.interned("__qualname__"), PyStr.of("defaultdict"));
        namespace.put(
                PyStr.interned("__init__"),
                PyNativeFunction.method("__init__", CollectionsModule::defaultDictInit));
        namespace.put(
                PyStr.interned("__missing__"),
                PyNativeFunction.method("__missing__", CollectionsModule::defaultDictMissing));
        namespace.put(
                PyStr.interned("__repr__"),
                PyNativeFunction.method("__repr__", CollectionsModule::defaultDictRepr));
        // `defdict_copy` calls the value's own class with the factory and the entries, which is why a
        // subclass with the same constructor signature copies as its own type.
        namespace.put(
                PyStr.interned("copy"),
                PyNativeFunction.method("copy", CollectionsModule::defaultDictCopy));
        namespace.put(
                PyStr.interned("__copy__"),
                PyNativeFunction.method("__copy__", CollectionsModule::defaultDictCopy));
        namespace.put(
                PyStr.interned("__or__"),
                PyNativeFunction.method("__or__", CollectionsModule::defaultDictOr));
        namespace.put(
                PyStr.interned("__ror__"),
                PyNativeFunction.method("__ror__", CollectionsModule::defaultDictRor));
        PyClass kind = Classes.declare(
                "defaultdict", PyTuple.of(PyType.DICT), namespace, PyType.TYPE, new PyObject[0], null);
        // CPython files `default_factory` as a member descriptor: deleting it sets `None` rather than
        // removing a name, which is why `del d.default_factory` leaves a usable defaultdict behind.
        Slots.setAttr(kind, "default_factory", new PyGetSetDescriptor(
                kind, "default_factory", "Factory for default value called by __missing__().",
                self -> {
                    PyObject held = Slots.getAttr(self, "__dict__");
                    if (held instanceof PyDict store) {
                        PyObject found = store.get(PyStr.interned("default_factory"));
                        if (found != null) {
                            return found;
                        }
                    }
                    return PyNone.INSTANCE;
                },
                (self, value) -> {
                    PyObject held = Slots.getAttr(self, "__dict__");
                    if (held instanceof PyDict store) {
                        store.put(PyStr.interned("default_factory"),
                                value == null ? PyNone.INSTANCE : value);
                    }
                }));
        return kind;
    }

    /**
     * {@code defaultdict(default_factory=None, /, [...] , **kwargs)}: the factory is kept on the instance,
     * a second positional argument is handed to {@code dict.__init__} exactly as the reference does, and
     * every keyword pair becomes an entry.
     */
    private static PyObject defaultDictInit(PyObject[] args, String[] kwNames) {
        int given = Arguments.positional(args, kwNames);
        PyObject factory = given >= 2 ? args[1] : PyNone.INSTANCE;
        if (factory != PyNone.INSTANCE && !Slots.isCallable(factory)) {
            throw Slots.typeError("first argument must be callable or None");
        }
        Slots.setAttr(args[0], "default_factory", factory);
        // CPython forwards everything after the factory to `dict.__init__`, so a third positional
        // arrives there as a second one and says "dict expected at most 1 argument, got 2".
        int skip = Math.min(given, 2);
        PyObject[] tail = new PyObject[args.length - skip];
        System.arraycopy(args, skip, tail, 0, tail.length);
        PyDict.bodyOf(args[0]).mergeFrom(tail, kwNames, "dict");
        return PyNone.INSTANCE;
    }

    /**
     * {@code d[key]} for an absent key: the factory's answer, filed under the key as it is returned.
     *
     * <p>No factory is the absent key's own {@code KeyError} — the one the entries raised, re-raised with
     * the same key so the message stays {@code 'name'}.
     */
    private static PyObject defaultDictMissing(PyObject[] args, String[] kwNames) {
        PyObject factory = Slots.getAttr(args[0], "default_factory");
        if (factory == PyNone.INSTANCE) {
            throw PyRaise.raise(ExceptionTypes.KEY_ERROR, args[1]);
        }
        PyObject value = Slots.call(factory, new PyObject[0], null);
        // The factory may have filed the key itself (a factory that reads the defaultdict); the entry
        // already there wins, as `defaultdict.__missing__` re-checks before storing.
        PyObject existing = PyDict.bodyOf(args[0]).get(args[1]);
        if (existing != null) {
            return existing;
        }
        PyDict.bodyOf(args[0]).setItem(args[1], value);
        return value;
    }

    /**
     * {@code type(self)(self.default_factory, items)}: the copy {@code copy()} and {@code __copy__}
     * answer with, and the empty start both unions build on.
     *
     * <p>The reference calls the value's own class rather than {@code defaultdict}, so a subclass that
     * keeps the same constructor signature copies as itself.
     */
    private static PyObject newDefaultDict(PyObject self, PyObject items) {
        PyObject factory = Slots.getAttr(self, "default_factory");
        return Slots.call(
                self.getType(), new PyObject[] {factory, items}, null);
    }

    /** {@code D.copy()}: a shallow copy of the same class, factory first. */
    private static PyObject defaultDictCopy(PyObject[] args, String[] kwNames) {
        return newDefaultDict(args[0], args[0]);
    }

    /**
     * {@code d | other}: {@code other} must be a dict, and the answer is the left operand's class with
     * its factory — the entries copied from the left, then updated from the right.
     */
    private static PyObject defaultDictOr(PyObject[] args, String[] kwNames) {
        PyObject left = args[0];
        PyObject right = args[1];
        if (PyDict.bodyOf(right) == null) {
            return PyNotImplemented.INSTANCE;
        }
        PyObject made = newDefaultDict(left, left);
        PyDict.bodyOf(made).putAll(PyDict.bodyOf(right));
        return made;
    }

    /**
     * {@code other | d}: the same union with the operands swapped, which is the step
     * {@code dict | defaultdict} reaches because the right operand is the subclass.
     */
    private static PyObject defaultDictRor(PyObject[] args, String[] kwNames) {
        PyObject self = args[0];
        PyObject other = args[1];
        if (PyDict.bodyOf(other) == null) {
            return PyNotImplemented.INSTANCE;
        }
        PyObject made = newDefaultDict(self, other);
        PyDict.bodyOf(made).putAll(PyDict.bodyOf(self));
        return made;
    }

    /** {@code repr(d)}: {@code defaultdict(<class 'int'>, {...})}, the factory before the entries. */
    private static PyObject defaultDictRepr(PyObject[] args, String[] kwNames) {
        // `Py_ReprEnter`: a factory whose own repr reads this defaultdict back gets "...".
        if (PyObject.enteringRepr(args[0])) {
            // The reference's guard keeps the shape: `sub(..., {...})`, not a bare ellipsis.
            return PyStr.of(args[0].getType().filedName()
                    + "(..., " + PyDict.bodyOf(args[0]).repr() + ")");
        }
        try {
            return PyStr.of(args[0].getType().filedName()
                    + "("
                    + Slots.getAttr(args[0], "default_factory").repr()
                    + ", "
                    + PyDict.bodyOf(args[0]).repr()
                    + ")");
        } finally {
            PyObject.leavingRepr(args[0]);
        }
    }
}
