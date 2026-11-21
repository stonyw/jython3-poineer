package org.python.core;

import java.util.ArrayDeque;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * {@code _queue.SimpleQueue}: an unbounded FIFO whose {@code put} never blocks.
 *
 * <p>The reference's queue is one lock and a linked list, and everything observable follows from
 * that: {@code put} cannot fail for want of room, {@code get} waits only when asked to, and
 * {@code qsize} is a snapshot rather than a promise. The storage here is an {@link ArrayDeque} under
 * a {@link ReentrantLock}; the wait is a {@link Condition} the producer signals, and a consumer that
 * has to wait gives the interpreter lock up before it touches the queue lock at all — otherwise the
 * producer could never run and the wait would be forever.
 *
 * <p>The two methods the C module parses with clinic keep clinic's refusals, because
 * {@code queue.SimpleQueue} hands them straight to a program: a missing {@code item} is
 * {@code put() missing required argument 'item' (pos 1)}, an unknown name is
 * {@code got an unexpected keyword argument}. {@code empty}/{@code qsize} are the {@code METH_NOARGS}
 * pair and name the type in their refusal, and {@code get_nowait} keeps the shorter clinic sentence.
 */
public class PySimpleQueue extends PyObject {

    private static final String PUT_DOC =
            "Put the item on the queue.\n"
                    + "\n"
                    + "The optional 'block' and 'timeout' arguments are ignored, as this\n"
                    + "method never blocks.  They are provided for compatibility with the\n"
                    + "Queue class.";
    private static final String PUT_NOWAIT_DOC =
            "Put an item into the queue without blocking.\n"
                    + "\n"
                    + "This is exactly equivalent to `put(item)` and is only provided\n"
                    + "for compatibility with the Queue class.";
    private static final String GET_DOC =
            "Remove and return an item from the queue.\n"
                    + "\n"
                    + "If optional args 'block' is true and 'timeout' is None (the\n"
                    + "default), block if necessary until an item is available.  If\n"
                    + "'timeout' is a non-negative number, it blocks at most 'timeout'\n"
                    + "seconds and raises the Empty exception if no item was available\n"
                    + "within that time.\n"
                    + "Otherwise ('block' is false), return an item if one is immediately\n"
                    + "available, else raise the Empty exception ('timeout' is ignored\n"
                    + "in that case).";
    private static final String GET_NOWAIT_DOC =
            "Remove and return an item from the queue without blocking.\n"
                    + "\n"
                    + "Only get an item if one is immediately available. Otherwise\n"
                    + "raise the Empty exception.";
    private static final String EMPTY_DOC =
            "Return True if the queue is empty, False otherwise (not reliable!).";
    private static final String QSIZE_DOC =
            "Return the approximate size of the queue (not reliable!).";

    private static final String[] PUT_PARAMETERS = {"item", "block", "timeout"};
    private static final String[] GET_PARAMETERS = {"block", "timeout"};

    private static final Members METHODS = Members.of(PyType.SIMPLE_QUEUE)
            .add("put", PUT_DOC, PySimpleQueue::putMethod)
            .add("put_nowait", PUT_NOWAIT_DOC, (self, args, kwNames) -> {
                PyObject[] values = Arguments.unpackKeywords(
                        "put_nowait", args, kwNames, new String[] {"item"}, 1, 1);
                return ((PySimpleQueue) self).offer(values[0]);
            })
            .add("get", GET_DOC, PySimpleQueue::getMethod)
            .add("get_nowait", GET_NOWAIT_DOC, (self, args, kwNames) -> {
                // clinic writes the defining-class parameter out of sight, so its refusal has no count.
                if (args.length > 0 || (kwNames != null && kwNames.length > 0)) {
                    throw Slots.typeError("get_nowait() takes no arguments");
                }
                return ((PySimpleQueue) self).getNowait();
            })
            .addNoArgument("empty", EMPTY_DOC, self -> PyBool.of(((PySimpleQueue) self).isEmpty()))
            .addNoArgument("qsize", QSIZE_DOC,
                    self -> PyInt.of(((PySimpleQueue) self).items.size()))
            .addValue("__doc__", PyType.SIMPLE_QUEUE.getAttr("__doc__"));

    /** The waiting items, oldest first; every access is under {@link #lock}. */
    private final ArrayDeque<PyObject> items = new ArrayDeque<>();

    private final ReentrantLock lock = new ReentrantLock();

    /** Signalled by every successful {@code put}. */
    private final Condition notEmpty = lock.newCondition();

    /** An empty queue of the base type. */
    PySimpleQueue() {
        this(PyType.SIMPLE_QUEUE);
    }

    PySimpleQueue(PyType kind) {
        super(kind);
    }

    /** {@code SimpleQueue()}: no arguments, before or after the class. */
    static PyObject called(PyObject[] args, String[] kwNames) {
        String[] names = kwNames == null ? new String[0] : kwNames;
        if (Arguments.positional(args, names) > 0) {
            throw Slots.typeError("SimpleQueue() takes no positional arguments");
        }
        if (names.length > 0) {
            throw Slots.typeError("SimpleQueue() takes no keyword arguments");
        }
        return new PySimpleQueue();
    }

    private static PyObject putMethod(PyObject self, PyObject[] args, String[] kwNames) {
        PyObject[] values =
                Arguments.unpackKeywords("put", args, kwNames, PUT_PARAMETERS, 1, 3);
        return ((PySimpleQueue) self).offer(values[0]);
    }

    private static PyObject getMethod(PyObject self, PyObject[] args, String[] kwNames) {
        PyObject[] values =
                Arguments.unpackKeywords("get", args, kwNames, GET_PARAMETERS, 0, 2);
        boolean block = values[0] == null || Slots.truth(values[0]);
        return ((PySimpleQueue) self).take(block, values[1]);
    }

    private PyObject offer(PyObject item) {
        lock.lock();
        try {
            items.addLast(item);
            notEmpty.signal();
        } finally {
            lock.unlock();
        }
        return PyNone.INSTANCE;
    }

    private PyObject getNowait() {
        lock.lock();
        try {
            PyObject item = items.pollFirst();
            if (item == null) {
                throw PyRaise.raise(ExceptionTypes.QUEUE_EMPTY);
            }
            return item;
        } finally {
            lock.unlock();
        }
    }

    private boolean isEmpty() {
        lock.lock();
        try {
            return items.isEmpty();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Take an item, waiting for one only when asked to.
     *
     * <p>Everything under the queue lock happens with the interpreter lock already given up, and the
     * queue lock is given back before the interpreter lock is taken again. That order is what keeps a
     * waiting consumer from deadlocking against a producer: a producer holds the interpreter lock and
     * then wants the queue lock, so the consumer must never hold the queue lock while it waits to be
     * scheduled again. {@link Condition#await} alone would not do — it re-acquires the queue lock
     * before returning, which is still inside the region where the interpreter lock is released.
     */
    private PyObject take(boolean block, PyObject timeout) {
        if (!block) {
            // The reference ignores `timeout` entirely once `block` is false, even a negative one.
            return getNowait();
        }
        // "No deadline" and "the deadline has passed" are different states, and `awaitNanos` reports the
        // second one as any value at or below zero — so the deadline is tracked by a flag, not by a
        // negative count that a timed-out wait would also produce.
        boolean timed = timeout != null && timeout != PyNone.INSTANCE;
        long nanos = timed ? waitingNanos(timeout) : 0;
        int holds = Gil.suspend();
        try {
            lock.lock();
            try {
                while (items.isEmpty()) {
                    if (!timed) {
                        notEmpty.awaitUninterruptibly();
                    } else {
                        if (nanos <= 0) {
                            throw PyRaise.raise(ExceptionTypes.QUEUE_EMPTY);
                        }
                        nanos = awaitingNanos(nanos);
                    }
                }
                return items.pollFirst();
            } finally {
                lock.unlock();
            }
        } finally {
            Gil.resume(holds);
        }
    }

    /** One timed wait, answering the time left; an interrupt counts as the wait having run out. */
    private long awaitingNanos(long nanos) {
        try {
            return notEmpty.awaitNanos(nanos);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return 0;
        }
    }

    /** The deadline in nanoseconds, rounded up the way {@code _PyTime_FromSecondsObject} does. */
    private static long waitingNanos(PyObject timeout) {
        double seconds;
        if (timeout instanceof PyFloat number) {
            seconds = number.getValue();
        } else if (timeout instanceof PyInt || timeout instanceof PyBool) {
            seconds = Numbers.asInteger(timeout).doubleValue();
        } else {
            throw Slots.typeError(
                    "'%s' object cannot be interpreted as an integer or float",
                    Slots.argumentName(timeout));
        }
        if (seconds < 0) {
            throw Slots.valueError("timeout must be non-negative");
        }
        double nanos = seconds * 1_000_000_000.0;
        return nanos >= Long.MAX_VALUE ? Long.MAX_VALUE : (long) Math.ceil(nanos);
    }

    @Override
    public String repr() {
        return "<_queue.SimpleQueue object at 0x"
                + Integer.toHexString(System.identityHashCode(this)) + ">";
    }
}
