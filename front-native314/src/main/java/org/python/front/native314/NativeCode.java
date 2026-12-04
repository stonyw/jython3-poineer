package org.python.front.native314;

import java.util.ArrayList;
import java.util.List;
import org.python.core.CodeInstructions;
import org.python.core.CodeMembers;
import org.python.core.CompareOp;
import org.python.core.Opcodes;
import org.python.core.PyBytes;
import org.python.core.PyCode;
import org.python.core.PyInt;
import org.python.core.PyNone;
import org.python.core.PyObject;
import org.python.core.PyStr;
import org.python.core.PyTuple;
import org.python.core.PyType;
import org.python.core.Slots;

/**
 * A code object produced by the native front end.
 *
 * <p>It answers the whole {@link PyCode} surface, so the runtime's own interpreter can run it
 * exactly as it runs a code object read from a {@code .pyc}. The bytecode is the front end's
 * two-byte wordcode without inline caches (D2); the line table is the front end's own per-unit
 * format, not CPython's delta encoding.
 *
 * <p>Exception handling is compiled since slice 5b-2: {@link #handlerFor} answers from the front
 * end's own exception table (four big-endian varints per row), and {@code newCode} rebuilds both
 * the instructions and that table from the fields it is handed.
 */
public final class NativeCode extends PyObject implements PyCode {

    private final int argCount;
    private final int posOnlyArgCount;
    private final int kwOnlyArgCount;
    private final int stackSize;
    private final int flags;
    private final int firstLine;
    private final String fileName;
    private final String name;
    private final String qualName;
    private final PyTuple constants;
    private final PyTuple names;
    private final PyTuple varNames;
    private final PyTuple cellVars;
    private final PyTuple freeVars;
    private final PyTuple localNames;
    private final byte[] codeArray;
    private final byte[] lineTable;
    private final byte[] exceptionTable;
    private final int[] handlerRows;
    private final int[] locations;
    private final NativeCodeInstructions instructions;

    NativeCode(
            int argCount,
            int posOnlyArgCount,
            int kwOnlyArgCount,
            int stackSize,
            int flags,
            String fileName,
            String name,
            String qualName,
            int firstLine,
            PyTuple constants,
            PyTuple names,
            PyTuple varNames,
            PyTuple cellVars,
            PyTuple freeVars,
            byte[] codeArray,
            byte[] lineTable,
            byte[] exceptionTable) {
        super(PyType.CODE);
        this.argCount = argCount;
        this.posOnlyArgCount = posOnlyArgCount;
        this.kwOnlyArgCount = kwOnlyArgCount;
        this.stackSize = Math.max(stackSize, 1);
        this.flags = flags;
        this.fileName = fileName;
        this.name = name;
        this.qualName = qualName;
        this.firstLine = firstLine;
        this.constants = constants;
        this.names = names;
        this.varNames = varNames;
        this.cellVars = cellVars;
        this.freeVars = freeVars;
        this.localNames = buildLocalNames(varNames, cellVars, freeVars);
        this.codeArray = codeArray;
        this.lineTable = lineTable;
        this.exceptionTable = exceptionTable;
        this.handlerRows = decodeExceptionTable(exceptionTable);
        this.instructions = new NativeCodeInstructions(codeArray, lineTable, firstLine, handlerRows);
        this.locations =
                lineTable.length == 0
                        ? new int[instructions.units() * 4]
                        : NativeCodeInstructions.locations(lineTable, instructions.units());
        if (lineTable.length == 0) {
            java.util.Arrays.fill(this.locations, -1);
        }
    }

    /** CPython's localsplus order: locals, then cells that are not already locals, then frees. */
    private static PyTuple buildLocalNames(PyTuple varNames, PyTuple cellVars, PyTuple freeVars) {
        List<PyObject> local = new ArrayList<>(varNames.size());
        for (PyObject item : varNames.getArray()) {
            local.add(item);
        }
        addMissing(local, cellVars);
        // A free variable always gets its own slot, even when a local here spells the name the same
        // way. That is the annotate function whose closure variable is also called `format`: the
        // parameter and the captured cell are two boxes, and merging them puts the cell in the
        // parameter's slot.
        for (PyObject item : freeVars.getArray()) {
            local.add(item);
        }
        return PyTuple.of(local.toArray(new PyObject[0]));
    }

    private static void addMissing(List<PyObject> local, PyTuple extras) {
        for (PyObject item : extras.getArray()) {
            if (!local.contains(item)) {
                local.add(item);
            }
        }
    }

    @Override
    public String fileName() {
        return fileName;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public String qualName() {
        return qualName;
    }

    @Override
    public int argCount() {
        return argCount;
    }

    @Override
    public int posOnlyArgCount() {
        return posOnlyArgCount;
    }

    @Override
    public int kwOnlyArgCount() {
        return kwOnlyArgCount;
    }

    @Override
    public int stackSize() {
        return stackSize;
    }

    @Override
    public int flags() {
        return flags;
    }

    @Override
    public int firstLine() {
        return firstLine;
    }

    @Override
    public PyTuple constants() {
        return constants;
    }

    @Override
    public PyTuple names() {
        return names;
    }

    @Override
    public PyTuple varNames() {
        return varNames;
    }

    @Override
    public PyTuple cellVars() {
        return cellVars;
    }

    @Override
    public PyTuple freeVars() {
        return freeVars;
    }

    @Override
    public PyTuple localNames() {
        return localNames;
    }

    @Override
    public int localCount() {
        return localNames.size();
    }

    /**
     * {@inheritDoc}
     *
     * <p>A native body keeps three runs rather than the pair a {@code .pyc} stores, so the kinds are
     * worked out here with the rule that built {@link #localNames}: a slot that is a plain local gets
     * the local bit, one that is also a cell gets both, and a free variable gets only its own.
     */
    @Override
    public PyBytes localKinds() {
        byte[] kinds = new byte[localNames.size()];
        for (int i = 0; i < localNames.size(); i++) {
            PyObject name = localNames.at(i);
            int kind = 0;
            if (contains(varNames, name)) {
                kind |= 0x20;
            }
            if (contains(cellVars, name)) {
                kind |= 0x40;
            }
            if (contains(freeVars, name)) {
                kind |= 0x80;
            }
            kinds[i] = (byte) kind;
        }
        return PyBytes.wrap(kinds);
    }

    private static boolean contains(PyTuple names, PyObject name) {
        for (PyObject item : names.getArray()) {
            if (item.equals(name)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public CodeInstructions instructions() {
        return instructions;
    }

    @Override
    public int unitCount() {
        return instructions.units();
    }

    /**
     * {@inheritDoc}
     *
     * <p>The table is this front end's own: four big-endian varints per row, written innermost
     * first, so the first row whose unit range covers the instruction is the handler that governs
     * it. A code object from slice 5a wrote no rows and keeps answering null.
     */
    @Override
    public Handler handlerFor(int index) {
        if (handlerRows.length == 0 || index < 0 || index >= instructions.length()) {
            return null;
        }
        int unit = instructions.unitOffsetAt(index);
        for (int i = 0; i + 3 < handlerRows.length; i += 4) {
            int start = handlerRows[i];
            int end = start + handlerRows[i + 1];
            if (unit >= start && unit < end) {
                int target = instructions.indexOfUnitAt(handlerRows[i + 2]);
                if (target < 0) {
                    return null;
                }
                int depth = handlerRows[i + 3];
                return new Handler(target, depth >>> 1, (depth & 1) != 0);
            }
        }
        return null;
    }

    /** Decodes {@code co_exceptiontable} into rows of start, length, target, depth. */
    private static int[] decodeExceptionTable(byte[] table) {
        if (table.length == 0) {
            return new int[0];
        }
        int[] rows = new int[table.length];
        int count = 0;
        int cursor = 0;
        while (cursor < table.length) {
            for (int field = 0; field < 4; field++) {
                int value = 0;
                int b = table[cursor++] & 0xff;
                value = b & 0x3f;
                while ((b & 0x40) != 0) {
                    b = table[cursor++] & 0xff;
                    value = (value << 6) | (b & 0x3f);
                }
                rows[count++] = value;
            }
        }
        return java.util.Arrays.copyOf(rows, count);
    }

    @Override
    public PyCode newCode(Fields fields) {
        // `_PyCode_Validate`: an instruction array that is not a whole number of code units cannot be
        // indexed by unit, which every later read assumes. The reference refuses it here rather than
        // letting the decoder trip over the trailing byte.
        if ((fields.code().getValue().length & 1) != 0) {
            throw Slots.valueError("code: co_code is malformed");
        }
        if (fields.argCount() < fields.posOnlyArgCount()) {
            throw Slots.valueError("code: co_argcount is smaller than co_posonlyargcount");
        }
        if (fields.stackSize() < 0) {
            throw Slots.valueError("code: co_stacksize is negative");
        }
        if (fields.flags() < 0) {
            throw Slots.valueError("code: co_flags is negative");
        }
        if (fields.nLocals() != fields.varNames().size()) {
            throw Slots.valueError("code: co_nlocals != len(co_varnames)");
        }
        // `replace()` reads every default back through `co_varnames`, which leaves out the front end's
        // hidden fast locals (`.native_*`). The bytecode still addresses those slots, so a copy made
        // that way has to keep the raw array whenever the caller did not really change the names.
        PyTuple varNames = fields.varNames();
        if (sameNames(varNames, visibleVarNames(this.varNames))) {
            varNames = this.varNames;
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
                varNames,
                fields.cellVars(),
                fields.freeVars(),
                fields.code().getValue(),
                fields.lineTable().getValue(),
                fields.exceptionTable().getValue());
    }

    /** Whether two name tuples hold the same names in the same order. */
    private static boolean sameNames(PyTuple left, PyTuple right) {
        if (left.size() != right.size()) {
            return false;
        }
        for (int i = 0; i < left.size(); i++) {
            if (!left.at(i).equals(right.at(i))) {
                return false;
            }
        }
        return true;
    }

    /** The names {@code co_varnames} hands out, which leaves the hidden fast locals out. */
    private static PyTuple visibleVarNames(PyTuple names) {
        java.util.List<PyObject> kept = new ArrayList<>(names.size());
        for (int i = 0; i < names.size(); i++) {
            PyObject name = names.at(i);
            if (!(name instanceof PyStr text) || !text.getValue().startsWith(".native_")) {
                kept.add(name);
            }
        }
        return PyTuple.of(kept.toArray(new PyObject[0]));
    }

    @Override
    public PyObject getAttr(String attribute) {
        return switch (attribute) {
            case "co_code", "_co_code_adaptive" -> PyBytes.wrap(codeArray);
            case "co_linetable" -> PyBytes.wrap(lineTable);
            case "co_exceptiontable" -> PyBytes.wrap(exceptionTable);
            default -> CodeMembers.getAttr(this, attribute);
        };
    }

    @Override
    public PyObject setAttr(String attribute, PyObject value) {
        CodeMembers.refuse(this, attribute, value);
        return PyNone.INSTANCE;
    }

    @Override
    public PyObject delAttr(String attribute) {
        CodeMembers.refuse(this, attribute, null);
        return PyNone.INSTANCE;
    }

    @Override
    public long hash() {
        return System.identityHashCode(this);
    }

    @Override
    public PyObject richCompare(CompareOp cmp, PyObject other) {
        return CodeMembers.compare(cmp, this, other);
    }

    @Override
    public String repr() {
        return "<code object "
                + name
                + " at 0x"
                + Integer.toHexString(System.identityHashCode(this))
                + ", file \""
                + fileName
                + "\", line "
                + firstLine
                + ">";
    }

    @Override
    public PyTuple lineRanges() {
        List<PyObject> runs = new ArrayList<>();
        int[] lines = instructions.lineByUnit();
        int start = -1;
        int end = 0;
        int line = 0;
        for (int unit = 0; unit < lines.length; unit++) {
            if (start >= 0 && lines[unit] == line) {
                end = unit + 1;
                continue;
            }
            if (start >= 0) {
                runs.add(range(start, end, line));
            }
            start = unit;
            line = lines[unit];
            end = unit + 1;
        }
        if (start >= 0) {
            runs.add(range(start, end, line));
        }
        return PyTuple.of(runs.toArray(new PyObject[0]));
    }

    @Override
    public PyTuple positions() {
        List<PyObject> items = new ArrayList<>(locations.length / 4);
        for (int i = 0; i < locations.length; i += 4) {
            items.add(
                    PyTuple.of(
                            offset(locations[i]),
                            offset(locations[i + 1]),
                            offset(locations[i + 2]),
                            offset(locations[i + 3])));
        }
        return PyTuple.of(items.toArray(new PyObject[0]));
    }

    @Override
    public PyTuple branches() {
        List<PyObject> items = new ArrayList<>();
        for (int index = 0; index < instructions.length(); index++) {
            int opcode = instructions.opcodeAt(index);
            if (!hasTwoWays(opcode)) {
                continue;
            }
            int target = instructions.jumpTargetAt(index);
            if (target < 0) {
                continue;
            }
            items.add(
                    PyTuple.of(
                            PyInt.of(2L * instructions.unitOffsetAt(index)),
                            PyInt.of(2L * (index + 1)),
                            PyInt.of(2L * instructions.unitOffsetAt(target))));
        }
        return PyTuple.of(items.toArray(new PyObject[0]));
    }

    private static boolean hasTwoWays(int opcode) {
        return opcode == Opcodes.FOR_ITER
                || opcode == Opcodes.POP_JUMP_IF_FALSE
                || opcode == Opcodes.POP_JUMP_IF_TRUE
                || opcode == Opcodes.POP_JUMP_IF_NONE
                || opcode == Opcodes.POP_JUMP_IF_NOT_NONE;
    }

    private static PyTuple range(int startUnit, int endUnit, int line) {
        return PyTuple.of(PyInt.of(2L * startUnit), PyInt.of(2L * endUnit), offset(line));
    }

    private static PyObject offset(int value) {
        return value < 0 ? PyNone.INSTANCE : PyInt.of(value);
    }

    /** The raw wordcode, for the summary a tool may print. */
    byte[] codeArray() {
        return codeArray;
    }
}
