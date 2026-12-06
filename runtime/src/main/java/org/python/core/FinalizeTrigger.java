package org.python.core;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;

/**
 * The experiment D1 of PLAN.md §13: a Jython 2-style trigger that gives a Python value with a
 * {@code __del__} a chance to run it when the JVM collects the pair.
 *
 * <p>{@link Finalization} cannot do this. Its guards are {@link java.lang.ref.PhantomReference}s,
 * which are cleared before their referent can be read, so they can only hold a resource captured
 * beside the object. A {@code __del__} needs the object itself — {@code self} — and the one JVM
 * mechanism that hands it back is {@link Object#finalize()}. Each value whose class declares
 * {@code __del__} therefore owns one trigger; the trigger holds the value, the value holds the
 * trigger, and nothing else keeps either alive. The pair becomes unreachable together, the JVM
 * finalizes the trigger, and the trigger calls {@code __del__} on the value it still holds.
 *
 * <p>Finalization is not a promise. JDK 18 marked it for removal (JEP 421) and a launcher may run
 * with {@code --finalization=disabled}; the trigger then never fires. Everything here is bounded so
 * that the disabled case degrades to "no determinism" rather than a hang: {@link #awaitDeaths()}
 * waits at most {@link #WAIT_NANOS}, and a collection that finds no trigger still returns.
 *
 * <p>A {@code __del__} that raises is reported through {@code sys.unraisablehook}, the same place
 * CPython's deallocator reports it. The finalizer thread must not let the exception escape, because
 * the JVM would print it to a stream the program cannot capture.
 */
final class FinalizeTrigger {

    /**
     * How long {@code gc.collect()} lets this round's finalizers run before returning anyway.
     *
     * <p>Finalizers are run by the JVM's own thread, typically within a millisecond of the
     * {@code System.gc()} that made the pair unreachable. The bound is what keeps a blocked
     * {@code __del__} — or a JVM told not to finalize at all — from stopping the caller.
     */
    private static final long WAIT_NANOS = 25_000_000L;

    /**
     * Once one death has run, how long to wait for another before deciding this round is over.
     *
     * <p>A cycle of values with {@code __del__} is finalized one object at a time; without this the
     * first completion would look like the end of the round and a later member would run after
     * {@code collect()} had already returned.
     */
    private static final long QUIET_NANOS = 2_000_000L;

    /** How often the wait looks at the counters; short enough not to add visible latency. */
    private static final long POLL_NANOS = 200_000L;

    /** Triggers whose owner has not been finalized yet, so a collection may still have work. */
    private static final AtomicInteger LIVE = new AtomicInteger();

    /** Triggers whose {@code __del__} has finished, successfully or not. */
    private static final AtomicLong COMPLETED = new AtomicLong();

    /** Set on the JVM's finalizer thread so a {@code __del__} that calls {@code gc.collect()} cannot wait on itself. */
    private static final ThreadLocal<boolean[]> ON_FINALIZER_THREAD = ThreadLocal.withInitial(() -> new boolean[1]);

    private PyObject owner;

    private final AtomicBoolean claimed = new AtomicBoolean();

    private FinalizeTrigger(PyObject owner) {
        this.owner = owner;
    }

    /**
     * Whether a value of this type needs a trigger, which is whether its type declares a
     * {@code __del__} a Python class wrote.
     *
     * <p>The check is made when the value is created, as CPython's type slots are fixed when the
     * type is modified. Assigning {@code C.__del__} after an instance was built therefore leaves
     * that instance without a trigger; that gap is part of the experiment's measured result.
     */
    static boolean needed(PyType type) {
        return type instanceof PyClass && Specials.lookUp(type, "__del__") != null;
    }

    /** Attach a trigger to {@code owner}, which must be a value of a type {@link #needed} accepts. */
    static FinalizeTrigger attach(PyObject owner) {
        FinalizeTrigger trigger = new FinalizeTrigger(owner);
        LIVE.incrementAndGet();
        return trigger;
    }

    /** Whether any trigger is still waiting for the JVM. */
    static boolean hasLive() {
        return LIVE.get() > 0;
    }

    /**
     * Whether this thread is running a {@code __del__} the JVM handed to a trigger.
     *
     * <p>{@code gc.collect()} asks a different question when it is re-entered from a deallocator:
     * the weak-reference and resource promises belong to the Python thread that asked, and must not
     * be replayed on the JVM's finalizer thread for a program that merely called {@code collect()}
     * from a {@code __del__}.
     */
    static boolean onFinalizerThread() {
        return ON_FINALIZER_THREAD.get()[0];
    }

    /**
     * Let this round's finalizers run, for at most {@link #WAIT_NANOS}.
     *
     * <p>The interpreter lock is given up for the wait. A finalizer thread that calls Python code
     * takes that lock, so holding it here would be a standoff: the caller waits for a completion
     * that can only happen once the caller lets go. This is the same hand-over a blocking wait
     * makes, and the lock is retaken before the caller returns to Python.
     */
    static void awaitDeaths() {
        if (!hasLive() || ON_FINALIZER_THREAD.get()[0]) {
            return;
        }
        int holds = Gil.suspend();
        try {
            long deadline = System.nanoTime() + WAIT_NANOS;
            long completed = COMPLETED.get();
            long quietSince = 0;
            while (true) {
                long now = System.nanoTime();
                if (LIVE.get() == 0) {
                    return;
                }
                long after = COMPLETED.get();
                if (after != completed) {
                    completed = after;
                    quietSince = now;
                } else if (quietSince != 0 && now - quietSince >= QUIET_NANOS) {
                    return;
                }
                if (now - deadline >= 0) {
                    return;
                }
                LockSupport.parkNanos(POLL_NANOS);
            }
        } finally {
            Gil.resume(holds);
        }
    }

    /**
     * Run {@code __del__} for a value the JVM has decided is unreachable.
     *
     * <p>Also reachable from an explicit shutdown drain, so the work is claimed exactly once. The
     * owner reference is dropped before Python runs: a {@code __del__} that resurrects {@code self}
     * keeps the value, and this trigger will never call it a second time.
     */
    private void fire() {
        if (!claimed.compareAndSet(false, true)) {
            return;
        }
        PyObject target = owner;
        owner = null;
        boolean previous = ON_FINALIZER_THREAD.get()[0];
        ON_FINALIZER_THREAD.get()[0] = true;
        Gil.enter();
        try {
            if (target != null) {
                callDeallocator(target);
            }
        } finally {
            Gil.exit();
            ON_FINALIZER_THREAD.get()[0] = previous;
            LIVE.decrementAndGet();
            COMPLETED.incrementAndGet();
        }
    }

    /**
     * {@code tp_finalize} for a value written in Python: call its class's {@code __del__}.
     *
     * <p>An exception is unraisable — the object is already gone and there is no frame to catch it
     * — and is reported with the reference's wording so {@code support.catch_unraisable_exception}
     * sees the same record. A hook that itself explodes must not escape onto the finalizer thread,
     * so every throwable is contained here.
     */
    private static void callDeallocator(PyObject target) {
        PyObject deallocator = Specials.lookUp(target.getType(), "__del__");
        if (deallocator == null) {
            return;
        }
        try {
            Specials.invoke(target, "__del__");
        } catch (PyRaise raised) {
            try {
                Unraisable.report(
                        target,
                        "Exception ignored while calling deallocator " + Slots.repr(deallocator),
                        raised.value());
            } catch (Throwable ignored) {
                // The report is the last thing this value has to say; a failing hook has no frame.
            }
        } catch (Throwable ignored) {
            // A Java failure inside a Python deallocator is in the same position as a Python one.
        }
    }

    @Override
    @SuppressWarnings("removal")
    protected void finalize() {
        fire();
    }
}
