package org.python.core;

/**
 * The {@code _queue} module: the accelerator {@code queue.SimpleQueue} is built on.
 *
 * <p>The reference module holds two names, {@code Empty} and {@code SimpleQueue}; {@code queue.py}
 * imports both, and the pure-Python {@code queue.Queue} family stays where it is. There is no
 * {@code __doc__} in the C module, so none is invented here.
 */
final class QueueModule {

    private QueueModule() {}

    static PyModule newModule() {
        PyModule module = new PyModule("_queue");
        PyRuntime.markBuiltIn(module, "_queue");
        module.set("Empty", ExceptionTypes.QUEUE_EMPTY);
        module.set("SimpleQueue", PyType.SIMPLE_QUEUE);
        return module;
    }
}
