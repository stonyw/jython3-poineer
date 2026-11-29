package org.python.front.native314;

import java.nio.ByteBuffer;
import java.util.Arrays;
import org.python.core.CodeInstructions;
import org.python.core.Opcodes;

/**
 * The instruction view of a native code object.
 *
 * <p>The native front end emits the same two-byte wordcode a CPython 3.14 code object carries, but
 * without inline caches: every instruction is exactly one {@code [opcode, oparg]} pair and a
 * backwards-or-forwards jump counts those pairs directly. That is the front end's own format (D2 in
 * the plan) and is deliberately not the layout of a CPython {@code .pyc}; nothing here reads one.
 *
 * <p>Locations are stored one row of four big-endian integers per code unit — start line, end line,
 * start column, end column, with -1 for "no location". A unit covered only by an
 * {@code EXTENDED_ARG} prefix answers with the location of the instruction it belongs to.
 */
final class NativeCodeInstructions implements CodeInstructions {

    private static final int UNIT_BYTES = 2;
    private static final int LOCATION_BYTES = 16;
    private static final int EXTENDED_ARG = 0x45;

    private final int[] opcodes;
    private final int[] args;
    private final int[] firstUnits;
    private final int[] opcodeUnits;
    private final int[] lineByUnit;
    private final int firstLine;
    private final boolean[] backwardJumpTargets;
    private final boolean[] handlerTargets;

    NativeCodeInstructions(byte[] code, byte[] lineTable, int firstLine, int[] handlerRows) {
        this.firstLine = firstLine;
        if ((code.length & 1) != 0) {
            throw new IllegalArgumentException("native code: co_code has an odd number of bytes");
        }
        int units = code.length / UNIT_BYTES;
        this.lineByUnit = decodeLines(lineTable, units, firstLine);

        int[] op = new int[units];
        int[] arg = new int[units];
        int[] first = new int[units];
        int[] opcodeUnit = new int[units];
        int count = 0;
        int unit = 0;
        while (unit < units) {
            int start = unit;
            int extended = 0;
            while (unit < units && (code[2 * unit] & 0xff) == EXTENDED_ARG) {
                extended = (extended << 8) | (code[2 * unit + 1] & 0xff);
                unit++;
            }
            if (unit >= units) {
                throw new IllegalArgumentException(
                        "native code: co_code ends with an EXTENDED_ARG and no opcode");
            }
            op[count] = code[2 * unit] & 0xff;
            arg[count] = (extended << 8) | (code[2 * unit + 1] & 0xff);
            first[count] = start;
            opcodeUnit[count] = unit;
            count++;
            unit++;
        }
        this.opcodes = Arrays.copyOf(op, count);
        this.args = Arrays.copyOf(arg, count);
        this.firstUnits = Arrays.copyOf(first, count);
        this.opcodeUnits = Arrays.copyOf(opcodeUnit, count);
        this.backwardJumpTargets = new boolean[count];
        for (int i = 0; i < count; i++) {
            if (!Opcodes.jumpsBackward(opcodes[i])) {
                continue;
            }
            int target = jumpTargetAt(i);
            if (target >= 0) {
                backwardJumpTargets[target] = true;
            }
        }
        this.handlerTargets = new boolean[count];
        for (int i = 0; i + 3 < handlerRows.length; i += 4) {
            int target = indexOfUnitAt(handlerRows[i + 2]);
            if (target >= 0) {
                handlerTargets[target] = true;
            }
        }
    }

    private static int[] decodeLines(byte[] lineTable, int units, int firstLine) {
        int[] lines = new int[units];
        if (lineTable.length == 0) {
            Arrays.fill(lines, -1);
            return lines;
        }
        if (lineTable.length == (long) units * LOCATION_BYTES) {
            ByteBuffer buffer = ByteBuffer.wrap(lineTable);
            for (int i = 0; i < units; i++) {
                lines[i] = buffer.getInt();
                buffer.getInt(); // end line
                buffer.getInt(); // column
                buffer.getInt(); // end column
            }
            return lines;
        }
        // `code.replace(co_linetable=...)` accepts the reference's compact table, so a length that
        // is not the native one row per unit is that table rather than an error. A unit the table
        // does not reach keeps -1, which is what `f_lineno is None` reads as.
        decodeCompactLines(lineTable, lines, firstLine);
        return lines;
    }

    /** The reference's compact location table: one entry per run of code units. */
    private static void decodeCompactLines(byte[] table, int[] lines, int firstLine) {
        Arrays.fill(lines, -1);
        int cursor = 0;
        int unit = 0;
        int computed = firstLine;
        while (cursor < table.length && unit < lines.length) {
            int first = table[cursor] & 0xFF;
            if ((first & 0x80) == 0) {
                // Not an entry start; the remainder cannot be read.
                return;
            }
            int code = (first >> 3) & 15;
            int length = (first & 7) + 1;
            int line;
            cursor++;
            switch (code) {
                case 15 -> line = -1;
                case 14 -> {
                    int[] read = readVarint(table, cursor);
                    if (read == null) {
                        return;
                    }
                    computed += signed(read[0]);
                    line = computed;
                    cursor = read[1];
                    // End line, column and end column follow; only the line is kept here.
                    for (int skip = 0; skip < 3; skip++) {
                        int[] next = readVarint(table, cursor);
                        if (next == null) {
                            return;
                        }
                        cursor = next[1];
                    }
                }
                case 13 -> {
                    int[] read = readVarint(table, cursor);
                    if (read == null) {
                        return;
                    }
                    computed += signed(read[0]);
                    line = computed;
                    cursor = read[1];
                }
                case 10, 11, 12 -> {
                    computed += code - 10;
                    line = computed;
                }
                default -> line = computed;
            }
            for (int i = 0; i < length && unit < lines.length; i++, unit++) {
                lines[unit] = line;
            }
        }
    }

    /** Reads one 6-bit varint, answering {value, next cursor}, or null at the table's end. */
    private static int[] readVarint(byte[] table, int cursor) {
        if (cursor >= table.length) {
            return null;
        }
        int read = table[cursor++] & 0xFF;
        int value = read & 63;
        int shift = 0;
        while ((read & 64) != 0) {
            if (cursor >= table.length) {
                return null;
            }
            read = table[cursor++] & 0xFF;
            shift += 6;
            value |= (read & 63) << shift;
        }
        return new int[] {value, cursor};
    }

    /** The reference's zig-zag encoding for a line delta. */
    private static int signed(int value) {
        return (value & 1) != 0 ? -(value >> 1) : value >> 1;
    }

    /** A code unit's location row, as written by {@link CodeBuilder}. */
    static int[] locations(byte[] lineTable, int units) {
        int[] all = new int[units * 4];
        if (lineTable.length != (long) units * LOCATION_BYTES) {
            // A compact table from `code.replace` has no four-integer rows to hand out.
            Arrays.fill(all, -1);
            return all;
        }
        ByteBuffer buffer = ByteBuffer.wrap(lineTable);
        for (int i = 0; i < all.length; i++) {
            all[i] = buffer.getInt();
        }
        return all;
    }

    @Override
    public int length() {
        return opcodes.length;
    }

    @Override
    public int opcodeAt(int index) {
        return opcodes[index];
    }

    @Override
    public int argAt(int index) {
        return args[index];
    }

    @Override
    public int unitOffsetAt(int index) {
        return firstUnits[index];
    }

    @Override
    public int indexOfUnitAt(int unit) {
        int low = 0;
        int high = firstUnits.length - 1;
        while (low <= high) {
            int mid = (low + high) >>> 1;
            int at = firstUnits[mid];
            if (at == unit) {
                return mid;
            }
            if (at < unit) {
                low = mid + 1;
            } else {
                high = mid - 1;
            }
        }
        return -1;
    }

    @Override
    public int lastiAt(int index) {
        return 2 * firstUnits[index];
    }

    @Override
    public int lineAtLasti(int lasti) {
        if (lasti < 0) {
            return firstLine;
        }
        int unit = lasti / UNIT_BYTES;
        if (unit >= lineByUnit.length) {
            return -1;
        }
        return lineByUnit[unit];
    }

    @Override
    public int jumpTargetAt(int index) {
        int next = opcodeUnits[index] + 1;
        int target = Opcodes.jumpsBackward(opcodes[index]) ? next - args[index] : next + args[index];
        return indexOfUnitAt(target);
    }

    @Override
    public boolean isBackwardJumpTarget(int index) {
        return backwardJumpTargets[index];
    }

    @Override
    public boolean isHandlerTarget(int index) {
        return handlerTargets[index];
    }

    /** One line per code unit, -1 where no location was recorded. */
    int[] lineByUnit() {
        return lineByUnit;
    }

    /** The number of two-byte units in the code array, prefixes included. */
    int units() {
        return lineByUnit.length;
    }
}
