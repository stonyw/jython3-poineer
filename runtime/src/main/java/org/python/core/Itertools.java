package org.python.core;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

/**
 * {@code itertools}: the cursors the reference builds in {@code itertoolsmodule.c}, over the same iterable
 * protocol every other cursor here uses.
 *
 * <p>Only the ones whose whole state is a few fields are here. {@code groupby}, {@code combinations} and
 * {@code combinations_with_replacement} are not: they are nothing but a different walk of the same
 * protocol, and the plan files them under the same "missing C module" heading as the rest of the absent
 * surface. {@code tee} arrived with the M6-a generator slice, because {@code test_generators}' doctests
 * reach for it; {@code permutations} and {@code product} arrived with the M6-a verification slice,
 * because {@code tokenize} enumerates the string-prefix permutations at import.
 *
 * <p>Each type is filed under {@code itertools.name} so that {@code type(count(1)).__name__} and
 * {@code __module__} answer as in the reference. {@code count} and {@code repeat} print their state, as
 * theirs do; every other cursor prints the same {@code <itertools.name object at 0x...>} the reference
 * leaves to {@code object.__repr__}, which is why {@link Cursor} writes it once.
 */
final class Itertools {

    /** {@code chain.from_iterable}'s docstring, the one row {@code chain} has beyond the type itself. */
    private static final String FROM_ITERABLE_DOC =
            "chain.from_iterable(iterable) --> chain object\n"
                    + "\n"
                    + "Alternate chain() constructor taking a single iterable argument\n"
                    + "that evaluates lazily.";

    /** {@code chain}'s one method, which is what makes {@code chain.from_iterable} a class attribute. */
    private static final Members CHAIN_BOOK =
            Members.of(PyType.CHAIN)
                    .addClassNamed(
                            "from_iterable",
                            FROM_ITERABLE_DOC,
                            (type, args, kwNames) -> fromIterable(args, kwNames))
                    .addClassNamed("__class_getitem__", PyGenericAlias::classGetItem);

    /** {@code _tee}'s one method: {@code tee_copy}, which {@code copy.copy} reaches by name. */
    private static final Members TEE_BOOK =
            Members.of(PyType.TEE)
                    .addNoArgument("__copy__", self -> ((Tee) self).copy());

    private static final BigInteger ONE = BigInteger.ONE;

    private Itertools() {
    }

    /** Build the module, in the reference's own name order. */
    static PyModule newModule() {
        PyModule module = new PyModule("itertools");
        module.set("__doc__", PyStr.of("Functional tools for creating and using iterators."));
        PyRuntime.markBuiltIn(module, "itertools");
        module.set("count", PyType.COUNT);
        module.set("cycle", PyType.CYCLE);
        module.set("repeat", PyType.REPEAT);
        module.set("accumulate", PyType.ACCUMULATE);
        module.set("chain", PyType.CHAIN);
        module.set("compress", PyType.COMPRESS);
        module.set("dropwhile", PyType.DROPWHILE);
        module.set("filterfalse", PyType.FILTERFALSE);
        module.set("groupby", PyType.GROUPBY);
        module.set("islice", PyType.ISLICE);
        module.set("starmap", PyType.STAR_MAP);
        module.set("takewhile", PyType.TAKE_WHILE);
        module.set(
                "tee",
                new PyNativeFunction("tee", Itertools::tee)
                        .documented("Returns a tuple of n independent iterators."));
        module.set("zip_longest", PyType.ZIP_LONGEST);
        module.set("batched", PyType.BATCHED);
        module.set("pairwise", PyType.PAIRWISE);
        module.set("permutations", PyType.PERMUTATIONS);
        module.set("product", PyType.PRODUCT);
        module.set("combinations", PyType.COMBINATIONS);
        module.set("combinations_with_replacement", PyType.COMBINATIONS_WITH_REPLACEMENT);
        // The two internal names `test_itertools` imports: the group cursor `groupby` hands out, and
        // the cache type behind `tee`. `_tee` itself is callable, as `type(tee(x)[0])(y)` expects.
        module.set("_grouper", PyType.GROUPBY_GROUP);
        module.set("_tee", PyType.TEE);
        module.set("_tee_dataobject", PyType.TEE_DATA_OBJECT);
        return module;
    }

    /**
     * The {@code object.__repr__} every cursor keeps: the type's filed name, in hex, at its identity.
     *
     * <p>{@link PyObject}'s own version prints the bare name and a decimal address, which is right for a
     * builtin's {@code zip} and wrong for anything the reference files in a module.
     */
    abstract static class Cursor extends PyIterator {

        private PyDict dictionary;

        Cursor(PyType type) {
            super(type);
        }

        /** What a read answers for a value whose type is the built-in itself. */
        PyObject nativeRead(String name) {
            return Slots.DECLINED;
        }

        @Override
        public PyObject getAttr(String name) {
            if (getType() instanceof PyClass) {
                return SubclassValue.getAttr(this, dictionary, name);
            }
            return nativeRead(name);
        }

        @Override
        public PyObject setAttr(String name, PyObject value) {
            if (getType() instanceof PyClass) {
                return SubclassValue.setAttr(this, name, value);
            }
            return super.setAttr(name, value);
        }

        @Override
        public PyObject delAttr(String name) {
            if (getType() instanceof PyClass) {
                return SubclassValue.delAttr(this, name);
            }
            return super.delAttr(name);
        }

        @Override
        PyDict attributeStore() {
            if (dictionary == null) {
                dictionary = PyDict.empty();
            }
            return dictionary;
        }

        @Override
        void replaceAttributeStore(PyDict store) {
            dictionary = store;
        }

        @Override
        boolean filedByItsClass(String name) {
            return getType() instanceof PyClass && SubclassValue.filedByItsClass(getType(), name);
        }

        @Override
        public String repr() {
            return "<" + getType().filedName() + " object at 0x"
                    + Long.toHexString(System.identityHashCode(this)) + ">";
        }
    }

    /** The cursor as the class being instantiated, which is how a Python subclass of one is made. */
    static PyObject typed(Cursor made, PyType kind) {
        if (kind != made.getType()) {
            made.reassignedTo(kind);
        }
        return made;
    }

    /** {@code chain(...)}: an outer cursor of iterables, and whichever iterable it is walking now. */
    static final class Chain extends Cursor {
        private final PyIterator sources;
        private PyIterator current;

        Chain(PyObject iterables) {
            super(PyType.CHAIN);
            this.sources = Slots.iterator(iterables);
        }

        @Override
        public PyObject nextOrNull() {
            while (true) {
                if (current != null) {
                    PyObject item = current.nextOrNull();
                    if (item != null) {
                        return item;
                    }
                    current = null;
                }
                PyObject source = sources.nextOrNull();
                if (source == null) {
                    return null;
                }
                current = Slots.iterator(source);
            }
        }
    }

    /**
     * {@code chain(...)}, the entries of all the iterables in turn.
     *
     * <p>The whole argument list is one tuple walked by the same cursor {@code chain.from_iterable} walks
     * one iterable with, so {@code chain()} is a chain over nothing and ends immediately.
     */
    static PyObject chaining(PyType kind, PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("chain()", kwNames);
        return typed(new Chain(PyTuple.of(args)), kind);
    }

    /** {@code chain.from_iterable(iterable)}: the outer cursor is the argument itself. */
    static PyObject fromIterable(PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("from_iterable()", kwNames);
        Arguments.exactly("from_iterable", args, kwNames, 1);
        return new Chain(args[0]);
    }

    /**
     * {@code groupby(iterable, key=None)}: consecutive runs of one key, with a sub-cursor per run.
     *
     * <p>Both halves read one cursor, and the three fields mirror the reference's {@code currkey},
     * {@code currvalue} and {@code tgtkey}: {@code null} for {@code currkey} means "nothing read yet",
     * and {@code null} for {@code tgtkey} means "no group has been handed out". The first call therefore
     * yields the first group without ever comparing two keys, which is what lets a key class call
     * {@code next()} on its own group before the group has a name.
     */
    static final class GroupBy extends Cursor {
        private final PyObject keyfunc;
        private final PyIterator source;
        private PyObject currKey;
        private PyObject currValue;
        private PyObject tgtKey;
        private Grouper currGrouper;

        GroupBy(PyObject iterable, PyObject keyfunc) {
            super(PyType.GROUPBY);
            this.keyfunc = keyfunc;
            this.source = Slots.iterator(iterable);
        }

        private boolean sameKey(PyObject left, PyObject right) {
            return Slots.compareTrue(CompareOp.EQ, left, right);
        }

        /** Read one item and its key; false when the source ran out. */
        private boolean step() {
            PyObject item = source.nextOrNull();
            if (item == null) {
                return false;
            }
            // The key is computed before either field changes, as `groupby_step` does: a key function
            // that reads its own group must see the parent still holding "no value" and pull the next
            // item itself.
            PyObject newKey = keyfunc == null
                    ? item
                    : Slots.call(keyfunc, new PyObject[] {item}, null);
            currValue = item;
            currKey = newKey;
            return true;
        }

        @Override
        public PyObject nextOrNull() {
            currGrouper = null;
            for (;;) {
                if (currKey == null) {
                    // Nothing has been read: fall through to `step`.
                } else if (tgtKey == null) {
                    break;
                } else {
                    // A user-defined `__eq__` may re-enter this cursor and advance it, so the two keys
                    // being compared are read into locals first, as the reference's snapshots do.
                    PyObject tgtkey = tgtKey;
                    PyObject currkey = currKey;
                    if (!sameKey(tgtkey, currkey)) {
                        break;
                    }
                }
                if (!step()) {
                    return null;
                }
            }
            tgtKey = currKey;
            Grouper grouper = new Grouper(this, tgtKey);
            currGrouper = grouper;
            return PyTuple.of(currKey, grouper);
        }
    }

    /** {@code itertools._grouper}: the run handed out beside a key, reading the parent's cursor. */
    static final class Grouper extends PyIterator {
        private final GroupBy parent;
        private final PyObject tgtKey;

        Grouper(GroupBy parent, PyObject tgtKey) {
            super(PyType.GROUPBY_GROUP);
            this.parent = parent;
            this.tgtKey = tgtKey;
        }

        @Override
        public PyObject nextOrNull() {
            if (parent.currGrouper != this) {
                return null;
            }
            if (parent.currValue == null && !parent.step()) {
                return null;
            }
            // Snapshots again: `__eq__` may advance the parent while the two keys are compared.
            PyObject tgtkey = tgtKey;
            PyObject currkey = parent.currKey;
            if (!parent.sameKey(tgtkey, currkey)) {
                return null;
            }
            PyObject value = parent.currValue;
            parent.currValue = null;
            parent.currKey = null;
            return value;
        }
    }

    /** {@code groupby(iterable, key=None)}: the key argument is the only optional one. */
    static PyObject grouping(PyObject[] args, String[] kwNames) {
        PyObject[] values = Arguments.unpackKeywords(
                "groupby", args, kwNames, new String[] {"iterable", "key"}, 1, 2);
        PyObject key = values[1] == null || values[1] == PyNone.INSTANCE ? null : values[1];
        return new GroupBy(values[0], key);
    }

    /** {@code count(start=0, step=1, /)}: consecutive values, integral until one argument is not. */
    static final class Count extends Cursor {
        private final boolean general;
        private BigInteger integer;
        private final BigInteger integerStep;
        private PyObject current;
        private final PyObject step;

        Count(PyObject start, PyObject step) {
            super(PyType.COUNT);
            this.step = step;
            if (!Numbers.isNumber(start) || !Numbers.isNumber(step)) {
                throw Slots.typeError("a number is required");
            }
            BigInteger from = Numbers.asInteger(start);
            BigInteger by = Numbers.asInteger(step);
            if (from != null && by != null) {
                general = false;
                integer = from;
                integerStep = by;
            } else {
                // `count` keeps the start object and adds with the number protocol, so the first value is
                // the start itself — `count(10, 2.5)` yields the integer 10 — and a complex, a `Decimal`
                // or a `Fraction` steps as `start + step` would and keeps its type.
                general = true;
                integer = BigInteger.ZERO;
                integerStep = BigInteger.ZERO;
                current = start;
            }
        }

        @Override
        public PyObject nextOrNull() {
            if (general) {
                PyObject value = current;
                current = Slots.binary(BinaryOp.ADD, current, step);
                return value;
            }
            BigInteger value = integer;
            integer = integer.add(integerStep);
            return PyInt.of(value);
        }

        @Override
        public String repr() {
            // `count_repr` leaves the step out only when it is the integer 1 itself: a float `1.0` is
            // shown, while `True` is an `int` and is not.
            PyObject shown = general ? current : PyInt.of(integer);
            BigInteger stepInteger = Numbers.asInteger(step);
            boolean unit = stepInteger != null && stepInteger.equals(ONE);
            return "count(" + shown.repr() + (unit ? "" : ", " + step.repr()) + ")";
        }
    }

    /** {@code count('start=', 'step=', /)}: the two arguments, both optional and both by keyword too. */
    static PyObject counting(PyObject[] args, String[] kwNames) {
        Arguments.atMostQualified("count", args, kwNames, 2);
        PyObject[] values = Arguments.fill(
                "count",
                args,
                kwNames,
                new String[] {"start", "step"},
                new PyObject[] {null, null});
        return new Count(
                values[0] != null ? values[0] : PyInt.of(0),
                values[1] != null ? values[1] : PyInt.of(1));
    }

    /** {@code repeat(object[, times])}: the same value, a counted number of times or forever. */
    static final class Repeat extends Cursor {
        private final PyObject value;
        private BigInteger remaining;
        private final PyObject times;

        Repeat(PyObject value, PyObject times) {
            super(PyType.REPEAT);
            this.value = value;
            this.times = times;
            BigInteger count = times == null ? null : Numbers.asIndex(times);
            // `repeat_new` keeps a negative count as nought, which is why `repeat('a', -1)` shows 0.
            this.remaining = count != null && count.signum() < 0 ? BigInteger.ZERO : count;
        }

        @Override
        public PyObject nextOrNull() {
            if (remaining == null) {
                return value;
            }
            if (remaining.signum() <= 0) {
                return null;
            }
            remaining = remaining.subtract(ONE);
            return value;
        }

        @Override
        public String repr() {
            // `repeat_repr` shows the count still to come, so a consumed repeat reads `repeat(x, 0)`.
            return "repeat(" + value.repr() + (remaining == null ? "" : ", " + remaining) + ")";
        }

        /** {@code repeat_length_hint}: the remaining count, or the refusal an endless repeat makes. */
        PyObject hint() {
            if (remaining == null) {
                throw Slots.typeError("len() of unsized object");
            }
            return PyInt.of(remaining);
        }
    }

    /** {@code repeat(object, times=None)}: both parameter names are usable as keywords. */
    static PyObject repeating(PyType kind, PyObject[] args, String[] kwNames) {
        Arguments.atMostQualified("repeat", args, kwNames, 2);
        PyObject[] values = Arguments.fill(
                "repeat",
                args,
                kwNames,
                new String[] {"object", "times"},
                new PyObject[] {null, PyNone.INSTANCE});
        Arguments.required("repeat", new String[] {"object", "times"}, values, 0);
        return typed(
                new Repeat(values[0], values[1] == PyNone.INSTANCE ? null : values[1]), kind);
    }

    /** {@code cycle(iterable)}: the source saved as it is read, then replayed from the start forever. */
    static final class Cycle extends Cursor {
        private final PyIterator source;
        private final List<PyObject> saved = new ArrayList<>();
        private boolean savedOut;
        private int at;

        Cycle(PyObject iterable) {
            super(PyType.CYCLE);
            this.source = Slots.iterator(iterable);
        }

        @Override
        public PyObject nextOrNull() {
            if (!savedOut) {
                PyObject item = source.nextOrNull();
                if (item != null) {
                    saved.add(item);
                    return item;
                }
                savedOut = true;
                at = 0;
            }
            if (saved.isEmpty()) {
                return null;
            }
            PyObject item = saved.get(at);
            at = (at + 1) % saved.size();
            return item;
        }
    }

    /** {@code cycle(iterable, /)}: one positional argument, and no keyword. */
    static PyObject cycling(PyType kind, PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("cycle()", kwNames);
        Arguments.exactly("cycle", args, kwNames, 1);
        return typed(new Cycle(args[0]), kind);
    }

    /** {@code islice(iterable, stop[, step])}: the indices already validated, walked as a slice does. */
    static final class Islice extends Cursor {
        // Not final: an exhausted islice drops the wrapped iterator, as the reference's
        // `islice_next` does, so a program holding only the slice does not keep the source alive.
        private PyIterator source;
        private final BigInteger stop;
        private final BigInteger step;
        private BigInteger index = BigInteger.ZERO;
        private BigInteger next = BigInteger.ZERO;

        Islice(PyObject iterable, BigInteger start, BigInteger stop, BigInteger step) {
            super(PyType.ISLICE);
            this.source = Slots.iterator(iterable);
            this.stop = stop;
            this.step = step;
            this.next = start;
        }

        @Override
        public PyObject nextOrNull() {
            if (source == null) {
                return null;
            }
            // The skip runs before the stop is consulted: `islice(it, 3, 3)` still consumes three, and
            // `islice(it, 5, 3)` five, which is what the reference leaves the wrapped iterator at.
            while (index.compareTo(next) < 0) {
                if (source.nextOrNull() == null) {
                    return exhausted();
                }
                index = index.add(ONE);
            }
            if (stop != null && index.compareTo(stop) >= 0) {
                return exhausted();
            }
            PyObject item = source.nextOrNull();
            if (item == null) {
                return exhausted();
            }
            index = index.add(ONE);
            BigInteger before = next;
            next = next.add(step);
            // `islice_next` pulls the next index back to the stop when the step has overshot it (or the
            // signed addition wrapped), so a later call skips at most up to the stop and no further.
            if (next.compareTo(before) < 0 || (stop != null && next.compareTo(stop) > 0)) {
                next = stop;
            }
            return item;
        }

        /** The end of the slice: hand the source back and remember that there is nothing more. */
        private PyObject exhausted() {
            source = null;
            return null;
        }
    }

    /**
     * {@code islice(iterable, stop)} or {@code islice(iterable, start, stop[, step])}, positionally only.
     *
     * <p>A {@code None} is the same as leaving the argument out; a non-integer is not a {@code TypeError}
     * about the value but a {@code ValueError} about the argument, in the four sentences the reference
     * writes, because that is what {@code islice} itself says after its own conversion fails.
     */
    static PyObject slicing(PyType kind, PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("islice()", kwNames);
        Arguments.between("islice", args, kwNames, 2, 4);
        BigInteger start;
        BigInteger stop;
        BigInteger step = ONE;
        if (args.length == 2) {
            start = BigInteger.ZERO;
            stop = bound(args[1], "Stop argument for islice() must be None or an integer:"
                    + " 0 <= x <= sys.maxsize.", true);
        } else {
            start = bound(args[1], "Indices for islice() must be None or an integer:"
                    + " 0 <= x <= sys.maxsize.", false);
            stop = bound(args[2], "Stop argument for islice() must be None or an integer:"
                    + " 0 <= x <= sys.maxsize.", true);
            if (args.length > 3) {
                // A `None` step is the same as leaving it out, so it means one and never the refusal.
                step = args[3] == PyNone.INSTANCE
                        ? ONE
                        : bound(args[3], "Step for islice() must be a positive integer or None.",
                                false);
                if (step.signum() <= 0) {
                    throw Slots.valueError(
                            "Step for islice() must be a positive integer or None.");
                }
            }
        }
        return typed(
                new Islice(args[0], start == null ? BigInteger.ZERO : start, stop, step), kind);
    }

    /** One of islice's three counts: {@code None}, a non-negative integer, or the sentence naming it. */
    private static BigInteger bound(PyObject value, String refusal, boolean optional) {
        if (value == PyNone.INSTANCE) {
            return optional ? null : BigInteger.ZERO;
        }
        BigInteger number = Numbers.asInteger(value);
        if (number == null) {
            try {
                number = Numbers.asIndex(value);
            } catch (PyRaise notAnIndex) {
                throw Slots.valueError(refusal);
            }
        }
        if (number.signum() < 0) {
            throw Slots.valueError(refusal);
        }
        return number;
    }

    /** {@code accumulate(iterable, func=None, *, initial=None)}: running totals, added or folded. */
    static final class Accumulate extends Cursor {
        private final PyIterator source;
        private final PyObject function;
        private final boolean hasInitial;
        private PyObject total;
        private boolean started;

        Accumulate(PyObject iterable, PyObject function, PyObject initial, boolean hasInitial) {
            super(PyType.ACCUMULATE);
            this.source = Slots.iterator(iterable);
            this.function = function == PyNone.INSTANCE ? null : function;
            this.hasInitial = hasInitial;
            this.total = initial;
        }

        @Override
        public PyObject nextOrNull() {
            if (!started) {
                started = true;
                if (hasInitial) {
                    return total;
                }
                total = source.nextOrNull();
                return total;
            }
            PyObject item = source.nextOrNull();
            if (item == null) {
                return null;
            }
            total = function == null
                    ? Slots.binary(BinaryOp.ADD, total, item)
                    : Slots.call(function, new PyObject[] {total, item}, null);
            return total;
        }
    }

    /**
     * {@code accumulate(iterable, func=None, *, initial=None)}: the one cursor here with a keyword-only
     * parameter, which is why the names are read by hand rather than through {@link Arguments#fill}.
     */
    static PyObject accumulating(PyObject[] args, String[] kwNames) {
        int positional = Arguments.positional(args, kwNames);
        if (positional > 2) {
            throw Slots.typeError(
                    "accumulate() takes at most 2 positional arguments (%d given)", positional);
        }
        PyObject iterable = positional > 0 ? args[0] : null;
        PyObject function = positional > 1 ? args[1] : PyNone.INSTANCE;
        PyObject initial = PyNone.INSTANCE;
        boolean hasInitial = false;
        if (kwNames != null) {
            for (int i = 0; i < kwNames.length; i++) {
                PyObject value = args[positional + i];
                switch (kwNames[i]) {
                    case "iterable" -> iterable = value;
                    case "func" -> function = value;
                    case "initial" -> {
                        initial = value;
                        // `initial=None` is the default's sentinel, which means there is no initial.
                        hasInitial = value != PyNone.INSTANCE;
                    }
                    default -> throw Slots.typeError(
                            "accumulate() got an unexpected keyword argument '%s'", kwNames[i]);
                }
            }
        }
        if (iterable == null) {
            throw Slots.typeError(
                    "accumulate() missing required argument 'iterable' (pos 1)");
        }
        return new Accumulate(iterable, function, initial, hasInitial);
    }

    /** {@code pairwise(iterable)}: each item with the one before it, held in one field. */
    static final class PairWise extends Cursor {
        private final PyIterator source;
        private PyObject previous;
        private boolean exhausted;

        PairWise(PyObject iterable) {
            super(PyType.PAIRWISE);
            this.source = Slots.iterator(iterable);
        }

        @Override
        public PyObject nextOrNull() {
            if (exhausted) {
                return null;
            }
            // `previous == null` is the not-primed flag, not a separate boolean: a re-entrant call
            // from inside `source.__next__` primes this same cursor, and the answer it gave is what
            // this call must use — reading the field back would pick up what that call stored last.
            PyObject old;
            if (previous == null) {
                old = source.nextOrNull();
                previous = old;
                if (old == null) {
                    exhausted = true;
                    return null;
                }
            } else {
                old = previous;
            }
            PyObject item = source.nextOrNull();
            if (item == null) {
                exhausted = true;
                previous = null;
                return null;
            }
            PyTuple pair = PyTuple.of(old, item);
            previous = item;
            return pair;
        }
    }

    /** {@code pairwise(iterable, /)}: one positional argument. */
    static PyObject pairing(PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("pairwise()", kwNames);
        Arguments.exactly("pairwise", args, kwNames, 1);
        return new PairWise(args[0]);
    }

    /** {@code batched(iterable, n, *, strict=False)}: tuples of up to {@code n}, the last one short. */
    static final class Batched extends Cursor {
        private final PyIterator source;
        private final int size;
        private final boolean strict;
        private boolean done;

        Batched(PyObject iterable, int size, boolean strict) {
            super(PyType.BATCHED);
            this.source = Slots.iterator(iterable);
            this.size = size;
            this.strict = strict;
        }

        @Override
        public PyObject nextOrNull() {
            if (done) {
                return null;
            }
            List<PyObject> batch = new ArrayList<>(size);
            for (int i = 0; i < size; i++) {
                PyObject item = source.nextOrNull();
                if (item == null) {
                    done = true;
                    break;
                }
                batch.add(item);
            }
            if (batch.isEmpty()) {
                return null;
            }
            if (strict && batch.size() < size) {
                throw Slots.valueError("batched(): incomplete batch");
            }
            return PyTuple.of(batch.toArray(new PyObject[0]));
        }
    }

    /** {@code batched(iterable, n, *, strict=False)}: two positional arguments and one keyword. */
    static PyObject batching(PyObject[] args, String[] kwNames) {
        int positional = Arguments.positional(args, kwNames);
        if (positional > 2) {
            throw Slots.typeError(
                    "batched() takes exactly 2 positional arguments (%d given)", positional);
        }
        if (positional < 1) {
            throw Slots.typeError(
                    "batched() missing required argument 'iterable' (pos 1)");
        }
        PyObject count = positional > 1 ? args[1] : null;
        PyObject strict = PyNone.INSTANCE;
        if (kwNames != null) {
            for (int i = 0; i < kwNames.length; i++) {
                PyObject value = args[positional + i];
                switch (kwNames[i]) {
                    case "n" -> count = value;
                    case "strict" -> strict = value;
                    default -> throw Slots.typeError(
                            "batched() got an unexpected keyword argument '%s'", kwNames[i]);
                }
            }
        }
        if (count == null) {
            throw Slots.typeError("batched() missing required argument 'n' (pos 2)");
        }
        BigInteger size = Numbers.asIndex(count);
        if (size.signum() <= 0) {
            throw Slots.valueError("n must be at least one");
        }
        if (size.compareTo(BigInteger.valueOf(Integer.MAX_VALUE)) > 0) {
            throw Slots.valueError("n must be at least one");
        }
        return new Batched(args[0], size.intValue(), Slots.truth(strict));
    }

    /** {@code compress(data, selectors)}: the data items whose selector is true, both walked together. */
    static final class Compress extends Cursor {
        private final PyIterator data;
        private final PyIterator selectors;

        Compress(PyObject data, PyObject selectors) {
            super(PyType.COMPRESS);
            this.data = Slots.iterator(data);
            this.selectors = Slots.iterator(selectors);
        }

        @Override
        public PyObject nextOrNull() {
            while (true) {
                PyObject item = data.nextOrNull();
                if (item == null) {
                    return null;
                }
                PyObject selector = selectors.nextOrNull();
                if (selector == null) {
                    return null;
                }
                if (Slots.truth(selector)) {
                    return item;
                }
            }
        }
    }

    /** {@code compress(data, selectors, /)}: two positional arguments. */
    static PyObject compressing(PyType kind, PyObject[] args, String[] kwNames) {
        Arguments.atMostQualified("compress", args, kwNames, 2);
        PyObject[] values = Arguments.fill(
                "compress",
                args,
                kwNames,
                new String[] {"data", "selectors"},
                new PyObject[] {null, null});
        if (values[0] == null) {
            throw Slots.typeError("compress() missing required argument 'data' (pos 1)");
        }
        if (values[1] == null) {
            throw Slots.typeError("compress() missing required argument 'selectors' (pos 2)");
        }
        return typed(new Compress(values[0], values[1]), kind);
    }

    /** {@code dropwhile(predicate, iterable)}: the head the predicate takes, then everything. */
    static final class DropWhile extends Cursor {
        private final PyObject predicate;
        private final PyIterator source;
        private boolean dropping = true;

        DropWhile(PyObject predicate, PyObject iterable) {
            super(PyType.DROPWHILE);
            this.predicate = predicate;
            this.source = Slots.iterator(iterable);
        }

        @Override
        public PyObject nextOrNull() {
            if (!dropping) {
                return source.nextOrNull();
            }
            while (true) {
                PyObject item = source.nextOrNull();
                if (item == null) {
                    return null;
                }
                if (!Slots.truth(Slots.call(predicate, new PyObject[] {item}, null))) {
                    dropping = false;
                    return item;
                }
            }
        }
    }

    /** {@code dropwhile(predicate, iterable, /)}: two positional arguments. */
    static PyObject dropping(PyType kind, PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("dropwhile()", kwNames);
        Arguments.exactly("dropwhile", args, kwNames, 2);
        return typed(new DropWhile(args[0], args[1]), kind);
    }

    /** {@code filterfalse(function, iterable)}: the items the predicate rejects, or the false ones. */
    static final class FilterFalse extends Cursor {
        private final PyObject predicate;
        private final PyIterator source;

        FilterFalse(PyObject predicate, PyObject iterable) {
            super(PyType.FILTERFALSE);
            this.predicate = predicate == PyNone.INSTANCE ? null : predicate;
            this.source = Slots.iterator(iterable);
        }

        @Override
        public PyObject nextOrNull() {
            while (true) {
                PyObject item = source.nextOrNull();
                if (item == null) {
                    return null;
                }
                boolean truth = predicate == null
                        ? Slots.truth(item)
                        : Slots.truth(Slots.call(predicate, new PyObject[] {item}, null));
                if (!truth) {
                    return item;
                }
            }
        }
    }

    /** {@code filterfalse(function, iterable, /)}: two positional arguments. */
    static PyObject filteringFalse(PyType kind, PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("filterfalse()", kwNames);
        Arguments.exactly("filterfalse", args, kwNames, 2);
        return typed(new FilterFalse(args[0], args[1]), kind);
    }

    /** {@code takewhile(predicate, iterable)}: the head the predicate takes, then nothing. */
    static final class TakeWhile extends Cursor {
        private final PyObject predicate;
        private final PyIterator source;
        private boolean done;

        TakeWhile(PyObject predicate, PyObject iterable) {
            super(PyType.TAKE_WHILE);
            this.predicate = predicate;
            this.source = Slots.iterator(iterable);
        }

        @Override
        public PyObject nextOrNull() {
            if (done) {
                return null;
            }
            PyObject item = source.nextOrNull();
            if (item == null) {
                done = true;
                return null;
            }
            if (!Slots.truth(Slots.call(predicate, new PyObject[] {item}, null))) {
                done = true;
                return null;
            }
            return item;
        }
    }

    /** {@code takewhile(predicate, iterable, /)}: two positional arguments. */
    static PyObject taking(PyType kind, PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("takewhile()", kwNames);
        Arguments.exactly("takewhile", args, kwNames, 2);
        return typed(new TakeWhile(args[0], args[1]), kind);
    }

    /** {@code starmap(function, iterable)}: the function called with each item unpacked. */
    static final class StarMap extends Cursor {
        private final PyObject function;
        private final PyIterator source;

        StarMap(PyObject function, PyObject iterable) {
            super(PyType.STAR_MAP);
            this.function = function;
            this.source = Slots.iterator(iterable);
        }

        @Override
        public PyObject nextOrNull() {
            PyObject item = source.nextOrNull();
            if (item == null) {
                return null;
            }
            List<PyObject> arguments = new ArrayList<>();
            PyIterator parts = Slots.iterator(item);
            PyObject part;
            while ((part = parts.nextOrNull()) != null) {
                arguments.add(part);
            }
            return Slots.call(function, arguments.toArray(new PyObject[0]), null);
        }
    }

    /** {@code starmap(function, iterable, /)}: two positional arguments. */
    static PyObject starMapping(PyType kind, PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("starmap()", kwNames);
        Arguments.exactly("starmap", args, kwNames, 2);
        return typed(new StarMap(args[0], args[1]), kind);
    }

    /** {@code zip_longest(*iterables, fillvalue=None)}: the sources kept beside the fill value. */
    static final class ZipLongest extends Cursor {
        private final PyIterator[] sources;
        private final PyObject fillValue;
        private boolean done;

        ZipLongest(PyObject[] iterables, PyObject fillValue) {
            super(PyType.ZIP_LONGEST);
            this.fillValue = fillValue;
            this.sources = new PyIterator[iterables.length];
            for (int i = 0; i < iterables.length; i++) {
                sources[i] = Slots.iterator(iterables[i]);
            }
        }

        @Override
        public PyObject nextOrNull() {
            if (done) {
                return null;
            }
            PyObject[] row = new PyObject[sources.length];
            boolean any = false;
            for (int i = 0; i < sources.length; i++) {
                PyObject item = sources[i] == null ? null : sources[i].nextOrNull();
                if (item == null) {
                    sources[i] = null;
                    row[i] = fillValue;
                } else {
                    row[i] = item;
                    any = true;
                }
            }
            if (!any) {
                done = true;
                return null;
            }
            return PyTuple.of(row);
        }
    }

    /** {@code zip_longest(*iterables, fillvalue=None)}: any number of sources, one keyword. */
    static PyObject zipLongest(PyObject[] args, String[] kwNames) {
        PyObject fillValue = PyNone.INSTANCE;
        int positional = Arguments.positional(args, kwNames);
        if (kwNames != null) {
            for (int i = 0; i < kwNames.length; i++) {
                if (!kwNames[i].equals("fillvalue")) {
                    throw Slots.typeError(
                            "zip_longest() got an unexpected keyword argument '%s'", kwNames[i]);
                }
                fillValue = args[positional + i];
            }
        }
        PyObject[] iterables = new PyObject[positional];
        System.arraycopy(args, 0, iterables, 0, positional);
        return new ZipLongest(iterables, fillValue);
    }

    /** The items of an iterable, read once: the pool the two combinatorial cursors index into. */
    private static PyObject[] drain(PyObject iterable) {
        List<PyObject> items = new ArrayList<>();
        PyIterator source = Slots.iterator(iterable);
        PyObject item;
        while ((item = source.nextOrNull()) != null) {
            items.add(item);
        }
        return items.toArray(new PyObject[0]);
    }

    /**
     * {@code permutations(iterable, r=None)}: the pool kept, and the index rotations the reference cycles.
     *
     * <p>This is {@code itertoolsmodule.c}'s own algorithm, {@code cycles} and all, so the order is the
     * documented one — every arrangement of the first {@code r} indices before the prefix advances.
     */
    static final class Permutations extends Cursor {
        private final PyObject[] pool;
        private final int r;
        private final int[] indices;
        private final int[] cycles;
        private boolean first = true;
        private boolean done;

        Permutations(PyObject iterable, BigInteger requested) {
            super(PyType.PERMUTATIONS);
            this.pool = drain(iterable);
            if (requested == null) {
                this.r = pool.length;
            } else if (requested.compareTo(BigInteger.valueOf(pool.length)) > 0) {
                // Any r past the pool is an empty result, and keeping the count as n + 1 says so
                // without sizing an array by a number the caller chose.
                this.r = pool.length + 1;
            } else {
                this.r = requested.intValue();
            }
            this.indices = new int[pool.length];
            for (int i = 0; i < indices.length; i++) {
                indices[i] = i;
            }
            this.cycles = new int[Math.max(r, 0)];
            for (int i = 0; i < cycles.length; i++) {
                cycles[i] = pool.length - i;
            }
        }

        @Override
        public PyObject nextOrNull() {
            if (done) {
                return null;
            }
            if (first) {
                first = false;
                if (r > pool.length) {
                    done = true;
                    return null;
                }
                return row();
            }
            for (int i = r - 1; i >= 0; i--) {
                if (--cycles[i] == 0) {
                    int head = indices[i];
                    System.arraycopy(indices, i + 1, indices, i, pool.length - i - 1);
                    indices[pool.length - 1] = head;
                    cycles[i] = pool.length - i;
                } else {
                    int other = pool.length - cycles[i];
                    int swap = indices[i];
                    indices[i] = indices[other];
                    indices[other] = swap;
                    return row();
                }
            }
            done = true;
            return null;
        }

        private PyObject row() {
            PyObject[] items = new PyObject[r];
            for (int i = 0; i < r; i++) {
                items[i] = pool[indices[i]];
            }
            return PyTuple.of(items);
        }
    }

    /** {@code permutations(iterable, r=None)}: the pool is built here, so an iterator is too. */
    static PyObject permuting(PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("permutations()", kwNames);
        Arguments.between("permutations", args, kwNames, 1, 2);
        BigInteger r = null;
        if (args.length == 2 && args[1] != PyNone.INSTANCE) {
            r = Numbers.asIndex(args[1]);
            if (r.signum() < 0) {
                throw Slots.valueError("r must be non-negative");
            }
        }
        return new Permutations(args[0], r);
    }

    /** {@code product(*iterables, repeat=1)}: every pool kept, and an odometer reading one index each. */
    static final class Product extends Cursor {
        private final PyObject[][] pools;
        private final int[] indices;
        private boolean first = true;
        private boolean done;

        Product(PyObject[] iterables, int repeat) {
            super(PyType.PRODUCT);
            this.pools = new PyObject[iterables.length * repeat][];
            for (int i = 0; i < pools.length; i++) {
                pools[i] = drain(iterables[i % iterables.length]);
                if (pools[i].length == 0) {
                    done = true;
                }
            }
            this.indices = new int[pools.length];
        }

        @Override
        public PyObject nextOrNull() {
            if (done) {
                return null;
            }
            if (first) {
                first = false;
                return row();
            }
            for (int i = pools.length - 1; i >= 0; i--) {
                if (++indices[i] < pools[i].length) {
                    return row();
                }
                indices[i] = 0;
            }
            done = true;
            return null;
        }

        private PyObject row() {
            PyObject[] items = new PyObject[pools.length];
            for (int i = 0; i < pools.length; i++) {
                items[i] = pools[i][indices[i]];
            }
            return PyTuple.of(items);
        }
    }

    /** {@code combinations(iterable, r)}: the pool kept, and the lexicographic index walk of the C module. */
    static final class Combinations extends Cursor {
        private final PyObject[] pool;
        private final int r;
        private final int[] indices;
        private boolean first = true;
        private boolean done;

        Combinations(PyObject iterable, int r) {
            super(PyType.COMBINATIONS);
            this.pool = drain(iterable);
            // Any r past the pool is an empty result; clamping keeps a caller's number out of the
            // array bound the walk would otherwise size.
            this.r = Math.min(r, pool.length + 1);
            this.indices = new int[this.r];
            for (int i = 0; i < this.r; i++) {
                indices[i] = i;
            }
            this.done = this.r > pool.length;
        }

        @Override
        public PyObject nextOrNull() {
            if (done) {
                return null;
            }
            if (first) {
                first = false;
                return row();
            }
            int last = r - 1;
            int i = last;
            while (i >= 0 && indices[i] == i + pool.length - r) {
                i--;
            }
            if (i < 0) {
                done = true;
                return null;
            }
            indices[i]++;
            for (int j = i + 1; j < r; j++) {
                indices[j] = indices[j - 1] + 1;
            }
            return row();
        }

        private PyObject row() {
            PyObject[] items = new PyObject[r];
            for (int i = 0; i < r; i++) {
                items[i] = pool[indices[i]];
            }
            return PyTuple.of(items);
        }
    }

    /**
     * {@code combinations(iterable, r)}: both parameters may be passed by keyword, as the reference's
     * clinic signature allows.
     */
    static PyObject combining(PyObject[] args, String[] kwNames) {
        PyObject[] values = Arguments.unpackKeywords(
                "combinations", args, kwNames, new String[] {"iterable", "r"}, 1, 2);
        Arguments.required("combinations", new String[] {"iterable", "r"}, values, 1);
        return new Combinations(values[0], countOf(values[1]));
    }

    /**
     * {@code combinations_with_replacement(iterable, r)}: the same walk over multisets, where an index
     * may repeat and the repairs after an increment copy the new value to the right.
     */
    static final class CombinationsWithReplacement extends Cursor {
        private final PyObject[] pool;
        private final int r;
        private final int[] indices;
        private boolean first = true;
        private boolean done;

        CombinationsWithReplacement(PyObject iterable, int r) {
            super(PyType.COMBINATIONS_WITH_REPLACEMENT);
            this.pool = drain(iterable);
            this.r = r;
            this.indices = new int[r];
            this.done = r > 0 && pool.length == 0;
        }

        @Override
        public PyObject nextOrNull() {
            if (done) {
                return null;
            }
            if (first) {
                first = false;
                return row();
            }
            int i = r - 1;
            while (i >= 0 && indices[i] == pool.length - 1) {
                i--;
            }
            if (i < 0) {
                done = true;
                return null;
            }
            indices[i]++;
            for (int j = i + 1; j < r; j++) {
                indices[j] = indices[i];
            }
            return row();
        }

        private PyObject row() {
            PyObject[] items = new PyObject[r];
            for (int i = 0; i < r; i++) {
                items[i] = pool[indices[i]];
            }
            return PyTuple.of(items);
        }
    }

    /** {@code combinations_with_replacement(iterable, r)}: both parameters are keyword-able too. */
    static PyObject combiningWithReplacement(PyObject[] args, String[] kwNames) {
        PyObject[] values = Arguments.unpackKeywords(
                "combinations_with_replacement", args, kwNames,
                new String[] {"iterable", "r"}, 1, 2);
        Arguments.required("combinations_with_replacement",
                new String[] {"iterable", "r"}, values, 1);
        return new CombinationsWithReplacement(values[0], countOf(values[1]));
    }

    /** The {@code r} both combination constructors read: an index, refused when negative. */
    private static int countOf(PyObject value) {
        BigInteger count = Numbers.asIndex(value);
        if (count.signum() < 0) {
            throw Slots.valueError("r must be non-negative");
        }
        // The reference sizes an index array by `r` and hands a failed allocation back as a
        // `MemoryError`; this runtime says the same thing at the point its own heap would be asked
        // for the same order of magnitude.
        if (count.compareTo(BigInteger.valueOf(1_000_000)) > 0) {
            throw Slots.memoryError();
        }
        return count.intValue();
    }

    /** {@code product(*iterables, repeat=1)}: any number of pools, one keyword. */
    static PyObject producing(PyObject[] args, String[] kwNames) {
        int positional = Arguments.positional(args, kwNames);
        BigInteger repeat = BigInteger.ONE;
        if (kwNames != null) {
            for (int i = 0; i < kwNames.length; i++) {
                if (!kwNames[i].equals("repeat")) {
                    throw Slots.typeError(
                            "product() got an unexpected keyword argument '%s'", kwNames[i]);
                }
                repeat = Numbers.asIndex(args[positional + i]);
            }
        }
        if (repeat.signum() < 0) {
            throw Slots.valueError("repeat argument cannot be negative");
        }
        PyObject[] iterables = new PyObject[positional];
        System.arraycopy(args, 0, iterables, 0, positional);
        return new Product(iterables, repeat.bitLength() > 31 ? Integer.MAX_VALUE : repeat.intValue());
    }

    /**
     * One cursor {@code tee} handed out: an index into the cache all of them share.
     *
     * <p>The reference has a cursor per call and a {@code teedataobject} behind them, and the two fields
     * here are the same arrangement one level down — the shared object pulls the source only when a cursor
     * asks for an index past what it has, so the source is walked once however many cursors read it.
     */
    static final class Tee extends Cursor {
        private final TeeSource source;
        private int index;

        Tee(TeeSource source, int index) {
            super(PyType.TEE);
            this.source = source;
            this.index = index;
        }

        /** {@code tee_copy}: another cursor over the same cache, starting where this one stands. */
        Tee copy() {
            return new Tee(source, index);
        }

        @Override
        public PyObject nextOrNull() {
            PyObject item = source.at(index);
            if (item != null) {
                index++;
            }
            return item;
        }
    }

    /**
     * {@code tee_fromiterable}: a cursor sharing the cache when the argument already is a tee.
     *
     * <p>That sharing is what {@code tee(t1)} means: the new cursor starts at the same position over the
     * same items, so reading either one does not consume what the other has left.
     */
    static Tee teeFromIterable(PyObject iterable) {
        PyIterator it = Slots.iterator(iterable);
        if (it instanceof Tee tee) {
            return tee.copy();
        }
        return new Tee(new TeeSource(it), 0);
    }

    /**
     * What the cursors of one {@code tee} call share: the source and everything already pulled from it.
     *
     * <p>The cache is not trimmed as the cursors pass an item, where the reference drops it once the
     * slowest cursor has read it: keeping it is what makes an index into it enough, and the cost is
     * bounded by how far ahead the fastest cursor runs, which is the same thing the reference's chain of
     * {@code teedataobject}s holds while it waits.
     */
    static final class TeeSource {
        private final PyIterator source;
        private final List<PyObject> cache = new ArrayList<>();
        private boolean exhausted;
        /** Set while the source is being pulled; the reference's {@code teedataobject.running}. */
        private volatile boolean running;

        TeeSource(PyIterator source) {
            this.source = source;
        }

        /** The item at {@code index}, pulling the source forward until it is there or is known to end. */
        PyObject at(int index) {
            while (!exhausted && cache.size() <= index) {
                // Two threads must not walk the source at once: the reference refuses the second one
                // by name instead of serialising it, and a test waits on that refusal from a thread
                // that is itself blocked inside the source.
                if (running) {
                    throw Slots.runtimeError("cannot re-enter the tee iterator");
                }
                running = true;
                PyObject item;
                try {
                    item = source.nextOrNull();
                } finally {
                    running = false;
                }
                if (item == null) {
                    exhausted = true;
                } else {
                    cache.add(item);
                }
            }
            return index < cache.size() ? cache.get(index) : null;
        }
    }

    /** {@code tee(iterable, n=2, /)}: {@code n} cursors over one walk of {@code iterable}. */
    static PyObject tee(PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("itertools.tee()", kwNames);
        Arguments.between("tee", args, kwNames, 1, 2);
        int wanted = 2;
        if (args.length > 1) {
            BigInteger count = Numbers.asIndex(args[1]);
            if (count.signum() < 0) {
                throw Slots.valueError("n must be >= 0");
            }
            if (count.bitLength() > 31) {
                // `PyMem_Calloc` of that many pointers is what the reference fails on; there is no
                // sentence to copy, because it never reaches one.
                throw Slots.memoryError();
            }
            wanted = count.intValue();
        }
        Tee first = teeFromIterable(args[0]);
        PyObject[] cursors = new PyObject[wanted];
        for (int i = 0; i < wanted; i++) {
            cursors[i] = i == 0 ? first : first.copy();
        }
        return PyTuple.of(cursors);
    }

    /** {@code _tee(iterable)}: the class itself, over a fresh cache — what {@code type(tee(x)[0])(y)} asks. */
    static PyObject teeOne(PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("_tee()", kwNames);
        Arguments.exactly("_tee", args, kwNames, 1);
        return teeFromIterable(args[0]);
    }
}
