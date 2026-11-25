package org.python.core;

/**
 * The evaluation-stack model an {@code f_lineno} write is judged against.
 *
 * <p>Moving a frame's instruction pointer is only safe when the stack the target line was compiled
 * against is one the frame can hold. CPython answers that before every jump with a small abstract
 * interpreter: each instruction's stack is a 64-bit word of three-bit kinds, and a place to jump to
 * has to agree with the stack the frame stands on, entry for entry. This is that model, translated
 * from {@code mark_stacks} and its helpers.
 *
 * <p>Three bits per entry is enough to tell the values that matter apart. A plain object is
 * interchangeable with anything but a null call slot; an iterator standing at the bottom of a
 * {@code for} loop can only stay where it is; a handler's exception and the offset a re-raise needs
 * are the two kinds a jump may not invent. The low three bits are the top of the stack and the shift
 * left is a push, exactly as in the reference.
 */
final class StackModel {

    private StackModel() {
    }

    static final int ITERATOR = 1;
    static final int EXCEPT = 2;
    static final int OBJECT = 3;
    static final int NULL = 4;
    static final int LASTI = 5;

    private static final int BITS_PER_ENTRY = 3;
    private static final long EMPTY = 0;
    static final long UNINITIALIZED = -2;
    static final long OVERFLOWED = -1;
    private static final int MAX_ENTRIES = 63 / BITS_PER_ENTRY;
    private static final long WILL_OVERFLOW = 1L << ((MAX_ENTRIES - 1) * BITS_PER_ENTRY);
    private static final long MASK = (1 << BITS_PER_ENTRY) - 1;

    /** How many values a modeled stack holds; negative sentinels report none. */
    static int depth(long stack) {
        if (stack < 0) {
            return -1;
        }
        int depth = 0;
        while (stack > 0) {
            stack >>= BITS_PER_ENTRY;
            depth++;
        }
        return depth;
    }

    static int top(long stack) {
        return (int) (stack & MASK);
    }

    static long pop(long stack) {
        return stack >> BITS_PER_ENTRY;
    }

    private static long push(long stack, int kind) {
        if (Long.compareUnsigned(stack, WILL_OVERFLOW) >= 0) {
            return OVERFLOWED;
        }
        return (stack << BITS_PER_ENTRY) | kind;
    }

    private static int peek(long stack, int n) {
        return (int) ((stack >>> (BITS_PER_ENTRY * (n - 1))) & MASK);
    }

    private static long swap(long stack, int n) {
        int toSwap = peek(stack, n);
        int top = top(stack);
        int shift = BITS_PER_ENTRY * (n - 1);
        long replacedLow = (stack & ~(MASK << shift)) | ((long) top << shift);
        return (replacedLow & ~MASK) | toSwap;
    }

    private static long popToLevel(long stack, int level) {
        if (level == 0) {
            return EMPTY;
        }
        long levelMax = MASK << ((level - 1) * BITS_PER_ENTRY);
        while (stack > levelMax) {
            stack = pop(stack);
        }
        return stack;
    }

    /**
     * Whether {@code from} can become {@code to}: the deeper stack is popped down to the shallower
     * one, and every remaining entry has to be one the target expects.
     */
    static boolean compatible(long from, long to) {
        if (from < 0 || to < 0) {
            return false;
        }
        while (from > to) {
            from = pop(from);
        }
        while (from != 0) {
            if (!compatibleKind(top(from), top(to))) {
                return false;
            }
            from = pop(from);
            to = pop(to);
        }
        return to == 0;
    }

    private static boolean compatibleKind(int from, int to) {
        if (to == 0) {
            return false;
        }
        if (to == OBJECT) {
            return from != NULL;
        }
        if (to == NULL) {
            return true;
        }
        return from == to;
    }

    /**
     * The sentence a jump into {@code to} is refused with, naming the kind that does not match.
     *
     * <p>Each answer is the reference's own wording: a handler expects an exception that does not
     * exist, a re-raise expects an offset that a jump cannot supply, an iterator names the loop it
     * belongs to, and a mismatched object or call slot is simply an incompatible stack.
     */
    static String explain(long to) {
        if (to == OVERFLOWED) {
            return "stack is too deep to analyze";
        }
        if (to == UNINITIALIZED) {
            return "can't jump into an exception handler, or code may be unreachable";
        }
        return switch (top(to)) {
            case EXCEPT -> "can't jump into an 'except' block as there's no exception";
            case LASTI -> "can't jump into a re-raising block as there's no location";
            case OBJECT, NULL -> "incompatible stacks";
            case ITERATOR -> "can't jump into the body of a for loop";
            default -> throw Slots.systemError("unexpected stack kind");
        };
    }

    /**
     * The line each instruction starts, or -1 where it continues the line before it.
     *
     * <p>This is {@code marklines}: only the first instruction of a run of one line is a place a
     * jump may land, and an instruction with no line keeps the run it is in.
     */
    static int[] lineStarts(CodeInstructions code, int length) {
        int[] starts = new int[length];
        java.util.Arrays.fill(starts, -1);
        int lastLine = -1;
        for (int i = 0; i < length; i++) {
            int line = code.lineAtLasti(code.lastiAt(i));
            if (line != lastLine && line != -1) {
                starts[i] = line;
                lastLine = line;
            }
        }
        return starts;
    }

    /** The smallest marked line at or after {@code line}, or -1 where the code ends before it. */
    static int firstLineNotBefore(int[] starts, int line) {
        int result = Integer.MAX_VALUE;
        for (int start : starts) {
            if (start < result && start >= line) {
                result = start;
            }
        }
        return result == Integer.MAX_VALUE ? -1 : result;
    }

    /**
     * The stack every instruction can be entered with, from an empty one.
     *
     * <p>This is {@code mark_stacks}. Instructions reachable by falling through or by a jump carry
     * their stack forward; a backward jump whose target has not been seen is noted so the scan runs
     * again, and a handler is seeded from the row that guards it with the level it keeps and the
     * exception it receives.
     */
    static long[] markStacks(PyCode code, CodeInstructions instructions, int length) {
        long[] stacks = new long[length + 1];
        java.util.Arrays.fill(stacks, UNINITIALIZED);
        stacks[0] = EMPTY;
        boolean todo = true;
        while (todo) {
            todo = false;
            for (int i = 0; i < length; ) {
                long next = stacks[i];
                int opcode = instructions.opcodeAt(i);
                int arg = instructions.argAt(i);
                int after = i + 1;
                if (next == UNINITIALIZED) {
                    i = after;
                    continue;
                }
                switch (opcode) {
                    case Opcodes.POP_JUMP_IF_FALSE,
                            Opcodes.POP_JUMP_IF_TRUE,
                            Opcodes.POP_JUMP_IF_NONE,
                            Opcodes.POP_JUMP_IF_NOT_NONE -> {
                        long target = pop(next);
                        stacks[targetIndex(instructions, i)] = target;
                        stacks[after] = target;
                    }
                    case Opcodes.SEND -> {
                        stacks[targetIndex(instructions, i)] = next;
                        stacks[after] = next;
                    }
                    case Opcodes.JUMP_FORWARD ->
                            stacks[targetIndex(instructions, i)] = next;
                    case Opcodes.JUMP_BACKWARD, Opcodes.JUMP_BACKWARD_NO_INTERRUPT -> {
                        int target = targetIndex(instructions, i);
                        if (stacks[target] == UNINITIALIZED && target < i) {
                            todo = true;
                        }
                        stacks[target] = next;
                    }
                    case Opcodes.GET_ITER, Opcodes.GET_AITER ->
                            stacks[after] = push(pop(next), ITERATOR);
                    case Opcodes.FOR_ITER -> {
                        long withItem = push(next, OBJECT);
                        stacks[after] = withItem;
                        stacks[targetIndex(instructions, i)] = withItem;
                    }
                    case Opcodes.END_ASYNC_FOR -> stacks[after] = pop(pop(next));
                    case Opcodes.PUSH_EXC_INFO -> stacks[after] = push(next, EXCEPT);
                    case Opcodes.POP_EXCEPT -> stacks[after] = pop(next);
                    case Opcodes.RETURN_VALUE, Opcodes.RAISE_VARARGS, Opcodes.RERAISE -> {
                        // Terminal: nothing falls through, so no stack is recorded after it.
                    }
                    case Opcodes.PUSH_NULL -> stacks[after] = push(next, NULL);
                    case Opcodes.LOAD_GLOBAL -> {
                        long pushed = push(next, OBJECT);
                        if ((arg & 1) != 0) {
                            pushed = push(pushed, NULL);
                        }
                        stacks[after] = pushed;
                    }
                    case Opcodes.LOAD_ATTR -> {
                        long pushed = next;
                        if ((arg & 1) != 0) {
                            pushed = push(push(pop(pushed), OBJECT), NULL);
                        }
                        stacks[after] = pushed;
                    }
                    case Opcodes.SWAP -> stacks[after] = swap(next, arg);
                    case Opcodes.COPY -> stacks[after] = push(next, peek(next, arg));
                    default -> {
                        int delta = effect(opcode, arg);
                        long pushed = next;
                        while (delta < 0) {
                            pushed = pop(pushed);
                            delta++;
                        }
                        while (delta > 0) {
                            pushed = push(pushed, OBJECT);
                            delta--;
                        }
                        stacks[after] = pushed;
                    }
                }
                i = after;
            }
            todo |= seedHandlers(code, stacks, length);
        }
        return stacks;
    }

    /**
     * Seed every handler the table names from the stack its guarded region stands on.
     *
     * <p>A row is seen where {@link PyCode#handlerFor} starts answering for it; its handler is given
     * the level the row keeps, the offset a re-raise needs, and the exception it is entered with.
     *
     * @return whether any handler was seeded, which is what makes the scan run again
     */
    private static boolean seedHandlers(PyCode code, long[] stacks, int length) {
        boolean seeded = false;
        PyCode.Handler previous = null;
        for (int i = 0; i < length; i++) {
            PyCode.Handler handler = code.handlerFor(i);
            boolean startsHere = handler != null && !handler.equals(previous);
            previous = handler;
            if (!startsHere || stacks[i] == UNINITIALIZED) {
                continue;
            }
            int target = handler.targetIndex();
            if (target < 0 || target >= length || stacks[target] != UNINITIALIZED) {
                continue;
            }
            long stack = popToLevel(stacks[i], handler.stackLevel());
            if (handler.pushLasti()) {
                stack = push(stack, LASTI);
            }
            stacks[target] = push(stack, EXCEPT);
            seeded = true;
        }
        return seeded;
    }

    private static int targetIndex(CodeInstructions instructions, int index) {
        int target = instructions.jumpTargetAt(index);
        if (target < 0) {
            throw Slots.systemError(
                    "the jump at instruction " + index + " does not land on an instruction");
        }
        return target;
    }

    /**
     * How much an instruction adds to or takes from the stack.
     *
     * <p>These are the reference's own counts for the instruction set this runtime executes, with
     * the argument-shaped cases written out: a call takes its arguments and its callable, a build
     * makes one value of its operands, and the two loaders that may also push a call slot do so
     * only for the bit that says they mean to.
     */
    static int effect(int opcode, int arg) {
        return switch (opcode) {
            case Opcodes.POP_TOP,
                    Opcodes.STORE_NAME,
                    Opcodes.STORE_FAST,
                    Opcodes.STORE_FAST_MAYBE_NULL,
                    Opcodes.STORE_GLOBAL,
                    Opcodes.STORE_DEREF,
                    Opcodes.MAKE_FUNCTION,
                    Opcodes.SET_FUNCTION_ATTRIBUTE,
                    Opcodes.FORMAT_WITH_SPEC,
                    Opcodes.END_FOR,
                    Opcodes.POP_ITER,
                    Opcodes.END_SEND,
                    Opcodes.CLEANUP_THROW,
                    Opcodes.POP_EXCEPT,
                    Opcodes.RERAISE,
                    Opcodes.DELETE_ATTR,
                    Opcodes.LIST_APPEND,
                    Opcodes.LIST_EXTEND,
                    Opcodes.SET_ADD,
                    Opcodes.SET_UPDATE,
                    Opcodes.DICT_UPDATE,
                    Opcodes.DICT_MERGE,
                    Opcodes.IMPORT_NAME,
                    Opcodes.BINARY_OP,
                    Opcodes.COMPARE_OP,
                    Opcodes.IS_OP,
                    Opcodes.CONTAINS_OP,
                    Opcodes.BUILD_TEMPLATE,
                    Opcodes.CALL_INTRINSIC_2,
                    Opcodes.EXIT_INIT_CHECK -> -1;
            case Opcodes.DELETE_SUBSCR,
                    Opcodes.BINARY_SLICE,
                    Opcodes.MAP_ADD,
                    Opcodes.STORE_ATTR,
                    Opcodes.MATCH_CLASS,
                    Opcodes.END_ASYNC_FOR,
                    Opcodes.STORE_FAST_STORE_FAST -> -2;
            case Opcodes.LOAD_FAST_LOAD_FAST, Opcodes.LOAD_FAST_BORROW_LOAD_FAST_BORROW -> 2;
            case Opcodes.STORE_SUBSCR -> -3;
            case Opcodes.STORE_SLICE -> -4;
            case Opcodes.LOAD_CONST,
                    Opcodes.LOAD_SMALL_INT,
                    Opcodes.LOAD_COMMON_CONSTANT,
                    Opcodes.LOAD_NAME,
                    Opcodes.LOAD_FAST,
                    Opcodes.LOAD_FAST_BORROW,
                    Opcodes.LOAD_FAST_CHECK,
                    Opcodes.LOAD_FAST_AND_CLEAR,
                    Opcodes.LOAD_DEREF,
                    Opcodes.LOAD_LOCALS,
                    Opcodes.LOAD_BUILD_CLASS,
                    Opcodes.PUSH_NULL,
                    Opcodes.COPY,
                    Opcodes.PUSH_EXC_INFO,
                    Opcodes.WITH_EXCEPT_START,
                    Opcodes.LOAD_SPECIAL,
                    Opcodes.FOR_ITER,
                    Opcodes.IMPORT_FROM,
                    Opcodes.GET_ANEXT,
                    Opcodes.MATCH_MAPPING,
                    Opcodes.MATCH_SEQUENCE,
                    Opcodes.MATCH_KEYS,
                    Opcodes.GET_LEN,
                    Opcodes.RETURN_GENERATOR,
                    Opcodes.LOAD_CLOSURE -> 1;
            case Opcodes.BUILD_LIST,
                    Opcodes.BUILD_TUPLE,
                    Opcodes.BUILD_SET,
                    Opcodes.BUILD_STRING,
                    Opcodes.BUILD_SLICE -> 1 - arg;
            case Opcodes.BUILD_MAP -> 1 - 2 * arg;
            case Opcodes.BUILD_INTERPOLATION -> (arg & 1) != 0 ? -2 : -1;
            case Opcodes.UNPACK_SEQUENCE -> arg - 1;
            case Opcodes.UNPACK_EX -> (arg & 0xff) + (arg >> 8);
            case Opcodes.CALL -> -(arg + 1);
            case Opcodes.CALL_KW -> -(arg + 2);
            case Opcodes.CALL_FUNCTION_EX -> -3;
            case Opcodes.RAISE_VARARGS -> -arg;
            case Opcodes.LOAD_SUPER_ATTR -> (arg & 1) != 0 ? -1 : -2;
            case Opcodes.LOAD_GLOBAL -> (arg & 1) != 0 ? 2 : 1;
            case Opcodes.LOAD_ATTR -> (arg & 1) != 0 ? 1 : 0;
            case Opcodes.STORE_FAST_LOAD_FAST,
                    Opcodes.GET_ITER,
                    Opcodes.GET_YIELD_FROM_ITER,
                    Opcodes.GET_AITER,
                    Opcodes.GET_AWAITABLE,
                    Opcodes.SEND,
                    Opcodes.YIELD_VALUE,
                    Opcodes.RETURN_VALUE,
                    Opcodes.CHECK_EXC_MATCH,
                    Opcodes.CHECK_EG_MATCH,
                    Opcodes.SWAP,
                    Opcodes.CALL_INTRINSIC_1,
                    Opcodes.TO_BOOL,
                    Opcodes.FORMAT_SIMPLE,
                    Opcodes.CONVERT_VALUE,
                    Opcodes.UNARY_NOT,
                    Opcodes.UNARY_NEGATIVE,
                    Opcodes.UNARY_INVERT,
                    Opcodes.NOP,
                    Opcodes.RESUME,
                    Opcodes.EXTENDED_ARG,
                    Opcodes.CACHE,
                    Opcodes.NOT_TAKEN,
                    Opcodes.JUMP_FORWARD,
                    Opcodes.JUMP_BACKWARD,
                    Opcodes.JUMP_BACKWARD_NO_INTERRUPT,
                    Opcodes.MAKE_CELL,
                    Opcodes.COPY_FREE_VARS,
                    Opcodes.SETUP_ANNOTATIONS,
                    Opcodes.DELETE_NAME,
                    Opcodes.DELETE_FAST,
                    Opcodes.DELETE_GLOBAL,
                    Opcodes.DELETE_DEREF -> 0;
            default -> throw Slots.systemError(
                    "no stack effect for opcode " + Opcodes.name(opcode) + " (a bug in the runtime)");
        };
    }
}
