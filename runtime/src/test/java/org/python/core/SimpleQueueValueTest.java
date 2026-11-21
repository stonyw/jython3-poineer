package org.python.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/**
 * {@code _queue.SimpleQueue}: the queue {@code queue.SimpleQueue} is built on.
 *
 * <p>What the C module promises is narrow and worth pinning here: {@code put} never blocks and ignores
 * its two optional arguments, {@code get} waits only when asked to, and the order is the order things
 * went in. The last test covers the reason the wait is written the way it is — a consumer that keeps
 * the queue lock while it waits for the interpreter lock deadlocks against a producer that holds the
 * interpreter lock and wants the queue lock.
 */
class SimpleQueueValueTest {

    private static PyObject call(PyObject self, String name, PyObject... args) {
        return Slots.call(Slots.getAttr(self, name), args, null);
    }

    private static PyObject callKw(PyObject self, String name, PyObject value, String keyword) {
        return Slots.call(
                Slots.getAttr(self, name),
                new PyObject[] {value},
                PyTuple.of(PyStr.interned(keyword)));
    }

    @Test
    void putAndGetKeepTheOrderThingsWentIn() {
        PyObject queue = new PySimpleQueue();

        call(queue, "put", PyInt.of(1));
        call(queue, "put_nowait", PyInt.of(2));
        // The two optional arguments are accepted and ignored, exactly as the C module documents.
        call(queue, "put", PyInt.of(3), PyBool.FALSE, PyInt.of(0));

        assertThat(call(queue, "qsize")).isEqualTo(PyInt.of(3));
        assertThat(call(queue, "empty")).isSameAs(PyBool.FALSE);
        assertThat(call(queue, "get")).isEqualTo(PyInt.of(1));
        assertThat(call(queue, "get_nowait")).isEqualTo(PyInt.of(2));
        assertThat(callKw(queue, "get", PyBool.FALSE, "block")).isEqualTo(PyInt.of(3));
        assertThat(call(queue, "empty")).isSameAs(PyBool.TRUE);
        assertThat(call(queue, "qsize")).isEqualTo(PyInt.of(0));
    }

    @Test
    void theNonBlockingCallsRaiseEmpty() {
        PyObject queue = new PySimpleQueue();

        assertThatThrownBy(() -> call(queue, "get_nowait"))
                .isInstanceOfSatisfying(
                        PyRaise.class,
                        raised -> assertThat(raised.value().exceptionType())
                                .isSameAs(ExceptionTypes.QUEUE_EMPTY));
        assertThatThrownBy(() -> callKw(queue, "get", PyBool.FALSE, "block"))
                .isInstanceOfSatisfying(
                        PyRaise.class,
                        raised -> assertThat(raised.value().exceptionType())
                                .isSameAs(ExceptionTypes.QUEUE_EMPTY));
        // A deadline that has already passed is the same answer, not a wait.
        assertThatThrownBy(() -> callKw(queue, "get", PyInt.of(0), "timeout"))
                .isInstanceOfSatisfying(
                        PyRaise.class,
                        raised -> assertThat(raised.value().exceptionType())
                                .isSameAs(ExceptionTypes.QUEUE_EMPTY));
    }

    @Test
    void aTimedGetGivesUpWhenTheDeadlinePasses() {
        PyObject queue = new PySimpleQueue();
        long start = System.nanoTime();

        assertThatThrownBy(() -> callKw(queue, "get", PyFloat.of(0.1), "timeout"))
                .isInstanceOfSatisfying(
                        PyRaise.class,
                        raised -> assertThat(raised.value().exceptionType())
                                .isSameAs(ExceptionTypes.QUEUE_EMPTY));
        // `Condition.awaitNanos` reports a timeout as any value at or below zero, so the loop must not
        // read a negative remainder as "there was no deadline" and wait again forever.
        assertThat((System.nanoTime() - start) / 1_000_000L).isBetween(50L, 5_000L);
    }

    @Test
    void putNamesTheItemItDidNotGet() {
        PyObject queue = new PySimpleQueue();

        assertThatThrownBy(() -> call(queue, "put"))
                .isInstanceOfSatisfying(
                        PyRaise.class,
                        raised -> assertThat(raised.getMessage())
                                .isEqualTo("TypeError: put() missing required argument 'item' (pos 1)"));
        // An unknown name does not stand in for the item: clinic checks the required positional
        // argument before it looks at what else was passed.
        assertThatThrownBy(() -> callKw(queue, "put", PyInt.of(1), "x"))
                .isInstanceOfSatisfying(
                        PyRaise.class,
                        raised -> assertThat(raised.getMessage())
                                .isEqualTo("TypeError: put() missing required argument 'item' (pos 1)"));
    }

    @Test
    void aWaitingConsumerDoesNotHoldTheLockAProducerNeeds() throws Exception {
        PyObject queue = new PySimpleQueue();
        Gil.threadStarted();
        try {
            Thread producer = new Thread(() -> {
                // A Python thread arrives holding the interpreter lock, and `put` then wants the queue
                // lock — the order that a consumer must not invert.
                Gil.enter();
                try {
                    Thread.sleep(50);
                    call(queue, "put", PyInt.of(7));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } finally {
                    Gil.exit();
                }
            });
            producer.start();
            Gil.enter();
            try {
                assertThat(callKw(queue, "get", PyFloat.of(5.0), "timeout")).isEqualTo(PyInt.of(7));
            } finally {
                Gil.exit();
            }
            producer.join(5_000);
            assertThat(producer.isAlive()).isFalse();
        } finally {
            Gil.threadFinished();
        }
    }
}
