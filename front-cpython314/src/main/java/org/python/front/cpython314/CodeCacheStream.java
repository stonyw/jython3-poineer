package org.python.front.cpython314;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;

import org.python.core.CodeCacheFormat;
import org.python.core.CodeMarshalFormat;
import org.python.core.PyBool;
import org.python.core.PyBytes;
import org.python.core.PyCode;
import org.python.core.PyComplex;
import org.python.core.PyEllipsis;
import org.python.core.PyFloat;
import org.python.core.PyFrozenSet;
import org.python.core.PyInt;
import org.python.core.PyIterator;
import org.python.core.PyNone;
import org.python.core.PyObject;
import org.python.core.PySet;
import org.python.core.PyStr;
import org.python.core.PyTuple;

/**
 * This runtime's own cache format for code objects: what {@code py_compile} puts behind a
 * {@code .pyc} header.
 *
 * <p>It exists so that a cache written here is not a CPython cache. The header keeps the reference's
 * layout, magic number and stamp fields — {@code importlib.util.MAGIC_NUMBER} and the checks
 * {@code test_compileall} makes still describe the file — but the payload is this: a marker, a format
 * version, and the fields of a {@link Cpython314Code} written as they are held. Nothing in it is a
 * marshal stream, so the reference interpreter reads the header, fails on the payload, and never runs
 * a body this runtime compiled.
 *
 * <p>The shape is deliberately plain and complete: every field the running code needs is written,
 * nested bodies included, so a payload read back is the same code object rather than one rebuilt from
 * a parse. Names, file name, qualname and constant strings are UTF-8 with a byte count; the three byte
 * tables are length-prefixed byte arrays; integer constants keep their sign and width through
 * {@link BigInteger#toByteArray()}. A constant of a type a code object cannot carry (a list, a dict, a
 * plain set) is a writer error, not something to guess at.
 *
 * <p>Named carry-over: when output moves to Jython-style class files, this format — and the file name
 * it is written under, {@code __pycache__/x.cpython-314.pyc} today versus a {@code $py.class} — has to
 * be revisited together. The layout here was chosen to keep the reference's header semantics for as
 * long as the suffix still claims to be a {@code .pyc}.
 */
public final class CodeCacheStream implements CodeCacheFormat, CodeMarshalFormat {

    /** The four bytes every payload begins with; a CPython marshal payload does not start with them. */
    private static final byte[] MARKER = {'J', 'Y', '3', 'C'};

    /** Bumped when the field order or the set of tags changes, so old caches are refused, not misread. */
    private static final int FORMAT_VERSION = 1;

    private static final int TAG_NONE = 0;
    private static final int TAG_TRUE = 1;
    private static final int TAG_FALSE = 2;
    private static final int TAG_ELLIPSIS = 3;
    private static final int TAG_INT = 4;
    private static final int TAG_FLOAT = 5;
    private static final int TAG_COMPLEX = 6;
    private static final int TAG_STR = 7;
    private static final int TAG_BYTES = 8;
    private static final int TAG_TUPLE = 9;
    private static final int TAG_FROZENSET = 10;
    private static final int TAG_CODE = 11;

    /** The one instance, handed to the runtime by the embedding layer beside the compiler. */
    public static final CodeCacheStream FORMAT = new CodeCacheStream();

    private CodeCacheStream() {
    }

    @Override
    public byte[] encode(PyCode code) {
        if (!(code instanceof Cpython314Code body)) {
            return null;
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        try {
            out.write(MARKER);
            out.writeByte(FORMAT_VERSION);
            writeCode(out, body);
        } catch (IOException impossible) {
            throw new UncheckedIOException(impossible);
        }
        return bytes.toByteArray();
    }

    @Override
    public PyCode decode(byte[] payload) {
        if (!startsWithMarker(payload)) {
            return null;
        }
        DataInputStream in = new DataInputStream(
                new ByteArrayInputStream(payload, MARKER.length, payload.length - MARKER.length));
        try {
            int version = in.readUnsignedByte();
            if (version != FORMAT_VERSION) {
                throw new IllegalArgumentException(
                        "cache format version " + version + " is not " + FORMAT_VERSION);
            }
            return readCode(in);
        } catch (IOException truncated) {
            throw new IllegalArgumentException("truncated payload: " + truncated.getMessage());
        }
    }

    /**
     * The code object a marshal {@code TYPE_CODE} record describes: this front end's own bytecode, read
     * back through the same constructor a {@code .pyc} payload uses.
     *
     * <p>The reference's record holds the localsplus pair directly, so nothing has to be derived from
     * the three name runs; the constructor is the one place that checks the halves agree.
     */
    @Override
    public PyCode decode(CodeMarshalFormat.Fields fields) {
        try {
            return new Cpython314Code(
                    fields.argCount(),
                    fields.posOnlyArgCount(),
                    fields.kwOnlyArgCount(),
                    fields.stackSize(),
                    fields.flags(),
                    fields.code(),
                    fields.constants(),
                    fields.names(),
                    fields.localsPlusNames(),
                    fields.localsPlusKinds(),
                    fields.fileName(),
                    fields.name(),
                    fields.qualName(),
                    fields.firstLine(),
                    fields.lineTable(),
                    fields.exceptionTable());
        } catch (MarshalFormatException broken) {
            throw new IllegalArgumentException(broken.getMessage());
        }
    }

    private static boolean startsWithMarker(byte[] payload) {
        if (payload.length < MARKER.length) {
            return false;
        }
        for (int i = 0; i < MARKER.length; i++) {
            if (payload[i] != MARKER[i]) {
                return false;
            }
        }
        return true;
    }

    // --- writing -------------------------------------------------------------------------

    private static void writeCode(DataOutputStream out, Cpython314Code code) throws IOException {
        out.writeInt(code.argCount());
        out.writeInt(code.posOnlyArgCount());
        out.writeInt(code.kwOnlyArgCount());
        out.writeInt(code.stackSize());
        out.writeInt(code.flags());
        out.writeInt(code.firstLine());
        writeString(out, code.fileName());
        writeString(out, code.name());
        writeString(out, code.qualName());
        writeBytes(out, code.codeArray());
        writeBytes(out, code.lineTable());
        writeBytes(out, code.exceptionTable());
        PyTuple localNames = code.localNames();
        out.writeInt(localNames.size());
        for (int i = 0; i < localNames.size(); i++) {
            writeString(out, ((PyStr) localNames.at(i)).getValue());
        }
        writeBytes(out, code.localsPlusKinds());
        PyTuple constants = code.constants();
        out.writeInt(constants.size());
        for (int i = 0; i < constants.size(); i++) {
            writeValue(out, constants.at(i));
        }
        PyTuple names = code.names();
        out.writeInt(names.size());
        for (int i = 0; i < names.size(); i++) {
            writeString(out, ((PyStr) names.at(i)).getValue());
        }
    }

    private static void writeValue(DataOutputStream out, PyObject value) throws IOException {
        if (value == PyNone.INSTANCE) {
            out.writeByte(TAG_NONE);
        } else if (value == PyBool.TRUE) {
            out.writeByte(TAG_TRUE);
        } else if (value == PyBool.FALSE) {
            out.writeByte(TAG_FALSE);
        } else if (value == PyEllipsis.INSTANCE) {
            out.writeByte(TAG_ELLIPSIS);
        } else if (value instanceof PyInt number) {
            out.writeByte(TAG_INT);
            writeBytes(out, number.getValue().toByteArray());
        } else if (value instanceof PyFloat number) {
            out.writeByte(TAG_FLOAT);
            out.writeDouble(number.getValue());
        } else if (value instanceof PyComplex number) {
            out.writeByte(TAG_COMPLEX);
            out.writeDouble(number.real());
            out.writeDouble(number.imaginary());
        } else if (value instanceof PyStr text) {
            out.writeByte(TAG_STR);
            writeString(out, text.getValue());
        } else if (value instanceof PyBytes bytes) {
            out.writeByte(TAG_BYTES);
            writeBytes(out, bytes.getValue());
        } else if (value instanceof PyTuple tuple) {
            out.writeByte(TAG_TUPLE);
            out.writeInt(tuple.size());
            for (int i = 0; i < tuple.size(); i++) {
                writeValue(out, tuple.at(i));
            }
        } else if (value instanceof PyFrozenSet set) {
            out.writeByte(TAG_FROZENSET);
            out.writeInt(set.size());
            PyIterator items = (PyIterator) set.iterator();
            for (PyObject item = items.nextOrNull(); item != null; item = items.nextOrNull()) {
                writeValue(out, item);
            }
        } else if (value instanceof Cpython314Code nested) {
            out.writeByte(TAG_CODE);
            writeCode(out, nested);
        } else {
            throw new IllegalArgumentException(
                    "a code object constant of type " + value.getType().name()
                            + " has no cache form");
        }
    }

    private static void writeString(DataOutputStream out, String text) throws IOException {
        writeBytes(out, text.getBytes(StandardCharsets.UTF_8));
    }

    private static void writeBytes(DataOutputStream out, byte[] bytes) throws IOException {
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    // --- reading -------------------------------------------------------------------------

    private static Cpython314Code readCode(DataInputStream in) throws IOException {
        int argCount = in.readInt();
        int posOnlyArgCount = in.readInt();
        int kwOnlyArgCount = in.readInt();
        int stackSize = in.readInt();
        int flags = in.readInt();
        int firstLine = in.readInt();
        String fileName = readString(in);
        String name = readString(in);
        String qualName = readString(in);
        byte[] code = readBytes(in);
        byte[] lineTable = readBytes(in);
        byte[] exceptionTable = readBytes(in);
        int localCount = readCount(in);
        PyObject[] localNames = new PyObject[localCount];
        for (int i = 0; i < localCount; i++) {
            localNames[i] = PyStr.of(readString(in));
        }
        byte[] localsPlusKinds = readBytes(in);
        int constantCount = readCount(in);
        PyObject[] constants = new PyObject[constantCount];
        for (int i = 0; i < constantCount; i++) {
            constants[i] = readValue(in);
        }
        int nameCount = readCount(in);
        PyObject[] names = new PyObject[nameCount];
        for (int i = 0; i < nameCount; i++) {
            names[i] = PyStr.of(readString(in));
        }
        try {
            return new Cpython314Code(
                    argCount, posOnlyArgCount, kwOnlyArgCount, stackSize, flags,
                    PyBytes.wrap(code), PyTuple.of(constants), PyTuple.of(names),
                    PyTuple.of(localNames), PyBytes.wrap(localsPlusKinds),
                    fileName, name, qualName, firstLine,
                    PyBytes.wrap(lineTable), PyBytes.wrap(exceptionTable));
        } catch (MarshalFormatException broken) {
            throw new IllegalArgumentException(broken.getMessage());
        }
    }

    private static PyObject readValue(DataInputStream in) throws IOException {
        int tag = in.readUnsignedByte();
        switch (tag) {
            case TAG_NONE:
                return PyNone.INSTANCE;
            case TAG_TRUE:
                return PyBool.TRUE;
            case TAG_FALSE:
                return PyBool.FALSE;
            case TAG_ELLIPSIS:
                return PyEllipsis.INSTANCE;
            case TAG_INT:
                return PyInt.of(new BigInteger(readBytes(in)));
            case TAG_FLOAT:
                return PyFloat.of(in.readDouble());
            case TAG_COMPLEX:
                return PyComplex.of(in.readDouble(), in.readDouble());
            case TAG_STR:
                return PyStr.of(readString(in));
            case TAG_BYTES:
                return PyBytes.wrap(readBytes(in));
            case TAG_TUPLE: {
                int count = readCount(in);
                PyObject[] items = new PyObject[count];
                for (int i = 0; i < count; i++) {
                    items[i] = readValue(in);
                }
                return PyTuple.of(items);
            }
            case TAG_FROZENSET: {
                int count = readCount(in);
                PyObject[] items = new PyObject[count];
                for (int i = 0; i < count; i++) {
                    items[i] = readValue(in);
                }
                return PyFrozenSet.of(items);
            }
            case TAG_CODE:
                return readCode(in);
            default:
                throw new IllegalArgumentException("unknown constant tag " + tag);
        }
    }

    private static String readString(DataInputStream in) throws IOException {
        return new String(readBytes(in), StandardCharsets.UTF_8);
    }

    private static byte[] readBytes(DataInputStream in) throws IOException {
        int length = readCount(in);
        if (length > in.available()) {
            throw new IllegalArgumentException(
                    "a field of " + length + " bytes is longer than the " + in.available()
                            + " left in the payload");
        }
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        return bytes;
    }

    /** A count or length from the stream: never negative, and never more than the bytes left. */
    private static int readCount(DataInputStream in) throws IOException {
        int count = in.readInt();
        if (count < 0) {
            throw new IllegalArgumentException("negative length " + count + " in cache payload");
        }
        return count;
    }
}
