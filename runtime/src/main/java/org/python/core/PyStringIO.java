package org.python.core;

import java.util.Set;

/**
 * {@code _io.StringIO}: text held in memory rather than in a descriptor.
 *
 * <p>The buffer is kept already translated. {@code newline} decides that translation once, in the
 * constructor, and every write then goes through the same table — which is what makes {@code
 * getvalue()} of a stream built with {@code newline=None} answer the universal-newline form rather
 * than what was written. {@code newline=''} is the one mode that keeps the octets it was given and
 * only records which line endings it has seen.
 *
 * <p>The recorded endings are the {@code newlines} attribute, and they are collected from the
 * untranslated text so that a universal stream still reports {@code '\r\n'} rather than {@code '\n'}.
 * The tuple's order is fixed — carriage return, line feed, then the pair — because that is the order
 * CPython's scanner appends them in, not the order they were met.
 */
class PyStringIO extends PyIOStream {

    /** The three endings {@code newlines} can report, in the order the reference lists them. */
    private static final int CR = 1;
    private static final int LF = 2;
    private static final int CRLF = 4;

    private static final Members METHODS = Members.of(PyType.STRING_IO)
            .add("__init__", (self, args, kwNames) -> ((PyStringIO) self).initialize(args, kwNames))
            .add("read", PyStringIO::read)
            .add("readline", PyStringIO::readline)
            .add("readlines", PyStringIO::readlines)
            .add("write", PyStringIO::write)
            .add("writelines", PyStringIO::writelines)
            .add("seek", PyStringIO::seek)
            .add("tell", PyStringIO::tell)
            .add("truncate", PyStringIO::truncate)
            .add("getvalue", PyStringIO::getvalue)
            .addClassNamed("__new__", PyStringIO::newRow)
            .add("__getstate__", PyStringIO::getState)
            .add("__setstate__", PyStringIO::setState)
            .add("isatty", PyStringIO::isatty)
            .add("readable", PyStringIO::readable)
            .add("writable", PyStringIO::writable)
            .add("seekable", PyStringIO::seekable)
            .add("flush", PyStringIO::flush)
            .add("fileno", PyStringIO::fileno)
            .add("close", (self, args, kwNames) -> ((PyStringIO) self).closeRow(args, kwNames))
            .add("__enter__", (self, args, kwNames) -> ((PyStringIO) self).enter(args, kwNames))
            .add("__exit__", (self, args, kwNames) -> ((PyStringIO) self).exit(args))
            .add("__iter__", PyStringIO::iterRow)
            .add("__next__", PyStringIO::nextRow);

    private final StringBuilder buffer = new StringBuilder();

    private long position;

    private boolean closed;

    /** The newline the stream translates to: {@code "\n"}, {@code ""}, {@code null} or a spelling. */
    private String newline;

    /** Which of {@link #CR}, {@link #LF} and {@link #CRLF} the untranslated text has held. */
    private int endings;

    private PyStringIO(PyType type) {
        super(type);
    }

    /** {@code StringIO(initial_value='', newline='\n')}, whose two arguments are both optional. */
    static PyObject create(PyObject[] args, String[] kwNames) {
        return create(PyType.STRING_IO, args, kwNames);
    }

    /**
     * A class Python wrote over {@code StringIO}: the same body and the same two arguments, filed
     * under the subclass's type.
     *
     * <p>{@code doctest._SpoofOut} is one — {@code class _SpoofOut(StringIO)} — and its whole point is
     * that the inherited rows still answer for an object of the subclass, so the value has to be a
     * {@code PyStringIO} rather than a bare instance of the class.
     */
    static PyObject create(PyType type, PyObject[] args, String[] kwNames) {
        PyStringIO stream = new PyStringIO(type);
        stream.initialize(args, kwNames);
        return stream;
    }

    /**
     * {@code StringIO.__init__}: read the two arguments and reset the buffer to them.
     *
     * <p>It is the reference's body rather than the creator alone because a Python class written over
     * the type runs it after allocation — {@code class S(StringIO)} inherits it — and the reference's
     * `__init__` is what clears whatever the stream held, so running it twice is running it once.
     */
    private PyObject initialize(PyObject[] args, String[] kwNames) {
        PyObject[] given = Arguments.unpackKeywords(
                type.name(), args, kwNames, new String[] {"initial_value", "newline"}, 0, 2);
        String initial = "";
        if (given[0] != null && given[0] != PyNone.INSTANCE) {
            if (!(given[0] instanceof PyStr text)) {
                throw Slots.typeError(
                        "initial_value must be str or None, not %s", given[0].getType().name());
            }
            initial = text.getValue();
        }
        String newline = "\n";
        if (given[1] != null) {
            if (given[1] == PyNone.INSTANCE) {
                newline = null;
            } else if (!(given[1] instanceof PyStr spelling)) {
                throw Slots.typeError(
                        "newline must be str or None, not %s", given[1].getType().name());
            } else {
                newline = spelling.getValue();
                if (!newline.equals("\n")
                        && !newline.isEmpty()
                        && !newline.equals("\r")
                        && !newline.equals("\r\n")) {
                    throw Slots.valueError("illegal newline value: %s", Slots.repr(given[1]));
                }
            }
        }
        buffer.setLength(0);
        position = 0;
        closed = false;
        endings = 0;
        this.newline = newline;
        if (!initial.isEmpty()) {
            if (newline == null || newline.isEmpty()) {
                track(initial);
            }
            buffer.append(translate(initial));
        }
        return PyNone.INSTANCE;
    }

    /** The one table the three translation modes answer through. */
    private String translate(String text) {
        if (newline == null) {
            return text.replace("\r\n", "\n").replace('\r', '\n');
        }
        if (newline.isEmpty() || newline.equals("\n")) {
            return text;
        }
        return text.replace("\n", newline);
    }

    /** Record which endings the text held before it was translated, for {@code newlines}. */
    private void track(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\r') {
                if (i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                    endings |= CRLF;
                    i++;
                } else {
                    endings |= CR;
                }
            } else if (c == '\n') {
                endings |= LF;
            }
        }
    }

    /** {@code newlines}: None, the one ending, or the tuple of them in the reference's order. */
    private PyObject newlinesObject() {
        if (endings == 0) {
            return PyNone.INSTANCE;
        }
        if (endings == CR) {
            return PyStr.of("\r");
        }
        if (endings == LF) {
            return PyStr.of("\n");
        }
        if (endings == CRLF) {
            return PyStr.of("\r\n");
        }
        PyObject[] found = new PyObject[Integer.bitCount(endings)];
        int at = 0;
        if ((endings & CR) != 0) {
            found[at++] = PyStr.of("\r");
        }
        if ((endings & LF) != 0) {
            found[at++] = PyStr.of("\n");
        }
        if ((endings & CRLF) != 0) {
            found[at] = PyStr.of("\r\n");
        }
        return PyTuple.of(found);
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
        return Set.of("closed", "newlines", "line_buffering");
    }

    @Override
    public PyObject close() {
        closed = true;
        return PyNone.INSTANCE;
    }

    private PyObject closeRow(PyObject[] args, String[] kwNames) {
        Arguments.none("StringIO.close()", args, kwNames);
        return close();
    }

    @Override
    public PyObject getAttr(String attribute) {
        return switch (attribute) {
            case "closed" -> PyBool.of(closed);
            case "newlines" -> {
                checkGetter();
                yield newlinesObject();
            }
            case "line_buffering" -> PyBool.FALSE;
            default -> super.getAttr(attribute);
        };
    }

    @Override
    public PyObject iterator() {
        checkOpen();
        return this;
    }

    @Override
    public PyObject nextOrNull() {
        checkGetter();
        return readLine(-1);
    }

    private static PyObject nextRow(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.none("StringIO.__next__()", args, kwNames);
        return ((PyStringIO) self).stepped();
    }

    private static PyObject iterRow(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.none("StringIO.__iter__()", args, kwNames);
        ((PyStringIO) self).checkOpen();
        return self;
    }

    private static PyObject read(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.atMost("read", args, kwNames, 1);
        PyStringIO stream = (PyStringIO) self;
        stream.checkGetter();
        long wanted = args.length == 0 ? -1 : Numbers.optionalSize(args[0], -1);
        if (stream.position >= stream.buffer.length()) {
            // A cursor past the end stays where it is; reading there is simply EOF.
            return PyStr.of("");
        }
        int start = (int) stream.position;
        int end = wanted < 0
                ? stream.buffer.length()
                : (int) Math.min((long) stream.buffer.length(), start + wanted);
        String answer = stream.buffer.substring(start, end);
        stream.position = end;
        return PyStr.of(answer);
    }

    private static PyObject readline(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.atMost("readline", args, kwNames, 1);
        PyStringIO stream = (PyStringIO) self;
        stream.checkGetter();
        long wanted = args.length == 0 ? -1 : Numbers.optionalSize(args[0], -1);
        PyObject line = stream.readLine(wanted);
        return line == null ? PyStr.of("") : line;
    }

    /** The line at the cursor, or null at the end: the shared half of {@code readline} and iterate. */
    private PyObject readLine(long wanted) {
        if (position >= buffer.length()) {
            return null;
        }
        if (wanted == 0) {
            return PyStr.of("");
        }
        int start = (int) position;
        int limit = buffer.length();
        int end = start;
        while (end < limit) {
            char c = buffer.charAt(end++);
            boolean ended;
            if (newline == null || "\n".equals(newline)) {
                ended = c == '\n';
            } else if ("\r".equals(newline)) {
                ended = c == '\r';
            } else if ("\r\n".equals(newline)) {
                // The pair is one ending; a lone '\r' is ordinary text and the line runs on.
                ended = false;
                if (c == '\r' && end < limit && buffer.charAt(end) == '\n') {
                    end++;
                    ended = true;
                }
            } else {
                // newline='': universal recognition, but every ending is handed back as spelled.
                ended = c == '\n';
                if (c == '\r') {
                    if (end < limit && buffer.charAt(end) == '\n') {
                        end++;
                    }
                    ended = true;
                }
            }
            if (ended || (wanted > 0 && end - start >= wanted)) {
                break;
            }
        }
        position = end;
        return PyStr.of(buffer.substring(start, end));
    }

    private static PyObject readlines(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.atMost("readlines", args, kwNames, 1);
        PyStringIO stream = (PyStringIO) self;
        stream.checkOpen();
        long hint = args.length == 0 ? -1 : Numbers.optionalSize(args[0], -1);
        PyList answer = PyList.empty();
        long length = 0;
        while (true) {
            PyObject line = stream.readLine(-1);
            if (line == null) {
                return answer;
            }
            answer.add(line);
            length += ((PyStr) line).getValue().length();
            if (hint > 0 && length > hint) {
                return answer;
            }
        }
    }

    private static PyObject write(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.exactlyOne("StringIO.write()", args, kwNames);
        PyStringIO stream = (PyStringIO) self;
        stream.checkGetter();
        if (!(args[0] instanceof PyStr text)) {
            throw Slots.typeError(
                    "string argument expected, got '%s'", args[0].getType().name());
        }
        String raw = text.getValue();
        if (raw.isEmpty()) {
            // Writing nothing past the end must not extend the buffer with the gap a real write pads.
            return PyInt.of(0);
        }
        if (stream.newline == null || stream.newline.isEmpty()) {
            stream.track(raw);
        }
        String written = stream.translate(raw);
        if (stream.position > stream.buffer.length()) {
            if (stream.position > Integer.MAX_VALUE) {
                throw Slots.overflowError("string is too large");
            }
            while (stream.buffer.length() < stream.position) {
                stream.buffer.append('\0');
            }
            stream.buffer.append(written);
        } else {
            int at = (int) stream.position;
            int end = at + written.length();
            if (end <= stream.buffer.length()) {
                stream.buffer.replace(at, end, written);
            } else {
                stream.buffer.replace(at, stream.buffer.length(), written);
            }
        }
        stream.position += written.length();
        // The reference answers the number of characters handed in, not the number of UTF-16 units
        // Java counts them in: two astral characters are 2, not 4.
        return PyInt.of(raw.codePointCount(0, raw.length()));
    }

    private static PyObject writelines(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.exactlyOne("StringIO.writelines()", args, kwNames);
        PyStringIO stream = (PyStringIO) self;
        stream.checkGetter();
        PyIterator lines = Slots.iterator(args[0]);
        PyObject line;
        while ((line = lines.nextOrNull()) != null) {
            write(stream, new PyObject[] {line}, null);
        }
        return PyNone.INSTANCE;
    }

    private static PyObject seek(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("StringIO.seek()", kwNames);
        Arguments.between("StringIO.seek", args, kwNames, 1, 2);
        PyStringIO stream = (PyStringIO) self;
        stream.checkGetter();
        long pos = Numbers.size(args[0]);
        long whence = args.length < 2 ? 0 : Numbers.size(args[1]);
        long base;
        switch ((int) whence) {
            case 0 -> base = 0;
            case 1, 2 -> {
                // The reference refuses a relative seek that would need the cursor to move through
                // the newline table: only `seek(0, 1)` and `seek(0, 2)` are answered.
                if (pos != 0) {
                    throw Slots.osError("Can't do nonzero cur-relative seeks");
                }
                base = whence == 1 ? stream.position : stream.buffer.length();
            }
            default -> throw Slots.valueError("whence must be 0, 1 or 2");
        }
        long target = base + pos;
        if (target < 0) {
            throw Slots.valueError("Negative seek position %d", target);
        }
        stream.position = target;
        return PyInt.of(stream.position);
    }

    private static PyObject tell(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.none("StringIO.tell()", args, kwNames);
        PyStringIO stream = (PyStringIO) self;
        stream.checkGetter();
        return PyInt.of(stream.position);
    }

    private static PyObject truncate(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.atMost("truncate", args, kwNames, 1);
        PyStringIO stream = (PyStringIO) self;
        stream.checkGetter();
        long size = args.length == 0 ? stream.position : Numbers.optionalSize(args[0], stream.position);
        // Reading the argument may have closed the stream, and the reference notices.
        stream.checkOpen();
        if (size < 0) {
            throw Slots.valueError("negative size");
        }
        if (size < stream.buffer.length()) {
            stream.buffer.setLength((int) size);
        }
        return PyInt.of(size);
    }

    private static PyObject getvalue(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.none("StringIO.getvalue()", args, kwNames);
        PyStringIO stream = (PyStringIO) self;
        stream.checkGetter();
        return PyStr.of(stream.buffer.toString());
    }

    /**
     * {@code io.StringIO.__new__(cls)}: the empty buffer {@code stringio_new} builds.
     *
     * <p>It reads neither arguments nor keywords, refusing only a class that is not a subtype. This is
     * the row {@code copyreg.__newobj__} reaches while unpickling, since the inherited
     * {@code object.__new__} refuses to build a {@code StringIO}.
     */
    private static PyObject newRow(PyObject kind, PyObject[] args, String[] kwNames) {
        if (!(kind instanceof PyType subtype)) {
            throw Slots.typeError(
                    "_io.StringIO.__new__(X): X is not a type object (%s)", kind.getType().name());
        }
        if (!subtype.matches(PyType.STRING_IO)) {
            throw Slots.typeError(
                    "_io.StringIO.__new__(%s): %s is not a subtype of _io.StringIO",
                    subtype.filedName(), subtype.filedName());
        }
        return new PyStringIO(subtype);
    }

    /**
     * {@code StringIO.__getstate__}: the text, the newline spelling, the cursor and the instance
     * dictionary.
     *
     * <p>The third item is {@code None} when nothing was filed beside the buffer, which is the shape
     * {@code __setstate__} accepts back.
     */
    private static PyObject getState(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.none("StringIO.__getstate__()", args, kwNames);
        PyStringIO stream = (PyStringIO) self;
        stream.checkOpen();
        PyDict held = stream.attributeStore();
        return PyTuple.of(
                PyStr.of(stream.buffer.toString()),
                stream.newline == null ? PyNone.INSTANCE : PyStr.of(stream.newline),
                PyInt.of(stream.position),
                held.size() == 0 ? PyNone.INSTANCE : held);
    }

    /**
     * {@code StringIO.__setstate__}: the reference's pickle restore, which reruns {@code __init__} on
     * the first two items and then puts back the text it already translated and the position.
     */
    private static PyObject setState(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.exactlyOne("StringIO.__setstate__()", args, kwNames);
        PyStringIO stream = (PyStringIO) self;
        stream.checkOpen();
        PyObject state = args[0];
        if (!(state instanceof PyTuple tuple) || tuple.getArray().length < 4) {
            throw Slots.typeError(
                    "%.200s.__setstate__ argument should be 4-tuple, got %.200s",
                    stream.getType().name(), state.getType().name());
        }
        PyObject[] items = tuple.getArray();
        stream.initialize(new PyObject[] {items[0], items[1]}, null);
        // The text was translated once before being pickled, so it is restored as it stands rather
        // than through the newline table again.
        stream.buffer.setLength(0);
        if (items[0] instanceof PyStr text) {
            stream.buffer.append(text.getValue());
        }
        if (!(items[2] instanceof PyInt)) {
            throw Slots.typeError(
                    "third item of state must be an integer, got %.100s",
                    items[2].getType().name());
        }
        java.math.BigInteger positionValue = Numbers.asInteger(items[2]);
        if (positionValue.signum() < 0) {
            throw Slots.valueError("position value cannot be negative");
        }
        stream.position = positionValue.longValue();
        PyObject kept = items[3];
        if (kept != PyNone.INSTANCE) {
            PyDict extra = PyDict.bodyOf(kept);
            if (extra == null) {
                throw Slots.typeError(
                        "fourth item of state should be a dict, got a %.200s",
                        kept.getType().name());
            }
            for (PyObject key : extra.keys()) {
                stream.attributeStore().put(key, extra.get(key));
            }
        }
        return PyNone.INSTANCE;
    }

    private static PyObject isatty(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.none("StringIO.isatty()", args, kwNames);
        ((PyStringIO) self).checkOpen();
        return PyBool.FALSE;
    }

    private static PyObject readable(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.none("StringIO.readable()", args, kwNames);
        ((PyStringIO) self).checkGetter();
        return PyBool.TRUE;
    }

    private static PyObject writable(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.none("StringIO.writable()", args, kwNames);
        ((PyStringIO) self).checkGetter();
        return PyBool.TRUE;
    }

    private static PyObject seekable(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.none("StringIO.seekable()", args, kwNames);
        ((PyStringIO) self).checkGetter();
        return PyBool.TRUE;
    }

    private static PyObject flush(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.none("StringIO.flush()", args, kwNames);
        return PyNone.INSTANCE;
    }

    private static PyObject fileno(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.none("StringIO.fileno()", args, kwNames);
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
