package org.python.core;

import java.util.Iterator;
import java.util.LinkedHashMap;

/**
 * The {@code functools} module for a run with no standard library, and the {@code _functools} half
 * the reference's {@code functools.py} imports whenever a standard library is present.
 *
 * <p>{@code functools} itself is Python in the reference, and a run that has the library loads that
 * file. The built-in shape here is what a bare runtime falls back on: {@code re/__init__.py} imports
 * {@code lru_cache} at module scope and a program with no library has nothing else to import.
 * {@code lru_cache}, {@code cache} and the wrapper they build are provided, plus
 * {@code update_wrapper}/{@code wraps} because {@code contextlib} imports {@code wraps} before it will
 * define a single context manager. {@code cmp_to_key} is here because {@code unittest}'s loader sorts
 * the chosen test names with it.
 *
 * <p>{@code _functools} is the accelerator, not the module: the reference's {@code functools.py}
 * keeps its Python {@code partial} only when importing {@code partial}, {@code Placeholder} and
 * {@code _PlaceholderType} fails, so a library-bearing run asks this runtime for those three names.
 */
final class FunctoolsModule {

    /** {@code WRAPPER_ASSIGNMENTS}, spelled as 3.14 spells it. */
    private static final PyTuple WRAPPER_ASSIGNMENTS = PyTuple.of(
            PyStr.of("__module__"),
            PyStr.of("__name__"),
            PyStr.of("__qualname__"),
            PyStr.of("__doc__"),
            PyStr.of("__annotate__"),
            PyStr.of("__type_params__"));

    private static final PyTuple WRAPPER_UPDATES = PyTuple.of(PyStr.of("__dict__"));

    /**
     * {@code cmp_to_key}'s {@code K}: the reference's key class makes itself unhashable by putting
     * {@code __hash__ = None} in its own dictionary, which is what
     * {@code collections.abc.Hashable.__subclasshook__} reads. {@link CmpKey} refuses the hash itself;
     * this table says the same thing to the abstract-base machinery.
     */
    private static final Members CMP_KEY_MEMBERS =
            Members.of(PyType.CMP_KEY).addValue("__hash__", PyNone.INSTANCE);

    /** {@code cmp_to_key}'s text, spelled as {@code functools.c} writes it. */
    private static final String CMP_TO_KEY_DOC =
            "cmp_to_key(mycmp)\n--\n\nConvert a cmp= function into a key= function.";

    private FunctoolsModule() {
    }

    static PyModule newModule() {
        PyModule module = new PyModule("functools");
        module.set("__doc__", PyStr.of("functools: higher-order functions and operations on callables."));
        module.set("lru_cache", new PyNativeFunction("lru_cache", FunctoolsModule::lruCache));
        module.set("cache", new PyNativeFunction("cache", (args, kwNames) -> {
            Arguments.exactlyOne("cache", args, kwNames);
            return new Wrapper(args[0], -1);
        }));
        module.set("partial", PyType.PARTIAL);
        module.set("WRAPPER_ASSIGNMENTS", WRAPPER_ASSIGNMENTS);
        module.set("WRAPPER_UPDATES", WRAPPER_UPDATES);
        module.set("update_wrapper", new PyNativeFunction("update_wrapper",
                FunctoolsModule::updateWrapper));
        module.set("wraps", new PyNativeFunction("wraps", FunctoolsModule::wraps));
        module.set("cmp_to_key", new PyNativeFunction("cmp_to_key", FunctoolsModule::cmpToKey)
                .documented(CMP_TO_KEY_DOC));
        return module;
    }

    /** The one {@code functools.Placeholder}: a marker whose identity fills an argument slot. */
    static final PlaceholderType PLACEHOLDER = new PlaceholderType();

    /**
     * {@code _functools}: the names {@code functools.py} takes from C in one import.
     *
     * <p>{@code partial}, {@code Placeholder}, {@code _PlaceholderType} and {@code reduce} are
     * answered here. {@code cmp_to_key} and {@code _lru_cache_wrapper} are deliberately left out, so
     * each optional import in {@code functools.py} fails separately and the module keeps the Python
     * body it defines for them rather than replacing it with a Java stand-in that behaves differently.
     * {@code reduce} is provided because it is part of the accelerator's public surface — code reads
     * {@code _functools.reduce} directly — and its body is small enough to restate.
     */
    static PyModule newAccelerator() {
        PyModule module = new PyModule("_functools");
        module.set("__doc__", PyStr.of("Tools that operate on functions."));
        PyRuntime.markBuiltIn(module, "_functools");
        module.set("partial", PyType.PARTIAL);
        module.set("Placeholder", PLACEHOLDER);
        module.set("_PlaceholderType", PyType.PLACEHOLDER_TYPE);
        module.set("reduce", new PyNativeFunction("reduce", FunctoolsModule::reduce));
        // `functools.py` imports this name when it exists and otherwise keeps its own `K`-building
        // function. Exposing it matters beyond the speed-up: a built-in function is not a descriptor,
        // so `class C: cmp_to_key = _functools.cmp_to_key` binds a receiver the way the reference's
        // accelerated class expects, while the Python function would bind one and take two arguments.
        module.set("cmp_to_key", new PyNativeFunction("cmp_to_key", FunctoolsModule::cmpToKey)
                .documented(CMP_TO_KEY_DOC));
        return module;
    }

    /** {@code _functools.reduce}: {@code functools_reduce_impl} in the reference. */
    private static PyObject reduce(PyObject[] args, String[] kwNames) {
        int keywords = kwNames == null ? 0 : kwNames.length;
        int positional = args.length - keywords;
        // `function` and `iterable` are positional-only, so only `initial` may arrive by name.
        if (positional < 2) {
            throw Slots.typeError("reduce() takes at least 2 arguments (%d given)", args.length);
        }
        if (positional > 3) {
            throw Slots.typeError("reduce() takes at most 3 arguments (%d given)", args.length);
        }
        PyObject result = positional == 3 ? args[2] : null;
        for (int i = 0; i < keywords; i++) {
            if (!"initial".equals(kwNames[i])) {
                throw Slots.typeError(
                        "reduce() got an unexpected keyword argument '%s'", kwNames[i]);
            }
            if (result != null) {
                throw Slots.typeError("reduce() got multiple values for argument 'initial'");
            }
            result = args[positional + i];
        }
        PyObject function = args[0];
        PyIterator iterator = Slots.iteratorOrNull(args[1]);
        if (iterator == null) {
            throw Slots.typeError("reduce() arg 2 must support iteration");
        }
        PyObject item;
        while ((item = iterator.nextOrNull()) != null) {
            if (result == null) {
                result = item;
            } else {
                result = Slots.call(function, new PyObject[] {result, item}, null);
            }
        }
        if (result == null) {
            throw Slots.typeError("reduce() of empty iterable with no initial value");
        }
        return result;
    }

    /** {@code _PlaceholderType()}: the singleton, and the only value this type ever makes. */
    static PyObject newPlaceholder(PyObject[] args, String[] kwNames) {
        if (args.length != 0 || (kwNames != null && kwNames.length != 0)) {
            throw Slots.typeError("PlaceholderType takes no arguments");
        }
        return PLACEHOLDER;
    }

    /** The type of {@code functools.Placeholder}, whose identity is the whole of its meaning. */
    static final class PlaceholderType extends PyObject {

        PlaceholderType() {
            super(PyType.PLACEHOLDER_TYPE);
        }

        @Override
        public String repr() {
            return "Placeholder";
        }
    }

    /**
     * {@code cmp_to_key(mycmp)}: a key function out of an old-style comparison function.
     *
     * <p>The reference spells the returned callable as a class {@code K} whose {@code obj} holds the
     * item, and whose six comparison methods all ask {@code mycmp(self.obj, other.obj)}. This runtime
     * answers with one {@link CmpKey} value instead, which is the same protocol under a Java class:
     * {@code list.sort} asks only {@code <} (see {@code PyList.versus}), so that is the one the sorting
     * path reaches, and the other five come free from the same comparison.
     */
    private static PyObject cmpToKey(PyObject[] args, String[] kwNames) {
        // Clinic leaves `mycmp` positional-or-keyword, and the key object's own `obj` likewise, so
        // both spellings reach the same value: `cmp_to_key(mycmp=f)` and `key(obj=3)`.
        int given = Arguments.count(args, kwNames);
        if (given != 1) {
            throw Slots.typeError("cmp_to_key() takes exactly one argument (%d given)", given);
        }
        PyObject comparator =
                Arguments.fill("cmp_to_key", args, kwNames, new String[] {"mycmp"}, new PyObject[0])[0];
        return new PyNativeFunction("K", (callArgs, callNames) -> {
            int count = Arguments.count(callArgs, callNames);
            if (count != 1) {
                throw Slots.typeError("K() takes exactly one argument (%d given)", count);
            }
            PyObject item =
                    Arguments.fill("K", callArgs, callNames, new String[] {"obj"}, new PyObject[0])[0];
            return new CmpKey(comparator, item);
        }).documented("K(obj)\n--\n\n");
    }

    /**
     * {@code partial(func, /, *args, **keywords)}: the arguments a call is given are bound now.
     *
     * <p>{@code func} is positional-only, which is why the count checked here is of the positional
     * arguments rather than of all of them: {@code partial(func=len)} is refused in the reference too.
     */
    static PyObject newPartial(PyObject[] args, String[] kwNames) {
        return newPartial(PyType.PARTIAL, args, kwNames);
    }

    /** {@code partial_new} for a class Python wrote under {@code partial}: the same arguments, its type. */
    static PyObject newPartial(PyType kind, PyObject[] args, String[] kwNames) {
        int names = kwNames == null ? 0 : kwNames.length;
        int positional = args.length - names;
        if (positional < 1) {
            throw Slots.typeError("type 'partial' takes at least one argument");
        }
        PyObject[] bound = new PyObject[positional - 1];
        System.arraycopy(args, 1, bound, 0, bound.length);
        PyDict keywords = PyDict.empty();
        for (int i = 0; i < names; i++) {
            keywords.put(PyStr.interned(kwNames[i]), args[positional + i]);
        }
        PyObject function = args[0];
        if (!Slots.isCallable(function)) {
            throw Slots.typeError("the first argument must be callable");
        }
        if (bound.length > 0 && bound[bound.length - 1] == PLACEHOLDER) {
            throw Slots.typeError("trailing Placeholders are not allowed");
        }
        PyIterator given = Slots.iterator(keywords);
        PyObject key;
        while ((key = given.nextOrNull()) != null) {
            if (keywords.get(key) == PLACEHOLDER) {
                throw Slots.typeError("Placeholder cannot be passed as a keyword argument");
            }
        }
        if (function instanceof Partial inner) {
            // `partial(partial(f, a), b)` is the flat pair, which is what `test_nested_optimization`
            // reads: the inner function, the two argument lists joined, and the outer keywords winning.
            PyObject[] merged = merged(inner, bound);
            PyDict both = PyDict.empty();
            PyIterator stored = Slots.iterator(inner.keywords);
            PyObject name;
            while ((name = stored.nextOrNull()) != null) {
                both.put(name, inner.keywords.get(name));
            }
            PyIterator outer = Slots.iterator(keywords);
            while ((name = outer.nextOrNull()) != null) {
                both.put(name, keywords.get(name));
            }
            Partial flat = new Partial(kind, inner.function, merged, both);
            if (merged == inner.arguments) {
                flat.bound = inner.bound;
            }
            return flat;
        }
        return new Partial(kind, function, bound, keywords);
    }

    /**
     * The argument list a nested partial flattens to: the placeholders of the inner list filled from the
     * outer one, anything the outer list has left over appended.
     *
     * <p>{@code _partial_new}'s merger does the same thing with an {@code itemgetter} at call time; the
     * joined list is what it would produce once the outer values are known, and the count of what is
     * still open is recomputed from it. An outer list with nothing in it leaves the inner list untouched,
     * identity and all.
     */
    private static PyObject[] merged(Partial inner, PyObject[] outer) {
        if (outer.length == 0) {
            return inner.arguments;
        }
        if (inner.placeholders == 0) {
            PyObject[] all = new PyObject[inner.arguments.length + outer.length];
            System.arraycopy(inner.arguments, 0, all, 0, inner.arguments.length);
            System.arraycopy(outer, 0, all, inner.arguments.length, outer.length);
            return all;
        }
        java.util.List<PyObject> joined = new java.util.ArrayList<>(
                inner.arguments.length + outer.length);
        int taken = 0;
        for (PyObject argument : inner.arguments) {
            if (argument == PLACEHOLDER) {
                joined.add(taken < outer.length ? outer[taken] : PLACEHOLDER);
                taken++;
            } else {
                joined.add(argument);
            }
        }
        int consumed = Math.min(inner.placeholders, outer.length);
        for (int i = consumed; i < outer.length; i++) {
            joined.add(outer[i]);
        }
        return joined.toArray(new PyObject[0]);
    }

    private static PyObject updateWrapper(PyObject[] args, String[] kwNames) {
        PyObject[] values = Arguments.parameters("update_wrapper", args, kwNames,
                new String[] {"wrapper", "wrapped", "assigned", "updated"},
                new PyObject[] {null, null, WRAPPER_ASSIGNMENTS, WRAPPER_UPDATES}, 2);
        return copyWrapper(values[0], values[1], values[2], values[3]);
    }

    /** The decorator factory {@code functools.wraps}: the arguments are bound now, the copy happens then. */
    private static PyObject wraps(PyObject[] args, String[] kwNames) {
        PyObject[] values = Arguments.parameters("wraps", args, kwNames,
                new String[] {"wrapped", "assigned", "updated"},
                new PyObject[] {null, WRAPPER_ASSIGNMENTS, WRAPPER_UPDATES}, 1);
        return new PyNativeFunction("decorator", (callArgs, callNames) -> {
            Arguments.exactlyOne("decorator", callArgs, callNames);
            return copyWrapper(callArgs[0], values[0], values[1], values[2]);
        });
    }

    /**
     * {@code update_wrapper} itself: each named attribute of the wrapped function that exists is written
     * onto the wrapper, the named dictionaries are merged into the wrapper's own, and {@code
     * __wrapped__} is set last so that the merge cannot copy one across.
     */
    private static PyObject copyWrapper(
            PyObject wrapper, PyObject wrapped, PyObject assigned, PyObject updated) {
        for (PyObject name : elements(assigned)) {
            String attribute = text(name);
            PyObject value = wrapped.getAttr(attribute);
            if (value != Slots.DECLINED) {
                wrapper.setAttr(attribute, value);
            }
        }
        for (PyObject name : elements(updated)) {
            if (!text(name).equals("__dict__")) {
                continue;
            }
            PyObject source = wrapped.getAttr("__dict__");
            PyObject target = wrapper.getAttr("__dict__");
            if (source instanceof PyDict from && target instanceof PyDict to) {
                PyIterator keys = Slots.iterator(from);
                PyObject key;
                while ((key = keys.nextOrNull()) != null) {
                    to.put(key, from.get(key));
                }
            }
        }
        wrapper.setAttr("__wrapped__", wrapped);
        return wrapper;
    }

    private static java.util.List<PyObject> elements(PyObject iterable) {
        java.util.List<PyObject> items = new java.util.ArrayList<>();
        PyIterator iterator = Slots.iterator(iterable);
        PyObject item;
        while ((item = iterator.nextOrNull()) != null) {
            items.add(item);
        }
        return items;
    }

    private static String text(PyObject name) {
        if (name instanceof PyStr string) {
            return string.getValue();
        }
        throw Slots.typeError("attribute name must be string, not '%s'", name.getType().name());
    }

    /**
     * {@code lru_cache(maxsize=128, typed=False)}: the reference's decorator, minus the statistics.
     *
     * <p>The first argument may be the function itself, which is the bare {@code @lru_cache} spelling
     * 3.14 accepts: a callable maxsize means "the defaults, wrapping this function", as CPython's own
     * {@code elif callable(maxsize)} arm decides.
     */
    private static PyObject lruCache(PyObject[] args, String[] kwNames) {
        PyObject[] values = Arguments.fill("lru_cache", args, kwNames,
                new String[] {"maxsize", "typed"},
                new PyObject[] {PyInt.of(128), PyBool.FALSE});
        if (Slots.isCallable(values[0])) {
            return new Wrapper(values[0], 128);
        }
        int maxsize = values[0] instanceof PyNone ? -1 : Numbers.asIndex(values[0]).intValue();
        return new PyNativeFunction("decorator", (callArgs, callNames) -> {
            Arguments.exactlyOne("decorator", callArgs, callNames);
            return new Wrapper(callArgs[0], maxsize);
        });
    }

    /**
     * The value {@code cmp_to_key}'s key function builds: an item and the comparison that orders it.
     *
     * <p>Only {@code <} reaches a sort, but all six relations are answered from the same integer, which
     * is what the reference's {@code K} does. The negative hash refusal keeps the value out of
     * dictionaries the way {@code __hash__ = None} does in the reference.
     */
    static final class CmpKey extends PyObject {

        private final PyObject comparator;

        private final PyObject item;

        CmpKey(PyObject comparator, PyObject item) {
            super(PyType.CMP_KEY);
            this.comparator = comparator;
            this.item = item;
        }

        /** {@code K.obj}: the item the comparator was handed, which the reference's struct exposes. */
        @Override
        public PyObject getAttr(String name) {
            if (name.equals("obj")) {
                return item;
            }
            return super.getAttr(name);
        }

        @Override
        public PyObject richCompare(CompareOp cmp, PyObject other) {
            if (!(other instanceof CmpKey key)) {
                return PyNotImplemented.INSTANCE;
            }
            PyObject answer = Slots.call(comparator, new PyObject[] {item, key.item}, null);
            int order = Numbers.asIndex(answer).signum();
            return PyBool.of(switch (cmp) {
                case LT -> order < 0;
                case LE -> order <= 0;
                case EQ -> order == 0;
                case NE -> order != 0;
                case GT -> order > 0;
                case GE -> order >= 0;
            });
        }

        @Override
        public long hash() {
            throw Slots.typeError("unhashable type: 'K'");
        }
    }

    /**
     * One memoising wrapper, which is also the type {@code _lru_cache_wrapper}.
     *
     * <p>Keys are built out of the arguments themselves, so a value that can be a dictionary key can
     * be a cache key — including the {@link PySrePattern} that {@code re}'s template cache is keyed
     * by, whose hash is its identity.
     */
    static final class Wrapper extends PyObject {

        private static final Members METHODS = Members.of(PyType.LRU_CACHE_WRAPPER)
                .addField("__wrapped__", "The function this wrapper was made from.",
                        self -> ((Wrapper) self).function)
                .addNoArgument("cache_clear", self -> {
                    ((Wrapper) self).clear();
                    return PyNone.INSTANCE;
                })
                .addNoArgument("cache_info", self -> ((Wrapper) self).info());

        private final PyObject function;

        /** Zero means do not cache, a negative value means no bound. */
        private final int maxsize;

        private final LinkedHashMap<PyObject, PyObject> cache = new LinkedHashMap<>();

        private long hits;

        private long misses;

        Wrapper(PyObject function, int maxsize) {
            super(PyType.LRU_CACHE_WRAPPER);
            this.function = function;
            this.maxsize = maxsize;
        }

        private static PyObject keyOf(PyObject[] args, PyTuple kwNames) {
            int extra = kwNames == null ? 0 : kwNames.size();
            if (extra == 0) {
                return PyTuple.of(args);
            }
            PyObject[] parts = new PyObject[args.length + extra];
            System.arraycopy(args, 0, parts, 0, args.length);
            for (int i = 0; i < extra; i++) {
                parts[args.length + i] = kwNames.at(i);
            }
            return PyTuple.of(parts);
        }

        @Override
        public PyObject call(PyObject[] args, PyTuple kwNames) {
            if (maxsize == 0) {
                return Slots.call(function, args, kwNames);
            }
            PyObject key = keyOf(args, kwNames);
            PyObject cached = cache.get(key);
            if (cached != null) {
                hits++;
                return cached;
            }
            PyObject value = Slots.call(function, args, kwNames);
            misses++;
            if (maxsize > 0 && cache.size() >= maxsize) {
                Iterator<PyObject> eldest = cache.keySet().iterator();
                eldest.next();
                eldest.remove();
            }
            cache.put(key, value);
            return value;
        }

        private void clear() {
            cache.clear();
            hits = 0;
            misses = 0;
        }

        private PyObject info() {
            return PyTuple.of(PyInt.of(maxsize < 0 ? -1 : maxsize), PyInt.of(cache.size()),
                    PyInt.of(hits), PyInt.of(misses));
        }

        @Override
        public long hash() {
            return System.identityHashCode(this);
        }
    }

    /**
     * {@code functools.partial}: a callable with some of its arguments bound.
     *
     * <p>The bound arguments go in front of the ones the call supplies, and the bound keywords are
     * overridden by the call's, which is the merge {@code partial_call} performs. {@code __reduce__}
     * writes the same three-item tuple the C partial writes, and {@code __setstate__} reads it back,
     * so a partial survives a pickle round trip with its function, arguments and keywords.
     */
    static class Partial extends PyObject implements Descriptors.Protocol {

        private static final Members METHODS = Members.of(PyType.PARTIAL)
                .addField("func", "The function to be used by this partial.",
                        self -> ((Partial) self).function)
                .addField("args", "The positional arguments to be used by this partial.",
                        self -> ((Partial) self).bound)
                .addField("keywords", "The keyword arguments to be used by this partial.",
                        self -> ((Partial) self).keywords)
                .addClassNamed("__class_getitem__", (type, args, names) -> {
                    Arguments.exactlyOne("__class_getitem__()", args, names);
                    return PyGenericAlias.of((PyType) type, args[0]);
                })
                .addNoArgument("__reduce__", Partial::reduced)
                .addOne("__setstate__", Partial::restored)
                // CPython 3.14 gives `partial` a `tp_descr_get`, and `inspect` uses it twice: the
                // signature of a partial stored under `__init__`/`__call__` binds the class first, and
                // `ismethoddescriptor` asks only whether the type has the name.
                .add("__get__", "Binds the partial like a function when read off a class.",
                        Descriptors::called);

        private PyObject function;

        private PyObject[] arguments;

        /** The same arguments as a tuple, kept because {@code p.args is p.args} in the reference. */
        private PyTuple bound;

        private PyDict keywords;

        /** {@code partial}'s instance dictionary, which the reference gives every partial a pointer to. */
        private PyDict dictionary = PyDict.empty();

        /** How many of the bound arguments are {@code Placeholder}, or zero for the usual case. */
        private int placeholders;

        Partial(PyType kind, PyObject function, PyObject[] arguments, PyDict keywords) {
            super(kind);
            if (arguments.length > 0 && arguments[arguments.length - 1] == PLACEHOLDER) {
                throw Slots.typeError("trailing Placeholders are not allowed");
            }
            PyIterator keys = Slots.iterator(keywords);
            PyObject key;
            while ((key = keys.nextOrNull()) != null) {
                if (keywords.get(key) == PLACEHOLDER) {
                    throw Slots.typeError("Placeholder cannot be passed as a keyword argument");
                }
            }
            int holes = 0;
            for (PyObject argument : arguments) {
                if (argument == PLACEHOLDER) {
                    holes++;
                }
            }
            this.function = function;
            this.arguments = arguments;
            this.bound = PyTuple.of(arguments);
            this.keywords = keywords;
            this.placeholders = holes;
        }

        // --- the descriptor half ---------------------------------------------------------------

        /**
         * {@code partial_get}: CPython 3.14 made a partial a descriptor, so one stored on a class binds
         * like a function does.
         *
         * <p>A read off the class itself hands back the partial unchanged; a read off a value answers a
         * {@code method} whose call puts that value after the arguments the partial already holds — which
         * is what {@code test_partial_as_method} expects of {@code a.meth}.
         */
        @Override
        public PyObject asAttribute(PyObject obj, PyObject owner) {
            if (obj == null) {
                return this;
            }
            return new PyBoundMethod(obj, this, (receiver, callArgs, callNames) -> {
                PyObject[] withSelf = new PyObject[callArgs.length + 1];
                withSelf[0] = receiver;
                System.arraycopy(callArgs, 0, withSelf, 1, callArgs.length);
                return Slots.call(this, withSelf, PyBoundMethod.keywordTuple(callNames));
            });
        }

        // --- attributes ----------------------------------------------------------------------

        /**
         * A partial keeps a dictionary, so a read is the class first and the value's own entry after it.
         *
         * <p>{@code __dict__} is answered here rather than filed as a row, because the reference's
         * pointer is on the struct: a subclass files its own descriptor when it introduces the storage,
         * and the base's answer is this one.
         */
        @Override
        public PyObject getAttr(String name) {
            if (name.equals("__dict__")) {
                return dictionary;
            }
            return SubclassValue.getAttr(this, dictionary, name);
        }

        /** The three names {@code partial_getset} files as read-only fields. */
        private static final java.util.Set<String> READ_ONLY =
                java.util.Set.of("func", "args", "keywords");

        @Override
        public PyObject setAttr(String name, PyObject value) {
            PyObject hook = Specials.lookUp(getType(), "__setattr__");
            if (hook instanceof PyFunction function) {
                return function.call(new PyObject[] {this, PyStr.of(name), value}, null);
            }
            if (READ_ONLY.contains(name)) {
                throw Slots.attributeError("readonly attribute");
            }
            if (name.equals("__dict__")) {
                if (!(value instanceof PyDict replacement)) {
                    throw Slots.typeError(
                            "__dict__ must be set to a dictionary, not a '%s'",
                            value.getType().filedName());
                }
                dictionary = replacement;
                return PyNone.INSTANCE;
            }
            GenericAttributes.write(this, name, value, dictionary);
            return PyNone.INSTANCE;
        }

        @Override
        public PyObject delAttr(String name) {
            PyObject hook = Specials.lookUp(getType(), "__delattr__");
            if (hook instanceof PyFunction function) {
                return function.call(new PyObject[] {this, PyStr.of(name)}, null);
            }
            if (name.equals("__dict__")) {
                throw Slots.typeError("cannot delete __dict__");
            }
            if (READ_ONLY.contains(name)) {
                throw Slots.attributeError("readonly attribute");
            }
            GenericAttributes.delete(this, name, dictionary);
            return PyNone.INSTANCE;
        }

        @Override
        PyDict attributeStore() {
            return dictionary;
        }

        @Override
        void replaceAttributeStore(PyDict store) {
            dictionary = store;
        }

        @Override
        boolean filedByItsClass(String name) {
            return SubclassValue.filedByItsClass(getType(), name);
        }

        @Override
        public PyObject call(PyObject[] args, PyTuple kwNames) {
            // A class that declares `__call__` owns the slot, exactly as it does in the reference, where
            // `type_new` points `tp_call` at `slot_tp_call` for a heap type that overrides the name.
            return Specials.lookUp(getType(), "__call__") == null
                    ? partialCall(args, kwNames)
                    : SubclassValue.call(this, args, kwNames);
        }

        private PyObject partialCall(PyObject[] args, PyTuple kwNames) {
            int names = kwNames == null ? 0 : kwNames.size();
            int positional = args.length - names;
            PyObject[] all;
            if (placeholders == 0) {
                all = new PyObject[arguments.length + positional];
                System.arraycopy(arguments, 0, all, 0, arguments.length);
                System.arraycopy(args, 0, all, arguments.length, positional);
            } else {
                if (positional < placeholders) {
                    throw Slots.typeError(
                            "missing positional arguments in 'partial' call; expected at least %d,"
                                    + " got %d",
                            placeholders, positional);
                }
                all = new PyObject[arguments.length + positional - placeholders];
                int taken = 0;
                int out = 0;
                for (PyObject argument : arguments) {
                    all[out++] = argument == PLACEHOLDER ? args[taken++] : argument;
                }
                for (int i = taken; i < positional; i++) {
                    all[out++] = args[i];
                }
            }
            if (names == 0 && keywords.size() == 0) {
                return Slots.call(function, all, null);
            }
            PyDict merged = PyDict.empty();
            PyIterator stored = Slots.iterator(keywords);
            PyObject key;
            while ((key = stored.nextOrNull()) != null) {
                merged.put(key, keywords.get(key));
            }
            for (int i = 0; i < names; i++) {
                merged.put(kwNames.at(i), args[positional + i]);
            }
            PyObject[] mergedNames = new PyObject[merged.size()];
            PyObject[] values = new PyObject[merged.size()];
            PyObject[] callArgs = new PyObject[all.length + merged.size()];
            System.arraycopy(all, 0, callArgs, 0, all.length);
            PyIterator entries = Slots.iterator(merged);
            int index = 0;
            while ((key = entries.nextOrNull()) != null) {
                if (!(key instanceof PyStr)) {
                    // `PyObject_Call` refuses the names before the function sees them, which is what a
                    // keyword added to `p.keywords` after the fact reaches.
                    throw Slots.typeError("keywords must be strings");
                }
                mergedNames[index] = key;
                values[index] = merged.get(key);
                index++;
            }
            System.arraycopy(values, 0, callArgs, all.length, values.length);
            return Slots.call(function, callArgs, PyTuple.of(mergedNames));
        }

        @Override
        public boolean isCallable() {
            return true;
        }

        /**
         * {@code partial_repr}: {@code functools.partial(...)} with the class's own name first.
         *
         * <p>The name is the type's module and qualname, which is why a subclass prints itself rather
         * than its base. The {@code ...} is CPython's {@code Py_ReprEnter}: a partial that reaches
         * itself through its own function, an argument or a keyword value is written as an ellipsis.
         */
        @Override
        public String repr() {
            if (enteringRepr(this)) {
                return "...";
            }
            try {
                // Everything the answer is made of is read before anything is formatted: a `__repr__`
                // or `__str__` reached below may set state on this partial (GH-144475), and the answer
                // has to describe the partial as it was when the read began.
                PyType kind = getType();
                String name = kind instanceof PyClass ? kind.qualifiedName() : kind.filedName();
                PyObject callable = function;
                PyObject[] shown = arguments.clone();
                PyObject[] names = new PyObject[keywords.size()];
                PyObject[] values = new PyObject[keywords.size()];
                PyIterator keys = Slots.iterator(keywords);
                PyObject key;
                int index = 0;
                while ((key = keys.nextOrNull()) != null) {
                    names[index] = key;
                    values[index] = keywords.get(key);
                    index++;
                }
                StringBuilder text = new StringBuilder(name).append('(').append(Slots.repr(callable));
                for (PyObject argument : shown) {
                    text.append(", ").append(Slots.repr(argument));
                }
                for (int i = 0; i < index; i++) {
                    text.append(", ").append(Slots.str(names[i])).append('=')
                            .append(Slots.repr(values[i]));
                }
                return text.append(')').toString();
            } finally {
                leavingRepr(this);
            }
        }

        /**
         * {@code partial.__reduce__}, shaped as CPython's C partial shapes it.
         *
         * <p>The callable rebuilds the partial from its function alone, and the state carries the
         * arguments, the keywords and the instance dictionary, which is the order
         * {@code partial_setstate} reads them back in. The function appears twice — once as the
         * constructor argument and once in the state — because the C implementation keeps it in both
         * places rather than trusting the one it was built with.
         */
        private static PyObject reduced(PyObject self) {
            Partial partial = (Partial) self;
            PyObject state = PyTuple.of(partial.function, partial.bound,
                    partial.keywords, partial.dictionary);
            return PyTuple.of(partial.getType(), PyTuple.of(partial.function), state);
        }

        /** {@code partial.__setstate__}, which takes the four-item tuple {@link #reduced} writes. */
        private static PyObject restored(PyObject self, PyObject state) {
            if (!(state instanceof PyTuple items) || items.size() != 4) {
                throw Slots.typeError("invalid partial state");
            }
            PyObject function = items.at(0);
            if (!Slots.isCallable(function) || !(items.at(1) instanceof PyTuple supplied)) {
                throw Slots.typeError("invalid partial state");
            }
            PyDict keywords = plainDict(items.at(2));
            PyDict dictionary = plainDict(items.at(3));
            // A tuple subclass is copied to a plain tuple, which is what `test_setstate_subclasses`
            // reads off `signature()`; an exact one is kept, so `copy.copy` shares the argument list.
            PyTuple bound = supplied.getType() == PyType.TUPLE
                    ? supplied
                    : PyTuple.of(supplied.elements());
            if (bound.size() > 0 && bound.at(bound.size() - 1) == PLACEHOLDER) {
                throw Slots.typeError("trailing Placeholders are not allowed");
            }
            int holes = 0;
            for (int i = 0; i < bound.size(); i++) {
                if (bound.at(i) == PLACEHOLDER) {
                    holes++;
                }
            }
            Partial partial = (Partial) self;
            partial.function = function;
            partial.bound = bound;
            partial.arguments = bound.elements();
            partial.keywords = keywords;
            partial.dictionary = dictionary;
            partial.placeholders = holes;
            return PyNone.INSTANCE;
        }

        /**
         * One of the two mappings a state carries: {@code None} is the empty dict, a dict subclass is
         * copied to a plain one, and anything else is not a state at all.
         */
        private static PyDict plainDict(PyObject value) {
            if (value == PyNone.INSTANCE) {
                return PyDict.empty();
            }
            PyDict body = PyDict.bodyOf(value);
            if (body == null) {
                throw Slots.typeError("invalid partial state");
            }
            if (value.getType() == PyType.DICT) {
                return body;
            }
            PyDict copy = PyDict.empty();
            PyIterator keys = Slots.iterator(body);
            PyObject key;
            while ((key = keys.nextOrNull()) != null) {
                copy.put(key, body.get(key));
            }
            return copy;
        }
    }
}
