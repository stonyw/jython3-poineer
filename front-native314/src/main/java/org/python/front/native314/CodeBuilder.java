package org.python.front.native314;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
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

    /**
     * One guarded instruction range: instructions {@code [start, end)} resume at {@code target} with
     * the value stack trimmed to {@code stackLevel} values (and the raising unit pushed below the
     * exception when {@code pushLasti} is set).
     *
     * <p>Ranges are recorded as instruction indices while the body is emitted, so nesting never has
     * to be known up front, and are turned into code units after layout.
     */
    static final class Handler {
        /** Start of the segment currently being emitted, or -1 while {@link #suspend}ed. */
        int start;
        /** Closed segments, in emission order: {@code {start, end}} instruction indices. */
        final List<int[]> segments = new ArrayList<>();
        int end = -1;
        int suspendDepth;
        final Label target;
        final int stackLevel;
        final boolean pushLasti;

        Handler(int start, Label target, int stackLevel, boolean pushLasti) {
            this.start = start;
            this.target = target;
            this.stackLevel = stackLevel;
            this.pushLasti = pushLasti;
        }

        /**
         * Stops covering instructions until {@link #resume}: what a copied {@code finally} body
         * needs, since it runs after this try has been left and its own exceptions belong to the
         * enclosing handlers, not to this one.
         */
        void suspend(int index) {
            if (suspendDepth++ == 0 && start >= 0) {
                if (index > start) {
                    segments.add(new int[] {start, index});
                }
                start = -1;
            }
        }

        void resume(int index) {
            if (--suspendDepth == 0) {
                start = index;
            }
        }

        void close(int index) {
            if (start >= 0 && index > start) {
                segments.add(new int[] {start, index});
            }
            start = -1;
            end = index;
        }

        int end() {
            if (end < 0) {
                throw new IllegalStateException("handler range was never closed");
            }
            return end;
        }
    }

    private static final class Instr {
        int opcode;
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
    private final List<Handler> handlers = new ArrayList<>();
    private int line = -1;
    private int endLine = -1;
    private int column = -1;
    private int endColumn = -1;

    /**
     * Whether instructions get no source position at all.
     *
     * <p>Set while compiling unreachable statements: the reference compiles none of them, so theirs is
     * the one location they can share with it — none. A traced program then cannot report them and
     * no {@code f_lineno} jump can land on them.
     */
    private boolean unlocated;

    boolean unlocated() {
        return unlocated;
    }

    void unlocated(boolean value) {
        unlocated = value;
    }

    /**
     * Whether {@link #at} is ignored so that later instructions keep the line already in force.
     *
     * <p>Set for the code a clause emits after its body solely to retire a name: the reference gives
     * that code the body's last line rather than the clause header's.
     */
    private boolean hold;

    boolean hold() {
        return hold;
    }

    void hold(boolean value) {
        hold = value;
    }

    /** The location later instructions are given, taken from a syntax node. */
    void at(Ast node) {
        if (node == null || hold) {
            return;
        }
        if (unlocated) {
            line = -1;
            endLine = -1;
            column = -1;
            endColumn = -1;
            return;
        }
        line = node.lineno();
        endLine = node.endLineno();
        column = node.colOffset();
        endColumn = node.endColOffset();
    }

    /** The line later instructions would get now, so a call that resets it can restore it. */
    int line() {
        return line;
    }

    /** Gives later instructions only a line, for a prologue the reference places at {@code co_firstlineno}. */
    void atLine(int sourceLine) {
        line = sourceLine;
        endLine = sourceLine;
        column = -1;
        endColumn = -1;
    }

    /**
     * The module scope's {@code RESUME} location: line 0 with the first line as its end.
     *
     * <p>{@code codegen_enter_scope} rewrites a module's resume location to {@code lineno = 0} while
     * keeping {@code end_lineno = lineno}, so the instruction reports 0 from {@code f_lineno} and never
     * a line event. A function's resume keeps the def line instead.
     */
    void atModuleEntry(int firstLine) {
        line = 0;
        endLine = firstLine;
        column = 0;
        endColumn = 0;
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

    /**
     * Emits a {@code LOAD_CONST} whose index is filled in later, and returns the instruction.
     *
     * <p>The module's {@code __annotate__} function is stored before the body runs but its code object
     * is the last constant the reference compiler adds (the annotation pass runs after the body), so
     * the instruction comes first and the pool entry does not.
     */
    int emitConstPlaceholder() {
        return emit(Opcodes.LOAD_CONST, 0);
    }

    /** Gives an instruction emitted earlier its final argument. */
    void setArg(int instruction, int arg) {
        code.get(instruction).arg = arg;
    }

    /**
     * Turns the {@code IS_OP} just emitted into its negation, the rewrite the reference's flow graph
     * makes when {@code IS_OP; UNARY_NOT} meets with no {@code TO_BOOL} between them. Answers whether
     * the last instruction was an {@code IS_OP}; nothing is touched when it was not.
     */
    boolean negateLastIsOp() {
        if (code.isEmpty()) {
            return false;
        }
        Instr last = code.get(code.size() - 1);
        if (last.opcode != Opcodes.IS_OP) {
            return false;
        }
        last.arg ^= 1;
        return true;
    }

    /** Opens a handler covering the instructions emitted from now on. */
    Handler startHandler(Label target, int stackLevel, boolean pushLasti) {
        Handler handler = new Handler(code.size(), target, stackLevel, pushLasti);
        handlers.add(handler);
        return handler;
    }

    /** The number of instructions emitted so far; handler segments are recorded against it. */
    int position() {
        return code.size();
    }

    /** Closes {@code handler} at the current instruction; the handler block itself is outside. */
    void endHandler(Handler handler) {
        if (handler.end >= 0) {
            throw new IllegalStateException("handler range closed twice");
        }
        handler.close(code.size());
    }

    /** The index of {@code value} in the constant pool, adding it at the end when it is new. */
    int addConst(PyObject value) {
        // `intern_constants`: a string constant made only of ASCII letters, digits and underscores
        // is interned, which is what lets `node.id is 'x'` hold for trees and code alike.
        if (value instanceof PyStr text && internable(text.getValue())) {
            value = PyStr.interned(text.getValue());
        }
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

    /** {@code should_intern_string}: ASCII-only and only {@code [A-Za-z0-9_]}. */
    private static boolean internable(String value) {
        if (value.isEmpty()) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '_')) {
                return false;
            }
        }
        return true;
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

    /**
     * What the reference assembler does to the constant pool after code generation, and therefore what
     * {@code co_consts} finally holds.
     *
     * <p>Every {@code LOAD_CONST} of an exact {@code int} in {@code 0..255} becomes
     * {@code LOAD_SMALL_INT}, which carries the value in its argument and needs no pool entry. The
     * reference then drops every constant no instruction refers to, except index 0 — that slot is
     * kept whether used or not because it may hold a docstring. Doing both keeps the index, order and
     * contents of {@code co_consts} identical, not just equivalent.
     */
    private void optimizeConstants() {
        for (Instr instr : code) {
            if (instr.opcode != Opcodes.LOAD_CONST) {
                continue;
            }
            PyObject value = constantValues.get(instr.arg);
            if (value instanceof PyInt integer && integer.fitsLong()) {
                long small = integer.getValue().longValue();
                if (0 <= small && small <= 255) {
                    instr.opcode = Opcodes.LOAD_SMALL_INT;
                    instr.arg = (int) small;
                }
            }
        }
        boolean[] used = new boolean[constantValues.size()];
        if (used.length > 0) {
            used[0] = true;
        }
        for (Instr instr : code) {
            if (instr.opcode == Opcodes.LOAD_CONST) {
                used[instr.arg] = true;
            }
        }
        int[] remap = new int[used.length];
        List<PyObject> kept = new ArrayList<>();
        for (int i = 0; i < used.length; i++) {
            if (used[i]) {
                remap[i] = kept.size();
                kept.add(constantValues.get(i));
            } else {
                remap[i] = -1;
            }
        }
        for (Instr instr : code) {
            if (instr.opcode == Opcodes.LOAD_CONST) {
                instr.arg = remap[instr.arg];
            }
        }
        constantValues.clear();
        constantValues.addAll(kept);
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
        optimizeConstants();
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
                exceptionTable(units));
    }

    /**
     * Encodes the recorded ranges as this front end's {@code co_exceptiontable}.
     *
     * <p>Each row is four BIG-ENDIAN varints — first unit, length in units, target unit, and a depth
     * whose low bit is {@code pushLasti} and whose remaining bits are the stack level. Rows are
     * written innermost first, so a linear scan of the decoded table finds the handler that covers
     * an instruction most tightly first; the runtime reads the table back with
     * {@link NativeCode#handlerFor}.
     */
    private byte[] exceptionTable(int totalUnits) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = handlers.size() - 1; i >= 0; i--) {
            Handler handler = handlers.get(i);
            int target = unitOf(handler.target.target, totalUnits);
            int depth = (handler.stackLevel << 1) | (handler.pushLasti ? 1 : 0);
            for (int[] segment : handler.segments) {
                int start = unitOf(segment[0], totalUnits);
                int end = unitOf(segment[1], totalUnits);
                writeVarint(out, start, true);
                writeVarint(out, Math.max(0, end - start), false);
                writeVarint(out, target, false);
                writeVarint(out, depth, false);
            }
        }
        return out.toByteArray();
    }

    private int unitOf(int instructionIndex, int totalUnits) {
        if (instructionIndex == code.size()) {
            return totalUnits;
        }
        if (instructionIndex < 0 || instructionIndex > code.size()) {
            throw new IllegalStateException("handler names an instruction that does not exist");
        }
        return code.get(instructionIndex).firstUnit;
    }

    private static void writeVarint(ByteArrayOutputStream out, int value, boolean start) {
        int[] chunks = new int[5];
        int count = 0;
        chunks[count++] = value & 0x3f;
        value >>>= 6;
        while (value != 0) {
            chunks[count++] = value & 0x3f;
            value >>>= 6;
        }
        for (int i = count - 1; i >= 0; i--) {
            int chunk = chunks[i];
            if (i == 0) {
                if (start) {
                    chunk |= 0x80;
                }
            } else {
                chunk |= 0x40;
            }
            out.write(chunk);
        }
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
     * The largest stack depth any reachable moment needs.
     *
     * <p>The stream is walked as a graph, not in order: a join is entered with the depth its incoming
     * edges agree on, so a branch whose two arms each leave one value is counted once rather than
     * summed with the arm before it. A linear walk over-counts badly for nested conditional
     * expressions and long attribute chains.
     *
     * <p>Unwinding is the other half: when an instruction raises, the frame drops back to the
     * handler's level, then pushes the exception — and, for a guard that must re-raise, the saved
     * instruction offset below it. Those values have to fit as well, so each handler entry is also a
     * seed.
     */
    private int stackSize() {
        int size = code.size();
        if (size == 0) {
            return 1;
        }
        int[] entry = new int[size];
        boolean[] reached = new boolean[size];
        ArrayDeque<int[]> work = new ArrayDeque<>();
        int max = 0;
        entry[0] = 0;
        reached[0] = true;
        work.add(new int[] {0, 0});
        for (Handler handler : handlers) {
            int seed = handler.stackLevel + 1 + (handler.pushLasti ? 1 : 0);
            max = Math.max(max, seed);
            if (handler.target.target >= 0) {
                offer(work, entry, reached, handler.target.target, seed, true);
            }
        }
        while (!work.isEmpty()) {
            int[] current = work.removeFirst();
            int index = current[0];
            int depth = current[1];
            if (depth < entry[index]) {
                continue;
            }
            Instr instr = code.get(index);
            int after = Math.max(0, depth + effect(instr.opcode, instr.arg));
            max = Math.max(max, Math.max(depth, after));
            boolean unconditional = instr.opcode == Opcodes.JUMP_FORWARD
                    || instr.opcode == Opcodes.JUMP_BACKWARD
                    || instr.opcode == Opcodes.JUMP_BACKWARD_NO_INTERRUPT;
            boolean terminal = instr.opcode == Opcodes.RETURN_VALUE
                    || instr.opcode == Opcodes.RAISE_VARARGS
                    || instr.opcode == Opcodes.RERAISE;
            int fall = after;
            if (instr.opcode == Opcodes.FOR_ITER) {
                fall = depth + 1; // the next item
            }
            if (!unconditional && !terminal && index + 1 < size) {
                max = Math.max(max, fall);
                offer(work, entry, reached, index + 1, fall, true);
            }
            if (instr.isJump()) {
                int edge = after;
                if (instr.opcode == Opcodes.FOR_ITER) {
                    edge = Math.max(depth - 1, 0); // the iterator itself is popped
                }
                max = Math.max(max, edge);
                // A back edge closes a loop; its header already has whatever depth the body needs, and
                // letting a body with a slightly positive net effect push the header deeper would make
                // this walk climb forever.
                offer(work, entry, reached, instr.label.target, edge, instr.label.target > index);
            }
        }
        return Math.max(1, max);
    }

    /** Queues an edge into an instruction, keeping only the deepest arrival when growth is allowed. */
    private static void offer(
            ArrayDeque<int[]> work,
            int[] entry,
            boolean[] reached,
            int index,
            int depth,
            boolean grow) {
        if (index < 0 || index >= entry.length || (reached[index] && (!grow || entry[index] >= depth))) {
            return;
        }
        reached[index] = true;
        entry[index] = depth;
        work.add(new int[] {index, depth});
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
                    Opcodes.COMPARE_OP, Opcodes.BINARY_OP, Opcodes.IS_OP, Opcodes.CONTAINS_OP,
                    Opcodes.MATCH_CLASS -> -2;
            case Opcodes.IMPORT_NAME, Opcodes.CALL_INTRINSIC_2 -> -1;
            case Opcodes.STORE_SUBSCR -> -3;
            case Opcodes.STORE_SLICE -> -4;
            case Opcodes.POP_JUMP_IF_FALSE, Opcodes.POP_JUMP_IF_TRUE, Opcodes.POP_JUMP_IF_NONE,
                    Opcodes.POP_JUMP_IF_NOT_NONE -> -1;
            case Opcodes.BUILD_LIST, Opcodes.BUILD_TUPLE, Opcodes.BUILD_SET,
                    Opcodes.BUILD_STRING -> 1 - arg;
            case Opcodes.BUILD_TEMPLATE -> -1;
            case Opcodes.BUILD_INTERPOLATION -> (arg & 1) != 0 ? -2 : -1;
            case Opcodes.BUILD_MAP -> 1 - 2 * arg;
            case Opcodes.BUILD_SLICE -> 1 - arg;
            case Opcodes.LIST_APPEND, Opcodes.LIST_EXTEND, Opcodes.SET_ADD, Opcodes.SET_UPDATE,
                    Opcodes.DICT_UPDATE, Opcodes.DICT_MERGE, Opcodes.LOAD_ATTR -> -1;
            case Opcodes.IMPORT_FROM, Opcodes.GET_LEN, Opcodes.MATCH_MAPPING,
                    Opcodes.MATCH_SEQUENCE, Opcodes.MATCH_KEYS, Opcodes.GET_AITER,
                    Opcodes.GET_ANEXT -> 1;
            case Opcodes.UNPACK_SEQUENCE -> arg - 1;
            case Opcodes.UNPACK_EX -> (arg & 0xff) + (arg >> 8);
            case Opcodes.CALL -> -(arg + 1);
            case Opcodes.CALL_KW -> -(arg + 2);
            case Opcodes.CALL_FUNCTION_EX -> -3;
            case Opcodes.RAISE_VARARGS -> -arg;
            case Opcodes.LOAD_COMMON_CONSTANT, Opcodes.PUSH_EXC_INFO, Opcodes.WITH_EXCEPT_START -> 1;
            case Opcodes.POP_EXCEPT, Opcodes.END_SEND, Opcodes.CLEANUP_THROW,
                    Opcodes.RERAISE, Opcodes.DELETE_FAST, Opcodes.END_ASYNC_FOR -> -1;
            case Opcodes.RETURN_GENERATOR, Opcodes.RESUME, Opcodes.YIELD_VALUE, Opcodes.SEND,
                    Opcodes.GET_YIELD_FROM_ITER, Opcodes.CHECK_EXC_MATCH, Opcodes.CHECK_EG_MATCH,
                    Opcodes.LOAD_SPECIAL, Opcodes.TO_BOOL, Opcodes.SWAP,
                    Opcodes.CALL_INTRINSIC_1, Opcodes.NOT_TAKEN, Opcodes.GET_AWAITABLE -> 0;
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
