package org.python.core;

import java.util.Map;

/**
 * {@code annotationlib}: the module PEP 649 grew for reading annotations that are no longer evaluated
 * at definition time.
 *
 * <p>The surface here is the part that can be answered without re-running anyone's code. {@link PyFormat}
 * carries the four formats, {@link #getAnnotations} reads a value's annotations through the ones it can
 * serve, and {@link #callAnnotateFunction} wraps an annotate function so that a caller sees the format it
 * asked for. The stringiner machinery is carried as far as the value conversion: when an annotate function
 * refuses {@code STRING}, the {@code VALUE} dictionary is stringified, which is the answer CPython's own
 * fallback gives.
 *
 * <p>What is not carried is named rather than faked. {@code VALUE_WITH_FAKE_GLOBALS} is refused at the
 * door, so the string fallback answers the {@code VALUE} dictionary stringified rather than re-running the
 * annotate function against rewritten globals. {@code FORWARDREF} resolves defined names to their values
 * and turns every name it cannot find into a {@link PyForwardRef} that keeps growing its text through
 * attribute reads and subscripts; the reference's own version is written against a source-shaped
 * stringifier, so a reference it would spell with source parentheses keeps the text this runtime built.
 * {@code eval_str=True} evaluates each string annotation through {@link AnnotationEval}, which reads
 * names, attribute paths, subscripts, constants and parentheses — the shapes an annotation is normally
 * written with — and refuses every operator, including the {@code X | Y} union spelling. A caller that
 * needs one of those wider behaviours is told in this paragraph, not by a plausible wrong answer.
 */
final class AnnotationLib {

    /** The sentence CPython's module carries. */
    private static final String DOC = "Helpers for introspecting and wrapping annotations.";

    private static final String[] GET_NAMES = {"obj", "globals", "locals", "eval_str", "format"};

    private static final String[] CALL_NAMES = {"annotate", "format", "owner", "_is_evaluate"};

    private static final String[] EVALUATE_NAMES = {"evaluate", "format", "owner"};

    private static final String[] NAMESPACE_NAMES = {"namespace"};

    private static final String[] VALUE_NAMES = {"value"};

    private static final String[] ANNOTATIONS_NAMES = {"annotations"};

    /**
     * Hooks {@code copy} reads: the reference's Python class is copied through its slots, but this runtime
     * keeps a forward reference as an immutable Java value, so both hooks answer the value itself. That is
     * the same answer the reference's {@code __reduce_ex__} produces for a reference whose slots are equal.
     */
    private static final Members FORWARD_REF_MEMBERS = Members.of(PyType.FORWARD_REF)
            .add("__copy__", (self, args, kwNames) -> {
                Arguments.none("__copy__", args, kwNames);
                return self;
            })
            .add("__deepcopy__", (self, args, kwNames) -> {
                Arguments.exactlyOne("__deepcopy__", args, kwNames);
                return self;
            })
            .add("_evaluate", (self, args, kwNames) ->
                    ((PyForwardRef) self).legacyEvaluate(args, kwNames))
            .add("__reduce_ex__", (self, args, kwNames) -> {
                Arguments.exactlyOne("__reduce_ex__", args, kwNames);
                PyForwardRef reference = (PyForwardRef) self;
                if (reference.hasCode()) {
                    // The reference refuses to pickle a compiled expression: a code object has no
                    // portable form, which is the sentence CPython's own pickler ends up giving.
                    throw Slots.typeError(
                            "cannot pickle 'ForwardRef' object: it contains a code object");
                }
                PyDict state = PyDict.empty();
                state.put(PyStr.interned("__forward_arg__"), reference.forwardsArgument());
                return PyTuple.of(new PyObject[] {
                    PyType.FORWARD_REF,
                    PyTuple.of(new PyObject[] {reference.forwardsArgument()}),
                    state
                });
            });

    private AnnotationLib() {}

    /** Build the module the runtime files under {@code annotationlib}. */
    static PyModule newModule() {
        String origin = PyRuntime.stdlibRoot() + "/annotationlib.py";
        PySourceFileLoader loader = new PySourceFileLoader("annotationlib", origin);
        PyModuleSpec spec = PyModuleSpec.source("annotationlib", loader, origin, null);
        PyModule module = new PyModule("annotationlib");
        module.set("__doc__", PyStr.of(DOC));
        module.set("__package__", PyStr.of(""));
        module.set("__loader__", loader);
        module.set("__spec__", spec);
        // The module is built here rather than read from disk, but it reports the metadata a
        // `SourceFileLoader` would have given it, so `__spec__.origin` and `__cached__` agree with
        // `__file__` and with each other.
        module.set("__file__", Slots.getAttr(spec, "origin"));
        module.set("__cached__", Slots.getAttr(spec, "cached"));
        module.set("Format", PyType.FORMAT);
        module.set("ForwardRef", PyType.FORWARD_REF);
        module.set("get_annotations", new PyNativeFunction("get_annotations", AnnotationLib::getAnnotations));
        module.set("call_annotate_function",
                new PyNativeFunction("call_annotate_function", AnnotationLib::callAnnotateFunctionCalled));
        module.set("call_evaluate_function",
                new PyNativeFunction("call_evaluate_function", AnnotationLib::callEvaluateFunctionCalled));
        module.set("annotations_to_string",
                new PyNativeFunction("annotations_to_string", AnnotationLib::annotationsToStringCalled));
        module.set("type_repr", new PyNativeFunction("type_repr", AnnotationLib::typeReprCalled));
        module.set("get_annotate_from_class_namespace",
                new PyNativeFunction(
                        "get_annotate_from_class_namespace",
                        AnnotationLib::getAnnotateFromClassNamespace));
        module.set("__all__", PyList.of(new PyObject[] {
            PyStr.of("Format"),
            PyStr.of("ForwardRef"),
            PyStr.of("call_annotate_function"),
            PyStr.of("call_evaluate_function"),
            PyStr.of("get_annotate_from_class_namespace"),
            PyStr.of("get_annotations"),
            PyStr.of("annotations_to_string"),
            PyStr.of("type_repr")
        }));
        // A module's globals always carry `__builtins__`; the names the runtime wrote above are the
        // only ones this module's own code would have added.
        return PyRuntime.namespace(module);
    }

    // --- get_annotations -------------------------------------------------------------------

    private static PyObject getAnnotations(PyObject[] args, String[] kwNames) {
        requireArguments("get_annotations", args, kwNames, "obj");
        PyObject[] values = Arguments.unpackKeywords("get_annotations", args, kwNames, GET_NAMES, 1, 1);
        PyObject obj = values[0];
        PyObject evalStr = values[3];
        PyObject format = values[4] == null ? PyFormat.VALUE : values[4];
        boolean evaluate = evalStr != null && Slots.truth(evalStr);
        if (evaluate && !isFormat(format, PyFormat.VALUE)) {
            throw Slots.valueError("eval_str=True is only supported with format=Format.VALUE");
        }
        PyObject annotations;
        if (isFormat(format, PyFormat.VALUE)) {
            annotations = dunderAnnotations(obj);
            if (annotations == null) {
                annotations = callAnnotateIfAny(obj, format);
            }
        } else if (isFormat(format, PyFormat.VALUE_WITH_FAKE_GLOBALS)) {
            throw Slots.valueError("The VALUE_WITH_FAKE_GLOBALS format is for internal use only");
        } else if (isFormat(format, PyFormat.FORWARDREF)) {
            annotations = forwardReferenceAnnotations(obj);
        } else if (isFormat(format, PyFormat.STRING)) {
            annotations = stringAnnotations(obj, format);
        } else {
            throw Slots.valueError("Unsupported format %s", format.repr());
        }
        if (annotations == null) {
            if (obj instanceof PyType || Slots.isCallable(obj)) {
                return PyDict.empty();
            }
            throw Slots.typeError("%s does not have annotations", obj.repr());
        }
        if (((PyDict) annotations).size() == 0) {
            return PyDict.empty();
        }
        return evaluate
                ? evaluateStrings(obj, (PyDict) annotations, values[1], values[2])
                : copy((PyDict) annotations);
    }

    /**
     * {@code eval_str=True}: every string annotation evaluated, every other value kept as it is.
     *
     * <p>The caller's {@code globals} and {@code locals} win; a missing one is filled from the object, as
     * CPython's own {@code get_annotations} does before it walks the dictionary.
     */
    private static PyObject evaluateStrings(
            PyObject obj, PyDict annotations, PyObject globals, PyObject locals) {
        PyObject[] namespaces = namespacesOf(obj);
        if (globals == null || globals == PyNone.INSTANCE) {
            globals = namespaces[0];
        }
        if (locals == null || locals == PyNone.INSTANCE) {
            locals = namespaces[1];
        }
        // Type parameters are injected into the local namespace unless the namespace shadows them,
        // which emulates the annotation scope an `eval` cannot see. A class's own name wins, then a
        // parameter, then a module global.
        PyObject typeParams = Slots.findAttr(obj, "__type_params__");
        if (typeParams instanceof PyTuple params && params.size() > 0) {
            PyDict injected = PyDict.empty();
            for (int i = 0; i < params.size(); i++) {
                PyObject parameter = params.at(i);
                PyObject name = Slots.findAttr(parameter, "__name__");
                if (name instanceof PyStr) {
                    injected.put(name, parameter);
                }
            }
            if (locals instanceof PyDict shadowing) {
                for (Map.Entry<PyObject, PyObject> entry : shadowing.getItems().entrySet()) {
                    injected.put(entry.getKey(), entry.getValue());
                }
            }
            locals = injected;
        }
        if (globals == null) {
            globals = PyDict.empty();
        }
        if (locals == null) {
            locals = PyDict.empty();
        }
        PyDict evaluated = PyDict.empty();
        for (Map.Entry<PyObject, PyObject> entry : annotations.getItems().entrySet()) {
            PyObject value = entry.getValue();
            evaluated.put(entry.getKey(),
                    value instanceof PyStr text
                            ? AnnotationEval.evaluate(text.getValue(), globals, locals)
                            : value);
        }
        return evaluated;
    }

    /**
     * The namespaces an evaluation of strings against {@code owner} uses when the caller gave none.
     *
     * <p>A module's dictionary is its own; a class reads its module's globals and a copy of its namespace,
     * which is what lets an annotation written in a class body see the class's own names; a function reads
     * the globals it was compiled in. Following {@code __wrapped__} and unwrapping a
     * {@code functools.partial} is the reference's extra step and is not carried here.
     */
    static PyObject[] namespacesOf(PyObject owner) {
        PyObject globals = null;
        PyObject locals = null;
        if (owner instanceof PyModule module) {
            globals = module.dictionary();
        } else if (owner instanceof PyType) {
            PyObject moduleName = Slots.findAttr(owner, "__module__");
            if (moduleName instanceof PyStr name) {
                PyObject home = PyRuntime.existingModule(name.getValue());
                if (home instanceof PyModule found) {
                    globals = found.dictionary();
                }
            }
            PyObject namespace = Slots.findAttr(owner, "__dict__");
            if (namespace instanceof PyMappingProxy window) {
                locals = window.copied();
            }
            PyObject wrapped = unwrappedGlobals(owner);
            if (wrapped != null) {
                globals = wrapped;
            }
        } else if (Slots.isCallable(owner)) {
            globals = Slots.findAttr(owner, "__globals__");
            PyObject wrapped = unwrappedGlobals(owner);
            if (wrapped != null) {
                globals = wrapped;
            }
        }
        return new PyObject[] {globals, locals};
    }

    /**
     * The {@code __globals__} a wrapper leaves to the function it wraps.
     *
     * <p>{@code functools.update_wrapper} copies a signature but not a module, so a string annotation on
     * a wrapper is read in the namespace of the function it wraps. A {@code __wrapped__} chain and a
     * {@code functools.partial}'s {@code func} are followed, with an identity set that stops a cycle —
     * a function that wraps itself still answers its own globals.
     */
    private static PyObject unwrappedGlobals(PyObject owner) {
        java.util.Set<PyObject> seen =
                java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        PyObject current = owner;
        seen.add(current);
        PyObject globals = null;
        while (true) {
            PyObject candidate = null;
            PyObject wrapped = Slots.findAttr(current, "__wrapped__");
            if (wrapped != null && wrapped != Slots.DECLINED && wrapped != PyNone.INSTANCE) {
                candidate = wrapped;
            } else if (current instanceof FunctoolsModule.Partial
                    && PyRuntime.existingModule("functools") != null) {
                // A partial is only unwrapped while `functools` is importable: once a program evicts
                // the module from `sys.modules`, its type is no longer the one an island can name.
                candidate = Slots.findAttr(current, "func");
            }
            if (candidate == null || !seen.add(candidate)) {
                break;
            }
            current = candidate;
            PyObject found = Slots.findAttr(current, "__globals__");
            if (found != null && found != Slots.DECLINED && found != PyNone.INSTANCE) {
                globals = found;
            }
        }
        return globals;
    }

    /**
     * The refusal a Python function gives when required arguments are missing.
     *
     * <p>{@link Arguments#unpackKeywords} is modelled on CPython's C argument parser, whose sentence names
     * the position; these functions are written in Python in the reference, so a caller reads the sentence
     * a Python function gives instead.
     */
    private static void requireArguments(
            String function, PyObject[] args, String[] kwNames, String... required) {
        int positional = Arguments.positional(args, kwNames);
        java.util.List<String> missing = new java.util.ArrayList<>();
        for (int i = 0; i < required.length; i++) {
            boolean byPosition = i < positional;
            boolean byName = named(kwNames, required[i]);
            if (byPosition && byName) {
                return; // `unpackKeywords` reports the duplicate in the parser's own words.
            }
            if (!byPosition && !byName) {
                missing.add(required[i]);
            }
        }
        if (missing.isEmpty()) {
            return;
        }
        StringBuilder names = new StringBuilder();
        for (int i = 0; i < missing.size(); i++) {
            if (i > 0) {
                names.append(i == missing.size() - 1
                        ? (missing.size() > 2 ? ", and " : " and ")
                        : ", ");
            }
            names.append('\'').append(missing.get(i)).append('\'');
        }
        throw Slots.typeError(
                "%s() missing %d required positional argument%s: %s",
                function, missing.size(), missing.size() == 1 ? "" : "s", names);
    }

    /** Whether {@code kwNames} carries {@code name}. */
    private static boolean named(String[] kwNames, String name) {
        if (kwNames != null) {
            for (String keyword : kwNames) {
                if (name.equals(keyword)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * {@code FORWARDREF}: a dictionary of forward references.
     *
     * <p>CPython tries the cached {@code __annotations__} first and then re-runs the annotate function
     * with globals that make every unknown name a reference; this runtime does the same in
     * {@link #callAnnotateFunction}.
     */
    private static PyObject forwardReferenceAnnotations(PyObject obj) {
        PyObject annotations = null;
        try {
            annotations = dunderAnnotations(obj);
        } catch (PyRaise ignored) {
            // CPython ignores a failing read here too, before it tries the annotate function.
        }
        if (annotations != null) {
            return annotations;
        }
        annotations = callAnnotateIfAny(obj, PyFormat.FORWARDREF);
        return annotations == null ? dunderAnnotations(obj) : annotations;
    }

    /** {@code STRING}: the annotate function's own {@code STRING} answer, or the {@code VALUE} one stringified. */
    private static PyObject stringAnnotations(PyObject obj, PyObject format) {
        PyObject annotations = callAnnotateIfAny(obj, format);
        if (annotations != null) {
            return annotations;
        }
        annotations = dunderAnnotations(obj);
        return annotations == null ? null : annotationsToString(annotations);
    }

    /**
     * {@code obj.__annotations__}, or null where CPython's read raises {@code AttributeError} or answers
     * {@code None}.
     *
     * <p>A static type refuses the read with {@code AttributeError} in CPython and with {@code TypeError}
     * in this runtime, so the refusal is not reached here: a static type simply has no annotations.
     */
    private static PyObject dunderAnnotations(PyObject obj) {
        if (obj instanceof PyType type && !(type instanceof PyClass)) {
            return null;
        }
        PyObject value;
        try {
            value = Slots.getAttr(obj, "__annotations__");
        } catch (PyRaise refusal) {
            if (refusal.value().exceptionType().matches(ExceptionTypes.ATTRIBUTE_ERROR)) {
                return null;
            }
            throw refusal;
        }
        if (value == PyNone.INSTANCE) {
            return null;
        }
        if (!(value instanceof PyDict)) {
            throw Slots.valueError("%s.__annotations__ is neither a dict nor None", obj.repr());
        }
        return value;
    }

    /** {@code obj.__annotate__}, or null where the read is missing or {@code None}. */
    private static PyObject annotateOf(PyObject obj) {
        if (obj instanceof PyType type && !(type instanceof PyClass)) {
            return null;
        }
        PyObject annotate;
        try {
            annotate = Slots.getAttr(obj, "__annotate__");
        } catch (PyRaise refusal) {
            if (refusal.value().exceptionType().matches(ExceptionTypes.ATTRIBUTE_ERROR)) {
                return null;
            }
            throw refusal;
        }
        return annotate == PyNone.INSTANCE ? null : annotate;
    }

    /**
     * CPython's {@code _get_and_call_annotate}: the annotate function's answer for {@code format}.
     *
     * <p>A missing function and a {@code None} answer are both null — the caller then falls back on the
     * cached dictionary, which is what the reference does. An answer that is not a dictionary is refused
     * in the module's own sentence.
     */
    private static PyObject callAnnotateIfAny(PyObject obj, PyObject format) {
        PyObject annotate = annotateOf(obj);
        if (annotate == null) {
            return null;
        }
        PyObject built = callAnnotateFunction(annotate, format, obj);
        if (built == null || built == PyNone.INSTANCE) {
            return null;
        }
        if (!(built instanceof PyDict)) {
            throw Slots.valueError("%s.__annotate__ returned a non-dict", obj.repr());
        }
        return ((PyDict) built).size() == 0 ? PyDict.empty() : built;
    }

    /** A shallow copy, which is what {@code dict(ann)} is in CPython. */
    private static PyDict copy(PyDict annotations) {
        PyDict copied = PyDict.empty();
        for (Map.Entry<PyObject, PyObject> entry : annotations.getItems().entrySet()) {
            copied.put(entry.getKey(), entry.getValue());
        }
        return copied;
    }

    // --- call_annotate_function -------------------------------------------------------------

    private static PyObject callAnnotateFunctionCalled(PyObject[] args, String[] kwNames) {
        requireArguments("call_annotate_function", args, kwNames, "annotate", "format");
        PyObject[] values = Arguments.unpackKeywords(
                "call_annotate_function", args, kwNames, CALL_NAMES, 2, 2);
        // `owner` names the object the annotations belong to; `_is_evaluate` is state only the
        // stringifier paths read, which are answered from the `VALUE` dictionary here.
        PyObject owner = values[2] == null ? null : values[2];
        return callAnnotateFunction(values[0], values[1], owner);
    }

    /** {@code call_evaluate_function(evaluate, format, *, owner=None)}: the same call, for an evaluation. */
    private static PyObject callEvaluateFunctionCalled(PyObject[] args, String[] kwNames) {
        requireArguments("call_evaluate_function", args, kwNames, "evaluate", "format");
        PyObject[] values = Arguments.unpackKeywords(
                "call_evaluate_function", args, kwNames, EVALUATE_NAMES, 2, 2);
        PyObject owner = values[2] == null ? null : values[2];
        return callAnnotateFunction(values[0], values[1], owner, true);
    }

    /**
     * {@code call_annotate_function(annotate, format)}: call the function, and answer for the format it
     * refused.
     *
     * <p>The first call is the plain one, and whatever it returns is the answer — even when that is not a
     * dictionary, because CPython validates nothing at this level. Only a {@code NotImplementedError} sends
     * the call down the format's own fallback.
     */
    static PyObject callAnnotateFunction(PyObject annotate, PyObject format) {
        return callAnnotateFunction(annotate, format, null, false);
    }

    /**
     * The same call with the owner the annotations belong to, which is what an unresolved name's
     * {@code ForwardRef} carries and later uses to find the namespaces it should be read in.
     */
    static PyObject callAnnotateFunction(PyObject annotate, PyObject format, PyObject owner) {
        return callAnnotateFunction(annotate, format, owner, false);
    }

    /**
     * The same call for an evaluation function ({@code _is_evaluate}), whose answer is one value rather
     * than a dictionary: the string fallback then spells that value and the forward-reference fallback
     * resolves the single reference it was given.
     */
    static PyObject callAnnotateFunction(
            PyObject annotate, PyObject format, PyObject owner, boolean evaluate) {
        if (isFormat(format, PyFormat.VALUE_WITH_FAKE_GLOBALS)) {
            throw Slots.valueError("The VALUE_WITH_FAKE_GLOBALS format is for internal use only");
        }
        if (isFormat(format, PyFormat.FORWARDREF)) {
            return callForwardReferenceFunction(annotate, owner, evaluate);
        }
        try {
            return Slots.call(annotate, new PyObject[] {format}, null);
        } catch (PyRaise refusal) {
            if (!refusal.value().exceptionType().matches(ExceptionTypes.NOT_IMPLEMENTED_ERROR)) {
                throw refusal;
            }
        }
        if (isFormat(format, PyFormat.STRING)) {
            return stringFallback(annotate, owner, evaluate);
        }
        if (isFormat(format, PyFormat.VALUE)) {
            throw Slots.runtimeError("annotate function does not support VALUE format");
        }
        throw Slots.valueError("Invalid format: %s", format.repr());
    }

    /**
     * {@code FORWARDREF}: run the annotate function with every name it cannot resolve answered by a
     * {@link PyForwardRef}, which is what makes an undefined annotation survive the call instead of
     * raising {@code NameError}. A function that supports the format directly is called with it; one
     * that refuses is run against fake globals, and one whose evaluation fails partway is run again
     * with every name written as text.
     */
    private static PyObject callForwardReferenceFunction(
            PyObject annotate, PyObject owner, boolean evaluate) {
        try {
            return Slots.call(annotate, new PyObject[] {PyFormat.FORWARDREF}, null);
        } catch (PyRaise refusal) {
            if (!refusal.value().exceptionType().matches(ExceptionTypes.NOT_IMPLEMENTED_ERROR)) {
                throw refusal;
            }
        }
        PyObject result;
        try {
            // The first attempt resolves every name it can and returns what it found, references
            // included, so a caller keeps the cells those references were made with.
            return callWithFakeGlobals(annotate, owner, false, true);
        } catch (PyRaise refusal) {
            if (refusal.value().exceptionType().matches(ExceptionTypes.NOT_IMPLEMENTED_ERROR)) {
                // Neither FORWARDREF nor VALUE_WITH_FAKE_GLOBALS is supported; the plain VALUE answer
                // is all such a function has.
                return Slots.call(annotate, new PyObject[] {PyFormat.VALUE}, null);
            }
            // Evaluation failed with the real globals in place. The reference runs it a second time
            // with every name written as text, so names that did resolve before cannot stop the
            // expression from being carried as a reference.
            result = callWithFakeGlobals(annotate, owner, true, true);
        }
        return evaluateForwardReferences(result, evaluate);
    }

    /**
     * Turn the references a text-only evaluation produced back into values where they can be found.
     *
     * <p>An answer that is not a reference is already the value; a dictionary keeps its other entries
     * and evaluates the references among them, which is the reference's {@code transmogrify} step.
     */
    private static PyObject evaluateForwardReferences(PyObject result, boolean evaluate) {
        if (evaluate) {
            return result instanceof PyForwardRef reference
                    ? reference.evaluateForwardRef()
                    : result;
        }
        if (!(result instanceof PyDict annotations)) {
            return result;
        }
        PyDict resolved = PyDict.empty();
        for (Map.Entry<PyObject, PyObject> entry : annotations.getItems().entrySet()) {
            PyObject value = entry.getValue();
            resolved.put(entry.getKey(),
                    value instanceof PyForwardRef reference
                            ? reference.evaluateForwardRef()
                            : value);
        }
        return resolved;
    }

    /**
     * Run {@code annotate(VALUE_WITH_FAKE_GLOBALS)} with unresolved names answered by references.
     *
     * <p>In the ordinary mode a name the frame's globals and builtins carry still resolves to its
     * value, and only the ones it cannot find become references. In {@code stringMode} every name is a
     * reference — the reference's empty namespace — and every closure cell is replaced, not only the
     * empty ones, because the text has to be rebuilt even for names that are already bound.
     */
    private static PyObject callWithFakeGlobals(
            PyObject annotate, PyObject owner, boolean stringMode, boolean attachCells) {
        FakeGlobals previous = fakeGlobalsCall.get();
        // A compiler-built annotate function is the one whose closure this runtime can swap in place.
        // Any other callable is rebuilt from the pieces the reference reads off it, which is also how
        // a callable that lacks one of them answers the AttributeError the reference gives.
        boolean ownClosure = annotate instanceof PyFunction;
        PyFunction function = ownClosure ? (PyFunction) annotate : rebuiltCallable(annotate);
        PyCell[] cells = function.closureCells();
        // The cells an evaluation may read, mapped from the name each one stands for. A `STRING`
        // evaluation rebuilds every name as text and reads no cells, so it does not build the map.
        PyDict cellMap = attachCells ? PyDict.empty() : null;
        PyDict extraNames = stringMode ? null : PyDict.empty();
        boolean[] replaced = new boolean[cells.length];
        PyCell[] saved = ownClosure ? new PyCell[cells.length] : null;
        PyObject[] freeVars = function.code().freeVars().getArray();
        for (int i = 0; i < cells.length && i < freeVars.length; i++) {
            if (freeVars[i] instanceof PyStr name) {
                PyCell original = cells[i];
                if (cellMap != null) {
                    cellMap.put(name, original);
                }
                if (stringMode || original.empty()) {
                    // The function reads a shadow cell carrying the reference, so the name does not
                    // raise while the annotation runs; the reference keeps the original cell, which
                    // stays exactly as it was — empty until its scope binds it.
                    if (ownClosure) {
                        saved[i] = original;
                    }
                    cells[i] = new PyCell(PyForwardRef.unresolved(
                            name.getValue(), owner, original, extraNames));
                    replaced[i] = true;
                }
            }
        }
        fakeGlobalsCall.set(new FakeGlobals(stringMode, owner, cellMap, extraNames));
        try {
            return Slots.call(function, new PyObject[] {PyFormat.VALUE_WITH_FAKE_GLOBALS}, null);
        } finally {
            if (ownClosure) {
                for (int i = 0; i < cells.length; i++) {
                    if (replaced[i]) {
                        cells[i] = saved[i];
                    }
                }
            }
            restore(fakeGlobalsCall, previous);
        }
    }

    /**
     * A {@code types.FunctionType} rebuilt from a callable that is not one, which is what the reference
     * does so a class instance storing code and a closure can still be run in its environment.
     */
    private static PyFunction rebuiltCallable(PyObject annotate) {
        // `__builtins__` is read first, which is the first name the reference's namespace construction
        // touches; a callable that does not carry it fails with that name, as CPython's own test expects.
        Slots.getAttr(annotate, "__builtins__");
        PyObject globals = Slots.getAttr(annotate, "__globals__");
        PyObject code = Slots.getAttr(annotate, "__code__");
        PyObject closure = Slots.getAttr(annotate, "__closure__");
        PyObject argDefs = Slots.getAttr(annotate, "__defaults__");
        PyObject kwDefaults = Slots.getAttr(annotate, "__kwdefaults__");
        if (!(code instanceof PyCode compiled)) {
            throw Slots.typeError("annotate function has an unusable __code__ or __globals__");
        }
        if (!(globals instanceof PyDict) && !(globals instanceof PyDictInstance)) {
            throw Slots.typeError("annotate function has an unusable __code__ or __globals__");
        }
        PyCell[] cells = new PyCell[0];
        if (closure instanceof PyTuple tuple) {
            cells = new PyCell[tuple.size()];
            for (int i = 0; i < cells.length; i++) {
                cells[i] = tuple.at(i) instanceof PyCell cell ? cell : new PyCell(tuple.at(i));
            }
        }
        return PyFunction.rebuilt(
                compiled, globals, argDefs,
                cells, kwDefaults instanceof PyDict dict ? dict : null);
    }

    /** Put a thread-local back the way it was before a call, removing it when it had no value. */
    private static <T> void restore(ThreadLocal<T> slot, T previous) {
        if (previous == null) {
            slot.remove();
        } else {
            slot.set(previous);
        }
    }

    /** Whether the running annotate call answers unresolved names with {@code ForwardRef}s. */
    static final ThreadLocal<Boolean> resolvingForwardReferences = new ThreadLocal<>();

    /** The owner the running {@code FORWARDREF} call's unresolved names belong to. */
    static final ThreadLocal<PyObject> forwardReferenceOwner = new ThreadLocal<>();

    /** The running fake-globals call, or null; see {@link #callWithFakeGlobals}. */
    private static final ThreadLocal<FakeGlobals> fakeGlobalsCall = new ThreadLocal<>();

    /** The state of one evaluation under {@code VALUE_WITH_FAKE_GLOBALS}. */
    private record FakeGlobals(
            boolean stringMode, PyObject owner, PyObject cells, PyDict extraNames) {}

    /** Whether a {@code VALUE_WITH_FAKE_GLOBALS} call is running, i.e. a reference may grow. */
    static boolean inFakeGlobals() {
        return fakeGlobalsCall.get() != null;
    }

    /** The cells the running fake-globals call maps by name, or null when it maps none. */
    static PyObject fakeGlobalsCells() {
        FakeGlobals call = fakeGlobalsCall.get();
        return call == null ? null : call.cells();
    }

    /** The reference a missing global becomes, or null when no {@code FORWARDREF} call is running. */
    static PyObject forwardReferenceName(String name) {
        FakeGlobals call = fakeGlobalsCall.get();
        if (call != null) {
            return PyForwardRef.unresolved(name, call.owner(), call.cells(), call.extraNames());
        }
        return Boolean.TRUE.equals(resolvingForwardReferences.get())
                ? PyForwardRef.unresolved(name, forwardReferenceOwner.get())
                : null;
    }

    /**
     * The value every name reads as while a {@code STRING} evaluation runs, or null.
     *
     * <p>The reference runs that evaluation with an empty namespace, so even a name that exists — a
     * builtin such as {@code int}, or an import at the top of the module — is spelled by its text:
     * {@code x: int} answers {@code 'int'}, never {@code "<class 'int'>"}.
     */
    static PyObject overridingName(String name) {
        FakeGlobals call = fakeGlobalsCall.get();
        return call != null && call.stringMode()
                ? PyForwardRef.unresolved(name, call.owner())
                : null;
    }

    /** The text a resolved operand is written with while an expression grows its text. */
    static String written(PyObject value) {
        FakeGlobals call = fakeGlobalsCall.get();
        return nestedText(value, call != null && call.stringMode());
    }

    /**
     * The invented name a resolved value takes in the text of a {@code FORWARDREF} expression.
     *
     * <p>A class that resolved cannot be written as it is: the text has to stay parseable, so the value
     * becomes {@code __annotationlib_name_1__} and the mapping is what turns it back into
     * {@code type_repr} text for {@code STRING} or into the value for an evaluation.
     */
    private static String extraNameFor(PyObject value) {
        FakeGlobals call = fakeGlobalsCall.get();
        if (call == null || call.stringMode() || call.extraNames() == null) {
            return null;
        }
        String name = "__annotationlib_name_" + (call.extraNames().size() + 1) + "__";
        call.extraNames().put(PyStr.interned(name), value);
        return name;
    }

    /**
     * The text a value takes inside a container display or as a subscript operand.
     *
     * <p>This is the {@code repr} of the value with two exceptions: an unresolved reference is the
     * text it stands for, and a container recurses so that its elements are written the same way
     * rather than quoted as references.
     */
    static String nestedText(PyObject value, boolean reprMode) {
        if (value instanceof PyForwardRef reference) {
            return reference.resolvedText();
        }
        if (value == PyEllipsis.INSTANCE) {
            return "...";
        }
        if (value instanceof PyTemplate template) {
            return templateText(template);
        }
        if (value instanceof PyTuple tuple) {
            StringBuilder out = new StringBuilder("(");
            for (int i = 0; i < tuple.size(); i++) {
                if (i > 0) {
                    out.append(", ");
                }
                out.append(nestedText(tuple.at(i), reprMode));
            }
            if (tuple.size() == 1) {
                out.append(',');
            }
            return out.append(')').toString();
        }
        if (value instanceof PyList list) {
            StringBuilder out = new StringBuilder("[");
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) {
                    out.append(", ");
                }
                out.append(nestedText(list.at(i), reprMode));
            }
            return out.append(']').toString();
        }
        if (value instanceof PyDict dictionary) {
            StringBuilder out = new StringBuilder("{");
            boolean first = true;
            for (Map.Entry<PyObject, PyObject> entry : dictionary.getItems().entrySet()) {
                if (!first) {
                    out.append(", ");
                }
                out.append(nestedText(entry.getKey(), reprMode))
                        .append(": ")
                        .append(nestedText(entry.getValue(), reprMode));
                first = false;
            }
            return out.append('}').toString();
        }
        if (value instanceof PySet || value instanceof PyFrozenSet) {
            java.util.Set<PyObject> items = value instanceof PySet set
                    ? set.getItems()
                    : ((PyFrozenSet) value).getItems();
            if (items.isEmpty()) {
                return "set()";
            }
            StringBuilder out = new StringBuilder("{");
            boolean first = true;
            for (PyObject item : items) {
                if (!first) {
                    out.append(", ");
                }
                out.append(nestedText(item, reprMode));
                first = false;
            }
            return out.append('}').toString();
        }
        if (value instanceof PyStr
                || value instanceof PyBytes
                || value instanceof PyInt
                || value instanceof PyFloat
                || value instanceof PyComplex
                || value instanceof PyBool
                || value == PyNone.INSTANCE) {
            // The reference's `ast.Constant` case: a literal keeps the repr it was written with.
            return value.repr();
        }
        if (reprMode) {
            // Under STRING every operand is a constant, so a type prints as its repr — `<class 'int'>`.
            return value.repr();
        }
        String invented = extraNameFor(value);
        return invented != null ? invented : typeRepr(value);
    }

    /**
     * A t-string written the way the source spelled it: {@code t'{a}'}.
     *
     * <p>Each interpolation keeps its expression text and its conversion and format specification.
     * A triple-quoted spelling is chosen when the text spans lines, which is what the reference's
     * {@code ast.unparse} of a template does.
     */
    private static String templateText(PyTemplate template) {
        PyTuple strings = template.strings();
        PyTuple interpolations = template.interpolations();
        for (int i = 0; i < interpolations.size(); i++) {
            if (!(interpolations.at(i) instanceof PyInterpolation part)) {
                continue;
            }
            String expression = part.expression() instanceof PyStr text ? text.getValue() : "";
            // An interpolation whose source was lost, or cannot be parsed, cannot be spelled as a
            // t-string literal; the reference writes the constructor that would rebuild it instead.
            if (expression.strip().isEmpty()) {
                return templateConstructorText(template);
            }
            try {
                PyRuntime.compileExpression("(" + expression + ")", "<string>");
            } catch (PyRaise refusal) {
                if (refusal.value().matches(ExceptionTypes.SYNTAX_ERROR)) {
                    return templateConstructorText(template);
                }
                throw refusal;
            }
        }
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < strings.size(); i++) {
            if (strings.at(i) instanceof PyStr text) {
                body.append(text.getValue());
            }
            if (i < interpolations.size() && interpolations.at(i) instanceof PyInterpolation part) {
                body.append('{');
                if (part.expression() instanceof PyStr expression) {
                    body.append(expression.getValue());
                }
                if (part.conversion() instanceof PyStr conversion) {
                    body.append('!').append(conversion.getValue());
                }
                if (part.formatSpec() instanceof PyStr spec && !spec.getValue().isEmpty()) {
                    body.append(':').append(spec.getValue());
                }
                body.append('}');
            }
        }
        String text = body.toString();
        if (text.indexOf('\n') >= 0) {
            return "t\"\"\"" + text.replace("\"\"\"", "\\\"\\\"\\\"") + "\"\"\"";
        }
        return "t'" + text.replace("'", "\\'") + "'";
    }

    /**
     * A template written as the constructor call that rebuilds it, which is the reference's answer
     * when the interpolation sources cannot be read back as a t-string literal.
     */
    private static String templateConstructorText(PyTemplate template) {
        PyTuple strings = template.strings();
        PyTuple interpolations = template.interpolations();
        StringBuilder out = new StringBuilder("Template(");
        boolean first = true;
        // `Template.__iter__` interleaves non-empty strings with their interpolations and drops a
        // trailing empty string, which is why `Template("hi", i)` has no third argument here.
        for (int i = 0; i <= interpolations.size(); i++) {
            if (i < strings.size() && strings.at(i) instanceof PyStr text
                    && !text.getValue().isEmpty()) {
                if (!first) {
                    out.append(", ");
                }
                out.append(text.repr());
                first = false;
            }
            if (i < interpolations.size() && interpolations.at(i) instanceof PyInterpolation part) {
                if (!first) {
                    out.append(", ");
                }
                out.append("Interpolation(")
                        .append(part.value().repr())
                        .append(", ")
                        .append(textOrEmpty(part.expression()).repr())
                        .append(", ")
                        .append(part.conversion() == null || part.conversion() == PyNone.INSTANCE
                                ? "None"
                                : part.conversion().repr())
                        .append(", ")
                        .append(textOrEmpty(part.formatSpec()).repr())
                        .append(')');
                first = false;
            }
        }
        return out.append(')').toString();
    }

    private static PyStr textOrEmpty(PyObject value) {
        return value instanceof PyStr text ? text : PyStr.of("");
    }

    /**
     * {@code STRING} when the annotate function refused it.
     *
     * <p>The reference evaluates the annotation again with every name answered by a stringifier that
     * grows text, and then turns each answer into that text. This runtime's unresolved
     * {@link PyForwardRef} is that stringifier, so {@code a + b} is one reference spelled
     * {@code 'a + b'} rather than an evaluation that fails on the missing operands. A function that
     * refuses the fake-globals format too falls back on its {@code VALUE} answer stringified.
     */
    private static PyObject stringFallback(PyObject annotate, PyObject owner, boolean evaluate) {
        // The reference probes the fake format before it builds the stringifier environment: a function
        // that refuses it answers its VALUE result, and any other failure is ignored because the
        // stringifier environment can well change the outcome.
        try {
            Slots.call(annotate, new PyObject[] {PyFormat.VALUE_WITH_FAKE_GLOBALS}, null);
        } catch (PyRaise refusal) {
            if (refusal.value().exceptionType().matches(ExceptionTypes.NOT_IMPLEMENTED_ERROR)) {
                PyObject value = Slots.call(annotate, new PyObject[] {PyFormat.VALUE}, null);
                return annotationsToString(value);
            }
        }
        return stringifyResult(callWithFakeGlobals(annotate, owner, true, false), evaluate);
    }

    /** Each value's written text; an evaluation function answers one value rather than a mapping. */
    private static PyObject stringifyResult(PyObject result, boolean evaluate) {
        if (evaluate || !(result instanceof PyDict annotations)) {
            return PyStr.of(textOf(result));
        }
        PyDict out = PyDict.empty();
        for (Map.Entry<PyObject, PyObject> entry : annotations.getItems().entrySet()) {
            out.put(entry.getKey(), PyStr.of(textOf(entry.getValue())));
        }
        return out;
    }

    /**
     * The text an answer was written as before it was evaluated.
     *
     * <p>A string is already text and passes through, which keeps a PEP 563 annotation spelled the
     * way the program wrote it. An unresolved reference holds the expression's text. Everything else
     * is written the way {@code repr} writes it, with containers joining their elements' texts so a
     * list of references reads {@code '[a, b]'} rather than {@code "['a', 'b']"}.
     */
    private static String textOf(PyObject value) {
        // A top-level string is PEP 563 text already written, so it passes through unquoted; every
        // other value is written the way the source spelled it.
        if (value instanceof PyStr text) {
            return text.getValue();
        }
        return nestedText(value, true);
    }

    // --- annotations_to_string and type_repr ------------------------------------------------

    private static PyObject annotationsToStringCalled(PyObject[] args, String[] kwNames) {
        PyObject[] values = Arguments.unpackKeywords(
                "annotations_to_string", args, kwNames, ANNOTATIONS_NAMES, 1, 1);
        return annotationsToString(values[0]);
    }

    /**
     * {@code annotations_to_string(d)}: the same keys, and each value as the text a person would write.
     *
     * <p>A string is already that text and passes through; everything else is {@link #typeRepr}. The
     * mapping is asked for {@code items}, so a value that is not a mapping is refused by the type it is.
     */
    private static PyObject annotationsToString(PyObject annotations) {
        if (!(annotations instanceof PyDict dict)) {
            throw Slots.attributeError(
                    "'%s' object has no attribute 'items'", annotations.getType().name());
        }
        PyDict converted = PyDict.empty();
        for (Map.Entry<PyObject, PyObject> entry : dict.getItems().entrySet()) {
            converted.put(entry.getKey(), PyStr.of(writtenForString(entry.getValue())));
        }
        return converted;
    }

    /**
     * The STRING form of one annotation value. A reference becomes the text it stands for, a type
     * parameter its name, and a typing alias over such values is rebuilt from its origin and arguments
     * so that {@code NotRequired[undefined]} keeps the source spelling instead of the reference repr.
     */
    static String writtenForString(PyObject value) {
        if (value instanceof PyStr text) {
            return text.getValue();
        }
        if (value instanceof PyForwardRef reference) {
            return reference.resolvedText();
        }
        if (value instanceof PyTuple tuple) {
            // A constraints tuple — `TypeVar('T', int, str)` — keeps its parentheses and the trailing
            // comma of a one-item tuple, which is the spelling the reference's stringifier produces.
            StringBuilder out = new StringBuilder("(");
            PyObject[] items = tuple.getArray();
            for (int i = 0; i < items.length; i++) {
                if (i > 0) {
                    out.append(", ");
                }
                out.append(writtenForString(items[i]));
            }
            if (items.length == 1) {
                out.append(',');
            }
            return out.append(')').toString();
        }
        if (value instanceof TypingModule.TypeVarValue
                || value instanceof TypingModule.ParamSpecValue
                || value instanceof TypingModule.TypeVarTupleValue) {
            PyObject name = Slots.findAttr(value, "__name__");
            if (name instanceof PyStr text) {
                return text.getValue();
            }
        }
        if (!(value instanceof PyType) && !(value instanceof PyUnionType)) {
            PyObject origin = Slots.findAttr(value, "__origin__");
            PyObject arguments = Slots.findAttr(value, "__args__");
            if (origin != null && origin != Slots.DECLINED && !(origin instanceof PyType)
                    && arguments instanceof PyTuple tuple && tuple.getArray().length > 0) {
                PyObject originName = Slots.findAttr(origin, "__name__");
                String head = originName instanceof PyStr text
                        ? text.getValue()
                        : typeRepr(origin);
                StringBuilder out = new StringBuilder(head).append('[');
                PyObject[] items = tuple.getArray();
                for (int i = 0; i < items.length; i++) {
                    if (i > 0) {
                        out.append(", ");
                    }
                    out.append(writtenForString(items[i]));
                }
                return out.append(']').toString();
            }
        }
        return typeRepr(value);
    }

    private static PyObject typeReprCalled(PyObject[] args, String[] kwNames) {
        PyObject[] values = Arguments.unpackKeywords("type_repr", args, kwNames, VALUE_NAMES, 1, 1);
        return PyStr.of(typeRepr(values[0]));
    }

    /**
     * {@code type_repr(value)}: a type or function as the text a name would be written with.
     *
     * <p>The module qualifies the name except for {@code builtins}, where the bare name is what a person
     * writes. A built-in function has no {@code __module__} of its own, so the module is the one its
     * {@code __self__} belongs to, which is how {@code len} answers {@code len} and {@code list.append}
     * answers {@code list.append}. Everything else is its {@code repr}, with {@code Ellipsis} the one value
     * whose written form is not that repr.
     */
    static String typeRepr(PyObject value) {
        if (value instanceof PyTemplate template) {
            return templateText(template);
        }
        if (value instanceof PyType
                || value instanceof PyFunction
                || value instanceof PyNativeFunction
                || value instanceof PyBoundBuiltin
                || value instanceof PyBoundMethod) {
            String module = text(Slots.findAttr(value, "__module__"));
            if (module == null) {
                PyObject self = Slots.findAttr(value, "__self__");
                if (self != null && self != PyNone.INSTANCE) {
                    PyObject owner = self instanceof PyType ? self : self.getType();
                    module = text(Slots.findAttr(owner, "__module__"));
                }
            }
            PyObject qualname = Slots.findAttr(value, "__qualname__");
            String name = qualname instanceof PyStr str ? str.getValue() : value.repr();
            return module == null || module.equals("builtins") ? name : module + "." + name;
        }
        if (value == PyEllipsis.INSTANCE) {
            return "...";
        }
        return value.repr();
    }

    private static String text(PyObject value) {
        return value instanceof PyStr str ? str.getValue() : null;
    }

    // --- get_annotate_from_class_namespace --------------------------------------------------

    private static PyObject getAnnotateFromClassNamespace(PyObject[] args, String[] kwNames) {
        PyObject[] values = Arguments.unpackKeywords(
                "get_annotate_from_class_namespace", args, kwNames, NAMESPACE_NAMES, 1, 1);
        PyObject namespace = values[0];
        PyObject annotate;
        try {
            annotate = Slots.getItem(namespace, PyStr.interned("__annotate__"));
        } catch (PyRaise refusal) {
            if (!refusal.value().exceptionType().matches(ExceptionTypes.KEY_ERROR)) {
                throw refusal;
            }
            annotate = null;
        }
        if (annotate != null) {
            return annotate;
        }
        try {
            return Slots.getItem(namespace, PyStr.interned("__annotate_func__"));
        } catch (PyRaise refusal) {
            if (refusal.value().exceptionType().matches(ExceptionTypes.KEY_ERROR)) {
                return PyNone.INSTANCE;
            }
            throw refusal;
        }
    }

    // --- formats ---------------------------------------------------------------------------

    /** {@code format == member}, the comparison an {@code IntEnum} is matched with. */
    private static boolean isFormat(PyObject format, PyFormat member) {
        return Slots.compareTrue(CompareOp.EQ, format, member);
    }
}
