package org.python.core;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code _contextvars.Context}: a mapping from variables to the values they have while a callable
 * runs in it.
 *
 * <p>CPython keeps the mapping in a height-balanced tree so that copying one is cheap. Here a copy is
 * a copy of a {@link LinkedHashMap}, which is the same answer with a different cost, and the one
 * observable difference is iteration order: CPython's is hash order and is documented as unspecified,
 * so these lists answer insertion order instead.
 *
 * <p>The context a call is running in is per OS thread. Nothing in this runtime can start a second
 * Python thread yet, but {@code _thread} exists and {@code warnings} is written as though it might,
 * so the slot is a {@link ThreadLocal} rather than a field of {@link PyRuntime}.
 */
final class PyContext extends PyObject {

    private static final String GET_DOC = """
            Return the value for `key` if `key` has the value in the context object.

            If `key` does not exist, return `default`.  If `default` is not
            given, return None.""";
    private static final String ITEMS_DOC = """
            Return all variables and their values in the context object.

            The result is returned as a list of 2-tuples (variable, value).""";
    private static final String KEYS_DOC = "Return a list of all variables in the context object.";
    private static final String VALUES_DOC =
            "Return a list of all variables' values in the context object.";
    private static final String COPY_DOC = "Return a shallow copy of the context object.";

    private static final Members METHODS = Members.of(PyType.CONTEXT)
            .add("run", (self, args, kwNames) -> ((PyContext) self).run(args, kwNames))
            .addNoArgument("copy", COPY_DOC, self -> ((PyContext) self).copy())
            .add("get", GET_DOC, (self, args, kwNames) -> ((PyContext) self).get(args, kwNames))
            .addNoArgument("items", ITEMS_DOC, self -> ((PyContext) self).items())
            .addNoArgument("keys", KEYS_DOC, self -> ((PyContext) self).keys())
            .addNoArgument("values", VALUES_DOC, self -> ((PyContext) self).values())
            // The three mapping slots are answered by the Java overrides below for an operator, but
            // `collections.abc.Mapping`'s structural check reads them off the type, so they are also
            // filed as names a program can reach — with `__contains__` beside them.
            .add("__getitem__", (self, args, kwNames) -> {
                Arguments.exactlyOne("__getitem__", args, kwNames);
                return ((PyContext) self).getItem(args[0]);
            })
            .add("__iter__", (self, args, kwNames) -> {
                Arguments.none("__iter__()", args, kwNames);
                return ((PyContext) self).iterator();
            })
            .add("__len__", (self, args, kwNames) -> {
                Arguments.none("__len__()", args, kwNames);
                return ((PyContext) self).length();
            })
            .add("__contains__", (self, args, kwNames) -> {
                Arguments.exactlyOne("__contains__", args, kwNames);
                return ((PyContext) self).contains(args[0]);
            });

    /** The context of the call running on this thread; a fresh one until something enters a context. */
    private static final ThreadLocal<PyContext> CURRENT = ThreadLocal.withInitial(PyContext::new);

    /** The contexts {@link #enterContext} pushed aside, so {@link #exitContext} can restore them. */
    private static final ThreadLocal<java.util.ArrayDeque<PyContext>> PREVIOUS =
            ThreadLocal.withInitial(java.util.ArrayDeque::new);

    final LinkedHashMap<PyContextVar, PyObject> values = new LinkedHashMap<>();

    /** True while {@link #run} is executing, which is what refuses a second entry of the same context. */
    private boolean entered;

    PyContext() {
        super(PyType.CONTEXT);
    }

    /** {@code Context()}: no arguments and no keywords, and each says the same sentence. */
    static PyContext construct(PyObject[] args, String[] kwNames) {
        if (args.length > 0 || (kwNames != null && kwNames.length > 0)) {
            throw Slots.typeError("Context() does not accept any arguments");
        }
        return new PyContext();
    }

    static PyContext current() {
        return CURRENT.get();
    }

    /**
     * {@code PyContext_Enter}: make this the context calls run in, remembering the one it displaces.
     *
     * <p>An already-entered context is refused, which is the same sentence {@link #run} gives; the two
     * differ only in that {@code run} unwinds itself and this pair is unwound by its caller.
     */
    static void enterContext(PyContext context) {
        if (context.entered) {
            throw Slots.runtimeError(
                    "cannot enter context: " + context.repr() + " is already entered");
        }
        context.entered = true;
        PREVIOUS.get().push(CURRENT.get());
        CURRENT.set(context);
    }

    /** {@code PyContext_Exit}: restore the context this one displaced. */
    static void exitContext(PyContext context) {
        if (!context.entered) {
            throw Slots.runtimeError(
                    "cannot exit context: " + context.repr() + " has not been entered");
        }
        ArrayDeque<PyContext> previous = PREVIOUS.get();
        CURRENT.set(previous.isEmpty() ? new PyContext() : previous.pop());
        context.entered = false;
    }

    PyContext copy() {
        PyContext copy = new PyContext();
        copy.values.putAll(values);
        return copy;
    }

    /**
     * {@code ctx.run(func, *args, **kwargs)}: enter this context, call, leave.
     *
     * <p>{@code func} is positional-only, so a call that only passes it by keyword is the missing
     * argument rather than a keyword refusal; everything after it is handed on untouched.
     */
    private PyObject run(PyObject[] args, String[] kwNames) {
        if (Arguments.positional(args, kwNames) < 1) {
            throw Slots.typeError("run() missing 1 required positional argument");
        }
        if (entered) {
            throw Slots.runtimeError("cannot enter context: " + repr() + " is already entered");
        }
        PyObject function = args[0];
        PyObject[] forwarded = Arrays.copyOfRange(args, 1, args.length);
        PyTuple keywords = PyBoundMethod.keywordTuple(kwNames);
        PyContext previous = CURRENT.get();
        entered = true;
        CURRENT.set(this);
        try {
            return Slots.call(function, forwarded, keywords);
        } finally {
            CURRENT.set(previous);
            entered = false;
        }
    }

    private PyObject get(PyObject[] args, String[] kwNames) {
        if (kwNames != null && kwNames.length > 0) {
            throw Slots.typeError("Context.get() takes no keyword arguments");
        }
        Arguments.between("get", args, kwNames, 1, 2);
        PyObject found = values.get(contextVar(args[0]));
        if (found != null) {
            return found;
        }
        return args.length == 2 ? args[1] : PyNone.INSTANCE;
    }

    private PyList items() {
        List<PyObject> out = new ArrayList<>(values.size());
        for (Map.Entry<PyContextVar, PyObject> entry : values.entrySet()) {
            out.add(PyTuple.of(entry.getKey(), entry.getValue()));
        }
        return PyList.of(out.toArray(PyObject[]::new));
    }

    private PyList keys() {
        return PyList.of(values.keySet().toArray(PyObject[]::new));
    }

    private PyList values() {
        return PyList.of(values.values().toArray(PyObject[]::new));
    }

    /**
     * The one key type a context accepts, and the sentence CPython sentences everything else with.
     */
    private static PyContextVar contextVar(PyObject key) {
        if (key instanceof PyContextVar variable) {
            return variable;
        }
        throw Slots.typeError("a ContextVar key was expected, got " + key.repr());
    }

    @Override
    public PyObject iterator() {
        // `context_tp_iter` walks the keys of the context's own mapping.
        return PyIterator.of(new ArrayList<>(values.keySet()));
    }

    @Override
    public PyObject getItem(PyObject key) {
        PyContextVar variable = contextVar(key);
        PyObject found = values.get(variable);
        if (found == null) {
            throw PyRaise.raise(ExceptionTypes.KEY_ERROR, variable);
        }
        return found;
    }

    /**
     * {@code context_tp_richcompare}: two exact contexts are equal when their mappings hold the same
     * variables with equal values, and every other comparison is declined.
     */
    @Override
    public PyObject richCompare(CompareOp cmp, PyObject other) {
        if ((cmp == CompareOp.EQ || cmp == CompareOp.NE)
                && other instanceof PyContext theirs
                && getType() == PyType.CONTEXT
                && theirs.getType() == PyType.CONTEXT) {
            boolean same = sameValues(theirs);
            return PyBool.of(cmp == CompareOp.EQ ? same : !same);
        }
        return PyNotImplemented.INSTANCE;
    }

    private boolean sameValues(PyContext other) {
        if (values.size() != other.values.size()) {
            return false;
        }
        for (Map.Entry<PyContextVar, PyObject> entry : values.entrySet()) {
            PyObject theirs = other.values.get(entry.getKey());
            if (theirs == null
                    || !Slots.compareTrue(CompareOp.EQ, entry.getValue(), theirs)) {
                return false;
            }
        }
        return true;
    }

    @Override
    public PyObject contains(PyObject item) {
        return PyBool.of(values.containsKey(contextVar(item)));
    }

    @Override
    public PyObject length() {
        return PyInt.of(values.size());
    }

    @Override
    public String repr() {
        return "<" + getType().filedName() + " object at 0x"
                + Integer.toHexString(System.identityHashCode(this)) + ">";
    }
}
