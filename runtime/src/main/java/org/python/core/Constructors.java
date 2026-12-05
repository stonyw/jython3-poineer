package org.python.core;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Calling a type, which is how every value in the language is built: {@code int(x)},
 * {@code list(iterable)}, {@code ValueError("boom")}.
 *
 * Dispatch is by identity against {@link PyType}'s constants — the same thing CPython does with a
 * {@code tp_new} slot per type, at the same cost. Exception classes are the one group matched by
 * relation rather than by enumeration: any class under {@code BaseException} builds a
 * {@link PyBaseException}, so {@code class MyError(ValueError)} needs nothing new here once the class
 * system lands at M3.
 *
 * Every refusal is worded as CPython 3.14 words it, and that is not decoration. The builtins belong
 * to three different argument-signature families and each says so differently: {@code int} and
 * {@code bytes} name their parameters ({@code int() got an unexpected keyword argument 'x'}),
 * {@code list}, {@code range} and {@code slice} refuse keywords outright
 * ({@code range() takes no keyword arguments}), and the legacy count family names itself bare
 * ({@code bool expected at most 1 argument, got 2}). CPython's own tests read these strings.
 */
final class Constructors {

    private Constructors() {
    }

    /**
     * {@code type(args, **kw)} for a type the runtime builds in Java.
     *
     * <p>{@link Classes#typeCall} reaches here once {@code type} itself and every class Python wrote have
     * been answered, so this is the one place that knows each built-in's constructor by identity rather
     * than guessing per class.
     */
    static PyObject instantiate(PyType type, PyObject[] args, PyTuple kwNames) {
        String[] keywordNames = PyBoundMethod.keywordNames(kwNames);
        if (type.matches(ExceptionTypes.BASE_EXCEPTION)) {
            return exception(type, args, kwNames);
        }
        if (type instanceof PyClass kind) {
            return Classes.construct(kind, args, kwNames);
        }
        if (type == PyType.ASYNC_TASK) {
            return AsyncioModule.taskCalled(args, keywordNames);
        }
        if (type == PyType.ASYNC_FUTURE) {
            return AsyncioModule.futureCalled(args, keywordNames);
        }
        if (type == PyType.BOOL) {
            return booleanValue(args, keywordNames);
        }
        if (type == PyType.MODULE) {
            return PyModule.created(args, keywordNames);
        }
        if (type == PyType.FUNCTION) {
            return PyFunction.called(args, keywordNames);
        }
        if (type == PyType.INT) {
            return integer(args, keywordNames);
        }
        if (type == PyType.FORMAT) {
            return PyFormat.called(args, keywordNames);
        }
        if (type == PyType.FORWARD_REF) {
            return PyForwardRef.called(args, keywordNames);
        }
        if (type == PyType.TOKENIZER_ITER) {
            return PyTokenizerIter.called(args, keywordNames);
        }
        if (HashlibModule.constructs(type)) {
            return HashlibModule.constructWithType(type, args, keywordNames);
        }
        if (Bz2Module.constructs(type)) {
            return Bz2Module.constructWithType(type, args, keywordNames);
        }
        if (LzmaModule.constructs(type)) {
            return LzmaModule.constructWithType(type, args, keywordNames);
        }
        if (ZstdModule.constructs(type)) {
            return ZstdModule.constructWithType(type, args, keywordNames);
        }
        if (type == PyType.PROFILER) {
            return LsprofModule.constructing(PyType.PROFILER, args, keywordNames);
        }
        if (type == PyType.FLOAT) {
            return floating(args, keywordNames);
        }
        if (type == PyType.COMPLEX) {
            return complexing(args, keywordNames);
        }
        if (type == PyType.STR) {
            return text(args, keywordNames);
        }
        if (type == PyType.BYTES) {
            return bytes(args, keywordNames);
        }
        if (type == PyType.BYTEARRAY) {
            return bytearray(args, keywordNames);
        }
        if (type == PyType.ARRAY) {
            return PyArray.called(type, args, keywordNames);
        }
        if (type == PyType.MMAP) {
            return PyMmap.called(type, args, keywordNames);
        }
        if (type == PyType.MEMORYVIEW) {
            return memoryview(args, keywordNames);
        }
        if (type == PyType.PICKLE_BUFFER) {
            return PyPickleBuffer.called(args, keywordNames);
        }
        if (type == PyType.TUPLE) {
            List<PyObject> source = iterable(args, keywordNames, "tuple");
            // `tuple(t)` of a tuple is the one object rather than a copy of it: `PySequence_Tuple` keeps what
            // it is handed for a `PyTuple_CheckExact`, which is what makes `tuple(pair) is pair` hold while
            // `list(values) is values` never does. A subclass is not exact, so `tuple(version_info)` builds a
            // plain tuple and the value it came from is not what comes back.
            if (args.length == 1 && args[0].getType() == PyType.TUPLE) {
                return (PyTuple) args[0];
            }
            return PyTuple.of(source.toArray(new PyObject[0]));
        }
        if (type == PyType.LIST) {
            return listedValues(args, keywordNames);
        }
        if (type == PyType.SET) {
            return PySet.collected(single(args, keywordNames, "set"));
        }
        if (type == PyType.FROZENSET) {
            return PyFrozenSet.collected(single(args, keywordNames, "frozenset"));
        }
        if (type == PyType.DICT) {
            return mapping(args, keywordNames);
        }
        if (type == PyType.NAMESPACE) {
            return PyNamespace.create(type, args, keywordNames);
        }
        if (type == PyType.DEQUE) {
            return PyDeque.called(args, kwNames);
        }
        if (type == PyType.SIMPLE_QUEUE) {
            return PySimpleQueue.called(args, keywordNames);
        }
        if (type == PyType.DEQUE_ITERATOR || type == PyType.DEQUE_REVERSE_ITERATOR) {
            return dequeCursor(type, args);
        }
        if (type == PyType.RANGE) {
            return ranging(args, keywordNames);
        }
        if (type == PyType.SLICE) {
            return slicing(args, keywordNames);
        }
        if (type == PyType.TEMPLATE) {
            return PyTemplate.creating(args, keywordNames);
        }
        if (type == PyType.INTERPOLATION) {
            return PyInterpolation.creating(args, keywordNames);
        }
        if (type == PyType.REVERSED) {
            return reversing(args, keywordNames);
        }
        if (type == PyType.ENUMERATE) {
            return Enumerate.calling(args, keywordNames);
        }
        if (type == PyType.ZIP) {
            return BuiltinCursors.zipping(type, args, keywordNames);
        }
        if (type == PyType.MAP) {
            return BuiltinCursors.mapping(type, args, keywordNames);
        }
        if (type == PyType.FILTER) {
            return BuiltinCursors.filtering(type, args, keywordNames);
        }
        if (type == PyType.COUNT) {
            return Itertools.counting(args, keywordNames);
        }
        if (type == PyType.REPEAT) {
            return Itertools.repeating(type, args, keywordNames);
        }
        if (type == PyType.CYCLE) {
            return Itertools.cycling(type, args, keywordNames);
        }
        if (type == PyType.CHAIN) {
            return Itertools.chaining(type, args, keywordNames);
        }
        if (type == PyType.GROUPBY) {
            return Itertools.grouping(args, keywordNames);
        }
        if (type == PyType.TEE) {
            return Itertools.teeOne(args, keywordNames);
        }
        if (type == PyType.ISLICE) {
            return Itertools.slicing(type, args, keywordNames);
        }
        if (type == PyType.ACCUMULATE) {
            return Itertools.accumulating(args, keywordNames);
        }
        if (type == PyType.PAIRWISE) {
            return Itertools.pairing(args, keywordNames);
        }
        if (type == PyType.BATCHED) {
            return Itertools.batching(args, keywordNames);
        }
        if (type == PyType.COMPRESS) {
            return Itertools.compressing(type, args, keywordNames);
        }
        if (type == PyType.DROPWHILE) {
            return Itertools.dropping(type, args, keywordNames);
        }
        if (type == PyType.FILTERFALSE) {
            return Itertools.filteringFalse(type, args, keywordNames);
        }
        if (type == PyType.TAKE_WHILE) {
            return Itertools.taking(type, args, keywordNames);
        }
        if (type == PyType.STAR_MAP) {
            return Itertools.starMapping(type, args, keywordNames);
        }
        if (type == PyType.ZIP_LONGEST) {
            return Itertools.zipLongest(args, keywordNames);
        }
        if (type == PyType.PERMUTATIONS) {
            return Itertools.permuting(args, keywordNames);
        }
        if (type == PyType.COMBINATIONS) {
            return Itertools.combining(args, keywordNames);
        }
        if (type == PyType.COMBINATIONS_WITH_REPLACEMENT) {
            return Itertools.combiningWithReplacement(args, keywordNames);
        }
        if (type == PyType.PRODUCT) {
            return Itertools.producing(args, keywordNames);
        }
        if (type == PyType.LOCK) {
            return ThreadModule.lockType(args, keywordNames);
        }
        if (type == PyType.R_LOCK) {
            return ThreadModule.reentrant(args, keywordNames);
        }
        if (type == PyType.THREAD_HANDLE) {
            // `_ThreadHandle()` ignores whatever it is given: the thread it will name has not started.
            return new ThreadModule.ThreadHandle();
        }
        if (type == PyType.LOCAL) {
            // `local_new` refuses arguments only while the init slot is `object_init`, which is what the
            // bare `_local` is: a subclass's own `__init__` reaches them through `Classes`.
            if (args.length > 0 || (keywordNames != null && keywordNames.length > 0)) {
                throw Slots.typeError("Initialization arguments are not supported");
            }
            return new ThreadModule.Local(type, new PyObject[0], null);
        }
        if (type == PyType.RANDOM) {
            return RandomModule.constructing(args, keywordNames);
        }
        if (type == PyType.CSV_DIALECT) {
            return CsvModule.dialectCalled(args, keywordNames);
        }
        if (type == PyType.JSON_SCANNER) {
            return JsonModule.makeScanner(args, keywordNames);
        }
        if (type == PyType.JSON_ENCODER) {
            return JsonModule.makeEncoder(args, keywordNames);
        }
        if (type == PyType.STRUCT) {
            return StructModule.compile(args, keywordNames);
        }
        if (type == PyType.MAPPING_PROXY) {
            return TypeDict.proxyNew(args, keywordNames, "mappingproxy");
        }
        if (type == PyType.PROPERTY) {
            return property(args, keywordNames);
        }
        if (type == PyType.CLASS_METHOD) {
            return classMethod(args, keywordNames);
        }
        if (type == PyType.STATIC_METHOD) {
            return staticMethod(args, keywordNames);
        }
        if (type == PyType.SUPER) {
            return superProxy(args, keywordNames);
        }
        if (type == PyType.METHOD) {
            return method(args, keywordNames);
        }
        if (type == PyType.CODE) {
            return CodeMembers.construct(args, keywordNames);
        }
        if (type == PyType.TERMINAL_SIZE) {
            return PyTerminalSize.called(args, keywordNames);
        }
        if (type == PyType.UNAME_RESULT) {
            return PyUnameResult.called(args, keywordNames);
        }
        if (type == PyType.OBJECT) {
            // `object()` is the one value with nothing at all to say, and it says the same thing for a
            // keyword as for a position: `object_new` counts neither differently.
            if (args.length != 0 || kwNames != null) {
                throw Slots.typeError("object() takes no arguments");
            }
            return new PyInstance(PyType.OBJECT);
        }
        if (type == PyType.NONE) {
            return theOneValue(PyNone.INSTANCE, "NoneType", args, keywordNames);
        }
        if (type == PyType.NOTIMP) {
            return theOneValue(PyNotImplemented.INSTANCE, "NotImplementedType", args, keywordNames);
        }
        if (type == PyType.ELLIPSIS) {
            return theOneValue(PyEllipsis.INSTANCE, "EllipsisType", args, keywordNames);
        }
        if (type == PyType.MODULE_SPEC) {
            return PyModuleSpec.called(args, keywordNames);
        }
        if (type == PyType.SOURCE_FILE_LOADER) {
            return PySourceFileLoader.called(args, keywordNames);
        }
        if (type == PyType.SOURCELESS_FILE_LOADER) {
            return PySourcelessFileLoader.called(args, keywordNames);
        }
        if (type == PyType.FILE_FINDER) {
            return PyFileFinder.called(args, keywordNames);
        }
        if (type == PyType.ZIP_IMPORTER) {
            return ZipImport.zipImporter(args, keywordNames);
        }
        if (type == PyType.GENERIC_ALIAS) {
            return PyGenericAlias.called(args, keywordNames);
        }
        if (type == PyType.STRING_IO) {
            return PyStringIO.create(args, keywordNames);
        }
        if (type == PyType.BYTES_IO) {
            return PyBytesIO.create(args, keywordNames);
        }
        // The `_io` types a person can also name directly: `io.BufferedReader(raw)` is a layer over a raw
        // object, and `io.FileIO(path)` is the descriptor `open(path, 'rb')` would have made.
        if (type == PyType.FILE_IO) {
            return Open.fileIo(PyType.FILE_IO, args, keywordNames);
        }
        if (type == PyType.BUFFERED_READER
                || type == PyType.BUFFERED_WRITER
                || type == PyType.BUFFERED_RANDOM) {
            return PyBufferedReader.construct(type, args, keywordNames);
        }
        if (type == PyType.BUFFERED_RW_PAIR) {
            return PyBufferedRWPair.construct(type, args, keywordNames);
        }
        if (type == PyType.WEAK_REFERENCE) {
            return Weakref.newRef(args, keywordNames);
        }
        if (type == PyType.CELL) {
            return cellNew(args, keywordNames);
        }
        if (type == PyType.PARTIAL) {
            return FunctoolsModule.newPartial(args, keywordNames);
        }
        if (type == PyType.PLACEHOLDER_TYPE) {
            return FunctoolsModule.newPlaceholder(args, keywordNames);
        }
        if (type == PyType.STRUCT_TIME) {
            return PyStructTime.called(args, kwNames);
        }
        if (type == PyType.STAT_RESULT) {
            return PyStatResult.called(args, kwNames);
        }
        if (type == PyType.STRUCT_RUSAGE) {
            return ResourceModule.StructRusage.called(args, kwNames);
        }
        if (type == PyType.TYPE_VAR) {
            return TypingModule.typeVar(args, keywordNames);
        }
        if (type == PyType.PARAM_SPEC) {
            return TypingModule.paramSpec(args, keywordNames);
        }
        if (type == PyType.TYPE_VAR_TUPLE) {
            return TypingModule.typeVarTuple(args, keywordNames);
        }
        if (type == PyType.TYPE_ALIAS_TYPE) {
            return TypingModule.typeAliasType(args, keywordNames);
        }
        if (type == PyType.PARAM_SPEC_ARGS) {
            return TypingModule.paramSpecArgs(args, keywordNames);
        }
        if (type == PyType.PARAM_SPEC_KWARGS) {
            return TypingModule.paramSpecKwargs(args, keywordNames);
        }
        if (type == PyType.TYPING_GENERIC) {
            return TypingModule.generic(args, keywordNames);
        }
        if (type == PyType.NO_DEFAULT_TYPE) {
            return TypingModule.noDefault(args, keywordNames);
        }
        if (type == PyType.CONTEXT_VAR) {
            return PyContextVar.construct(args, keywordNames);
        }
        if (type == PyType.CONTEXT) {
            return PyContext.construct(args, keywordNames);
        }
        if (type == PyType.CONTEXT_TOKEN) {
            // A token records what one `set` replaced, so there is nothing a program can hand it.
            throw PyRaise.raise(
                    ExceptionTypes.RUNTIME_ERROR, "Tokens can only be created by ContextVars");
        }
        if (type == PyType.CODEC_INFO) {
            return PyCodecInfo.called(args, kwNames);
        }
        if (type == PyTupleGetter.TYPE) {
            return PyTupleGetter.construct(type, args, keywordNames);
        }
        if (type == PyType.FRAME_LOCALS) {
            return PyFrameLocals.construct(args, keywordNames);
        }
        if (type == PyStream.TYPE) {
            // `_io.TextIOWrapper(buffer, ...)`: the reference's `tp_new` allocates and `__init__` fills,
            // which is the same `reinitialize` the text layer of `_io.open` is built by.
            return PyStream.textWrapper(args, keywordNames);
        }
        if (type == PyType.INCREMENTAL_NEWLINE_DECODER) {
            // The reference's `tp_new` allocates cleared and `tp_init` reads the three arguments,
            // which is what keeps `__new__(cls)` legal with none at all.
            PyObject made = PyIncrementalNewlineDecoder.newRow(type, args, keywordNames);
            PyIncrementalNewlineDecoder.initRow(made, args, keywordNames);
            return made;
        }
        if (IoBases.owns(type)) {
            return IoBases.instantiate(type, args, kwNames);
        }
        throw Slots.notImplemented("calling '" + type.name() + "'");
    }

    /**
     * {@code none_new}, {@code notimplemented_new} and {@code ellipsis_new}: a type with one value has no
     * constructor arguments to take, and says so in the name of its C struct rather than in the class's.
     *
     * <p>The refusal is {@code excess_args}, which counts a keyword as readily as a position and so names
     * neither — {@code NoneType(k=1)} and {@code NoneType(1)} are the same sentence. It is also the one of
     * the three that disagrees with its own type about a name: {@code tp_name} of {@code PyEllipsis_Type} is
     * {@code ellipsis}, which is what the dictionary, {@code __text_signature__} and the two {@code __new__}
     * refusals all print, while this sentence prints {@code EllipsisType}.
     */
    private static PyObject theOneValue(
            PyObject value, String structName, PyObject[] args, String[] kwNames) {
        if (Arguments.positional(args, kwNames) > 0 || kwNames != null) {
            throw Slots.typeError("%s takes no arguments", structName);
        }
        return value;
    }

    // --- the descriptor builtins ---------------------------------------------------------------

    /**
     * {@code cell([contents])}: a box that starts empty or holding the one argument.
     *
     * <p>The two refusals come from two different places in the reference and are checked in its order:
     * {@code cell_new} refuses keywords outright before {@code PyArg_ParseTuple}'s {@code "|O:cell"} counts
     * what arrived, so {@code cell(1, 2, x=3)} is worded as a keyword complaint. A bare {@code cell()} is
     * the empty box a closure starts with, which is the state {@code cell_contents} reads as
     * {@code Cell is empty}.
     */
    private static PyObject cellNew(PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("cell()", kwNames);
        Arguments.atMost("cell", args, kwNames, 1);
        return new PyCell(args.length == 0 ? null : args[0]);
    }

    /**
     * {@code property(fget, fset, fdel, doc)}.
     *
     * <p>The four arguments may all be given by name, and the ones a call leaves out are read as the ones
     * that are not there — including {@code doc}, whose absence does not mean "no docstring" but "go and ask
     * the getter". The parser is the same one the {@code __init__} row runs, which is what puts {@code
     * property} in the qualified family rather than the legacy one {@code classmethod} belongs to and makes a
     * fifth argument refused in the same words whichever of the two ways the property was made.
     */
    private static PyObject property(PyObject[] args, String[] kwNames) {
        PyObject[] given =
                Arguments.unpackKeywords(
                        "property",
                        args,
                        kwNames,
                        PyProperty.PARAMETERS,
                        0,
                        PyProperty.PARAMETERS.length);
        return new PyProperty(given[0], given[1], given[2], given[3]);
    }

    /**
     * {@code classmethod(func)} and {@code staticmethod(func)}: one argument, never by name.
     *
     * Both are still written against {@code _PyArg_UnpackStack}, so the refusal says {@code classmethod
     * expected 1 argument, got 2} with nothing qualified about it, and naming the argument is refused
     * before the count is even looked at.
     */
    private static PyObject classMethod(PyObject[] args, String[] kwNames) {
        oneArgument("classmethod", args, kwNames);
        return new PyClassMethod(args[0]);
    }

    private static PyObject staticMethod(PyObject[] args, String[] kwNames) {
        oneArgument("staticmethod", args, kwNames);
        return new PyStaticMethod(args[0]);
    }

    /**
     * {@code types.MethodType(function, instance)} — a function with its receiver attached.
     *
     * <p>{@code instance} may be None, which is how the unbound spelling of a method was written before
     * the attribute was just the function; CPython keeps that as the function itself. A function Python
     * wrote becomes a {@link PyBoundMethod} directly. Anything else callable — an already-bound method,
     * for instance — is wrapped in a body that prepends the receiver to every call, which is what a
     * {@code method} object does whatever its {@code __func__} is.
     */
    private static PyObject method(PyObject[] args, String[] kwNames) {
        // `method_new` counts positions only, and says so before it looks at either value: the two
        // names of the clinic signature are not keywords it accepts. `None` as the instance is the
        // next refusal rather than "give the function back", which was Python 2's reading.
        Arguments.noKeywords("method()", kwNames);
        if (args.length != 2) {
            throw Slots.typeError("method expected 2 arguments, got %d", args.length);
        }
        if (!Slots.isCallable(args[0])) {
            throw Slots.typeError("first argument must be callable");
        }
        if (args[1] == PyNone.INSTANCE) {
            throw Slots.typeError("instance must not be None");
        }
        if (args[0] instanceof PyFunction function) {
            return new PyBoundMethod(args[1], function);
        }
        PyObject callable = args[0];
        return new PyBoundMethod(args[1], callable, (self, callArgs, callNames) -> {
            PyObject[] withSelf = new PyObject[callArgs.length + 1];
            withSelf[0] = self;
            System.arraycopy(callArgs, 0, withSelf, 1, callArgs.length);
            return Slots.call(callable, withSelf, PyBoundMethod.keywordTuple(callNames));
        });
    }

    private static void oneArgument(String name, PyObject[] args, String[] kwNames) {
        Arguments.noKeywords(name + "()", kwNames);
        Arguments.exactly(name, args, kwNames, 1);
    }

    /**
     * {@code super()}, {@code super(C)}, {@code super(C, x)}.
     *
     * <p>Three counts, three meanings, and only the middle one looks at nothing: {@code super(C)} holds
     * the class with no value, which is a proxy that can read {@code __thisclass__} and no member, even
     * when a frame would have something to say. The one-argument form is why {@code repr(super(Right))}
     * prints {@code NULL} inside a method — only the empty call asks the frame, in the legacy family's
     * own words about its arity.
     */
    private static PyObject superProxy(PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("super()", kwNames);
        Arguments.atMost("super()", args, kwNames, 2);
        return switch (args.length) {
            case 0 -> PySuper.fromFrame();
            case 1 -> PySuper.withoutValue(args[0]);
            default -> PySuper.of(args[0], args[1]);
        };
    }

    /**
     * {@code ValueError("x")} and every subclass of it.
     *
     * An exception keeps its arguments as given because {@code str(e)} and {@code e.args} are both
     * derived from them, and neither is cooked here.
     *
     * <p>A call of a class of the family is two steps and not one, because CPython's {@code type_call}
     * runs {@code tp_new} and then {@code tp_init}: the creator takes the positionals and no notice of the
     * names, and the initialiser is the method that fills a field from a name, keeps a value made by the
     * creator alone, or refuses. {@code Constructors} is where a built-in class takes both steps; a class
     * Python wrote takes them in {@link Classes#construct}, which reaches the same two rows through the
     * method resolution order.
     *
     * <p>A group is the one exception family whose creator reads only two of the arguments and then
     * refuses the rest itself, so the call is handed to {@link PyBaseExceptionGroup} whole: the
     * positional prefix because that is what its {@code PyArg_ParseTuple} table sees, and the fact that
     * anything was named separately because the refusal for that is made afterwards, by {@code __init__},
     * under the class the value was made as.
     */
    private static PyObject exception(PyType type, PyObject[] args, PyTuple keywords) {
        String[] kwNames = PyBoundMethod.keywordNames(keywords);
        if (type.matches(ExceptionTypes.BASE_EXCEPTION_GROUP)) {
            return PyBaseExceptionGroup.create(
                    type,
                    Arguments.positionals(args, kwNames),
                    kwNames != null && kwNames.length > 0);
        }
        if (type.matches(ExceptionTypes.OS_ERROR)) {
            // The one family whose creator reads its arguments rather than keeping them, and whose value
            // may be of a narrower class than the one that was called. `OSError_new` has a keyword table
            // and is the only creator of the family that refuses from it, before a value is made.
            if (kwNames != null) {
                throw Slots.typeError("%s() takes no keyword arguments", type.name());
            }
            return PyOSError.create(type, args);
        }
        // CPython's two steps, in its order: `BaseException_new` keeps the positionals and throws the
        // names away without looking at them, and the `__init__` the order answers with is the method that
        // has something to say about a named argument. That is the whole of the difference between
        // `NameError('m', name='n')`, which fills a field, and `ValueError('m', name='n')`, which refuses
        // in `BaseException_init` under the class the value was made as.
        PyBaseException made = new PyBaseException(type, Arguments.positionals(args, kwNames));
        PyObject declared = Specials.member(type, "__init__");
        if (declared == null) {
            return made;
        }
        PyObject[] withReceiver = new PyObject[args.length + 1];
        withReceiver[0] = made;
        System.arraycopy(args, 0, withReceiver, 1, args.length);
        Slots.call(declared, withReceiver, keywords);
        return made;
    }

    // --- scalars ---------------------------------------------------------------------------

    private static PyObject booleanValue(PyObject[] args, String[] kwNames) {
        refuseKeywords("bool", kwNames);
        Arguments.atMost("bool", args, kwNames, 1);
        return booleanOf(args.length == 0 ? null : args[0]);
    }

    /**
     * {@code bool(x)}, and {@code False} when the call gave no x at all.
     *
     * <p>The two spellings of the creator share this: {@code bool([1])} runs it over the list, and
     * {@code bool.__new__(bool, [1])} runs it over what its own parser found.
     */
    static PyObject booleanOf(PyObject value) {
        return PyBool.of(Slots.truth(value == null ? PyNone.INSTANCE : value));
    }

    /**
     * The names {@code int.__new__}'s parser answers to, the first of them position-only.
     *
     * <p>The empty slot is what CPython's {@code new_kwtuple} keeps for {@code x}: {@code int(x=1)} is
     * therefore about a name the signature does not have rather than about the parameter behind it.
     */
    private static final String[] INT_NAMES = {"", "base"};

    /**
     * {@code int()}, {@code int(x)}, {@code int(x, base)}.
     *
     * <p>{@code long_vectorcall} answers a call that named nothing itself — zero, {@code PyNumber_Long}
     * over one argument, the two-argument implementation over two — and only hands a call with a keyword to
     * {@code _PyObject_MakeTpCall} and the clinic parser. That is why the same wrong count is complained
     * about twice over: {@code int(2, 3, 4)} says {@code int expected at most 2 arguments, got 3} and
     * {@code int(2, 3, x=4)} says {@code int() takes at most 2 arguments (3 given)}.
     *
     * <p>Whether the base was <em>given</em> matters more than what it holds: {@code int(2**70, 10)} is a
     * {@code TypeError} while {@code int(2**70)} is not, because naming a base commits the call to the
     * string form. That is also why {@code x} is read positionally and only {@code base} by name.
     */
    private static PyObject integer(PyObject[] args, String[] kwNames) {
        if (kwNames == null) {
            return switch (args.length) {
                case 0 -> PyInt.ZERO;
                case 1 -> integerOf(args[0], null);
                case 2 -> integerOf(args[0], args[1]);
                default ->
                        throw Slots.typeError("int expected at most 2 arguments, got %d", args.length);
            };
        }
        return parsedInteger(args, kwNames);
    }

    /**
     * {@code long_new}'s own argument table: the two slots {@code int}'s signature names, either absent.
     *
     * <p>This is the parser a call through {@code int.__new__} reaches rather than the one {@code
     * long_vectorcall} skips, so its refusals are the clinic ones — {@code int() takes at most 2 arguments
     * (3 given)} where the fast path says {@code int expected at most 2 arguments, got 3}.
     */
    static PyObject parsedInteger(PyObject[] args, String[] kwNames) {
        PyObject[] given = Arguments.unpackKeywords("int", args, kwNames, INT_NAMES, 0, 2);
        return integerOf(given[0], given[1]);
    }

    /**
     * {@code long_new} over the two arguments a parser found, either of which may be absent.
     *
     * <p>A null {@code value} is a call that gave nothing where x belongs, which is zero when no base was
     * named and the complaint about a missing string when one was: the base is what commits the call to the
     * literal form, so an x that never arrived is only missing in that case.
     *
     * <p>The base is read and range-checked <em>before</em> {@code x} is looked at, which is what puts the
     * number a base should be ahead of the value it has nothing to do with: {@code int(5, 1)} is about the
     * base being one, not about five not being a string, and {@code int('1', True)} complains about the
     * same base although the value is exactly the literal that base would read.
     */
    static PyObject integerOf(PyObject value, PyObject base) {
        if (value == null) {
            if (base == null) {
                return PyInt.ZERO;
            }
            throw Slots.typeError("int() missing string argument");
        }
        BigInteger radix = base == null ? null : readBase(base);
        if (radix == null && Numbers.hasNumberConversion(value)) {
            // `PyNumber_Long` asks `nb_int` and then `nb_index` before it considers text, which is
            // what lets a str subclass with `__int__` answer for itself.
            return integerFromNumber(value);
        }
        PyBytes octets = octetsOf(value);
        if (octets == null && radix == null) {
            // Anything else the buffer protocol can read is a literal too — a memoryview, an array.
            byte[] buffered = PyMemoryView.bufferIfAny(value);
            if (buffered != null) {
                octets = PyBytes.wrap(buffered);
            }
        }
        if (octets != null) {
            return parseOctets(octets, radix);
        }
        String literal = textual(value);
        if (literal != null) {
            return parseInteger(literal, radix, value);
        }
        if (radix != null) {
            throw Slots.typeError("int() can't convert non-string with explicit base");
        }
        return integerFromNumber(value);
    }

    /**
     * {@code PyNumber_AsSsize_t} over the base and the range {@code long_new_impl} allows it.
     *
     * <p>Zero is legal although no literal is read in base zero, because zero asks for the prefix to say
     * the base; every other legal value is a radix, and both ends of the refusal are measured.
     */
    private static BigInteger readBase(PyObject base) {
        BigInteger radix = interpretedAsInteger(base);
        if (!radix.equals(BigInteger.ZERO)
                && (radix.compareTo(BigInteger.TWO) < 0 || radix.compareTo(THIRTY_SIX) > 0)) {
            throw Slots.valueError("int() base must be >= 2 and <= 36, or 0");
        }
        return radix;
    }

    /**
     * {@code int(x)} where {@code x} is neither text nor absent.
     *
     * <p>Everything the number can be asked for is in {@link Numbers#longOf}, including the truncation of
     * a float, which CPython does not special-case either: {@code float} files an {@code __int__} and the
     * conversion half of {@code PyNumber_Long} simply calls it, so {@code int(2.7)} is two and
     * {@code int(nan)} is the {@code ValueError} that row raises about it. What is left here is the two
     * ends — the object an {@code int} is handed back unchanged, and the sentence for a value that files
     * no conversion at all.
     */
    private static PyObject integerFromNumber(PyObject value) {
        if (value instanceof PyInt i) {
            // PyNumber_Long hands the int it was given back rather than rebuilding it, which is
            // what makes `int(x) is x` hold for a value too big for the small-int cache. A subclass is
            // not that int: `int(IntEnum.S)` is the exact type and not the enum member, because the
            // number a subclass carries is the whole of what `int()` promises — unless the class
            // writes its own `__int__`, which `nb_int` then reads.
            return i.getType() == PyType.INT ? i : PyInt.of(Numbers.longOf(i));
        }
        BigInteger converted = Numbers.longOf(value);
        if (converted == null) {
            throw Slots.typeError(
                    "int() argument must be a string, a bytes-like object or a real number, not '%s'",
                    value.getType().name());
        }
        return PyInt.of(converted);
    }

    private static final BigInteger THIRTY_SIX = BigInteger.valueOf(36);

    /**
     * {@code PyLong_FromUnicodeObject} over a literal whose base {@link #readBase} has already allowed.
     *
     * <p>A null base is the one case the call left out, which is ten and not zero: {@code int('0x12')} is
     * about the {@code x} that no base ten has a digit for.
     */
    private static PyObject parseInteger(String literal, BigInteger base, PyObject shown) {
        int radix = base == null ? 10 : base.intValue();
        BigInteger value = decodeInteger(digitNormalised(literal.strip()), radix);
        if (value == null) {
            throw Slots.valueError(
                    "invalid literal for int() with base %d: %s", radix, shown.repr());
        }
        return PyInt.of(value);
    }

    /**
     * {@code _PyLong_FromBytes}: {@code int(b'12')} and {@code int(bytearray(b'12'))}.
     *
     * <p>The octets are read as ASCII and as nothing else. Only the six ASCII whitespace octets are
     * allowed around the literal — {@code b'\xa01'} is a bad literal rather than a padded one — and no
     * digit folding happens, so a value whose octets spell a non-ASCII decimal digit is refused the
     * way any other bad octet is.
     *
     * <p>The value in the refusal is a {@code bytes} repr however the octets arrived, which is why a
     * {@code bytearray} argument is complained about as {@code b'...'} rather than as
     * {@code bytearray(b'...')}. It is cut the way CPython's {@code %.200R} of a 200-octet
     * {@code PyBytes} cuts it: the first 200 octets, then 200 characters of the repr.
     */
    private static PyObject parseOctets(PyBytes octets, BigInteger base) {
        int radix = base == null ? 10 : base.intValue();
        byte[] value = octets.getValue();
        int start = 0;
        int end = value.length;
        while (start < end && asciiSpace(value[start])) {
            start++;
        }
        while (end > start && asciiSpace(value[end - 1])) {
            end--;
        }
        BigInteger parsed = decodeInteger(
                new String(value, start, end - start, java.nio.charset.StandardCharsets.ISO_8859_1),
                radix);
        if (parsed == null) {
            String shown = PyBytes
                    .wrap(java.util.Arrays.copyOf(value, Math.min(value.length, 200)))
                    .repr();
            throw Slots.valueError(
                    "invalid literal for int() with base %d: %s", radix,
                    shown.length() > 200 ? shown.substring(0, 200) : shown);
        }
        return PyInt.of(parsed);
    }

    /** The bytes-like argument {@code int} reads as a literal, or null when the value is not one. */
    private static PyBytes octetsOf(PyObject value) {
        if (value instanceof PyBytes bytes) {
            return bytes;
        }
        if (value instanceof PyByteArray bytes) {
            return PyBytes.wrap(java.util.Arrays.copyOf(bytes.raw(), bytes.size()));
        }
        return null;
    }

    /** One of the six octets CPython's literal reader strips, and no other. */
    private static boolean asciiSpace(byte octet) {
        return octet == ' ' || octet == '\t' || octet == '\n' || octet == 0x0b
                || octet == 0x0c || octet == '\r';
    }

    /**
     * CPython's integer grammar: an optional sign, a base prefix when the radix is 0 or matches, digits
     * in that radix, and underscores only ever between two digits.
     *
     * @param literal already stripped of surrounding whitespace, which CPython allows and this keeps out
     *     of the grammar
     * @return the value, or null for {@code invalid literal}
     */
    private static BigInteger decodeInteger(String literal, int radix) {
        int at = 0;
        int end = literal.length();
        boolean negative = at < end && literal.charAt(at) == '-';
        if (negative || (at < end && literal.charAt(at) == '+')) {
            at++;
        }
        int actual = radix;
        boolean prefixed = false;
        if (at + 1 < end && literal.charAt(at) == '0') {
            char prefix = Character.toLowerCase(literal.charAt(at + 1));
            if (radix == 0) {
                // The prefix selects the radix, and a plain "0" or "00" stays decimal.
                if (prefix == 'x') {
                    actual = 16;
                } else if (prefix == 'o') {
                    actual = 8;
                } else if (prefix == 'b') {
                    actual = 2;
                } else {
                    actual = 10;
                }
                if (actual != 10) {
                    at += 2;
                    prefixed = true;
                }
            } else if (prefix == matchedBy(radix)) {
                at += 2;
                prefixed = true;
            }
        } else if (radix == 0) {
            actual = 10;
        }
        if (actual < 2 || actual > 36) {
            return null;
        }
        // `0` followed by decimal digits is an old-style octal spelling in base zero, and CPython
        // refuses it when any digit is not a zero: `int('010', 0)` fails while `int('000', 0)` is 0.
        boolean oldStyleOctal = radix == 0 && !prefixed && signEnd(literal) < end
                && literal.charAt(signEnd(literal)) == '0';
        // One underscore is legal right after a base prefix, as in the literals `0x_f` and `0b_0`.
        boolean mayFollowPrefix = prefixed;
        boolean any = false;
        boolean previousUnderscore = false;
        StringBuilder plain = new StringBuilder(end);
        for (; at < end; at++) {
            char c = literal.charAt(at);
            if (c == '_') {
                boolean allowed = (any || mayFollowPrefix) && !previousUnderscore && at + 1 < end;
                if (!allowed) {
                    return null;
                }
                mayFollowPrefix = false;
                previousUnderscore = true;
                continue;
            }
            int digit = Character.digit(c, actual);
            if (digit < 0 || (oldStyleOctal && digit != 0)) {
                return null;
            }
            plain.append(c);
            any = true;
            previousUnderscore = false;
            mayFollowPrefix = false;
        }
        if (!any) {
            return null;
        }
        // The literal has validated, so the digit limit is asked now, before any of the quadratic
        // work: a bad literal is still an invalid literal however many digits it has.
        Numbers.checkParsedDigits(actual, plain.length());
        // `WITH_PYLONG_MODULE`: more than 6000 decimal digits switch to `_pylong.int_from_string`,
        // which is asymptotically faster than the schoolbook loop below.
        if (actual == 10 && plain.length() > 6000) {
            BigInteger out = Numbers.pylongIntFromString(plain.toString());
            return negative ? out.negate() : out;
        }
        BigInteger out = BigInteger.ZERO;
        BigInteger baseValue = BigInteger.valueOf(actual);
        for (int i = 0; i < plain.length(); i++) {
            out = out.multiply(baseValue)
                    .add(BigInteger.valueOf(Character.digit(plain.charAt(i), actual)));
        }
        return negative ? out.negate() : out;
    }

    /** The index of the first character after an optional sign. */
    private static int signEnd(String literal) {
        if (!literal.isEmpty() && (literal.charAt(0) == '-' || literal.charAt(0) == '+')) {
            return 1;
        }
        return 0;
    }

    /** The prefix letter an explicit radix accepts, or a letter no radix spells a prefix with. */
    private static char matchedBy(int radix) {
        return switch (radix) {
            case 16 -> 'x';
            case 8 -> 'o';
            case 2 -> 'b';
            default -> '\0';
        };
    }

    /**
     * An argument used as a number where CPython demands an integer, which is its own refusal because
     * {@code __index__} is a different thing from {@code __int__}.
     *
     * <p>{@code long_new_impl} and {@code range_new} both go through {@code _PyNumber_Index}, so a class
     * that only files {@code __index__} is read as the number it answers with, and arbitrary precision
     * is kept: {@code range(Big())} is a range of {@code 2 ** 70} values, not an {@code OverflowError}.
     */
    private static BigInteger interpretedAsInteger(PyObject value) {
        return Numbers.asIndex(value);
    }

    /**
     * {@code float_new}'s whole argument table, which the constructor and {@code float.__new__} share.
     *
     * <p>{@code float_vectorcall} and clinic's {@code float_new} parser are the same three lines — keywords,
     * then count, then the value — so both spellings of an over-long call give the same legacy sentence,
     * {@code float expected at most 1 argument, got 2}, and neither names a parameter. A float is
     * {@code PyNumber_Float}'s one argument that needs no conversion at all: it is the value that comes
     * back, because {@code nb_float} is {@code float_float} and hands the receiver out. Anything else is
     * read by {@link Numbers#floatOf}, whose two slots are {@code __float__} and {@code __index__} — and
     * not {@code __int__}, which is why {@code float(Int())} refuses although {@code int(Int())} is seven.
     */
    static PyObject floating(PyObject[] args, String[] kwNames) {
        refuseKeywords("float", kwNames);
        Arguments.atMost("float", args, kwNames, 1);
        if (args.length == 0) {
            return PyFloat.of(0.0);
        }
        PyObject argument = args[0];
        if (argument instanceof PyFloat number) {
            // `float(x)` copies a float subclass to an exact float, and answers an exact float as
            // itself; a subclass that writes its own `__float__` is asked it first.
            if (number.getType() == PyType.FLOAT) {
                return number;
            }
            Double converted = Numbers.floatOf(number);
            if (converted != null) {
                return PyFloat.of(converted);
            }
        } else if (Numbers.hasFloatOrIndex(argument)) {
            // `PyNumber_Float` asks `nb_float` and then `nb_index` before it reads text, so a str
            // subclass with `__float__` answers 9.0 for `float(FooStr('8'))` rather than parsing 8.
            Double converted = Numbers.floatOf(argument);
            if (converted != null) {
                return PyFloat.of(converted);
            }
        }
        String literal = textual(argument);
        if (literal == null && !(argument instanceof PyStr)) {
            byte[] buffered = PyMemoryView.bufferIfAny(argument);
            if (buffered != null) {
                literal = new String(buffered, java.nio.charset.StandardCharsets.UTF_8);
            }
        }
        if (literal != null) {
            Double parsed = decodeFloat(literal.strip());
            if (parsed == null) {
                throw Slots.valueError(
                        "could not convert string to float: %s", argument.repr());
            }
            return PyFloat.of(parsed);
        }
        throw Slots.typeError(
                "float() argument must be a string or a real number, not '%s'",
                argument.getType().name());
    }

    /**
     * CPython's float grammar: {@code inf}, {@code infinity} and {@code nan} in either case with an
     * optional sign, digits with at most one point and one exponent, and underscores only between two
     * digits.
     *
     * Java's {@code Double.parseDouble} is close but not equal: it reads {@code 0x1p3} as a hex float,
     * accepts a trailing {@code d} or {@code f}, and knows only ASCII digits, while CPython takes any
     * digit Unicode marks as decimal ({@code float('١٢')} is 12.0). Digits are therefore normalised and
     * the two spellings Java would read are refused before it is asked. Overflow is not refused:
     * {@code float('1e400')} is positive infinity in Python too.
     */
    private static Double decodeFloat(String literal) {
        // CPython hands the string to the C parser as a NUL-terminated buffer, so an embedded NUL is
        // refused before any digit is read. Java's parseDouble reads `5\0` as 5.0, which is why the
        // check is here rather than left to it.
        if (literal.indexOf('\0') >= 0) {
            return null;
        }
        String text = digitNormalised(literal);
        if (text.isEmpty()) {
            return null;
        }
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '_'
                    && !(i > 0
                            && isDigit(text.charAt(i - 1))
                            && i + 1 < text.length()
                            && isDigit(text.charAt(i + 1)))) {
                return null;
            }
        }
        String withoutSeparators = text.replace("_", "");
        int at = 0;
        boolean negative = false;
        if (withoutSeparators.charAt(0) == '-' || withoutSeparators.charAt(0) == '+') {
            negative = withoutSeparators.charAt(0) == '-';
            at = 1;
        }
        String body = withoutSeparators.substring(at).toLowerCase(Locale.ROOT);
        if (body.equals("inf") || body.equals("infinity")) {
            return negative ? Double.NEGATIVE_INFINITY : Double.POSITIVE_INFINITY;
        }
        if (body.equals("nan")) {
            // The sign of a NaN survives the parse in CPython: `float('-nan')` is negative, and
            // `math.copysign(1, ...)` sees it.
            return negative ? Math.copySign(Double.NaN, -1.0) : Double.NaN;
        }
        if (body.indexOf('x') >= 0 || body.indexOf('d') >= 0 || body.indexOf('f') >= 0) {
            return null;
        }
        try {
            return Double.parseDouble(withoutSeparators);
        } catch (NumberFormatException notAFloat) {
            return null;
        }
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    /**
     * Every Unicode decimal digit rewritten as its ASCII equivalent, which is what lets {@code int} and
     * {@code float} read {@code '١٢'} and {@code '１２'} as 12.
     */
    private static String digitNormalised(String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            int decimal = Character.digit(c, 10);
            out.append(isDigit(c) || decimal < 0 ? c : (char) ('0' + decimal));
        }
        return out.toString();
    }

    static PyObject complexing(PyObject[] args, String[] kwNames) {
        acceptKeywordsOnly("complex", kwNames, "real", "imag");
        int given = Arguments.count(args, kwNames);
        if (given > 2) {
            throw Slots.typeError("complex() takes at most 2 arguments (%d given)", given);
        }
        int positional = Arguments.positional(args, kwNames);
        // `actual_complex_new` splits the two roles: one positional and no name is a conversion — an
        // exact complex returned as it came, a string parsed, a `__complex__` asked, a number lifted —
        // and everything else is the clinic half, where every argument is gated in its own named words.
        boolean parts = positional > 1 || kwNames != null;
        if (!parts) {
            if (positional == 0) {
                return PyComplex.of(0.0, 0.0);
            }
            PyObject real = args[0];
            // `complex(z) is z` only for an exact complex: a subclass goes through `__complex__` first,
            // then falls back to a copy of its two parts.
            if (real instanceof PyComplex taken && taken.getType() == PyType.COMPLEX) {
                return taken;
            }
            if (real instanceof PyStr s) {
                PyComplex parsed = decodeComplex(s.getValue());
                if (parsed == null) {
                    throw Slots.valueError("complex() arg is a malformed string");
                }
                return parsed;
            }
            PyComplex special = complexSpecial(real);
            if (special != null) {
                return PyComplex.of(special.real(), special.imaginary());
            }
            if (real instanceof PyComplex taken) {
                return PyComplex.of(taken.real(), taken.imaginary());
            }
            if (Numbers.hasRealForm(real)) {
                return PyComplex.of(Numbers.floatOf(real), 0.0);
            }
            throw Slots.typeError(
                    "complex() argument must be a string or a number, not %s",
                    real.getType().name());
        }
        PyObject real = positional > 0
                ? args[0]
                : keywordOr(kwNames, args, positional, "real", PyInt.ZERO);
        PyObject imag = positional > 1 ? args[1] : keywordOr(kwNames, args, positional, "imag", PyInt.ZERO);
        PyObject origReal = real;
        // The deprecated first step of `complex_new_impl`: a `__complex__` on "real" is honoured even
        // when the class files no float slot at all, and that shape is warned about.
        PyComplex special = complexSpecial(real);
        if (special != null) {
            // The warning is about a value that files no float slot at all — a complex included,
            // since `complex` has no `nb_float`; a class with both `__complex__` and `__float__`
            // is honoured silently.
            if (real instanceof PyComplex || !Numbers.hasFloatOrIndex(real)) {
                PyRuntime.warn(
                        "complex() argument 'real' must be a real number, not "
                                + origReal.getType().name(),
                        "DeprecationWarning");
            }
            real = special;
        }
        // Both gates are read before either part is converted, which is why complex(Bad(), Nothing())
        // complains about the second argument and not about what the first one's __float__ raised.
        refuseNonReal("real", real);
        refuseNonReal("imag", imag);
        boolean hasImag = positional > 1 || keyword(kwNames, args, positional, "imag") != null;
        boolean crIsComplex = real instanceof PyComplex;
        boolean ciIsComplex = hasImag && imag instanceof PyComplex;
        if (ciIsComplex) {
            PyRuntime.warn(
                    "complex() argument 'imag' must be a real number, not "
                            + imag.getType().name(),
                    "DeprecationWarning");
        }
        double realPart = crIsComplex ? ((PyComplex) real).real() : Numbers.floatOf(real);
        double imagPart;
        if (!hasImag) {
            imagPart = crIsComplex ? ((PyComplex) real).imaginary() : 0.0;
        } else if (ciIsComplex) {
            imagPart = ((PyComplex) imag).real();
        } else {
            imagPart = Numbers.floatOf(imag);
        }
        // A part that is itself a complex crosses over rather than being taken at face value:
        // complex(1, 2j) is 1 + 2j*i, which is -1, because CPython multiplies the second argument by i.
        if (ciIsComplex) {
            realPart -= ((PyComplex) imag).imaginary();
        }
        if (crIsComplex && hasImag) {
            imagPart += ((PyComplex) real).imaginary();
        }
        return PyComplex.of(realPart, imagPart);
    }

    /**
     * {@code try_complex_special_method}: the value's own {@code __complex__}, or null when it files none.
     *
     * <p>The answer has to be a complex; an exact one is taken as it is, and a strict subclass of it is
     * taken too with the deprecation warning CPython 3.13 added, because the ability to return one is
     * slated for removal. Anything else is the {@code TypeError} naming the answer's type.
     */
    private static PyComplex complexSpecial(PyObject value) {
        if (Specials.member(value.getType(), "__complex__") == null) {
            return null;
        }
        PyObject answer = Specials.invoke(value, "__complex__");
        if (Slots.declined(answer)) {
            // A complex subclass inherits `complex.__complex__` from the static type's table, which
            // `Specials.invoke` only walks through Python classes; the copy is the same answer.
            if (value instanceof PyComplex z) {
                return z.getType() == PyType.COMPLEX ? z : PyComplex.of(z.real(), z.imaginary());
            }
            return null;
        }
        if (answer instanceof PyComplex converted) {
            if (converted.getType() != PyType.COMPLEX) {
                PyRuntime.warn(
                        "__complex__ returned non-complex (type "
                                + converted.getType().name()
                                + ").  The ability to return an instance of a strict subclass of"
                                + " complex is deprecated, and may be removed in a future version of"
                                + " Python.",
                        "DeprecationWarning");
            }
            return converted;
        }
        throw Slots.typeError(
                "__complex__ returned non-complex (type %s)", answer.getType().name());
    }

    /**
     * {@code complex_new_impl}'s gate over one of its two arguments, which is its own sentence for each.
     *
     * <p>{@code nb_float} or {@code nb_index} or the name {@code complex} — and not {@code nb_int}, so a
     * class that can only answer as an integer is refused here although {@code int()} reads it.
     */
    private static void refuseNonReal(String name, PyObject value) {
        if (!Numbers.hasRealForm(value)) {
            throw Slots.typeError(
                    "complex() argument '%s' must be a real number, not %s",
                    name, value.getType().name());
        }
    }

    /**
     * {@code complex_from_string_inner}: an optional real part, an optional sign, an imaginary part
     * ending in {@code j}, or either part alone.
     *
     * <p>Whitespace is skipped where the C parser skips it — around the parentheses, before the first
     * number, and before the closing bracket — and nowhere else, so {@code "( +4.25-J )"} is accepted
     * while {@code "1 - 2j"} is malformed. The two parts are read with the same longest-prefix grammar
     * {@code strtod} uses, which is why {@code "1e1ej"} stops after the first {@code 1} and is refused.
     */
    private static PyComplex decodeComplex(String text) {
        Cursor cursor = new Cursor(text);
        cursor.skipSpace();
        boolean gotBracket = false;
        if (cursor.peek() == '(') {
            gotBracket = true;
            cursor.at++;
            cursor.skipSpace();
        }
        double x = 0.0;
        double y = 0.0;
        double[] first = cursor.number();
        if (first != null) {
            cursor.at = (int) first[1];
            char next = cursor.peek();
            if (next == '+' || next == '-') {
                x = first[0];
                double[] second = cursor.number();
                if (second != null) {
                    y = second[0];
                    cursor.at = (int) second[1];
                } else {
                    y = next == '+' ? 1.0 : -1.0;
                    cursor.at++;
                }
                if (!cursor.takeImaginary()) {
                    return null;
                }
            } else if (cursor.takeImaginary()) {
                y = first[0];
            } else {
                x = first[0];
            }
        } else {
            char sign = cursor.peek();
            if (sign == '+' || sign == '-') {
                y = sign == '+' ? 1.0 : -1.0;
                cursor.at++;
            } else {
                y = 1.0;
            }
            if (!cursor.takeImaginary()) {
                return null;
            }
        }
        cursor.skipSpace();
        if (gotBracket) {
            if (cursor.peek() != ')') {
                return null;
            }
            cursor.at++;
            cursor.skipSpace();
        }
        return cursor.at == cursor.length() ? PyComplex.of(x, y) : null;
    }

    /** The parser state of {@link #decodeComplex}, with the prefix grammar {@code strtod} has. */
    private static final class Cursor {
        final String text;
        int at;

        Cursor(String text) {
            this.text = text;
        }

        int length() {
            return text.length();
        }

        char peek() {
            return at < text.length() ? text.charAt(at) : '\0';
        }

        boolean takeImaginary() {
            char c = peek();
            if (c == 'j' || c == 'J') {
                at++;
                return true;
            }
            return false;
        }

        void skipSpace() {
            while (at < text.length() && isSpace(text.charAt(at))) {
                at++;
            }
        }

        private static boolean isSpace(char c) {
            return Character.isWhitespace(c) || Character.isSpaceChar(c) || c == '\u000b';
        }

        /**
         * {@code PyOS_string_to_double} over the longest prefix at {@link #at}.
         *
         * <p>Returns the value and the index just past it, or null when no float starts here. The scan
         * admits what CPython's {@code float} admits — a sign, Unicode decimal digits, one point, one
         * exponent, and the three words {@code inf}/{@code infinity}/{@code nan} in either case — and
         * the conversion itself is {@link #decodeFloat}, so underscores and digit normalisation are
         * shared with the {@code float} constructor.
         */
        double[] number() {
            int i = at;
            while (i < text.length() && isSpace(text.charAt(i))) {
                i++;
            }
            int begin = i;
            if (i < text.length() && (text.charAt(i) == '+' || text.charAt(i) == '-')) {
                i++;
            }
            int word = specialWord(i);
            if (word >= 0) {
                int end = i + word;
                Double value = decodeFloat(text.substring(begin, end));
                return value == null ? null : new double[] {value, end};
            }
            int digits = 0;
            while (i < text.length() && isDecimalDigit(text.charAt(i), digits)) {
                i++;
                digits++;
            }
            if (i < text.length() && text.charAt(i) == '.') {
                i++;
                while (i < text.length() && isDecimalDigit(text.charAt(i), digits)) {
                    i++;
                    digits++;
                }
            }
            if (digits == 0) {
                return null;
            }
            int mantissa = i;
            if (i < text.length() && (text.charAt(i) == 'e' || text.charAt(i) == 'E')) {
                int exponent = i + 1;
                if (exponent < text.length()
                        && (text.charAt(exponent) == '+' || text.charAt(exponent) == '-')) {
                    exponent++;
                }
                int exponentDigits = 0;
                while (exponent < text.length()
                        && isDecimalDigit(text.charAt(exponent), exponentDigits)) {
                    exponent++;
                    exponentDigits++;
                }
                if (exponentDigits > 0) {
                    i = exponent;
                } else {
                    i = mantissa;
                }
            }
            Double value = decodeFloat(text.substring(begin, i));
            return value == null ? null : new double[] {value, i};
        }

        /** The length of {@code inf}, {@code infinity} or {@code nan} at {@code i}, or -1. */
        private int specialWord(int i) {
            int remaining = text.length() - i;
            if (remaining >= 8 && text.regionMatches(true, i, "infinity", 0, 8)) {
                return 8;
            }
            if (remaining >= 3 && text.regionMatches(true, i, "inf", 0, 3)) {
                return 3;
            }
            if (remaining >= 3 && text.regionMatches(true, i, "nan", 0, 3)) {
                return 3;
            }
            return -1;
        }

        private static boolean isDecimalDigit(char c, int seen) {
            // Underscores are let through here and policed by `decodeFloat`, which knows that one is
            // only legal between two digits; `seen` keeps a bare "_" from counting as a number.
            return Character.isDigit(c) || (c == '_' && seen > 0);
        }
    }

    // --- sequences and mappings ------------------------------------------------------------

    /** {@code list(x)}, {@code tuple(x)}, {@code set(x)}, {@code frozenset(x)} — all one iterable. */
    private static List<PyObject> iterable(PyObject[] args, String[] kwNames, String name) {
        refuseKeywords(name, kwNames);
        Arguments.atMost(name, args, kwNames, 1);
        if (args.length == 0) {
            return List.of();
        }
        return materialise(args[0]);
    }

    /**
     * {@code list(x)}: the constructor's refusals, then the list {@code list_extend} would build.
     *
     * <p>It goes through {@link PyList#initialized} rather than {@link #materialise} so that the length
     * hint is asked where the reference asks it — after the iterator exists, with the refusals kept —
     * and so that {@code list(x)} and {@code l.__init__(x)} cannot drift apart.
     */
    private static PyList listedValues(PyObject[] args, String[] kwNames) {
        refuseKeywords("list", kwNames);
        Arguments.atMost("list", args, kwNames, 1);
        PyList out = PyList.empty();
        if (args.length == 1) {
            out.initialized(args[0]);
        }
        return out;
    }

    /**
     * The one argument a set constructor is given, handed over rather than walked out here.
     *
     * <p>{@code set_vectorcall} and {@code frozenset_vectorcall} make the same two refusals and then pass
     * the argument straight to {@code make_new_set}, which adds to the value it is building as it goes. The
     * difference shows on the way in — {@code set(x=1)} is refused before anything is counted — and leaves
     * nothing observable behind, since a set abandoned half-filled is never seen again.
     */
    private static PyObject single(PyObject[] args, String[] kwNames, String name) {
        refuseKeywords(name, kwNames);
        Arguments.atMost(name, args, kwNames, 1);
        return args.length == 0 ? null : args[0];
    }

    /**
     * The one argument of {@code list(iterable)} as {@code list_init} reads it: the same two refusals, and
     * the iterable itself rather than a copy of it. {@code list___init___impl} empties the receiver before it
     * extends from the argument, so the slot has to be handed the argument and not what it holds — the list
     * it reads is the one that was just thrown away.
     */
    static PyObject listed(PyObject[] args, String[] kwNames) {
        refuseKeywords("list", kwNames);
        Arguments.atMost("list", args, kwNames, 1);
        return args.length == 0 ? null : args[0];
    }

    /** Every value of an iterable, in order. Shared with the interpreter's own {@code [*x]} paths. */
    static List<PyObject> materialise(PyObject source) {
        List<PyObject> out = new ArrayList<>();
        PyIterator iterator = Slots.iterator(source);
        PyObject item;
        while ((item = iterator.nextOrNull()) != null) {
            out.add(item);
        }
        return out;
    }

    /**
     * {@code dict()}, {@code dict(mapping)}, {@code dict(sequence_of_pairs)}, {@code dict(**kw)}.
     *
     * Every keyword becomes a key as it is, which is why {@code dict(self=1)} is a dict with the key
     * {@code "self"} — the name is not checked against anything.
     */
    private static PyObject mapping(PyObject[] args, String[] kwNames) {
        Arguments.atMost("dict", args, kwNames, 1);
        PyDict out = PyDict.empty();
        int positional = Arguments.positional(args, kwNames);
        if (positional > 0) {
            out.merge(args[0]);
        }
        if (kwNames != null) {
            for (int i = 0; i < kwNames.length; i++) {
                out.put(PyStr.of(kwNames[i]), args[positional + i]);
            }
        }
        return out;
    }

    /** {@code range(stop)} / {@code range(start, stop[, step])}, which is one to three integers. */
    static PyObject ranging(PyObject[] args, String[] kwNames) {
        refuseKeywords("range", kwNames);
        Arguments.between("range", args, kwNames, 1, 3);
        BigInteger start = BigInteger.ZERO;
        BigInteger stop;
        BigInteger step = BigInteger.ONE;
        if (args.length == 1) {
            stop = interpretedAsInteger(args[0]);
        } else {
            start = interpretedAsInteger(args[0]);
            stop = interpretedAsInteger(args[1]);
            if (args.length == 3) {
                step = interpretedAsInteger(args[2]);
            }
        }
        return PyRange.of(start, stop, step);
    }

    /** {@code slice(stop)}, {@code slice(start, stop)}, {@code slice(start, stop, step)}. */
    static PyObject slicing(PyObject[] args, String[] kwNames) {
        refuseKeywords("slice", kwNames);
        Arguments.between("slice", args, kwNames, 1, 3);
        PyObject none = PyNone.INSTANCE;
        return switch (Arguments.count(args, kwNames)) {
            case 1 -> PySlice.of(none, args[0], none);
            case 2 -> PySlice.of(args[0], args[1], none);
            default -> PySlice.of(args[0], args[1], args[2]);
        };
    }

    /**
     * {@code reversed(sequence)}, the one builtin that is a type and makes its own cursor.
     *
     * <p>The two refusals are {@code reversed_vectorcall}'s and come in its order — {@code _PyArg_NoKwnames}
     * before {@code _PyArg_CheckPositional} — because the parameter is positional-only, so no spelling of a
     * keyword can reach the count. What is left is one value, and the questions the constructor asks of it
     * belong to {@link Reversed}.
     */
    static PyObject reversing(PyObject[] args, String[] kwNames) {
        refuseKeywords("reversed", kwNames);
        Arguments.exactly("reversed", args, kwNames, 1);
        return Reversed.over(args[0]);
    }

    // --- text ------------------------------------------------------------------------------

    private static final String[] STR_NAMES = {"object", "encoding", "errors"};
    private static final PyObject[] STR_DEFAULTS = {
        PyStr.of(""), PyStr.of("utf-8"), PyStr.of("strict"),
    };

    /**
     * {@code str(x)}, and the decoding form {@code str(b, encoding, errors)}.
     *
     * The two forms are told apart by whether a second argument arrived at all, not by what the first
     * one is: {@code str(1, "utf-8")} is a decoding error about the {@code int}. The extra arguments'
     * types are checked first, which is why {@code str(1, 2)} complains about {@code encoding} rather
     * than about the number, and four arguments is the legacy count message instead.
     *
     * <p>The four arity refusals come in the reference's own split: a call that gave four positionals
     * is counted the legacy way ({@code str expected at most 3 arguments, got 4}), while four arguments
     * that include a name keep the parentheses ({@code str() takes at most 3 arguments (4 given)}), and
     * a name that fills a position already given says so without the word {@code multiple}
     * ({@code argument for str() given by name ('encoding') and position (2)}).
     */
    private static PyObject text(PyObject[] args, String[] kwNames) {
        int keywords = kwNames == null ? 0 : kwNames.length;
        int positional = Arguments.positional(args, kwNames);
        if (positional > STR_NAMES.length) {
            throw Slots.typeError(
                    "str expected at most %d arguments, got %d", STR_NAMES.length, positional);
        }
        if (args.length > STR_NAMES.length) {
            throw Slots.typeError(
                    "str() takes at most %d arguments (%d given)", STR_NAMES.length, args.length);
        }
        PyObject[] given = STR_DEFAULTS.clone();
        System.arraycopy(args, 0, given, 0, positional);
        for (int i = 0; i < keywords; i++) {
            int at = -1;
            for (int j = 0; j < STR_NAMES.length; j++) {
                if (STR_NAMES[j].equals(kwNames[i])) {
                    at = j;
                    break;
                }
            }
            if (at < 0) {
                throw Slots.typeError(
                        "str() got an unexpected keyword argument '%s'", kwNames[i]);
            }
            if (at < positional) {
                throw Slots.typeError(
                        "argument for str() given by name ('%s') and position (%d)",
                        kwNames[i], at + 1);
            }
            given[at] = args[positional + i];
        }
        PyObject value = given[0];
        if (args.length < 2) {
            // `str(s)` of an exact str is that str; of a subclass it asks the class's `__str__` and
            // otherwise copies the value `PyObject_Str` reads, so `type(str(tag))` is `str` and not
            // `Tag`. Any other object hands back the very str its `__str__` answered — a subclass
            // written there is not copied.
            if (value.getType() == PyType.STR) {
                return value;
            }
            return value.strObject();
        }
        String codec = given[1] == PyNone.INSTANCE
                ? "utf-8"
                : requiredText("encoding", given[1]);
        String mode = given[2] == PyNone.INSTANCE
                ? "strict"
                : requiredText("errors", given[2]);
        byte[] source = PyMemoryView.bufferIfAny(value);
        if (source == null) {
            throw Slots.typeError(
                    "decoding to str: need a bytes-like object, %s found", value.getType().name());
        }
        return PyStr.of(Decoder.decode(source, codec, mode));
    }

    /** An argument that CPython requires to be a {@code str}, checked positionally or by name alike. */
    private static String requiredText(String name, PyObject value) {
        if (value instanceof PyStr s) {
            return s.getValue();
        }
        throw Slots.typeError(
                "str() argument '%s' must be str, not %s", name, value.getType().name());
    }

    /** {@code bytes()}'s three parameters, the first of them positional-only. */
    private static final String[] BYTES_NAMES = {"", "encoding", "errors"};

    /**
     * {@code bytes_new_impl} (Objects/bytesobject.c:2766).
     *
     * <p>The three parameters are Clinic's {@code str} converters, and a converter is what decides that
     * {@code None} is not nothing: {@code bytes("x", None)} is refused as {@code bytes() argument
     * 'encoding' must be str, not None}, while {@code bytes("x")} — which says nothing about an encoding —
     * is the one that reaches the impl with {@code encoding == NULL} and answers {@code string argument
     * without an encoding}. A name that arrives twice is refused by the parser before any converter looks at
     * it, and so is a fourth argument of any kind.
     *
     * <p>What the impl then asks, in this order: whether an encoding was given at all, whether the source is
     * text, and whether only an errors was given. The two sentences that name no argument are CPython's, and
     * which of the pair a call earns depends on the source — {@code bytes("abc", errors="ignore")} is the
     * string's complaint about the missing encoding, {@code bytes(3, errors="ignore")} and
     * {@code bytes(b"x", errors="ignore")} are the "without a string argument" that says the source was never
     * a string.
     */
    private static PyObject bytes(PyObject[] args, String[] kwNames) {
        PyObject[] given =
                Arguments.parameters("bytes", args, kwNames, BYTES_NAMES, new PyObject[0], 0);
        String codec = codecArgument("bytes", "encoding", given[1]);
        String mode = codecArgument("bytes", "errors", given[2]);
        PyObject value = given[0];
        if (value == null) {
            if (codec != null || mode != null) {
                throw Slots.typeError(
                        codec != null
                                ? "encoding without a string argument"
                                : "errors without a string argument");
            }
            return PyBytes.EMPTY;
        }
        boolean textual = value instanceof PyStr;
        if (codec != null) {
            if (!(value instanceof PyStr text)) {
                throw Slots.typeError("encoding without a string argument");
            }
            return PyBytes.encodeText(text.getValue(), codec, mode == null ? "strict" : mode);
        }
        if (mode != null) {
            throw Slots.typeError(
                    textual ? "string argument without an encoding" : "errors without a string argument");
        }
        // `bytes_result_unchanged`: an exact bytes is what was asked for, and nothing else is tried.
        if (value.getType() == PyType.BYTES) {
            return value;
        }
        // Before any other reading of the value, `__bytes__` gets the first word — on a bytes
        // subclass it is the inherited method (which copies to an exact bytes) or the override, and on
        // an ordinary object it is how `bytes(WithBytes())` is answered at all. Only `bytes` asks:
        // `bytearray(WithBytes())` is a refusal. A `str` subclass may answer here too; the complaint
        // about a missing encoding belongs to the tail, once no `__bytes__` has spoken (CPython reaches
        // it from `PyBytes_FromObject`).
        PyObject answered = Specials.invoke(value, "__bytes__");
        if (answered != Slots.DECLINED) {
            if (answered instanceof PyBytes) {
                return answered;
            }
            throw Slots.typeError(
                    "__bytes__ returned non-bytes (type %s)", answered.getType().filedName());
        }
        if (textual) {
            throw Slots.typeError("string argument without an encoding");
        }
        Long count = askedForOctets(value);
        if (count != null) {
            if (count < 0) {
                throw Slots.valueError("negative count");
            }
            return PyBytes.wrap(new byte[Numbers.total(count)]);
        }
        if (value instanceof PyBytes source) {
            return PyBytes.wrap(source.getValue().clone());
        }
        // A buffer argument is copied octet for octet, not element by element: `bytes(array('i',
        // [1]))` is four octets, and `bytes(memoryview(array('i', [1])))` is the same four.
        if (value instanceof PyArray array) {
            return PyBytes.wrap(array.rawBytes());
        }
        if (value instanceof PyMemoryView view) {
            return view.toBytes("C");
        }
        // A PickleBuffer exports one basic run, so `bytes(pb)` copies it the same way.
        if (value instanceof PyPickleBuffer buffer) {
            return buffer.octets();
        }
        // A bytearray is copied from its run, not walked: `PyBytes_FromObject` reads
        // `PyByteArray_GET_SIZE`, so a subclass whose `__len__` raises still converts.
        if (value instanceof PyByteArray run) {
            return PyBytes.wrap(run.raw().clone());
        }
        return PyBytes.wrap(fromIterator(value));
    }

    /**
     * {@code bytearray()}'s three parameters. All of them are nameable — {@code bytearray(source='ab',
     * encoding='ascii')} works — where {@code bytes}' first is positional-only.
     */
    private static final String[] BYTEARRAY_NAMES = {"source", "encoding", "errors"};

    /** {@code bytearray(args, kw)}: an empty run, filled the way {@code __init__} fills an existing one. */
    private static PyByteArray bytearray(PyObject[] args, String[] kwNames) {
        PyByteArray target = PyByteArray.empty();
        fillByteArray(target, args, kwNames);
        return target;
    }

    /**
     * {@code bytearray_init_impl} (Objects/bytearrayobject.c), which the constructor and
     * {@code bytearray.__init__} both run.
     *
     * <p>The order is the whole of the subtlety. Clinic's converters run first, so
     * {@code bytearray(b'', None)} refuses the null encoding and leaves an existing value untouched. Then
     * the run is cleared, and only then are the shapes read — which is why {@code b.__init__('a')} and
     * {@code b.__init__(errors='strict')} both leave {@code b} empty even though neither adds a byte.
     *
     * <p>Text, an octet count, bytes and a bytearray each arrive with their length already known, and each
     * one resize once. A list or a tuple is read into an array first so that a bad element leaves the run
     * empty, while any other iterable is appended one octet at a time — which is why
     * {@code b.__init__((x for x in [65, 300]))} keeps the {@code b'A'} it had already written. The float
     * case is the iterable case: a value with no {@code __index__} is asked for an iterator, and what
     * {@code PyObject_GetIter} refuses becomes {@code cannot convert 'float' object to bytearray}.
     */
    static void fillByteArray(PyByteArray target, PyObject[] args, String[] kwNames) {
        PyObject[] given =
                Arguments.parameters("bytearray", args, kwNames, BYTEARRAY_NAMES, new PyObject[0], 0);
        String codec = codecArgument("bytearray", "encoding", given[1]);
        String mode = codecArgument("bytearray", "errors", given[2]);
        PyObject source = given[0];
        target.clear();
        if (source instanceof PyStr text) {
            if (codec == null) {
                throw Slots.typeError("string argument without an encoding");
            }
            target.set(
                    PyBytes.encodeText(text.getValue(), codec, mode == null ? "strict" : mode)
                            .getValue());
            return;
        }
        if (codec != null) {
            throw Slots.typeError("encoding without a string argument");
        }
        if (mode != null) {
            throw Slots.typeError("errors without a string argument");
        }
        if (source == null) {
            return;
        }
        Long count = askedForOctets(source);
        if (count != null) {
            if (count < 0) {
                throw Slots.valueError("negative count");
            }
            target.zeroed(Numbers.total(count));
            return;
        }
        if (source instanceof PyBytes bytes) {
            target.set(bytes.getValue());
            return;
        }
        if (source instanceof PyByteArray octets) {
            target.set(octets.raw());
            return;
        }
        if (source instanceof PyArray array) {
            target.set(array.rawBytes());
            return;
        }
        if (source instanceof PyMemoryView view) {
            target.set(view.toBytes("C").getValue());
            return;
        }
        if (source instanceof PyPickleBuffer buffer) {
            target.set(buffer.octets().getValue());
            return;
        }
        if (source instanceof PyList || source instanceof PyTuple) {
            List<PyObject> items = new ArrayList<>();
            PyIterator iterator = Slots.iterator(source);
            PyObject read;
            while ((read = iterator.nextOrNull()) != null) {
                items.add(read);
            }
            byte[] out = new byte[items.size()];
            for (int i = 0; i < out.length; i++) {
                out[i] = PyByteArray.octetOf(items.get(i));
            }
            target.set(out);
            return;
        }
        PyIterator iterator;
        try {
            iterator = Slots.iterator(source);
        } catch (PyRaise refusal) {
            if (!refusal.value().exceptionType().matches(ExceptionTypes.TYPE_ERROR)) {
                throw refusal;
            }
            throw Slots.typeError(
                    "cannot convert '%s' object to bytearray", source.getType().name());
        }
        PyObject item;
        while ((item = iterator.nextOrNull()) != null) {
            target.appendOctet(PyByteArray.octetOf(item));
        }
    }

    /**
     * {@code memoryview(object)}: the window the one named argument exports.
     *
     * <p>The argument is called {@code object} and is read either positionally or by that name. A
     * keyword of any other name is not answered as an unexpected keyword, because the count tests run
     * before the name is looked at and the missing required argument is what is left — which is why
     * {@code memoryview(foo=1)} says the argument is missing rather than that {@code foo} is unknown.
     *
     * <p>The too-many sentence differs by where the excess lies, and only the positional count changes
     * the wording: with no position given the call filled its one slot from keywords and the complaint
     * is a keyword argument, while any position at all makes it an argument. Both count every value
     * handed over, which is why {@code memoryview(b"ab", object=b"cd", foo=1)} says three.
     */
    private static PyObject memoryview(PyObject[] args, String[] kwNames) {
        int keywords = kwNames == null ? 0 : kwNames.length;
        int positional = args.length - keywords;
        if (args.length > 1) {
            throw Slots.typeError(
                    positional == 0
                            ? "memoryview() takes at most 1 keyword argument (%d given)"
                            : "memoryview() takes at most 1 argument (%d given)",
                    args.length);
        }
        if (args.length == 1 && (positional == 1 || "object".equals(kwNames[0]))) {
            return PyMemoryView.of(args[0]);
        }
        throw Slots.typeError("memoryview() missing required argument 'object' (pos 1)");
    }

    /**
     * {@code PyBytes_FromObject}'s last step: the values of an iterable, or the constructor's own
     * refusal for anything that cannot be read as one.
     *
     * <p>Only the {@code TypeError} of {@code PyObject_GetIter} becomes {@code cannot convert 'X' object
     * to bytes} — a {@code TypeError} raised further down, by the iterator or by an item that is not a
     * number, is what {@code _PyBytes_FromIterator} reported and stays as it is. That is why a float is
     * refused by its class and not as {@code 'float' object is not iterable}: {@code bytes(1.5)} says
     * {@code cannot convert 'float' object to bytes}.
     */
    private static byte[] fromIterator(PyObject value) {
        PyIterator iterator;
        try {
            iterator = Slots.iterator(value);
        } catch (PyRaise refusal) {
            if (!refusal.value().exceptionType().matches(ExceptionTypes.TYPE_ERROR)) {
                throw refusal;
            }
            throw Slots.typeError(
                    "cannot convert '%s' object to bytes", value.getType().name());
        }
        // Each item is converted as it is reached rather than after the walk, because its `__index__`
        // is arbitrary code that may change the iterable — `bytes(a)` with an item that clears `a`
        // stops there, and one that appends keeps the walk going (gh-91153).
        ByteArrayOutputStream out = new ByteArrayOutputStream(Slots.lengthHint(value, 8));
        for (PyObject item = iterator.nextOrNull(); item != null; item = iterator.nextOrNull()) {
            BigInteger number = Numbers.asIndex(item);
            if (number.signum() < 0 || number.compareTo(BYTE_LIMIT) > 0) {
                throw Slots.valueError("bytes must be in range(0, 256)");
            }
            out.write(number.byteValue());
        }
        return out.toByteArray();
    }

    /**
     * {@code bytes(x)}'s integer branch: {@code _PyIndex_Check} first, then a count read as a machine
     * word in {@link Numbers#repeat}'s own refusal.
     *
     * <p>The answer is null exactly where CPython answers {@code PyErr_Clear()} and lets the value fall
     * through to {@code PyBytes_FromObject}: a bad {@code __index__} is a {@code TypeError}, and a
     * {@code TypeError} is the one refusal the constructor does not keep. So {@code bytes(BadIndex())} is
     * {@code cannot convert 'BadIndex' object to bytes} — the iterable path's complaint, which is what the
     * measured answer says — while {@code bytes(Big())} is an {@code OverflowError} the constructor has
     * already committed to and does raise. A value with no {@code __index__} never enters this branch.
     */
    private static Long askedForOctets(PyObject value) {
        if (!Numbers.isIndex(value)) {
            return null;
        }
        try {
            return Numbers.repeat(value);
        } catch (PyRaise refusal) {
            if (!refusal.value().exceptionType().matches(ExceptionTypes.TYPE_ERROR)) {
                throw refusal;
            }
            return null;
        }
    }

    private static final BigInteger BYTE_LIMIT = BigInteger.valueOf(255);

    /**
     * Clinic's {@code str} converter over one of {@code bytes()}'s two codec names.
     *
     * <p>Absent is not the same as {@code None}: the null this returns means the parameter was never
     * mentioned, and only a value that was mentioned is asked whether it is text. The {@code embedded null
     * character} refusal is the converter's too, made after the type check and before the codec is named.
     */
    private static String codecArgument(String owner, String name, PyObject value) {
        if (value == null) {
            return null;
        }
        if (!(value instanceof PyStr text)) {
            throw Slots.typeError(
                    "%s() argument '%s' must be str, not %s", owner, name, Slots.argumentName(value));
        }
        return noNullByte(text.getValue());
    }

    /** The {@code strlen} test of a Clinic {@code str} converter, made on the text it just read. */
    private static String noNullByte(String value) {
        if (value.indexOf('\0') >= 0) {
            throw Slots.valueError("embedded null character");
        }
        return value;
    }

    /**
     * The text of a {@code str}, {@code bytes} or {@code bytearray} argument, or null for anything else.
     *
     * <p>Both octet types are read as ASCII, which is what lets {@code float(bytearray(b'1.5'))} work and
     * {@code float(b'\xd9\xdb')} fail. {@code int} does not come through here: it keeps the octets so
     * that its refusal can show a {@code bytes} repr.
     */
    private static String textual(PyObject value) {
        if (value instanceof PyStr s) {
            return s.getValue();
        }
        if (value instanceof PyBytes b) {
            // Bytes are read as ASCII: int(b'12') works and int(b'\xd9\xdb') does not, because the
            // digits an integer literal may use are ASCII digits whatever the encoding story says.
            return new String(b.getValue(), java.nio.charset.StandardCharsets.ISO_8859_1);
        }
        if (value instanceof PyByteArray b) {
            return new String(
                    java.util.Arrays.copyOf(b.raw(), b.size()),
                    java.nio.charset.StandardCharsets.ISO_8859_1);
        }
        return null;
    }

    // --- type itself -----------------------------------------------------------------------

    // --- keyword plumbing ------------------------------------------------------------------

    /** The family whose keywords are all positional-only: {@code bool()}, {@code list()}, {@code range()}. */
    private static void refuseKeywords(String name, String[] kwNames) {
        if (kwNames != null) {
            throw Slots.typeError("%s() takes no keyword arguments", name);
        }
    }

    /** The value {@code name} was given, or null; keyword values trail the positional ones. */
    private static PyObject keyword(String[] kwNames, PyObject[] args, int positional, String name) {
        if (kwNames == null) {
            return null;
        }
        for (int i = 0; i < kwNames.length; i++) {
            if (kwNames[i].equals(name)) {
                return args[positional + i];
            }
        }
        return null;
    }

    private static PyObject keywordOr(
            String[] kwNames, PyObject[] args, int positional, String name, PyObject fallback) {
        PyObject given = keyword(kwNames, args, positional, name);
        return given == null ? fallback : given;
    }

    /** A name the signature does not have, refused in the form that names its parameters. */
    private static void acceptKeywordsOnly(String qualified, String[] kwNames, String... allowed) {
        if (kwNames == null) {
            return;
        }
        for (String keyword : kwNames) {
            boolean found = false;
            for (String name : allowed) {
                if (name.equals(keyword)) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                throw Slots.typeError(
                        "%s() got an unexpected keyword argument '%s'", qualified, keyword);
            }
        }
    }

    /**
     * {@code _deque_iterator(deque, index)} and its reverse twin.
     *
     * <p>{@code dequeiter_new} and {@code dequereviter_new} read the deque first and a
     * {@code Py_ssize_t} second, clip it into {@code [0, len]} and ignore keywords entirely — the
     * cursor's state is the only thing either type accepts, and it is positional.
     */
    private static PyObject dequeCursor(PyType type, PyObject[] args) {
        if (args.length < 1) {
            throw Slots.typeError("function takes at least 1 argument (0 given)");
        }
        if (args.length > 2) {
            throw Slots.typeError(
                    "function takes at most 2 arguments (%d given)", args.length);
        }
        if (!(args[0] instanceof PyDeque deque)) {
            throw Slots.typeError(
                    "argument 1 must be collections.deque, not %s",
                    args[0].getType().filedName());
        }
        long offset = args.length > 1 ? Numbers.size(args[1]) : 0;
        int at = (int) (offset < 0 ? 0 : Math.min(offset, deque.size()));
        return type == PyType.DEQUE_REVERSE_ITERATOR
                ? SequenceIterators.dequeBackwardsAt(deque, at)
                : SequenceIterators.dequeAt(deque, at);
    }
}
