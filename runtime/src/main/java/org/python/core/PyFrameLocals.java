package org.python.core;

/**
 * {@code frame.f_locals} for a frame whose names live in slots: the reference's {@code FrameLocalsProxy}.
 *
 * <p>Since 3.13 the reference has answered a function frame's {@code f_locals} with a mapping that is a
 * window onto the frame rather than a copy of it. That is not a detail: a suspended generator's variables
 * are what a program rewrites to steer it — {@code g.gi_frame.f_locals['.0'] = iter(...)} replaces the
 * iterator a generator expression is looping over, and {@code frame.f_locals} captured before an
 * assignment sees the assignment afterwards. A copy cannot do either, so the frame stays reachable from
 * here and every read goes through its slots.
 *
 * <p>Names the code object has no slot for still need somewhere to live, because the reference accepts
 * them: writing {@code f_locals['zz']} on a frame without a {@code zz} stores it beside the locals and
 * lists it afterwards, while {@code del} refuses with {@code ValueError} for every name the code holds.
 * Both halves are reproduced here rather than refused, since a refusal would be a difference a program
 * can see.
 */
final class PyFrameLocals extends PyObject {

    /** The frame whose slots this window reads and writes. */
    private final Frame frame;

    /** Names a program wrote that the code object has no slot for, in write order. */
    private final PyDict extra = PyDict.empty();

    PyFrameLocals(Frame frame) {
        super(PyType.FRAME_LOCALS);
        this.frame = frame;
    }

    // --- the mapping protocol ------------------------------------------------------------

    @Override
    public PyObject length() {
        return PyInt.of(bound().size() + extra.size());
    }

    /**
     * {@code proxy[key]}: a slot's current value, or the name in the extras.
     *
     * <p>A missing name is reported in the reference's words, {@code local variable 'x' is not defined},
     * and a non-string key is simply not a local — it is either an extra or missing.
     */
    @Override
    public PyObject getItem(PyObject key) {
        int slot = slotOf(key);
        if (slot >= 0) {
            PyObject value = frame.localSlotValue(slot);
            if (value != null) {
                return value;
            }
        }
        PyObject value = extra.get(key);
        if (value != null) {
            return value;
        }
        throw Slots.keyError(PyStr.of("local variable '" + key.repr() + "' is not defined"));
    }

    /**
     * {@code proxy[key] = value}: a local becomes the value the generator will read next, a cell takes it
     * into its box so the closure sees it, and anything else is kept beside the locals.
     */
    @Override
    public PyObject setItem(PyObject key, PyObject value) {
        int slot = slotOf(key);
        if (slot >= 0) {
            frame.writeLocalSlot(slot, value);
        } else {
            extra.put(key, value);
        }
        return PyNone.INSTANCE;
    }

    /**
     * {@code del proxy[key]}: refused for a name the code holds, because a slot cannot be removed, and
     * answered for one kept in the extras.
     */
    @Override
    public PyObject delItem(PyObject key) {
        if (slotOf(key) >= 0) {
            throw Slots.valueError("cannot remove local variables from FrameLocalsProxy");
        }
        if (extra.remove(key) == null) {
            throw Slots.keyError(key);
        }
        return PyNone.INSTANCE;
    }

    @Override
    public PyObject contains(PyObject key) {
        int slot = slotOf(key);
        if (slot >= 0 && frame.localSlotValue(slot) != null) {
            return PyBool.TRUE;
        }
        return PyBool.of(extra.get(key) != null);
    }

    /** Keys in locals-plus order, then the extras, which is the order the reference lists them in. */
    @Override
    public PyObject iterator() {
        return names().iterator();
    }

    /** Guards a proxy that reaches itself through one of its values, which repr shows as `{...}`. */
    private boolean representing;

    /** {@code repr(proxy)} is a dict's, as {@code FrameLocalsProxy_repr} delegates to it. */
    @Override
    public String repr() {
        if (representing) {
            return "{...}";
        }
        representing = true;
        try {
            return snapshot().repr();
        } finally {
            representing = false;
        }
    }

    // --- members ------------------------------------------------------------------------

    @Override
    public PyObject getAttr(String name) {
        return Members.find(this, name);
    }

    private static final Members METHODS = Members.of(PyType.FRAME_LOCALS)
            .add("__getitem__", (self, args, kwNames) -> {
                noKeywords("__getitem__", kwNames);
                Arguments.exactly("__getitem__", args, kwNames, 1);
                return ((PyFrameLocals) self).getItem(args[0]);
            })
            .add("__setitem__", (self, args, kwNames) -> {
                noKeywords("__setitem__", kwNames);
                Arguments.exactly("__setitem__", args, kwNames, 2);
                return ((PyFrameLocals) self).setItem(args[0], args[1]);
            })
            .add("__delitem__", (self, args, kwNames) -> {
                noKeywords("__delitem__", kwNames);
                Arguments.exactly("__delitem__", args, kwNames, 1);
                return ((PyFrameLocals) self).delItem(args[0]);
            })
            .add("__contains__", (self, args, kwNames) -> {
                noKeywords("__contains__", kwNames);
                Arguments.exactly("__contains__", args, kwNames, 1);
                return ((PyFrameLocals) self).contains(args[0]);
            })
            .add("__len__", (self, args, kwNames) -> {
                noKeywords("__len__", kwNames);
                return ((PyFrameLocals) self).length();
            })
            .add("__iter__", (self, args, kwNames) -> {
                noKeywords("__iter__", kwNames);
                return ((PyFrameLocals) self).iterator();
            })
            .add("__reversed__", (self, args, kwNames) -> {
                noKeywords("__reversed__", kwNames);
                return ((PyFrameLocals) self).reversed();
            })
            .add("__sizeof__", (self, args, kwNames) -> PyInt.of(24))
            .add(
                    "get",
                    (self, args, kwNames) -> {
                        noKeywords("get", kwNames);
                        Arguments.between("get", args, kwNames, 1, 2);
                        PyFrameLocals proxy = (PyFrameLocals) self;
                        int slot = proxy.slotOf(args[0]);
                        PyObject found = slot >= 0 ? proxy.frame.localSlotValue(slot) : null;
                        if (found == null) {
                            found = proxy.extra.get(args[0]);
                        }
                        return found != null
                                ? found
                                : args.length > 1 ? args[1] : PyNone.INSTANCE;
                    })
            .add(
                    "update",
                    (self, args, kwNames) -> {
                        PyFrameLocals proxy = (PyFrameLocals) self;
                        PyDict merged = PyDict.empty();
                        merged.mergeFrom(args, kwNames, "update");
                        PyIterator entries = (PyIterator) merged.iterator();
                        for (PyObject key = entries.nextOrNull();
                                key != null;
                                key = entries.nextOrNull()) {
                            proxy.setItem(key, merged.getItem(key));
                        }
                        return PyNone.INSTANCE;
                    })
            .add(
                    "setdefault",
                    (self, args, kwNames) -> {
                        noKeywords("setdefault", kwNames);
                        Arguments.between("setdefault", args, kwNames, 1, 2);
                        PyFrameLocals proxy = (PyFrameLocals) self;
                        if (proxy.contains(args[0]) == PyBool.TRUE) {
                            return proxy.getItem(args[0]);
                        }
                        PyObject value = args.length > 1 ? args[1] : PyNone.INSTANCE;
                        proxy.setItem(args[0], value);
                        return value;
                    })
            .add(
                    "pop",
                    (self, args, kwNames) -> {
                        noKeywords("pop", kwNames);
                        Arguments.between("pop", args, kwNames, 1, 2);
                        PyFrameLocals proxy = (PyFrameLocals) self;
                        int slot = proxy.slotOf(args[0]);
                        if (slot >= 0 && proxy.frame.localSlotValue(slot) != null) {
                            throw Slots.valueError(
                                    "cannot remove local variables from FrameLocalsProxy");
                        }
                        PyObject removed = proxy.extra.remove(args[0]);
                        if (removed != null) {
                            return removed;
                        }
                        if (args.length > 1) {
                            return args[1];
                        }
                        throw Slots.keyError(args[0]);
                    })
            .add(
                    "__or__",
                    (self, args, kwNames) -> {
                        PyDict right = PyDict.bodyOf(args[0]);
                        if (right == null) {
                            return PyNotImplemented.INSTANCE;
                        }
                        PyDict made = ((PyFrameLocals) self).snapshot();
                        made.putAll(right);
                        return made;
                    })
            .add(
                    "__ror__",
                    (self, args, kwNames) -> {
                        PyDict left = PyDict.bodyOf(args[0]);
                        if (left == null) {
                            return PyNotImplemented.INSTANCE;
                        }
                        PyDict made = PyDict.empty();
                        made.putAll(left);
                        made.putAll(((PyFrameLocals) self).snapshot());
                        return made;
                    })
            .add(
                    "__ior__",
                    (self, args, kwNames) -> {
                        PyDict right = PyDict.bodyOf(args[0]);
                        if (right == null) {
                            return PyNotImplemented.INSTANCE;
                        }
                        PyFrameLocals proxy = (PyFrameLocals) self;
                        PyIterator entries = (PyIterator) right.iterator();
                        for (PyObject key = entries.nextOrNull();
                                key != null;
                                key = entries.nextOrNull()) {
                            proxy.setItem(key, right.getItem(key));
                        }
                        return proxy;
                    })
            .addNoArgument("keys", self -> ((PyFrameLocals) self).names())
            .addNoArgument("values", self -> DictViews.values(((PyFrameLocals) self).snapshot()))
            .addNoArgument("items", self -> DictViews.items(((PyFrameLocals) self).snapshot()))
            .addNoArgument("copy", self -> ((PyFrameLocals) self).snapshot());

    /** {@code FrameLocalsProxy(frame)}: the one constructor the reference exposes. */
    static PyObject construct(PyObject[] args, String[] kwNames) {
        if (kwNames != null && kwNames.length > 0) {
            throw Slots.typeError("FrameLocalsProxy() takes no keyword arguments");
        }
        if (args.length != 1) {
            throw Slots.typeError(
                    "FrameLocalsProxy() takes exactly one argument (%d given)", args.length);
        }
        if (!(args[0] instanceof PyFrame frame)) {
            throw Slots.typeError(
                    "FrameLocalsProxy() argument must be a frame, not %s",
                    Slots.argumentName(args[0]));
        }
        return new PyFrameLocals(frame.frame());
    }

    @Override
    public boolean eq(PyObject other) {
        return snapshot().eq(other);
    }

    @Override
    public PyObject binaryOp(BinaryOp op, PyObject other) {
        if (op != BinaryOp.OR) {
            return PyNotImplemented.INSTANCE;
        }
        PyDict right = PyDict.bodyOf(other);
        if (right == null) {
            return PyNotImplemented.INSTANCE;
        }
        PyDict made = snapshot();
        made.putAll(right);
        return made;
    }

    @Override
    public PyObject reflectedOp(BinaryOp op, PyObject other) {
        if (op != BinaryOp.OR) {
            return PyNotImplemented.INSTANCE;
        }
        PyDict left = PyDict.bodyOf(other);
        if (left == null) {
            return PyNotImplemented.INSTANCE;
        }
        PyDict made = PyDict.empty();
        made.putAll(left);
        made.putAll(snapshot());
        return made;
    }

    @Override
    public PyObject inplaceOp(BinaryOp op, PyObject other) {
        if (op != BinaryOp.OR) {
            return PyNotImplemented.INSTANCE;
        }
        PyDict right = PyDict.bodyOf(other);
        if (right == null) {
            return PyNotImplemented.INSTANCE;
        }
        PyIterator entries = (PyIterator) right.iterator();
        for (PyObject key = entries.nextOrNull(); key != null; key = entries.nextOrNull()) {
            setItem(key, right.getItem(key));
        }
        return this;
    }

    private PyObject reversed() {
        java.util.List<PyObject> keys = snapshotKeys();
        PyList listing = PyList.empty();
        for (int i = keys.size() - 1; i >= 0; i--) {
            listing.add(keys.get(i));
        }
        return listing;
    }

    // --- the frame's names ----------------------------------------------------------------

    /** The slot {@code key} names, or -1 when it is not a local of this code object. */
    private int slotOf(PyObject key) {
        // The reference matches any key by hash and equality, not only an exact str: an object that
        // hashes and compares equal to a local's name writes that local's slot.
        if (key instanceof PyStr name) {
            int slot = frame.localSlotIndex(name.getValue());
            if (slot >= 0) {
                return slot;
            }
        }
        int hash = key.hashCode();
        for (int i = 0; i < frame.localSlotCount(); i++) {
            PyStr name = frame.localSlotName(i);
            if (name != null && name.hashCode() == hash
                    && Slots.compareTrue(CompareOp.EQ, name, key)) {
                return i;
            }
        }
        return -1;
    }

    /** The bound locals in locals-plus order. */
    private PyDict bound() {
        PyDict names = PyDict.empty();
        if (frame.localsCleared()) {
            return names;
        }
        for (int i = 0; i < frame.localSlotCount(); i++) {
            PyObject value = frame.localSlotValue(i);
            if (value != null && !hidden(frame.localSlotName(i))) {
                names.put(frame.localSlotName(i), value);
            }
        }
        return names;
    }

    /** The bound locals followed by the extras, which is what every whole-mapping read walks. */
    private PyDict snapshot() {
        PyDict names = bound();
        PyIterator keys = (PyIterator) extra.iterator();
        for (PyObject key = keys.nextOrNull(); key != null; key = keys.nextOrNull()) {
            names.put(key, extra.getItem(key));
        }
        return names;
    }

    /** The names in the same order {@link #snapshot()} lists them. */
    private PyList names() {
        PyList listing = PyList.empty();
        for (PyObject key : snapshotKeys()) {
            listing.add(key);
        }
        return listing;
    }

    /**
     * Whether a slot is one of the compiler's hidden fast locals, which CPython keeps out of
     * {@code co_varnames} and {@code locals()}: the return temp of a {@code finally}, and the capture and
     * mapping-pattern temps of a {@code match}.
     */
    private static boolean hidden(PyStr name) {
        return name.getValue().startsWith(".native_");
    }

    private java.util.List<PyObject> snapshotKeys() {        java.util.List<PyObject> keys = new java.util.ArrayList<>();
        if (!frame.localsCleared()) {
            for (int i = 0; i < frame.localSlotCount(); i++) {
                if (frame.localSlotValue(i) != null && !hidden(frame.localSlotName(i))) {
                    keys.add(frame.localSlotName(i));
                }
            }
        }
        PyIterator extras = (PyIterator) extra.iterator();
        for (PyObject key = extras.nextOrNull(); key != null; key = extras.nextOrNull()) {
            keys.add(key);
        }
        return keys;
    }

    /** The refusal {@code get} files for a keyword argument it does not take. */
    private static void noKeywords(String name, String[] kwNames) {
        if (kwNames != null && kwNames.length > 0) {
            throw Slots.typeError(name + "() takes no keyword arguments");
        }
    }
}
