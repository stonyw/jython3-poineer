package org.python.core;

/**
 * Python's {@code tuple}: a fixed array of values.
 *
 * Immutability is what lets a tuple be a dictionary key, and is why {@link #fill(int, PyObject)}
 * exists at all: the marshal reader needs to publish a tuple before its elements are known, and that
 * one window is the only time a tuple's contents are not final.
 *
 * <p>Not final, because {@link PyVersionInfo} is a tuple that reports a type of its own — the one way
 * CPython's named sequences exist, and the reason every operation below builds a {@code PyTuple} rather
 * than {@code getClass().cast(this)}: {@code version[:2]} is a plain tuple in CPython, and a slice that
 * kept the subtype would be a wrong answer rather than a stylistic one.
 */
public class PyTuple extends PyObject {

    public static final PyTuple EMPTY = new PyTuple(new PyObject[0]);

    private final PyObject[] items;

    /** The hash once it has been asked for, which is what CPython caches on a tuple. */
    private long cachedHash;

    /** Whether {@link #cachedHash} holds an answer; a tuple is hashed at most once. */
    private boolean hashCached;

    PyTuple(PyObject[] items, PyType kind) {
        super(kind);
        this.items = items;
    }

    private PyTuple(PyObject[] items) {
        this(items, PyType.TUPLE);
    }

    public static PyTuple of(PyObject... items) {
        return items.length == 0 ? EMPTY : new PyTuple(items.clone());
    }

    /**
     * A tuple of known length whose items arrive afterwards.
     *
     * A marshal stream may reference a tuple before its elements have been read — CPython's reader
     * registers the tuple object first and fills it in place — so a reader needs an instance to hand
     * out while it is still incomplete. Every index must be filled before the value can escape.
     */
    public static PyTuple filling(int length) {
        return length == 0 ? EMPTY : new PyTuple(new PyObject[length]);
    }

    public void fill(int index, PyObject value) {
        items[index] = value;
    }

    public int size() {
        return items.length;
    }

    public PyObject at(int index) {
        return items[index];
    }

    public PyObject[] getArray() {
        return items.clone();
    }

    /** The elements as an array, for the sequence protocol; a tuple is already one. */
    PyObject[] elements() {
        return items;
    }

    @Override
    public PyObject length() {
        return PyInt.of(items.length);
    }

    /** {@code t[i]} and {@code t[a:b:c]}. */
    @Override
    public PyObject getItem(PyObject key) {
        if (Slices.isSlice(key)) {
            return new PyTuple(Sequences.gather(items, Slices.of((PySlice) key, items.length)));
        }
        return items[Slices.index(key, () -> items.length, "tuple", "tuple index out of range")];
    }

    /** {@code a + b}, which is defined for a tuple and a tuple only. */
    @Override
    public PyObject binaryOp(BinaryOp op, PyObject other) {
        return baseBinaryOp(op, other);
    }

    @Override
    PyObject baseBinaryOp(BinaryOp op, PyObject other) {
        if (op == BinaryOp.ADD) {
            // The slot declines for anything that is not a tuple, so a right operand with `__radd__`
            // answers first; `Slots` quotes the concatenation refusal when both sides decline.
            if (!(other instanceof PyTuple t)) {
                return PyNotImplemented.INSTANCE;
            }
            PyObject[] joined = new PyObject[items.length + t.items.length];
            System.arraycopy(items, 0, joined, 0, items.length);
            System.arraycopy(t.items, 0, joined, items.length, t.items.length);
            return new PyTuple(joined);
        }
        if (op == BinaryOp.MUL) {
            // CPython's `tuple_repeat` hands back the same tuple for a count of one, but only for an
            // exact tuple: a subclass is repeated into a plain tuple and never returns itself.
            long times = Sequences.multiplier(other);
            if (times == 1 && getClass() == PyTuple.class) {
                return this;
            }
            PyObject[] repeated = Sequences.repeat(items, times);
            return repeated.length == 0 ? EMPTY : new PyTuple(repeated);
        }
        return PyNotImplemented.INSTANCE;
    }

    @Override
    public PyObject reflectedOp(BinaryOp op, PyObject other) {
        return op == BinaryOp.MUL ? binaryOp(op, other) : PyNotImplemented.INSTANCE;
    }

    @Override
    String concatenationName() {
        return "tuple";
    }

    @Override
    public PyObject contains(PyObject item) {
        // RichCompareBool's identity fast path first, then the item's `__eq__` with the target's as the
        // fallback — the same rule the list follows, so `(1,).__contains__(ALWAYS_EQ)` is true.
        for (PyObject candidate : items) {
            if (candidate == item || Slots.compareTrue(CompareOp.EQ, candidate, item)) {
                return PyBool.TRUE;
            }
        }
        return PyBool.FALSE;
    }

    @Override
    public PyObject iterator() {
        return SequenceIterators.of(this);
    }

    /**
     * Ordering, element by element with length as the tie-break — CPython's rule, and observable:
     * {@code (1, 2) < (1, 2, 0)} is true because the prefix is equal and the shorter comes first.
     *
     * <p>A foreign operand is declined rather than answered: {@code tuple_tp_richcompare} returns
     * {@code NULL, NULL} without an error when the other value is not a tuple, so {@code (1,).__eq__([1])}
     * is {@code NotImplemented} and the {@code ==} operator is left to fall back on identity.
     */
    @Override
    public PyObject richCompare(CompareOp cmp, PyObject other) {
        return baseCompare(cmp, other);
    }

    @Override
    PyObject baseCompare(CompareOp cmp, PyObject other) {
        return other instanceof PyTuple t
                ? Sequences.compare(cmp, items, t.items)
                : PyNotImplemented.INSTANCE;
    }

    @Override
    public PyObject getAttr(String name) {
        return Members.find(this, name);
    }

    /** {@code count} and {@code index}, the only two a tuple has, since nothing may change it. */
    private static final Members METHODS = Members.of(PyType.TUPLE)
            // Pickle's one argument: a tuple is rebuilt from the tuple it already is, which is why
            // {@code (1, 2).__getnewargs__()} is {@code ((1, 2),)} and not the two elements loose. The
            // entry is the one in either of these two tables whose text is a table with nothing after it,
            // so {@code __doc__} reads {@code None} in both — the sentence knife cuts and finds no prose.
            // A subclass is rebuilt from the plain tuple of its items: `tuple(m)` for a `tuple` subclass
            // answers a copy whose type is `tuple`, and handing the subclass over would make the pickle
            // rebuild the same value forever — `MyTuple([o])` keeping `o` whose state keeps the tuple.
            .addNoArgument("__getnewargs__", self -> {
                PyTuple tuple = (PyTuple) self;
                return PyTuple.of(tuple.getType() == PyType.TUPLE ? tuple : PyTuple.of(tuple.elements()));
            })
            .addOne("count", (self, item) ->
                    PyInt.of(Sequences.countOf(((PyTuple) self).items, item, 0, ((PyTuple) self).size())))
            .add("index", (self, args, kwNames) -> {
                Arguments.noKeywords("tuple.index()", kwNames);
                PyTuple tuple = (PyTuple) self;
                Arguments.between("index", args, kwNames, 1, 3);
                int found = Sequences.indexOf(
                        tuple.items,
                        args[0],
                        args.length > 1 ? Sequences.searchStart(args[1], tuple.size()) : 0,
                        args.length > 2 ? Sequences.indexStop(args[2], tuple.size()) : tuple.size());
                if (found < 0) {
                    throw Slots.valueError("tuple.index(x): x not in tuple");
                }
                return PyInt.of(found);
            })
            // The three sentences clinic files beside `tuple_methods`. Two of them are the sentences the
            // list's table files too: `tuple_count__doc__` and `tuple_index__doc__` are word for word the
            // two texts `PyList` files, because clinic wrote each type's table from the same argument
            // declaration. `__getnewargs__` is the row that says nothing but its table.
            .document(
                    "__getnewargs__",
                    "__getnewargs__($self, /)\n"
                            + "--\n"
                            + "\n")
            .document(
                    "index",
                    "index($self, value, start=0, stop=sys.maxsize, /)\n"
                            + "--\n"
                            + "\n"
                            + "Return first index of value.\n"
                            + "\n"
                            + "Raises ValueError if the value is not present.")
            .document(
                    "count",
                    "count($self, value, /)\n"
                            + "--\n"
                            + "\n"
                            + "Return number of occurrences of value.");

    @Override
    public long hash() {
        if (hashCached) {
            return cachedHash;
        }
        long[] lanes = new long[items.length];
        try {
            for (int i = 0; i < items.length; i++) {
                lanes[i] = items[i].hash();
            }
        } catch (StackOverflowError overflow) {
            // CPython hashes a tuple's items by C recursion and reports the overflow with the tuple in
            // the text; the JVM's overflow is the same event, so it names the same thing.
            throw PyRaise.raise(
                    ExceptionTypes.RECURSION_ERROR, "Stack overflow while hashing a tuple");
        }
        // CPython computes a tuple's hash once and answers every later question from the object, which
        // is what `test_lru_hash_only_once` measures: one cache lookup asks the same key three times.
        cachedHash = PyHash.tupleHash(lanes);
        hashCached = true;
        return cachedHash;
    }

    @Override
    public boolean eq(PyObject other) {
        if (!(other instanceof PyTuple t) || t.items.length != items.length) {
            return false;
        }
        for (int i = 0; i < items.length; i++) {
            // `PyObject_RichCompareBool` answers identity first, so a tuple holding a NaN compares equal
            // to itself even though the element is not equal to itself.
            if (items[i] != t.items[i] && !items[i].eq(t.items[i])) {
                return false;
            }
        }
        return true;
    }

    @Override
    public String repr() {
        if (enteringRepr(this)) {
            return "(...)";
        }
        try {
            StringBuilder out = new StringBuilder("(");
            for (int i = 0; i < items.length; i++) {
                if (i > 0) {
                    out.append(", ");
                }
                out.append(items[i].repr());
            }
            if (items.length == 1) {
                out.append(',');
            }
            return out.append(')').toString();
        } finally {
            leavingRepr(this);
        }
    }
}
