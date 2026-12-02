package org.python.core;

/**
 * The events {@code sys.settrace}, {@code sys.setprofile} and {@code sys.monitoring} listen for.
 *
 * <p>CPython keeps three hooks per thread and calls them from the evaluator's dispatch loop: a trace
 * function for {@code call}/{@code line}/{@code return}, a profile function for
 * {@code call}/{@code return}/{@code c_call}/{@code c_return}/{@code c_exception}, and the
 * instrumentation tools {@code sys.monitoring} files per event. This runtime has one loop, so this is
 * where all three read from: {@link Interpreter} asks for the frame events as it enters and leaves a
 * frame, for a line event before each instruction, and for a C-call event around each call
 * instruction.
 *
 * <p>Like CPython's {@code tstate->tracing}, a callback runs with a per-thread depth raised, so the
 * Python frames a callback itself pushes are not reported back to it. A profile hook answers
 * {@code None} from {@code sys.getprofile} until one is installed, and the all-threads value
 * {@code threading.setprofile_all_threads} writes is the fallback for a thread that never set its
 * own.
 */
final class Tracing {

    private Tracing() {}

    /** What one thread has installed, and how deep inside a callback it currently is. */
    private static final class State {
        /** {@code sys.settrace}'s function for this thread, or {@code null}. */
        PyObject trace;
        /** {@code sys.setprofile}'s function for this thread: {@code null} inherits, {@code None} clears. */
        PyObject profile;
        /** {@code > 0} while a callback runs; the evaluator reports no events meanwhile. */
        int depth;
        /**
         * Which event a callback is running for, in the reference's terms, so that an
         * {@code f_lineno} write can say whether a jump is allowed from here.
         */
        int event;
        /** The frame an {@code f_lineno} write moved, and the instruction it moved it to. */
        Frame jumpFrame;

        int jumpTarget = -1;
    }

    private static final ThreadLocal<State> STATE = ThreadLocal.withInitial(State::new);

    /** The function {@code _setprofileallthreads} writes, which a thread without its own inherits. */
    private static volatile PyObject allThreadsProfile = PyNone.INSTANCE;

    /** The function {@code _settraceallthreads} writes, which a thread without its own inherits. */
    private static volatile PyObject allThreadsTrace = PyNone.INSTANCE;

    /** Whether any thread has a trace function, read once per instruction so nothing else pays. */
    static volatile boolean traceHooks;

    /** Whether a profile function is installed anywhere. */
    static volatile boolean profileHooks;

    private static int traceCount;

    private static final PyObject CALL_EVENT = PyStr.interned("call");
    private static final PyObject LINE_EVENT = PyStr.interned("line");
    private static final PyObject OPCODE_EVENT = PyStr.interned("opcode");
    private static final PyObject RETURN_EVENT = PyStr.interned("return");
    private static final PyObject EXCEPTION_EVENT = PyStr.interned("exception");
    private static final PyObject C_CALL_EVENT = PyStr.interned("c_call");
    private static final PyObject C_RETURN_EVENT = PyStr.interned("c_return");
    private static final PyObject C_EXCEPTION_EVENT = PyStr.interned("c_exception");

    /** Whether the evaluator should report anything at all. */
    static boolean active() {
        return traceHooks || profileHooks || Monitoring.listening();
    }

    /** Whether line events are wanted, by either {@code sys.settrace} or {@code sys.monitoring}. */
    static boolean lineEvents() {
        return traceHooks || Monitoring.lineWanted();
    }

    /** Whether {@code 'opcode'} events may be wanted, which is also only {@code sys.settrace}. */
    static boolean opcodeEvents() {
        return traceHooks;
    }

    // ---- which event a callback is for ----------------------------------------------------

    /** No callback is running, so an {@code f_lineno} write is refused. */
    static final int EVENT_NONE = 0;
    /** The {@code call} event of a frame that has not run before, which a jump may not leave. */
    static final int EVENT_NEW_FRAME = 1;
    /** The {@code call} event of a resumed generator, which a jump is allowed from. */
    static final int EVENT_RESUME = 2;
    /** The {@code line} event, the ordinary place a jump is written from. */
    static final int EVENT_LINE = 3;
    /** The {@code return} event of a yield, which is also allowed to jump. */
    static final int EVENT_YIELD = 4;
    /** A real {@code return} or an exception leaving the frame: jumping is refused. */
    static final int EVENT_RETURN = 5;
    /** The {@code exception} event: jumping is refused as at a return. */
    static final int EVENT_EXCEPTION = 6;
    /** A profile callback, which the reference calls a jump "during a call". */
    static final int EVENT_PROFILE = 7;

    /** The event the innermost callback runs for, which an {@code f_lineno} write consults. */
    static int currentEvent() {
        return STATE.get().event;
    }

    /** Record that a callback moved {@code frame} to {@code target}, for the caller to notice. */
    static void recordJump(Frame frame, int target) {
        State state = STATE.get();
        state.jumpFrame = frame;
        state.jumpTarget = target;
    }

    /**
     * Take the jump a callback recorded for this frame, if it recorded one.
     *
     * @return whether execution has to resume at a different instruction than the one in hand
     */
    private static boolean takeJump(Frame frame, int index) {
        State state = STATE.get();
        Frame moved = state.jumpFrame;
        int target = state.jumpTarget;
        state.jumpFrame = null;
        state.jumpTarget = -1;
        return moved == frame && target >= 0 && target != index;
    }

    // ---- the legacy hooks -----------------------------------------------------------------

    static PyObject gettrace() {
        PyObject trace = effectiveTrace(STATE.get());
        return trace == null ? PyNone.INSTANCE : trace;
    }

    /**
     * The trace hook this thread runs, from its own {@code settrace} or else the one
     * {@code _settraceallthreads} gave every thread.
     *
     * <p>{@code PyNone} in the per-thread slot is an explicit {@code settrace(None)}, which keeps the
     * all-threads hook from coming back for this thread; a {@code null} slot means the thread never set
     * one, so it inherits.
     */
    private static PyObject effectiveTrace(State state) {
        if (state.trace == PyNone.INSTANCE) {
            return null;
        }
        if (state.trace != null) {
            return state.trace;
        }
        return allThreadsTrace == PyNone.INSTANCE ? null : allThreadsTrace;
    }

    /** Install {@code function} as this thread's trace hook and answer the one it replaced. */
    static PyObject settrace(PyObject function) {
        State state = STATE.get();
        PyObject previous = gettrace();
        if (function == PyNone.INSTANCE) {
            if (state.trace != null && state.trace != PyNone.INSTANCE) {
                traceCount--;
            }
            state.trace = PyNone.INSTANCE;
        } else if (Slots.isCallable(function)) {
            // `PyNone` in the slot is an explicit `settrace(None)`, so installing a hook after one
            // switches this thread from inactive to active again and must be counted.
            if (state.trace == null || state.trace == PyNone.INSTANCE) {
                traceCount++;
            }
            state.trace = function;
        } else {
            throw Slots.typeError(
                    "settrace() argument must be callable, not %s", function.getType().name());
        }
        refreshTrace();
        return previous;
    }

    /** {@code _settraceallthreads}: every thread without one of its own sees this, the caller too. */
    static void setTraceAllThreads(PyObject function) {
        allThreadsTrace = function;
        STATE.get().trace = null;
        refreshTrace();
    }

    /** Recompute whether the dispatch loop has any trace hook to call. */
    private static void refreshTrace() {
        traceHooks = traceCount > 0 || allThreadsTrace != PyNone.INSTANCE;
    }

    static PyObject getprofile() {
        PyObject profile = STATE.get().profile;
        return profile != null ? profile : allThreadsProfile;
    }

    /** Install {@code function} as this thread's profile hook and answer the one it replaced. */
    static PyObject setprofile(PyObject function) {
        State state = STATE.get();
        PyObject previous = state.profile != null ? state.profile : allThreadsProfile;
        state.profile = function;
        refreshProfile();
        return previous;
    }

    /** {@code _setprofileallthreads}: every thread without one of its own sees this, the caller too. */
    static void setProfileAllThreads(PyObject function) {
        allThreadsProfile = function;
        STATE.get().profile = null;
        refreshProfile();
    }

    private static void refreshProfile() {
        PyObject own = STATE.get().profile;
        profileHooks = (own != null && own != PyNone.INSTANCE) || allThreadsProfile != PyNone.INSTANCE;
    }

    /** This thread's profile hook, or {@code null} where none applies. */
    private static PyObject profile() {
        if (!profileHooks) {
            return null;
        }
        PyObject profile = STATE.get().profile;
        if (profile == null) {
            profile = allThreadsProfile;
        }
        return profile == PyNone.INSTANCE ? null : profile;
    }

    /** Whether a callable is one the legacy profile hook reports as a C call. */
    /** Whether the value itself is a C function: a built-in function or a method descriptor. */
    private static boolean isCFunction(PyObject callable) {
        PyType type = callable.getType();
        return type == PyType.BUILTIN_FUNCTION || type == PyType.METHOD_DESCRIPTOR;
    }

    /**
     * Whether a call made through {@code CALL}/{@code CALL_KW} runs a C function.
     *
     * <p>{@code classmethod(repr)} binds a C function, and CPython reports it as one because the
     * instrumented call bytecodes unpack the method and call {@code im_func} itself. A
     * {@code CALL_FUNCTION_EX} keeps the method object and calls that instead, which is why the same
     * method yields no profiling event there — {@link #isCFunction} is asked for that path.
     */
    private static boolean isProfiledCFunction(PyObject callable) {
        if (isCFunction(callable)) {
            return true;
        }
        if (callable instanceof PyBoundMethod bound) {
            PyObject function = bound.functionValue();
            return function != null && isCFunction(function);
        }
        return false;
    }

    private static PyObject invoke(PyObject function, PyObject[] args) {
        State state = STATE.get();
        state.depth++;
        try {
            return Slots.call(function, args, null);
        } finally {
            state.depth--;
        }
    }

    /**
     * Call a trace function, or the local one a frame keeps.
     *
     * <p>A trace function that raises is unset, as CPython documents: the next frame is not traced and
     * {@code sys.gettrace()} answers {@code None}. A frame's local function raising unsets the global
     * one too, which is the reference's behaviour. The profile hook is left alone.
     */
    private static PyObject invokeTrace(int event, PyObject function, PyObject[] args) {
        State state = STATE.get();
        int previous = state.event;
        state.event = event;
        try {
            return invoke(function, args);
        } catch (PyRaise raised) {
            clearTrace();
            throw raised;
        } finally {
            state.event = previous;
        }
    }

    /** Call the profile hook, which is likewise unset when it raises — and the trace hook is not. */
    private static PyObject invokeProfile(int event, PyObject function, PyObject[] args) {
        State state = STATE.get();
        int previous = state.event;
        state.event = event;
        try {
            return invoke(function, args);
        } catch (PyRaise raised) {
            clearProfile();
            throw raised;
        } finally {
            state.event = previous;
        }
    }

    private static void clearTrace() {
        State state = STATE.get();
        if (state.trace != null && state.trace != PyNone.INSTANCE) {
            traceCount--;
        }
        state.trace = PyNone.INSTANCE;
        refreshTrace();
    }

    private static void clearProfile() {
        STATE.get().profile = PyNone.INSTANCE;
        refreshProfile();
    }

    // ---- frame events ---------------------------------------------------------------------

    /**
     * Report a frame starting, resuming or being re-entered with a throw.
     *
     * @param thrown the exception a generator is being resumed with, or {@code null}
     * @param resumed whether this frame has run before, which is what separates a resume from a start
     */
    static void frameEnter(Frame frame, PyRaise thrown, boolean resumed) {
        if (!active()) {
            return;
        }
        State state = STATE.get();
        if (state.depth > 0) {
            return;
        }
        PyObject trace = effectiveTrace(state);
        PyObject profile = profile();
        if (trace != null || profile != null) {
            PyFrame pyFrame = frame.frameObject();
            if (trace != null) {
                int event = thrown != null ? EVENT_RETURN : resumed ? EVENT_RESUME : EVENT_NEW_FRAME;
                PyObject local =
                        invokeTrace(event, trace, new PyObject[] {pyFrame, CALL_EVENT, PyNone.INSTANCE});
                pyFrame.setTraceFunction(local);
            }
            if (profile != null) {
                invokeProfile(
                        EVENT_PROFILE, profile, new PyObject[] {pyFrame, CALL_EVENT, PyNone.INSTANCE});
            }
        }
        if (Monitoring.listening()) {
            if (thrown != null) {
                Monitoring.fire(
                        Monitoring.PY_THROW,
                        codeOf(frame),
                        PyInt.of(offset(frame)),
                        thrown.value());
            } else if (resumed) {
                Monitoring.fire(Monitoring.PY_RESUME, codeOf(frame), PyInt.of(offset(frame)));
            } else {
                Monitoring.fire(Monitoring.PY_START, codeOf(frame), PyInt.of(offset(frame)));
            }
        }
    }

    /** Report a frame returning or unwinding. Called before the frame is finished. */
    static void frameExit(Frame frame, PyObject result, PyRaise raised) {
        exitEvent(frame, result, raised, false);
    }

    /**
     * Report a {@code yield}: the {@code return} event that hands a value out while the frame stays
     * alive, and the one event a jump is allowed from besides a {@code line}.
     *
     * <p>The reference fires it before the yield itself runs, with the value still on the stack, and
     * a trace function that moves the frame there makes the loop continue at the new instruction
     * instead of yielding. That is why this answers whether the frame was moved, and why the caller
     * only parks the frame when it was not.
     */
    static boolean yieldEvent(Frame frame, int index, PyObject value) {
        exitEvent(frame, value, null, true);
        return takeJump(frame, index);
    }

    private static void exitEvent(Frame frame, PyObject result, PyRaise raised, boolean yielding) {
        if (!active()) {
            return;
        }
        State state = STATE.get();
        if (state.depth > 0) {
            return;
        }
        PyObject trace = effectiveTrace(state);
        PyObject profile = profile();
        if (trace != null || profile != null) {
            PyFrame pyFrame = frame.frameObject();
            PyObject value = raised == null ? result : PyNone.INSTANCE;
            if (trace != null) {
                PyObject local = pyFrame.traceFunction();
                if (local != null) {
                    int event = yielding ? EVENT_YIELD : EVENT_RETURN;
                    invokeTrace(event, local, new PyObject[] {pyFrame, RETURN_EVENT, value});
                }
            }
            if (profile != null) {
                invokeProfile(
                        EVENT_PROFILE, profile, new PyObject[] {pyFrame, RETURN_EVENT, value});
            }
        }
        if (Monitoring.listening()) {
            if (yielding) {
                Monitoring.fire(Monitoring.PY_YIELD, codeOf(frame), PyInt.of(offset(frame)), result);
            } else if (raised != null) {
                Monitoring.fire(
                        Monitoring.PY_UNWIND,
                        codeOf(frame),
                        PyInt.of(offset(frame)),
                        raised.value());
            } else {
                Monitoring.fire(Monitoring.PY_RETURN, codeOf(frame), PyInt.of(offset(frame)), result);
            }
        }
    }

    /**
     * Report a line before an instruction starts one, as the reference's instrumented line does.
     *
     * <p>A line event belongs to a code location, not to a line number: the reference instruments
     * every place that starts a line and, when that instruction runs, reports the line unless the
     * instruction executed just before it is another line start of the same line. An instruction
     * with no line of its own therefore never hides the next one — which is why a loop back to a
     * one-line body reports the line on every iteration.
     *
     * @param previous the instruction executed before this one, or -1 at the start of the frame
     * @return whether the trace function moved the frame, so this instruction must not run
     */
    static boolean line(Frame frame, int index, int previous) {
        boolean monitoring = Monitoring.lineWanted();
        if (!traceHooks && !monitoring) {
            return false;
        }
        State state = STATE.get();
        if (state.depth > 0) {
            return false;
        }
        PyFrame pyFrame = frame.frameObject();
        PyObject local = pyFrame.traceFunction();
        if (!monitoring && (local == null || !pyFrame.traceLines())) {
            return false;
        }
        CodeInstructions code = frame.instructions();
        int at = code.lastiAt(index);
        int line = code.lineAtLasti(at);
        if (line <= 0) {
            // A blank module has only its prologue on the line table (line 0). The reference still
            // reports that first instruction as a `LINE` event, which is how a monitoring-backed
            // debugger stops at `main.py(0)<module>()` instead of running the file to completion.
            if (monitoring && index == 0) {
                Monitoring.fire(Monitoring.LINE, codeOf(frame), PyInt.of(at));
            }
            return false;
        }
        if (!startsTrace(code, index)) {
            return false;
        }
        // A backward jump whose landing instruction is still on the jump's own line reports the
        // line at the jump itself: the reference fires the event for the iteration boundary even
        // though the landing instruction cannot (an instruction that does not start a line never
        // hides the next one, but here there is no next one to hide).
        boolean jumpSite = isSameLineBackwardJump(code, index, line);
        if (!jumpSite && !startsLine(code, index, line)) {
            return false;
        }
        if (!jumpSite && previous >= 0) {
            // The reference compares only the line of the previously executed instruction:
            // a jump that lands on a line the previous instruction was already on is not a new
            // event, no matter where the landing instruction sits in the line table. RESUME is the
            // one exception, because instrumentation must never hide it.
            int previousLine = code.lineAtLasti(code.lastiAt(previous));
            if (previousLine == line && code.opcodeAt(previous) != Opcodes.RESUME) {
                return false;
            }
        }
        if (monitoring) {
            // A debugger that filed its callbacks through `sys.monitoring` sees the same instruction
            // that starts the line; it never installs a legacy trace function, so this is the only
            // place the event can come from.
            Monitoring.fire(Monitoring.LINE, codeOf(frame), PyInt.of(at));
        }
        if (!traceHooks || local == null || !pyFrame.traceLines()) {
            return false;
        }
        invokeTrace(EVENT_LINE, local, new PyObject[] {pyFrame, LINE_EVENT, PyNone.INSTANCE});
        return takeJump(frame, index);
    }

    /**
     * Report the {@code opcode} event for an instruction, when the frame asked for them.
     *
     * <p>The reference sends one before every instruction runs, whether or not the instruction starts
     * a line, with {@code f_lasti} on that instruction; a jump from this event is refused like one
     * from a return, which is why it is reported as that event.
     */
    static void opcode(Frame frame, int index) {
        if (!traceHooks) {
            return;
        }
        State state = STATE.get();
        if (effectiveTrace(state) == null || state.depth > 0) {
            return;
        }
        PyFrame pyFrame = frame.frameObject();
        PyObject local = pyFrame.traceFunction();
        if (local == null || !pyFrame.traceOpcodes()) {
            return;
        }
        invokeTrace(EVENT_RETURN, local, new PyObject[] {pyFrame, OPCODE_EVENT, PyNone.INSTANCE});
    }

    /** Whether {@code index} is where a line starts, the only place a line event is reported. */
    private static boolean startsLine(CodeInstructions code, int index, int line) {
        if (index <= 0) {
            return true;
        }
        if (code.opcodeAt(index - 1) == Opcodes.RESUME) {
            // The reference never hides a fresh entry's RESUME behind instrumentation, so the
            // instruction that follows a `RESUME 0` reports its line even when it sits inside the
            // RESUME line's run — which is how a one-line function or a class body reports its first
            // line. `RESUME n` is a generator, coroutine or delegation waking up instead: the
            // reference reports only the resume's `call` there.
            return code.argAt(index - 1) == 0 && !Opcodes.jumpsBackward(code.opcodeAt(index));
        }
        if (code.lineAtLasti(code.lastiAt(index - 1)) != line) {
            return true;
        }
        // A loop header that sits after the first instruction of its own line, or a handler entry
        // the exception table can reach, is still a place the reference reports: the line is new to
        // the path that arrives there even if the linear layout stays on the same line.
        return code.isBackwardJumpTarget(index) || code.isHandlerTarget(index);
    }

    /** Whether the instruction at {@code index} jumps backward to a line it does not leave. */
    private static boolean isSameLineBackwardJump(
            CodeInstructions code, int index, int line) {
        if (code.opcodeAt(index) != Opcodes.JUMP_BACKWARD) {
            // Only the plain loop jump reports the iteration boundary. A NO_INTERRUPT jump belongs
            // to a delegation or `await` loop, which the reference never reports as a line (see
            // test_async_for_backwards_jump_has_no_line).
            return false;
        }
        int target = code.jumpTargetAt(index);
        return target >= 0 && code.lineAtLasti(code.lastiAt(target)) == line;
    }

    /**
     * Whether {@code index} is past the frame's prologue.
     *
     * <p>{@code RESUME} and the instructions before it are never given the line treatment: they set
     * the frame up, and the first body instruction reports itself against them.
     */
    private static boolean startsTrace(CodeInstructions code, int index) {
        return switch (code.opcodeAt(index)) {
            case Opcodes.RESUME,
                    Opcodes.COPY_FREE_VARS,
                    Opcodes.MAKE_CELL,
                    Opcodes.RETURN_GENERATOR -> false;
            default -> true;
        };
    }

    /**
     * Report an exception raised in {@code frame}, before its handler table is searched.
     *
     * <p>The reference calls the frame's local trace function with {@code 'exception'} where the
     * exception occurred and again in every frame it propagates through, at the instruction that was
     * running — so this is called from the same place the traceback gains a frame of its own, and the
     * argument is the three-tuple {@code (type, value, traceback)} the reference hands over (the value
     * and traceback are the exception's own, already carrying this frame).
     */
    static void exception(Frame frame, PyBaseException value) {
        if (!traceHooks) {
            return;
        }
        State state = STATE.get();
        if (effectiveTrace(state) == null || state.depth > 0) {
            return;
        }
        PyFrame pyFrame = frame.frameObject();
        PyObject local = pyFrame.traceFunction();
        if (local == null) {
            return;
        }
        PyObject thrown = PyTuple.of(value.exceptionType(), value, value.traceback());
        invokeTrace(EVENT_EXCEPTION, local, new PyObject[] {pyFrame, EXCEPTION_EVENT, thrown});
    }

    // ---- call events ----------------------------------------------------------------------

    /**
     * Report a call about to run a callable from the frame {@code frame}.
     *
     * <p>The answer is whether the legacy profiler was handed the matching {@code c_call}: CPython's
     * trampoline decides both events from the profiler it saw on entry, so enabling {@code setprofile}
     * inside the very call that installs it yields no {@code c_return} for that call. {@code legacy}
     * picks how a bound method is read: the instrumented call bytecodes unwrap it and call the C
     * function inside, while {@code CALL_FUNCTION_EX} calls the method object itself.
     */
    static boolean callEnter(Frame frame, PyObject callable, PyObject firstArg, boolean legacy) {
        if (!active()) {
            return false;
        }
        State state = STATE.get();
        if (state.depth > 0) {
            return false;
        }
        if (Monitoring.listening()) {
            Monitoring.fire(
                    Monitoring.CALL,
                    codeOf(frame),
                    PyInt.of(offset(frame)),
                    callable,
                    firstArg);
        }
        PyObject profile = profile();
        if (profile != null
                && (legacy ? isProfiledCFunction(callable) : isCFunction(callable))) {
            invokeProfile(
                    EVENT_PROFILE,
                    profile,
                    new PyObject[] {frame.frameObject(), C_CALL_EVENT, callable});
            return true;
        }
        return false;
    }

    /** Report a call returning {@code result}, when its {@code c_call} was reported. */
    static void callReturn(
            Frame frame, PyObject callable, PyObject firstArg, PyObject result, boolean profiled) {
        if (!active()) {
            return;
        }
        State state = STATE.get();
        if (state.depth > 0) {
            return;
        }
        if (Monitoring.listening()) {
            Monitoring.fire(
                    Monitoring.C_RETURN,
                    codeOf(frame),
                    PyInt.of(offset(frame)),
                    callable,
                    firstArg);
        }
        PyObject profile = profile();
        if (profiled && profile != null) {
            // The argument of both the call and its return is the callable itself, which is what
            // `Lib/profile.py` keys its c-function names off.
            invokeProfile(
                    EVENT_PROFILE,
                    profile,
                    new PyObject[] {frame.frameObject(), C_RETURN_EVENT, callable});
        }
    }

    /** Report a call raising {@code value}, when its {@code c_call} was reported. */
    static void callRaise(
            Frame frame,
            PyObject callable,
            PyObject firstArg,
            PyBaseException value,
            boolean profiled) {
        if (!active()) {
            return;
        }
        State state = STATE.get();
        if (state.depth > 0) {
            return;
        }
        if (Monitoring.listening()) {
            Monitoring.fire(
                    Monitoring.C_RAISE,
                    codeOf(frame),
                    PyInt.of(offset(frame)),
                    callable,
                    firstArg);
        }
        PyObject profile = profile();
        if (profiled && profile != null) {
            invokeProfile(
                    EVENT_PROFILE,
                    profile,
                    new PyObject[] {frame.frameObject(), C_EXCEPTION_EVENT, callable});
        }
    }

    private static int offset(Frame frame) {
        return Math.max(0, frame.lasti());
    }

    /** The code object a monitoring callback is handed: the frame's, which is a value as well. */
    private static PyObject codeOf(Frame frame) {
        return (PyObject) frame.code();
    }
}
