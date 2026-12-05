package org.python.core;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/**
 * An async generator: the object an {@code async def} body with a {@code yield} answers with.
 *
 * <p>The body is the same frame machine a generator runs on — {@code RETURN_GENERATOR}, then a
 * {@code YIELD_VALUE} that parks and a {@code RESUME} that continues — so the engine is a
 * {@link PyGenerator}. What is different is how the body is entered. Nobody asks an async generator to
 * step; they await an object it hands out, and that object's {@code send} is what steps the body and
 * reports a yield through a {@code StopIteration} the way an awaitable reports its result. The two
 * awaitables are {@link PyAsyncGenASend} and {@link PyAsyncGenAThrow}, and the protocol methods here
 * are the ones that make them.
 *
 * <p>{@code ag_await} is None on purpose: this runtime has no event loop, so a body waiting on
 * something other than another coroutine is not suspended in anything a caller can name. The
 * placement of {@code yield} and {@code await} is still CPython's, and the values agree.
 */
final class PyAsyncGenerator extends PyObject {

    private static final String[] READ_ONLY = {
        "ag_await", "ag_frame", "ag_code", "ag_running", "ag_suspended"
    };

    /** {@code async_gen_methods}: three methods taking the shape CPython's {@code METH_*} flags take. */
    private static final Members MEMBERS = Members.of(PyType.ASYNC_GENERATOR)
            .addOne("asend", (self, value) -> ((PyAsyncGenerator) self).asend(value))
            .add(
                    "athrow",
                    (self, args, kwNames) -> {
                        Arguments.noKeywords("athrow", kwNames);
                        Arguments.between("athrow", args, kwNames, 1, 3);
                        return ((PyAsyncGenerator) self).athrow(args);
                    })
            .addNoArgument("aclose", self -> ((PyAsyncGenerator) self).aclose())
            // `am_aiter` is `PyObject_SelfIter` and `am_anext` makes the asend, so both names are
            // written here rather than in a subclass.
            .addNoArgument("__aiter__", self -> self)
            .addNoArgument(
                    "__anext__", self -> ((PyAsyncGenerator) self).asend(PyNone.INSTANCE))
            .addClassNamed("__class_getitem__", PyGenericAlias::classGetItem);

    /**
     * One async generator that may still owe its finalizer.
     *
     * <p>The wrapper is held weakly because its death is the event, while the engine it left behind is
     * held strongly because the finalizer's whole job is to close that body — and a JVM cannot hand a
     * collected object back. The engine does not point at the wrapper, so holding it keeps the body
     * reachable without keeping the object the program dropped alive.
     */
    private static final class Death {
        final WeakReference<PyAsyncGenerator> viewer;
        final PyGenerator engine;
        final PyObject finalizer;
        boolean delivered;

        Death(PyAsyncGenerator viewer, PyGenerator engine, PyObject finalizer) {
            this.viewer = new WeakReference<>(viewer);
            this.engine = engine;
            this.finalizer = finalizer;
        }
    }

    /** The rows {@link #drainDeaths()} has to look at, in the order they were started. */
    private static final List<Death> DEATHS = new ArrayList<>();

    private final PyGenerator engine;

    /** {@code ag_hooks_inited}: the firstiter hook is owed once, at the first entry. */
    private boolean hooksInitialized;

    /** {@code ag_origin_or_finalizer}: the finalizer captured when the hooks were initialized. */
    private PyObject finalizer = PyNone.INSTANCE;

    /**
     * {@code ag_running_async}: a drive is in progress.
     *
     * <p>Unlike {@code ag_frame}'s state this stays set while the body is parked on something it is
     * awaiting: the asend or athrow that entered the body is still in the middle of its drive, so a
     * second awaitable asked to enter it must be refused.
     */
    private boolean runningAsync;

    /** {@code ag_closed}: a close has been asked for, or the body ended through an exit. */
    private boolean closed;

    PyAsyncGenerator(Frame frame) {
        super(PyType.ASYNC_GENERATOR);
        this.engine = new PyGenerator(frame, PyGenerator.Kind.ASYNC_GENERATOR);
        // `frame.f_generator` answers the object the frame belongs to, and for an async generator that
        // is this wrapper rather than the engine inside it: the engine has no `ag_*` names, so without
        // this the attribute would name an `async_generator` that cannot answer its own attributes.
        engine.ownedBy(this);
    }

    /**
     * A wrapper over an engine whose own object is gone, made when that object's finalizer is owed.
     *
     * <p>Its hooks were initialized by the object it stands in for, so it must not report itself to
     * firstiter a second time.
     */
    private PyAsyncGenerator(PyGenerator engine) {
        super(PyType.ASYNC_GENERATOR);
        this.engine = engine;
        this.hooksInitialized = true;
    }

    /** {@code async_gen_asend}, which is also {@code async_gen_anext} with a None to send. */
    PyObject asend(PyObject value) {
        initHooks();
        return new PyAsyncGenASend(this, value);
    }

    /** {@code async_gen_athrow}: the awaitable that throws the arguments in when it is stepped. */
    PyObject athrow(PyObject[] arguments) {
        if (arguments.length > 1) {
            // The reference warns at the call, before any awaitable is built.
            PyObject warnings = PyRuntime.importModule("warnings");
            Slots.call(
                    Slots.getAttr(warnings, "warn"),
                    new PyObject[] {
                        PyStr.of("the (type, exc, tb) signature of athrow() is deprecated, "
                                + "use the single-arg signature instead."),
                        ExceptionTypes.DEPRECATION_WARNING,
                        PyInt.of(1)
                    },
                    null);
        }
        initHooks();
        return new PyAsyncGenAThrow(this, arguments);
    }

    /** {@code async_gen_aclose}: the awaitable that asks the body to exit. */
    PyObject aclose() {
        initHooks();
        return new PyAsyncGenAThrow(this, null);
    }

    /**
     * {@code async_gen_init_hooks}: capture the finalizer this object will owe, then let firstiter
     * know the body is about to run.
     *
     * <p>The reference records the finalizer before it calls firstiter, so a firstiter that raises
     * still leaves the object a finalizer to owe. The row is filed before the call for the same
     * reason: the object can die while the hook is running.
     */
    private void initHooks() {
        if (hooksInitialized) {
            return;
        }
        hooksInitialized = true;
        finalizer = PyRuntime.asyncgenFinalizer();
        Death death = new Death(this, engine, finalizer);
        synchronized (DEATHS) {
            DEATHS.add(death);
        }
        PyObject firstiter = PyRuntime.asyncgenFirstiter();
        if (firstiter != PyNone.INSTANCE) {
            Slots.call(firstiter, new PyObject[] {this}, null);
        }
    }

    /**
     * Deliver the finalizers the collection {@code gc.collect()} just ran now owes.
     *
     * <p>This is {@code _PyGen_Finalize}: an unfinished body with a finalizer hands that finalizer the
     * object and lets it schedule the close; a body without one is closed on the spot. The JVM cannot
     * hand a collected object back, so the hook receives a fresh wrapper over the engine that outlived
     * it — the same body and frame, a different identity. A finalizer that fails is reported through
     * {@code sys.unraisablehook} with the reference's own wording, and the failure does not escape
     * into {@code gc.collect()}.
     */
    static void drainDeaths() {
        List<Death> dead = new ArrayList<>();
        synchronized (DEATHS) {
            for (Death death : DEATHS) {
                if (!death.delivered && death.viewer.get() == null) {
                    death.delivered = true;
                    dead.add(death);
                }
            }
            DEATHS.removeIf(death -> death.delivered);
        }
        for (Death death : dead) {
            if (death.engine.state() == PyGenerator.State.COMPLETED) {
                continue;
            }
            PyAsyncGenerator resurrected = new PyAsyncGenerator(death.engine);
            try {
                if (death.finalizer != PyNone.INSTANCE) {
                    Slots.call(death.finalizer, new PyObject[] {resurrected}, null);
                } else {
                    resurrected.close();
                }
            } catch (PyRaise raised) {
                String what = death.finalizer != PyNone.INSTANCE ? "finalizing" : "closing";
                Unraisable.report(
                        resurrected,
                        "Exception ignored while " + what + " generator " + resurrected.repr(),
                        raised.value());
            }
        }
    }

    /**
     * One {@code gen_send} of the body, with the yield-or-return answer left raw: the awaitables decide
     * whether a yield is a {@code StopIteration} the awaiting frame reads as a result, or a value a
     * caller of {@code send} must be told about.
     */
    PyObject stepForAwait(PyObject argument) {
        return engine.stepForAwait(argument);
    }

    /** {@code _gen_throw} with the raw answer, for {@code athrow}'s and {@code aclose}'s bodies. */
    PyObject throwForAwait(PyObject type, PyObject value, PyObject trace) {
        return engine.throwForAwait(type, value, trace);
    }

    /** {@code _gen_close} on the body, which is what both awaitables' {@code close} asks for. */
    PyObject close() {
        return engine.close();
    }

    /** {@code ag_running_async}: a body being stepped cannot be entered by another awaitable. */
    boolean isRunning() {
        return runningAsync;
    }

    /** Mark the body as being driven, which lasts while it is parked on an inner await too. */
    void setRunning(boolean running) {
        runningAsync = running;
    }

    /** {@code ag_closed}: a body the close protocol has entered, or one that ended through an exit. */
    boolean isClosed() {
        return closed;
    }

    /** {@code ag_closed = 1}, made when {@code aclose()} starts its drive. */
    void markClosed() {
        closed = true;
    }

    /** {@code async_gen_unwrap_value}: the body ended, so a step has nothing left to drive. */
    void endOfBody() {
        runningAsync = false;
        closed = true;
    }

    /** {@code async_gen_unwrap_value}: a wrapped yield ended this drive without closing the body. */
    void wrappedYield() {
        runningAsync = false;
    }

    /** {@code async_gen_unwrap_value}: the bookkeeping a drive that failed leaves behind. */
    void unwrapFailure(PyRaise escaped) {
        if (escaped.value().matches(ExceptionTypes.STOP_ASYNC_ITERATION)
                || escaped.value().matches(ExceptionTypes.GENERATOR_EXIT)) {
            closed = true;
        }
        runningAsync = false;
    }

    /** {@code FRAME_STATE_FINISHED}: the body has nothing left to run. */
    boolean isFinished() {
        return engine.state() == PyGenerator.State.COMPLETED;
    }

    @Override
    public PyObject getAttr(String attribute) {
        return switch (attribute) {
            case "__name__" -> engine.name;
            case "__qualname__" -> engine.qualName;
            case "__doc__" -> PyNone.INSTANCE;
            // An async generator parked between steps is standing on nothing: the only awaitables it
            // would be suspended in are the asend-driven ones this slice does not make.
            case "ag_await" -> PyNone.INSTANCE;
            case "ag_running" -> PyBool.of(runningAsync);
            case "ag_suspended" -> PyBool.of(engine.isSuspended());
            case "ag_frame" ->
                    engine.state() == PyGenerator.State.COMPLETED
                            ? PyNone.INSTANCE
                            : engine.frame().frameObject();
            case "ag_code" -> (PyObject) engine.frame().code();
            default -> Members.find(this, attribute);
        };
    }

    @Override
    public PyObject setAttr(String attribute, PyObject value) {
        if (attribute.equals("__name__") || attribute.equals("__qualname__")) {
            setName(attribute, value);
            return PyNone.INSTANCE;
        }
        throw refusal(attribute);
    }

    @Override
    public PyObject delAttr(String attribute) {
        if (attribute.equals("__name__") || attribute.equals("__qualname__")) {
            setName(attribute, null);
            return PyNone.INSTANCE;
        }
        throw refusal(attribute);
    }

    private void setName(String attribute, PyObject value) {
        if (!(value instanceof PyStr text)) {
            throw Slots.typeError(attribute + " must be set to a string object");
        }
        if (attribute.equals("__name__")) {
            engine.name = text;
        } else {
            engine.qualName = text;
        }
    }

    private PyRaise refusal(String attribute) {
        for (String name : READ_ONLY) {
            if (name.equals(attribute)) {
                return Slots.attributeError(
                        "attribute '" + attribute + "' of 'async_generator' objects is not writable");
            }
        }
        if (attribute.equals("__doc__")) {
            return Slots.attributeError(
                    "'async_generator' object attribute '" + attribute + "' is read-only");
        }
        return Slots.attributeError(
                "'async_generator' object has no attribute '" + attribute
                        + "' and no __dict__ for setting new attributes");
    }

    @Override
    public long hash() {
        return System.identityHashCode(this);
    }

    @Override
    public String repr() {
        return "<async_generator object "
                + engine.displayName()
                + " at 0x"
                + Integer.toHexString(System.identityHashCode(this))
                + ">";
    }
}
