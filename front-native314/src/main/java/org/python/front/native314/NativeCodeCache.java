package org.python.front.native314;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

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
import org.python.core.PyStr;
import org.python.core.PyTuple;
import org.python.core.Slots;

/**
 * The cache form of a {@link NativeCode}: what the runtime writes behind a {@code .pyc} header for
 * code this front end compiled.
 *
 * <p>The marker is the runtime's own ({@code JY3C}), because the file has to stay readable by
 * whatever front end is installed. The version is 2: a native body carries {@code co_varnames},
 * {@code co_cellvars} and {@code co_freevars} rather than the localsplus names and kinds the Stage A
 * format stores, so a version-1 payload is refused by name instead of being misread as this one.
 *
 * <p>Every field the interpreter needs is written, nested bodies included, so decoding gives back
 * the same code object rather than one rebuilt from source. Strings are UTF-8 with a byte count, the
 * three byte tables are length-prefixed, and integer constants keep their sign and width through
 * {@link BigInteger#toByteArray()}. A constant a code object cannot carry is a writer error.
 */
public final class NativeCodeCache implements CodeCacheFormat, CodeMarshalFormat {

    /** The four bytes every payload begins with, shared with the runtime's other cache form. */
    private static final byte[] MARKER = {'J', 'Y', '3', 'C'};

    /** 2 because this layout stores the native body's var/cell/free name tables. */
    private static final int FORMAT_VERSION = 2;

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

    /** The one instance, handed to the runtime by whichever layer installs this front end. */
    public static final NativeCodeCache FORMAT = new NativeCodeCache();

    private NativeCodeCache() {
    }

    @Override
    public byte[] encode(PyCode code) {
        if (!(code instanceof NativeCode body)) {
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
     * The code object a marshal {@code TYPE_CODE} record describes.
     *
     * <p>A native body stores three name runs rather than the localsplus pair a {@code .pyc} carries,
     * so the pair is split here by the kind bits — which is the inverse of the rule
     * {@link NativeCode#localKinds()} applies. A record whose halves disagree, or whose body is not the
     * front end's two-octet wordcode, is refused by name rather than built into a body that would fail
     * when it ran.
     */
    @Override
    public PyCode decode(CodeMarshalFormat.Fields fields) {
        PyTuple names = fields.localsPlusNames();
        byte[] kinds = fields.localsPlusKinds().getValue();
        if (names.size() != kinds.length) {
            throw Slots.valueError("localsplus names and kinds disagree in length");
        }
        List<PyObject> vars = new ArrayList<>();
        List<PyObject> cells = new ArrayList<>();
        List<PyObject> frees = new ArrayList<>();
        for (int i = 0; i < kinds.length; i++) {
            int kind = kinds[i] & 0xff;
            if ((kind & 0x20) != 0) {
                vars.add(names.at(i));
            }
            if ((kind & 0x40) != 0) {
                cells.add(names.at(i));
            }
            if ((kind & 0x80) != 0) {
                frees.add(names.at(i));
            }
        }
        byte[] code = fields.code().getValue();
        if (code.length % 2 != 0) {
            throw Slots.valueError("code: co_code is malformed");
        }
        return new NativeCode(
                fields.argCount(),
                fields.posOnlyArgCount(),
                fields.kwOnlyArgCount(),
                fields.stackSize(),
                fields.flags(),
                fields.fileName(),
                fields.name(),
                fields.qualName(),
                fields.firstLine(),
                fields.constants(),
                fields.names(),
                PyTuple.of(vars.toArray(new PyObject[0])),
                PyTuple.of(cells.toArray(new PyObject[0])),
                PyTuple.of(frees.toArray(new PyObject[0])),
                code,
                fields.lineTable().getValue(),
                fields.exceptionTable().getValue());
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

    private static void writeCode(DataOutputStream out, NativeCode code) throws IOException {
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
        writeBytes(out, ((PyBytes) code.getAttr("co_linetable")).getValue());
        writeBytes(out, ((PyBytes) code.getAttr("co_exceptiontable")).getValue());
        writeNames(out, code.varNames());
        writeNames(out, code.cellVars());
        writeNames(out, code.freeVars());
        PyTuple constants = code.constants();
        out.writeInt(constants.size());
        for (int i = 0; i < constants.size(); i++) {
            writeValue(out, constants.at(i));
        }
        writeNames(out, code.names());
    }

    private static void writeNames(DataOutputStream out, PyTuple names) throws IOException {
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
        } else if (value instanceof NativeCode nested) {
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

    private static NativeCode readCode(DataInputStream in) throws IOException {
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
        PyTuple varNames = readNames(in);
        PyTuple cellVars = readNames(in);
        PyTuple freeVars = readNames(in);
        int constantCount = readCount(in);
        PyObject[] constants = new PyObject[constantCount];
        for (int i = 0; i < constantCount; i++) {
            constants[i] = readValue(in);
        }
        PyTuple names = readNames(in);
        return new NativeCode(
                argCount, posOnlyArgCount, kwOnlyArgCount, stackSize, flags,
                fileName, name, qualName, firstLine,
                PyTuple.of(constants), names, varNames, cellVars, freeVars,
                code, lineTable, exceptionTable);
    }

    private static PyTuple readNames(DataInputStream in) throws IOException {
        int count = readCount(in);
        PyObject[] names = new PyObject[count];
        for (int i = 0; i < count; i++) {
            names[i] = PyStr.of(readString(in));
        }
        return PyTuple.of(names);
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
