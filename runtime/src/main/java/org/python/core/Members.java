package org.python.core;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * The methods a type's values share, as CPython's method definition tables are.
 *
 * One table per type, built once in a static field, and a lookup that hands back a
 * {@link PyBoundBuiltin} carrying the receiver — which is what makes {@code "a".upper} print as
 * {@code <built-in method upper of str object at 0x…>} and compare correctly against itself.
 *
 * <p>A table also remembers which type it belongs to, because the same methods are reachable through
 * the type: {@code str.upper("a")} takes the value as its argument, and CPython answers that with a
 * {@link PyMethodDescriptor} rather than refusing. {@link #tableOf} is how a type finds its table, and
 * installs the one its value class declares when no value of that type has been built yet.
 *
 * <p>Both lookups here walk the type's {@link PyType#mro mro()}, so a type has the methods it inherits
 * and not only the ones it declares: {@code True.bit_length()} reaches the table {@code int} declares,
 * and {@code bool.bit_length} is the same descriptor {@code int.bit_length} gives.
 *
 * Names here are the Python-visible ones only; a dunder is a slot on {@link PyObject} and is answered
 * there, because the interpreter calls slots directly rather than looking them up as attributes.
 */
final class Members {

    /** A method taking one argument, checked for the caller. */
    interface One {
        PyObject apply(PyObject self, PyObject argument);
    }

    /** A method of the type rather than of one of its values, with the type kept apart from the call. */
    interface OnType {
        PyObject apply(PyObject type, PyObject[] args, String[] kwNames);
    }

    /** Each table by the type it was built for, which is what a lookup on the class consults. */
    private static final Map<PyType, Members> REGISTRY = new ConcurrentHashMap<>();

    /**
     * The class that declares each built-in type's table.
     *
     * <p>A table is a static field, so Java initializes it only when the class is first used — and a
     * script that only ever asks {@code set.add} has never made a set. {@link #tableOf} initializes the
     * class named here, which is what makes a type's members answerable before any value of it exists.
     */
    private static final Map<PyType, Class<?>> VALUE_CLASSES = Map.ofEntries(
            Map.entry(PyType.INT, PyInt.class),
            // `Format` is an int whose four members are filed as values, and a program asks
            // `Format.VALUE` before the interpreter has had a reason to make one.
            Map.entry(PyType.FORMAT, PyFormat.class),
            Map.entry(PyType.FLOAT, PyFloat.class),
            Map.entry(PyType.COMPLEX, PyComplex.class),
            Map.entry(PyType.STR, PyStr.class),
            Map.entry(PyType.BYTES, PyBytes.class),
            Map.entry(PyType.BYTEARRAY, PyByteArray.class),
            Map.entry(PyType.ARRAY, PyArray.class),
            Map.entry(PyType.MEMORYVIEW, PyMemoryView.class),
            Map.entry(PyType.PICKLE_BUFFER, PyPickleBuffer.class),
            Map.entry(PyType.INCREMENTAL_NEWLINE_DECODER, PyIncrementalNewlineDecoder.class),
            Map.entry(PyType.TUPLE, PyTuple.class),
            Map.entry(PyType.LIST, PyList.class),
            Map.entry(PyType.DICT, PyDict.class),
            // `_queue.SimpleQueue` is built by its module before any value exists, but its members
            // still have to answer through the type when the module dict is inspected.
            Map.entry(PyType.SIMPLE_QUEUE, PySimpleQueue.class),
            // `frame.f_locals` is a mapping built from slots, and its `get`/`keys`/... are registered on
            // the proxy's own class rather than on the frame's.
            Map.entry(PyType.FRAME_LOCALS, PyFrameLocals.class),
            Map.entry(PyType.SET, PySet.class),
            Map.entry(PyType.FROZENSET, PySet.class),
            // The three dict views declare their method lists in one place, so their tables belong to that
            // class too: `dict_keys.__reversed__` is answerable whether or not a view has ever been made.
            Map.entry(PyType.DICT_KEYS, DictViews.class),
            Map.entry(PyType.DICT_VALUES, DictViews.class),
            Map.entry(PyType.DICT_ITEMS, DictViews.class),
            // A code object's values are made by whichever front-end reads one, so its table belongs to no
            // value class: CodeMembers declares it, and is loaded when a code object is.
            Map.entry(PyType.CODE, CodeMembers.class),
            Map.entry(PyType.GENERATOR, PyGenerator.class),
            // The three async-family types are made by `RETURN_GENERATOR` and by `__await__`, so their
            // tables are filed from the classes that declare them rather than from a builtins dict.
            Map.entry(PyType.COROUTINE, PyCoroutine.class),
            Map.entry(PyType.ASYNC_GENERATOR, PyAsyncGenerator.class),
            Map.entry(PyType.COROUTINE_WRAPPER, PyCoroutineWrapper.class),
            // The one named sequence is declared by its value class too, so that asking the type for a
            // field works before the interpreter has built the value it files.
            Map.entry(PyType.VERSION_INFO, PyVersionInfo.class),
            // The interpreter's async-generator hook pair, declared by its value class for the same
            // reason: `type(sys.get_asyncgen_hooks()).n_fields` answers without a call having been made.
            Map.entry(PyType.ASYNCGEN_HOOKS, PyAsyncGenHooks.class),
            // `time.struct_time` is the other named sequence, and its table is read through the type for the
            // same reason: `struct_time.n_fields` answers before `gmtime` has ever been called.
            Map.entry(PyType.STRUCT_TIME, PyStructTime.class),
            // `resource.struct_rusage` answers its sixteen names through the type too, so a program can
            // read `struct_rusage.n_fields` without any usage sample having been taken.
            Map.entry(PyType.STRUCT_RUSAGE, ResourceModule.StructRusage.class),
            // The ten members of `_typing` are declared by the module that builds them, so a program can
            // read `TypeVar.__name__` or ask `Union[int]` before making any value of its own.
            Map.entry(PyType.TYPE_VAR, TypingModule.class),
            Map.entry(PyType.PARAM_SPEC, TypingModule.class),
            Map.entry(PyType.TYPE_VAR_TUPLE, TypingModule.class),
            Map.entry(PyType.PARAM_SPEC_ARGS, TypingModule.class),
            Map.entry(PyType.PARAM_SPEC_KWARGS, TypingModule.class),
            Map.entry(PyType.TYPE_ALIAS_TYPE, TypingModule.class),
            Map.entry(PyType.TYPING_GENERIC, TypingModule.class),
            Map.entry(PyType.UNION_TYPE, TypingModule.class),
            // `os.stat_result` answers its fifteen names through the type as well; `os.stat` has not had
            // to be called for `stat_result.n_fields` to be readable.
            Map.entry(PyType.STAT_RESULT, PyStatResult.class),
            // `posix.uname_result` and `posix.times_result` answer their counts through the type too:
            // `os.times_result.n_fields` is readable before `os.times()` has made a value.
            Map.entry(PyType.UNAME_RESULT, PyUnameResult.class),
            Map.entry(PyType.TIMES_RESULT, PyTimesResult.class),
            // `os.terminal_size` is a two-field named sequence whose table is readable from the type
            // before `shutil.get_terminal_size` has answered anything.
            Map.entry(PyType.TERMINAL_SIZE, PyTerminalSize.class),
            // `collections.deque` declares eleven methods and one read-only field, all of which are
            // askable through the type before any deque has been built.
            Map.entry(PyType.DEQUE, PyDeque.class),
            // The seven-item registry entry, which `_codecs` builds without the `codecs` module.
            Map.entry(PyType.CODEC_INFO, PyCodecInfo.class),
            // A slice is made by the compiler for every extended subscript, but a program can ask the type
            // for its two rows before any value exists, so `PySlice` is loaded to file them.
            Map.entry(PyType.SLICE, PySlice.class),
            // The four rows `range` declares are askable through the type before any range is built, and
            // the three fields beside them are read from the same table, so `PyRange` is loaded to file all
            // seven.
            Map.entry(PyType.RANGE, PyRange.class),
            // `_struct.Struct` files two fields and five methods; the module that compiled the format
            // owns the class, so its table is loaded whenever the type is asked about.
            Map.entry(PyType.STRUCT, StructModule.Struct.class),
            // `unicodedata.UCD` files thirteen readers and one field; the module owns the class, so
            // its table is registered when the module that makes the one value is initialized.
            Map.entry(PyType.UCD, UnicodeDataModule.Ucd.class),
            // `_csv`'s three types: `csv.py` subclasses `_csv.Dialect` before a dialect exists, and
            // the reader and writer answer `dialect`/`line_num`/`writerow` from tables of their own.
            Map.entry(PyType.CSV_DIALECT, CsvModule.CsvDialect.class),
            Map.entry(PyType.CSV_READER, CsvModule.CsvReader.class),
            Map.entry(PyType.CSV_WRITER, CsvModule.CsvWriter.class),
            // `_json.make_scanner` files six read-only fields, which are askable through the type
            // before `json` has made the scanner it keeps as `scan_once`.
            Map.entry(PyType.JSON_SCANNER, JsonModule.Scanner.class),
            Map.entry(PyType.JSON_ENCODER, JsonModule.Encoder.class),
            // Both cursors a range hands out declare the same three rows, over two bodies, so one class
            // files both tables — and `range_iterator.__setstate__` is askable before a cursor exists.
            Map.entry(PyType.RANGE_ITERATOR, RangeIterators.class),
            Map.entry(PyType.LONG_RANGE_ITERATOR, RangeIterators.class),
            // Six cursors over four sequence types file the same three rows each, so one class files all
            // six tables — and `list_iterator.__setstate__` is askable before any list has been iterated.
            Map.entry(PyType.LIST_ITERATOR, SequenceIterators.class),
            Map.entry(PyType.LIST_REVERSE_ITERATOR, SequenceIterators.class),
            Map.entry(PyType.TUPLE_ITERATOR, SequenceIterators.class),
            Map.entry(PyType.BYTES_ITERATOR, SequenceIterators.class),
            Map.entry(PyType.STR_ITERATOR, SequenceIterators.class),
            Map.entry(PyType.STR_ASCII_ITERATOR, SequenceIterators.class),
            // The two hash tables file two rows each over seven cursors, so one class files all seven tables
            // — and `dict_keyiterator.__reduce__` is askable before any dictionary has been iterated.
            Map.entry(PyType.DICT_KEY_ITERATOR, HashIterators.class),
            Map.entry(PyType.DICT_VALUE_ITERATOR, HashIterators.class),
            Map.entry(PyType.DICT_ITEM_ITERATOR, HashIterators.class),
            Map.entry(PyType.DICT_REVERSE_KEY_ITERATOR, HashIterators.class),
            Map.entry(PyType.DICT_REVERSE_VALUE_ITERATOR, HashIterators.class),
            Map.entry(PyType.DICT_REVERSE_ITEM_ITERATOR, HashIterators.class),
            Map.entry(PyType.SET_ITERATOR, HashIterators.class),
            // The cursor `reversed` makes for a sequence with no walk of its own declares three rows, and
            // asks them before any cursor exists: `Reversed` is loaded to file them.
            Map.entry(PyType.REVERSED, Reversed.class),
            // The four cursor builtins are types, and each files its own book beside the two slot wrappers:
            // one row for `enumerate` and `filter`, two for `zip` and `map`. `Enumerate` holds the first
            // because its creator is hand-written; `BuiltinCursors` holds the other three because they differ
            // only in the walks they run.
            Map.entry(PyType.ENUMERATE, Enumerate.class),
            Map.entry(PyType.ZIP, BuiltinCursors.class),
            Map.entry(PyType.MAP, BuiltinCursors.class),
            Map.entry(PyType.FILTER, BuiltinCursors.class),
            // The two binary layers under `sys.stdin` file their rows beside their values, so a question
            // asked of the type — `BufferedReader.peek` — is answerable the same way as one asked of the
            // stream itself.
            Map.entry(PyType.BUFFERED_READER, PyBufferedReader.class),
            Map.entry(PyType.BUFFERED_WRITER, PyBufferedReader.class),
            Map.entry(PyType.BUFFERED_RANDOM, PyBufferedReader.class),
            Map.entry(PyType.BUFFERED_RW_PAIR, PyBufferedRWPair.class),
            Map.entry(PyType.FILE_IO, PyFileIO.class),
            // The four abstract bases under `_io` file their rows in one class, because they are one
            // family of stubs: `_IOBase.seek` and `_BufferedIOBase.read` are askable through the type
            // before any base value exists.
            Map.entry(PyType.IO_BASE, IoBases.class),
            Map.entry(PyType.TEXT_IO_BASE, IoBases.class),
            Map.entry(PyType.RAW_IO_BASE, IoBases.class),
            Map.entry(PyType.BUFFERED_IO_BASE, IoBases.class),
            // The two in-memory streams file their rows beside their values, so `_io.StringIO.readline`
            // is askable through the type before any stream exists.
            Map.entry(PyType.STRING_IO, PyStringIO.class),
            Map.entry(PyType.BYTES_IO, PyBytesIO.class),
            // The three reference types file their rows in the two classes that make them: a proxy
            // answers every attribute through the object it stands for, so it has no rows of its own.
            Map.entry(PyType.WEAK_REFERENCE, PyWeakRef.class),
            Map.entry(PyType.WEAK_PROXY, PyWeakProxy.class),
            Map.entry(PyType.WEAK_CALLABLE_PROXY, PyWeakProxy.class),
            // Every spec the finder answers carries a loader of this class, and a program asks it for
            // its filename before any module has been imported, so the table is filed by its value class.
            Map.entry(PyType.SOURCE_FILE_LOADER, PySourceFileLoader.class),
            // A spec made for a `.pyc` names this loader, and its `get_filename`/`is_package` are asked
            // before the refusal that `get_code` gives, so the table is filed by its value class too.
            Map.entry(PyType.SOURCELESS_FILE_LOADER, PySourcelessFileLoader.class),
            // `zipimport.zipimporter` files its eleven rows the same way: `zipimporter.find_spec` is
            // asked of the type before any archive has been opened.
            Map.entry(PyType.ZIP_IMPORTER, PyZipImporter.class),
            // The directory importer and the namespace package's path and loader are asked for their
            // methods through their types before any of them has been built, so each files its table
            // from its own class.
            Map.entry(PyType.FILE_FINDER, PyFileFinder.class),
            Map.entry(PyType.NAMESPACE_PATH, PyNamespacePath.class),
            Map.entry(PyType.NAMESPACE_LOADER, PyNamespaceLoader.class),
            // `re` takes both types from values it compiles at import, and a program can ask the type
            // for `Pattern.groupindex` or `Match.regs` before either value exists.
            Map.entry(PyType.SRE_PATTERN, PySrePattern.class),
            Map.entry(PyType.SRE_MATCH, PySreMatch.class),
            // The wrapper `functools.lru_cache` returns files three rows, and `cache_clear` is asked
            // through the type by `re.purge` even before a template has been cached.
            Map.entry(PyType.LRU_CACHE_WRAPPER, FunctoolsModule.Wrapper.class),
            // `cmp_to_key`'s key class files only the `__hash__ = None` that makes it unhashable, and
            // `collections.abc.Hashable` reads that table before any key has been made.
            Map.entry(PyType.CMP_KEY, FunctoolsModule.class),
            // `partial` files three read-only fields over its value class, so the table is loaded
            // whenever a program asks the type for `func`, `args` or `keywords`.
            Map.entry(PyType.PARTIAL, FunctoolsModule.Partial.class),
            // `warnings` asks `_contextvars` for these three names before any variable exists, and a
            // program reads `Token.MISSING` off the token it was handed rather than off the class.
            Map.entry(PyType.CONTEXT, PyContext.class),
            Map.entry(PyType.CONTEXT_VAR, PyContextVar.class),
            Map.entry(PyType.CONTEXT_TOKEN, PyContextToken.class),
            // `random.py` is `class Random(_random.Random)` and asks `super().seed(a)` before any
            // generator exists, so the table has to be reachable through the type alone.
            Map.entry(PyType.RANDOM, RandomModule.Random.class),
            // `os.walk` asks a DirEntry for its methods before a cursor has handed one out, and
            // `os.scandir` is itself a name `os` takes from `posix`.
            Map.entry(PyType.DIR_ENTRY, Scandir.class),
            Map.entry(PyType.SCANDIR_ITERATOR, Scandir.class),
            // The three `_asyncio` types file their rows from the module that makes them, so a question
            // asked of the type — `Task.get_name`, `Future._state` — is answerable before any value
            // exists and without the module having been registered.
            Map.entry(PyType.ASYNC_FUTURE, AsyncioModule.class),
            Map.entry(PyType.ASYNC_TASK, AsyncioModule.class),
            Map.entry(PyType.ASYNC_FUTURE_ITER, AsyncioModule.class));

    private final PyType owner;

    /** Built during the value class's own initialization, then only read. */
    private final Map<String, PyBoundMethod.Body> entries = new LinkedHashMap<>();

    /**
     * The methods this type declares that take no receiver: {@code bytes.maketrans}.
     *
     * <p>One object per name, held here rather than in {@link #values}, because the two differ in what a
     * read hands out: a value is the object the dictionary holds, and these are answered identically from
     * the type and from any value of it, which is what a {@code staticmethod} in a built-in type is.
     */
    private final Map<String, PyNativeFunction> statics = new LinkedHashMap<>();

    /**
     * The same static methods as the dictionary holds them: wrapped in a {@code staticmethod}.
     *
     * <p>CPython's {@code bytes.__dict__['maketrans']} is the wrapper, and its {@code __get__} hands back
     * the function underneath — which is why the entry reads as a {@code staticmethod} while the attribute
     * read of the same name reads as a function. Two answers, so two objects, and the one the read gives is
     * the one {@link #statics} keeps so that a value and its type still come back with the same method.
     */
    private final Map<String, PyObject> published = new LinkedHashMap<>();

    /** The methods whose first argument is the type itself: {@code bytes.fromhex}. */
    private final Map<String, PyNativeFunction> classMethods = new LinkedHashMap<>();

    /**
     * The names this type files as storage rather than as behaviour: {@code sys.version_info}'s five
     * fields, each a {@link PyMemberDescriptor} the dictionary holds once.
     */
    private final Map<String, PyMemberDescriptor> fields = new LinkedHashMap<>();

    /**
     * The plain values a type's dictionary holds, which are neither methods nor fields: {@code
     * sys.version_info} files its three counts and its {@code __match_args__} that way, and a value read
     * of one is the value itself rather than something a descriptor answers.
     */
    private final Map<String, PyObject> values = new LinkedHashMap<>();

    /**
     * The sentences the table's bodies were written beside.
     *
     * <p>CPython keeps each one in the {@code PyMethodDef} next to the function pointer, so it belongs to
     * the type rather than to a read of it, and a bound method and its descriptor answer with the same
     * text. A name the reference files with no {@code ml_doc} at all is absent here, and answers {@code
     * __doc__} with {@code None} in both runtimes.
     */
    private final Map<String, String> docs = new LinkedHashMap<>();

    /**
     * The {@code PyMethodDef} flag of each row registered with one that carries a table of its own.
     *
     * <p>{@link #addNoArgument} files {@code METH_NOARGS} and {@link #addOne} {@code METH_O} because that is
     * what CPython writes beside those two shapes of function pointer, and {@code signature_from_flags}
     * cuts a table out of them for a row whose {@code ml_doc} names none — {@code int.conjugate} and its
     * three whole-number neighbours, and {@code str}'s and {@code bytes}' {@code __getnewargs__} among
     * them. Every other name of {@link #entries} is absent, because a body handed an argument list and
     * keyword names is registered with a convention the rule answers {@code null} for: its table can only
     * come from its text.
     */
    private final Map<String, Integer> flags = new LinkedHashMap<>();

    /** Made on the first lookup through the type, which is why this one is concurrent. */
    private final Map<String, PyObject> descriptors = new ConcurrentHashMap<>();

    private Members(PyType owner) {
        this.owner = owner;
    }

    static Members of(PyType type) {
        Members methods = new Members(type);
        REGISTRY.put(type, methods);
        return methods;
    }

    /**
     * The methods of {@code other} under the names given, filed in this table as its own.
     *
     * <p>A bytearray answers most of the questions a bytes does, with the same bodies and the same words,
     * but names itself in the few messages that mention the receiver's type and hands back a bytearray
     * rather than a bytes. The bodies are shared; the table is not, because each type's table also owns
     * the descriptors a read of the <em>type</em> hands out. The docs come along for the ride, and a name
     * this table later documents again wins.
     */
    Members adopt(Members other, String... names) {
        for (String name : names) {
            PyBoundMethod.Body body = other.entries.get(name);
            if (body != null) {
                Integer flag = other.flags.get(name);
                if (flag != null
                        && (flag == PyNativeFunction.METH_NOARGS || flag == PyNativeFunction.METH_O)) {
                    // The check these two shapes were registered with names the declaring type, and the
                    // declaring type is now this table's owner, not the one the body came from: without
                    // this the refusal for `bytearray(b'').capitalize(1)` would say bytes.
                    body = requalified(flag, owner, name, body);
                }
                entries.put(name, body);
                String text = other.docs.get(name);
                if (text != null) {
                    docs.put(name, text);
                }
                if (flag != null) {
                    flags.put(name, flag);
                }
            }
        }
        return this;
    }

    /** {@code body}, with the arity check of {@code flag} stated in {@code declared}'s own name first. */
    private static PyBoundMethod.Body requalified(
            int flag, PyType declared, String name, PyBoundMethod.Body body) {
        String qualified = declared.name() + "." + name + "()";
        return (self, args, kwNames) -> {
            if (flag == PyNativeFunction.METH_NOARGS) {
                Arguments.none(qualified, args, kwNames);
            } else {
                Arguments.exactlyOne(qualified, args, kwNames);
            }
            return body.apply(self, args, kwNames);
        };
    }

    /**
     * The table {@code type} declares, installing it if this is the first time the type has been asked.
     *
     * @return the table, or null when the type declares no methods of its own — a class built by
     *     {@link Classes} holds its members in a namespace, and {@code object} has none
     */
    static Members tableOf(PyType type) {
        Members methods = REGISTRY.get(type);
        if (methods != null) {
            return methods;
        }
        Class<?> values = VALUE_CLASSES.get(type);
        if (values == null) {
            return null;
        }
        try {
            Class.forName(values.getName(), true, Members.class.getClassLoader());
        } catch (ClassNotFoundException declaredInThisRuntime) {
            throw Slots.runtimeError(
                    "the value class " + values.getName() + " is not on the class path");
        }
        return REGISTRY.get(type);
    }

    /**
     * The method named {@code name} that {@code self}'s type inherits, bound to {@code self}.
     *
     * <p>The walk is the type's lookup order, so a bool is answered by the methods int declares. The
     * bound method keeps the receiver Python asked for — {@code True.bit_length.__self__} is the bool,
     * and {@code LOAD_ATTR} recognises it as already bound — while the Java body is given the value its
     * own type can read, since it casts to {@link PyInt} rather than to {@link PyBool}. See
     * {@link PyObject#adaptedFor}.
     *
     * @return the bound method, or {@link Slots#DECLINED} when no type in the order declares it
     */
    static PyObject find(PyObject self, String name) {
        for (PyType owner : self.getType().mro()) {
            Members methods = tableOf(owner);
            if (methods == null) {
                continue;
            }
            PyObject bound = methods.bind(self, name);
            if (bound != Slots.DECLINED) {
                return bound;
            }
        }
        return Slots.DECLINED;
    }

    /**
     * {@code self.name} for a name the type files that is not a method.
     *
     * <p>A field is answered through its descriptor, so the receiver is checked against the type that
     * declares it exactly as a read of the descriptor from outside checks it; a plain value is the
     * dictionary's own entry and needs no checking, because every value of the type is asked with the
     * same object.
     *
     * @return the answer, or {@link Slots#DECLINED} when no type in the order files the name
     */
    static PyObject filed(PyObject self, String name) {
        for (PyType owner : self.getType().mro()) {
            Members methods = tableOf(owner);
            if (methods == null) {
                continue;
            }
            PyMemberDescriptor field = methods.fields.get(name);
            if (field != null) {
                return Descriptors.get(field, self, self.getType());
            }
            PyObject value = methods.values.get(name);
            if (value != null) {
                return value;
            }
        }
        return Slots.DECLINED;
    }

    /**
     * Whether {@code self}'s type files {@code name}, and whether a filed name is a field.
     *
     * <p>The two answers choose between CPython's three refusals of a write: a field is refused by its
     * descriptor with {@code readonly attribute}, a filed name that is not a descriptor is refused by the
     * generic setter, and a name nobody files is refused because the value has no dictionary.
     */
    static boolean files(PyObject self, String name) {
        for (PyType owner : self.getType().mro()) {
            Members methods = tableOf(owner);
            if (methods != null && methods.files(name)) {
                return true;
            }
        }
        return false;
    }

    /** Whether {@code name} is one of {@code self}'s type's fields rather than a method or a value. */
    static boolean filesField(PyObject self, String name) {
        for (PyType owner : self.getType().mro()) {
            Members methods = tableOf(owner);
            if (methods != null && methods.fields.containsKey(name)) {
                return true;
            }
        }
        return false;
    }

    /** The full form, for a method that checks its own arguments or accepts keywords. */
    Members add(String name, PyBoundMethod.Body body) {
        entries.put(name, body);
        return this;
    }

    /**
     * A method with the sentence CPython's {@code PyMethodDef} carries beside it.
     *
     * <p>{@code __doc__} is read from the table rather than from a call, so the descriptor and the method
     * bound to a value answer with the same text — which is what {@code version_info.__replace__.__doc__}
     * and {@code version_info().replace.__doc__} are in CPython.
     */
    Members add(String name, String doc, PyBoundMethod.Body body) {
        add(name, body);
        docs.put(name, doc);
        return this;
    }

    /**
     * A row CPython registers with {@code METH_METHOD}: it wants the class the read ran on.
     *
     * <p>Its body here needs nothing more than the receiver, but the flag still decides what
     * {@code __get__} accepts, so it is filed with the descriptor the type's dictionary hands out.
     */
    Members addRevealingClass(String name, PyBoundMethod.Body body) {
        add(name, body);
        flags.put(name, PyNativeFunction.METH_METHOD);
        return this;
    }

    /**
     * A field: one of the items underneath, reached by name and never written.
     *
     * <p>The declaration order is the item order, which is what makes {@code major} the first item of a
     * {@code sys.version_info} and {@code serial} the fifth. CPython builds the same table from a
     * {@code PyMemberDef} array whose offsets are the field indices, and marks every one of them
     * {@code Py_READONLY}; the doc is that array's, not a docstring.
     */
    Members addField(String name, String doc) {
        fields.put(name, new PyMemberDescriptor(owner, name, fields.size(), doc));
        return this;
    }

    /** A field read by a body rather than by an index into the value's items. */
    Members addField(String name, String doc, PyMemberDescriptor.Reader reader) {
        fields.put(name, new PyMemberDescriptor(owner, name, doc, reader, null));
        return this;
    }

    /** A value the type's dictionary holds, of the kind {@code n_fields} and {@code __match_args__} are. */
    Members addValue(String name, PyObject value) {
        values.put(name, value);
        return this;
    }

    /** {@code upper()}, {@code bit_length()}: no arguments, and the message says so in CPython's words. */
    Members addNoArgument(String name, Function<PyObject, PyObject> body) {
        String qualified = owner.name() + "." + name + "()";
        add(name, (self, args, kwNames) -> {
            Arguments.none(qualified, args, kwNames);
            return body.apply(self);
        });
        flags.put(name, PyNativeFunction.METH_NOARGS);
        return this;
    }

    /** The same, with the sentence that {@code PyMethodDef} carries beside it. */
    Members addNoArgument(String name, String doc, Function<PyObject, PyObject> body) {
        addNoArgument(name, body);
        docs.put(name, doc);
        return this;
    }

    /** {@code append(x)}, {@code join(x)}: exactly one argument. */
    Members addOne(String name, One body) {
        String qualified = owner.name() + "." + name + "()";
        add(name, (self, args, kwNames) -> {
            Arguments.exactlyOne(qualified, args, kwNames);
            return body.apply(self, args[0]);
        });
        flags.put(name, PyNativeFunction.METH_O);
        return this;
    }

    /** The same, with the sentence that {@code PyMethodDef} carries beside it. */
    Members addOne(String name, String doc, One body) {
        addOne(name, body);
        docs.put(name, doc);
        return this;
    }

    /**
     * The sentence CPython's {@code PyMethodDef} files beside a name this table already holds.
     *
     * <p>Filed apart from the registration calls because the text is the clinic's and runs to ten lines a
     * name, which would bury the table it belongs to; {@code bytes_methods} keeps the two in one row and
     * this keeps them in two. Whichever shape the name has, the sentence goes where CPython reads it from:
     * on the function itself for a class method or a static one, whose {@code ml_doc} is that field, and in
     * this table's own sentences for a method the descriptor and every method bound from it read.
     */
    Members document(String name, String text) {
        PyNativeFunction noReceiver = statics.get(name);
        if (noReceiver != null) {
            PyNativeFunction withText = noReceiver.documented(text);
            statics.put(name, withText);
            published.put(name, PyStaticMethod.filed(withText));
            return this;
        }
        PyNativeFunction onType = classMethods.get(name);
        if (onType != null) {
            classMethods.put(name, onType.documented(text));
            return this;
        }
        docs.put(name, text);
        return this;
    }

    /**
     * A method that takes no receiver: {@code bytes.maketrans}.
     *
     * <p>The one function in {@link #statics} answers for the type and for every value of it, because
     * CPython's {@code staticmethod} descriptor hands back the function it wraps — {@code bytes.maketrans
     * is b''.maketrans} is true — and its {@code __self__} is {@code None}, not the type it belongs to.
     * The dictionary holds the wrapper around that function, so {@code bytes.__dict__['maketrans']} reads
     * as a {@code staticmethod} and {@code bytes.maketrans} as the function, which is what
     * {@link #published} keeps the two apart for. That wrapper is the one a method table files — it was
     * never handed a function to {@code functools_wraps}, so it answers none of {@code __name__},
     * {@code __qualname__} or {@code __module__}, exactly as {@code str.__dict__['maketrans']} is silent.
     */
    Members addStatic(String name, PyNativeFunction.Body body) {
        PyNativeFunction function = PyNativeFunction.declaredBy(owner, name, body);
        statics.put(name, function);
        published.put(name, PyStaticMethod.filed(function));
        return this;
    }

    /**
     * A method whose first argument is the type it was read from: {@code bytes.fromhex}.
     *
     * <p>A fresh object per read, which is CPython's too: {@code bytes.fromhex is bytes.fromhex} is
     * false, and {@code __self__} names the type the read was made through — not the one that declares
     * the name, which is why the table keeps these with no receiver attached and lets {@link #describe}
     * hand the read to {@link Descriptors}. The body is handed the arguments of the call rather than
     * that type, because {@code fromhex} builds a {@code bytes} and nothing else — a method that builds
     * a value <em>of the type it was reached through</em> is {@link #addClassNamed}.
     */
    Members addClass(String name, PyNativeFunction.Body body) {
        classMethods.put(
                name,
                PyNativeFunction.onType(
                        owner,
                        name,
                        (args, kwNames) -> body.apply(
                                java.util.Arrays.copyOfRange(args, 1, args.length), kwNames)));
        return this;
    }

    /**
     * A class method the body sees the type of: {@code int.from_bytes}.
     *
     * <p>CPython hands {@code METH_CLASS} methods their type and, when it is not the one that declared
     * them, calls it with the value it worked out — which is what makes {@code bool.from_bytes(b'\xff')}
     * {@code True} rather than {@code 255}. Stripping the receiver, as {@link #addClass} does, would
     * throw that rule away, so the body is given the type it was reached through and the call's own
     * arguments apart from it. That type is the one the <em>read</em> ran on, which is why this table
     * holds the function unbound and {@link PyNativeFunction} answers the read.
     */
    Members addClassNamed(String name, OnType body) {
        return addClassNamed(name, null, body);
    }

    /** The same, with the sentence that {@code PyMethodDef} carries beside it. */
    Members addClassNamed(String name, String doc, OnType body) {
        classMethods.put(
                name,
                PyNativeFunction.onType(
                                owner,
                                name,
                                (args, kwNames) -> body.apply(
                                        args[0],
                                        java.util.Arrays.copyOfRange(args, 1, args.length),
                                        kwNames))
                        .documented(doc));
        return this;
    }

    /**
     * The method named {@code name}, bound to {@code self}, or a refusal if this type has no such method.
     *
     * <p>{@code self} is kept as the receiver and only the body sees the adapted one, so that a method a
     * bool inherits from int still reports itself as {@code bool.bit_length} while {@code int}'s body reads
     * the integer it stands for. {@code method_get} makes a fresh {@code PyCFunctionObject} per read and
     * {@code PyCFunction_NewEx} is handed a null module, which is what the copy made here answers for
     * {@code __module__} until a program writes the one name of this kind that takes a write.
     */
    PyObject bind(PyObject self, String name) {
        PyNativeFunction noReceiver = statics.get(name);
        if (noReceiver != null) {
            return noReceiver;
        }
        PyNativeFunction onType = classMethods.get(name);
        if (onType != null) {
            return onType.withReceiver(self.getType());
        }
        PyBoundMethod.Body body = entries.get(name);
        if (body == null) {
            return Slots.DECLINED;
        }
        return new PyBoundBuiltin(
                name, docs.get(name), flags.getOrDefault(name, 0), body, self, self.adaptedFor(owner));
    }

    /**
     * The method named {@code name} as the type's own, unbound.
     *
     * <p>CPython hands out the same descriptor from the type's dictionary every time it is asked, so
     * {@code list.append is list.append} is true; the table keeps one per name for the same reason. A
     * field is handed out the same way — its descriptor is built with the table, not per read — and a
     * value filed in the dictionary is handed out as itself, because that is what the dictionary holds.
     */
    PyObject describe(String name) {
        PyMemberDescriptor field = fields.get(name);
        if (field != null) {
            return field;
        }
        PyObject filed = values.get(name);
        if (filed != null) {
            return filed;
        }
        PyNativeFunction noReceiver = statics.get(name);
        if (noReceiver != null) {
            // The wrapper rather than the function: CPython's dictionary holds a `staticmethod` here and
            // its descriptor hands back the function underneath, which is what makes the entry read as a
            // `staticmethod` while `bytes.maketrans` reads as a function.
            return published.get(name);
        }
        PyNativeFunction onType = classMethods.get(name);
        if (onType != null) {
            // Unbound, so that the type asking is the one the read attaches: CPython's dictionary holds
            // a classmethod_descriptor here, not the method, and its getter names the class it was read
            // through rather than the one that declared it.
            return onType;
        }
        if (!defines(name)) {
            return Slots.DECLINED;
        }
        // The nought is CPython's default case: a row registered with neither METH_NOARGS nor METH_O has no
        // flag to cut a table from, so its text is the only place one can come from.
        return descriptors.computeIfAbsent(
                name,
                key -> new PyMethodDescriptor(owner, key, docs.get(key), flags.getOrDefault(key, 0)));
    }

    /** Whether this type defines that method at all, which {@code hasattr} and {@code in} both ask. */
    boolean defines(String name) {
        return entries.containsKey(name) || statics.containsKey(name) || classMethods.containsKey(name);
    }

    /** Whether this type files the name at all, as a method, a field or a value. */
    boolean files(String name) {
        return defines(name) || fields.containsKey(name) || values.containsKey(name);
    }

    /** The names Python sees, in declaration order, for {@code dir()}. */
    String[] names() {
        java.util.List<String> all = new java.util.ArrayList<>(entries.keySet());
        all.addAll(statics.keySet());
        all.addAll(classMethods.keySet());
        all.addAll(fields.keySet());
        all.addAll(values.keySet());
        return all.toArray(new String[0]);
    }
}
