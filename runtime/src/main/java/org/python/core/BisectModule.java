package org.python.core;

import java.util.List;

/**
 * {@code _bisect}: the binary search loops {@code Lib/bisect.py} wraps.
 *
 * <p>Ported from {@code Modules/_bisectmodule.c} of CPython 3.14.10. The module keeps the four loops
 * the same way the C file does, and one of its details is visible only through the module's own tests:
 * {@code bisect_left} and {@code bisect_right} do <em>not</em> apply {@code key} to {@code x}. They
 * apply it to the elements they read and compare the result against {@code x} as handed in, which is
 * why the documented call is {@code bisect_left(a, key(x), key=key)}. The two {@code insort}
 * functions do key {@code x} first, so {@code insort_left(a, x, key=key)} works without pre-keying.
 *
 * <p>Sequence access is the C module's {@code get_sq_item}: only a type with an {@code sq_item} slot
 * may be searched, which is why an object that answers only {@code __getitem__} is refused with
 * "X is not a sequence" rather than searched. The length comes from {@code PySequence_Size}, so an
 * object that answers only {@code __getitem__} fails earlier, on {@code len()}.
 */
final class BisectModule {

    private BisectModule() {
    }

    private static final String DOC =
            "Bisection algorithms.\n"
                    + "\n"
                    + "This module provides support for maintaining a list in sorted order without\n"
                    + "having to sort the list after each insertion. For long lists of items with\n"
                    + "expensive comparison operations, this can be an improvement over the more\n"
                    + "common approach.\n";

    private static final String SIGNATURE = "($module, /, a, x, lo=0, hi=None, *, key=None)";

    private static final String[] NAMES = {"a", "x", "lo", "hi", "key"};

    static PyModule newModule() {
        PyModule module = new PyModule("_bisect");
        module.set("__doc__", PyStr.of(DOC));
        PyRuntime.markBuiltIn(module, "_bisect");
        module.set("bisect_left", function(
                "bisect_left",
                "Return the index where to insert item x in list a, assuming a is sorted.\n"
                        + "\n"
                        + "The return value i is such that all e in a[:i] have e < x, and all e in\n"
                        + "a[i:] have e >= x.  So if x already appears in the list, a.insert(i, x)\n"
                        + "will insert just before the leftmost x already there.\n"
                        + "\n"
                        + "Optional args lo (default 0) and hi (default len(a)) bound the\n"
                        + "slice of a to be searched.\n"
                        + "\n"
                        + "A custom key function can be supplied to customize the sort order.",
                false, false));
        module.set("bisect_right", function(
                "bisect_right",
                "Return the index where to insert item x in list a, assuming a is sorted.\n"
                        + "\n"
                        + "The return value i is such that all e in a[:i] have e <= x, and all e in\n"
                        + "a[i:] have e > x.  So if x already appears in the list, a.insert(i, x)\n"
                        + "will insert just after the rightmost x already there.\n"
                        + "\n"
                        + "Optional args lo (default 0) and hi (default len(a)) bound the\n"
                        + "slice of a to be searched.\n"
                        + "\n"
                        + "A custom key function can be supplied to customize the sort order.",
                true, false));
        module.set("insort_left", function(
                "insort_left",
                "Insert item x in list a, and keep it sorted assuming a is sorted.\n"
                        + "\n"
                        + "If x is already in a, insert it to the left of the leftmost x.\n"
                        + "\n"
                        + "Optional args lo (default 0) and hi (default len(a)) bound the\n"
                        + "slice of a to be searched.\n"
                        + "\n"
                        + "A custom key function can be supplied to customize the sort order.",
                false, true));
        module.set("insort_right", function(
                "insort_right",
                "Insert item x in list a, and keep it sorted assuming a is sorted.\n"
                        + "\n"
                        + "If x is already in a, insert it to the right of the rightmost x.\n"
                        + "\n"
                        + "Optional args lo (default 0) and hi (default len(a)) bound the\n"
                        + "slice of a to be searched.\n"
                        + "\n"
                        + "A custom key function can be supplied to customize the sort order.",
                true, true));
        return module;
    }

    private static PyNativeFunction function(
            String name, String doc, boolean right, boolean insert) {
        return new PyNativeFunction(
                        name, (args, kwNames) -> call(name, args, kwNames, right, insert))
                .documented(SIGNATURE + "\n--\n\n" + doc);
    }

    private static PyObject call(
            String name, PyObject[] args, String[] kwNames, boolean right, boolean insert) {
        PyObject[] values = Arguments.unpackKeywords(name, args, kwNames, NAMES, 2, 4);
        PyObject a = values[0];
        PyObject x = values[1];
        long lo = values[2] == null ? 0 : Numbers.size(values[2]);
        long hi = values[3] == null ? -1 : Numbers.optionalSize(values[3], -1);
        PyObject key = values[4] == null ? PyNone.INSTANCE : values[4];
        // `insort` keys `x` before the search; the plain bisections compare `x` as given.
        PyObject item = insert && key != PyNone.INSTANCE ? callKey(key, x) : x;
        long index = right
                ? bisectRight(a, item, lo, hi, key)
                : bisectLeft(a, item, lo, hi, key);
        if (!insert) {
            return PyInt.of(index);
        }
        if (a.getType() == PyType.LIST) {
            // PyList_Insert clamps: an index past the end (lo may exceed hi after the search)
            // appends, and the size is read again because a key or comparison may have changed it.
            List<PyObject> items = ((PyList) a).getItems();
            long at = Math.max(0, Math.min(index, items.size()));
            items.add((int) at, x);
        } else {
            // `_PyObject_CallMethod(a, "insert", ...)`: the read is a real attribute lookup, so a
            // tuple or str that can be searched but has no `insert` reports
            // "'tuple' object has no attribute 'insert'" rather than silently doing nothing.
            PyObject method = Slots.getAttr(a, "insert");
            Slots.call(method, new PyObject[] {PyInt.of(index), x}, null);
        }
        return PyNone.INSTANCE;
    }

    private static long bisectRight(PyObject a, PyObject item, long lo, long hi, PyObject key) {
        hi = bound(a, lo, hi);
        while (lo < hi) {
            long mid = (lo + hi) >>> 1;
            PyObject element = keyed(itemAt(a, mid), key);
            // if item < key(a[mid]) then hi = mid else lo = mid + 1
            if (Slots.compareTrue(CompareOp.LT, item, element)) {
                hi = mid;
            } else {
                lo = mid + 1;
            }
        }
        return lo;
    }

    private static long bisectLeft(PyObject a, PyObject item, long lo, long hi, PyObject key) {
        hi = bound(a, lo, hi);
        while (lo < hi) {
            long mid = (lo + hi) >>> 1;
            PyObject element = keyed(itemAt(a, mid), key);
            // if key(a[mid]) < item then lo = mid + 1 else hi = mid
            if (Slots.compareTrue(CompareOp.LT, element, item)) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    /**
     * The two opening checks both loops make, in the C file's order: {@code lo} may not be negative,
     * the default {@code hi} is the sequence's length, and the type has to have an {@code sq_item}.
     */
    private static long bound(PyObject a, long lo, long hi) {
        if (lo < 0) {
            throw Slots.valueError("lo must be non-negative");
        }
        if (hi == -1) {
            hi = ((PyInt) Slots.length(a)).getValue().longValue();
        }
        sequence(a);
        return hi;
    }

    /** {@code get_sq_item}: a type the C loop can index with a {@code Py_ssize_t}. */
    private static void sequence(PyObject a) {
        if (a instanceof PyList
                || a instanceof PyTuple
                || a instanceof PyStr
                || a instanceof PyBytes
                || a instanceof PyByteArray
                || a instanceof PyRange
                || a instanceof PyMemoryView
                || a instanceof PyDeque
                || a instanceof PyArray) {
            return;
        }
        // A class that files `__getitem__` has CPython's `sq_item` slot as well, so it is a
        // sequence however it stores its elements; UserList and `test_large_pyrange`'s Range
        // both arrive here.
        if (a.getType() instanceof PyClass && Specials.member(a.getType(), "__getitem__") != null) {
            return;
        }
        if (Specials.member(a.getType(), "__getitem__") != null) {
            // A built-in that only has `mp_subscript`, such as dict, is a mapping, not a sequence.
            throw Slots.typeError("%s is not a sequence", a.getType().filedName());
        }
        throw Slots.typeError("'%s' object does not support indexing", a.getType().filedName());
    }

    private static PyObject itemAt(PyObject a, long index) {
        return a.getItem(PyInt.of(index));
    }

    private static PyObject keyed(PyObject element, PyObject key) {
        return key == PyNone.INSTANCE ? element : callKey(key, element);
    }

    private static PyObject callKey(PyObject key, PyObject value) {
        return Slots.call(key, new PyObject[] {value}, null);
    }
}
