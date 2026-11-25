package org.python.core;

import java.math.BigInteger;

/**
 * {@code frame.f_lineno = n}: the one write to a frame that moves execution.
 *
 * <p>CPython refuses the write outside a trace callback, refuses it from most events, and then asks
 * a stack model whether the target line can be entered from the stack the frame stands on. What is
 * left is a jump: the instruction pointer moves, values the target does not want are popped, and a
 * local the target assumes is bound but the frame never bound is filled with {@code None} after the
 * reference's warning. Every check here is in the reference's order and uses its wording, because a
 * program that catches the refusal reads the sentence.
 */
final class FrameJump {

    private FrameJump() {
    }

    static void setLine(PyFrame self, PyInt value) {
        Frame frame = self.frame();
        PyCode code = frame.code();
        checkEvent();
        BigInteger requested = value.getValue();
        if (requested.bitLength() > 31) {
            throw Slots.valueError("lineno out of range");
        }
        int line = requested.intValue();
        if (line < code.firstLine()) {
            throw Slots.valueError("line %d comes before the current code block", line);
        }
        CodeInstructions instructions = frame.instructions();
        int length = instructions.length();
        int[] starts = StackModel.lineStarts(instructions, length);
        int target = StackModel.firstLineNotBefore(starts, line);
        if (target < 0) {
            throw Slots.valueError("line %d comes after the current code block", line);
        }
        long[] stacks = StackModel.markStacks(code, instructions, length);
        int here = frame.executing();
        if (here < 0 || here > length) {
            throw Slots.systemError(
                    "the frame is executing instruction " + here + " of " + length
                            + " (a bug in the interpreter)");
        }
        long start = stacks[here];
        long best = StackModel.OVERFLOWED;
        int bestAddress = -1;
        int verdict = -1;
        String message = "cannot find bytecode for specified line";
        for (int i = 0; i < length; i++) {
            if (starts[i] != target) {
                continue;
            }
            long candidate = stacks[i];
            if (StackModel.compatible(start, candidate)) {
                verdict = 0;
                if (candidate > best) {
                    best = candidate;
                    bestAddress = i;
                }
            } else if (verdict < 0) {
                if (start == StackModel.OVERFLOWED) {
                    message = "stack to deep to analyze";
                } else if (start == StackModel.UNINITIALIZED) {
                    message = "can't jump from unreachable code";
                } else {
                    message = StackModel.explain(candidate);
                    verdict = 1;
                }
            }
        }
        if (verdict != 0) {
            throw Slots.valueError(message);
        }
        bindUnboundLocals(frame, code);
        popTo(frame, start, best);
        if (bestAddress != here) {
            frame.setIp(bestAddress);
            frame.setExecuting(bestAddress);
            self.setTraceLine(-1);
        }
        Tracing.recordJump(frame, bestAddress);
    }

    /** Refuse a write from anywhere but the events the reference allows it from. */
    private static void checkEvent() {
        switch (Tracing.currentEvent()) {
            case Tracing.EVENT_NONE -> throw Slots.valueError(
                    "f_lineno can only be set in a trace function");
            case Tracing.EVENT_NEW_FRAME -> throw Slots.valueError(
                    "can't jump from the 'call' trace event of a new frame");
            case Tracing.EVENT_RETURN, Tracing.EVENT_EXCEPTION -> throw Slots.valueError(
                    "can only jump from a 'line' trace event");
            case Tracing.EVENT_PROFILE -> throw Slots.valueError("can't jump during a call");
            default -> {
                // A line, a resumed frame's call event and a yield may all move the frame.
            }
        }
    }

    /**
     * Bind {@code None} to every local the jump leaves unbound, after the reference's warning.
     *
     * <p>The warning goes through the Python {@code warnings} module so that a program which made
     * warnings errors stops the jump before any name is touched, which is the order the reference
     * keeps: the check and the write are two passes.
     */
    private static void bindUnboundLocals(Frame frame, PyCode code) {
        PyObject[] slots = frame.slots();
        PyObject[] names = code.localNames().getArray();
        int count = Math.min(names.length, slots.length);
        int unbound = 0;
        for (int i = 0; i < count; i++) {
            if (slots[i] == null && isPythonName(names[i])) {
                unbound++;
            }
        }
        if (unbound == 0) {
            return;
        }
        String message =
                "assigning None to " + unbound + " unbound local" + (unbound == 1 ? "" : "s");
        Slots.call(
                Slots.getAttr(PyRuntime.importModule("warnings"), "warn"),
                new PyObject[] {PyStr.of(message), ExceptionTypes.RUNTIME_WARNING},
                null);
        for (int i = 0; i < count; i++) {
            if (slots[i] == null && isPythonName(names[i])) {
                slots[i] = PyNone.INSTANCE;
            }
        }
    }

    /**
     * Whether a frame slot is a name Python can see.
     *
     * <p>The front-end keeps its own scratch slots among the fast locals and spells them with a
     * leading dot; they are not names in the frame's namespace, so the reference's warning about
     * unbound locals does not count them.
     */
    private static boolean isPythonName(PyObject name) {
        return !(name instanceof PyStr text) || !text.getValue().startsWith(".");
    }

    /**
     * Discard the values the target line was not compiled with, restoring the handled exception for
     * each handler marker among them.
     */
    private static void popTo(Frame frame, long start, long best) {
        int count = StackModel.depth(start) - StackModel.depth(best);
        long kinds = start;
        for (int i = 0; i < count; i++) {
            int kind = StackModel.top(kinds);
            kinds = StackModel.pop(kinds);
            PyObject discarded = frame.pop();
            if (kind == StackModel.EXCEPT) {
                PyRuntime.setHandledException(discarded);
            }
        }
    }
}
