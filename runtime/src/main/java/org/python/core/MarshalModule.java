package org.python.core;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code marshal}: Python's own serialisation format, as the reference writes it.
 *
 * <p>The format is not a document format but the shape of a {@code .pyc}, so the type codes and their
 * byte order are copied from {@code Python/marshal.c} rather than invented: the point of this module is
 * that bytes written here are read by the reference and the reference's bytes are read here. Every code
 * below is one {@code r_object} knows, including the ones this runtime never writes — {@code TYPE_INT64},
 * the {@code TYPE_FLOAT} text form, the interned string variants — because reading the reference's output
 * is half of the contract.
 *
 * <p>Code objects ({@code TYPE_CODE}) make up most of a real {@code .pyc}, so they are part of the
 * contract in both directions rather than a gap. Every value the record carries is asked for through
 * {@link PyCode}, and the object a stream describes is built by the front end this interpreter runs
 * ({@link CodeMarshalFormat}) — which is the same hand-in a {@code .pyc} payload goes through. What
 * that means in practice is that a record written under Stage A holds CPython 3.14 bytecode and the
 * reference reads it back, while one written under the native front end holds that front end's own
 * packing and only this runtime builds a body from it, exactly as its cache form is (D2). The buffer
 * forms ({@code bytearray}, {@code memoryview}) are written as {@code TYPE_STRING}, which is what the
 * reference does with them, and {@code allow_code} is the reference's own switch: false refuses a code
 * object on both halves with the reference's two sentences.
 *
 * <p>The version argument is not validated, and that is the reference's behaviour rather than an
 * oversight: {@code marshal.dumps(1, 5)} and {@code marshal.dumps(1, -1)} both answer, the writer asking
 * only "is this version at least 2" for binary floats and "at least 3" for the reference table. Version 4
 * adds the short ASCII string codes and version 5 is what {@code marshal.version} reports in 3.14.
 */
final class MarshalModule {

    private MarshalModule() {
    }

    // --- type codes ---------------------------------------------------------------------------

    private static final int TYPE_NULL = '0';
    private static final int TYPE_NONE = 'N';
    private static final int TYPE_FALSE = 'F';
    private static final int TYPE_TRUE = 'T';
    private static final int TYPE_STOPITER = 'S';
    private static final int TYPE_ELLIPSIS = '.';
    private static final int TYPE_INT = 'i';
    private static final int TYPE_INT64 = 'I';
    private static final int TYPE_FLOAT = 'f';
    private static final int TYPE_BINARY_FLOAT = 'g';
    private static final int TYPE_COMPLEX = 'x';
    private static final int TYPE_BINARY_COMPLEX = 'y';
    private static final int TYPE_LONG = 'l';
    private static final int TYPE_STRING = 's';
    private static final int TYPE_INTERNED = 't';
    private static final int TYPE_REF = 'r';
    private static final int TYPE_TUPLE = '(';

    /** A tuple of fewer than 256 items, written with a one octet count from version 4 on. */
    private static final int TYPE_SMALL_TUPLE = ')';
    private static final int TYPE_LIST = '[';
    private static final int TYPE_DICT = '{';
    private static final int TYPE_UNICODE = 'u';
    private static final int TYPE_SET = '<';
    private static final int TYPE_FROZENSET = '>';
    private static final int TYPE_SLICE = ':';
    private static final int TYPE_ASCII = 'a';
    private static final int TYPE_ASCII_INTERNED = 'A';
    private static final int TYPE_SHORT_ASCII = 'z';
    private static final int TYPE_SHORT_ASCII_INTERNED = 'Z';
    private static final int TYPE_CODE = 'c';

    private static final int FLAG_REF = 0x80;

    /** {@code marshal.version} in CPython 3.14, and the default of {@code dumps}. */
    private static final int VERSION = 5;

    private static final String[] DUMPS_NAMES = {"", "", "allow_code"};
    private static final String[] DUMP_NAMES = {"", "", "", "allow_code"};
    private static final String[] LOADS_NAMES = {"", "allow_code"};
    private static final String[] LOAD_NAMES = {"", "allow_code"};

    private static final BigInteger VERSION_TWO = BigInteger.valueOf(2);
    private static final BigInteger VERSION_THREE = BigInteger.valueOf(3);
    private static final BigInteger VERSION_FOUR = BigInteger.valueOf(4);
    private static final BigInteger VERSION_FIVE = BigInteger.valueOf(5);

    /** {@code MAX_MARSHAL_STACK_DEPTH} in {@code marshal.c}. */
    private static final int MAX_MARSHAL_STACK_DEPTH = 2000;

    // --- the module ---------------------------------------------------------------------------

    static PyModule newModule() {
        PyModule module = new PyModule("marshal");
        module.set(
                "__doc__",
                PyStr.of(
                        "This module contains functions that can read and write Python values in a"
                                + " binary format."));
        PyRuntime.markBuiltIn(module, "marshal");
        module.set("version", PyInt.of(VERSION));
        module.set(
                "dumps",
                new PyNativeFunction("dumps", MarshalModule::dumps)
                        .documented(
                                "dumps($module, value, version=version, /, *, allow_code=True)\n"
                                        + "--\n"
                                        + "\n"
                                        + "Return the bytes representation of a value."));
        module.set(
                "dump",
                new PyNativeFunction("dump", MarshalModule::dump)
                        .documented(
                                "dump($module, value, file, version=version, /, *, allow_code=True)\n"
                                        + "--\n"
                                        + "\n"
                                        + "Write the bytes representation of a value to a file."));
        module.set(
                "loads",
                new PyNativeFunction("loads", MarshalModule::loads)
                        .documented(
                                "loads($module, bytes, /, *, allow_code=True)\n"
                                        + "--\n"
                                        + "\n"
                                        + "Return the value represented by the given bytes."));
        module.set(
                "load",
                new PyNativeFunction("load", MarshalModule::load)
                        .documented(
                                "load($module, file, /, *, allow_code=True)\n"
                                        + "--\n"
                                        + "\n"
                                        + "Return the value read from an open file."));
        return module;
    }

    // --- the four entry points ----------------------------------------------------------------

    private static PyObject dumps(PyObject[] args, String[] kwNames) {
        PyObject[] given =
                Arguments.unpackKeywords("dumps", args, kwNames, DUMPS_NAMES, 1, 2);
        BigInteger version = given[1] == null ? BigInteger.valueOf(VERSION) : versionOf(given[1]);
        PyRuntime.raiseAuditEvent("marshal.dumps", given[0], PyInt.of(version.longValue()));
        return PyBytes.of(write(given[0], version, allowCode(given[2])));
    }

    private static PyObject dump(PyObject[] args, String[] kwNames) {
        PyObject[] given =
                Arguments.unpackKeywords("dump", args, kwNames, DUMP_NAMES, 2, 3);
        BigInteger version = given[2] == null ? BigInteger.valueOf(VERSION) : versionOf(given[2]);
        // `marshal.dump` announces the same `marshal.dumps` event the in-memory spelling does.
        PyRuntime.raiseAuditEvent("marshal.dumps", given[0], PyInt.of(version.longValue()));
        byte[] octets = write(given[0], version, allowCode(given[3]));
        writeTo(given[1], octets);
        return PyInt.of(octets.length);
    }

    private static PyObject loads(PyObject[] args, String[] kwNames) {
        PyObject[] given =
                Arguments.unpackKeywords("loads", args, kwNames, LOADS_NAMES, 1, 1);
        byte[] octets = PyMemoryView.bufferOctets(given[0]);
        PyRuntime.raiseAuditEvent("marshal.loads", PyBytes.of(octets));
        return read(new Input(octets), allowCode(given[1]));
    }

    private static PyObject load(PyObject[] args, String[] kwNames) {
        PyObject[] given =
                Arguments.unpackKeywords("load", args, kwNames, LOAD_NAMES, 1, 1);
        PyRuntime.raiseAuditEvent("marshal.load");
        return read(Input.ofFile(given[0]), allowCode(given[1]));
    }

    /**
     * {@code allow_code}, whose default is True.
     *
     * <p>CPython 3.14 added this keyword to both halves when it made reading marshal data an explicit
     * trust decision, and both halves here answer it with the reference's own sentences.
     */
    private static boolean allowCode(PyObject value) {
        return value == null || Slots.truth(value);
    }

    private static BigInteger versionOf(PyObject value) {
        return Numbers.asIndex(value);
    }

    private static PyObject read(Input input, boolean allowCode) {
        Reader reader = new Reader(input, allowCode);
        PyObject value = reader.object();
        if (value == null) {
            // TYPE_NULL outside a dictionary. The reference reports the sentinel as an error here.
            throw Slots.typeError("NULL object in marshal data for object");
        }
        return value;
    }

    private static byte[] write(PyObject value, BigInteger version, boolean allowCode) {
        Writer writer = new Writer(version, allowCode);
        writer.object(value);
        return writer.octets();
    }

    // --- writing ------------------------------------------------------------------------------

    /** A growable octet buffer with the three endiannesses {@code marshal.c} uses. */
    private static final class Writer {

        private final BigInteger version;
        private final boolean references;
        private final Map<PyObject, Integer> seen = new IdentityHashMap<>();
        private final Map<PyObject, Boolean> inProgress = new IdentityHashMap<>();
        private int refs;
        private int depth;
        private byte[] data = new byte[64];
        private int size;

        private final boolean allowCode;

        Writer(BigInteger version, boolean allowCode) {
            this.version = version;
            this.allowCode = allowCode;
            this.references = version.compareTo(VERSION_THREE) >= 0;
        }

        byte[] octets() {
            byte[] out = new byte[size];
            System.arraycopy(data, 0, out, 0, size);
            return out;
        }

        void object(PyObject value) {
            if (++depth > MAX_MARSHAL_STACK_DEPTH) {
                depth--;
                throw PyRaise.raise(
                        ExceptionTypes.VALUE_ERROR, "cannot marshal objects nested too deeply");
            }
            try {
                writeObject(value);
            } finally {
                depth--;
            }
        }

        private void writeObject(PyObject value) {
            if (value == PyNone.INSTANCE) {
                putByte(TYPE_NONE);
                return;
            }
            if (value == PyBool.TRUE) {
                putByte(TYPE_TRUE);
                return;
            }
            if (value == PyBool.FALSE) {
                putByte(TYPE_FALSE);
                return;
            }
            if (value == PyEllipsis.INSTANCE) {
                putByte(TYPE_ELLIPSIS);
                return;
            }
            if (value == ExceptionTypes.STOP_ITERATION) {
                putByte(TYPE_STOPITER);
                return;
            }
            // Which values the reference table holds is a question about the exact class: the reference
            // registers ints, floats, complexes, strings, tuples, lists, dicts, sets, slices, code
            // objects and bytes, and nothing that merely subclasses one of them.
            Class<?> kind = value.getClass();
            boolean registerable = kind == PyBytes.class
                    || kind == PyInt.class
                    || kind == PyFloat.class
                    || kind == PyComplex.class
                    || kind == PyStr.class
                    || kind == PyTuple.class
                    || kind == PyList.class
                    || kind == PyDict.class
                    || kind == PySlice.class
                    || kind == PySet.class
                    || kind == PyFrozenSet.class
                    || value instanceof PyCode;

            boolean flag = false;
            if (references) {
                Integer prior = seen.get(value);
                if (prior != null) {
                    if (inProgress.containsKey(value)) {
                        throw PyRaise.raise(
                                ExceptionTypes.VALUE_ERROR, "cannot marshal recursion object");
                    }
                    putByte(TYPE_REF);
                    putInt(prior);
                    return;
                }
                if (registerable) {
                    flag = true;
                    seen.put(value, refs++);
                    if (value instanceof PySlice || value instanceof PyCode) {
                        inProgress.put(value, Boolean.TRUE);
                    }
                }
            }

            // A buffer argument is written as TYPE_STRING. Exact bytes was registered above, so a
            // repeated one is a TYPE_REF; the mutable exporters and a subclass of bytes are written
            // whole and never registered, because what is written is a copy of the octets rather than
            // the argument itself. A Python class that files `__buffer__` (PEP 688) is asked for its
            // view here, which is the one place a marshal walk can run user code.
            if (value instanceof PyBytes || value instanceof PyByteArray
                    || value instanceof PyMemoryView || value instanceof PyArray
                    || PyMemoryView.supportsBuffer(value)) {
                byte[] octets = PyMemoryView.bufferIfAny(value);
                if (octets == null) {
                    throw PyRaise.raise(ExceptionTypes.VALUE_ERROR, "unmarshallable object");
                }
                putByte(TYPE_STRING | (flag ? FLAG_REF : 0));
                putInt(octets.length);
                putBytes(octets, 0, octets.length);
                return;
            }

            if (value.getClass() == PyInt.class) {
                putInteger(((PyInt) value).getValue(), flag);
                return;
            }
            if (value.getClass() == PyFloat.class) {
                double real = ((PyFloat) value).getValue();
                if (version.compareTo(VERSION_TWO) >= 0) {
                    putByte(TYPE_BINARY_FLOAT | (flag ? FLAG_REF : 0));
                    putDouble(real);
                } else {
                    putByte(TYPE_FLOAT | (flag ? FLAG_REF : 0));
                    putLegacyFloat(real);
                }
                return;
            }
            if (value.getClass() == PyComplex.class) {
                PyComplex number = (PyComplex) value;
                if (version.compareTo(VERSION_TWO) >= 0) {
                    putByte(TYPE_BINARY_COMPLEX | (flag ? FLAG_REF : 0));
                    putDouble(number.real());
                    putDouble(number.imaginary());
                } else {
                    putByte(TYPE_COMPLEX | (flag ? FLAG_REF : 0));
                    putLegacyFloat(number.real());
                    putLegacyFloat(number.imaginary());
                }
                return;
            }
            if (value.getClass() == PyStr.class) {
                PyStr text = (PyStr) value;
                byte[] octets = utf8(text.getValue());
                boolean ascii = octets.length == text.getValue().length();
                // Version 4 adds the ASCII codes and, for an ASCII string, writes the interned
                // variant when the value is interned; the longer and non-ASCII forms keep the
                // TYPE_INTERNED/TYPE_UNICODE pair version 3 introduced.
                boolean interned = text.isInterned()
                        && version.compareTo(VERSION_THREE) >= 0;
                int code;
                if (ascii && version.compareTo(VERSION_FOUR) >= 0) {
                    if (octets.length < 256) {
                        code = interned ? TYPE_SHORT_ASCII_INTERNED : TYPE_SHORT_ASCII;
                        putByte(code | (flag ? FLAG_REF : 0));
                        putByte(octets.length);
                    } else {
                        code = interned ? TYPE_ASCII_INTERNED : TYPE_ASCII;
                        putByte(code | (flag ? FLAG_REF : 0));
                        putInt(octets.length);
                    }
                } else {
                    code = interned ? TYPE_INTERNED : TYPE_UNICODE;
                    putByte(code | (flag ? FLAG_REF : 0));
                    putInt(octets.length);
                }
                putBytes(octets, 0, octets.length);
                return;
            }
            if (value.getClass() == PyTuple.class) {
                PyTuple tuple = (PyTuple) value;
                if (version.compareTo(VERSION_FOUR) >= 0 && tuple.size() < 256) {
                    putByte(TYPE_SMALL_TUPLE | (flag ? FLAG_REF : 0));
                    putByte(tuple.size());
                } else {
                    putByte(TYPE_TUPLE | (flag ? FLAG_REF : 0));
                    putInt(tuple.size());
                }
                for (int i = 0; i < tuple.size(); i++) {
                    object(tuple.at(i));
                }
                return;
            }
            if (value.getClass() == PyList.class) {
                PyList list = (PyList) value;
                putByte(TYPE_LIST | (flag ? FLAG_REF : 0));
                putInt(list.size());
                for (int i = 0; i < list.size(); i++) {
                    object(list.at(i));
                }
                return;
            }
            if (value.getClass() == PyDict.class) {
                PyDict dict = (PyDict) value;
                putByte(TYPE_DICT | (flag ? FLAG_REF : 0));
                for (PyObject key : dict.keys()) {
                    object(key);
                    object(dict.get(key));
                }
                putByte(TYPE_NULL);
                return;
            }
            if (value.getClass() == PySlice.class) {
                PySlice slice = (PySlice) value;
                try {
                    if (version.compareTo(VERSION_FIVE) < 0) {
                        throw PyRaise.raise(ExceptionTypes.VALUE_ERROR, "unmarshallable object");
                    }
                    putByte(TYPE_SLICE | (flag ? FLAG_REF : 0));
                    object(slice.start());
                    object(slice.stop());
                    object(slice.step());
                    return;
                } finally {
                    inProgress.remove(value);
                }
            }
            if (value.getClass() == PySet.class || value.getClass() == PyFrozenSet.class) {
                PySet set = (PySet) value;
                boolean frozen = value instanceof PyFrozenSet;
                putByte((frozen ? TYPE_FROZENSET : TYPE_SET) | (flag ? FLAG_REF : 0));
                int length = set.size();
                putInt(length);
                // The reference walks a set iterator, which refuses to continue once the set's
                // entry count has changed — a `__buffer__` written below can run user code that
                // does exactly that. The items are copied so the size test is the only thing that
                // decides, as it is for `set_next`.
                Object[] items = set.items.toArray();
                for (int i = 0; i < length; i++) {
                    if (set.size() != length) {
                        throw PyRaise.raise(
                                ExceptionTypes.RUNTIME_ERROR, "set changed size during iteration");
                    }
                    object((PyObject) items[i]);
                }
                if (set.size() != length) {
                    throw PyRaise.raise(
                            ExceptionTypes.RUNTIME_ERROR, "set changed size during iteration");
                }
                return;
            }
            if (value instanceof PyCode code) {
                if (!allowCode) {
                    throw PyRaise.raise(
                            ExceptionTypes.VALUE_ERROR, "marshalling code objects is disallowed");
                }
                // The record is the reference's field order, and every value in it is the code object's
                // own: the five counts and the flags, then the body and the two runs it indexes, the
                // localsplus pair, the three names, the first line and the two tables. What the three
                // byte runs mean is the front end's business (D2): Stage A's are CPython 3.14's, and the
                // native front end's are its own packing, which is why a record read back is built by
                // the installed front end rather than by a reader here (CodeMarshalFormat).
                putByte(TYPE_CODE | (flag ? FLAG_REF : 0));
                try {
                    putInt(code.argCount());
                    putInt(code.posOnlyArgCount());
                    putInt(code.kwOnlyArgCount());
                    putInt(code.stackSize());
                    putInt(code.flags());
                    object(value.getAttr("co_code"));
                    object(code.constants());
                    object(code.names());
                    object(code.localNames());
                    object(code.localKinds());
                    object(PyStr.of(code.fileName()));
                    object(PyStr.of(code.name()));
                    object(PyStr.of(code.qualName()));
                    putInt(code.firstLine());
                    object(value.getAttr("co_linetable"));
                    object(value.getAttr("co_exceptiontable"));
                } finally {
                    inProgress.remove(value);
                }
                return;
            }
            throw PyRaise.raise(ExceptionTypes.VALUE_ERROR, "unmarshallable object");
        }

        /**
         * Integers are 32 bits when they fit, and otherwise the base-2<sup>15</sup> digit form.
         *
         * <p>{@code TYPE_INT64} is absent from the writer because the reference stopped writing it: a
         * value wider than an {@code int} goes straight to {@code TYPE_LONG}. The reader still knows
         * the code, because a stream from an older writer may carry one.
         */
        private void putInteger(BigInteger number, boolean flag) {
            if (number.bitLength() < 32) {
                putByte(TYPE_INT | (flag ? FLAG_REF : 0));
                putInt(number.intValue());
                return;
            }
            putByte(TYPE_LONG | (flag ? FLAG_REF : 0));
            BigInteger magnitude = number.abs();
            int digits = (magnitude.bitLength() + 14) / 15;
            putInt(number.signum() < 0 ? -digits : digits);
            for (int i = 0; i < digits; i++) {
                int digit = magnitude.shiftRight(15 * i).and(BigInteger.valueOf(0x7fff)).intValue();
                putByte(digit & 0xff);
                putByte((digit >>> 8) & 0xff);
            }
        }

        private void putLegacyFloat(double number) {
            String text;
            if (Double.isNaN(number)) {
                text = "nan";
            } else if (Double.isInfinite(number)) {
                text = number > 0 ? "inf" : "-inf";
            } else {
                text = Double.toString(number);
            }
            byte[] octets = text.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            putByte(octets.length);
            putBytes(octets, 0, octets.length);
        }

        private void putInt(int value) {
            putByte(value & 0xff);
            putByte((value >>> 8) & 0xff);
            putByte((value >>> 16) & 0xff);
            putByte((value >>> 24) & 0xff);
        }

        private void putDouble(double value) {
            long bits = Double.doubleToLongBits(value);
            for (int i = 0; i < 8; i++) {
                putByte((int) ((bits >>> (8 * i)) & 0xff));
            }
        }

        private void putByte(int value) {
            if (size == data.length) {
                byte[] grown = new byte[data.length * 2];
                System.arraycopy(data, 0, grown, 0, size);
                data = grown;
            }
            data[size++] = (byte) value;
        }

        private void putBytes(byte[] source, int from, int count) {
            for (int i = 0; i < count; i++) {
                putByte(source[from + i]);
            }
        }
    }

    // --- reading ------------------------------------------------------------------------------

    /** The bytes a {@code load} or {@code loads} reads, in whichever of the two shapes it arrived. */
    private static final class Input {

        private final byte[] data;
        private int at;
        private final PyObject read;
        private final PyObject readinto;

        Input(byte[] data) {
            this.data = data;
            this.read = null;
            this.readinto = null;
        }

        private Input(PyObject read, PyObject readinto) {
            this.data = null;
            this.read = read;
            this.readinto = readinto;
        }

        /**
         * A file-backed source: each request asks the file for exactly the octets it needs, so the rest
         * of the file is still there for the next {@code load} — which is how the reference's byte at a
         * time reader leaves it.
         *
         * <p>The reference prefers {@code readinto} when the object has it, and it is the only route by
         * which a stream can be caught over-reporting: a {@code readinto} that claims more than it was
         * given is the reference's own {@code ValueError}, not a value silently taken on trust.
         */
        static Input ofFile(PyObject file) {
            PyObject readinto;
            try {
                readinto = Slots.getAttr(file, "readinto");
            } catch (PyRaise absent) {
                readinto = null;
            }
            return new Input(Slots.getAttr(file, "read"), readinto);
        }

        int readByte() {
            if (data != null) {
                if (at >= data.length) {
                    throw eof("EOF read where object expected");
                }
                return data[at++] & 0xff;
            }
            byte[] one = new byte[1];
            read(one, 0, 1);
            return one[0] & 0xff;
        }

        void read(byte[] into, int offset, int count) {
            if (data != null) {
                if (count > data.length - at) {
                    throw eof("marshal data too short");
                }
                System.arraycopy(data, at, into, offset, count);
                at += count;
                return;
            }
            if (readinto != null) {
                PyByteArray buffer = PyByteArray.wrap(new byte[count]);
                PyObject answer =
                        Slots.call(readinto, new PyObject[] {buffer}, null);
                long filled = Numbers.asIndex(answer).longValue();
                if (filled > count) {
                    throw Slots.valueError(
                            "read() returned too much data: %d bytes requested, %d returned",
                            count, filled);
                }
                if (filled != count) {
                    // A short read (nought at end of file included) is what the reference reports for
                    // a stream that ended inside an object.
                    throw eof("EOF read where not expected");
                }
                System.arraycopy(PyMemoryView.bufferOctets(buffer), 0, into, offset, count);
                return;
            }
            int got = 0;
            while (got < count) {
                PyObject chunk = Slots.call(read, new PyObject[] {PyInt.of(count - got)}, null);
                if (chunk instanceof PyStr) {
                    throw Slots.typeError("file.read() returned not bytes but str");
                }
                byte[] octets;
                try {
                    octets = PyMemoryView.bufferOctets(chunk);
                } catch (PyRaise refused) {
                    throw Slots.typeError(
                            "file.read() returned not bytes but %s", chunk.getType().filedName());
                }
                if (octets.length == 0) {
                    throw eof("marshal data too short");
                }
                int take = Math.min(octets.length, count - got);
                System.arraycopy(octets, 0, into, offset + got, take);
                got += take;
                if (take < octets.length) {
                    // A file object that answered more than it was asked for; the surplus cannot be put
                    // back, so it is discarded rather than silently mistaken for the next object.
                    break;
                }
            }
        }
    }

    private static final class Reader {

        private final Input input;
        private final boolean allowCode;
        private final List<PyObject> refs = new ArrayList<>();
        private int depth;

        Reader(Input input, boolean allowCode) {
            this.input = input;
            this.allowCode = allowCode;
        }

        PyObject object() {
            if (++depth > MAX_MARSHAL_STACK_DEPTH) {
                depth--;
                throw bad("bad marshal data (nested too deeply)");
            }
            try {
                return readObject();
            } finally {
                depth--;
            }
        }

        private PyObject readObject() {
            int code = input.readByte();
            int flag = code & FLAG_REF;
            int type = code & ~FLAG_REF;

            if (type == TYPE_NULL) {
                if (flag != 0) {
                    throw bad("bad marshal data (unknown type code)");
                }
                return null;
            }
            if (type == TYPE_REF) {
                int index = int32();
                if (index < 0 || index >= refs.size()) {
                    throw bad("bad marshal data (invalid reference)");
                }
                PyObject target = refs.get(index);
                if (target == null) {
                    throw bad("bad marshal data (invalid reference)");
                }
                return target;
            }
            if (type == TYPE_NONE) {
                return PyNone.INSTANCE;
            }
            if (type == TYPE_TRUE) {
                return PyBool.TRUE;
            }
            if (type == TYPE_FALSE) {
                return PyBool.FALSE;
            }
            if (type == TYPE_ELLIPSIS) {
                return PyEllipsis.INSTANCE;
            }
            if (type == TYPE_STOPITER) {
                return ExceptionTypes.STOP_ITERATION;
            }
            if (type == TYPE_INT) {
                return checked(PyInt.of(int32()), flag);
            }
            if (type == TYPE_INT64) {
                return checked(PyInt.of(int64()), flag);
            }
            if (type == TYPE_LONG) {
                return checked(longValue(), flag);
            }
            if (type == TYPE_BINARY_FLOAT) {
                return checked(PyFloat.of(double64()), flag);
            }
            if (type == TYPE_FLOAT) {
                return checked(PyFloat.of(legacyFloat()), flag);
            }
            if (type == TYPE_BINARY_COMPLEX) {
                double real = double64();
                return checked(PyComplex.of(real, double64()), flag);
            }
            if (type == TYPE_COMPLEX) {
                double real = legacyFloat();
                return checked(PyComplex.of(real, legacyFloat()), flag);
            }
            if (type == TYPE_STRING) {
                int length = length();
                byte[] octets = new byte[length];
                input.read(octets, 0, length);
                return checked(PyBytes.wrap(octets), flag);
            }
            if (type == TYPE_UNICODE || type == TYPE_INTERNED) {
                return checked(text(length(), type == TYPE_INTERNED), flag);
            }
            if (type == TYPE_ASCII || type == TYPE_ASCII_INTERNED) {
                return checked(ascii(length(), type == TYPE_ASCII_INTERNED), flag);
            }
            if (type == TYPE_SHORT_ASCII || type == TYPE_SHORT_ASCII_INTERNED) {
                return checked(
                        ascii(input.readByte(), type == TYPE_SHORT_ASCII_INTERNED), flag);
            }
            if (type == TYPE_TUPLE || type == TYPE_SMALL_TUPLE) {
                int length = type == TYPE_SMALL_TUPLE ? input.readByte() : length();
                PyTuple tuple = PyTuple.filling(length);
                register(tuple, flag);
                for (int i = 0; i < length; i++) {
                    PyObject item = object();
                    if (item == null) {
                        throw Slots.typeError("NULL object in marshal data for tuple");
                    }
                    tuple.fill(i, item);
                }
                return tuple;
            }
            if (type == TYPE_LIST) {
                int length = length();
                PyList list = PyList.empty();
                register(list, flag);
                for (int i = 0; i < length; i++) {
                    PyObject item = object();
                    if (item == null) {
                        throw Slots.typeError("NULL object in marshal data for list");
                    }
                    list.add(item);
                }
                return list;
            }
            if (type == TYPE_DICT) {
                PyDict dict = PyDict.empty();
                register(dict, flag);
                for (;;) {
                    PyObject key = object();
                    if (key == null) {
                        return dict;
                    }
                    PyObject value = object();
                    if (value == null) {
                        throw Slots.typeError("NULL object in marshal data for dict");
                    }
                    dict.put(key, value);
                }
            }
            if (type == TYPE_SLICE) {
                int index = flag != 0 ? reserved() : -1;
                PyObject start = object();
                PyObject stop = object();
                PyObject step = object();
                if (start == null || stop == null || step == null) {
                    throw bad("bad marshal data (invalid reference)");
                }
                PySlice slice = PySlice.of(start, stop, step);
                if (index >= 0) {
                    refs.set(index, slice);
                }
                return slice;
            }
            if (type == TYPE_SET || type == TYPE_FROZENSET) {
                int length = length();
                PySet set = PySet.empty();
                int index = type == TYPE_FROZENSET
                        ? (flag != 0 ? reserved() : -1)
                        : register(set, flag);
                for (int i = 0; i < length; i++) {
                    PyObject item = object();
                    if (item == null) {
                        throw Slots.typeError("NULL object in marshal data for set");
                    }
                    set.add(item);
                }
                if (type == TYPE_SET) {
                    return set;
                }
                PyFrozenSet frozen = PyFrozenSet.of(set.items.toArray(new PyObject[0]));
                if (index >= 0) {
                    // A frozen set cannot be filled, so the table held its builder. Nothing a Python
                    // program can build refers back to a frozenset under construction, so the swap is
                    // only visible to a hand-made stream.
                    refs.set(index, frozen);
                }
                return frozen;
            }
            if (type == TYPE_CODE) {
                if (!allowCode) {
                    throw PyRaise.raise(
                            ExceptionTypes.VALUE_ERROR,
                            "unmarshalling code objects is disallowed");
                }
                CodeMarshalFormat format = PyRuntime.codeMarshalFormat();
                if (format == null) {
                    throw PyRaise.raise(
                            ExceptionTypes.VALUE_ERROR,
                            "cannot unmarshal code objects: no front end is installed to build one");
                }
                // The reference's r_object order. The record says nothing about which front end's
                // instruction stream it holds, so the object is built by the one this interpreter runs
                // — which is also what makes Stage A's records the reference's own and the native
                // front end's records this runtime's alone.
                int index = flag == 0 ? -1 : reserved();
                int argCount = int32();
                int posOnlyArgCount = int32();
                int kwOnlyArgCount = int32();
                int stackSize = int32();
                int flags = int32();
                PyBytes coCode = bytesField("co_code");
                PyTuple constants = tupleField("co_consts");
                PyTuple names = tupleField("co_names");
                PyTuple localsPlusNames = tupleField("co_localsplusnames");
                PyBytes localsPlusKinds = bytesField("co_localspluskinds");
                String fileName = textField("co_filename");
                String name = textField("co_name");
                String qualName = textField("co_qualname");
                int firstLine = int32();
                PyBytes lineTable = bytesField("co_linetable");
                PyBytes exceptionTable = bytesField("co_exceptiontable");
                PyObject built;
                try {
                    built = (PyObject) format.decode(
                            new CodeMarshalFormat.Fields(
                                    argCount,
                                    posOnlyArgCount,
                                    kwOnlyArgCount,
                                    // init_code refuses to build a frame that cannot hold a value.
                                    stackSize == 0 ? 1 : stackSize,
                                    flags,
                                    coCode,
                                    constants,
                                    names,
                                    localsPlusNames,
                                    localsPlusKinds,
                                    fileName,
                                    name,
                                    qualName,
                                    firstLine,
                                    lineTable,
                                    exceptionTable));
                } catch (PyRaise refused) {
                    throw refused;
                } catch (RuntimeException malformed) {
                    throw bad("bad marshal data (" + malformed.getMessage() + ")");
                }
                if (index >= 0) {
                    refs.set(index, built);
                }
                return built;
            }
            throw bad("bad marshal data (unknown type code)");
        }

        private int register(PyObject value, int flag) {
            if (flag == 0) {
                return -1;
            }
            refs.add(value);
            return refs.size() - 1;
        }

        /** Claim the slot a code object will occupy, so a constant may refer back to it. */
        private int reserved() {
            refs.add(null);
            return refs.size() - 1;
        }

        /** One field of a {@code TYPE_CODE} record whose reference reader checks the type. */
        private PyBytes bytesField(String field) {
            PyObject value = object();
            if (value == null) {
                throw Slots.typeError("NULL object in marshal data for %s", field);
            }
            if (!(value instanceof PyBytes bytes)) {
                throw Slots.typeError(
                        "bad marshal data (%s must be bytes, not %s)",
                        field, value.getType().filedName());
            }
            return bytes;
        }

        private PyTuple tupleField(String field) {
            PyObject value = object();
            if (value == null) {
                throw Slots.typeError("NULL object in marshal data for %s", field);
            }
            if (!(value instanceof PyTuple tuple)) {
                throw Slots.typeError(
                        "bad marshal data (%s must be a tuple, not %s)",
                        field, value.getType().filedName());
            }
            return tuple;
        }

        private String textField(String field) {
            PyObject value = object();
            if (value == null) {
                throw Slots.typeError("NULL object in marshal data for %s", field);
            }
            if (!(value instanceof PyStr text)) {
                throw Slots.typeError(
                        "bad marshal data (%s must be str, not %s)",
                        field, value.getType().filedName());
            }
            return text.getValue();
        }

        private PyObject checked(PyObject value, int flag) {
            register(value, flag);
            return value;
        }

        private PyObject text(int length, boolean interned) {
            byte[] octets = new byte[length];
            input.read(octets, 0, length);
            String value = utf8(octets);
            return interned ? PyStr.interned(value) : PyStr.of(value);
        }

        private PyObject ascii(int length, boolean interned) {
            byte[] octets = new byte[length];
            input.read(octets, 0, length);
            char[] text = new char[length];
            for (int i = 0; i < length; i++) {
                text[i] = (char) (octets[i] & 0xff);
            }
            String value = new String(text);
            return interned ? PyStr.interned(value) : PyStr.of(value);
        }

        private int length() {
            int length = int32();
            if (length < 0) {
                throw bad("bad marshal data (negative length)");
            }
            return length;
        }

        private PyObject longValue() {
            int digits = int32();
            boolean negative = digits < 0;
            if (negative) {
                digits = -digits;
            }
            if (digits > 10_000_000) {
                throw bad("bad marshal data (long too large)");
            }
            BigInteger value = BigInteger.ZERO;
            int top = 0;
            for (int i = 0; i < digits; i++) {
                int digit = (input.readByte() & 0xff) | ((input.readByte() & 0xff) << 8);
                // One base-2**15 digit is one 16-bit word with its top bit clear.
                if ((digit & 0x8000) != 0) {
                    throw bad("bad marshal data (digit out of range in long)");
                }
                top = digit;
                value = value.or(BigInteger.valueOf(digit).shiftLeft(15 * i));
            }
            // A long with more than one digit whose top digit is zero is not a value the reference
            // would have written, and reading it would leave two spellings of the same number.
            if (digits > 1 && top == 0) {
                throw bad("bad marshal data (unnormalized long data)");
            }
            return PyInt.of(negative ? value.negate() : value);
        }

        private int int32() {
            byte[] octets = new byte[4];
            input.read(octets, 0, 4);
            return (octets[0] & 0xff)
                    | ((octets[1] & 0xff) << 8)
                    | ((octets[2] & 0xff) << 16)
                    | ((octets[3] & 0xff) << 24);
        }

        private long int64() {
            byte[] octets = new byte[8];
            input.read(octets, 0, 8);
            long value = 0;
            for (int i = 7; i >= 0; i--) {
                value = (value << 8) | (octets[i] & 0xff);
            }
            return value;
        }

        private double double64() {
            long bits = 0;
            byte[] octets = new byte[8];
            input.read(octets, 0, 8);
            for (int i = 7; i >= 0; i--) {
                bits = (bits << 8) | (octets[i] & 0xff);
            }
            return Double.longBitsToDouble(bits);
        }

        private double legacyFloat() {
            int length = input.readByte();
            byte[] octets = new byte[length];
            input.read(octets, 0, length);
            String text = new String(octets, java.nio.charset.StandardCharsets.US_ASCII).trim();
            if (text.equalsIgnoreCase("inf") || text.equalsIgnoreCase("infinity")
                    || text.equals("+inf")) {
                return Double.POSITIVE_INFINITY;
            }
            if (text.equalsIgnoreCase("-inf") || text.equalsIgnoreCase("-infinity")) {
                return Double.NEGATIVE_INFINITY;
            }
            if (text.equalsIgnoreCase("nan") || text.equalsIgnoreCase("-nan")) {
                return Double.NaN;
            }
            try {
                return Double.parseDouble(text);
            } catch (NumberFormatException malformed) {
                throw bad("bad marshal data (invalid float)");
            }
        }
    }

    // --- the two error shapes -------------------------------------------------------------------

    private static PyRaise eof(String message) {
        return PyRaise.raise(ExceptionTypes.EOF_ERROR, message);
    }

    private static PyRaise bad(String message) {
        return PyRaise.raise(ExceptionTypes.VALUE_ERROR, message);
    }

    // --- text -----------------------------------------------------------------------------------

    /**
     * UTF-8 with {@code surrogatepass}, which is what {@code marshal.c} uses: a lone surrogate is
     * written as its three-byte form rather than refused, because a string from a marshal stream may
     * legitimately hold one.
     */
    private static byte[] utf8(String text) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(text.length() + 8);
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            int point;
            if (Character.isHighSurrogate(ch) && i + 1 < text.length()
                    && Character.isLowSurrogate(text.charAt(i + 1))) {
                point = Character.toCodePoint(ch, text.charAt(++i));
            } else {
                point = ch;
            }
            if (point < 0x80) {
                out.write(point);
            } else if (point < 0x800) {
                out.write(0xc0 | (point >>> 6));
                out.write(0x80 | (point & 0x3f));
            } else if (point < 0x10000) {
                out.write(0xe0 | (point >>> 12));
                out.write(0x80 | ((point >>> 6) & 0x3f));
                out.write(0x80 | (point & 0x3f));
            } else {
                out.write(0xf0 | (point >>> 18));
                out.write(0x80 | ((point >>> 12) & 0x3f));
                out.write(0x80 | ((point >>> 6) & 0x3f));
                out.write(0x80 | (point & 0x3f));
            }
        }
        return out.toByteArray();
    }

    /** The inverse of {@link #utf8}, accepting the surrogate forms it writes. */
    private static String utf8(byte[] octets) {
        StringBuilder out = new StringBuilder(octets.length);
        int at = 0;
        while (at < octets.length) {
            int lead = octets[at] & 0xff;
            if (lead < 0x80) {
                out.append((char) lead);
                at++;
                continue;
            }
            int extra;
            int point;
            if ((lead & 0xe0) == 0xc0) {
                extra = 1;
                point = lead & 0x1f;
            } else if ((lead & 0xf0) == 0xe0) {
                extra = 2;
                point = lead & 0x0f;
            } else if ((lead & 0xf8) == 0xf0) {
                extra = 3;
                point = lead & 0x07;
            } else {
                throw Slots.unicodeDecode("utf-8", octets, at, at + 1, "invalid start byte");
            }
            if (at + extra >= octets.length) {
                throw Slots.unicodeDecode(
                        "utf-8", octets, at, octets.length, "unexpected end of data");
            }
            for (int i = 1; i <= extra; i++) {
                int next = octets[at + i] & 0xff;
                if ((next & 0xc0) != 0x80) {
                    throw Slots.unicodeDecode(
                            "utf-8", octets, at, at + i + 1, "invalid continuation byte");
                }
                point = (point << 6) | (next & 0x3f);
            }
            out.appendCodePoint(point);
            at += extra + 1;
        }
        return out.toString();
    }

    // --- files ----------------------------------------------------------------------------------

    private static void writeTo(PyObject file, byte[] octets) {
        Slots.call(
                Slots.getAttr(file, "write"),
                new PyObject[] {PyBytes.wrap(octets)},
                null);
    }
}
