package org.python.core;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * {@code _asyncio}: the accelerated {@code Future} and {@code Task}.
 *
 * <p>The reference implements the pair in {@code Modules/_asynciomodule.c}. This file mirrors that
 * layout, because the semantics that matter — the {@code blocking} flag a future iterator leaves
 * behind, the split between {@code callback0} and the callback list, the {@code must_cancel} flag a
 * task step honours before it runs a coroutine — are all observable from {@code test_asyncio}.
 *
 * <p>Two kinds of value exist for each type. An exact {@code _asyncio.Future} is {@link AsyncFuture},
 * a Java object; a class written in Python over it is {@link AsyncFuture.Subclass}, a {@link
 * PyInstance} carrying the same fields beside its dictionary. Both answer through {@link FutureLike},
 * so every member is written once against the carrier rather than against either representation.
 *
 * <p>Nothing here registers the module. {@link PyType#ASYNC_FUTURE} and its two companions are named
 * {@code _asyncio.*} and their rows are filed, but there is no module object in {@link PyRuntime}'s
 * table until the second slice adds one.
 */
final class AsyncioModule {

    static final int STATE_PENDING = 0;
    static final int STATE_CANCELLED = 1;
    static final int STATE_FINISHED = 2;

    private static final PyTuple NO_KEYWORDS = PyTuple.of();
    private static final PyObject[] NO_ARGS = new PyObject[0];

    /** {@code asyncio_running_loop}: what {@code _set_running_loop} last stored, or None. */
    private static final ThreadLocal<PyObject> RUNNING_LOOP =
            ThreadLocal.withInitial(() -> PyNone.INSTANCE);

    /** {@code current_tasks}: the task each loop is currently stepping. */
    private static final ThreadLocal<Map<PyObject, PyObject>> CURRENT_TASKS =
            ThreadLocal.withInitial(IdentityHashMap::new);

    /** {@code tasks}: every task registered with a loop, in registration order. */
    private static final ThreadLocal<Set<PyObject>> TASKS =
            ThreadLocal.withInitial(LinkedHashSet::new);

    private static long taskNameCounter;

    private AsyncioModule() {}

    // ------------------------------------------------------------------
    // The fields a future and a task carry
    // ------------------------------------------------------------------

    static final class FutureFields {
        /** The value the fields belong to; descriptors answer about it, not about themselves. */
        PyObject owner;
        PyObject loop;
        PyObject callback0;
        PyObject context0;
        PyList callbacks;
        PyBaseException exception;
        PyObject exceptionTb;
        PyObject result;
        PyObject sourceTb;
        PyObject cancelMsg;
        PyBaseException cancelledExc;
        PyObject awaitedBy;
        int state;
        boolean isTask;
        boolean awaitedByIsSet;
        boolean logTb;
        boolean blocking;
    }

    static final class TaskFields {
        boolean mustCancel;
        boolean logDestroyPending;
        int numCancelsRequested;
        PyObject futWaiter;
        PyObject coro;
        PyObject name;
        PyObject context;
    }

    interface FutureLike {
        FutureFields future();

        PyObject self();
    }

    interface TaskLike extends FutureLike {
        TaskFields task();
    }

    // ------------------------------------------------------------------
    // The values
    // ------------------------------------------------------------------

    static class AsyncFuture extends PyObject implements FutureLike {

        final FutureFields fields = new FutureFields();

        AsyncFuture() {
            super(PyType.ASYNC_FUTURE);
            fields.owner = this;
        }

        AsyncFuture(PyType type) {
            super(type);
            fields.owner = this;
        }

        @Override
        public FutureFields future() {
            return fields;
        }

        @Override
        public PyObject self() {
            return this;
        }

        @Override
        public String repr() {
            return reprFuture(this);
        }

        /**
         * A future is a key in the reference's registries and in {@code awaited_by}, so it must be
         * hashable by identity, which is what {@code object.__hash__} would answer.
         */
        @Override
        public long hash() {
            return identityHash();
        }

        static class Subclass extends PyInstance implements FutureLike {

            final FutureFields fields = new FutureFields();

            Subclass(PyType type) {
                super(type);
                fields.owner = this;
            }

            @Override
            public FutureFields future() {
                return fields;
            }

            @Override
            public PyObject self() {
                return this;
            }

            /**
             * The rows of the built-in base, asked the way every hand-written base answers: the bound
             * method if the table has one, otherwise the type's dictionary, which is where the getsets
             * were filed.
             */
            @Override
            PyObject inherited(String name) {
                PyObject method = Members.find(this, name);
                return method != Slots.DECLINED ? method : TypeDict.read(this, name);
            }
        }
    }

    static class AsyncTask extends AsyncFuture implements TaskLike {

        final TaskFields taskFields = new TaskFields();

        AsyncTask() {
            super(PyType.ASYNC_TASK);
        }

        AsyncTask(PyType type) {
            super(type);
        }

        @Override
        public TaskFields task() {
            return taskFields;
        }

        @Override
        public String repr() {
            return reprTask(this);
        }
    }

    static final class AsyncTaskSubclass extends AsyncFuture.Subclass implements TaskLike {

        final TaskFields taskFields = new TaskFields();

        AsyncTaskSubclass(PyType type) {
            super(type);
        }

        @Override
        public TaskFields task() {
            return taskFields;
        }

        @Override
        public String repr() {
            return reprTask(this);
        }
    }

    /** The iterator {@code Future.__await__} hands out and the driver advances by sending. */
    static final class FutureIter extends PyIterator {

        private PyObject future;
        private PyBaseException exhaustion;

        FutureIter(PyObject future) {
            super(PyType.ASYNC_FUTURE_ITER);
            this.future = future;
        }

        @Override
        public PyObject nextOrNull() {
            if (future == null) {
                return null;
            }
            FutureFields f = selfOf(future);
            if (f.state != STATE_PENDING) {
                PyObject value = futureResult(f);
                future = null;
                exhaustion = (PyBaseException) Slots.call(
                        ExceptionTypes.STOP_ITERATION, new PyObject[]{value}, NO_KEYWORDS);
                return null;
            }
            if (f.blocking) {
                throw Slots.runtimeError("await wasn't used with future");
            }
            f.blocking = true;
            return future;
        }

        @Override
        public PyBaseException exhaustion() {
            PyBaseException end = exhaustion;
            exhaustion = null;
            return end;
        }

        PyObject send(PyObject[] args, String[] kwNames) {
            Arguments.exactlyOne("send", args, kwNames);
            PyObject next = nextOrNull();
            if (next == null) {
                PyBaseException end = exhaustion();
                throw end == null ? PyRaise.raise(ExceptionTypes.STOP_ITERATION) : PyRaise.reraise(end);
            }
            return next;
        }

        PyObject throwInto(PyObject[] args, String[] kwNames) {
            if (args.length == 0) {
                throw Slots.typeError("throw() takes at least 1 argument");
            }
            PyObject type = args[0];
            PyObject value = args.length > 1 ? args[1] : null;
            PyBaseException bean;
            if (type instanceof PyType cls && cls.matches(ExceptionTypes.BASE_EXCEPTION)) {
                bean = (PyBaseException) Constructors.instantiate(
                        cls, value == null ? NO_ARGS : new PyObject[]{value}, null);
            } else if (type instanceof PyBaseException instance) {
                bean = instance;
            } else {
                throw Slots.typeError(
                        "exceptions must be classes or instances deriving from BaseException, not %s",
                        type.getType().filedName());
            }
            future = null;
            throw PyRaise.of(bean);
        }

        PyObject closeIter() {
            future = null;
            return PyNone.INSTANCE;
        }
    }

    // ------------------------------------------------------------------
    // Member tables
    // ------------------------------------------------------------------

    static final Members FUTURE_MEMBERS = Members.of(PyType.ASYNC_FUTURE)
            .add("__init__", (self, args, kwNames) -> {
                if (Arguments.positional(args, kwNames) != 0) {
                    throw Slots.typeError("Future() takes no positional arguments");
                }
                initFuture(selfOf(self), optionalKeyword(args, kwNames, "loop"));
                return PyNone.INSTANCE;
            })
            .add("__await__", (self, args, kwNames) -> {
                Arguments.none("__await__", args, kwNames);
                ensureAlive(selfOf(self));
                return new FutureIter(self);
            })
            .add("__iter__", (self, args, kwNames) -> {
                Arguments.none("__iter__", args, kwNames);
                ensureAlive(selfOf(self));
                return new FutureIter(self);
            })
            .add("__repr__", (self, args, kwNames) -> {
                Arguments.none("__repr__", args, kwNames);
                return PyStr.of(reprFuture(self));
            })
            .add("result", (self, args, kwNames) -> {
                Arguments.none("result", args, kwNames);
                return futureResult(selfOf(self));
            })
            .add("exception", (self, args, kwNames) -> {
                Arguments.none("exception", args, kwNames);
                return futureException(selfOf(self));
            })
            .addOne("set_result", (self, result) -> {
                ensureAlive(selfOf(self));
                return setResult(selfOf(self), result);
            })
            .addOne("set_exception", (self, exception) -> {
                ensureAlive(selfOf(self));
                return setException(selfOf(self), exception);
            })
            .add("add_done_callback", (self, args, kwNames) -> {
                Arguments.positional(args, kwNames);
                if (args.length < 1) {
                    throw Slots.typeError("add_done_callback() missing required argument: 'fn'");
                }
                PyObject context = optionalKeyword(args, kwNames, "context");
                if (context == null) {
                    context = PyContext.current().copy();
                }
                return addDoneCallback(selfOf(self), args[0], context);
            })
            .addOne("remove_done_callback",
                    (self, fn) -> removeDoneCallback(selfOf(self), fn))
            .add("cancel", (self, args, kwNames) -> {
                Arguments.between("cancel", args, kwNames, 0, 1);
                ensureAlive(selfOf(self));
                PyObject msg = args.length > 0 ? args[0] : PyNone.INSTANCE;
                return PyBool.of(cancelFuture(selfOf(self), msg));
            })
            .add("cancelled", (self, args, kwNames) -> {
                Arguments.none("cancelled", args, kwNames);
                return PyBool.of(selfOf(self).state == STATE_CANCELLED);
            })
            .add("done", (self, args, kwNames) -> {
                Arguments.none("done", args, kwNames);
                return PyBool.of(selfOf(self).state != STATE_PENDING);
            })
            .add("get_loop", (self, args, kwNames) -> {
                Arguments.none("get_loop", args, kwNames);
                return selfOf(self).loop;
            })
            .add("_make_cancelled_error", (self, args, kwNames) -> {
                Arguments.none("_make_cancelled_error", args, kwNames);
                return createCancelledError(selfOf(self));
            })
            .addValue("_state", futureGetSet("_state", false, self -> {
                FutureFields f = selfOf(self);
                ensureAlive(f);
                return PyStr.of(stateName(f.state));
            }, null))
            .addValue("_asyncio_future_blocking", futureGetSet("_asyncio_future_blocking", true,
                    self -> {
                        FutureFields f = selfOf(self);
                        return PyBool.of(f.loop != null && f.blocking);
                    },
                    (self, value) -> {
                        if (value == null) {
                            refuseDeletion(self, "_asyncio_future_blocking");
                        }
                        selfOf(self).blocking = Slots.truth(value);
                    }))
            .addValue("_loop", futureGetSet("_loop", false,
                    self -> orNone(selfOf(self).loop), null))
            .addValue("_callbacks", futureGetSet("_callbacks", false,
                    self -> callbackListCopy(selfOf(self)), null))
            .addValue("_result", futureGetSet("_result", false, self -> {
                FutureFields f = selfOf(self);
                ensureAlive(f);
                return orNone(f.result);
            }, null))
            .addValue("_exception", futureGetSet("_exception", false, self -> {
                FutureFields f = selfOf(self);
                ensureAlive(f);
                return orNone(f.exception);
            }, null))
            .addValue("_log_traceback", futureGetSet("_log_traceback", true,
                    self -> PyBool.of(selfOf(self).logTb),
                    (self, value) -> selfOf(self).logTb = writeLogTraceback(self, value)))
            .addValue("_source_traceback", futureGetSet("_source_traceback", false,
                    self -> orNone(selfOf(self).sourceTb), null))
            .addValue("_cancel_message", futureGetSet("_cancel_message", true,
                    self -> orNone(selfOf(self).cancelMsg),
                    (self, value) -> selfOf(self).cancelMsg = writeMessage(self, value)))
            .addValue("_asyncio_awaited_by", futureGetSet("_asyncio_awaited_by", false,
                    self -> awaitedBy(selfOf(self)), null));

    static final Members TASK_MEMBERS = Members.of(PyType.ASYNC_TASK)
            .add("__init__", (self, args, kwNames) -> {
                int positional = Arguments.positional(args, kwNames);
                PyObject coro = positional > 0 ? args[0] : optionalKeyword(args, kwNames, "coro");
                if (coro == null) {
                    throw Slots.typeError(
                            "Task.__init__() missing 1 required positional argument: 'coro'");
                }
                initTask(asTask(self), coro,
                        optionalKeyword(args, kwNames, "loop"),
                        optionalKeyword(args, kwNames, "name"),
                        optionalKeyword(args, kwNames, "context"),
                        optionalTruth(optionalKeyword(args, kwNames, "eager_start")));
                return PyNone.INSTANCE;
            })
            .add("__repr__", (self, args, kwNames) -> {
                Arguments.none("__repr__", args, kwNames);
                return PyStr.of(reprTask(self));
            })
            .add("get_name", (self, args, kwNames) -> {
                Arguments.none("get_name", args, kwNames);
                return taskName(asTask(self));
            })
            .addOne("set_name", (self, value) -> {
                asTask(self).task().name =
                        value instanceof PyStr ? value : PyStr.of(value.str());
                return PyNone.INSTANCE;
            })
            .add("get_coro", (self, args, kwNames) -> {
                Arguments.none("get_coro", args, kwNames);
                return orNone(asTask(self).task().coro);
            })
            .add("get_context", (self, args, kwNames) -> {
                Arguments.none("get_context", args, kwNames);
                return orNone(asTask(self).task().context);
            })
            .add("get_stack", (self, args, kwNames) -> {
                Arguments.between("get_stack", args, kwNames, 0, 1);
                PyObject limit = args.length > 0 ? args[0] : PyNone.INSTANCE;
                return baseTasksCall("_task_get_stack", self, limit);
            })
            .add("print_stack", (self, args, kwNames) -> {
                Arguments.between("print_stack", args, kwNames, 0, 2);
                PyObject limit = args.length > 0 ? args[0] : PyNone.INSTANCE;
                PyObject file = args.length > 1 ? args[1] : PyNone.INSTANCE;
                return baseTasksCall("_task_print_stack", self, limit, file);
            })
            .add("cancel", (self, args, kwNames) -> {
                Arguments.between("cancel", args, kwNames, 0, 1);
                PyObject msg = args.length > 0 ? args[0] : PyNone.INSTANCE;
                return PyBool.of(cancelTask(asTask(self), msg));
            })
            .add("cancelling", (self, args, kwNames) -> {
                Arguments.none("cancelling", args, kwNames);
                return PyInt.of(asTask(self).task().numCancelsRequested);
            })
            .add("uncancel", (self, args, kwNames) -> {
                Arguments.none("uncancel", args, kwNames);
                TaskFields t = asTask(self).task();
                if (t.numCancelsRequested > 0) {
                    t.numCancelsRequested--;
                }
                return PyInt.of(t.numCancelsRequested);
            })
            .addOne("set_result", (self, result) -> {
                throw Slots.runtimeError("Task does not support set_result operation");
            })
            .addOne("set_exception", (self, exception) -> {
                throw Slots.runtimeError("Task does not support set_exception operation");
            })
            .addValue("_must_cancel", taskGetSet("_must_cancel", false,
                    self -> PyBool.of(asTask(self).task().mustCancel), null))
            .addValue("_fut_waiter", taskGetSet("_fut_waiter", false,
                    self -> orNone(asTask(self).task().futWaiter), null))
            .addValue("_coro", taskGetSet("_coro", false,
                    self -> orNone(asTask(self).task().coro), null))
            .addValue("_log_destroy_pending", taskGetSet("_log_destroy_pending", true,
                    self -> PyBool.of(asTask(self).task().logDestroyPending),
                    (self, value) -> asTask(self).task().logDestroyPending = writeTruth(self, value)));

    static final Members FUTURE_ITER_MEMBERS = Members.of(PyType.ASYNC_FUTURE_ITER)
            .add("send", (self, args, kwNames) -> ((FutureIter) self).send(args, kwNames))
            .add("throw", (self, args, kwNames) -> ((FutureIter) self).throwInto(args, kwNames))
            .addNoArgument("close", self -> ((FutureIter) self).closeIter());

    // ------------------------------------------------------------------
    // Construction
    // ------------------------------------------------------------------

    static PyObject futureCalled(PyObject[] args, String[] kwNames) {
        if (Arguments.positional(args, kwNames) != 0) {
            throw Slots.typeError("Future() takes no positional arguments");
        }
        AsyncFuture future = new AsyncFuture();
        initFuture(future.fields, optionalKeyword(args, kwNames, "loop"));
        return future;
    }

    static PyObject taskCalled(PyObject[] args, String[] kwNames) {
        int positional = Arguments.positional(args, kwNames);
        PyObject coro = positional > 0 ? args[0] : optionalKeyword(args, kwNames, "coro");
        if (coro == null) {
            throw Slots.typeError("Task.__init__() missing 1 required positional argument: 'coro'");
        }
        AsyncTask task = new AsyncTask();
        initTask(task, coro,
                optionalKeyword(args, kwNames, "loop"),
                optionalKeyword(args, kwNames, "name"),
                optionalKeyword(args, kwNames, "context"),
                optionalTruth(optionalKeyword(args, kwNames, "eager_start")));
        return task;
    }

    static PyObject newFutureSubclass(PyType kind) {
        return new AsyncFuture.Subclass(kind);
    }

    static PyObject newTaskSubclass(PyType kind) {
        return new AsyncTaskSubclass(kind);
    }

    private static void initFuture(FutureFields f, PyObject loop) {
        PyObject target = loop == null ? PyNone.INSTANCE : loop;
        if (target == PyNone.INSTANCE) {
            target = getEventLoop();
        }
        f.loop = target;
        f.callback0 = null;
        f.context0 = null;
        f.callbacks = null;
        f.result = null;
        f.exception = null;
        f.exceptionTb = null;
        f.sourceTb = null;
        f.cancelMsg = null;
        f.cancelledExc = null;
        f.awaitedBy = null;
        f.awaitedByIsSet = false;
        f.state = STATE_PENDING;
        f.logTb = false;
        f.blocking = false;
        f.isTask = false;
        boolean debug = Slots.truth(invokeOn(target, "get_debug"));
        if (debug) {
            f.sourceTb = extractStack();
        }
        f.logTb = debug;
    }

    private static void initTask(
            TaskLike task, PyObject coro, PyObject loop, PyObject name, PyObject context,
            boolean eagerStart) {
        FutureFields f = task.future();
        TaskFields t = task.task();
        initFuture(f, loop);
        if (coro == null || !isCoroutine(coro)) {
            // The reference clears the flag before refusing, because a task that never held a
            // coroutine must not warn about being destroyed while pending.
            t.logDestroyPending = false;
            throw Slots.typeError("a coroutine was expected, got "
                    + (coro == null ? "None" : coro.repr()));
        }
        t.context = context == null || context == PyNone.INSTANCE
                ? PyContext.current().copy()
                : (PyContext) context;
        t.futWaiter = null;
        t.mustCancel = false;
        t.logDestroyPending = true;
        t.numCancelsRequested = 0;
        f.isTask = true;
        t.coro = coro;
        if (name == null || name == PyNone.INSTANCE) {
            t.name = PyInt.of(++taskNameCounter);
        } else {
            t.name = name instanceof PyStr ? name : PyStr.of(name.str());
        }
        if (eagerStart && Slots.truth(invokeOn(f.loop, "is_running"))) {
            eagerStart(task);
        } else {
            callStepSoon(task, null);
            registerTask(task.self());
        }
    }

    // ------------------------------------------------------------------
    // Future methods
    // ------------------------------------------------------------------

    private static PyObject futureResult(FutureFields f) {
        ensureInitialized(f);
        if (f.state == STATE_CANCELLED) {
            throw PyRaise.of(createCancelledError(f));
        }
        if (f.state != STATE_FINISHED) {
            throw PyRaise.of(invalidState("Result is not set."));
        }
        f.logTb = false;
        if (f.exception != null) {
            throw PyRaise.of(f.exception);
        }
        return orNone(f.result);
    }

    private static PyObject futureException(FutureFields f) {
        ensureInitialized(f);
        if (f.state == STATE_CANCELLED) {
            throw PyRaise.of(createCancelledError(f));
        }
        if (f.state != STATE_FINISHED) {
            throw PyRaise.of(invalidState("Exception is not set."));
        }
        if (f.exception != null) {
            f.logTb = false;
            return f.exception;
        }
        return PyNone.INSTANCE;
    }

    private static PyObject setResult(FutureFields f, PyObject result) {
        ensureAlive(f);
        if (f.state != STATE_PENDING) {
            throw PyRaise.of(invalidState("invalid state"));
        }
        f.result = result;
        f.state = STATE_FINISHED;
        scheduleCallbacks(f);
        return PyNone.INSTANCE;
    }

    private static PyObject setException(FutureFields f, PyObject exc) {
        if (f.state != STATE_PENDING) {
            throw PyRaise.of(invalidState("invalid state"));
        }
        PyObject value;
        if (exc instanceof PyType type && type.matches(ExceptionTypes.BASE_EXCEPTION)) {
            value = Constructors.instantiate(type, NO_ARGS, null);
        } else {
            value = exc;
        }
        if (!(value instanceof PyBaseException bean)) {
            throw Slots.typeError("invalid exception object");
        }
        if (bean.matches(ExceptionTypes.STOP_ITERATION)) {
            PyBaseException replacement = (PyBaseException) Slots.call(
                    ExceptionTypes.RUNTIME_ERROR,
                    new PyObject[]{PyStr.of(
                            "StopIteration interacts badly with generators and cannot be raised into a Future")},
                    NO_KEYWORDS);
            replacement.setCause(bean);
            replacement.setContext(bean);
            bean = replacement;
        }
        f.exception = bean;
        f.exceptionTb = bean.traceback();
        f.state = STATE_FINISHED;
        scheduleCallbacks(f);
        f.logTb = true;
        return PyNone.INSTANCE;
    }

    private static boolean cancelFuture(FutureFields f, PyObject msg) {
        f.logTb = false;
        if (f.state != STATE_PENDING) {
            return false;
        }
        f.state = STATE_CANCELLED;
        f.cancelMsg = msg;
        scheduleCallbacks(f);
        return true;
    }

    private static PyBaseException createCancelledError(FutureFields f) {
        if (f.cancelledExc != null) {
            PyBaseException stored = f.cancelledExc;
            f.cancelledExc = null;
            return stored;
        }
        PyType type = asyncioType("CancelledError");
        PyObject msg = f.cancelMsg;
        PyObject[] args = msg == null || msg == PyNone.INSTANCE ? NO_ARGS : new PyObject[]{msg};
        return (PyBaseException) Slots.call(type, args, NO_KEYWORDS);
    }

    // ------------------------------------------------------------------
    // Task methods
    // ------------------------------------------------------------------

    private static PyObject taskName(TaskLike task) {
        PyObject name = task.task().name;
        if (name == null) {
            return PyNone.INSTANCE;
        }
        if (name instanceof PyInt && name.getType() == PyType.INT) {
            return PyStr.of("Task-" + name.str());
        }
        return name;
    }

    private static boolean cancelTask(TaskLike task, PyObject msg) {
        TaskFields t = task.task();
        FutureFields f = task.future();
        f.logTb = false;
        if (f.state != STATE_PENDING) {
            return false;
        }
        t.numCancelsRequested++;
        if (t.futWaiter != null) {
            PyObject cancelled = invokeOn(t.futWaiter, "cancel", msg);
            if (Slots.truth(cancelled)) {
                return true;
            }
        }
        t.mustCancel = true;
        f.cancelMsg = msg;
        return true;
    }

    // ------------------------------------------------------------------
    // Callbacks
    // ------------------------------------------------------------------

    private static PyList callbackListCopy(FutureFields f) {
        ensureAlive(f);
        if (f.callback0 == null) {
            if (f.callbacks == null) {
                return null;
            }
            List<PyObject> copy = new ArrayList<>(f.callbacks.size());
            for (int i = 0; i < f.callbacks.size(); i++) {
                copy.add(f.callbacks.at(i));
            }
            return PyList.of(copy.toArray(PyObject[]::new));
        }
        List<PyObject> copy = new ArrayList<>();
        copy.add(PyTuple.of(f.callback0, orNone(f.context0)));
        if (f.callbacks != null) {
            for (int i = 0; i < f.callbacks.size(); i++) {
                copy.add(f.callbacks.at(i));
            }
        }
        return PyList.of(copy.toArray(PyObject[]::new));
    }

    private static PyObject addDoneCallback(FutureFields f, PyObject fn, PyObject context) {
        ensureAlive(f);
        if (f.state != STATE_PENDING) {
            callSoon(f.loop, fn, f.owner, context);
            return PyNone.INSTANCE;
        }
        if (f.callback0 == null && f.callbacks == null) {
            f.callback0 = fn;
            f.context0 = context;
            return PyNone.INSTANCE;
        }
        if (f.callbacks == null) {
            f.callbacks = PyList.of();
        }
        f.callbacks.add(PyTuple.of(fn, context));
        return PyNone.INSTANCE;
    }

    private static PyObject removeDoneCallback(FutureFields f, PyObject fn) {
        ensureAlive(f);
        List<PyObject> kept = new ArrayList<>();
        int removed = 0;
        if (f.callback0 != null) {
            if (Slots.truth(Slots.compare(CompareOp.EQ, f.callback0, fn))) {
                f.callback0 = null;
                f.context0 = null;
                removed++;
            } else {
                kept.add(PyTuple.of(f.callback0, orNone(f.context0)));
            }
        }
        if (f.callbacks != null) {
            for (int i = 0; i < f.callbacks.size(); i++) {
                PyTuple tuple = (PyTuple) f.callbacks.at(i);
                if (Slots.truth(Slots.compare(CompareOp.EQ, tuple.at(0), fn))) {
                    removed++;
                } else {
                    kept.add(tuple);
                }
            }
        }
        if (kept.isEmpty()) {
            f.callbacks = null;
        } else if (kept.size() == 1) {
            PyTuple only = (PyTuple) kept.get(0);
            f.callback0 = only.at(0);
            f.context0 = only.at(1);
            f.callbacks = null;
        } else {
            f.callbacks = PyList.of(kept.toArray(PyObject[]::new));
            f.callback0 = null;
            f.context0 = null;
        }
        return PyInt.of(removed);
    }

    private static void addDoneCallbackAs(FutureFields f, PyObject fn, PyObject context) {
        if (f.state != STATE_PENDING) {
            callSoon(f.loop, fn, f.owner, context);
            return;
        }
        if (f.callback0 == null && f.callbacks == null) {
            f.callback0 = fn;
            f.context0 = context;
            return;
        }
        if (f.callbacks == null) {
            f.callbacks = PyList.of();
        }
        f.callbacks.add(PyTuple.of(fn, context));
    }

    private static void scheduleCallbacks(FutureFields f) {
        PyList list = callbackListCopy(f);
        f.callbacks = null;
        f.callback0 = null;
        f.context0 = null;
        if (f.isTask) {
            unregisterTask(f.owner);
        }
        if (list == null) {
            return;
        }
        for (int i = 0; i < list.size(); i++) {
            PyTuple tuple = (PyTuple) list.at(i);
            callSoon(f.loop, tuple.at(0), f.owner, tuple.at(1));
        }
    }

    // ------------------------------------------------------------------
    // Driving a task
    // ------------------------------------------------------------------

    private static void callStepSoon(TaskLike task, PyBaseException exc) {
        PyObject argument = exc == null ? null : exc;
        PyNativeFunction wrapper = PyNativeFunction.method("TaskStepMethWrapper",
                (args, kwNames) -> {
                    PyBaseException raised = args.length > 0 && args[0] != PyNone.INSTANCE
                            ? (PyBaseException) args[0]
                            : null;
                    return taskStep(task, raised);
                });
        callSoon(task.future().loop, wrapper, argument, null);
    }

    private static PyObject taskStep(TaskLike task, PyBaseException exc) {
        PyObject loop = task.future().loop;
        enterTask(loop, task.self());
        PyObject result;
        try {
            result = taskStepImpl(task, exc);
        } catch (PyRaise failure) {
            leaveTask(loop, task.self());
            throw failure;
        }
        leaveTaskQuietly(loop, task.self());
        return result;
    }

    private static PyObject taskStepImpl(TaskLike task, PyBaseException exc) {
        FutureFields f = task.future();
        TaskFields t = task.task();
        if (f.state != STATE_PENDING) {
            throw PyRaise.of(invalidState("__step(): already done: " + f.owner.repr() + " "
                    + (exc == null ? PyNone.INSTANCE : exc).repr()));
        }
        if (t.mustCancel) {
            if (exc == null || !exc.matches(asyncioType("CancelledError"))) {
                exc = createCancelledError(f);
            }
            t.mustCancel = false;
        }
        t.futWaiter = null;
        if (t.coro == null) {
            throw Slots.runtimeError("uninitialized Task object");
        }
        PyObject result = null;
        PyBaseException thrown = null;
        boolean returned = false;
        try {
            if (exc == null) {
                result = invokeOn(t.coro, "send", PyNone.INSTANCE);
            } else {
                result = invokeOn(t.coro, "throw", exc);
            }
        } catch (PyRaise raised) {
            PyBaseException bean = raised.value();
            if (bean.matches(ExceptionTypes.STOP_ITERATION)) {
                PyObject value = bean.value();
                result = value == null ? PyNone.INSTANCE : value;
                returned = true;
            } else {
                thrown = bean;
            }
        }
        if (returned) {
            if (t.mustCancel) {
                t.mustCancel = false;
                cancelFuture(f, f.cancelMsg);
            } else {
                setResult(f, result);
            }
            return PyNone.INSTANCE;
        }
        if (thrown != null) {
            if (thrown.matches(asyncioType("CancelledError"))) {
                f.cancelledExc = thrown;
                cancelFuture(f, null);
                return PyNone.INSTANCE;
            }
            setException(f, thrown);
            if (thrown.matches(ExceptionTypes.KEYBOARD_INTERRUPT)
                    || thrown.matches(ExceptionTypes.SYSTEM_EXIT)) {
                throw PyRaise.reraise(thrown);
            }
            return PyNone.INSTANCE;
        }
        return handleYield(task, result);
    }

    private static PyObject handleYield(TaskLike task, PyObject result) {
        FutureFields f = task.future();
        TaskFields t = task.task();
        if (result == f.owner) {
            return errorSoon(task, "Task cannot await on itself: " + f.owner.repr());
        }
        FutureLike exact = asExactFuture(result);
        if (exact != null) {
            FutureFields w = exact.future();
            if (w.loop != f.loop) {
                return errorSoon(task, "Task " + f.owner.repr() + " got Future " + result.repr()
                        + " attached to a different loop");
            }
            if (!w.blocking) {
                return errorSoon(task, "yield was used instead of yield from in task "
                        + f.owner.repr() + " with " + result.repr());
            }
            addAwaitedBy(w, task);
            w.blocking = false;
            addDoneCallbackAs(w, wakeup(task), t.context);
            t.futWaiter = result;
            cancelWaiterIfNeeded(task);
            return PyNone.INSTANCE;
        }
        if (result == PyNone.INSTANCE) {
            callStepSoon(task, null);
            return result;
        }
        PyObject blocking = optionalAttr(result, "_asyncio_future_blocking");
        if (blocking != null && blocking != PyNone.INSTANCE) {
            if (futureLoop(result) != f.loop) {
                return errorSoon(task, "Task " + f.owner.repr() + " got Future " + result.repr()
                        + " attached to a different loop");
            }
            if (!Slots.truth(blocking)) {
                return errorSoon(task, "yield was used instead of yield from in task "
                        + f.owner.repr() + " with " + result.repr());
            }
            if (result instanceof FutureLike like) {
                addAwaitedBy(like.future(), task);
            }
            Slots.setAttr(result, "_asyncio_future_blocking", PyBool.FALSE);
            PyObject addCallback = Slots.getAttr(result, "add_done_callback");
            Slots.call(addCallback, new PyObject[]{wakeup(task), t.context},
                    PyTuple.of(PyStr.interned("context")));
            t.futWaiter = result;
            cancelWaiterIfNeeded(task);
            return PyNone.INSTANCE;
        }
        if (result instanceof PyGenerator) {
            return errorSoon(task, "yield was used instead of yield from for generator in task "
                    + f.owner.repr() + " with " + result.repr());
        }
        return errorSoon(task, "Task got bad yield: " + result.repr());
    }

    private static void cancelWaiterIfNeeded(TaskLike task) {
        TaskFields t = task.task();
        FutureFields f = task.future();
        if (!t.mustCancel) {
            return;
        }
        PyObject msg = f.cancelMsg == null ? PyNone.INSTANCE : f.cancelMsg;
        if (Slots.truth(invokeOn(t.futWaiter, "cancel", msg))) {
            t.mustCancel = false;
        }
    }

    private static PyObject wakeup(TaskLike task) {
        return PyNativeFunction.method("TaskWakeup", (args, kwNames) -> {
            PyObject future = args.length > 0 ? args[0] : PyNone.INSTANCE;
            if (future instanceof FutureLike like) {
                discardAwaitedBy(like.future(), task.self());
            } else if (future instanceof PyObject) {
                PyObject awaited = optionalAttr(future, "_asyncio_awaited_by");
                if (awaited != null) {
                    // A non-native future keeps its own bookkeeping; nothing to discard here.
                    discardAwaitedBy(fieldsOf(future), task.self());
                }
            }
            PyBaseException exc = null;
            try {
                invokeOn(future, "result");
            } catch (PyRaise raised) {
                exc = raised.value();
            }
            return taskStep(task, exc);
        });
    }

    private static PyObject errorSoon(TaskLike task, String message) {
        callStepSoon(task, Slots.runtimeError(message).value());
        return PyNone.INSTANCE;
    }

    private static void eagerStart(TaskLike task) {
        FutureFields f = task.future();
        PyObject loop = f.loop;
        PyObject previous = swapCurrentTask(loop, task.self());
        registerTask(task.self());
        PyContext context = (PyContext) task.task().context;
        PyContext.enterContext(context);
        PyObject result;
        try {
            result = taskStepImpl(task, null);
        } catch (PyRaise failure) {
            PyContext.exitContext(context);
            swapCurrentTask(loop, previous);
            throw failure;
        }
        PyContext.exitContext(context);
        swapCurrentTask(loop, previous);
        if (f.state != STATE_PENDING && task.task().coro != null) {
            task.task().coro = null;
        }
        return;
    }

    // ------------------------------------------------------------------
    // Registry
    // ------------------------------------------------------------------

    private static void registerTask(PyObject task) {
        TASKS.get().add(task);
    }

    private static void unregisterTask(PyObject task) {
        TASKS.get().remove(task);
    }

    private static void enterTask(PyObject loop, PyObject task) {
        Map<PyObject, PyObject> current = CURRENT_TASKS.get();
        PyObject previous = current.get(loop);
        if (previous != null && previous != task) {
            throw Slots.runtimeError("Cannot enter into task " + task.repr()
                    + " while another task " + previous.repr() + " is being executed.");
        }
        current.put(loop, task);
    }

    private static void leaveTask(PyObject loop, PyObject task) {
        Map<PyObject, PyObject> current = CURRENT_TASKS.get();
        PyObject previous = current.get(loop);
        if (previous != task) {
            throw Slots.runtimeError("Leaving task " + task.repr()
                    + " does not match the current task "
                    + (previous == null ? "None" : previous.repr()) + ".");
        }
        current.remove(loop);
    }

    private static void leaveTaskQuietly(PyObject loop, PyObject task) {
        CURRENT_TASKS.get().remove(loop, task);
    }

    private static PyObject swapCurrentTask(PyObject loop, PyObject task) {
        Map<PyObject, PyObject> current = CURRENT_TASKS.get();
        PyObject previous = current.get(loop);
        if (task == null) {
            current.remove(loop);
        } else {
            if (previous != null && previous != task) {
                throw Slots.runtimeError("Cannot enter into task " + task.repr()
                        + " while another task " + previous.repr() + " is being executed.");
            }
            current.put(loop, task);
        }
        return previous == null ? PyNone.INSTANCE : previous;
    }

    static PyObject currentTask(PyObject loop) {
        return CURRENT_TASKS.get().getOrDefault(loop, PyNone.INSTANCE);
    }

    static void setRunningLoop(PyObject loop) {
        RUNNING_LOOP.set(loop);
    }

    static PyObject runningLoop() {
        PyObject loop = RUNNING_LOOP.get();
        if (loop == PyNone.INSTANCE) {
            throw Slots.runtimeError("no running event loop");
        }
        return loop;
    }

    static PyObject allTasks(PyObject loop) {
        PySet answer = PySet.empty();
        for (PyObject task : new ArrayList<>(TASKS.get())) {
            if (task instanceof TaskLike nativeTask) {
                TaskFields t = nativeTask.task();
                FutureFields f = nativeTask.future();
                if (f.state == STATE_PENDING && f.loop == loop) {
                    answer.add(task);
                }
                continue;
            }
            if (Slots.truth(invokeOn(task, "done"))) {
                continue;
            }
            PyObject taskLoop = futureLoop(task);
            if (taskLoop == loop) {
                answer.add(task);
            }
        }
        return answer;
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private static PyGetSetDescriptor futureGetSet(
            String name, boolean writable, PyGetSetDescriptor.Getter getter,
            PyGetSetDescriptor.Setter setter) {
        return new PyGetSetDescriptor(
                PyType.ASYNC_FUTURE, name, null, getter, writable ? setter : null);
    }

    private static PyGetSetDescriptor taskGetSet(
            String name, boolean writable, PyGetSetDescriptor.Getter getter,
            PyGetSetDescriptor.Setter setter) {
        return new PyGetSetDescriptor(
                PyType.ASYNC_TASK, name, null, getter, writable ? setter : null);
    }

    private static void ensureAlive(FutureFields f) {
        if (f.loop == null) {
            throw Slots.runtimeError("uninitialized Future object");
        }
    }

    private static void ensureInitialized(FutureFields f) {
        if (f.loop == null) {
            throw PyRaise.of(invalidState("Future object is not initialized."));
        }
    }

    private static PyBaseException invalidState(String message) {
        return (PyBaseException) Slots.call(
                asyncioType("InvalidStateError"), new PyObject[]{PyStr.of(message)}, NO_KEYWORDS);
    }

    private static PyType asyncioType(String name) {
        return (PyType) Slots.getAttr(PyRuntime.importModule("asyncio.exceptions"), name);
    }

    private static PyObject getEventLoop() {
        PyObject loop = RUNNING_LOOP.get();
        if (loop != PyNone.INSTANCE) {
            return loop;
        }
        PyObject asyncio = PyRuntime.importModule("asyncio");
        PyObject policy = Slots.call(
                Slots.getAttr(asyncio, "get_event_loop_policy"), NO_ARGS, NO_KEYWORDS);
        return invokeOn(policy, "get_event_loop");
    }

    private static PyObject extractStack() {
        return Slots.call(
                Slots.getAttr(PyRuntime.importModule("traceback"), "extract_stack"),
                NO_ARGS, NO_KEYWORDS);
    }

    private static boolean isCoroutine(PyObject coro) {
        if (coro instanceof PyCoroutine) {
            return true;
        }
        PyObject module = PyRuntime.importModule("asyncio.coroutines");
        return Slots.truth(Slots.call(
                Slots.getAttr(module, "iscoroutine"), new PyObject[]{coro}, NO_KEYWORDS));
    }

    static FutureFields selfOf(PyObject value) {
        if (value instanceof FutureLike like) {
            return like.future();
        }
        throw Slots.typeError("descriptor does not apply to " + value.repr());
    }

    private static FutureFields fieldsOf(PyObject value) {
        return value instanceof FutureLike like ? like.future() : null;
    }

    private static TaskLike asTask(PyObject value) {
        if (value instanceof TaskLike task) {
            return task;
        }
        throw Slots.typeError("descriptor does not apply to " + value.repr());
    }

    private static FutureLike asExactFuture(PyObject value) {
        if (!(value instanceof FutureLike like)) {
            return null;
        }
        PyType type = value.getType();
        return type == PyType.ASYNC_FUTURE || type == PyType.ASYNC_TASK ? like : null;
    }

    private static PyObject futureLoop(PyObject value) {
        PyObject loop = optionalAttr(value, "_loop");
        if (loop == null) {
            PyObject getter = optionalAttr(value, "get_loop");
            if (getter != null) {
                loop = Slots.call(getter, NO_ARGS, NO_KEYWORDS);
            }
        }
        return loop == null ? getEventLoop() : loop;
    }

    /** {@code target.name(*arguments)} for a value of any type, built-in or Python. */
    private static PyObject invokeOn(PyObject target, String name, PyObject... arguments) {
        return Slots.call(Slots.getAttr(target, name), arguments, null);
    }

    private static PyObject optionalAttr(PyObject target, String name) {
        try {
            PyObject found = Slots.findAttr(target, name);
            return found == Slots.DECLINED ? null : found;
        } catch (PyRaise refusal) {
            if (!refusal.value().matches(ExceptionTypes.ATTRIBUTE_ERROR)) {
                throw refusal;
            }
            return null;
        }
    }

    private static PyObject optionalKeyword(PyObject[] args, String[] kwNames, String name) {
        if (kwNames == null) {
            return null;
        }
        int positional = Arguments.positional(args, kwNames);
        for (int i = 0; i < kwNames.length; i++) {
            if (name.equals(kwNames[i])) {
                return args[positional + i];
            }
        }
        return null;
    }

    private static boolean optionalTruth(PyObject value) {
        return value != null && Slots.truth(value);
    }

    private static void addAwaitedBy(FutureFields f, TaskLike task) {
        PyObject thing = task.self();
        if (f.awaitedBy == null) {
            f.awaitedBy = thing;
            f.awaitedByIsSet = false;
            return;
        }
        if (f.awaitedByIsSet && f.awaitedBy instanceof PySet set) {
            set.add(thing);
            return;
        }
        PySet set = PySet.empty();
        set.add(thing);
        set.add(f.awaitedBy);
        f.awaitedBy = set;
        f.awaitedByIsSet = true;
    }

    private static void discardAwaitedBy(FutureFields f, PyObject thing) {
        if (f == null || f.awaitedBy == null) {
            return;
        }
        if (f.awaitedBy == thing) {
            f.awaitedBy = null;
            f.awaitedByIsSet = false;
            return;
        }
        if (f.awaitedByIsSet && f.awaitedBy instanceof PySet set) {
            set.getItems().remove(thing);
        }
    }

    private static PyObject awaitedBy(FutureFields f) {
        if (f.awaitedBy == null) {
            return PyNone.INSTANCE;
        }
        Set<PyObject> items = new LinkedHashSet<>();
        if (f.awaitedByIsSet && f.awaitedBy instanceof PySet set) {
            items.addAll(set.getItems());
        } else {
            items.add(f.awaitedBy);
        }
        return new PySet(items, PyType.FROZENSET);
    }

    private static void callSoon(PyObject loop, PyObject callback, PyObject arg, PyObject context) {
        PyObject entry = Slots.getAttr(loop, "call_soon");
        if (context == null) {
            PyObject[] args = arg == null
                    ? new PyObject[]{callback}
                    : new PyObject[]{callback, arg};
            Slots.call(entry, args, NO_KEYWORDS);
            return;
        }
        PyObject[] args = arg == null
                ? new PyObject[]{callback, context}
                : new PyObject[]{callback, arg, context};
        Slots.call(entry, args, PyTuple.of(PyStr.interned("context")));
    }

    private static PyObject baseTasksCall(String function, PyObject... args) {
        PyObject module = PyRuntime.importModule("asyncio.base_tasks");
        return Slots.call(Slots.getAttr(module, function), args, NO_KEYWORDS);
    }

    private static String reprFuture(PyObject self) {
        PyObject module = PyRuntime.importModule("asyncio.base_futures");
        return Slots.call(Slots.getAttr(module, "_future_repr"),
                new PyObject[]{self}, NO_KEYWORDS).str();
    }

    private static String reprTask(PyObject self) {
        return baseTasksCall("_task_repr", self).str();
    }

    private static boolean writeLogTraceback(PyObject self, PyObject value) {
        if (value == null) {
            refuseDeletion(self, "_log_traceback");
        }
        if (Slots.truth(value)) {
            throw Slots.valueError("_log_traceback can only be set to False");
        }
        return false;
    }

    private static PyObject writeMessage(PyObject self, PyObject value) {
        if (value == null) {
            refuseDeletion(self, "_cancel_message");
        }
        return value;
    }

    private static boolean writeTruth(PyObject self, PyObject value) {
        if (value == null) {
            refuseDeletion(self, "_log_destroy_pending");
        }
        return Slots.truth(value);
    }

    /** The sentence every generated setter makes when handed {@code del obj.name}. */
    private static void refuseDeletion(PyObject self, String name) {
        throw Slots.attributeError("attribute '%s' of '%s' objects cannot be deleted",
                name, self.getType().filedName());
    }

    private static String stateName(int state) {
        return switch (state) {
            case STATE_PENDING -> "PENDING";
            case STATE_CANCELLED -> "CANCELLED";
            case STATE_FINISHED -> "FINISHED";
            default -> "UNKNOWN";
        };
    }

    private static PyObject orNone(PyObject value) {
        return value == null ? PyNone.INSTANCE : value;
    }
}
