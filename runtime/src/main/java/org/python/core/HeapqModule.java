package org.python.core;

import java.util.List;

/**
 * {@code _heapq}: the heap algorithms {@code Lib/heapq.py} replaces its Python versions with.
 *
 * <p>Ported from {@code Modules/_heapqmodule.c} of CPython 3.14.10, including the max-heap twins and
 * the "list changed size during iteration" guard the screen-scraping variants of these functions were
 * written to survive: an element's {@code __lt__} may mutate the heap, and the C code re-reads the
 * size after every comparison, refusing to continue when it moved. The same guard is kept here, so a
 * comparison that appends raises {@code RuntimeError} instead of reading past the end.
 *
 * <p>The C file's cache-friendly {@code heapify} builds exactly the same heap as the textbook loop,
 * and the loop ported here is the textbook one: for every parent from the last one down to the root,
 * sift it up. Tests compare pile order against the pure Python implementation, so the shared shape is
 * all that matters.
 */
final class HeapqModule {

    private HeapqModule() {
    }

    private static final String DOC =
            "Heap queue algorithm (a.k.a. priority queue).\n"
                    + "\n"
                    + "Heaps are arrays for which a[k] <= a[2*k+1] and a[k] <= a[2*k+2] for\n"
                    + "all k, counting elements from 0.  For the sake of comparison,\n"
                    + "non-existing elements are considered to be infinite.  The interesting\n"
                    + "property of a heap is that a[0] is always its smallest element.\n"
                    + "\n"
                    + "Usage:\n"
                    + "\n"
                    + "heap = []            # creates an empty heap\n"
                    + "heappush(heap, item) # pushes a new item on the heap\n"
                    + "item = heappop(heap) # pops the smallest item from the heap\n"
                    + "item = heap[0]       # smallest item on the heap without popping it\n"
                    + "heapify(x)           # transforms list into a heap, in-place, in linear time\n"
                    + "item = heapreplace(heap, item) # pops and returns smallest item, and adds\n"
                    + "                               # new item; the heap size is unchanged\n"
                    + "\n"
                    + "Our API differs from textbook heap algorithms as follows:\n"
                    + "\n"
                    + "- We use 0-based indexing.  This makes the relationship between the\n"
                    + "  index for a node and the indexes for its children slightly less\n"
                    + "  obvious, but is more suitable since Python uses 0-based indexing.\n"
                    + "\n"
                    + "- Our heappop() method returns the smallest item, not the largest.\n"
                    + "\n"
                    + "These two make it possible to view the heap as a regular Python list\n"
                    + "without surprises: heap[0] is the smallest item, and heap.sort()\n"
                    + "maintains the heap invariant!\n";

    static PyModule newModule() {
        PyModule module = new PyModule("_heapq");
        module.set("__doc__", PyStr.of(DOC));
        PyRuntime.markBuiltIn(module, "_heapq");
        module.set("heappush", function(
                "heappush", "push",
                "Push item onto heap, maintaining the heap invariant.",
                false));
        module.set("heappop", function(
                "heappop", "pop",
                "Pop the smallest item off the heap, maintaining the heap invariant.",
                false));
        module.set("heapreplace", function(
                "heapreplace", "replace",
                "Pop and return the current smallest value, and add the new item.\n"
                        + "\n"
                        + "This is more efficient than heappop() followed by heappush(), and can be\n"
                        + "more appropriate when using a fixed-size heap.  Note that the value\n"
                        + "returned may be larger than item!  That constrains reasonable uses of\n"
                        + "this routine unless written as part of a conditional replacement:\n"
                        + "\n"
                        + "    if item > heap[0]:\n"
                        + "        item = heapreplace(heap, item)",
                false));
        module.set("heappushpop", function(
                "heappushpop", "pushpop",
                "Push item on the heap, then pop and return the smallest item from the heap.\n"
                        + "\n"
                        + "The combined action runs more efficiently than heappush() followed by\n"
                        + "a separate call to heappop().",
                false));
        module.set("heapify", function(
                "heapify", "heapify",
                "Transform list into a heap, in-place, in O(len(heap)) time.",
                false));
        module.set("heappush_max", function(
                "heappush_max", "push",
                "Push item onto max heap, maintaining the heap invariant.",
                true));
        module.set("heappop_max", function(
                "heappop_max", "pop",
                "Maxheap variant of heappop.",
                true));
        module.set("heapreplace_max", function(
                "heapreplace_max", "replace",
                "Maxheap variant of heapreplace.",
                true));
        module.set("heappushpop_max", function(
                "heappushpop_max", "pushpop",
                "Maxheap variant of heappushpop.\n"
                        + "\n"
                        + "The combined action runs more efficiently than heappush_max()\n"
                        + "followed by a separate call to heappop_max().",
                true));
        module.set("heapify_max", function(
                "heapify_max", "heapify",
                "Maxheap variant of heapify.",
                true));
        return module;
    }

    // Every function takes either (heap, item, /) or (heap, /); `operation` names the algorithm and
    // `max` picks the comparison direction.
    private static PyNativeFunction function(
            String name, String operation, String doc, boolean max) {
        boolean two = switch (operation) {
            case "push", "replace", "pushpop" -> true;
            default -> false;
        };
        String signature = two ? "($module, heap, item, /)" : "($module, heap, /)";
        return new PyNativeFunction(
                        name, (args, kwNames) -> call(name, operation, args, kwNames, max, two))
                .documented(signature + "\n--\n\n" + doc);
    }

    private static PyObject call(
            String name,
            String operation,
            PyObject[] args,
            String[] kwNames,
            boolean max,
            boolean two) {
        Arguments.noKeywords("_heapq." + name + "()", kwNames);
        Arguments.exactly(name, args, kwNames, two ? 2 : 1);
        PyList heap = list(args[0], name, two ? 1 : 0);
        List<PyObject> items = heap.getItems();
        if (two) {
            PyObject item = args[1];
            return switch (operation) {
                case "push" -> {
                    items.add(item);
                    siftdown(items, 0, items.size() - 1, max);
                    yield PyNone.INSTANCE;
                }
                case "replace" -> replace(items, item, max);
                case "pushpop" -> pushpop(items, item, max);
                default -> throw new IllegalStateException(operation);
            };
        }
        return switch (operation) {
            case "pop" -> pop(items, max);
            case "heapify" -> {
                for (int i = items.size() / 2 - 1; i >= 0; i--) {
                    siftup(items, i, max);
                }
                yield PyNone.INSTANCE;
            }
            default -> throw new IllegalStateException(operation);
        };
    }

    /** {@code heappop}: take the root, move the last element there, then sift it up. */
    private static PyObject pop(List<PyObject> items, boolean max) {
        int size = items.size();
        if (size == 0) {
            throw Slots.indexError("index out of range");
        }
        PyObject last = items.remove(size - 1);
        if (size == 1) {
            return last;
        }
        PyObject top = items.get(0);
        items.set(0, last);
        siftup(items, 0, max);
        return top;
    }

    /** {@code heapreplace}: overwrite the root with the new item, then sift it up. */
    private static PyObject replace(List<PyObject> items, PyObject item, boolean max) {
        if (items.isEmpty()) {
            throw Slots.indexError("index out of range");
        }
        PyObject top = items.get(0);
        items.set(0, item);
        siftup(items, 0, max);
        return top;
    }

    /** {@code heappushpop}: replace the root only when the new item belongs above it. */
    private static PyObject pushpop(List<PyObject> items, PyObject item, boolean max) {
        if (!items.isEmpty()) {
            PyObject top = items.get(0);
            boolean less = max
                    ? Slots.compareTrue(CompareOp.LT, item, top)
                    : Slots.compareTrue(CompareOp.LT, top, item);
            if (!less) {
                return item;
            }
            // The comparison may empty the heap; the reference re-reads the size here rather than
            // using the guard siftup has, and reports an IndexError.
            if (items.isEmpty()) {
                throw Slots.indexError("index out of range");
            }
            items.set(0, item);
            siftup(items, 0, max);
            return top;
        }
        return item;
    }

    /**
     * {@code siftdown}: the element at {@code pos} may be smaller (larger, for a max-heap) than its
     * parent, so walk it up until the parent wins. {@code startpos} is the first index it may take.
     */
    private static void siftdown(List<PyObject> items, int startpos, int pos, boolean max) {
        int size = items.size();
        if (pos < 0 || pos >= size) {
            throw Slots.indexError("index out of range");
        }
        PyObject newitem = items.get(pos);
        while (pos > startpos) {
            int parentpos = (pos - 1) >> 1;
            PyObject parent = items.get(parentpos);
            boolean above = max
                    ? Slots.compareTrue(CompareOp.LT, parent, newitem)
                    : Slots.compareTrue(CompareOp.LT, newitem, parent);
            ensureSize(items, size);
            if (!above) {
                break;
            }
            items.set(pos, parent);
            pos = parentpos;
        }
        items.set(pos, newitem);
    }

    /**
     * {@code siftup}: the element at {@code pos} may be larger (smaller, for a max-heap) than its
     * children, so walk it down until it wins, then sift it back up from the place it landed. The
     * second step is not redundant: a comparison may be inconsistent, and the C code absorbs that by
     * finishing with {@code siftdown} rather than looping here.
     */
    private static void siftup(List<PyObject> items, int pos, boolean max) {
        int endpos = items.size();
        int startpos = pos;
        PyObject newitem = items.get(pos);
        int childpos = 2 * pos + 1;
        while (childpos < endpos) {
            int rightpos = childpos + 1;
            if (rightpos < endpos) {
                boolean leftFirst = max
                        ? Slots.compareTrue(CompareOp.LT, items.get(rightpos), items.get(childpos))
                        : Slots.compareTrue(CompareOp.LT, items.get(childpos), items.get(rightpos));
                ensureSize(items, endpos);
                if (!leftFirst) {
                    childpos = rightpos;
                }
            }
            items.set(pos, items.get(childpos));
            pos = childpos;
            childpos = 2 * pos + 1;
        }
        items.set(pos, newitem);
        siftdown(items, startpos, pos, max);
    }

    /** The C file re-reads the size after every comparison; a comparison may append or pop. */
    private static void ensureSize(List<PyObject> items, int size) {
        if (items.size() != size) {
            throw Slots.runtimeError("list changed size during iteration");
        }
    }

    private static PyList list(PyObject heap, String function, int position) {
        if (heap instanceof PyList list) {
            return list;
        }
        if (position > 0) {
            throw Slots.typeError(
                    "%s() argument %d must be list, not %s",
                    function, position, heap.getType().filedName());
        }
        throw Slots.typeError(
                "%s() argument must be list, not %s", function, heap.getType().filedName());
    }
}
