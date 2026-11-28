package org.python.core;

import java.lang.ref.WeakReference;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;

/**
 * Python's {@code bytearray}: a mutable run of octets.
 *
 * <p>Everything a {@code bytes} answers about its contents, a bytearray answers the same way — an index
 * is an {@code int}, a slice another run of the same type, iteration one {@code int} per octet, and
 * comparison with either type reads the octets. What differs is that the run can be written: an index
 * assignment replaces one octet, a slice assignment may change the length, and {@code +=} and {@code *=}
 * resize in place.
 *
 * <p>The run keeps a capacity apart from its length, the way CPython's {@code ob_alloc} does, because the
 * growth it reports through {@code __sizeof__} is not the length: a fresh {@code bytearray(3)} holds three
 * octets in four, and appending to a full one grows it by at least an eighth. {@link #resize} is that
 * arithmetic and the only place the capacity moves.
 */
public class PyByteArray extends PyObject {

    /** The exclusive end of the octet range {@code 0..255}, past {@link BigInteger}'s own byte. */
    private static final BigInteger OCTETS = BigInteger.valueOf(256);

    /** The octets in the first {@code value.length} slots; a capacity beyond that is not visible. */
    private byte[] value;

    /** The capacity of the allocation behind {@link #value}, which is what {@code __sizeof__} reports. */
    private int allocated;

    /** Buffer exports outstanding; a run with any cannot move, see {@link #resize}. */
    private int exports;

    /** The leases of the views still exporting this run, held weakly, or null when none ever was. */
    private List<WeakReference<Lease>> leases;

    /**
     * One run handed to the views that read it.
     *
     * <p>CPython keeps the export count on the exporter and gives it back from the view's deallocator.
     * A Java object has no deallocator, so the count is given back when the <em>lease</em> — the thing
     * every view sharing the buffer holds — is no longer reachable, which {@link #exported} asks the
     * collector about. {@code release()} gives it back at once, or, when another view still holds the
     * lease, leaves the export until that last view is done, as {@code memoryview_release} does.
     */
    static final class Lease {

        private final WeakReference<PyByteArray> owner;

        /** How many views hold this lease; the last one to let go hands the buffer back. */
        private int holders;

        private boolean closed;

        Lease(PyByteArray owner) {
            this.owner = new WeakReference<>(owner);
        }

        void take() {
            holders++;
        }

        void drop() {
            if (!closed && --holders <= 0) {
                closed = true;
                PyByteArray run = owner.get();
                if (run != null) {
                    run.endLease(this);
                }
            }
        }
    }

    PyByteArray(PyType kind, byte[] value, int allocated) {
        super(kind);
        this.value = value;
        this.allocated = allocated;
    }

    private PyByteArray(byte[] value, int allocated) {
        this(PyType.BYTEARRAY, value, allocated);
    }

    /** The empty bytearray, whose allocation is nothing at all rather than one spare octet. */
    static PyByteArray empty() {
        return new PyByteArray(new byte[0], 0);
    }

    /** A bytearray holding a copy of {@code content}, allocated one octet wider than it needs. */
    static PyByteArray of(byte[] content) {
        byte[] copy = content.clone();
        return new PyByteArray(copy, copy.length == 0 ? 0 : copy.length + 1);
    }

    /** Without copying: the caller hands over a run nothing else holds. */
    static PyByteArray wrap(byte[] content) {
        return new PyByteArray(content, content.length == 0 ? 0 : content.length + 1);
    }

    /** The live run, not a copy: the callers that read it promise not to write through it. */
    byte[] raw() {
        return value;
    }

    /** Export a view of the run for as long as a reader holds it; {@link #resize} then refuses. */
    void beginExport() {
        exports++;
    }

    /** Give the export back, after which the run may move again. */
    void endExport() {
        exports--;
    }

    /**
     * A lease for a view that will read this run, already counted as an export.
     *
     * <p>The caller {@link Lease#take() takes} it once per view it hands the lease to, and
     * {@link Lease#drop() drops} it from each view's {@code release()}; a view that is only dropped
     * leaves the lease to the collector, which is what gives the buffer back in CPython's
     * deallocator.
     */
    Lease lease() {
        Lease made = new Lease(this);
        exports++;
        if (leases == null) {
            leases = new ArrayList<>();
        }
        leases.add(new WeakReference<>(made));
        return made;
    }

    private void endLease(Lease lease) {
        exports--;
        if (leases != null) {
            for (Iterator<WeakReference<Lease>> entries = leases.iterator(); entries.hasNext(); ) {
                if (entries.next().get() == lease) {
                    entries.remove();
                    break;
                }
            }
        }
    }

    /**
     * Whether a buffer is still exported, giving back the leases of views the collector has cleared.
     *
     * <p>CPython's refcount gives a dropped view's buffer back the moment the view dies. Java has no
     * such hook, so a lease is only known to be dead after a collection: one is asked for here, and
     * every lease it cleared is given back. A view still reachable keeps its export and this answers
     * true, which is the {@code BufferError} case.
     */
    private boolean exported() {
        if (exports == 0) {
            return false;
        }
        if (leases != null && !leases.isEmpty()) {
            System.gc();
            for (Iterator<WeakReference<Lease>> entries = leases.iterator(); entries.hasNext(); ) {
                if (entries.next().get() == null) {
                    entries.remove();
                    exports--;
                }
            }
        }
        return exports > 0;
    }

    int size() {
        return value.length;
    }

    /** One octet, without copying the run: what {@code b[i]} and a walk read. */
    int byteAt(int index) {
        return value[index];
    }

    int allocated() {
        return allocated;
    }

    // --- allocation -------------------------------------------------------------------

    /**
     * Runs {@code body} while this bytearray is exported, so that anything it calls back into — an
     * {@code __index__}, a {@code __buffer__}, a {@code __len__} — that tries to resize the bytearray
     * gets {@code BufferError} instead of moving the run under the caller.
     */
    static <T> T whileExported(PyObject self, java.util.function.Supplier<T> body) {
        if (self instanceof PyByteArray run) {
            run.beginExport();
            try {
                return body.get();
            } finally {
                run.endExport();
            }
        }
        return body.get();
    }

    /**
     * Makes room for {@code requested} octets, keeping at least the old ones.
     *
     * <p>The capacity arithmetic is CPython's: a request that fits with one octet to spare either shrinks
     * the allocation to the request plus one (when it is below half the old capacity) or leaves it alone;
     * a request that still fits within an eighth of slack grows by that eighth plus a small constant; and
     * anything wider is allocated exactly, plus one. The log is what makes {@code __sizeof__} after a
     * sequence of appends reproducible rather than incidental.
     */
    private void resize(int requested) {
        int size = value.length;
        if (requested == size) {
            // A write that keeps the length writes in place: CPython's `bytearray_setslice_linear`
            // and `_PyByteArray_Extend` never reach `bytes_resize` for those, so a live export does
            // not stop them. `b''.clear()` and `b.resize(len(b))` land here too.
            return;
        }
        if (exported()) {
            // A buffer handed out still points into this run: CPython's `bytes_resize` refuses rather
            // than move the array out from under it, and `bytearray_join` does exactly this — the
            // separator is exported while the iterable is walked, so an iterable that clears the
            // bytearray mid-join reports this instead of reading a stale separator.
            throw Slots.bufferError("Existing exports of data: object cannot be re-sized");
        }
        int capacity = allocated;
        if ((long) requested + 1 <= capacity) {
            if (requested < capacity / 2) {
                capacity = requested + 1;
            }
        } else if (requested <= capacity + (capacity >> 3)) {
            capacity = requested + (requested >> 3) + (requested < 9 ? 3 : 6);
        } else {
            capacity = requested + 1;
        }
        byte[] next = new byte[requested];
        System.arraycopy(value, 0, next, 0, Math.min(size, requested));
        value = next;
        allocated = capacity;
    }

    /** Empties the run, leaving it as a fresh {@code bytearray()} is unless it already held something. */
    void clear() {
        resize(0);
    }

    /** Replaces the contents with a copy of {@code content}, after a {@link #clear}. */
    void set(byte[] content) {
        resize(content.length);
        System.arraycopy(content, 0, value, 0, content.length);
    }

    /** Replaces the contents with {@code count} zero octets. */
    void zeroed(int count) {
        resize(count);
        Arrays.fill(value, (byte) 0);
    }

    /** Appends one octet, growing the allocation the way an iterative constructor does. */
    void appendOctet(byte octet) {
        int size = value.length;
        resize(size + 1);
        value[size] = octet;
    }

    /** One item of a construction or an extension, refused in the mutable type's own singular words. */
    static byte octetOf(PyObject item) {
        BigInteger number = Numbers.asIndex(item);
        if (number.signum() < 0 || number.compareTo(OCTETS) >= 0) {
            throw Slots.valueError("byte must be in range(0, 256)");
        }
        return number.byteValue();
    }

    // --- sequence protocol -------------------------------------------------------------

    @Override
    public PyObject length() {
        return PyInt.of(value.length);
    }

    @Override
    public PyObject getItem(PyObject key) {
        if (Slices.isSlice(key)) {
            Slices.Range range = Slices.of((PySlice) key, value.length);
            byte[] out = new byte[range.count()];
            for (int i = 0; i < out.length; i++) {
                out[i] = value[range.at(i)];
            }
            return PyByteArray.wrap(out);
        }
        return PyInt.of(
                value[Slices.index(key, () -> value.length, "bytearray", "bytearray index out of range")]
                        & 0xff);
    }

    @Override
    public PyObject setItem(PyObject key, PyObject item) {
        if (Slices.isSlice(key)) {
            setSlice((PySlice) key, item);
            return PyNone.INSTANCE;
        }
        // `bytearray_ass_subscript` reads the value before it reads the length, because the value's
        // `__index__` is arbitrary code that may resize this bytearray (gh-91153).
        BigInteger index = Numbers.index(key, "bytearray");
        byte octet = octetOf(item);
        int at = Numbers.wrapIndex(
                key, index, value.length, "bytearray index out of range");
        value[at] = octet;
        return PyNone.INSTANCE;
    }

    @Override
    public PyObject delItem(PyObject key) {
        if (Slices.isSlice(key)) {
            deleteSlice((PySlice) key);
            return PyNone.INSTANCE;
        }
        int at = Slices.index(
                key, () -> value.length, "bytearray", "bytearray index out of range");
        int size = value.length;
        System.arraycopy(value, at + 1, value, at, size - at - 1);
        resize(size - 1);
        return PyNone.INSTANCE;
    }

    @Override
    public PyObject contains(PyObject item) {
        return whileExported(this, () -> PyBytes.containsOctets(value, item));
    }

    @Override
    public PyObject iterator() {
        return SequenceIterators.of(this);
    }

    @Override
    public PyObject getAttr(String name) {
        return Members.find(this, name);
    }

    // --- methods -----------------------------------------------------------------------

    /**
     * What a bytearray object costs before its octets, which is what {@code __sizeof__} adds the
     * allocation to. CPython's own header for this type is 56 octets on this build.
     */
    private static final int OVERHEAD = 56;

    private static final Members METHODS = Members.of(PyType.BYTEARRAY)
            .addNoArgument("__alloc__", self -> PyInt.of(((PyByteArray) self).allocated))
            .addNoArgument(
                    "__sizeof__", self -> PyInt.of(OVERHEAD + ((PyByteArray) self).allocated))
            .addNoArgument("copy", self -> PyByteArray.of(((PyByteArray) self).value))
            .addNoArgument("clear", self -> {
                ((PyByteArray) self).clear();
                return PyNone.INSTANCE;
            })
            .addNoArgument("reverse", self -> ((PyByteArray) self).reversed())
            .addOne("append", (self, item) -> ((PyByteArray) self).appended(item))
            .addOne("extend", (self, source) -> ((PyByteArray) self).extended(source))
            .addOne("remove", (self, item) -> ((PyByteArray) self).removed(item))
            .addOne("resize", (self, size) -> ((PyByteArray) self).resized(size))
            .add("insert", (self, args, kwNames) -> {
                Arguments.noKeywords("bytearray.insert()", kwNames);
                Arguments.exactly("insert", args, kwNames, 2);
                return ((PyByteArray) self).inserted(args[0], args[1]);
            })
            .add("pop", (self, args, kwNames) -> {
                Arguments.noKeywords("bytearray.pop()", kwNames);
                Arguments.atMost("pop", args, kwNames, 1);
                return ((PyByteArray) self).popped(args.length == 0 ? null : args[0]);
            })
            // The read-only half is bytes' half, body and sentence alike, except where the sentence
            // names the receiver's type; those names are documented again below, and the two that are
            // not methods of an instance are filed here rather than adopted.
            .adopt(
                    PyBytes.methods(),
                    "capitalize",
                    "center",
                    "count",
                    "decode",
                    "endswith",
                    "expandtabs",
                    "find",
                    "hex",
                    "index",
                    "isalnum",
                    "isalpha",
                    "isascii",
                    "isdigit",
                    "islower",
                    "isspace",
                    "istitle",
                    "isupper",
                    "join",
                    "ljust",
                    "lower",
                    "lstrip",
                    "partition",
                    "replace",
                    "removeprefix",
                    "removesuffix",
                    "rfind",
                    "rindex",
                    "rjust",
                    "rpartition",
                    "rsplit",
                    "rstrip",
                    "split",
                    "splitlines",
                    "startswith",
                    "strip",
                    "swapcase",
                    "title",
                    "translate",
                    "upper",
                    "zfill")
            .addClassNamed(
                    "fromhex",
                    (type, args, kwNames) -> PyBytes.fromHexadecimal(type, args, kwNames, true))
            .addStatic("maketrans", (args, kwNames) -> PyBytes.translationTable(args, kwNames, true))
            .document(
                    "__alloc__",
                    "__alloc__($self, /)\n"
                            + "--\n"
                            + "\n"
                            + "B.__alloc__() -> int\n"
                            + "\n"
                            + "Return the number of bytes actually allocated.")
            .document(
                    "__sizeof__",
                    "__sizeof__($self, /)\n"
                            + "--\n"
                            + "\n"
                            + "Returns the size of the bytearray object in memory, in bytes.")
            .document(
                    "copy",
                    "copy($self, /)\n"
                            + "--\n"
                            + "\n"
                            + "Return a copy of B.")
            .document(
                    "clear",
                    "clear($self, /)\n"
                            + "--\n"
                            + "\n"
                            + "Remove all items from the bytearray.")
            .document(
                    "reverse",
                    "reverse($self, /)\n"
                            + "--\n"
                            + "\n"
                            + "Reverse the order of the values in B in place.")
            .document(
                    "append",
                    "append($self, item, /)\n"
                            + "--\n"
                            + "\n"
                            + "Append a single item to the end of the bytearray.\n"
                            + "\n"
                            + "  item\n"
                            + "    The item to be appended.")
            .document(
                    "extend",
                    "extend($self, iterable_of_ints, /)\n"
                            + "--\n"
                            + "\n"
                            + "Append all the items from the iterator or sequence to the end of the bytearray.\n"
                            + "\n"
                            + "  iterable_of_ints\n"
                            + "    The iterable of items to append.")
            .document(
                    "insert",
                    "insert($self, index, item, /)\n"
                            + "--\n"
                            + "\n"
                            + "Insert a single item into the bytearray before the given index.\n"
                            + "\n"
                            + "  index\n"
                            + "    The index where the value is to be inserted.\n"
                            + "  item\n"
                            + "    The item to be inserted.")
            .document(
                    "pop",
                    "pop($self, index=-1, /)\n"
                            + "--\n"
                            + "\n"
                            + "Remove and return a single item from B.\n"
                            + "\n"
                            + "  index\n"
                            + "    The index from where to remove the item.\n"
                            + "    -1 (the default value) means remove the last item.\n"
                            + "\n"
                            + "If no index argument is given, will pop the last item.")
            .document(
                    "remove",
                    "remove($self, value, /)\n"
                            + "--\n"
                            + "\n"
                            + "Remove the first occurrence of a value in the bytearray.\n"
                            + "\n"
                            + "  value\n"
                            + "    The value to remove.")
            .document(
                    "resize",
                    "resize($self, size, /)\n"
                            + "--\n"
                            + "\n"
                            + "Resize the internal buffer of bytearray to len.\n"
                            + "\n"
                            + "  size\n"
                            + "    New size to resize to.")
            .document(
                    "decode",
                    "decode($self, /, encoding='utf-8', errors='strict')\n"
                            + "--\n"
                            + "\n"
                            + "Decode the bytearray using the codec registered for encoding.\n"
                            + "\n"
                            + "  encoding\n"
                            + "    The encoding with which to decode the bytearray.\n"
                            + "  errors\n"
                            + "    The error handling scheme to use for the handling of decoding\n"
                            + "    errors.  The default is 'strict' meaning that decoding errors\n"
                            + "    raise a UnicodeDecodeError.  Other possible values are 'ignore'\n"
                            + "    and 'replace' as well as any other name registered with\n"
                            + "    codecs.register_error that can handle UnicodeDecodeErrors.")
            .document(
                    "endswith",
                    "endswith($self, suffix[, start[, end]], /)\n"
                            + "--\n"
                            + "\n"
                            + "Return True if the bytearray ends with the specified suffix, False otherwise.\n"
                            + "\n"
                            + "  suffix\n"
                            + "    A bytes or a tuple of bytes to try.\n"
                            + "  start\n"
                            + "    Optional start position. Default: start of the bytearray.\n"
                            + "  end\n"
                            + "    Optional stop position. Default: end of the bytearray.")
            .document(
                    "find",
                    "find($self, sub[, start[, end]], /)\n"
                            + "--\n"
                            + "\n"
                            + "Return the lowest index in B where subsection 'sub' is found, such that 'sub' is contained within B[start:end].\n"
                            + "\n"
                            + "  start\n"
                            + "    Optional start position. Default: start of the bytes.\n"
                            + "  end\n"
                            + "    Optional stop position. Default: end of the bytes.\n"
                            + "\n"
                            + "Return -1 on failure.")
            .document(
                    "fromhex",
                    "fromhex($type, string, /)\n"
                            + "--\n"
                            + "\n"
                            + "Create a bytearray object from a string of hexadecimal numbers.\n"
                            + "\n"
                            + "Spaces between two numbers are accepted.\n"
                            + "Example:\n"
                            + "    bytearray.fromhex('B9 01EF') -> bytearray(b'\\\\xb9\\\\x01\\\\xef')")
            .document(
                    "hex",
                    "hex($self, /, sep=<unrepresentable>, bytes_per_sep=1)\n"
                            + "--\n"
                            + "\n"
                            + "Create a string of hexadecimal numbers from a bytearray object.\n"
                            + "\n"
                            + "  sep\n"
                            + "    An optional single character or byte to separate hex bytes.\n"
                            + "  bytes_per_sep\n"
                            + "    How many bytes between separators.  Positive values count from\n"
                            + "    the right, negative values count from the left.\n"
                            + "\n"
                            + "Example:\n"
                            + ">>> value = bytearray([0xb9, 0x01, 0xef])\n"
                            + ">>> value.hex()\n"
                            + "'b901ef'\n"
                            + ">>> value.hex(':')\n"
                            + "'b9:01:ef'\n"
                            + ">>> value.hex(':', 2)\n"
                            + "'b9:01ef'\n"
                            + ">>> value.hex(':', -2)\n"
                            + "'b901:ef'")
            .document(
                    "index",
                    "index($self, sub[, start[, end]], /)\n"
                            + "--\n"
                            + "\n"
                            + "Return the lowest index in B where subsection 'sub' is found, such that 'sub' is contained within B[start:end].\n"
                            + "\n"
                            + "  start\n"
                            + "    Optional start position. Default: start of the bytes.\n"
                            + "  end\n"
                            + "    Optional stop position. Default: end of the bytes.\n"
                            + "\n"
                            + "Raise ValueError if the subsection is not found.")
            .document(
                    "join",
                    "join($self, iterable_of_bytes, /)\n"
                            + "--\n"
                            + "\n"
                            + "Concatenate any number of bytes/bytearray objects.\n"
                            + "\n"
                            + "The bytearray whose method is called is inserted in between each\n"
                            + "pair.\n"
                            + "\n"
                            + "The result is returned as a new bytearray object.")
            .document(
                    "lstrip",
                    "lstrip($self, bytes=None, /)\n"
                            + "--\n"
                            + "\n"
                            + "Strip leading bytes contained in the argument.\n"
                            + "\n"
                            + "If the argument is omitted or None, strip leading ASCII whitespace.")
            .document(
                    "partition",
                    "partition($self, sep, /)\n"
                            + "--\n"
                            + "\n"
                            + "Partition the bytearray into three parts using the given separator.\n"
                            + "\n"
                            + "This will search for the separator sep in the bytearray.  If the\n"
                            + "separator is found, returns a 3-tuple containing the part before the\n"
                            + "separator, the separator itself, and the part after it as new\n"
                            + "bytearray objects.\n"
                            + "\n"
                            + "If the separator is not found, returns a 3-tuple containing the copy\n"
                            + "of the original bytearray object and two empty bytearray objects.")
            .document(
                    "removeprefix",
                    "removeprefix($self, prefix, /)\n"
                            + "--\n"
                            + "\n"
                            + "Return a bytearray with the given prefix string removed if present.\n"
                            + "\n"
                            + "If the bytearray starts with the prefix string, return\n"
                            + "bytearray[len(prefix):].  Otherwise, return a copy of the original\n"
                            + "bytearray.")
            .document(
                    "removesuffix",
                    "removesuffix($self, suffix, /)\n"
                            + "--\n"
                            + "\n"
                            + "Return a bytearray with the given suffix string removed if present.\n"
                            + "\n"
                            + "If the bytearray ends with the suffix string and that suffix is not\n"
                            + "empty, return bytearray[:-len(suffix)].  Otherwise, return a copy of\n"
                            + "the original bytearray.")
            .document(
                    "rfind",
                    "rfind($self, sub[, start[, end]], /)\n"
                            + "--\n"
                            + "\n"
                            + "Return the highest index in B where subsection 'sub' is found, such that 'sub' is contained within B[start:end].\n"
                            + "\n"
                            + "  start\n"
                            + "    Optional start position. Default: start of the bytes.\n"
                            + "  end\n"
                            + "    Optional stop position. Default: end of the bytes.\n"
                            + "\n"
                            + "Return -1 on failure.")
            .document(
                    "rindex",
                    "rindex($self, sub[, start[, end]], /)\n"
                            + "--\n"
                            + "\n"
                            + "Return the highest index in B where subsection 'sub' is found, such that 'sub' is contained within B[start:end].\n"
                            + "\n"
                            + "  start\n"
                            + "    Optional start position. Default: start of the bytes.\n"
                            + "  end\n"
                            + "    Optional stop position. Default: end of the bytes.\n"
                            + "\n"
                            + "Raise ValueError if the subsection is not found.")
            .document(
                    "rpartition",
                    "rpartition($self, sep, /)\n"
                            + "--\n"
                            + "\n"
                            + "Partition the bytearray into three parts using the given separator.\n"
                            + "\n"
                            + "This will search for the separator sep in the bytearray, starting at\n"
                            + "the end.  If the separator is found, returns a 3-tuple containing\n"
                            + "the part before the separator, the separator itself, and the part\n"
                            + "after it as new bytearray objects.\n"
                            + "\n"
                            + "If the separator is not found, returns a 3-tuple containing two\n"
                            + "empty bytearray objects and the copy of the original bytearray\n"
                            + "object.")
            .document(
                    "rsplit",
                    "rsplit($self, /, sep=None, maxsplit=-1)\n"
                            + "--\n"
                            + "\n"
                            + "Return a list of the sections in the bytearray, using sep as the delimiter.\n"
                            + "\n"
                            + "  sep\n"
                            + "    The delimiter according which to split the bytearray.\n"
                            + "    None (the default value) means split on ASCII whitespace\n"
                            + "    characters (space, tab, return, newline, formfeed, vertical tab).\n"
                            + "  maxsplit\n"
                            + "    Maximum number of splits to do.\n"
                            + "    -1 (the default value) means no limit.\n"
                            + "\n"
                            + "Splitting is done starting at the end of the bytearray and working\n"
                            + "to the front.")
            .document(
                    "split",
                    "split($self, /, sep=None, maxsplit=-1)\n"
                            + "--\n"
                            + "\n"
                            + "Return a list of the sections in the bytearray, using sep as the delimiter.\n"
                            + "\n"
                            + "  sep\n"
                            + "    The delimiter according which to split the bytearray.\n"
                            + "    None (the default value) means split on ASCII whitespace\n"
                            + "    characters (space, tab, return, newline, formfeed, vertical tab).\n"
                            + "  maxsplit\n"
                            + "    Maximum number of splits to do.\n"
                            + "    -1 (the default value) means no limit.")
            .document(
                    "splitlines",
                    "splitlines($self, /, keepends=False)\n"
                            + "--\n"
                            + "\n"
                            + "Return a list of the lines in the bytearray, breaking at line boundaries.\n"
                            + "\n"
                            + "Line breaks are not included in the resulting list unless keepends\n"
                            + "is given and true.")
            .document(
                    "startswith",
                    "startswith($self, prefix[, start[, end]], /)\n"
                            + "--\n"
                            + "\n"
                            + "Return True if the bytearray starts with the specified prefix, False otherwise.\n"
                            + "\n"
                            + "  prefix\n"
                            + "    A bytes or a tuple of bytes to try.\n"
                            + "  start\n"
                            + "    Optional start position. Default: start of the bytearray.\n"
                            + "  end\n"
                            + "    Optional stop position. Default: end of the bytearray.")
            .document(
                    "maketrans",
                    "maketrans(frm, to, /)\n"
                            + "--\n"
                            + "\n"
                            + "Return a translation table usable for the bytes or bytearray translate method.\n"
                            + "\n"
                            + "The returned table will be one where each byte in frm is mapped to\n"
                            + "the byte at the same position in to.\n"
                            + "\n"
                            + "The bytes objects frm and to must be of the same length.");

    /** {@code append(item)}: one octet, in the words every other byte write uses. */
    private PyObject appended(PyObject item) {
        appendOctet(octetOf(item));
        return PyNone.INSTANCE;
    }

    /**
     * {@code extend(iterable_of_ints)}, which collects everything before it writes anything.
     *
     * <p>A bytes is appended as it stands and a bytearray is copied first, because the two runs may be
     * the same one: {@code b.extend(b)} doubles the value rather than reading the slots it is growing.
     * Every other iterable is walked into a buffer of its own, so an item out of range leaves the
     * receiver exactly as it was; a str is refused before the walk, because its characters are not
     * integers.
     */
    private PyObject extended(PyObject source) {
        if (PyMemoryView.supportsBuffer(source)) {
            // `bytearray_extend` reads a buffer whole and then inserts it at the length the bytearray
            // had when the call started; a `__buffer__` that grows or shrinks the run moves the tail
            // rather than the insertion point (gh-153578).
            int lo = value.length;
            byte[] tail = PyMemoryView.bufferIfAny(source).clone();
            int size = value.length;
            int at = Math.min(lo, size);
            byte[] out = new byte[size + tail.length];
            System.arraycopy(value, 0, out, 0, at);
            System.arraycopy(tail, 0, out, at, tail.length);
            System.arraycopy(value, at, out, at + tail.length, size - at);
            resize(out.length);
            System.arraycopy(out, 0, value, 0, out.length);
            return PyNone.INSTANCE;
        }
        byte[] tail;
        if (source instanceof PyBytes bytes) {
            tail = bytes.getValue();
        } else if (source instanceof PyByteArray bytearray) {
            tail = bytearray.value.clone();
        } else {
            if (source instanceof PyStr) {
                throw Slots.typeError(
                        "expected iterable of integers; got: '%s'", source.getType().filedName());
            }
            PyIterator iterator;
            try {
                iterator = Slots.iterator(source);
            } catch (PyRaise uniterable) {
                if (!uniterable.value().exceptionType().matches(ExceptionTypes.TYPE_ERROR)) {
                    throw uniterable;
                }
                throw Slots.typeError(
                        "can't extend bytearray with %s", source.getType().filedName());
            }
            byte[] grown = new byte[0];
            // `bytearray_extend` asks the iterable for a length hint before walking it, so a `__len__` or
            // `__length_hint__` that raises is heard here rather than after the items are read.
            int hint = Slots.lengthHint(source, 8);
            if (hint > 0) {
                grown = new byte[hint];
            }
            int size = 0;
            for (PyObject item = iterator.nextOrNull(); item != null; item = iterator.nextOrNull()) {
                byte octet = octetOf(item);
                if (size == grown.length) {
                    grown = Arrays.copyOf(grown, size == 0 ? 8 : size * 2);
                }
                grown[size++] = octet;
            }
            tail = Arrays.copyOf(grown, size);
        }
        int size = value.length;
        resize(size + tail.length);
        System.arraycopy(tail, 0, value, size, tail.length);
        return PyNone.INSTANCE;
    }

    /** {@code insert(index, item)}: the index is clamped to the ends, then one octet is made room for. */
    private PyObject inserted(PyObject index, PyObject item) {
        long at = Numbers.size(index);
        int size = value.length;
        if (at < 0) {
            at += size;
            if (at < 0) {
                at = 0;
            }
        }
        if (at > size) {
            at = size;
        }
        byte octet = octetOf(item);
        resize(size + 1);
        System.arraycopy(value, (int) at, value, (int) at + 1, size - (int) at);
        value[(int) at] = octet;
        return PyNone.INSTANCE;
    }

    /** {@code pop(index=-1)}: the index is read before the run is asked whether it holds anything. */
    private PyObject popped(PyObject index) {
        long at = index == null ? -1 : Numbers.size(index);
        int size = value.length;
        if (size == 0) {
            throw Slots.indexError("pop from empty bytearray");
        }
        if (at < 0) {
            at += size;
        }
        if (at < 0 || at >= size) {
            throw Slots.indexError("pop index out of range");
        }
        byte octet = value[(int) at];
        System.arraycopy(value, (int) at + 1, value, (int) at, size - (int) at - 1);
        resize(size - 1);
        return PyInt.of(octet & 0xff);
    }

    /** {@code remove(value)}: the first octet equal to the argument, or the refusal that names nothing. */
    private PyObject removed(PyObject item) {
        byte octet = octetOf(item);
        int size = value.length;
        for (int at = 0; at < size; at++) {
            if (value[at] == octet) {
                System.arraycopy(value, at + 1, value, at, size - at - 1);
                resize(size - 1);
                return PyNone.INSTANCE;
            }
        }
        throw Slots.valueError("value not found in bytearray");
    }

    /** {@code resize(size)}: a new length, filled with zeroes when it grows and cut when it shrinks. */
    private PyObject resized(PyObject size) {
        long requested = Numbers.size(size);
        if (requested < 0) {
            throw Slots.valueError("Can only resize to positive sizes, got %d", requested);
        }
        resize(Numbers.total(requested));
        return PyNone.INSTANCE;
    }

    /** {@code reverse()}: the octets in the opposite order, with the allocation left alone. */
    private PyObject reversed() {
        for (int left = 0, right = value.length - 1; left < right; left++, right--) {
            byte octet = value[left];
            value[left] = value[right];
            value[right] = octet;
        }
        return PyNone.INSTANCE;
    }

    @Override
    public PyObject binaryOp(BinaryOp op, PyObject other) {
        if (op == BinaryOp.ADD) {
            if (!(other instanceof PyBytes || other instanceof PyByteArray)) {
                throw Slots.typeError(
                        "can't concat %s to %s", other.getType().name(), getType().name());
            }
            return PyByteArray.of(PyBytes.concat(value, PyBytes.octets(other)));
        }
        if (op == BinaryOp.MUL) {
            return PyByteArray.of(repeated(other));
        }
        if (op == BinaryOp.MOD) {
            // `bytearray_remainder` formats through the exported buffer; a `__repr__` that clears the
            // format must not free it underneath.
            return whileExported(this, () -> PyByteArray.of(OctetFormat.format(value, other)));
        }
        return PyNotImplemented.INSTANCE;
    }

    @Override
    public PyObject reflectedOp(BinaryOp op, PyObject other) {
        return op == BinaryOp.MUL ? binaryOp(op, other) : PyNotImplemented.INSTANCE;
    }

    @Override
    public PyObject inplaceOp(BinaryOp op, PyObject other) {
        if (op == BinaryOp.ADD) {
            if (!(other instanceof PyBytes || other instanceof PyByteArray)) {
                throw Slots.typeError(
                        "can't concat %s to %s", other.getType().name(), getType().name());
            }
            // `b += b` reads the receiver as its own source, and CPython's export count refuses the
            // resize that would follow. An empty receiver needs no room, so that call still succeeds.
            if (other == this && value.length > 0) {
                throw Slots.bufferError("Existing exports of data: object cannot be re-sized");
            }
            byte[] tail = PyBytes.octets(other).clone();
            int size = value.length;
            resize(size + tail.length);
            System.arraycopy(tail, 0, value, size, tail.length);
            return this;
        }
        if (op == BinaryOp.MUL) {
            long count = Sequences.multiplier(other);
            int total = Sequences.scaled(value.length, count, null);
            if (total == 0) {
                resize(0);
                return this;
            }
            byte[] original = value.clone();
            resize(total);
            for (int at = 0; at < total; ) {
                for (byte b : original) {
                    value[at++] = b;
                }
            }
            return this;
        }
        return PyNotImplemented.INSTANCE;
    }

    @Override
    public PyObject richCompare(CompareOp cmp, PyObject other) {
        return other instanceof PyBytes || other instanceof PyByteArray
                ? PyObject.ordered(cmp, Arrays.compare(value, PyBytes.octets(other)))
                : PyNotImplemented.INSTANCE;
    }

    @Override
    public boolean eq(PyObject other) {
        return (other instanceof PyBytes || other instanceof PyByteArray)
                && Arrays.equals(value, PyBytes.octets(other));
    }

    @Override
    public String repr() {
        return "bytearray(" + PyRepr.quoteByteArray(value) + ")";
    }

    // --- writing slices ----------------------------------------------------------------

    private static byte[] copied(PyObject source) {
        if (source instanceof PyBytes bytes) {
            return bytes.getValue();
        }
        if (source instanceof PyByteArray bytearray) {
            return bytearray.raw().clone();
        }
        return null;
    }

    /**
     * The octets a slice assignment writes, or the refusal its source earns.
     *
     * <p>A bytes or a bytearray is read directly. Anything else is either refused by name — a number or a
     * str is not the iterable the slot wants — or walked as an iterable, whose items are octets in the
     * same words every other write uses.
     */
    private static byte[] assignedOctets(PyObject source) {
        byte[] direct = copied(source);
        if (direct != null) {
            return direct;
        }
        if (Numbers.isNumber(source) || source instanceof PyStr) {
            throw Slots.typeError(
                    "can assign only bytes, buffers, or iterables of ints in range(0, 256)");
        }
        // A buffer that is not one of the two strings — a memoryview, an array, an object with
        // `__buffer__` — is read whole rather than walked, which is what `PyByteArray_FromObject`
        // does with anything `PyObject_CheckBuffer` accepts.
        byte[] buffered = PyMemoryView.bufferIfAny(source);
        if (buffered != null) {
            return buffered;
        }
        PyIterator iterator;
        try {
            iterator = Slots.iterator(source);
        } catch (PyRaise uniterable) {
            if (!uniterable.value().exceptionType().matches(ExceptionTypes.TYPE_ERROR)) {
                throw uniterable;
            }
            throw Slots.typeError(
                    "cannot convert '%s' object to bytearray", source.getType().filedName());
        }
        byte[] grown = new byte[0];
        int size = 0;
        for (PyObject item = iterator.nextOrNull(); item != null; item = iterator.nextOrNull()) {
            byte octet = octetOf(item);
            if (size == grown.length) {
                grown = Arrays.copyOf(grown, size == 0 ? 8 : size * 2);
            }
            grown[size++] = octet;
        }
        return Arrays.copyOf(grown, size);
    }

    private void setSlice(PySlice slice, PyObject source) {
        Slices.Range range = Slices.of(slice, value.length);
        byte[] content;
        if (source instanceof PyByteArray run && run != this) {
            content = run.raw().clone();
        } else {
            // `bytearray_ass_subscript` refuses a number or a str before it converts, and converting
            // anything else may resize this bytearray, so the slice is resolved a second time against
            // the length the conversion left behind (gh-91153).
            content = assignedOctets(source);
            range = Slices.of(slice, value.length);
        }
        // Make sure b[5:2] = ... inserts before 5, not before 2.
        int start = range.start();
        int stop = range.stop();
        int step = range.step();
        if ((step < 0 && start < stop) || (step > 0 && start > stop)) {
            stop = start;
        }
        int size = value.length;
        if (step == 1) {
            byte[] out = new byte[size - (stop - start) + content.length];
            System.arraycopy(value, 0, out, 0, start);
            System.arraycopy(content, 0, out, start, content.length);
            System.arraycopy(value, stop, out, start + content.length, size - stop);
            resize(out.length);
            System.arraycopy(out, 0, value, 0, out.length);
            return;
        }
        if (content.length == 0) {
            // A deletion through an extended slice refuses to move the run even when it selects
            // nothing, because `_canresize` runs before the empty-slice shortcut.
            requireUnpinned();
            if (range.count() == 0) {
                return;
            }
            deleteIndices(range);
            return;
        }
        if (content.length != range.count()) {
            throw Slots.valueError(
                    "attempt to assign bytes of size %d to extended slice of size %d",
                    content.length, range.count());
        }
        for (int i = 0; i < content.length; i++) {
            value[range.at(i)] = content[i];
        }
    }

    private void deleteSlice(PySlice slice) {
        Slices.Range range = Slices.of(slice, value.length);
        if (range.step() != 1) {
            // `_canresize` answers before the empty-slice shortcut, so `del b[::2]` refuses a run
            // with an export even when the slice selects nothing; the step-one path never gets there.
            requireUnpinned();
        }
        if (range.count() > 0) {
            deleteIndices(range);
        }
    }

    /** Drops the indices {@code range} selects, closing the gaps left behind. */
    private void deleteIndices(Slices.Range range) {
        int count = range.count();
        int size = value.length;
        boolean[] dropped = new boolean[size];
        for (int i = 0; i < count; i++) {
            dropped[range.at(i)] = true;
        }
        int write = 0;
        for (int read = 0; read < size; read++) {
            if (!dropped[read]) {
                value[write++] = value[read];
            }
        }
        resize(size - count);
    }

    /** {@code _canresize}: a run with a buffer outstanding cannot move, whatever the write wants. */
    private void requireUnpinned() {
        if (exported()) {
            throw Slots.bufferError("Existing exports of data: object cannot be re-sized");
        }
    }

    /** {@code bytearray * n}, which fails as a memory request and not as an oversized repetition. */
    private byte[] repeated(PyObject times) {
        int total = Sequences.scaled(value.length, Sequences.multiplier(times), null);
        if (total == 0) {
            return new byte[0];
        }
        byte[] out = new byte[total];
        for (int at = 0; at < total; ) {
            for (byte b : value) {
                out[at++] = b;
            }
        }
        return out;
    }
}
