package org.python.core;

import java.util.Arrays;
import java.util.Set;

/**
 * {@code _io.BytesIO}: octets held in memory rather than in a descriptor.
 *
 * <p>There is no translation here, which is the whole difference from {@link PyStringIO}: every row
 * counts octets, a write replaces exactly as many as it brings, and seeking past the end and writing
 * fills the gap with NUL. The buffer never shrinks except through {@code truncate}, and truncation
 * never extends it.
 */
final class PyBytesIO extends PyIOStream {

    private static final Members METHODS = Members.of(PyType.BYTES_IO)
            .add("read", PyBytesIO::read)
            .add("read1", PyBytesIO::read)
            .add("readinto", PyBytesIO::readinto)
            .add("readline", PyBytesIO::readline)
            .add("readlines", PyBytesIO::readlines)
            .add("write", PyBytesIO::write)
            .add("writelines", PyBytesIO::writelines)
            .add("seek", PyBytesIO::seek)
            .add("tell", PyBytesIO::tell)
            .add("truncate", PyBytesIO::truncate)
            .add("getvalue", PyBytesIO::getvalue)
            .add("getbuffer", PyBytesIO::getbuffer)
            .add("isatty", PyBytesIO::isatty)
            .add("readable", PyBytesIO::readable)
            .add("writable", PyBytesIO::writable)
            .add("seekable", PyBytesIO::seekable)
            .add("flush", PyBytesIO::flush)
            .add("fileno", PyBytesIO::fileno)
            .add("close", (self, args, kwNames) -> ((PyBytesIO) self).closeRow(args, kwNames))
            .add("__enter__", (self, args, kwNames) -> ((PyBytesIO) self).enter(args, kwNames))
            .add("__exit__", (self, args, kwNames) -> ((PyBytesIO) self).exit(args))
            .add("__iter__", PyBytesIO::iterRow)
            .add("__next__", PyBytesIO::nextRow)
            .addClassNamed("__new__", PyBytesIO::newRow)
            .add("__init__", PyBytesIO::initRow)
            .add("__getstate__", PyBytesIO::getStateRow)
            .add("__setstate__", PyBytesIO::setStateRow);

    private byte[] data = new byte[0];

    private int length;

    private long position;

    private boolean closed;

    /** The buffers still exported from {@link #getbuffer}, which pin the run against resizing. */
    private int exports;

    private PyBytesIO(PyType type) {
        super(type);
    }

    /** {@code BytesIO(initial_bytes=b'')}, whose one argument may be any bytes-like object. */
    static PyObject create(PyObject[] args, String[] kwNames) {
        return create(PyType.BYTES_IO, args, kwNames);
    }

    /** The same {@code BytesIO} with a class written over it as its type. */
    static PyObject create(PyType kind, PyObject[] args, String[] kwNames) {
        PyObject[] given = Arguments.unpackKeywords(
                kind.name(), args, kwNames, new String[] {"initial_bytes"}, 0, 1);
        PyBytesIO stream = new PyBytesIO(kind);
        // `io.BytesIO(None)` is an empty buffer in the reference: the creator reads only a bytes-like
        // object and treats the default the clinic writes as absent rather than as an octet sequence.
        if (given[0] != null && given[0] != PyNone.INSTANCE) {
            byte[] initial = octetsOf(given[0]);
            stream.data = initial.clone();
            stream.length = initial.length;
        }
        return stream;
    }

    /**
     * {@code io.BytesIO.__new__(cls)}: the empty buffer {@code bytesio_new} builds.
     *
     * <p>The creator reads neither arguments nor keywords — {@code io.BytesIO.__new__(io.BytesIO, b'x')}
     * is the empty buffer — and refuses a class that is not a subtype in the words of
     * {@code tp_new_wrapper}. This row is what {@code copyreg.__newobj__} reaches when a
     * {@code TarFile} holding a buffer is copied; without it the walk ends at {@code object.__new__},
     * which refuses to build a {@code BytesIO}.
     */
    private static PyObject newRow(PyObject kind, PyObject[] args, String[] kwNames) {
        if (!(kind instanceof PyType subtype)) {
            throw Slots.typeError(
                    "_io.BytesIO.__new__(X): X is not a type object (%s)", kind.getType().name());
        }
        if (!subtype.matches(PyType.BYTES_IO)) {
            throw Slots.typeError(
                    "_io.BytesIO.__new__(%s): %s is not a subtype of _io.BytesIO",
                    subtype.filedName(), subtype.filedName());
        }
        return create(subtype, new PyObject[0], null);
    }

    /**
     * {@code io.BytesIO.__init__(initial_bytes=b'')}: the row a subclass reaches through {@code
     * super().__init__(*args)}, since the creator above only serves a direct call of the class.
     */
    private static PyObject initRow(PyObject self, PyObject[] args, String[] kwNames) {
        PyObject[] given = Arguments.unpackKeywords(
                "BytesIO", args, kwNames, new String[] {"initial_bytes"}, 0, 1);
        PyBytesIO stream = (PyBytesIO) self;
        stream.refuseResize();
        stream.data = new byte[0];
        stream.length = 0;
        stream.position = 0;
        if (given[0] != null && given[0] != PyNone.INSTANCE) {
            byte[] initial = octetsOf(given[0]);
            stream.data = initial.clone();
            stream.length = initial.length;
        }
        return PyNone.INSTANCE;
    }

    /**
     * {@code io.BytesIO.__getstate__}: the contents, the cursor and the instance dictionary.
     *
     * <p>The reference writes the third item as {@code None} when nothing was filed beside the buffer,
     * which is the shape {@code __setstate__} accepts back; the buffer itself is a copy, so a later write
     * to either stream does not show in the other.
     */
    private static PyObject getStateRow(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.none("BytesIO.__getstate__()", args, kwNames);
        PyBytesIO stream = (PyBytesIO) self;
        stream.checkOpen();
        PyDict held = stream.attributeStore();
        return PyTuple.of(
                PyBytes.wrap(Arrays.copyOf(stream.data, stream.length)),
                PyInt.of(stream.position),
                held.size() == 0 ? PyNone.INSTANCE : held);
    }

    /** {@code BytesIO.__setstate__(state)}: the three items {@code __getstate__} wrote back. */
    private static PyObject setStateRow(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.exactlyOne("BytesIO.__setstate__()", args, kwNames);
        PyBytesIO stream = (PyBytesIO) self;
        stream.checkOpen();
        if (!(args[0] instanceof PyTuple state) || state.size() != 3) {
            throw Slots.typeError(
                    "_io.BytesIO.__setstate__ argument should be 3-tuple, got %s",
                    args[0].getType().name());
        }
        byte[] initial = octetsOf(state.at(0));
        java.math.BigInteger start = Numbers.asIndex(state.at(1));
        if (start.signum() < 0) {
            throw Slots.valueError("position value cannot be negative");
        }
        stream.data = initial.clone();
        stream.length = initial.length;
        stream.position = start.longValue();
        if (state.at(2) instanceof PyDict entries) {
            for (java.util.Map.Entry<PyObject, PyObject> entry : entries.getItems().entrySet()) {
                stream.attributeStore().put(entry.getKey(), entry.getValue());
            }
        } else if (state.at(2) != PyNone.INSTANCE) {
            throw Slots.typeError(
                    "third item of state should be a dict, got a %s",
                    state.at(2).getType().name());
        }
        return PyNone.INSTANCE;
    }

    /** What the writes accept, and what a wrong one refuses with the reference's sentence. */
    private static byte[] octetsOf(PyObject value) {
        // `PyObject_GetBuffer(obj, &buf, PyBUF_SIMPLE)`: a native exporter is read directly, and a
        // Python-level `__buffer__` (PEP 688) is invoked exactly once for the whole write.
        if (PyMemoryView.supportsBuffer(value)) {
            return PyMemoryView.bufferIfAny(value);
        }
        throw Slots.typeError(
                "a bytes-like object is required, not '%s'", value.getType().name());
    }

    @Override
    boolean closedFlag() {
        return closed;
    }

    @Override
    Set<String> notWritable() {
        return Set.of();
    }

    @Override
    Set<String> readOnly() {
        return Set.of("closed");
    }

    @Override
    public PyObject close() {
        refuseResize();
        closed = true;
        data = new byte[0];
        length = 0;
        position = 0;
        return PyNone.INSTANCE;
    }

    /** Refuse an operation a live export pins, in the reference's own words. */
    private void refuseResize() {
        if (exports > 0) {
            throw Slots.bufferError("Existing exports of data: object cannot be re-sized");
        }
    }

    /** The octet count of the exported run, fixed while a {@code getbuffer} view is alive. */
    int viewLength() {
        return length;
    }

    /** One octet of the exported run; only an index below {@link #viewLength} is asked. */
    int viewOctetAt(int index) {
        return data[index] & 0xff;
    }

    /** Write one octet of the exported run while a live view holds it. */
    void viewWriteOctet(int index, int value) {
        data[index] = (byte) value;
    }

    /** Count one more export over the run. */
    void takeExport() {
        exports++;
    }

    /** Give one export back, whether released directly or by a dropped view. */
    void dropExport() {
        if (exports > 0) {
            exports--;
        }
    }

    private PyObject closeRow(PyObject[] args, String[] kwNames) {
        Arguments.none("BytesIO.close()", args, kwNames);
        return close();
    }

    @Override
    public PyObject getAttr(String attribute) {
        return switch (attribute) {
            case "closed" -> PyBool.of(closed);
            default -> super.getAttr(attribute);
        };
    }

    @Override
    public PyObject iterator() {
        return this;
    }

    @Override
    public PyObject nextOrNull() {
        checkOpen();
        return readLine(-1);
    }

    private static PyObject nextRow(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.none("BytesIO.__next__()", args, kwNames);
        return ((PyBytesIO) self).stepped();
    }

    private static PyObject iterRow(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.none("BytesIO.__iter__()", args, kwNames);
        ((PyBytesIO) self).checkOpen();
        return self;
    }

    private static PyObject read(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.atMost("read", args, kwNames, 1);
        PyBytesIO stream = (PyBytesIO) self;
        stream.checkOpen();
        long wanted = args.length == 0 ? -1 : Numbers.optionalSize(args[0], -1);
        if (stream.position >= stream.length) {
            // A cursor past the end stays where it is; reading there is simply EOF.
            return PyBytes.wrap(new byte[0]);
        }
        int start = (int) stream.position;
        int end = wanted < 0
                ? stream.length
                : (int) Math.min((long) stream.length, start + wanted);
        byte[] answer = Arrays.copyOfRange(stream.data, start, end);
        stream.position = end;
        return PyBytes.wrap(answer);
    }

    /** {@code BytesIO.readinto(buffer)}: fill the caller's writable buffer from the cursor. */
    private static PyObject readinto(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("BytesIO.readinto()", kwNames);
        Arguments.exactlyOne("BytesIO.readinto()", args, kwNames);
        PyBytesIO stream = (PyBytesIO) self;
        stream.checkOpen();
        WritableBuffer target = WritableBuffer.of(args[0]);
        if (target == null) {
            throw Slots.typeError(
                    "readinto() argument must be read-write bytes-like object, not %s",
                    Slots.argumentName(args[0]));
        }
        int start = (int) Math.min(stream.position, stream.length);
        if (stream.position >= stream.length) {
            return PyInt.of(0);
        }
        int count = Math.min(stream.length - start, target.length());
        target.write(0, Arrays.copyOfRange(stream.data, start, start + count), count);
        stream.position = start + count;
        return PyInt.of(count);
    }

    private static PyObject readline(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.atMost("readline", args, kwNames, 1);
        PyBytesIO stream = (PyBytesIO) self;
        stream.checkOpen();
        long wanted = args.length == 0 ? -1 : Numbers.optionalSize(args[0], -1);
        PyObject line = stream.readLine(wanted);
        return line == null ? PyBytes.wrap(new byte[0]) : line;
    }

    /** The line at the cursor, or null at the end: the shared half of {@code readline} and iterate. */
    private PyObject readLine(long wanted) {
        if (position >= length) {
            return null;
        }
        if (wanted == 0) {
            return PyBytes.wrap(new byte[0]);
        }
        int start = (int) position;
        int end = start;
        while (end < length) {
            if (data[end] == '\n') {
                end++;
                break;
            }
            end++;
            if (wanted > 0 && end - start >= wanted) {
                break;
            }
        }
        position = end;
        return PyBytes.wrap(Arrays.copyOfRange(data, start, end));
    }

    private static PyObject readlines(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.atMost("readlines", args, kwNames, 1);
        PyBytesIO stream = (PyBytesIO) self;
        stream.checkOpen();
        long hint = args.length == 0 ? -1 : Numbers.optionalSize(args[0], -1);
        PyList answer = PyList.empty();
        long total = 0;
        while (true) {
            PyObject line = stream.readLine(-1);
            if (line == null) {
                return answer;
            }
            answer.add(line);
            total += ((PyBytes) line).getValue().length;
            if (hint > 0 && total >= hint) {
                return answer;
            }
        }
    }

    private static PyObject write(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.exactlyOne("BytesIO.write()", args, kwNames);
        PyBytesIO stream = (PyBytesIO) self;
        stream.checkOpen();
        byte[] written = octetsOf(args[0]);
        // A `__buffer__` may have closed the stream while it was being read (gh-143378).
        stream.checkOpen();
        if (written.length == 0) {
            // Writing nothing past the end must not extend the buffer with the gap a real write pads.
            return PyInt.of(0);
        }
        if (stream.position + written.length > Integer.MAX_VALUE) {
            throw Slots.overflowError("byte string is too large");
        }
        int at = (int) stream.position;
        if (at + written.length > stream.length) {
            // Growing the run is refused while a getbuffer view still points into it.
            stream.refuseResize();
        }
        stream.ensure(at + written.length);
        if (at > stream.length) {
            Arrays.fill(stream.data, stream.length, at, (byte) 0);
        }
        System.arraycopy(written, 0, stream.data, at, written.length);
        stream.position = at + written.length;
        stream.length = Math.max(stream.length, at + written.length);
        return PyInt.of(written.length);
    }

    /** Make room for {@code wanted} octets, which is the one place the array grows. */
    private void ensure(int wanted) {
        if (wanted <= data.length) {
            return;
        }
        data = Arrays.copyOf(data, Math.max(wanted, Math.max(16, data.length * 2)));
    }

    private static PyObject writelines(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.exactlyOne("BytesIO.writelines()", args, kwNames);
        PyBytesIO stream = (PyBytesIO) self;
        stream.checkOpen();
        PyIterator lines = Slots.iterator(args[0]);
        PyObject line;
        while ((line = lines.nextOrNull()) != null) {
            write(stream, new PyObject[] {line}, null);
        }
        return PyNone.INSTANCE;
    }

    private static PyObject seek(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("BytesIO.seek()", kwNames);
        Arguments.between("BytesIO.seek", args, kwNames, 1, 2);
        PyBytesIO stream = (PyBytesIO) self;
        stream.checkOpen();
        long pos = Numbers.size(args[0]);
        long whence = args.length < 2 ? 0 : Numbers.size(args[1]);
        if (pos < 0 && whence == 0) {
            // The reference refuses a negative absolute start and clamps the two relative forms: a
            // seek past the beginning from `current` or `end` lands at 0 rather than raising, which is
            // what `zipfile._EndRecData` asks of a short buffer.
            throw Slots.valueError("negative seek value %d", pos);
        }
        long base;
        switch ((int) whence) {
            case 0 -> base = 0;
            case 1 -> base = stream.position;
            case 2 -> base = stream.length;
            default -> throw Slots.valueError(
                    "invalid whence (%d, should be 0, 1 or 2)", whence);
        }
        long target = base + pos;
        stream.position = target < 0 ? 0 : target;
        return PyInt.of(stream.position);
    }

    private static PyObject tell(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.none("BytesIO.tell()", args, kwNames);
        PyBytesIO stream = (PyBytesIO) self;
        stream.checkOpen();
        return PyInt.of(stream.position);
    }

    private static PyObject truncate(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.atMost("truncate", args, kwNames, 1);
        PyBytesIO stream = (PyBytesIO) self;
        stream.checkOpen();
        long size = args.length == 0 ? stream.position : Numbers.optionalSize(args[0], stream.position);
        // Reading the argument may have closed the stream, and the reference notices.
        stream.checkOpen();
        if (size < 0) {
            throw Slots.valueError("negative size");
        }
        if (size < stream.length) {
            stream.refuseResize();
            stream.length = (int) size;
        }
        return PyInt.of(size);
    }

    private static PyObject getvalue(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.none("BytesIO.getvalue()", args, kwNames);
        PyBytesIO stream = (PyBytesIO) self;
        stream.checkOpen();
        return PyBytes.wrap(Arrays.copyOf(stream.data, stream.length));
    }

    /**
     * {@code getbuffer()}: a writable view over the octets the stream holds, pinned until released.
     *
     * <p>The view reads and writes the stream's own run, so a write through it reaches
     * {@code getvalue()}, and the export is counted until the view is released or dropped — the
     * reference's rule that a live export refuses a resize, which is why {@code write} only refuses
     * the shape-changing case. A dropped view gives its export back through the runtime's resource
     * guard, so {@code del view; gc.collect()} unblocks the stream just as {@code release()} does.
     */
    private static PyObject getbuffer(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.none("getbuffer", args, kwNames);
        PyBytesIO stream = (PyBytesIO) self;
        stream.checkOpen();
        return PyMemoryView.exported(stream);
    }

    private static PyObject isatty(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.none("BytesIO.isatty()", args, kwNames);
        ((PyBytesIO) self).checkOpen();
        return PyBool.FALSE;
    }

    private static PyObject readable(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.none("BytesIO.readable()", args, kwNames);
        ((PyBytesIO) self).checkOpen();
        return PyBool.TRUE;
    }

    private static PyObject writable(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.none("BytesIO.writable()", args, kwNames);
        ((PyBytesIO) self).checkOpen();
        return PyBool.TRUE;
    }

    private static PyObject seekable(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.none("BytesIO.seekable()", args, kwNames);
        ((PyBytesIO) self).checkOpen();
        return PyBool.TRUE;
    }

    private static PyObject flush(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.none("BytesIO.flush()", args, kwNames);
        ((PyBytesIO) self).checkOpen();
        return PyNone.INSTANCE;
    }

    private static PyObject fileno(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.none("BytesIO.fileno()", args, kwNames);
        throw Slots.unsupportedOperation("fileno");
    }

    @Override
    public String repr() {
        return "<"
                + getType().filedName()
                + " object at 0x"
                + Integer.toHexString(System.identityHashCode(this))
                + ">";
    }
}
