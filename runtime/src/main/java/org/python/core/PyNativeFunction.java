package org.python.core;

/**
 * A function implemented in Java, seen from Python: what {@code print}, {@code len} and the methods of
 * the built-in types are made of.
 *
 * They share one shape so that a call site cannot tell them apart — all of them take CPython's
 * vectorcall arguments and answer with a value or a Python exception, which is why {@code CALL} has a
 * single implementation of argument count and keyword handling rather than one per kind of callee.
 */
public final class PyNativeFunction extends PyObject implements Descriptors.Protocol, FunctionFields {

    /**
     * A native body.
     *
     * @param args positional arguments, followed — when {@code kwNames} is not null — by one value
     *     per keyword, in the order {@code kwNames} gives
     * @param kwNames interned keyword names, or null when the call was purely positional
     */
    public interface Body {
        PyObject apply(PyObject[] args, String[] kwNames);
    }

    private final String name;
    private final Body body;

    /**
     * The owner this function was reached through, or null when it is a plain function.
     *
     * {@code int.mro} is one of these: a builtin method that needs no receiver of its own keeps its body
     * and gains the type it was read from, which is what makes {@code int.mro()} answer for {@code int}
     * while {@code str.upper} — a method that does take a receiver — stays a
     * {@link PyMethodDescriptor}. CPython hands out a fresh object each time, so {@code int.mro is int.mro}
     * is false, and this is a fresh object for the same reason.
     */
    private final PyObject receiver;

    /**
     * CPython's {@code ml_doc}, kept exactly as the C source writes it, or null where the built-in says
     * nothing and {@code __doc__} reads {@code None}.
     *
     * <p>That includes the argument table {@code __text_signature__} reads itself out of: {@code all}'s
     * first line is {@code all($module, iterable, /)} and its {@code __doc__} is everything below the
     * {@code --} rule, because both names are cut from this one text by the same two helpers CPython
     * uses — {@code find_signature} and {@code skip_signature}. A handful of the builtins carry a
     * sentence of their own — {@code sys.excepthook} among them — and a person reading it off the
     * function is reading the same text the docs print.
     */
    private final String doc;

    /**
     * The type a static method is named after, or null for every other builtin.
     *
     * <p>{@code bytes.maketrans} belongs to a type but takes no receiver, so CPython qualifies its name
     * with the type ({@code __qualname__} is {@code bytes.maketrans}) while its {@code __self__} reads
     * {@code None}. The name alone is not enough to print that, and the receiver is not the answer,
     * because a receiver would also be prepended to the arguments.
     */
    private final PyType declaredBy;

    /**
     * Whether the first argument of this body is the class it was reached through: {@code METH_CLASS}.
     *
     * <p>CPython keeps such a builtin in the type's dictionary as a {@code classmethod_descriptor}, whose
     * getter ignores the object it was handed and binds to the <em>class the read ran on</em> — which is
     * what makes {@code bool.from_bytes(b'\xff')} a {@code bool} and {@code int.from_bytes} the same call
     * over {@code int}. A function that is not one of these is not a descriptor at all: reading
     * {@code bytes.maketrans} hands out the very object the dictionary holds.
     */
    private final boolean onType;

    /**
     * Whether this is a method filed in a class's own namespace — {@code defaultdict.__missing__} — rather
     * than a plain builtin.
     *
     * <p>CPython writes such a member as a {@code PyMethodDef} row of the type, so its dictionary holds a
     * method descriptor and a read off a value binds that value. A hand-built class has no method table to
     * compile one from, so the function itself says it binds: the read makes a {@link PyBoundBuiltin} that
     * hands the body its receiver first. A {@code staticmethod} row and the function a module exports stay
     * not descriptors, which is the difference {@code bytes.maketrans is b''.maketrans} rests on.
     */
    private final boolean method;

    /**
     * The type whose dictionary holds this class method, or {@code null} for every other builtin.
     *
     * <p>A {@code classmethod_descriptor} names its declaring type in three places: as {@code
     * __objclass__}, as the type in its {@code method_repr} — {@code <method 'fromhex' of 'bytes'
     * objects>} — and as the qualifier of the {@code __qualname__} the dictionary entry answers with. Once
     * a class is bound to the method it is an ordinary {@code builtin_function_or_method} again and says
     * none of that: {@code bytes.fromhex} has no {@code __objclass__} at all.
     */
    private final PyType declaring;

    /**
     * The row's {@code PyMethodDef} flags, which is the second way CPython builds a
     * {@code __text_signature__}: a body registered {@code METH_O} and documented with a sentence
     * rather than a clinic table still answers {@code ($self, object, /)}.
     *
     * <p>Zero for a body whose arguments arrive as a vectorcall, because a row with neither
     * {@code METH_NOARGS} nor {@code METH_O} has no table to invent.
     */
    private final int flags;

    /**
     * The module whose dictionary holds this function, or {@code null} for a member of a type.
     *
     * <p>CPython's {@code PyModule_AddFunctions} makes the module {@code m_self}, and a {@code METH_O}
     * body is handed that argument only to ignore it, so it shows through in three reads and nowhere in
     * the call: {@code __self__} answers the module, {@code __qualname__} stays the bare name a module's
     * function has, and {@code __reduce__} answers the name alone instead of a {@code getattr}. It is not
     * the {@link #receiver}, which the call puts in front of its arguments.
     */
    private PyObject home;

    /**
     * CPython's {@code m_module}: the one of this function's names that is storage rather than a read,
     * because {@code methodobject.c} files it as a {@code PyMemberDef} over the field.
     */
    private PyObject module;

    public PyNativeFunction(String name, Body body) {
        this(name, body, null, null, null, false, null, false, 0);
    }

    private PyNativeFunction(
            String name,
            Body body,
            PyObject receiver,
            String doc,
            PyType declaredBy,
            boolean onType,
            PyType declaring,
            boolean method,
            int flags) {
        super(
                onType && receiver == null
                        ? PyType.CLASS_METHOD_DESCRIPTOR
                        : PyType.BUILTIN_FUNCTION);
        this.name = name;
        this.body = body;
        this.receiver = receiver;
        this.doc = doc;
        this.declaredBy = declaredBy;
        this.onType = onType;
        this.declaring = declaring;
        this.method = method;
        this.flags = flags;
    }

    /**
     * A method of a class whose dictionary is written by hand rather than compiled from a table.
     *
     * <p>{@code _collections.defaultdict} is the one such class: its three members take a receiver the way
     * {@code defdict_missing} does, and a read off a value has to bind it. Everything else built here is a
     * module function or a class method and is filed by the factory below or by {@link Members}.
     */
    public static PyNativeFunction method(String name, Body body) {
        return new PyNativeFunction(name, body, null, null, null, false, null, true, 0);
    }

    /**
     * A class method of {@code owner} as its dictionary holds it: with no receiver attached yet.
     *
     * <p>The receiver is what the read makes, not what the table keeps, so {@code int.from_bytes} and
     * {@code bool.from_bytes} are two objects naming two different classes over one body.
     */
    static PyNativeFunction onType(PyType owner, String name, Body body) {
        return new PyNativeFunction(name, body, null, null, null, true, owner, false, 0);
    }

    /**
     * A method of {@code owner} that takes no receiver: {@code bytes.maketrans}.
     *
     * <p>One object serves the type and every value of it, which is what makes {@code bytes.maketrans is
     * b''.maketrans} true, and it answers {@code __self__} with {@code None} rather than with the type
     * that names it.
     */
    static PyNativeFunction declaredBy(PyType owner, String name, Body body) {
        return new PyNativeFunction(name, body, null, null, owner, false, null, false, 0);
    }

    /** This method read through {@code owner}, with the receiver already attached to it. */
    PyNativeFunction withReceiver(PyObject owner) {
        return keeping(new PyNativeFunction(name, body, owner, doc, declaredBy, onType, declaring, method, flags));
    }

    /** This function answering {@code __doc__} with {@code text} rather than with {@code None}. */
    PyNativeFunction documented(String text) {
        return keeping(new PyNativeFunction(name, body, receiver, text, declaredBy, onType, declaring, method, flags));
    }

    /**
     * This function carrying the {@code PyMethodDef} flags its row was registered with.
     *
     * <p>Only {@code __text_signature__} reads them, and only for a row whose sentence has no clinic
     * table above it; the call itself takes its arguments the way the body always did.
     */
    PyNativeFunction filedWith(int rowFlags) {
        return keeping(
                new PyNativeFunction(name, body, receiver, doc, declaredBy, onType, declaring, method, rowFlags));
    }

    /**
     * The two fields a module's table writes, moved onto a copy of the function they were written on.
     *
     * <p>{@link #withReceiver} and {@link #documented} each change one thing about a function, and the
     * module it belongs to is not that thing — so a copy made after {@link #belongingTo} has run still
     * reads the same {@code __self__} and the same {@code __module__} as the entry the dictionary holds.
     */
    private PyNativeFunction keeping(PyNativeFunction copy) {
        copy.home = home;
        copy.module = module;
        return copy;
    }

    /**
     * {@code PyModule_AddFunctions}: the module a function is entered in becomes its {@code m_self} and
     * its name becomes its {@code m_module}.
     *
     * <p>Written here rather than in the constructor because this runtime builds the built-in namespace
     * first and the module that owns it afterwards, which is the same order CPython's module table is
     * filled in — {@code m_methods} is read once the {@code PyModuleDef} has a dictionary to put it in.
     */
    void belongingTo(PyModule owner) {
        home = owner;
        if (module == null) {
            module = PyStr.of(owner.name());
        }
    }

    /**
     * Files this function under a module of its own, before {@link #belongingTo} names it after the
     * namespace that exposes it.
     *
     * <p>{@code open} is the one row here that {@code _io} files rather than {@code bltinmodule.c}: its
     * {@code __module__} reads {@code '_io'} while the namespace that hands it out is {@code builtins}.
     * CPython gets both because {@code _io} puts the function in the built-in namespace itself; this is
     * the same split written down before the namespace is built.
     */
    PyNativeFunction moduleNamed(String name) {
        module = PyStr.of(name);
        return this;
    }

    /**
     * Reading this member as an attribute of a class, which is the whole of a class method's descriptor
     * half: the type the read ran on becomes the receiver, and the object it ran on — if there was one —
     * is dropped, exactly as {@code classmethod_get} drops it.
     *
     * <p>Anything already bound answers with itself, so a second read of a member that a table hands out
     * bound cannot bind the receiver again.
     */
    @Override
    public PyObject asAttribute(PyObject obj, PyObject owner) {
        if (onType && receiver == null) {
            return boundTo(owner);
        }
        if (method && obj != null) {
            return new PyBoundBuiltin(
                    name,
                    doc,
                    0,
                    (self, args, kwNames) -> {
                        PyObject[] all = new PyObject[args.length + 1];
                        all[0] = self;
                        System.arraycopy(args, 0, all, 1, args.length);
                        return body.apply(all, kwNames);
                    },
                    obj,
                    obj.adaptedFor(obj.getType()));
        }
        return this;
    }

    /**
     * {@code classmethod_get}: the class a read runs on, checked before it is attached.
     *
     * <p>Two refusals, both naming the type that declares the method rather than the one being bound. The
     * second is what stops {@code int.__dict__["from_bytes"].__get__(None, str)} from handing out a method
     * over a class that could never hold the value it builds.
     */
    private PyNativeFunction boundTo(PyObject owner) {
        if (!(owner instanceof PyType type)) {
            throw Slots.typeError(
                    "descriptor '%s' for type '%s' needs a type, not a '%s' as arg 2",
                    name, declaring.filedName(), owner.getType().filedName());
        }
        if (!type.matches(declaring)) {
            throw Slots.typeError(
                    "descriptor '%s' requires a subtype of '%s' but received '%s'",
                    name, declaring.filedName(), type.filedName());
        }
        return withReceiver(owner);
    }

    /**
     * Only a class method or a method of a hand-written class is a descriptor; a static method or a plain
     * builtin is not one.
     */
    @Override
    public boolean binds() {
        return onType || method;
    }

    /** The name CPython qualifies a receiver-bound method with: {@code int.mro}. */
    String qualifiedName() {
        if (receiver instanceof PyType owner) {
            return owner.name() + "." + name;
        }
        if (declaring != null) {
            return declaring.name() + "." + name;
        }
        return declaredBy == null ? name : declaredBy.name() + "." + name;
    }

    /** A body that takes positionals only; a keyword argument reaching it is an error, as in Python. */
    public static PyNativeFunction positional(String name, java.util.function.Function<PyObject[], PyObject> body) {
        return new PyNativeFunction(name, (args, kwNames) -> {
            if (kwNames != null) {
                throw Slots.typeError("%s() takes no keyword arguments", name);
            }
            return body.apply(args);
        });
    }

    public String name() {
        return name;
    }

    @Override
    public PyObject call(PyObject[] args, PyTuple kwNames) {
        if (receiver == null) {
            if (onType) {
                return classMethodCall(args, kwNames);
            }
            return body.apply(args, PyBoundMethod.keywordNames(kwNames));
        }
        PyObject[] withSelf = new PyObject[args.length + 1];
        withSelf[0] = receiver;
        System.arraycopy(args, 0, withSelf, 1, args.length);
        return body.apply(withSelf, PyBoundMethod.keywordNames(kwNames));
    }

    @Override
    public boolean isCallable() {
        return true;
    }

    /**
     * {@code classmethoddescr_call}: calling the dictionary's own entry, which takes its class as the
     * first argument and then behaves as the bound method it makes itself into.
     *
     * <p>{@code bytes.__dict__["fromhex"](bytes, "61")} is {@code bytes.fromhex("61")}, and the argument
     * that names no class at all is refused before the body is reached — with the sentence a descriptor
     * tells rather than the one the method's own parameter list would.
     */
    private PyObject classMethodCall(PyObject[] args, PyTuple kwNames) {
        String[] names = PyBoundMethod.keywordNames(kwNames);
        if (Arguments.positional(args, names) < 1) {
            throw Slots.typeError(
                    "descriptor '%s' of '%s' object needs an argument", name, declaring.filedName());
        }
        return boundTo(args[0])
                .call(java.util.Arrays.copyOfRange(args, 1, args.length), kwNames);
    }

    @Override
    public PyObject getAttr(String attribute) {
        return switch (attribute) {
            case "__name__" -> PyStr.of(name);
            case "__qualname__" -> PyStr.of(qualifiedName());
            // Both of these are cut out of `ml_doc` by the same two walks `typeobject.c` uses for every
            // built-in's sentence, so the table's `__doc__` and its `__text_signature__` agree whatever
            // sentence was transcribed and whichever half of it a person asks for.
            case "__doc__" -> docOf(name, doc);
            case "__text_signature__" -> signatureOfBuiltin(
                    name,
                    doc,
                    flags,
                    declaring != null
                            ? declaring.name()
                            : declaredBy != null ? declaredBy.name() : null);
            // `m_module`: the module whose table files this function sets it, and every method a read
            // makes — bound or declared by a type — answers None, as CPython's methodobject.c does.
            case "__module__" -> module != null ? module : PyNone.INSTANCE;
            // `m_self`, and `None` where there is none to name: a function the registry built and no
            // module filed — an error handler — reads None rather than refusing the attribute, because
            // `methodobject.c` files the field unconditionally. Only the dictionary's own
            // classmethod_descriptor has no such field at all.
            case "__self__" -> receiver != null
                    ? receiver
                    : declaredBy != null
                            ? PyNone.INSTANCE
                            : home != null ? home
                                    : onType && declaring != null && receiver == null
                                            ? Slots.DECLINED
                                            : PyNone.INSTANCE;
            // Only the dictionary's own entry has an owner to name; the method a read makes has none.
            case "__objclass__" -> declaring != null && receiver == null
                    ? declaring
                    : Slots.DECLINED;
            // A classmethod_descriptor is a descriptor; the built-in method a read makes is not one, and
            // neither is a plain function like `len`, which CPython says has no `__get__` at all.
            case "__get__" -> onType && receiver == null
                    ? new PyNativeFunction(
                            "__get__", (args, kwNames) -> Descriptors.called(this, args, kwNames))
                    : Slots.DECLINED;
            default -> Slots.DECLINED;
        };
    }

    @Override
    public PyObject functionSelf() {
        // `m_self`, in the three shapes `methodobject.c` lets a module's table and a type's take.
        return receiver != null ? receiver : declaredBy != null ? declaredBy : home;
    }

    @Override
    public Object functionDefinition() {
        return body;
    }

    @Override
    public PyObject moduleValue() {
        return module;
    }

    @Override
    public void writeModule(PyObject value) {
        module = value;
    }

    @Override
    public boolean eq(PyObject other) {
        // `meth_richcompare`: the receiver and the `PyMethodDef`, both by identity. Two reads of one
        // method of one class are therefore equal, `bytes.fromhex == bytes.fromhex`, while two objects
        // over two classes are not — which is what the identity below would get wrong for the copies a
        // read makes rather than the entries a dictionary keeps.
        return other instanceof PyNativeFunction one
                && one.body == body
                && one.functionSelf() == functionSelf();
    }

    @Override
    public long hash() {
        // `meth_hash`: the generic hash of the receiver, crossed with the address of the method.
        PyObject self = functionSelf();
        long crossed = (self == null ? 0 : System.identityHashCode(self))
                ^ System.identityHashCode(body);
        return PyHash.avoidMinusOne(crossed);
    }

    /**
     * {@code _PyType_GetDocFromInternalDoc}: the sentence with its argument table cut off, or {@code
     * None} where there was nothing to say.
     *
     * <p>The cut only happens when the text both starts with the function's own name and carries the
     * {@code )\n--\n\n} rule after its table — {@code find_signature} and {@code skip_signature} in
     * {@code typeobject.c}. A sentence written without a table is kept whole, which is the case for every
     * built-in here whose text was transcribed rather than generated.
     */
    static PyObject docOf(String name, String internal) {
        int rule = table(name, internal);
        String text = rule < 0 ? internal : internal.substring(rule + SIGNATURE_END.length());
        return text == null || text.isEmpty() ? PyNone.INSTANCE : PyStr.of(text);
    }

    /**
     * {@code _PyType_GetTextSignatureFromInternalDoc} for a row whose text is the only place a table can
     * come from.
     *
     * <p>CPython has a second way of answering this — {@link #signatureFromFlags} makes a table out of the
     * {@code METH_NOARGS} or {@code METH_O} a row was registered with — and a row whose body takes an
     * argument list and keyword names is registered with neither, so the text is all it has. The rows the
     * method tables file by hand, without a clinic text at all, carry the flag and read the other form.
     */
    static PyObject signatureOf(String name, String internal) {
        return signatureOf(name, internal, 0);
    }

    /**
     * The same read with the row's own {@code PyMethodDef} flags beside it, which CPython tries second.
     *
     * <p>The order is the C function's: a text that carries a table wins, and the flag is only reached for
     * the rows whose {@code ml_doc} is a sentence with no table above it or nothing at all — {@code
     * bytes.__getnewargs__}, {@code int.conjugate}, the five {@code mappingproxy} views, {@code
     * object}'s two hooks and the seven generic subscripts. Those answer {@code ($self, /)} or {@code
     * ($type, object, /)} in the reference interpreter because a flag says so, not because anyone wrote it.
     */
    static PyObject signatureOf(String name, String internal, int flags) {
        int rule = table(name, internal);
        if (rule < 0) {
            String invented = signatureFromFlags(flags);
            return invented == null ? PyNone.INSTANCE : PyStr.of(invented);
        }
        return PyStr.of(internal.substring(signatureStart(name, internal), rule + 1));
    }

    /**
     * The rows CPython registers without any text signature at all.
     *
     * <p>A hand-built function has neither a clinic text nor a {@code METH_NOARGS}/{@code METH_O} flag,
     * so CPython would answer {@code None} for it. That is true for a handful of names here as well —
     * the ones the reference marks {@code no_signature} in {@code test_inspect} — and this set keeps
     * them honest while {@link #signatureOfBuiltin} gives the rest the one thing a call site can know
     * about them.
     */
    private static final java.util.Set<String> UNCONVERTED = java.util.Set.of(
            "min", "max", "__build_class__", "dir", "getattr", "next", "iter", "vars",
            "getsizeof", "set_asyncgen_hooks", "set_threshold", "islice", "repeat",
            "RLock", "OrderedDict", "defaultdict", "group", "throw", "athrow", "charbuffertype",
            "asctime", "ctime", "get_clock_info", "gmtime", "localtime", "strftime", "strptime",
            "clock_getres", "clock_settime", "clock_settime_ns", "pthread_getcpuclockid");

    /**
     * Rows whose text exists in the reference but is not a table {@code inspect} can read: the
     * {@code [optional]} brackets, an unrepresentable default and a non-literal one.
     *
     * <p>The reference answers a non-None {@code __text_signature__} for each and then refuses to make
     * a {@code Signature} out of it; this map keeps both halves of that behaviour.
     */
    private static final java.util.Map<String, String> OPAQUE = java.util.Map.ofEntries(
            java.util.Map.entry("anext",
                    "($module, async_iterator, default=<unrepresentable>, /)"),
            java.util.Map.entry("chmod",
                    "($module, /, path, mode, *, dir_fd=None,\n"
                            + "      follow_symlinks=(os.name != 'nt'))"),
            java.util.Map.entry("reduce",
                    "($module, function, iterable, /,\n       initial=functools._initial_missing)"),
            java.util.Map.entry("utime",
                    "($module, /, path, times=None, *, ns=<unrepresentable>,\n"
                            + "      dir_fd=None, follow_symlinks=True)"),
            java.util.Map.entry("warn_explicit",
                    "($module, /, message, category, filename, lineno,\n"
                            + "              module=<unrepresentable>, registry=None,\n"
                            + "              module_globals=None, source=None)"));

    /**
     * {@link #signatureOf} with the fallback a Java-backed builtin needs.
     *
     * <p>Argument Clinic has not been run over the hand-built rows — {@code operator.add}, {@code
     * time.time}, the {@code _io} methods — so their {@code ml_doc} is empty or a sentence with no
     * table. CPython answers {@code None} there because every public row in it was converted; this
     * runtime would rather say what it can prove, which for a body taking a vectorcall is an argument
     * list it checks itself. The names CPython leaves unconverted stay {@code None}, and the rows whose
     * text is there but unreadable keep the reference's own text.
     */
    static PyObject signatureOfBuiltin(String name, String internal, int flags) {
        return signatureOfBuiltin(name, internal, flags, null);
    }

    static PyObject signatureOfBuiltin(String name, String internal, int flags, String owner) {
        if (owner != null) {
            String key = owner + "." + name;
            String opaqueMethod = OPAQUE_METHODS.get(key);
            if (opaqueMethod != null) {
                return PyStr.of(opaqueMethod);
            }
            if (UNCONVERTED_METHODS.contains(key)) {
                return PyNone.INSTANCE;
            }
        }
        if (UNCONVERTED.contains(name)) {
            return PyNone.INSTANCE;
        }
        String opaque = OPAQUE.get(name);
        if (opaque != null) {
            return PyStr.of(opaque);
        }
        PyObject answer = signatureOf(name, internal, flags);
        if (answer instanceof PyNone) {
            return PyStr.of("(*args, **kwargs)");
        }
        return answer;
    }

    /**
     * {@link #signatureOf} with the fallback a hand-built type's method descriptor needs.
     *
     * <p>The built-in types written in Java register their members by hand rather than from a clinic
     * table, so a row such as {@code _io.StringIO.write} has no text to cut a table out of. The
     * reference's {@code dict.update} is the one such row CPython itself leaves without a signature,
     * and this set keeps it that way.
     */
    private static final java.util.Set<String> UNCONVERTED_METHODS = java.util.Set.of(
            "dict.update", "Generic.__class_getitem__", "Generic.__init_subclass__",
            // The reference leaves these slot and wrapper rows without a text signature.
            "async_generator.athrow", "coroutine.throw", "generator.throw", "Match.group",
            "BufferedRWPair.read", "BufferedRWPair.peek", "BufferedRWPair.read1",
            "BufferedRWPair.readinto", "BufferedRWPair.readinto1", "BufferedRWPair.write");

    /**
     * Rows whose text exists in the reference but is not a table {@code inspect} can read: the same
     * {@code <unrepresentable>} and bracket shapes {@link #OPAQUE} keeps for module functions.
     */
    private static final java.util.Map<String, String> OPAQUE_METHODS = java.util.Map.ofEntries(
            java.util.Map.entry("OrderedDict.pop", "($self, /, key, default=<unrepresentable>)"),
            java.util.Map.entry("deque.index", "($self, value, [start, [stop]])"),
            java.util.Map.entry("UserString.maketrans",
                    "(x, y=<unrepresentable>, z=<unrepresentable>, /)"),
            java.util.Map.entry("Text.maketrans",
                    "(x, y=<unrepresentable>, z=<unrepresentable>, /)"),
            java.util.Map.entry("str.maketrans",
                    "(x, y=<unrepresentable>, z=<unrepresentable>, /)"));

    static PyObject signatureOfMethod(PyType owner, String name, String internal, int flags) {
        String key = owner.name() + "." + name;
        String opaque = OPAQUE_METHODS.get(key);
        if (opaque != null) {
            return PyStr.of(opaque);
        }
        PyObject answer = signatureOf(name, internal, flags);
        if (answer instanceof PyNone && !UNCONVERTED_METHODS.contains(key)) {
            return PyStr.of("(*args, **kwargs)");
        }
        return answer;
    }

    /**
     * The built-in types CPython leaves without a text signature, and the two whose text exists but has
     * a shape {@code inspect} refuses to read ({@code deque} and a cell).
     *
     * <p>Everything else keeps whatever its {@code tp_doc} carries: a static built-in type with a
     * sentence and no table answers {@code None}, which is what the reference does for the iterator,
     * view and descriptor kinds. Only the rows below are read by {@code test_inspect} and are given the
     * reference's own text where this runtime's {@code tp_doc} has none.
     */
    private static final java.util.Map<String, String> TYPE_TEXTS = java.util.Map.ofEntries(
            java.util.Map.entry("GenericAlias", "(origin, args, /)"),
            java.util.Map.entry("module", "(name, doc=None)"),
            java.util.Map.entry("mappingproxy", "(mapping)"),
            java.util.Map.entry("staticmethod", "(function, /)"),
            java.util.Map.entry("classmethod", "(function, /)"),
            java.util.Map.entry("property", "(fget=None, fset=None, fdel=None, doc=None)"),
            java.util.Map.entry("SimpleNamespace", "(mapping_or_iterable=(), /, **kwargs)"),
            java.util.Map.entry("StringIO", "(initial_value='', newline='\\n')"),
            java.util.Map.entry("BytesIO", "(initial_bytes=b'')"),
            java.util.Map.entry("TextIOWrapper",
                    "(buffer, encoding=None, errors=None, newline=None,\n"
                            + "              line_buffering=False, write_through=False)"),
            java.util.Map.entry("BufferedReader", "(raw, buffer_size=DEFAULT_BUFFER_SIZE)"),
            java.util.Map.entry("BufferedWriter", "(raw, buffer_size=DEFAULT_BUFFER_SIZE)"),
            java.util.Map.entry("BufferedRandom", "(raw, buffer_size=DEFAULT_BUFFER_SIZE)"),
            java.util.Map.entry("BufferedRWPair",
                    "(reader, writer, buffer_size=DEFAULT_BUFFER_SIZE, /)"),
            java.util.Map.entry("IncrementalNewlineDecoder",
                    "(decoder, translate, errors='strict')"),
            java.util.Map.entry("FileIO", "(file, mode='r', closefd=True, opener=None)"),
            // `itertools`' C types carry their constructor tables in `tp_doc`; the two the reference
            // left unconverted (`islice` and `repeat`) stay out of this map and answer None.
            java.util.Map.entry("accumulate", "(iterable, func=None, *, initial=None)"),
            java.util.Map.entry("batched", "(iterable, n, *, strict=False)"),
            java.util.Map.entry("chain", "(*iterables)"),
            java.util.Map.entry("combinations", "(iterable, r)"),
            java.util.Map.entry("combinations_with_replacement", "(iterable, r)"),
            java.util.Map.entry("compress", "(data, selectors)"),
            java.util.Map.entry("count", "(start=0, step=1)"),
            java.util.Map.entry("cycle", "(iterable, /)"),
            java.util.Map.entry("dropwhile", "(predicate, iterable, /)"),
            java.util.Map.entry("filterfalse", "(function, iterable, /)"),
            java.util.Map.entry("groupby", "(iterable, key=None)"),
            java.util.Map.entry("pairwise", "(iterable, /)"),
            java.util.Map.entry("permutations", "(iterable, r=None)"),
            java.util.Map.entry("product", "(*iterables, repeat=1)"),
            java.util.Map.entry("starmap", "(function, iterable, /)"),
            java.util.Map.entry("takewhile", "(predicate, iterable, /)"),
            java.util.Map.entry("zip_longest", "(*iterables, fillvalue=None)"));

    private static final java.util.Map<String, String> OPAQUE_TYPES = java.util.Map.of(
            "deque", "([iterable[, maxlen]])",
            "cell", "([contents])",
            "CellType", "([contents])");

    /**
     * {@link #signatureOf} for a type object.
     *
     * <p>A heap class is left alone — CPython answers {@code None} for a class whose docstring is prose
     * — and so is every exception class, which the reference never converted. A static type keeps the
     * table cut from its {@code tp_doc}; only the rows the reference converted but this runtime never
     * wrote down get the reference's text.
     */
    static PyObject signatureOfType(String name, String internal, boolean heap, boolean exception) {
        if (heap || exception) {
            return signatureOf(name, internal);
        }
        // A static type's `tp_name` may carry its module (`_io.TextIOWrapper`); the table inside `tp_doc`
        // and the names above are written the way Python says them.
        int dot = name.lastIndexOf('.');
        String tail = dot < 0 ? name : name.substring(dot + 1);
        String opaque = OPAQUE_TYPES.get(tail);
        if (opaque != null) {
            return PyStr.of(opaque);
        }
        PyObject answer = signatureOf(name, internal);
        if (answer instanceof PyNone && !tail.equals(name)) {
            answer = signatureOf(tail, internal);
        }
        if (answer instanceof PyNone) {
            String known = TYPE_TEXTS.get(tail);
            if (known != null) {
                return PyStr.of(known);
            }
        }
        return answer;
    }

    /** The rule {@code skip_signature} looks for: a bracket, then a {@code --}, then a blank line. */
    private static final String SIGNATURE_END = ")\n--\n\n";

    /** {@code methodobject.h}: the three flags {@link #signatureFromFlags} can answer a table for. */
    static final int METH_NOARGS = 0x0004;

    static final int METH_O = 0x0008;
    static final int METH_CLASS = 0x0010;
    static final int METH_STATIC = 0x0020;

    /**
     * {@code METH_METHOD}: the row asks for the class the read ran on as its second argument.
     *
     * <p>No body here reads that class — the C bodies that do look it up themselves — but the flag is
     * still observable, because {@code method_get} refuses a read that names anything but a type in
     * that place. {@code _io}'s eleven rows are the ones filed with it.
     */
    static final int METH_METHOD = 0x0200;

    /** A row filed twice over two names, which is not part of the calling convention read here. */
    private static final int METH_COEXIST = 0x0040;

    /**
     * {@code signature_from_flags} (Objects/typeobject.c:888): the table CPython cuts out of a row's flags
     * when its text carries none, or {@code null} for every other calling convention.
     *
     * <p>Four of the six cases name a receiver, and they are the four this runtime reaches: a row that takes
     * no argument says whether the thing it was handed is the value or the type, and a row that takes one
     * says the same, so {@code ($self, /)} and {@code ($type, /)} sit under {@code METH_NOARGS} and {@code
     * ($self, object, /)} and {@code ($type, object, /)} under {@code METH_O}. The static pair is what a
     * {@code staticmethod} registered like those reads; no row here is, because every static clinic files
     * comes with a text of its own, which the read above answers from first.
     */
    private static String signatureFromFlags(int flags) {
        return switch (flags & ~METH_COEXIST) {
            case METH_NOARGS -> "($self, /)";
            case METH_NOARGS | METH_CLASS -> "($type, /)";
            case METH_NOARGS | METH_STATIC -> "()";
            case METH_O -> "($self, object, /)";
            case METH_O | METH_CLASS -> "($type, object, /)";
            case METH_O | METH_STATIC -> "(object, /)";
            default -> null;
        };
    }

    /**
     * Where a text's table ends, or -1 where it has none: {@code find_signature} and {@code
     * skip_signature} run in CPython's order, and the answer is the index of the bracket that closes it.
     */
    private static int table(String name, String internal) {
        int start = signatureStart(name, internal);
        if (start < 0) {
            return -1;
        }
        int rule = internal.indexOf(SIGNATURE_END, start);
        if (rule < 0) {
            return -1;
        }
        int blank = blankLine(internal, start);
        return blank >= 0 && blank < rule ? -1 : rule;
    }

    /**
     * {@code find_signature}: where the table begins, counted from the name, or -1 for a text that is not
     * one.
     *
     * <p>Only the last component of a dotted name counts — a doc written for {@code bytes.upper} is looked
     * for as {@code upper} — and the name must be followed straight by the opening bracket. The name itself
     * is optional: the C function tests the bracket at the very front before it tests the name, which is how
     * {@code code}'s text is read as a table although nothing above it says {@code code}. A text with neither
     * is prose, and both halves of the pair read it whole.
     */
    private static int signatureStart(String name, String internal) {
        if (internal == null) {
            return -1;
        }
        if (!internal.isEmpty() && internal.charAt(0) == '(') {
            return 0;
        }
        int dot = name.lastIndexOf('.');
        String last = dot < 0 ? name : name.substring(dot + 1);
        return internal.startsWith(last) && internal.length() > last.length()
                        && internal.charAt(last.length()) == '('
                ? last.length()
                : -1;
    }

    /**
     * The first blank line at or after {@code start}, which is where {@code skip_signature} gives up: a
     * table that has not reached its rule by then was never a table.
     */
    private static int blankLine(String internal, int start) {
        for (int at = start; at + 1 < internal.length(); at++) {
            if (internal.charAt(at) == '\n' && internal.charAt(at + 1) == '\n') {
                return at;
            }
        }
        return -1;
    }

    @Override
    public String repr() {
        if (receiver != null) {
            return "<built-in method " + name + " of " + receiver.getType().name() + " object>";
        }
        if (declaring != null) {
            return "<method '" + name + "' of '" + declaring.name() + "' objects>";
        }
        // CPython prints the type object a static method was read from, which it keeps behind
        // `__self__` even though that reads None; the address is the rest of its sentence.
        return declaredBy == null
                ? "<built-in function " + name + ">"
                : "<built-in method " + name + " of type object>";
    }
}
