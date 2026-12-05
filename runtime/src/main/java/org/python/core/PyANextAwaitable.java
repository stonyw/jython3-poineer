package org.python.core;

/**
 * What {@code anext(aiterator, default)} answers: the awaitable that steps the iterator once and
 * reports {@code default} when the step ends the iteration.
 *
 * <p>The reference keeps the two-argument form's default in an awaitable of its own rather than in a
 * coroutine, and the object is its own iterator: {@code next(x)} steps it like {@code send(None)},
 * and {@code x.__await__()} is {@code x}. The one-argument form has no default to keep, so it answers
 * the {@code __anext__()} result itself; this type is only ever built by the two-argument form.
 *
 * <p>A step that ends the iteration is the inner awaitable's {@code StopAsyncIteration}, and the
 * reference turns that into {@code StopIteration(default)} — the value goes in the stopping exception,
 * which is what both {@code send} and {@code next} then report, while any other failure is passed
 * through untouched.
 */
final class PyANextAwaitable extends PyIterator {

    private static final Members MEMBERS = Members.of(PyType.ANEXT_AWAITABLE)
            .addOne("send", (self, argument) -> ((PyANextAwaitable) self).step(argument))
            .add(
                    "throw",
                    (self, args, kwNames) -> {
                        Arguments.noKeywords("anext_awaitable.throw()", kwNames);
                        Arguments.between("throw", args, kwNames, 1, 3);
                        return ((PyANextAwaitable) self).throwInto(args);
                    })
            .addNoArgument("close", self -> ((PyANextAwaitable) self).closeInner())
            .addNoArgument("__await__", self -> self);

    /** What {@code __anext__()} answered: the awaitable each step drives. */
    private final PyObject awaitable;

    /** The value the two-argument form gave for an iteration that ends. */
    private final PyObject fallback;

    /** The {@code StopIteration} the last step left set, kept for {@code next()}'s exhaustion. */
    private PyBaseException stopped;

    PyANextAwaitable(PyObject awaitable, PyObject fallback) {
        super(PyType.ANEXT_AWAITABLE);
        this.awaitable = awaitable;
        this.fallback = fallback;
    }

    @Override
    public PyObject getAttr(String attribute) {
        return Members.find(this, attribute);
    }

    @Override
    public PyObject nextOrNull() {
        try {
            return step(PyNone.INSTANCE);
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

    /** {@code anextawaitable_iternext}'s body, shared by {@code send}: one step of the inner awaitable. */
    private PyObject step(PyObject value) {
        PyObject drive = Interpreter.awaitable(awaitable, 0);
        try {
            return Slots.call(Slots.getAttr(drive, "send"), new PyObject[] {value}, null);
        } catch (PyRaise ended) {
            return finished(ended);
        }
    }

    private PyObject throwInto(PyObject[] arguments) {
        PyObject drive = Interpreter.awaitable(awaitable, 0);
        try {
            return Slots.call(Slots.getAttr(drive, "throw"), arguments, null);
        } catch (PyRaise ended) {
            return finished(ended);
        }
    }

    private PyObject closeInner() {
        PyObject drive = Interpreter.awaitable(awaitable, 0);
        return Slots.call(Slots.getAttr(drive, "close"), new PyObject[0], null);
    }

    /** The end of the iteration becomes {@code StopIteration(default)}; everything else passes on. */
    private PyObject finished(PyRaise escaped) {
        if (!escaped.value().matches(ExceptionTypes.STOP_ASYNC_ITERATION)) {
            throw escaped;
        }
        // The class, not `PyRaise.raise`, because `StopIteration.__init__` is what puts the candidate
        // value in the field `SEND` reads back when the delegation ends.
        PyBaseException stop =
                (PyBaseException)
                        Slots.call(
                                ExceptionTypes.STOP_ITERATION,
                                new PyObject[] {fallback},
                                null);
        throw PyRaise.reraise(stop);
    }

    @Override
    public long hash() {
        return System.identityHashCode(this);
    }
}
