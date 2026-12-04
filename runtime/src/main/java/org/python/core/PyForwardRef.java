package org.python.core;

import java.util.Map;

/**
 * {@code annotationlib.ForwardRef}: a name whose value was not known when the annotation was read.
 *
 * <p>It is what the {@code FORWARDREF} format hands back in place of a name it could not resolve, and it
 * carries the name as text so that {@code evaluate} can try again later. The object itself is what the
 * reference exposes: the argument, the module and owner it was made with, the two flags, and an
 * {@code evaluate} that answers for one of the formats.
 *
 * <p>Evaluation is the slice of {@code eval} that {@link AnnotationEval} reads. A name this runtime cannot
 * resolve is a {@code NameError} under {@code VALUE} and this same object under {@code FORWARDREF}, which is
 * the difference the two formats exist to make.
 */
final class PyForwardRef extends PyObject {

    private static final String[] PARAMETERS = {"arg", "module", "owner", "is_argument", "is_class"};

    private static final String[] EVALUATE_NAMES = {"globals", "locals", "type_params", "owner", "format"};

    /** The reference's {@code __slots__}, in the order it declares them. */
    private static final PyObject SLOTS = PyTuple.of(new PyObject[] {
        PyStr.interned("__forward_is_argument__"),
        PyStr.interned("__forward_is_class__"),
        PyStr.interned("__forward_module__"),
        PyStr.interned("__weakref__"),
        PyStr.interned("__arg__"),
        PyStr.interned("__globals__"),
        PyStr.interned("__extra_names__"),
        PyStr.interned("__code__"),
        PyStr.interned("__ast_node__"),
        PyStr.interned("__cell__"),
        PyStr.interned("__owner__"),
        PyStr.interned("__stringifier_dict__"),
        PyStr.interned("__resolved_str_cache__")
    });

    private final PyStr argument;

    private final PyObject module;

    private final PyObject owner;

    private final boolean isArgument;

    private final boolean isClass;

    /**
     * Whether this reference stands in for a name the {@code FORWARDREF} format could not resolve.
     *
     * <p>Such a reference is what a missing global becomes while an annotate function runs in that
     * format, and reading a name or an item off it has to keep building the expression's text rather
     * than failing: {@code ssl.SSLContext | None} is one reference spelled that way by the time the
     * annotation is asked for. A reference a program built itself answers those reads the ordinary way.
     */
    private final boolean unresolved;

    /** The argument compiled as an expression, which {@code __forward_code__} answers once asked. */
    private PyCode code;

    /** {@code __resolved_str__}'s cache, filled the first time a {@code STRING} evaluation asks. */
    private PyObject resolvedString;

    /**
     * {@code __cell__}: the closure cell a name stood for when the annotation was read, or a dictionary
     * of {@code name -> cell} when the expression named several. An evaluation reads a non-empty cell
     * before it looks anywhere else, which is what lets a reference to a local resolve after the
     * enclosing function has bound it.
     */
    private final PyObject cell;

    /**
     * {@code __extra_names__}: the names an evaluation invented for values it could not spell — a
     * resolved class in {@code x[str]} becomes {@code __annotationlib_name_1__} — mapped back to those
     * values, or null. {@code __resolved_str__} reads them back as {@code type_repr} and an evaluation
     * binds them as locals.
     */
    private final PyObject extraNames;

    private PyForwardRef(
            PyStr argument,
            PyObject module,
            PyObject owner,
            boolean isArgument,
            boolean isClass,
            boolean unresolved,
            PyObject cell,
            PyObject extraNames) {
        super(PyType.FORWARD_REF);
        this.argument = argument;
        this.module = module;
        this.owner = owner;
        this.isArgument = isArgument;
        this.isClass = isClass;
        this.unresolved = unresolved;
        this.cell = cell == null ? PyNone.INSTANCE : cell;
        this.extraNames = extraNames == null ? PyNone.INSTANCE : extraNames;
    }

    /** The reference a missing name becomes under {@code FORWARDREF}, carrying the owner it belongs to. */
    static PyForwardRef unresolved(String name, PyObject owner) {
        return unresolved(name, owner, null, null);
    }

    /** The same reference carrying the cells and invented names its evaluation may read. */
    static PyForwardRef unresolved(
            String name, PyObject owner, PyObject cell, PyObject extraNames) {
        return new PyForwardRef(
                PyStr.of(name), PyNone.INSTANCE,
                owner == null ? PyNone.INSTANCE : owner, false, owner instanceof PyType, true,
                cell, extraNames);
    }

    /** Whether {@code __forward_code__} has been compiled, which makes the reference unpicklable. */
    boolean hasCode() {
        return code != null;
    }

    /** {@code __arg__}: the text a reconstruction starts from. */
    PyStr forwardsArgument() {
        return argument;
    }

    /** The text this reference stands for, which is what {@code __resolved_str__} answers. */
    String resolvedText() {
        return argument.getValue();
    }

    /**
     * {@code __resolved_str__}: the text with any invented name replaced by the value's
     * {@code type_repr}, cached after the first {@code STRING} evaluation.
     */
    private PyObject resolvedString() {
        if (resolvedString == null) {
            String text = argument.getValue();
            if (extraNames instanceof PyDict names) {
                for (java.util.Map.Entry<PyObject, PyObject> entry : names.getItems().entrySet()) {
                    if (entry.getKey() instanceof PyStr invented) {
                        text = text.replace(
                                invented.getValue(), AnnotationLib.typeRepr(entry.getValue()));
                    }
                }
            }
            resolvedString = PyStr.of(text);
        }
        return resolvedString;
    }

    /** Whether this reference stands in for a name the {@code FORWARDREF} evaluation could not find. */
    boolean isUnresolved() {
        return unresolved;
    }

    /**
     * Formatting an unresolved reference is refused: its text is what the expression looked like, not
     * what it means, so an f-string annotation is reported instead of silently spelled.
     */
    @Override
    PyObject formatSpec(PyObject spec) {
        if (!unresolved) {
            return Slots.DECLINED;
        }
        throw Slots.typeError("Cannot stringify annotation containing string formatting");
    }

    /** {@code ForwardRef(arg, *, module=None, owner=None, is_argument=True, is_class=False)}. */
    static PyObject called(PyObject[] args, String[] keywordNames) {
        PyObject[] values =
                Arguments.unpackKeywords("ForwardRef", args, keywordNames, PARAMETERS, 1, 1);
        if (!(values[0] instanceof PyStr text)) {
            throw Slots.typeError(
                    "Forward reference must be a string -- got %s", values[0].repr());
        }
        boolean isArgument = values[3] == null || Slots.truth(values[3]);
        boolean isClass = values[4] != null && Slots.truth(values[4]);
        return new PyForwardRef(
                text,
                values[1] == null ? PyNone.INSTANCE : values[1],
                values[2] == null ? PyNone.INSTANCE : values[2],
                isArgument,
                isClass,
                false,
                null,
                null);
    }

    /**
     * The same reference with its text replaced, keeping the owner, the cells and invented names.
     *
     * <p>An expression that grows out of a name no longer stands for that name's single cell: it may
     * read every name of the annotation scope, so it carries the call's {@code name -> cell} map
     * instead. The map is built fresh for each call, which is why two references to the same
     * expression are equal without sharing one dictionary.
     */
    private PyForwardRef grown(String text) {
        PyObject grownCell = AnnotationLib.inFakeGlobals() ? AnnotationLib.fakeGlobalsCells() : cell;
        return new PyForwardRef(
                PyStr.of(text), PyNone.INSTANCE, owner, false, isClass, true, grownCell, extraNames);
    }

    @Override
    public PyObject getAttr(String attribute) {
        return switch (attribute) {
            case "__forward_arg__", "__arg__" -> argument;
            case "__resolved_str__" -> resolvedString();
            case "__resolved_str_cache__" ->
                    resolvedString == null ? PyNone.INSTANCE : resolvedString;
            case "__module__" -> PyStr.of("annotationlib");
            case "__forward_module__" -> module;
            case "__forward_is_argument__" -> PyBool.of(isArgument);
            case "__forward_is_class__" -> PyBool.of(isClass);
            case "__owner__" -> owner;
            case "__cell__" -> cell;
            case "__extra_names__" -> extraNames;
            case "__globals__", "__weakref__", "__ast_node__",
                    "__stringifier_dict__" -> PyNone.INSTANCE;
            case "__code__" -> code == null ? PyNone.INSTANCE : (PyObject) code;
            case "__forward_code__" -> forwardCode();
            case "__slots__" -> SLOTS;
            case "evaluate" -> new PyNativeFunction("evaluate", PyForwardRef::evaluate).withReceiver(this);
            case "__or__" -> new PyNativeFunction("__or__", this::orRow);
            case "__ror__" -> new PyNativeFunction("__ror__", this::rorRow);
            case "__format__" -> unresolved
                    ? new PyNativeFunction("__format__", PyForwardRef::format).withReceiver(this)
                    : Slots.DECLINED;
            // Only the stringifier grows an expression: an annotation's source keeps `a.b` as one
            // reference while it is being rediscovered. A `ForwardRef` handed back to Python is a
            // plain object; `ref.__origin__` is an AttributeError there, not a longer reference.
            default -> unresolved && AnnotationLib.inFakeGlobals()
                    ? grown(argument.getValue() + "." + attribute)
                    : Slots.DECLINED;
        };
    }

    /**
     * {@code format(ref, spec)}: an unresolved reference cannot be formatted, which is the refusal
     * the reference's {@code __format__} gives so an f-string annotation is reported rather than
     * turned into text.
     */
    private static PyObject format(PyObject[] args, String[] kwNames) {
        Arguments.exactlyOne("__format__", java.util.Arrays.copyOfRange(args, 1, args.length),
                kwNames);
        throw Slots.typeError("Cannot stringify annotation containing string formatting");
    }

    /** {@code ref[key]} where the reference stands for a missing name: the text grows a subscript. */
    @Override
    public PyObject getItem(PyObject key) {
        if (!unresolved) {
            return super.getItem(key);
        }
        if (key instanceof PyStr name && argument.getValue().equals("__classdict__")) {
            // A class body's annotations read names through `__classdict__`. When that dictionary is
            // a reference, the name it would look up is the text: `__classdict__['int']` is `int`.
            // The dictionary's own cell is not carried — it holds the class namespace, not a value
            // the name stands for.
            return new PyForwardRef(
                    PyStr.of(name.getValue()), PyNone.INSTANCE, owner, false, isClass, true,
                    null, extraNames);
        }
        return grown(argument.getValue() + "[" + subscriptText(key) + "]");
    }

    /** The text a subscript's key spells: a tuple spreads, a string keeps its quotes. */
    private static String subscriptText(PyObject key) {
        if (key instanceof PyTuple tuple) {
            StringBuilder text = new StringBuilder();
            for (int i = 0; i < tuple.size(); i++) {
                if (i > 0) {
                    text.append(", ");
                }
                PyObject element = tuple.at(i);
                String part = subscriptText(element);
                // A tuple nested inside the index keeps the parentheses that make it one element.
                text.append(element instanceof PyTuple ? "(" + part + ")" : part);
            }
            // A one-item tuple index is written with the trailing comma that makes it a tuple:
            // `tuple[*Ts]` reads back as `tuple[*Ts,]`.
            if (tuple.size() == 1) {
                text.append(',');
            }
            return text.toString();
        }
        if (key instanceof PyStr) {
            return key.repr();
        }
        if (key instanceof PySlice slice) {
            // `a[b:c:d]` writes each part, and a part the source left out stays empty.
            StringBuilder text = new StringBuilder();
            text.append(slice.start() == PyNone.INSTANCE ? "" : AnnotationLib.written(slice.start()));
            text.append(':');
            text.append(slice.stop() == PyNone.INSTANCE ? "" : AnnotationLib.written(slice.stop()));
            if (slice.step() != PyNone.INSTANCE) {
                text.append(':').append(AnnotationLib.written(slice.step()));
            }
            return text.toString();
        }
        if (key instanceof PyForwardRef reference && reference.unresolved) {
            return reference.argument.getValue();
        }
        return AnnotationLib.written(key);
    }

    /** {@code ForwardRef.__or__}: a union for a plain reference, a wider reference while unresolved. */
    private PyObject orRow(PyObject[] args, String[] kwNames) {
        Arguments.exactlyOne("__or__", args, kwNames);
        return unionWith(args[0]);
    }

    /** {@code ForwardRef.__ror__}: the same union with the reference written second. */
    private PyObject rorRow(PyObject[] args, String[] kwNames) {
        Arguments.exactlyOne("__ror__", args, kwNames);
        return reverseUnionWith(args[0]);
    }

    @Override
    public PyObject binaryOp(BinaryOp op, PyObject other) {
        if (unresolved) {
            return grown(argument.getValue() + " " + op.symbol() + " " + operandText(other));
        }
        return op == BinaryOp.OR ? unionWith(other) : super.binaryOp(op, other);
    }

    @Override
    public PyObject reflectedOp(BinaryOp op, PyObject other) {
        if (unresolved) {
            return grown(operandText(other) + " " + op.symbol() + " " + argument.getValue());
        }
        return op == BinaryOp.OR ? reverseUnionWith(other) : super.reflectedOp(op, other);
    }

    /** {@code -ref}, {@code ~ref}, {@code +ref}: the expression keeps growing while unresolved. */
    @Override
    public PyObject unaryOp(UnaryOp op) {
        if (!unresolved || op == UnaryOp.ABSOLUTE) {
            return super.unaryOp(op);
        }
        return grown(op.symbol() + argument.getValue());
    }

    /** {@code ref(...)}: a call in an annotation is part of the text, not something to perform. */
    @Override
    public PyObject call(PyObject[] args, PyTuple kwNames) {
        if (!unresolved) {
            return super.call(args, kwNames);
        }
        StringBuilder text = new StringBuilder(argument.getValue()).append('(');
        int positional = args.length - (kwNames == null ? 0 : kwNames.size());
        boolean first = true;
        for (int i = 0; i < positional; i++) {
            text.append(operandText(args[i]));
            first = false;
            if (i + 1 < positional) {
                text.append(", ");
            }
        }
        if (kwNames != null) {
            for (int i = 0; i < kwNames.size(); i++) {
                if (!first) {
                    text.append(", ");
                }
                text.append(((PyStr) kwNames.at(i)).getValue())
                        .append('=')
                        .append(operandText(args[positional + i]));
                first = false;
            }
        }
        return grown(text.append(')').toString());
    }

    /** {@code *ref} in a subscript unpacks one starred reference, which is another piece of text. */
    @Override
    public PyObject iterator() {
        if (!unresolved) {
            return super.iterator();
        }
        return PyTuple.of(new PyObject[] {grown("*" + argument.getValue())}).iterator();
    }

    @Override
    public PyObject richCompare(CompareOp comparison, PyObject other) {
        if (unresolved) {
            return grown(
                    argument.getValue() + " " + comparison.symbol() + " " + operandText(other));
        }
        if (!(other instanceof PyForwardRef reference)) {
            return PyNotImplemented.INSTANCE;
        }
        return switch (comparison) {
            case EQ -> PyBool.of(sameAs(reference));
            case NE -> PyBool.of(!sameAs(reference));
            default -> PyNotImplemented.INSTANCE;
        };
    }

    /**
     * {@code self | other}. A reference that stands for a missing name grows its text instead, which is
     * what the reference's stringifier does: the whole expression containing the name becomes one
     * reference, so {@code unknown | str} is {@code ForwardRef('unknown | str')}.
     */
    private PyObject unionWith(PyObject other) {
        return unresolved
                ? grown(argument.getValue() + " | " + operandText(other))
                : PyUnionType.fromTuple(new PyObject[] {this, other});
    }

    private PyObject reverseUnionWith(PyObject other) {
        return unresolved
                ? grown(operandText(other) + " | " + argument.getValue())
                : PyUnionType.fromTuple(new PyObject[] {other, this});
    }

    /** How an operand of a growing expression is written, without the reference's own repr. */
    private static String operandText(PyObject value) {
        if (value instanceof PyForwardRef reference && reference.unresolved) {
            return reference.argument.getValue();
        }
        return AnnotationLib.written(value);
    }

    /**
     * {@code __forward_code__}: the argument compiled as an expression, cached in {@code __code__}.
     *
     * <p>{@code typing._make_forward_ref} reads this name on every reference it builds — the reference
     * makes the check that the text is an expression there rather than at evaluation — so a reference
     * whose text is not one has to complain here, with the reference's own sentence. A leading star is
     * wrapped the way {@code _rewrite_star_unpack} wraps it, which is what lets {@code *Ts} compile.
     */
    private PyObject forwardCode() {
        if (code != null) {
            return (PyObject) code;
        }
        String text = argument.getValue();
        String rewritten = text.stripLeading().startsWith("*") ? "(" + text + ",)[0]" : text;
        try {
            code = PyRuntime.compileExpression(rewritten, "<string>");
        } catch (PyRaise failure) {
            if (!failure.value().matches(ExceptionTypes.SYNTAX_ERROR)) {
                throw failure;
            }
            // CPython builds this refusal with `PyErr_SetString`, which leaves the exception's `msg`
            // field filled: the sentence is what `str(e)` answers, so the field has to be written too.
            String message = "Forward reference must be an expression -- got " + argument.repr();
            PyBaseException refusalValue =
                    new PyBaseException(ExceptionTypes.SYNTAX_ERROR, new PyObject[] {PyStr.of(message)});
            refusalValue.writeMemberField("msg", PyStr.of(message));
            throw PyRaise.of(refusalValue);
        }
        return (PyObject) code;
    }

    /**
     * {@code evaluate(*, globals=None, locals=None, type_params=None, owner=None, format=Format.VALUE)}.
     *
     * <p>{@code STRING} answers the argument itself. {@code VALUE} answers the value the name stands for and
     * complains when there is none; {@code FORWARDREF} answers this object instead, which is what makes the
     * two formats differ for an unresolved name. Every other format is a
     * {@code NotImplementedError} carrying the format, as the reference's lookup does.
     *
     * <p>The namespaces are the caller's, then the module this reference names, then the owner's — the same
     * order the reference tries. A {@code type_params} argument is accepted and dropped, because annotation
     * scopes are not carried by {@link AnnotationEval}.
     */
    private static PyObject evaluate(PyObject[] args, String[] keywordNames) {
        PyForwardRef self = (PyForwardRef) args[0];
        PyObject[] values = Arguments.unpackKeywords(
                "evaluate",
                java.util.Arrays.copyOfRange(args, 1, args.length),
                keywordNames,
                EVALUATE_NAMES,
                0,
                0);
        PyObject format = values[4] == null ? PyFormat.VALUE : values[4];
        if (isFormat(format, PyFormat.STRING)) {
            return self.resolvedString();
        }
        if (!isFormat(format, PyFormat.VALUE) && !isFormat(format, PyFormat.FORWARDREF)) {
            throw PyRaise.raise(ExceptionTypes.NOT_IMPLEMENTED_ERROR, format);
        }
        // A single cell answers before anything else: a name the enclosing function has since bound
        // reads that value rather than searching the namespaces.
        if (self.cell instanceof PyCell box && !box.empty()) {
            return box.value();
        }
        PyObject globals = values[0] == PyNone.INSTANCE ? null : values[0];
        PyObject locals = values[1] == PyNone.INSTANCE ? null : values[1];
        PyObject typeParams = values[2] == PyNone.INSTANCE ? null : values[2];
        PyObject owner = values[3] == null ? self.owner : values[3];
        if (globals == null && self.module instanceof PyStr moduleName) {
            PyObject home = PyRuntime.existingModule(moduleName.getValue());
            if (home instanceof PyModule found) {
                globals = found.dictionary();
            }
        }
        if (globals == null || locals == null) {
            PyObject[] namespaces = AnnotationLib.namespacesOf(owner);
            if (globals == null) {
                globals = namespaces[0];
            }
            if (locals == null) {
                locals = namespaces[1];
            }
        }
        // The reference falls back to empty namespaces when neither the caller, the module nor the owner
        // supplies one; an eval still reaches the builtins from there.
        if (globals == null) {
            globals = PyDict.empty();
        }
        if (locals == null) {
            locals = PyDict.empty();
        }
        if (typeParams == null && owner != null && owner != PyNone.INSTANCE) {
            PyObject declared = Slots.findAttr(owner, "__type_params__");
            if (declared != null && declared != Slots.DECLINED && declared != PyNone.INSTANCE) {
                typeParams = declared;
            }
        }
        boolean injectParams = typeParams instanceof PyTuple params && params.size() > 0;
        boolean injectCells = self.cell instanceof PyDict;
        boolean injectExtra = self.extraNames instanceof PyDict names && names.size() > 0;
        if (injectParams || injectCells || injectExtra) {
            // The parameters and the cells become locals, which emulates the annotation scope `eval`
            // cannot see. A caller's dictionary is copied first so its contents are not changed.
            locals = copyMapping(locals);
        }
        if (injectParams && locals instanceof PyDict dict) {
            PyTuple params = (PyTuple) typeParams;
            for (int i = 0; i < params.size(); i++) {
                PyObject parameter = params.at(i);
                PyObject name = Slots.findAttr(parameter, "__name__");
                if (name instanceof PyStr && dict.get(name) == null) {
                    dict.put(name, parameter);
                }
            }
        }
        if (injectCells && locals instanceof PyDict dict) {
            for (Map.Entry<PyObject, PyObject> entry : ((PyDict) self.cell).getItems().entrySet()) {
                if (entry.getValue() instanceof PyCell box
                        && !box.empty()
                        && dict.get(entry.getKey()) == null) {
                    dict.put(entry.getKey(), box.value());
                }
            }
        }
        if (injectExtra && locals instanceof PyDict dict) {
            // An invented name stands for a value the evaluation could not spell, and it wins over
            // anything else the namespace carries — the text was written with it.
            for (Map.Entry<PyObject, PyObject> entry : ((PyDict) self.extraNames).getItems().entrySet()) {
                dict.put(entry.getKey(), entry.getValue());
            }
        }
        boolean forwardRefs = isFormat(format, PyFormat.FORWARDREF);
        PyCode compiled = (PyCode) self.forwardCode();
        try {
            return PyRuntime.runIn(compiled, globals, locals);
        } catch (PyRaise refusal) {
            if (!forwardRefs) {
                throw refusal;
            }
            if (isIdentifier(self.argument.getValue())) {
                // A bare name the namespaces do not carry is this very reference, not a new one:
                // equality by identity is what a caller that keeps the reference depends on.
                return self;
            }
        }
        // The first evaluation can fail on a name it cannot find, or on an operation over such a name.
        // The reference retries with a namespace whose missing names build references; if even that
        // fails, the reference itself is the answer.
        Boolean previousResolving = AnnotationLib.resolvingForwardReferences.get();
        PyObject previousOwner = AnnotationLib.forwardReferenceOwner.get();
        AnnotationLib.resolvingForwardReferences.set(Boolean.TRUE);
        AnnotationLib.forwardReferenceOwner.set(owner);
        try {
            return PyRuntime.runIn(compiled, globals, locals);
        } catch (PyRaise refusal) {
            return self;
        } finally {
            if (previousResolving == null) {
                AnnotationLib.resolvingForwardReferences.remove();
            } else {
                AnnotationLib.resolvingForwardReferences.set(previousResolving);
            }
            if (previousOwner == null) {
                AnnotationLib.forwardReferenceOwner.remove();
            } else {
                AnnotationLib.forwardReferenceOwner.set(previousOwner);
            }
        }
    }

    /** A dictionary copy, so that injecting type parameters does not change a caller's mapping. */
    private static PyObject copyMapping(PyObject mapping) {
        if (mapping instanceof PyDict dict) {
            PyDict copy = PyDict.empty();
            for (java.util.Map.Entry<PyObject, PyObject> entry : dict.getItems().entrySet()) {
                copy.put(entry.getKey(), entry.getValue());
            }
            return copy;
        }
        if (mapping instanceof PyMappingProxy window) {
            return window.copied();
        }
        return mapping;
    }

    /**
     * {@code ref.evaluate(format=Format.FORWARDREF)} for the core's own calls, which is how a
     * reference produced by a text-only evaluation turns back into a value where one exists.
     */
    PyObject evaluateForwardRef() {
        return evaluate(new PyObject[] {this, PyFormat.FORWARDREF}, new String[] {"format"});
    }

    private static boolean isFormat(PyObject value, PyFormat member) {
        return Slots.compareTrue(CompareOp.EQ, value, member);
    }

    /** Whether the reference's whole text is one identifier, which CPython evaluates without a stringifier. */
    private static boolean isIdentifier(String text) {
        if (text.isEmpty()) {
            return false;
        }
        if (!(Character.isLetter(text.charAt(0)) || text.charAt(0) == '_')) {
            return false;
        }
        for (int i = 1; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (!(Character.isLetterOrDigit(ch) || ch == '_')) {
                return false;
            }
        }
        return true;
    }

    /**
     * {@code ForwardRef._evaluate(globalns, localns, type_params=sentinel, *, recursive_guard)}: the
     * private API kept for compatibility, which complains when {@code type_params} was not passed.
     */
    PyObject legacyEvaluate(PyObject[] args, String[] kwNames) {
        int positional = Arguments.positional(args, kwNames);
        boolean typeParamsGiven = positional >= 3;
        if (!typeParamsGiven && kwNames != null) {
            for (String keyword : kwNames) {
                typeParamsGiven |= "type_params".equals(keyword);
            }
        }
        if (!typeParamsGiven) {
            WarningsModule.deprecate(
                    "Failing to pass a value to the 'type_params' parameter of "
                            + "'typing.ForwardRef._evaluate' is deprecated and will be removed in "
                            + "the future. Pass a value for type_params to suppress this warning.");
        }
        return evaluate(new PyObject[] {this, args[0], args[1]},
                new String[] {"globals", "locals"});
    }

    /** The reference compares the argument, module, globals identity, the flag, cell, owner and extras. */
    private boolean sameAs(PyForwardRef other) {
        return argument.getValue().equals(other.argument.getValue())
                && Slots.compareTrue(CompareOp.EQ, module, other.module)
                && isClass == other.isClass
                && sameCells(cell, other.cell)
                && Slots.compareTrue(CompareOp.EQ, owner, other.owner)
                && sameNames(extraNames, other.extraNames);
    }

    /** Whether two references carry the same {@code name -> value} table, as the reference compares it. */
    private static boolean sameNames(PyObject mine, PyObject theirs) {
        if (mine instanceof PyDict left && theirs instanceof PyDict right) {
            if (left.size() != right.size()) {
                return false;
            }
            for (Map.Entry<PyObject, PyObject> entry : left.getItems().entrySet()) {
                PyObject value = right.get(entry.getKey());
                if (value == null
                        || !Slots.compareTrue(CompareOp.EQ, entry.getValue(), value)) {
                    return false;
                }
            }
            return true;
        }
        return mine == theirs;
    }

    /** Whether two references carry the same cell, or the same {@code name -> cell} dictionary. */
    private static boolean sameCells(PyObject mine, PyObject theirs) {
        if (mine instanceof PyDict left && theirs instanceof PyDict right) {
            if (left.size() != right.size()) {
                return false;
            }
            for (Map.Entry<PyObject, PyObject> entry : left.getItems().entrySet()) {
                if (right.get(entry.getKey()) != entry.getValue()) {
                    return false;
                }
            }
            return true;
        }
        return mine == theirs;
    }

    /** The tuple hash the reference's {@code __hash__} takes over the same pieces. */
    @Override
    public long hash() {
        PyObject cellHash = cell;
        if (cell instanceof PyDict cells) {
            PyTuple[] pairs = new PyTuple[cells.size()];
            int i = 0;
            for (Map.Entry<PyObject, PyObject> entry : cells.getItems().entrySet()) {
                pairs[i++] = PyTuple.of(new PyObject[] {
                    entry.getKey(), PyInt.of(System.identityHashCode(entry.getValue()))
                });
            }
            java.util.Arrays.sort(
                    pairs, (a, b) -> Slots.str(a.at(0)).compareTo(Slots.str(b.at(0))));
            cellHash = PyTuple.of(pairs);
        } else {
            // A single cell is identified the way a dictionary one is: cells are unhashable, so the
            // reference hashes its identity instead.
            cellHash = PyInt.of(System.identityHashCode(cell));
        }
        PyObject namesHash = extraNames;
        if (extraNames instanceof PyDict names) {
            PyTuple[] pairs = new PyTuple[names.size()];
            int i = 0;
            for (Map.Entry<PyObject, PyObject> entry : names.getItems().entrySet()) {
                pairs[i++] = PyTuple.of(new PyObject[] {
                    entry.getKey(), PyInt.of(entry.getValue().hash())
                });
            }
            java.util.Arrays.sort(
                    pairs, (a, b) -> Slots.str(a.at(0)).compareTo(Slots.str(b.at(0))));
            namesHash = PyTuple.of(pairs);
        }
        return PyTuple.of(new PyObject[] {
            argument, module, PyInt.of(0), PyBool.of(isClass), cellHash, owner, namesHash
        }).hash();
    }

    @Override
    public String repr() {
        // `__resolved_str__!r`: founded names read back as what they stand for, not as the invented
        // names the expression's text carries.
        StringBuilder text = new StringBuilder("ForwardRef(").append(((PyStr) resolvedString()).repr());
        if (module != PyNone.INSTANCE) {
            text.append(", module=").append(module.repr());
        }
        if (isClass) {
            text.append(", is_class=True");
        }
        if (owner != PyNone.INSTANCE) {
            text.append(", owner=").append(owner.repr());
        }
        return text.append(')').toString();
    }

    @Override
    public String str() {
        return repr();
    }
}
