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

    /** The type `collections.OrderedDict` is bound to, kept for the order-sensitive comparisons. */
    private static PyType orderedKind;

    /** {@code odict_iterator}: the cursor an ordered dictionary hands out. */
    private static final PyType ORDERED_ITERATOR = PyType.builtin("odict_iterator").withoutNew();

    /** The two rows the cursor answers: itself as its own iterator, and the next key. */
    private static final Members ORDERED_BOOK = Members.of(ORDERED_ITERATOR)
            .addNoArgument("__iter__", "Return the iterator itself.", self -> self)
            .addNoArgument(
                    "__next__",
                    "Return the next key from the ordered dictionary.",
                    self -> ((OrderedCursor) self).stepped());

    static PyModule newModule() {
        PyModule module = new PyModule("_collections");
        PyRuntime.markBuiltIn(module, "_collections");
        module.set("deque", PyType.DEQUE);
        // `collections` imports this name to register it with `collections.abc`, and `pickle` finds
        // the cursor through `collections._deque_iterator`; the reverse cursor is not re-exported.
        module.set("_deque_iterator", PyType.DEQUE_ITERATOR);
        module.set("_deque_reverse_iterator", PyType.DEQUE_REVERSE_ITERATOR);
        module.set("defaultdict", defaultDictType());
        module.set("OrderedDict", orderedDictType());
        // `collections.namedtuple` imports this inside a try and falls back to `property` when it is
        // missing, which is exactly what makes the field descriptors unpicklable and their repr wrong.
        module.set("_tuplegetter", PyTupleGetter.TYPE);
        return module;
    }

    /**
     * {@code collections.OrderedDict}: {@code dict} whose comparisons also look at the insertion order.
     *
     * <p>The entries live in {@link PyDict}, which already keeps insertion order for every dictionary, so
     * this class only adds what the reference implements past that: the order-sensitive equality, the two
     * moves that rearrange the links, the cursor that notices a move, and the copy that refuses one made
     * from inside a key's {@code __eq__}.
     *
     * <p>{@code keys}, {@code values} and {@code items} stay the dictionary's own views. They read in
     * insertion order and their cursors can be pickled, which is all the reference's {@code odict_*} views
     * differ by that a program can observe without reading a type name.
     */
    private static PyClass orderedDictType() {
        PyDict namespace = PyDict.empty();
        namespace.put(PyStr.interned("__module__"), PyStr.of("collections"));
        namespace.put(PyStr.interned("__qualname__"), PyStr.of("OrderedDict"));
        namespace.put(
                PyStr.interned("__iter__"),
                PyNativeFunction.method("__iter__", CollectionsModule::orderedIter));
        namespace.put(
                PyStr.interned("__eq__"),
                PyNativeFunction.method("__eq__", CollectionsModule::orderedEq));
        namespace.put(
                PyStr.interned("__ne__"),
                PyNativeFunction.method("__ne__", CollectionsModule::orderedNe));
        namespace.put(
                PyStr.interned("move_to_end"),
                PyNativeFunction.method("move_to_end", CollectionsModule::orderedMoveToEnd));
        namespace.put(
                PyStr.interned("popitem"),
                PyNativeFunction.method("popitem", CollectionsModule::orderedPopItem));
        namespace.put(
                PyStr.interned("pop"),
                PyNativeFunction.method("pop", CollectionsModule::orderedPop)
                        .documented(
                                "pop($self, /, key, default=<unrepresentable>)\n"
                                        + "--\n"
                                        + "\nRemove the first item with the given key."));
        namespace.put(
                PyStr.interned("setdefault"),
                PyNativeFunction.method("setdefault", CollectionsModule::orderedSetDefault));
        namespace.put(
                PyStr.interned("__or__"),
                PyNativeFunction.method("__or__", CollectionsModule::orderedOr));
        namespace.put(
                PyStr.interned("__ror__"),
                PyNativeFunction.method("__ror__", CollectionsModule::orderedRor));
        namespace.put(
                PyStr.interned("__ior__"),
                PyNativeFunction.method("__ior__", CollectionsModule::orderedIor));
        namespace.put(
                PyStr.interned("copy"),
                PyNativeFunction.method("copy", CollectionsModule::orderedCopy));
        namespace.put(
                PyStr.interned("__reduce__"),
                PyNativeFunction.method("__reduce__", CollectionsModule::orderedReduce));
        namespace.put(
                PyStr.interned("__repr__"),
                PyNativeFunction.method("__repr__", CollectionsModule::orderedRepr));
        PyClass kind = Classes.declare(
                "OrderedDict", PyTuple.of(PyType.DICT), namespace, PyType.TYPE, new PyObject[0], null);
        // `dict.fromkeys` and `dict.pop` take their keyword arguments only through clinic, which this
        // runtime's dict does not have; the ordered dictionary answers them the way the reference does.
        Slots.setAttr(
                kind, "fromkeys",
                PyNativeFunction.onType(kind, "fromkeys", CollectionsModule::orderedFromKeys));
        orderedKind = kind;
        return kind;
    }

    /** {@code iter(od)}: keys in insertion order, refused once an insertion, deletion or move happens. */
    private static PyObject orderedIter(PyObject[] args, String[] kwNames) {
        return new OrderedCursor(PyDict.bodyOf(args[0]));
    }

    /**
     * {@code od == other}: the dictionary's own equality, then the same keys in the same order.
     *
     * <p>The reference checks its {@code od_state} after every key comparison and raises when a key's
     * {@code __eq__} rearranged the links, which is what the two comparisons below reproduce.
     */
    private static PyObject orderedEq(PyObject[] args, String[] kwNames) {
        PyObject self = args[0];
        PyObject other = args[1];
        PyDict mine = PyDict.bodyOf(self);
        if (PyDict.bodyOf(other) == null) {
            return PyNotImplemented.INSTANCE;
        }
        if (!mine.eq(other)) {
            return PyBool.FALSE;
        }
        if (!isOrdered(other)) {
            return PyBool.TRUE;
        }
        return keysEqual(mine, PyDict.bodyOf(other)) ? PyBool.TRUE : PyBool.FALSE;
    }

    /** {@code od != other}: {@code _odict_richcompare}'s negation, with the same state guard. */
    private static PyObject orderedNe(PyObject[] args, String[] kwNames) {
        PyObject self = args[0];
        PyObject other = args[1];
        PyDict mine = PyDict.bodyOf(self);
        if (PyDict.bodyOf(other) == null) {
            return PyNotImplemented.INSTANCE;
        }
        if (!mine.eq(other)) {
            return PyBool.TRUE;
        }
        if (!isOrdered(other)) {
            return PyBool.FALSE;
        }
        return keysEqual(mine, PyDict.bodyOf(other)) ? PyBool.FALSE : PyBool.TRUE;
    }

    /** Whether {@code value} is an {@code OrderedDict} or an instance of one of its subclasses. */
    private static boolean isOrdered(PyObject value) {
        for (PyType owner : value.getType().mro()) {
            if (owner == orderedKind) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@code _odict_keys_equal}: both dicts' keys, pairwise, in insertion order.
     *
     * <p>The state is sampled first and compared again after each key comparison, because a key's
     * {@code __eq__} may clear or reorder either dictionary.
     */
    private static boolean keysEqual(PyDict a, PyDict b) {
        PyObject[] left = a.getItems().keySet().toArray(new PyObject[0]);
        PyObject[] right = b.getItems().keySet().toArray(new PyObject[0]);
        long stateA = a.orderedState();
        long stateB = b.orderedState();
        int i = 0;
        int j = 0;
        while (true) {
            if (i == left.length && j == right.length) {
                return true;
            }
            if (i == left.length || j == right.length) {
                return false;
            }
            boolean same = Slots.compareTrue(CompareOp.EQ, left[i], right[j]);
            if (a.orderedState() != stateA || b.orderedState() != stateB) {
                throw Slots.runtimeError("OrderedDict mutated during iteration");
            }
            if (!same) {
                return false;
            }
            i++;
            j++;
        }
    }

    /** {@code od.move_to_end(key, last=True)}. */
    private static PyObject orderedMoveToEnd(PyObject[] args, String[] kwNames) {
        int positional = Arguments.positional(args, kwNames);
        if (positional < 2) {
            throw Slots.typeError("move_to_end() missing required argument 'key' (pos 1)");
        }
        if (args.length - 1 > 2) {
            throw Slots.typeError(
                    "move_to_end() takes at most 2 arguments (" + (args.length - 1) + " given)");
        }
        PyObject last = positional >= 3 ? args[2] : keyword(args, kwNames, "last");
        PyDict.bodyOf(args[0]).moveToEnd(args[1], last == null || Slots.truth(last));
        return PyNone.INSTANCE;
    }

    /** {@code od.popitem(last=True)}: the pair at that end, removed. */
    private static PyObject orderedPopItem(PyObject[] args, String[] kwNames) {
        int positional = Arguments.positional(args, kwNames);
        if (args.length - 1 > 1) {
            throw Slots.typeError(
                    "popitem() takes at most 1 argument (" + (args.length - 1) + " given)");
        }
        PyObject last = positional >= 2 ? args[1] : keyword(args, kwNames, "last");
        PyObject[] pair = PyDict.bodyOf(args[0]).popItem(last == null || Slots.truth(last));
        if (pair == null) {
            throw Slots.keyError(PyStr.of("dictionary is empty"));
        }
        return PyTuple.of(pair);
    }

    /** {@code od.pop(key, default=<missing>)}: the value, removed; the default when absent. */
    private static PyObject orderedPop(PyObject[] args, String[] kwNames) {
        int positional = Arguments.positional(args, kwNames);
        if (positional < 2) {
            throw Slots.typeError("pop() missing required argument 'key' (pos 1)");
        }
        PyObject fallback = positional >= 3 ? args[2] : keyword(args, kwNames, "default");
        PyDict body = PyDict.bodyOf(args[0]);
        PyObject value = body.get(args[1]);
        if (value != null) {
            body.remove(args[1]);
            return value;
        }
        if (fallback != null) {
            return fallback;
        }
        throw Slots.keyError(args[1]);
    }

    /** {@code od.setdefault(key, default=None)}: the value already there, or the default filed under it. */
    private static PyObject orderedSetDefault(PyObject[] args, String[] kwNames) {
        int positional = Arguments.positional(args, kwNames);
        if (positional < 2) {
            throw Slots.typeError("setdefault() missing required argument 'key' (pos 1)");
        }
        PyObject fallback = positional >= 3 ? args[2] : keyword(args, kwNames, "default");
        if (fallback == null) {
            fallback = PyNone.INSTANCE;
        }
        PyDict body = PyDict.bodyOf(args[0]);
        PyObject value = body.get(args[1]);
        if (value != null) {
            return value;
        }
        body.put(args[1], fallback);
        return fallback;
    }

    /** {@code od | other}: the left operand's class, with its entries then the right one's. */
    private static PyObject orderedOr(PyObject[] args, String[] kwNames) {
        PyObject self = args[0];
        PyDict right = PyDict.bodyOf(args[1]);
        if (right == null) {
            return PyNotImplemented.INSTANCE;
        }
        PyObject made = Slots.call(self.getType(), new PyObject[0], null);
        PyDict body = PyDict.bodyOf(made);
        body.putAll(PyDict.bodyOf(self));
        body.putAll(right);
        return made;
    }

    /** {@code other | od}: the same union with the operands swapped. */
    private static PyObject orderedRor(PyObject[] args, String[] kwNames) {
        PyObject self = args[0];
        PyDict left = PyDict.bodyOf(args[1]);
        if (left == null) {
            return PyNotImplemented.INSTANCE;
        }
        PyObject made = Slots.call(self.getType(), new PyObject[0], null);
        PyDict body = PyDict.bodyOf(made);
        body.putAll(left);
        body.putAll(PyDict.bodyOf(self));
        return made;
    }

    /** {@code od |= other}: the entries are filed in place, keeping the class. */
    private static PyObject orderedIor(PyObject[] args, String[] kwNames) {
        PyDict right = PyDict.bodyOf(args[1]);
        if (right == null) {
            return PyNotImplemented.INSTANCE;
        }
        PyDict.bodyOf(args[0]).putAll(right);
        return args[0];
    }

    /**
     * {@code od.copy()}: a new dictionary of the same class, filled key by key.
     *
     * <p>The reference reads every value through {@code od[key]}, so a subclass's {@code __getitem__} is
     * part of the copy, and it re-checks {@code od_state} after each step: a key whose comparison clears
     * the dictionary raises instead of handing back a half copy (gh-148660). The instance dictionary is
     * copied too, which is what {@code copy.copy(od)} promises the attributes on it.
     */
    private static PyObject orderedCopy(PyObject[] args, String[] kwNames) {
        PyObject self = args[0];
        PyDict source = PyDict.bodyOf(self);
        PyObject made = Slots.call(self.getType(), new PyObject[0], null);
        PyDict target = PyDict.bodyOf(made);
        PyObject[] keys = source.getItems().keySet().toArray(new PyObject[0]);
        long state = source.orderedState();
        for (PyObject key : keys) {
            if (source.orderedState() != state) {
                throw Slots.runtimeError("OrderedDict mutated during iteration");
            }
            PyObject value = Slots.getItem(self, key);
            if (source.orderedState() != state) {
                throw Slots.runtimeError("OrderedDict mutated during iteration");
            }
            target.put(key, value);
            if (source.orderedState() != state) {
                throw Slots.runtimeError("OrderedDict mutated during iteration");
            }
        }
        return made;
    }

    /** {@code OrderedDict.fromkeys(iterable, value=None)}. */
    private static PyObject orderedFromKeys(PyObject[] args, String[] kwNames) {
        int positional = Arguments.positional(args, kwNames);
        if (positional < 2) {
            throw Slots.typeError("fromkeys() missing required argument 'iterable' (pos 1)");
        }
        PyObject value = positional >= 3 ? args[2] : keyword(args, kwNames, "value");
        if (value == null) {
            value = PyNone.INSTANCE;
        }
        PyObject made = Slots.call(args[0], new PyObject[0], null);
        PyDict body = PyDict.bodyOf(made);
        PyIterator items = Slots.iterator(args[1]);
        for (PyObject key = items.nextOrNull(); key != null; key = items.nextOrNull()) {
            body.put(key, value);
        }
        return made;
    }

    /** {@code od.__reduce__()}: the class, the instance state, and a cursor over the entries. */
    private static PyObject orderedReduce(PyObject[] args, String[] kwNames) {
        PyObject self = args[0];
        // `object.__getstate__` already answers `None`, the instance dictionary, or the
        // `(dict, slots)` pair a class with `__slots__` needs, which is what `copy.copy` restores.
        PyObject state = Slots.call(
                Slots.getAttr(self, "__getstate__"), new PyObject[0], null);
        return PyTuple.of(
                self.getType(),
                PyTuple.of(),
                state,
                PyNone.INSTANCE,
                PyDict.bodyOf(self).itemIterator());
    }

    /** {@code repr(od)}: {@code OrderedDict({...})}, or {@code OrderedDict()} when empty. */
    private static PyObject orderedRepr(PyObject[] args, String[] kwNames) {
        PyObject self = args[0];
        String name = self.getType().name();
        if (PyObject.enteringRepr(self)) {
            return PyStr.of("...");
        }
        try {
            PyDict body = PyDict.bodyOf(self);
            return PyStr.of(body.size() == 0 ? name + "()" : name + "(" + body.repr() + ")");
        } finally {
            PyObject.leavingRepr(self);
        }
    }

    /** The value behind a keyword in a native call, or null when the call did not give it. */
    private static PyObject keyword(PyObject[] args, String[] kwNames, String name) {
        if (kwNames == null) {
            return null;
        }
        int positional = Arguments.positional(args, kwNames);
        for (int i = 0; i < kwNames.length; i++) {
            if (name.equals(kwNames[i])) {
                return args[positional + i];
            }
        }
        return null;
    }

    /** {@code odict_iterator}: the keys, refused as soon as {@code od_state} has moved. */
    private static final class OrderedCursor extends PyIterator {

        private final PyDict source;
        private final long state;
        private int at;

        OrderedCursor(PyDict source) {
            super(ORDERED_ITERATOR);
            this.source = source;
            this.state = source.orderedState();
        }

        @Override
        public PyObject getAttr(String name) {
            return Members.find(this, name);
        }

        @Override
        public PyObject nextOrNull() {
            if (source.orderedState() != state) {
                throw Slots.runtimeError("OrderedDict mutated during iteration");
            }
            while (at < source.entryCount()) {
                PyObject[] slot = source.slotAt(at++);
                if (slot != null) {
                    return slot[0];
                }
            }
            return null;
        }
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
