package org.python.core;

/**
 * {@code posix.times_result}: the five values {@code os.times()} answers with.
 *
 * <p>It is a struct sequence of five floats — the visible items and the fields are the same five, so
 * {@code n_unnamed_fields} is 0 and {@code __replace__} is supported. The JVM cannot read the
 * process's own accounting, so {@code user} and {@code system} are the CPU time the process has used
 * as the JVM reports it and the two child times are 0.0; {@code elapsed} is the wall clock, which is
 * the same instant macOS puts in that field.
 */
final class PyTimesResult extends PyStructSeq {

    /** The names the five items are filed under, in item order. */
    static final String[] FIELDS = {
        "user", "system", "children_user", "children_system", "elapsed"
    };

    private static final Members METHODS = Members.of(PyType.TIMES_RESULT)
            .addNoArgument("__reduce__", PyTimesResult::reduced)
            .add("__replace__",
                    "Return a copy of the structure with new values for the specified fields.",
                    PyTimesResult::replaced)
            .addField("user", "user time")
            .addField("system", "system time")
            .addField("children_user", "user time of children")
            .addField("children_system", "system time of children")
            .addField("elapsed", "elapsed time since an arbitrary point in the past")
            .addValue("__doc__", PyType.TIMES_RESULT.getAttr("__doc__"))
            .addValue("n_sequence_fields", PyInt.of(FIELDS.length))
            .addValue("n_fields", PyInt.of(FIELDS.length))
            .addValue("n_unnamed_fields", PyInt.of(0))
            .addValue("__match_args__", matchArguments());

    private PyTimesResult(PyObject[] items) {
        super(items, PyType.TIMES_RESULT, FIELDS);
    }

    /** {@code os.times()}: five floats, all from the JVM's own clock. */
    static PyTimesResult current() {
        double user = 0.0;
        double system = 0.0;
        try {
            java.lang.management.OperatingSystemMXBean bean =
                    java.lang.management.ManagementFactory.getOperatingSystemMXBean();
            if (bean instanceof com.sun.management.OperatingSystemMXBean extended) {
                long nanos = extended.getProcessCpuTime();
                if (nanos > 0) {
                    user = nanos / 1_000_000_000.0;
                }
            }
        } catch (RuntimeException unavailable) {
            // The extended bean is optional; zeros are the answer the reference gives where it cannot
            // read the accounting either.
        }
        return new PyTimesResult(new PyObject[] {
            PyFloat.of(user), PyFloat.of(system), PyFloat.of(0.0), PyFloat.of(0.0),
            PyFloat.of(System.currentTimeMillis() / 1000.0),
        });
    }

    private static PyTuple matchArguments() {
        PyObject[] names = new PyObject[FIELDS.length];
        for (int i = 0; i < names.length; i++) {
            names[i] = PyStr.interned(FIELDS[i]);
        }
        return PyTuple.of(names);
    }

    /** {@code __reduce__}: {@code (cls, (tuple, {}))}, the empty dictionary included. */
    private static PyObject reduced(PyObject self) {
        return PyTuple.of(self.getType(),
                PyTuple.of(PyTuple.of(((PyTuple) self).elements()), PyDict.empty()));
    }

    /** {@code __replace__(**changes)}: a copy with the named fields swapped for the values given. */
    private static PyObject replaced(PyObject self, PyObject[] args, String[] kwNames) {
        if (Arguments.positional(args, kwNames) > 0) {
            throw Slots.typeError("__replace__() takes no positional arguments");
        }
        PyObject[] copied = ((PyTuple) self).elements().clone();
        java.util.List<PyObject> unexpected = new java.util.ArrayList<>();
        if (kwNames != null) {
            for (int i = 0; i < kwNames.length; i++) {
                int field = field(kwNames[i]);
                if (field < 0) {
                    unexpected.add(PyStr.of(kwNames[i]));
                    continue;
                }
                copied[field] = args[i];
            }
        }
        if (!unexpected.isEmpty()) {
            throw Slots.typeError(
                    "Got unexpected field name(s): %s", PyList.of(unexpected.toArray(new PyObject[0])));
        }
        return new PyTimesResult(copied);
    }

    private static int field(String name) {
        for (int i = 0; i < FIELDS.length; i++) {
            if (FIELDS[i].equals(name)) {
                return i;
            }
        }
        return -1;
    }
}
