package org.python.front.native314;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import org.python.core.Opcodes;
import org.python.core.PyBool;
import org.python.core.PyBytes;
import org.python.core.PyComplex;
import org.python.core.PyEllipsis;
import org.python.core.PyFloat;
import org.python.core.PyInt;
import org.python.core.PyNone;
import org.python.core.PyNotImplemented;
import org.python.core.PyObject;
import org.python.core.PyStr;
import org.python.core.PyTuple;

/**
 * Assembles the wordcode of one scope.
 *
 * <p>Constant and name pools keep insertion order so an index a jump argument was computed against
 * never moves; labels are two-pass, and {@code EXTENDED_ARG} prefixes are recomputed until the
 * distances stop changing, which is the only part of the layout that depends on itself.
 *
 * <p>The emitted format is the front end's own: two bytes per instruction, no inline caches. A jump
 * argument counts those two-byte units from the unit after the opcode.
 */
final class CodeBuilder {

    /** A jump destination, filled in by {@link #mark}. */
    static final class Label {
        private int target = -1;
    }

    private static final class Instr {
        final int opcode;
        int arg;
        final Label label;
        final int line;
        final int endLine;
        final int column;
        final int endColumn;
        int extCount;
        int firstUnit;
        int opcodeUnit;

        Instr(int opcode, int arg, Label label, int line, int endLine, int column, int endColumn) {
            this.opcode = opcode;
            this.arg = arg;
            this.label = label;
            this.line = line;
            this.endLine = endLine;
            this.column = column;
            this.endColumn = endColumn;
        }

        boolean isJump() {
            return label != null;
        }
    }

    private final List<Instr> code = new ArrayList<>();
    private final LinkedHashMap<Object, Integer> constantIndex = new LinkedHashMap<>();
    private final List<PyObject> constantValues = new ArrayList<>();
    private final LinkedHashMap<String, Integer> nameIndex = new LinkedHashMap<>();
    private int line = -1;
    private int endLine = -1;
    private int column = -1;
    private int endColumn = -1;

    /** The location later instructions are given, taken from a syntax node. */
    void at(Ast node) {
        if (node == null) {
            return;
        }
        line = node.lineno();
        endLine = node.endLineno();
        column = node.colOffset();
        endColumn = node.endColOffset();
    }

    Label newLabel() {
        return new Label();
    }

    void mark(Label label) {
        if (label.target >= 0) {
            throw new IllegalStateException("label marked twice");
        }
        label.target = code.size();
    }

    int emit(int opcode) {
        return emit(opcode, 0);
    }

    int emit(int opcode, int arg) {
        code.add(new Instr(opcode, arg, null, line, endLine, column, endColumn));
        return code.size() - 1;
    }

    void emitJump(int opcode, Label label) {
        code.add(new Instr(opcode, 0, label, line, endLine, column, endColumn));
    }

    /** The index of {@code value} in the constant pool, adding it at the end when it is new. */
    int addConst(PyObject value) {
        Object key = constantKey(value);
        Integer existing = constantIndex.get(key);
        if (existing != null) {
            return existing;
        }
        int index = constantValues.size();
        constantIndex.put(key, index);
        constantValues.add(value);
        return index;
    }

    /** The index of {@code name} in the name pool, adding it at the end when it is new. */
    int addName(String name) {
        Integer existing = nameIndex.get(name);
        if (existing != null) {
            return existing;
        }
        int index = nameIndex.size();
        nameIndex.put(name, index);
        return index;
    }

    NativeCode build(
            String fileName,
            String name,
            String qualName,
            int firstLine,
            int argCount,
            int posOnlyArgCount,
            int kwOnlyArgCount,
            int flags,
            List<String> varNames,
            List<String> cellVars,
            List<String> freeVars) {
        layout();

        int units = 0;
        for (Instr instr : code) {
            units = instr.opcodeUnit + 1;
        }
        byte[] bytecode = new byte[2 * units];
        ByteBuffer lineTable = ByteBuffer.allocate(units * 16);
        for (Instr instr : code) {
            for (int i = instr.extCount; i > 0; i--) {
                put(bytecode, 2 * instr.firstUnit + (instr.extCount - i) * 2, Opcodes.EXTENDED_ARG);
                put(
                        bytecode,
                        2 * instr.firstUnit + (instr.extCount - i) * 2 + 1,
                        (instr.arg >> (8 * i)) & 0xff);
            }
            put(bytecode, 2 * instr.opcodeUnit, instr.opcode);
            put(bytecode, 2 * instr.opcodeUnit + 1, instr.arg & 0xff);
            for (int u = instr.firstUnit; u <= instr.opcodeUnit; u++) {
                int base = u * 16;
                lineTable.putInt(base, instr.line);
                lineTable.putInt(base + 4, instr.endLine);
                lineTable.putInt(base + 8, instr.column);
                lineTable.putInt(base + 12, instr.endColumn);
            }
        }

        return new NativeCode(
                argCount,
                posOnlyArgCount,
                kwOnlyArgCount,
                stackSize(),
                flags,
                fileName,
                name,
                qualName,
                firstLine,
                PyTuple.of(constantValues.toArray(new PyObject[0])),
                names(),
                strings(varNames),
                strings(cellVars),
                strings(freeVars),
                bytecode,
                lineTable.array(),
                new byte[0]);
    }

    private PyTuple names() {
        List<PyObject> values = new ArrayList<>(nameIndex.size());
        for (String name : nameIndex.keySet()) {
            values.add(PyStr.interned(name));
        }
        return PyTuple.of(values.toArray(new PyObject[0]));
    }

    private static PyTuple strings(List<String> values) {
        List<PyObject> items = new ArrayList<>(values.size());
        for (String value : values) {
            items.add(PyStr.interned(value));
        }
        return PyTuple.of(items.toArray(new PyObject[0]));
    }

    private static void put(byte[] target, int index, int value) {
        target[index] = (byte) value;
    }

    /**
     * Assigns every instruction its units, recomputing {@code EXTENDED_ARG} widths until the offsets
     * that decide the widths stop moving.
     */
    private void layout() {
        for (Instr instr : code) {
            instr.extCount = instr.isJump() ? 0 : extendedFor(instr.arg);
        }
        while (true) {
            int unit = 0;
            for (Instr instr : code) {
                instr.firstUnit = unit;
                instr.opcodeUnit = unit + instr.extCount;
                unit += instr.extCount + 1;
            }
            int total = unit;
            boolean changed = false;
            for (Instr instr : code) {
                if (!instr.isJump()) {
                    continue;
                }
                int target = instr.label.target;
                if (target < 0) {
                    throw new IllegalStateException("jump to an unmarked label");
                }
                int targetUnit = target == code.size() ? total : code.get(target).firstUnit;
                int distance;
                if (Opcodes.jumpsBackward(instr.opcode)) {
                    distance = instr.opcodeUnit + 1 - targetUnit;
                    if (distance < 0) {
                        throw new IllegalStateException("a backward jump points forwards");
                    }
                } else {
                    distance = targetUnit - (instr.opcodeUnit + 1);
                    if (distance < 0) {
                        throw new IllegalStateException("a forward jump points backwards");
                    }
                }
                int extended = extendedFor(distance);
                if (extended != instr.extCount) {
                    instr.extCount = extended;
                    changed = true;
                }
                instr.arg = distance;
            }
            if (!changed) {
                return;
            }
        }
    }

    private static int extendedFor(int arg) {
        if (arg < 0) {
            throw new IllegalArgumentException("negative oparg " + arg);
        }
        if (arg < 1 << 8) {
            return 0;
        }
        if (arg < 1 << 16) {
            return 1;
        }
        if (arg < 1 << 24) {
            return 2;
        }
        if (arg < 1 << 31) {
            return 3;
        }
        throw new IllegalArgumentException("oparg " + arg + " does not fit in four bytes");
    }

    /**
     * The largest stack depth the linear instruction stream reaches.
     *
     * <p>Every construct this front end emits is structured, so a single walk over the stream sees
     * both arms of a branch and every loop body at least once; it can overcount at a join but never
     * undercounts, which is what {@code co_stacksize} promises.
     */
    private int stackSize() {
        int depth = 0;
        int max = 0;
        for (Instr instr : code) {
            max = Math.max(max, depth);
            depth += effect(instr.opcode, instr.arg);
            if (depth < 0) {
                depth = 0;
            }
            max = Math.max(max, depth);
        }
        return Math.max(1, max);
    }

    private static int effect(int opcode, int arg) {
        return switch (opcode) {
            case Opcodes.POP_TOP, Opcodes.RETURN_VALUE, Opcodes.STORE_NAME, Opcodes.STORE_FAST,
                    Opcodes.STORE_GLOBAL, Opcodes.STORE_DEREF, Opcodes.DELETE_ATTR, Opcodes.END_FOR,
                    Opcodes.POP_ITER, Opcodes.MAKE_FUNCTION, Opcodes.SET_FUNCTION_ATTRIBUTE,
                    Opcodes.STORE_FAST_MAYBE_NULL, Opcodes.FORMAT_WITH_SPEC -> -1;
            case Opcodes.LOAD_CONST, Opcodes.LOAD_NAME, Opcodes.LOAD_FAST, Opcodes.LOAD_DEREF,
                    Opcodes.LOAD_GLOBAL, Opcodes.PUSH_NULL, Opcodes.COPY, Opcodes.FOR_ITER,
                    Opcodes.LOAD_BUILD_CLASS, Opcodes.LOAD_LOCALS, Opcodes.LOAD_FAST_AND_CLEAR,
                    Opcodes.LOAD_SMALL_INT -> 1;
            case Opcodes.STORE_ATTR, Opcodes.DELETE_SUBSCR, Opcodes.BINARY_SLICE, Opcodes.MAP_ADD,
                    Opcodes.COMPARE_OP, Opcodes.BINARY_OP -> -2;
            case Opcodes.STORE_SUBSCR -> -3;
            case Opcodes.STORE_SLICE -> -4;
            case Opcodes.POP_JUMP_IF_FALSE, Opcodes.POP_JUMP_IF_TRUE, Opcodes.POP_JUMP_IF_NONE,
                    Opcodes.POP_JUMP_IF_NOT_NONE -> -1;
            case Opcodes.BUILD_LIST, Opcodes.BUILD_TUPLE, Opcodes.BUILD_SET,
                    Opcodes.BUILD_STRING -> 1 - arg;
            case Opcodes.BUILD_MAP -> 1 - 2 * arg;
            case Opcodes.BUILD_SLICE -> 1 - arg;
            case Opcodes.LIST_APPEND, Opcodes.LIST_EXTEND, Opcodes.SET_ADD, Opcodes.SET_UPDATE,
                    Opcodes.DICT_UPDATE, Opcodes.DICT_MERGE, Opcodes.LOAD_ATTR -> -1;
            case Opcodes.UNPACK_SEQUENCE -> arg - 1;
            case Opcodes.UNPACK_EX -> (arg & 0xff) + (arg >> 8);
            case Opcodes.CALL -> -(arg + 1);
            case Opcodes.CALL_KW -> -(arg + 2);
            case Opcodes.CALL_FUNCTION_EX -> -3;
            case Opcodes.RAISE_VARARGS -> -arg;
            default -> 0;
        };
    }

    private static Object constantKey(PyObject value) {
        if (value == PyNone.INSTANCE) {
            return "None";
        }
        if (value == PyEllipsis.INSTANCE) {
            return "Ellipsis";
        }
        if (value == PyNotImplemented.INSTANCE) {
            return "NotImplemented";
        }
        if (value instanceof PyBool bool) {
            return List.of("bool", bool.getValue());
        }
        if (value instanceof PyInt integer) {
            return List.of("int", integer.getValue());
        }
        if (value instanceof PyFloat floating) {
            return List.of("float", Double.doubleToRawLongBits(floating.getValue()));
        }
        if (value instanceof PyComplex complex) {
            return List.of(
                    "complex",
                    Double.doubleToRawLongBits(complex.real()),
                    Double.doubleToRawLongBits(complex.imaginary()));
        }
        if (value instanceof PyStr text) {
            return List.of("str", text.getValue());
        }
        if (value instanceof PyBytes bytes) {
            return List.of("bytes", Arrays.toString(bytes.getValue()));
        }
        if (value instanceof PyTuple tuple) {
            List<Object> keys = new ArrayList<>(tuple.size());
            for (PyObject item : tuple.getArray()) {
                keys.add(constantKey(item));
            }
            return List.of("tuple", keys);
        }
        return new Identity(value);
    }

    /** A constant held by identity, which is how CPython keys code and other opaque objects. */
    private static final class Identity {
        private final PyObject value;

        Identity(PyObject value) {
            this.value = value;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Identity identity && identity.value == value;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(value);
        }
    }
}
