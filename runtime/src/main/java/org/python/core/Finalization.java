package org.python.core;

import java.lang.ref.PhantomReference;
import java.lang.ref.ReferenceQueue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The release of resources CPython gets from reference counting, and a JVM can only get from
 * collection.
 *
 * <p>A file descriptor, a socket channel and the native handle behind them belong to the operating
 * system, not to the Java heap. CPython closes each one in the deallocator of the object that owns
 * it, so a program that drops the last reference sees the resource go at that instant — which is
 * what makes a server see EOF when its client forgets {@code close()}, and what a test that counts
 * open descriptors relies on. A JVM object has no deallocator, so the only moment this runtime can
 * observe is the collection that makes the object phantom reachable.
 *
 * <p>Registering a guard is deliberately narrower than running Python's {@code __del__}: the
 * cleanup action may not keep the object alive and may not run Python code. It is a plain
 * {@link Runnable} that closes the resource the object owned, captured separately from the object
 * itself. That is what makes the guard safe to run on the reaper thread, where no interpreter lock
 * is held and no frame can be entered.
 *
 * <p>The guard runs as soon as the JVM collects its owner, and {@link #drainDeaths()} runs any that
 * the collection made due at the point {@code gc.collect()} returns. A program that is blocked
 * waiting for a peer that must see a closed resource asks for a collection before it settles into
 * the wait; see {@link #collect()}.
 */
final class Finalization {

    private Finalization() {
    }

    /**
     * One registered cleanup, returned so that an explicit {@code close()} can cancel it.
     *
     * <p>A cancelled guard is never run, which is how {@code close()} and {@code detach()} keep a
     * descriptor they handed over from being closed again by a later collection.
     */
    static final class Registration {

        private final Resource resource;

        private Registration(Resource resource) {
            this.resource = resource;
        }

        /** Retire this guard without running it. Safe to call more than once. */
        void cancel() {
            resource.cancel();
        }
    }

    /** The collected owners whose guards have not run yet. */
    private static final ReferenceQueue<PyObject> QUEUE = new ReferenceQueue<>();

    /**
     * The guards the program has not collected yet.
     *
     * <p>A {@link PhantomReference} is not enqueued unless it is itself reachable, so this set is
     * what keeps each guard alive until the JVM decides the owner is gone. It holds the guards, not
     * their owners; a phantom reference never keeps its referent alive.
     */
    private static final Set<Resource> LIVE = ConcurrentHashMap.newKeySet();

    private static final AtomicBoolean REAPER_STARTED = new AtomicBoolean();

    /** When {@link #collect()} last ran, as {@link System#nanoTime()}; zero means never. */
    private static final AtomicLong LAST_COLLECT = new AtomicLong();

    /**
     * How long one collection serves every wait that asks for one.
     *
     * <p>Locks are acquired all over the interpreter, so without a cooldown a program with any
     * long-lived open file would run a full collection on every wait longer than 20 ms. A hundred
     * milliseconds keeps the liveness fix while bounding the cost; a waiter that arrives inside the
     * window simply asks again on its next slice.
     */
    private static final long COLLECT_COOLDOWN_NANOS = 100_000_000L;

    /**
     * Guard {@code owner} with a cleanup that runs once the JVM collects it.
     *
     * <p>{@code cleanup} must not reference {@code owner} — directly, through a bound method or
     * through a closure over {@code this}. A cleanup that did would keep the owner reachable and
     * the guard would never fire, which is the failure mode this whole class exists to avoid. The
     * resource to close is captured on its own, before the guard is made.
     */
    static Registration register(PyObject owner, Runnable cleanup) {
        Resource resource = new Resource(owner, cleanup);
        LIVE.add(resource);
        startReaper();
        return new Registration(resource);
    }

    /** Whether any guard is still waiting for its owner to be collected. */
    static boolean hasLive() {
        return !LIVE.isEmpty();
    }

    /**
     * Run the guards of the owners Java has collected since the last call.
     *
     * <p>Called after the {@code System.gc()} that {@code gc.collect()} issues: a program that asks
     * for a collection expects a dropped descriptor to be closed by the time the call returns, the
     * same way it expects a weak reference to answer {@code None}. The reaper may already have run
     * some of them, so each guard claims its work atomically and a second run is a no-op.
     */
    static void drainDeaths() {
        for (Resource resource; (resource = (Resource) QUEUE.poll()) != null; ) {
            resource.run();
        }
    }

    /**
     * Ask the JVM for a collection, then run the guards it made due.
     *
     * <p>Used before a thread settles into an unbounded wait. A worker that has blocked on a socket
     * or a pipe cannot make progress, so it allocates nothing and the JVM has no reason to collect;
     * the object whose guard would close the socket may then never be collected and the wait never
     * ends. One explicit collection at that boundary is what turns the deadlock into the same
     * answer CPython's reference counting would have given. It is only asked for when a guard is
     * still live, so a program with no such resource pays nothing.
     *
     * @return whether the request is satisfied — run now, or nothing to run. False means another
     *     wait collected within {@link #COLLECT_COOLDOWN_NANOS}; the caller should ask again.
     */
    static boolean collect() {
        if (!hasLive()) {
            return true;
        }
        long now = System.nanoTime();
        long last = LAST_COLLECT.get();
        if (last != 0 && now - last < COLLECT_COOLDOWN_NANOS) {
            return false;
        }
        if (!LAST_COLLECT.compareAndSet(last, now)) {
            return false;
        }
        System.gc();
        drainDeaths();
        return true;
    }

    /** Start the one daemon thread that turns collection into cleanup as it happens. */
    private static void startReaper() {
        if (!REAPER_STARTED.compareAndSet(false, true)) {
            return;
        }
        Thread reaper = new Thread(Finalization::reap, "jy3-resource-reaper");
        reaper.setDaemon(true);
        reaper.start();
    }

    private static void reap() {
        while (true) {
            try {
                ((Resource) QUEUE.remove()).run();
            } catch (InterruptedException interrupted) {
                return;
            } catch (Throwable ignored) {
                // A cleanup that failed has nobody to tell: the object it belonged to is gone.
            }
        }
    }

    private static final class Resource extends PhantomReference<PyObject> implements Runnable {

        private final Runnable cleanup;

        /** Whether this guard has been run or cancelled; exactly one of the two may happen. */
        private final AtomicBoolean claimed = new AtomicBoolean();

        Resource(PyObject owner, Runnable cleanup) {
            super(owner, QUEUE);
            this.cleanup = cleanup;
        }

        @Override
        public void run() {
            if (!claimed.compareAndSet(false, true)) {
                return;
            }
            LIVE.remove(this);
            clear();
            try {
                cleanup.run();
            } catch (Throwable ignored) {
                // See reap(): the owner is gone, so there is no object to report against.
            }
        }

        void cancel() {
            if (claimed.compareAndSet(false, true)) {
                LIVE.remove(this);
                clear();
            }
        }
    }
}
