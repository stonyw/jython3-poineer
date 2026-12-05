package org.python.core;

/**
 * What {@code agen.aclose()} and {@code agen.athrow(...)} answer: one awaitable class for both, as the
 * reference files attribution ({@code async_generator_athrow} is the type name of each).
 *
 * <p>{@code aclose} asks the body to exit and expects nothing back; a body that yields instead of
 * exiting is the reference's {@code async generator ignored GeneratorExit}. {@code athrow} throws its
 * arguments in at the parked yield and reports what the body answers — a yielded value as the
 * {@code StopIteration} an awaitable uses, the end of the body as {@code StopAsyncIteration}.
 */
final class PyAsyncGenAThrow extends PyIterator {

    private static final Members MEMBERS = Members.of(PyType.ASYNC_GENERATOR_ATHROW)
            .addOne("send", (self, argument) -> ((PyAsyncGenAThrow) self).send(argument))
            .add(
                    "throw",
                    (self, args, kwNames) -> {
                        Arguments.noKeywords("async_generator_athrow.throw()", kwNames);
                        Arguments.between("throw", args, kwNames, 1, 3);
                        return ((PyAsyncGenAThrow) self).throwAt(args);
                    })
            .addNoArgument("close", self -> ((PyAsyncGenAThrow) self).close())
            .addNoArgument("__await__", self -> self)
            // `async_gen_athrow_iternext`: like the asend object, this awaitable can be driven with
            // `next()` as well as stepped by an awaiting frame.
            .addNoArgument("__next__", self -> {
                PyAsyncGenAThrow step = (PyAsyncGenAThrow) self;
                PyObject yielded = step.nextOrNull();
                if (yielded != null) {
                    return yielded;
                }
                PyBaseException stop = step.exhaustion();
                throw stop == null
                        ? PyRaise.raise(ExceptionTypes.STOP_ITERATION)
                        : PyRaise.reraise(stop);
            });

    private final PyAsyncGenerator generator;

    /** The three arguments of {@code athrow}, or null for the {@code aclose} this type also serves. */
    private final PyObject[] arguments;

    /** {@code agt_state}: INIT until the first drive, ITER while the body is being resumed. */
    private boolean started;

    private boolean closed;

    /** The {@code StopIteration} the last step left set, kept for {@code next()}'s exhaustion. */
    private PyBaseException stopped;

    PyAsyncGenAThrow(PyAsyncGenerator generator, PyObject[] arguments) {
        super(PyType.ASYNC_GENERATOR_ATHROW);
        this.generator = generator;
        this.arguments = arguments;
    }

    @Override
    public PyObject getAttr(String attribute) {
        return Members.find(this, attribute);
    }

    @Override
    public PyObject nextOrNull() {
        try {
            return send(PyNone.INSTANCE);
        } catch (PyRaise ended) {
            if (ended.value().matches(ExceptionTypes.STOP_ITERATION)) {
                stopped = ended.value();
                return null;
            }
            throw ended;
        }
    }

    @Override
    public PyBaseException exhaustion() {
        return stopped;
    }

    /** {@code async_gen_athrow_send}: the body's answer, with the reference's refusals ahead of it. */
    PyObject send(PyObject argument) {
        if (closed) {
            throw reuse();
        }
        if (generator.isFinished()) {
            closed = true;
            throw PyRaise.raise(ExceptionTypes.STOP_ITERATION);
        }
        if (!started) {
            if (generator.isRunning()) {
                closed = true;
                throw alreadyRunning();
            }
            if (generator.isClosed()) {
                closed = true;
                throw PyRaise.raise(ExceptionTypes.STOP_ASYNC_ITERATION);
            }
            if (argument != PyNone.INSTANCE) {
                throw Slots.runtimeError("can't send non-None value to a just-started coroutine");
            }
            started = true;
            generator.setRunning(true);
            if (arguments == null) {
                generator.markClosed();
                return closeThrow();
            }
            return athrowThrow();
        }
        return arguments == null ? closeStep(argument) : athrowSend(argument);
    }

    /** {@code async_gen_athrow_throw}: a throw into the awaitable is a throw into the body. */
    PyObject throwAt(PyObject[] args) {
        if (closed) {
            throw reuse();
        }
        if (!started) {
            if (generator.isRunning()) {
                closed = true;
                throw alreadyRunning();
            }
            started = true;
            generator.setRunning(true);
        }
        PyObject type = args[0];
        PyObject value = args.length >= 2 ? args[1] : null;
        PyObject trace = args.length == 3 ? args[2] : null;
        PyObject yielded;
        try {
            yielded = generator.throwForAwait(type, value, trace);
        } catch (PyRaise escaped) {
            if (arguments != null) {
                generator.unwrapFailure(escaped);
                closed = true;
                throw escaped;
            }
            return closeFailure(escaped);
        }
        return arguments == null ? closeResult(yielded) : athrowResult(yielded);
    }

    /** {@code async_gen_athrow_close}: closing the awaitable asks the body to exit. */
    PyObject close() {
        if (closed) {
            return PyNone.INSTANCE;
        }
        try {
            throwAt(new PyObject[] {ExceptionTypes.GENERATOR_EXIT});
        } catch (PyRaise escaped) {
            if (escaped.value().matches(ExceptionTypes.STOP_ITERATION)
                    || escaped.value().matches(ExceptionTypes.STOP_ASYNC_ITERATION)
                    || escaped.value().matches(ExceptionTypes.GENERATOR_EXIT)) {
                return PyNone.INSTANCE;
            }
            throw escaped;
        }
        throw Slots.runtimeError("coroutine ignored GeneratorExit");
    }

    /** The {@code aclose} route's first drive: the exit thrown into the parked body. */
    private PyObject closeThrow() {
        PyObject yielded;
        try {
            yielded = generator.throwForAwait(ExceptionTypes.GENERATOR_EXIT, null, null);
        } catch (PyRaise escaped) {
            return closeFailure(escaped);
        }
        return closeResult(yielded);
    }

    /** The {@code aclose} route's later drives: a send that resumes the body's own cleanup. */
    private PyObject closeStep(PyObject argument) {
        PyObject yielded;
        try {
            yielded = generator.stepForAwait(argument);
        } catch (PyRaise escaped) {
            return closeFailure(escaped);
        }
        return closeResult(yielded);
    }

    /**
     * What an {@code aclose} step answered. A wrapped yield is the body refusing the exit; an unwrapped
     * one is a suspension inside the cleanup, which the awaiting loop has to keep driving.
     */
    private PyObject closeResult(PyObject yielded) {
        if (yielded == null) {
            generator.endOfBody();
            closed = true;
            throw PyRaise.raise(ExceptionTypes.STOP_ITERATION);
        }
        if (yielded instanceof PyAsyncGenWrapped) {
            generator.wrappedYield();
            closed = true;
            throw Slots.runtimeError("async generator ignored GeneratorExit");
        }
        return yielded;
    }

    /** The exits an {@code aclose} drive may end on are its success, not an error to pass on. */
    private PyObject closeFailure(PyRaise escaped) {
        generator.unwrapFailure(escaped);
        closed = true;
        if (escaped.value().matches(ExceptionTypes.STOP_ASYNC_ITERATION)
                || escaped.value().matches(ExceptionTypes.GENERATOR_EXIT)) {
            throw PyRaise.raise(ExceptionTypes.STOP_ITERATION);
        }
        throw escaped;
    }

    /** The {@code athrow} route's first drive. */
    private PyObject athrowThrow() {
        PyObject type = arguments[0];
        PyObject value = arguments.length >= 2 ? arguments[1] : null;
        PyObject trace = arguments.length == 3 ? arguments[2] : null;
        PyObject yielded;
        try {
            yielded = generator.throwForAwait(type, value, trace);
        } catch (PyRaise escaped) {
            generator.unwrapFailure(escaped);
            closed = true;
            throw escaped;
        }
        return athrowResult(yielded);
    }

    /** The {@code athrow} route's later drives. */
    private PyObject athrowSend(PyObject argument) {
        PyObject yielded;
        try {
            yielded = generator.stepForAwait(argument);
        } catch (PyRaise escaped) {
            generator.unwrapFailure(escaped);
            closed = true;
            throw escaped;
        }
        return athrowResult(yielded);
    }

    private PyObject athrowResult(PyObject yielded) {
        if (yielded == null) {
            generator.endOfBody();
            closed = true;
            throw PyRaise.raise(ExceptionTypes.STOP_ASYNC_ITERATION);
        }
        if (!(yielded instanceof PyAsyncGenWrapped wrapped)) {
            return yielded;
        }
        generator.wrappedYield();
        stopped =
                (PyBaseException)
                        Slots.call(
                                ExceptionTypes.STOP_ITERATION,
                                new PyObject[] {wrapped.value},
                                null);
        closed = true;
        throw PyRaise.reraise(stopped);
    }

    private PyRaise reuse() {
        return Slots.runtimeError("cannot reuse already awaited aclose()/athrow()");
    }

    private PyRaise alreadyRunning() {
        return Slots.runtimeError(
                (arguments == null ? "aclose()" : "athrow()")
                        + ": asynchronous generator is already running");
    }

    @Override
    public long hash() {
        return System.identityHashCode(this);
    }
}
