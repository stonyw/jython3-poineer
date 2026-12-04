package org.python.core;

import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Python's {@code dict}: a mapping whose insertion order is part of the language.
 *
 * The map is a {@link LinkedHashMap} because that order is what iteration, {@code repr},
 * {@code list(d)} and {@code popitem} all show, and CPython's compact dict guarantees it.
 * {@code popitem} is the one that reads it backwards: it removes the last key inserted, not the
 * first.
 *
 * Keys are {@link PyObject}s, so a lookup goes through Python's {@code hash} and {@code eq} — which
 * is what makes {@code {1: 'a'}} findable by {@code True}, and what makes a list an unusable key.
 * CPython reports that second fact in the dict's own words, naming both the key it was handed and
 * the type inside it that refused, and {@link #unhashable} is what keeps that wording. An empty
 * {@link LinkedHashMap} does not ask its key to hash at all, so {@link #hashKey} asks on its behalf, and
 * an unhashable key read from an empty dictionary is a refusal in CPython rather than a miss.
 */
public final class PyDict extends PyObject {

    private final Map<PyObject, PyObject> items;

    /**
     * The value whose inline values array this dictionary stands in for, or null for the dictionary of
     * anything else.
     *
     * <p>CPython hands {@code obj.__dict__} out as a dictionary that shares its values array, so a write
     * through that view is the same write as {@code obj.name = value} and spends the class's key slots
     * the same way. This runtime's values are attributes of a plain dictionary, so the dictionary has to
     * name the value it belongs to for {@code noteNewAttribute} to run on that path too.
     */
    private PyInstance inlineOwner;

    /**
     * The subclass instance whose entries this dictionary is, so a missing key can ask its {@code
     * __missing__} the way {@code dict_subscript} does.
     *
     * <p>The inherited methods are bound to the entries rather than to the instance (see {@code
     * PyDictInstance.adaptedFor}), so without this the class would be out of reach exactly where
     * CPython hands it over: {@code d.__getitem__(k)} and {@code dict.__getitem__(d, k)} would raise
     * {@code KeyError} where {@code d[k]} answers from {@code __missing__}.
     */
    private PyObject missingOwner;

    /**
     * Whether this is the interpreter's builtins namespace, whose every mutation is a rare event the
     * optimizer tests count. Marked once when {@link Builtins#namespace()} finishes building it.
     */
    private boolean builtinsNamespace;

    /**
     * CPython's {@code dk_nentries}: one slot for every key inserted since the last {@code clear}, in
     * insertion order, with a deleted key's slot set to null rather than removed.
     *
     * <p>Iteration walks these slots by index — the position a cursor carries is a position here — so a
     * table that is cleared and rebuilt is seen at the same numeric place CPython would see it. A
     * {@link LinkedHashMap} alone cannot answer that: it forgets where a removed key sat, which is what
     * makes {@code del d[k]; d[k] = v} move the key to the end.
     */
    private final List<PyObject[]> slots = new ArrayList<>();

    /**
     * Where each live key sits in {@link #slots}, keyed by identity so neither a write nor a delete asks
     * the key to hash a second time; CPython computes the hash once per operation, and a key whose
     * {@code __hash__} counts calls notices the difference.
     */
    private final IdentityHashMap<PyObject, Integer> positions = new IdentityHashMap<>();

    /**
     * {@code od_state}: bumped whenever an {@code OrderedDict}'s links change.
     *
     * <p>A plain {@code dict} never reads it. The cursor and the comparisons of an ordered dictionary do,
     * because CPython refuses a walk whose table moved even when the number of entries did not change —
     * {@code move_to_end} is the case a size guard cannot see.
     */
    private long orderedState;

    private PyDict(Map<PyObject, PyObject> items) {
        super(PyType.DICT);
        this.items = items;
    }

    public static PyDict empty() {
        return new PyDict(new LinkedHashMap<>());
    }

    /** Files {@code owner} as the value this dictionary stands in for; see {@link #inlineOwner}. */
    void ownInlineValues(PyInstance owner) {
        this.inlineOwner = owner;
    }

    /** Files {@code owner} as the subclass instance these entries belong to; see {@link #missingOwner}. */
    void ownedBy(PyObject owner) {
        this.missingOwner = owner;
    }

    /**
     * The storage a value contributes where a dictionary is expected: itself for a plain {@code dict},
     * the embedded dictionary for an instance of a class written under one.
     *
     * <p>The second case is why this exists. A subclass's entries live in a {@link PyDict} of their
     * own rather than in the value, so every operation that reads or writes the mapping — the
     * inherited methods, {@code dict.update}, {@code ==}, {@code |}, and {@code type.__new__}'s third
     * argument, which CPython accepts from any dict subclass — asks here rather than casting.
     *
     * @return the dictionary, or {@code null} when the value is not a dict at all
     */
    static PyDict bodyOf(PyObject value) {
        if (value instanceof PyDict dict) {
            return dict;
        }
        return value instanceof PyDictInstance custom ? custom.entries() : null;
    }

    /** The entry count for Java; {@link #length()} is the Python slot. */
    public int size() {
        return items.size();
    }

    public PyObject get(PyObject key) {
        hashKey(key);
        try {
            return items.get(key);
        } catch (PyRaise refusal) {
            throw unhashable(key, refusal);
        }
    }

    public void put(PyObject key, PyObject value) {
        try {
            PyObject previous = items.put(key, value);
            if (builtinsNamespace) {
                InternalCapiModule.rareBuiltinDict();
            }
            if (previous == null) {
                positions.put(key, slots.size());
                slots.add(new PyObject[] {key, value});
                orderedState++;
                if (inlineOwner != null && key instanceof PyStr name) {
                    inlineOwner.noteNewAttribute(name.getValue());
                }
            } else {
                // A write over a key already in the table moves no entry; it only changes the value the
                // slot reports, which is what an items or values cursor reads at the step that reaches it.
                int at = positionOf(key);
                if (at >= 0) {
                    slots.get(at)[1] = value;
                }
            }
        } catch (PyRaise refusal) {
            throw unhashable(key, refusal);
        }
    }

    /** Marks this dictionary as the builtins namespace, after {@link Builtins} has filled it. */
    void markBuiltinsNamespace() {
        builtinsNamespace = true;
    }

    /**
     * {@code del d[key]} and {@code dict.pop} at Java level: the value the key held, or null when
     * there is none. It does not raise, because the caller owns the message — {@link Slots#keyError}
     * for a deletion, a default for a pop.
     */
    public PyObject remove(PyObject key) {
        try {
            PyObject removed = items.remove(key);
            if (removed != null && builtinsNamespace) {
                InternalCapiModule.rareBuiltinDict();
            }
            if (removed != null) {
                int at = positionOf(key);
                if (at >= 0) {
                    positions.remove(slots.get(at)[0]);
                    slots.set(at, null);
                }
                orderedState++;
            }
            return removed;
        } catch (PyRaise refusal) {
            throw unhashable(key, refusal);
        }
    }

    /**
     * The slot a key occupies, found by identity first and then by the equality the table itself uses,
     * so a deletion through an equal-but-distinct key still clears the slot the stored key sits in.
     */
    private int positionOf(PyObject key) {
        Integer at = positions.get(key);
        if (at != null) {
            return at;
        }
        for (int i = slots.size() - 1; i >= 0; i--) {
            PyObject[] slot = slots.get(i);
            if (slot != null && slot[0].equals(key)) {
                return i;
            }
        }
        return -1;
    }

    /** {@code dk_nentries}: how many slots the entry array has, tombstones included. */
    int entryCount() {
        return slots.size();
    }

    /** The {@code (key, value)} in a slot, or null when the slot is a tombstone. */
    PyObject[] slotAt(int index) {
        return slots.get(index);
    }

    /** {@code dict.clear()}: the entries, and with them every slot position, are dropped. */
    void clearAll() {
        items.clear();
        slots.clear();
        positions.clear();
        orderedState++;
    }

    /** {@code od_state}: read by the ordered dictionary's cursor and comparisons. */
    long orderedState() {
        return orderedState;
    }

    /**
     * {@code od.move_to_end(key, last=True)}: the entry moves to the end (or the front) of the insertion
     * order, and the state advances whether or not it was already there.
     */
    void moveToEnd(PyObject key, boolean last) {
        hashKey(key);
        PyObject value;
        try {
            value = items.get(key);
        } catch (PyRaise refusal) {
            throw unhashable(key, refusal);
        }
        if (value == null) {
            throw Slots.keyError(key);
        }
        if (last) {
            items.remove(key);
            items.put(key, value);
        } else {
            Map<PyObject, PyObject> reordered = new LinkedHashMap<>();
            reordered.put(key, value);
            for (Map.Entry<PyObject, PyObject> entry : items.entrySet()) {
                if (entry.getKey() != key) {
                    reordered.put(entry.getKey(), entry.getValue());
                }
            }
            items.clear();
            items.putAll(reordered);
        }
        rebuildSlots();
        orderedState++;
    }

    /**
     * {@code od.popitem(last)}: the last (or first) pair, removed and answered.
     *
     * @return the pair, or null when there is nothing to pop
     */
    PyObject[] popItem(boolean last) {
        if (items.isEmpty()) {
            return null;
        }
        PyObject key = null;
        PyObject value = null;
        for (Map.Entry<PyObject, PyObject> entry : items.entrySet()) {
            key = entry.getKey();
            value = entry.getValue();
            if (!last) {
                break;
            }
        }
        remove(key);
        return new PyObject[] {key, value};
    }

    /** Rebuilds the slot array in the map's current order, which a move or a rebuild has rearranged. */
    private void rebuildSlots() {
        slots.clear();
        positions.clear();
        for (Map.Entry<PyObject, PyObject> entry : items.entrySet()) {
            positions.put(entry.getKey(), slots.size());
            slots.add(new PyObject[] {entry.getKey(), entry.getValue()});
        }
    }

    public Map<PyObject, PyObject> getItems() {
        return items;
    }

    // --- slots -------------------------------------------------------------------------

    @Override
    public PyObject length() {
        return PyInt.of(items.size());
    }

    /** {@code d[key]}: a missing key is a {@code KeyError} carrying the key itself. */
    @Override
    public PyObject getItem(PyObject key) {
        PyObject value = get(key);
        if (value != null) {
            return value;
        }
        if (missingOwner != null
                && Specials.lookUp(missingOwner.getType(), "__missing__") != null) {
            return Specials.invoke(missingOwner, "__missing__", key);
        }
        throw Slots.keyError(key);
    }

    @Override
    public PyObject setItem(PyObject key, PyObject value) {
        put(key, value);
        return PyNone.INSTANCE;
    }

    @Override
    public PyObject delItem(PyObject key) {
        if (remove(key) == null) {
            throw Slots.keyError(key);
        }
        return PyNone.INSTANCE;
    }

    /** {@code k in d} tests keys, as CPython's {@code sq_contains} does. */
    @Override
    public PyObject contains(PyObject key) {
        return PyBool.of(hasKey(key));
    }

    /** {@code k in d} at Java level, with the same refusal for a key that will not hash. */
    boolean hasKey(PyObject key) {
        hashKey(key);
        try {
            return items.containsKey(key);
        } catch (PyRaise refusal) {
            throw unhashable(key, refusal);
        }
    }

    /**
     * The hash a lookup on an <em>empty</em> dictionary would have taken.
     *
     * <p>{@code dict_find} asks the key to hash before it knows whether there is anything to find, so an
     * unhashable key read from a dictionary with nothing in it is refused in the dict's own words rather
     * than reported as missing — and a key whose {@code __hash__} raises is heard raising. A
     * {@link LinkedHashMap} with no entries answers {@code get} and {@code containsKey} without touching its
     * key, so this asks once, and only here: a dictionary that has entries hashes through the map itself,
     * exactly once, as it always did.
     */
    private void hashKey(PyObject key) {
        if (!items.isEmpty()) {
            return;
        }
        try {
            key.hashCode();
        } catch (PyRaise refusal) {
            throw unhashable(key, refusal);
        }
    }

    @Override
    public PyObject iterator() {
        return keyIterator();
    }

    /** {@code a | b}: a new dict, with {@code b}'s entry losing where both have the key. */
    @Override
    public PyObject binaryOp(BinaryOp op, PyObject other) {
        if (op == BinaryOp.OR) {
            PyDict right = bodyOf(other);
            if (right == null) {
                // Declining is what lets `{1: 2} | 1` be an operand error rather than an iterable one.
                return PyNotImplemented.INSTANCE;
            }
            PyDict merged = copy();
            merged.putAll(right);
            return merged;
        }
        return PyNotImplemented.INSTANCE;
    }

    /** {@code a |= b}: an in-place {@code update}, which accepts a mapping or a sequence of pairs. */
    @Override
    public PyObject inplaceOp(BinaryOp op, PyObject other) {
        if (op == BinaryOp.OR) {
            merge(other);
            return this;
        }
        return PyNotImplemented.INSTANCE;
    }

    @Override
    public PyObject getAttr(String name) {
        return Members.find(this, name);
    }

    /**
     * {@code dict_richcompare}: two dictionaries, and nothing else.
     *
     * <p>The first line of that function is a check on <em>both</em> operands, so a dictionary asked about a
     * list declines rather than answering false — {@code {1: 2}.__eq__([1])} is {@code NotImplemented}, and
     * the {@code ==} the interpreter runs falls back on identity only after {@code list.__eq__} declines as
     * well. The four orderings are declined too, even between two dictionaries: the refusal a person reads is
     * {@link Slots} naming the two types, not a sentence written here.
     */
    @Override
    public PyObject richCompare(CompareOp cmp, PyObject other) {
        PyDict dict = bodyOf(other);
        if (dict == null || cmp != CompareOp.EQ && cmp != CompareOp.NE) {
            return PyNotImplemented.INSTANCE;
        }
        boolean equal = eq(dict);
        return PyBool.of(cmp == CompareOp.EQ ? equal : !equal);
    }

    @Override
    public boolean eq(PyObject other) {
        // A window over a dict compares as the dict underneath it, which is what makes `dict(p) == p` and
        // `{x: p} == {x: p}` answer rather than fall back to identity. A subclass instance contributes the
        // dictionary it holds, so `{'a': 1} == D(a=1)` answers too.
        PyObject compared = other instanceof PyMappingProxy window ? window.held() : other;
        PyDict d = bodyOf(compared);
        if (d == null) {
            return false;
        }
        if (items.size() != d.items.size()) {
            return false;
        }
        // `dict_equal` walks this table by index and looks each key up in the other dict, so a key's
        // `__eq__` may delete entries on either side without the comparison raising. The snapshot keeps
        // the Java iterator from seeing that as concurrent modification.
        for (Map.Entry<PyObject, PyObject> entry : new ArrayList<>(items.entrySet())) {
            PyObject value = d.items.get(entry.getKey());
            if (value == null) {
                return false;
            }
            if (!Slots.compareTrue(CompareOp.EQ, entry.getValue(), value)) {
                return false;
            }
        }
        return true;
    }

    /** Mutable, therefore unhashable; {@link #hashCode()} inherits the same refusal. */
    @Override
    public String repr() {
        if (enteringRepr(this)) {
            return "{...}";
        }
        try {
            StringBuilder out = new StringBuilder("{");
            boolean first = true;
            try {
                // CPython walks the live table and a repr that clears the dict simply ends the walk
                // there; an iterator cannot be resumed, so its concurrent-modification refusal is
                // read as that same end rather than escaping as a Java exception.
                for (Map.Entry<PyObject, PyObject> entry : items.entrySet()) {
                    if (!first) {
                        out.append(", ");
                    }
                    first = false;
                    out.append(entry.getKey().repr()).append(": ").append(entry.getValue().repr());
                }
            } catch (ConcurrentModificationException changed) {
                // the text keeps what was already written
            }
            return out.append('}').toString();
        } finally {
            leavingRepr(this);
        }
    }

    // --- iteration -----------------------------------------------------------------------

    /**
     * The steps of an iteration, walked over the entry slots rather than over the live keys.
     *
     * <p>CPython's cursor carries a position into {@code dk_nentries}, so a table cleared and rebuilt
     * between two steps is read at the same numeric place — which is what tells a reversed cursor that has
     * outlived its table to stop, and one still inside the rebuilt table that the keys have changed.
     * {@link HashIterators.Cursor} keeps that position; a value written over a live key is not complained
     * about, because the slot stays where it was and only its value moves.
     */
    PyIterator keyIterator() {
        return HashIterators.keys(this);
    }

    PyIterator valueIterator() {
        return HashIterators.values(this);
    }

    /** Iterating a dict yields keys; {@code items()} yields the pairs, each as a two-element tuple. */
    PyIterator itemIterator() {
        return HashIterators.items(this);
    }

    /**
     * The keys from the last one written back to the first, which is what {@code reversed(d)} and {@code
     * d.__reversed__()} hand out.
     *
     * <p>The same snapshot and the same size check as the forward walk, read from the other end: a
     * dictionary that changes while it is being walked backwards complains exactly as it does forwards.
     */
    PyIterator reverseKeyIterator() {
        return HashIterators.backwardsKeys(this);
    }

    /** The values walked from the last one written back to the first, which is {@code reversed(d.values())}. */
    PyIterator reverseValueIterator() {
        return HashIterators.backwardsValues(this);
    }

    /** The pairs walked from the last one written back to the first, which is {@code reversed(d.items())}. */
    PyIterator reverseItemIterator() {
        return HashIterators.backwardsItems(this);
    }

    /** The keys, in insertion order. */
    PyObject[] keys() {
        return items.keySet().toArray(new PyObject[0]);
    }

    /** The values, in the order their keys were inserted. */
    PyObject[] values() {
        return items.values().toArray(new PyObject[0]);
    }

    /** Every pair as a two-element tuple, in insertion order. */
    PyObject[] pairs() {
        List<PyObject> out = new ArrayList<>(items.size());
        for (Map.Entry<PyObject, PyObject> entry : items.entrySet()) {
            out.add(PyTuple.of(entry.getKey(), entry.getValue()));
        }
        return out.toArray(new PyObject[0]);
    }

    // --- key checks ----------------------------------------------------------------------

    /**
     * CPython's wrapper around a key that will not hash. Both names in it are observable:
     * {@code {(1, [2]): 0}} says the key is a tuple and the unhashable value a list, because the
     * refusal came from inside the tuple.
     */
    private static PyRaise unhashable(PyObject key, PyRaise refusal) {
        if (!refusal.value().exceptionType().matches(ExceptionTypes.TYPE_ERROR)) {
            return refusal;
        }
        return Slots.typeError(
                "cannot use '%s' as a dict key (%s)", key.getType().name(), refusal.value().str());
    }

    /**
     * {@code dict.update} and {@code |=}: a mapping merges as it is, and anything else is read as a
     * sequence of pairs. A {@code dict} and a {@link PyMappingProxy} count as mappings here, which is
     * CPython's {@code Py_TPFLAGS_MAPPING} answer for the two types that set it beside {@code dict} itself;
     * anything else is asked for {@code keys()} first, which is how {@code PyMapping_Keys} reaches a class
     * that implements the protocol without inheriting from {@code dict} — {@code UserDict} and the like —
     * and a source with no such method falls through to the pair walk.
     */
    void merge(PyObject source) {
        PyDict direct = bodyOf(source);
        // `PyDict_Merge` takes the table only when the source iterates as a dict does; a subclass that
        // writes `__iter__`/`keys` — `OrderedDict`, a reversed view — is asked for its keys instead, so
        // `dict(od)` reads the order `od` iterates rather than the order its entries happen to sit in.
        if (direct != null
                && (source.getType() == PyType.DICT
                        || Specials.member(source.getType(), "__iter__")
                                == Specials.member(PyType.DICT, "__iter__"))) {
            putAll(direct);
            return;
        }
        if (source instanceof PyMappingProxy window) {
            // `dict(X.__dict__)` and `{**X.__dict__}`: the window is not the mapping, and CPython reads
            // the mapping it stands for rather than the keys the window iterates. That mapping is not
            // necessarily a dict — a window over a ChainMap reads the ChainMap's keys.
            merge(window.held());
            return;
        }
        PyObject keys = keysOf(source);
        if (keys != null) {
            PyIterator names = Slots.iterator(Slots.call(keys, new PyObject[0], PyTuple.of()));
            PyObject key;
            while ((key = names.nextOrNull()) != null) {
                put(key, Slots.getItem(source, key));
            }
            return;
        }
        PyIterator iterator = Slots.iterator(source);
        PyObject element;
        for (int position = 0; (element = iterator.nextOrNull()) != null; position++) {
            PyObject[] pair;
            try {
                pair = pair(element, position);
            } catch (PyRaise refusal) {
                // `PyDict_MergeFromSeq2` hangs its own note on the element's refusal — the one note a
                // failed conversion gets, whether the element was not iterable or its iterator threw.
                if (refusal.value() instanceof PyBaseException raised) {
                    raised.appendNote(
                            "Cannot convert dictionary update sequence element #" + position
                                    + " to a sequence");
                }
                throw refusal;
            }
            put(pair[0], pair[1]);
        }
    }

    /**
     * The {@code keys} method of a source that has one, or null when it does not.
     *
     * <p>This is {@code PyMapping_Keys}'s test: only a missing attribute counts as "not a mapping", and
     * the caller reads the absence as a sequence of pairs. Any other refusal from a {@code keys} that is
     * reached but raises is reported as it stands, the way {@code PyDict_Merge} does.
     */
    private static PyObject keysOf(PyObject source) {
        try {
            return Slots.getAttr(source, "keys");
        } catch (PyRaise refusal) {
            if (refusal.value().exceptionType().matches(ExceptionTypes.ATTRIBUTE_ERROR)) {
                return null;
            }
            throw refusal;
        }
    }

    /**
     * {@code dict_update_common}: the one argument {@code update} and {@code __init__} take, then the
     * keywords that follow it.
     *
     * <p>The same body serves both, and CPython's {@code dict_update} and {@code dict_init} are the same
     * function with a different name written into the complaint — {@code d.__init__({}, {})} says {@code
     * dict expected at most 1 argument, got 2} where {@code d.update({}, {})} says {@code update}. Only the
     * positional arguments count there: {@code update(d, a=1)} is one argument.
     */
    void mergeFrom(PyObject[] args, String[] kwNames, String who) {
        int keywords = kwNames == null ? 0 : kwNames.length;
        int positional = args.length - keywords;
        if (positional > 1) {
            throw Slots.typeError("%s expected at most 1 argument, got %d", who, positional);
        }
        if (positional == 1) {
            merge(args[0]);
        }
        for (int i = 0; i < keywords; i++) {
            put(PyStr.interned(kwNames[i]), args[positional + i]);
        }
    }

    /** One {@code (key, value)} element of an update sequence, with CPython's two refusals. */
    private static PyObject[] pair(PyObject element, int position) {
        if (!Slots.isIterable(element)) {
            throw Slots.typeError("object is not iterable");
        }
        PyIterator iterator = Slots.iterator(element);
        List<PyObject> parts = new ArrayList<>(2);
        PyObject part;
        while ((part = iterator.nextOrNull()) != null) {
            parts.add(part);
        }
        if (parts.size() != 2) {
            throw Slots.valueError(
                    "dictionary update sequence element #%d has length %d; 2 is required",
                    position, parts.size());
        }
        return parts.toArray(new PyObject[0]);
    }

    void putAll(PyDict source) {
        // CPython's dict_merge remembers the source's size and reports a mutation it can see after
        // each insert: hashing a key of `this` runs Python code, which may clear the source.
        Map.Entry<PyObject, PyObject>[] entries = source.items.entrySet().toArray(new Map.Entry[0]);
        int original = source.items.size();
        for (Map.Entry<PyObject, PyObject> entry : entries) {
            put(entry.getKey(), entry.getValue());
            if (source.items.size() != original) {
                throw Slots.runtimeError("dict mutated during update");
            }
        }
    }

    /**
     * {@code dict.setdefault(key, default)}: one hash for the whole lookup-or-insert.
     *
     * <p>{@code dict_setdefault} finds with the hash it already computed and inserts with the same one,
     * so a key whose {@code __hash__} counts calls sees exactly one per {@code setdefault}. A
     * {@link LinkedHashMap} cannot be handed a hash, so the insert goes through {@code computeIfAbsent},
     * whose single hash is the only one the map takes.
     */
    PyObject setDefault(PyObject key, PyObject defaultValue) {
        hashKey(key);
        boolean[] inserted = {false};
        try {
            PyObject found = items.computeIfAbsent(key, missing -> {
                inserted[0] = true;
                return defaultValue;
            });
            if (inserted[0]) {
                positions.put(key, slots.size());
                slots.add(new PyObject[] {key, found});
                if (inlineOwner != null && key instanceof PyStr name) {
                    inlineOwner.noteNewAttribute(name.getValue());
                }
            }
            return found;
        } catch (PyRaise refusal) {
            throw unhashable(key, refusal);
        }
    }

    /** {@code dict.copy()}. */
    PyDict copy() {
        PyDict out = new PyDict(new LinkedHashMap<>());
        out.putAll(this);
        return out;
    }

    // --- methods -------------------------------------------------------------------------

    /** A legacy method's keyword refusal, which comes before any counting. */
    private static void noKeywords(String qualified, String[] kwNames) {
        if (kwNames != null) {
            throw Slots.typeError("%s takes no keyword arguments", qualified);
        }
    }

    /**
     * The method table, in the order {@code mapp_methods} writes it.
     *
     * <p>The four names before the ones a person calls are the slots CPython declares as methods rather
     * than copying out of a protocol: {@code __getitem__} because {@code dict_subscript} answers a missing
     * key as well as a hit, {@code __contains__} because {@code sq_contains} is {@code PyDict_Contains} and
     * the mapping's own test wants the refusal wording, and the two a {@code reversed()} call and a
     * {@code sizeof} call ask for. {@code fromkeys} is the one {@code METH_CLASS} name here besides
     * {@code __class_getitem__}, so its dictionary entry is a {@code classmethod_descriptor} and its three
     * refusals are the descriptor's rather than the method's.
     */
    private static final Members METHODS = Members.of(PyType.DICT)
            .add(
                    "__getitem__",
                    (self, args, kwNames) -> {
                        Arguments.exactlyOne("dict.__getitem__()", args, kwNames);
                        return self.getItem(args[0]);
                    })
            .add(
                    "__contains__",
                    (self, args, kwNames) -> {
                        Arguments.exactlyOne("dict.__contains__()", args, kwNames);
                        return self.contains(args[0]);
                    })
            .add(
                    "__sizeof__",
                    (self, args, kwNames) -> {
                        Arguments.none("dict.__sizeof__()", args, kwNames);
                        return PyInt.of(0);
                    })
            .add(
                    "__reversed__",
                    (self, args, kwNames) -> {
                        Arguments.none("dict.__reversed__()", args, kwNames);
                        return ((PyDict) self).reverseKeyIterator();
                    })
            .add(
                    "get",
                    (self, args, kwNames) -> {
                        noKeywords("dict.get()", kwNames);
                        Arguments.between("get", args, kwNames, 1, 2);
                        PyObject found = ((PyDict) self).get(args[0]);
                        return found != null
                                ? found
                                : args.length > 1 ? args[1] : PyNone.INSTANCE;
                    })
            .addNoArgument("items", self -> DictViews.items((PyDict) self))
            .addNoArgument("keys", self -> DictViews.keys((PyDict) self))
            .add(
                    "pop",
                    (self, args, kwNames) -> {
                        noKeywords("dict.pop()", kwNames);
                        Arguments.between("pop", args, kwNames, 1, 2);
                        PyDict dict = (PyDict) self;
                        // `_PyDict_Pop` reads the entry count before it looks at the key, so an empty
                        // dictionary hands back the default — or a KeyError carrying the key — without
                        // ever hashing it.
                        if (dict.items.isEmpty()) {
                            if (args.length > 1) {
                                return args[1];
                            }
                            throw Slots.keyError(args[0]);
                        }
                        PyObject found = dict.remove(args[0]);
                        if (found != null) {
                            return found;
                        }
                        if (args.length > 1) {
                            return args[1];
                        }
                        throw Slots.keyError(args[0]);
                    })
            .addNoArgument(
                    "popitem",
                    self -> {
                        PyDict dict = (PyDict) self;
                        if (dict.items.isEmpty()) {
                            throw Slots.keyError(PyStr.of("popitem(): dictionary is empty"));
                        }
                        PyObject[] keys = dict.keys();
                        PyObject key = keys[keys.length - 1];
                        return PyTuple.of(key, dict.remove(key));
                    })
            .add(
                    "setdefault",
                    (self, args, kwNames) -> {
                        noKeywords("dict.setdefault()", kwNames);
                        Arguments.between("setdefault", args, kwNames, 1, 2);
                        PyDict dict = (PyDict) self;
                        return dict.setDefault(
                                args[0], args.length > 1 ? args[1] : PyNone.INSTANCE);
                    })
            .add(
                    "update",
                    (self, args, kwNames) -> {
                        ((PyDict) self).mergeFrom(args, kwNames, "update");
                        return PyNone.INSTANCE;
                    })
            .addNoArgument("values", self -> DictViews.values((PyDict) self))
            .addClassNamed(
                    "fromkeys",
                    (kind, args, kwNames) -> {
                        noKeywords("dict.fromkeys()", kwNames);
                        Arguments.between("fromkeys", args, kwNames, 1, 2);
                        // One value shared by every key, which CPython also does: fromkeys([1,2], [])
                        // keeps two names for the same list.
                        PyObject value = args.length > 1 ? args[1] : PyNone.INSTANCE;
                        // A subclass answers an instance of itself, made by calling the class the way
                        // `dict_fromkeys` does. Only for the exact `dict` type does CPython write into
                        // the storage with `PyDict_SetItem`; for any subclass — even one whose instance
                        // really is a dict — it uses `PyObject_SetItem`, so an overridden `__setitem__`
                        // runs, and a `__new__` that answered a UserDict or an int answers its own
                        // message.
                        PyObject made =
                                kind == PyType.DICT
                                        ? null
                                        : Slots.call(kind, new PyObject[0], null);
                        PyDict dict = made == null ? empty() : null;
                        PyIterator keys = Slots.iterator(args[0]);
                        PyObject key;
                        while ((key = keys.nextOrNull()) != null) {
                            if (dict == null) {
                                Slots.setItem(made, key, value);
                            } else {
                                dict.put(key, value);
                            }
                        }
                        return made == null ? dict : made;
                    })
            .addNoArgument(
                    "clear",
                    self -> {
                        ((PyDict) self).clearAll();
                        return PyNone.INSTANCE;
                    })
            .addNoArgument("copy", self -> ((PyDict) self).copy())
            // The fifteen sentences `mapp_methods` files (Objects/dictobject.c:4812), each the whole
            // `ml_doc`: thirteen read from `Objects/clinic/dictobject.c.h` through the `*_METHODDEF` macro
            // the table names, and two written by hand under their own `PyDoc_STRVAR` — `getitem__doc__`
            // with a table like clinic's, `update__doc__` without one. `update` is therefore the row this
            // runtime and the reference agree on for a different reason than any other: its text carries no
            // table, `find_signature` never starts, so `__doc__` keeps the whole sentence and
            // `__text_signature__` reads `None`. `fromkeys` is the table's one `$type` row, and `pop`'s
            // default is the second `<unrepresentable>` this family has had to transcribe.
            .document(
                    "__contains__",
                    "__contains__($self, key, /)\n"
                            + "--\n"
                            + "\n"
                            + "True if the dictionary has the specified key, else False.")
            .document(
                    "__getitem__",
                    "__getitem__($self, key, /)\n--\n\nReturn self[key].")
            .document(
                    "__sizeof__",
                    "__sizeof__($self, /)\n"
                            + "--\n"
                            + "\n"
                            + "Return the size of the dict in memory, in bytes.")
            .document(
                    "get",
                    "get($self, key, default=None, /)\n"
                            + "--\n"
                            + "\n"
                            + "Return the value for key if key is in the dictionary, else default.")
            .document(
                    "setdefault",
                    "setdefault($self, key, default=None, /)\n"
                            + "--\n"
                            + "\n"
                            + "Insert key with a value of default if key is not in the dictionary.\n"
                            + "\n"
                            + "Return the value for key if key is in the dictionary, else default.")
            .document(
                    "pop",
                    "pop($self, key, default=<unrepresentable>, /)\n"
                            + "--\n"
                            + "\n"
                            + "D.pop(k[,d]) -> v, remove specified key and return the corresponding value.\n"
                            + "\n"
                            + "If the key is not found, return the default if given; otherwise,\n"
                            + "raise a KeyError.")
            .document(
                    "popitem",
                    "popitem($self, /)\n"
                            + "--\n"
                            + "\n"
                            + "Remove and return a (key, value) pair as a 2-tuple.\n"
                            + "\n"
                            + "Pairs are returned in LIFO (last-in, first-out) order.\n"
                            + "Raises KeyError if the dict is empty.")
            .document(
                    "keys",
                    "keys($self, /)\n"
                            + "--\n"
                            + "\n"
                            + "Return a set-like object providing a view on the dict's keys.")
            .document(
                    "items",
                    "items($self, /)\n"
                            + "--\n"
                            + "\n"
                            + "Return a set-like object providing a view on the dict's items.")
            .document(
                    "values",
                    "values($self, /)\n"
                            + "--\n"
                            + "\n"
                            + "Return an object providing a view on the dict's values.")
            .document(
                    "update",
                    "D.update([E, ]**F) -> None.  Update D from mapping/iterable E and F.\n"
                            + "If E is present and has a .keys() method, then does:  for k in E.keys(): D[k] = E[k]\n"
                            + "If E is present and lacks a .keys() method, then does:  for k, v in E: D[k] = v\n"
                            + "In either case, this is followed by: for k in F:  D[k] = F[k]")
            .document(
                    "fromkeys",
                    "fromkeys($type, iterable, value=None, /)\n"
                            + "--\n"
                            + "\n"
                            + "Create a new dictionary with keys from iterable and values set to value.")
            .document(
                    "clear",
                    "clear($self, /)\n"
                            + "--\n"
                            + "\n"
                            + "Remove all items from the dict.")
            .document(
                    "copy",
                    "copy($self, /)\n"
                            + "--\n"
                            + "\n"
                            + "Return a shallow copy of the dict.")
            .document(
                    "__reversed__",
                    "__reversed__($self, /)\n"
                            + "--\n"
                            + "\n"
                            + "Return a reverse iterator over the dict keys.");
}
