package org.python.core;

import java.util.ArrayDeque;

/**
 * The interpreter: a dispatch loop over a {@link Frame}, and nothing else.
 *
 * Every case here is a translation of one {@code inst()} in CPython's {@code bytecodes.c}, including
 * the stack shapes, which are the part most often got wrong from memory: a jump argument is relative
 * and its target is resolved by the front-end (D2), {@code FOR_ITER} skips past the {@code END_FOR}
 * that closes its loop, {@code MAKE_FUNCTION} pops only a code object, and the container-append
 * opcodes leave their container on the stack.
 *
 * What this slice does not cover is reported rather than guessed at. The async family — coroutines, async
 * generators, {@code GET_AITER} and its relatives — is an M6 slice, and so is the PEP 669 monitoring that
 * would make an instrumented variant of half of these instructions, so a script that reaches one of those
 * fails with a sentence naming the opcode instead of with a wrong answer.
 */
public final class Interpreter {

    /**
     * The frame this thread is executing, which a no-argument {@code super()} reads.
     *
     * <p>A link rather than a stack, because {@link #run} is Java recursion: the value a frame replaces
     * is its caller, and restoring it on the way out — by any exit, including an escaping exception —
     * is what keeps the link pointing at the frame Python is really in.
     */
    private static final ThreadLocal<Frame> EXECUTING = new ThreadLocal<>();

    /**
     * Python frames this thread has on its stack, the number calls compare against the limit.
     *
     * <p>CPython counts the frames a call pushes and refuses the call that would reach the limit; the
     * JVM's own stack overflow is only the last resort for recursion that bypasses {@link #enter}
     * (a slot wrapper calling itself). Without the count, `def f(): try: f() except: f()` unwinds one
     * frame per overflow and immediately descends again, so the pattern never escapes.
     */
    private static final ThreadLocal<int[]> DEPTH = ThreadLocal.withInitial(() -> new int[1]);

    /** How many Python frames this thread is currently running. */
    static int recursionDepth() {
        return DEPTH.get()[0];
    }

    /**
     * The names {@code LOAD_SPECIAL} can be asked for, in the order CPython's {@code
     * _Py_SpecialMethods} table gives them and so by the argument the instruction carries.
     *
     * <p>The argument is an index into this table rather than a constant: the compiler emits {@code
     * LOAD_SPECIAL 1} for {@code __exit__} and {@code LOAD_SPECIAL 0} for {@code __enter__}, in that
     * order, because it loads the exit before the enter so that the value is protected the moment it
     * exists.
     */
    private static final String[] SPECIAL_METHODS = {
        "__enter__", "__exit__", "__aenter__", "__aexit__"
    };

    /**
     * The last Python sites where a Java exception crossed an instruction, newest first.
     *
     * <p>An exception the runtime did not mean to raise is not a {@link PyRaise}, so the only trace of
     * where it happened is the Java stack, which names runtime internals rather than the Python line the
     * program was on. This thread-local keeps a short ring of the {@code File "...", line N, in NAME} a
     * failed instruction was compiled from, and {@code jy3} prints it beside the internal-error line.
     * Runtime code that catches a Java exception it expected also leaves entries behind, which is why the
     * ring is read from the newest end: whatever escaped is the last thing recorded.
     */
    private static final ThreadLocal<ArrayDeque<String>> LEAK_SITES =
            ThreadLocal.withInitial(ArrayDeque::new);

    private static final int LEAK_SITES_KEPT = 16;

    /** Remember where a Java exception left an instruction, for the launcher's internal-error report. */
    private static void rememberLeak(Frame frame, int index, RuntimeException leaked) {
        CodeInstructions code = frame.code().instructions();
        int line = code.lineAtLasti(code.lastiAt(index));
        String site =
                "  File \""
                        + frame.code().fileName()
                        + "\", line "
                        + (line < 0 ? "?" : Integer.toString(line))
                        + ", in "
                        + frame.code().qualName()
                        + " ("
                        + leaked.getClass().getName()
                        + ")";
        ArrayDeque<String> sites = LEAK_SITES.get();
        if (sites.size() == LEAK_SITES_KEPT) {
            sites.removeLast();
        }
        sites.addFirst(site);
    }

    /**
     * The recorded sites, newest first, or {@code null} where no Java exception has crossed this thread.
     *
     * <p>Called only on the path that is already failing, so it costs nothing while a program runs.
     */
    public static String leakTrace() {
        ArrayDeque<String> sites = LEAK_SITES.get();
        if (sites.isEmpty()) {
            return null;
        }
        StringBuilder report = new StringBuilder();
        for (String site : sites) {
            report.append(site).append('\n');
        }
        return report.toString();
    }


    private Interpreter() {
    }

    /** The frame Python is running, or null in Java code that was reached from outside any script. */
    static Frame currentFrame() {
        return EXECUTING.get();
    }

    /**
     * Run {@code frame} to a {@code RETURN_VALUE}, or to the yield that parks it.
     *
     * <p>An exception this frame has no handler for leaves by the Java carry-over: it escapes here and is
     * caught by the caller's own {@code run}, whose table is asked about the call that failed.
     *
     * <p>Two things happen around the loop that the loop itself does not need and Python does. The frame
     * is linked under the one that called it, which is what makes a Python stack exist for a traceback to
     * walk and for {@code f_back} to answer; and it is marked finished on the way out, by any exit, which
     * is the only thing {@code frame.clear()} can point at to tell a dead activation from a live one. A
     * frame a yield parked is the exception: it is not finished, it is waiting, and the generator that
     * owns it is what says so.
     *
     * @return the value Python returned from the code object
     */
    public static PyObject run(Frame frame) {
        return enter(frame, null);
    }

    /**
     * Whether this body is a generator's or coroutine's that a call only makes an object out of.
     *
     * <p>{@code RETURN_GENERATOR} is what ends that first entry, and it is the first instruction unless
     * the body closes over something: then {@code COPY_FREE_VARS} comes first, which copies the cells
     * in and executes nothing of the body. Both orders are the compiler's, and the reference's probes
     * show the same two — {@code eval("(i for i in x)")} opens with the return, a genexpr inside a
     * method that references {@code cls} opens with the copy.
     */
    private static boolean beginsWithReturnGenerator(CodeInstructions code) {
        int index = 0;
        while (index < code.length() && code.opcodeAt(index) == Opcodes.COPY_FREE_VARS) {
            index++;
        }
        return index < code.length() && code.opcodeAt(index) == Opcodes.RETURN_GENERATOR;
    }

    /**
     * Run {@code frame}, or enter it with an exception already in flight.
     *
     * <p>The second route is CPython's throw flag, and it is how {@code generator.throw} and {@code
     * close} reach a parked frame: the loop is not started at all, and the frame is failed at the
     * instruction it waits on as though that instruction had raised. The lookup site moves back onto the
     * yield that parked it, but the traceback entry keeps the resume's offset, because that is the one the
     * frame carries. Everything after the handler was found is the ordinary loop.
     *
     * @param thrown the exception to enter with, or null to run the frame from where it stands
     */
    static PyObject enter(Frame frame, PyRaise thrown) {
        CodeInstructions code = frame.instructions();
        int limit = code.length();
        // Calling a generator function enters its frame only to hand the generator back: `RETURN_GENERATOR`
        // is the first instruction of the body and nothing of it runs. CPython reports no call/return for
        // that creation — the `call` event a generator gets is the first step, whose `f_lineno` is the
        // `def` line — so the frame is not counted as entered and neither event is fired. A body that
        // closes over anything opens with `COPY_FREE_VARS` instead, which is setup rather than the first
        // executed step, so the run of those is looked past.
        boolean creation =
                !frame.entered()
                        && frame.ip() == 0
                        && beginsWithReturnGenerator(code);
        int[] depth = null;
        if (!creation) {
            // The reference refuses the call that would reach the limit, so the caller's own `try` sees
            // the `RecursionError` at the call instruction.
            depth = DEPTH.get();
            if (depth[0] >= PyRuntime.recursionLimit()) {
                throw PyRaise.raise(
                        ExceptionTypes.RECURSION_ERROR, "maximum recursion depth exceeded");
            }
            depth[0]++;
        }
        Frame caller = EXECUTING.get();
        frame.setBack(caller);
        EXECUTING.set(frame);
        Gil.enter();
        boolean resumed = frame.entered();
        try {
            if (!creation) {
                frame.markEntered();
                Tracing.frameEnter(frame, thrown, resumed);
                if (Gil.shared()) {
                    // A frame that runs fewer than a switch slice of instructions never reaches the
                    // loop's switch point, so a storm of short frames would keep every other thread
                    // waiting forever. The frame boundary is the second place a turn is offered;
                    // `interrupt_main` is delivered here for the same reason, so a signal aimed at a
                    // thread that is only pushing and popping frames still lands.
                    Gil.switchThreads();
                    ThreadModule.deliverPending();
                }
            }
            if (thrown != null) {
                frame.lookUpFromPreviousUnit();
                PyTraceback.logFrame(frame, thrown.value());
                // An exception injected into a parked frame is raised at the instruction the frame
                // waits on, so the trace sees the same `exception` event it would for one raised
                // there: `close()` throwing GeneratorExit into a `yield` reports it before the
                // finally runs.
                Tracing.exception(frame, thrown.value());
                unwind(frame, thrown);
            }
            PyObject result;
            try {
                result = interpret(frame, code, limit);
            } catch (StackOverflowError overflow) {
                throw PyRaise.raise(
                        ExceptionTypes.RECURSION_ERROR, "maximum recursion depth exceeded");
            }
            if (!creation && !frame.isParked()) {
                Tracing.frameExit(frame, result, null);
            }
            return result;
        } catch (PyRaise raised) {
            if (!creation) {
                Tracing.frameExit(frame, null, raised);
            }
            throw raised;
        } finally {
            if (!frame.isParked()) {
                frame.finish();
                // `_PyFrame_Clear` for a frame a generator owns: a body that has left the stack keeps
                // neither its caller nor its names. The first is what makes `gi_frame.f_back` read None
                // once the generator is exhausted — a suspended frame is unlinked by `park`, a finished
                // one by this — and the second is what lets a generator's locals go when it returns or
                // closes, so a weakref to one of them dies with the generator rather than with the GC.
                if (frame.generator != null) {
                    frame.setBack(null);
                    frame.clearLocals();
                }
            }
            EXECUTING.set(caller);
            Gil.exit();
            if (depth != null) {
                depth[0]--;
            }
        }
    }

    /**
     * Stand a parked frame on the frame Python is in, for the length of a call its delegation makes.
     *
     * <p>{@code generator.throw} walks into the delegate before it touches the frame that delegated, and the
     * error the delegate answers with has to travel back out through that frame. CPython links the two for
     * exactly the length of that walk, which is what makes the delegate's traceback entry name the delegating
     * frame as its {@code f_back} rather than the frame the call came from. Nothing else changes: the frame
     * stays parked, its own run is not entered, and the interpreter's stack never sees it.
     *
     * @return the frame that was standing there, to give back to {@link #leaveDelegation}
     */
    static Frame enterDelegation(Frame delegating) {
        Frame asked = EXECUTING.get();
        EXECUTING.set(delegating);
        return asked;
    }

    /** Put back the frame {@link #enterDelegation} moved aside. */
    static void leaveDelegation(Frame asked) {
        EXECUTING.set(asked);
    }

    /**
     * The dispatch loop: one instruction at a time, until the frame returns.
     *
     * <p>The {@code catch} is CPython's {@code error:} label. It is per instruction rather than around
     * the whole loop because that is what makes a handler work: an exception this frame guards is
     * answered by re-pointing this frame's own instruction pointer and falling through to the next
     * iteration, so the handler runs in the frame that raised with the stack the compiler expected.
     */
    private static PyObject interpret(Frame frame, CodeInstructions code, int limit) {
        // Whether the exception leaving this instruction gets this frame into the traceback. It is a
        // local rather than a property of the exception because CPython's answer is a `goto`: only the two
        // ways a frame repeats an exception that already carries a traceback — a bare `raise` and a
        // `RERAISE` — jump straight to the handler table without logging, and every other failure,
        // including a call into Java that raises, passes the way that logs.
        boolean logsFrame = true;
        int ticks = 0;
        while (frame.ip() < limit) {
            int index = frame.ip();
            frame.setIp(index + 1);
            frame.setExecuting(index);
            int previous = frame.tracePrevious();
            frame.setTracePrevious(index);
            logsFrame = true;
            int opcode = code.opcodeAt(index);
            int arg = code.argAt(index);
            try {
                // A trace function may raise, and the reference lets that exception reach the
                // frame's own handlers — so the events are reported inside the instruction's
                // scope rather than before it. A trace function may also move the frame (its
                // `f_lineno` write), and then this instruction must not run at all: the loop
                // continues from wherever the write put it.
                if (Tracing.lineEvents() && Tracing.line(frame, index, previous)) {
                    continue;
                }
                if (Tracing.opcodeEvents()) {
                    Tracing.opcode(frame, index);
                }
                // The switch point stands inside the instruction's own handler scope: a signal a
                // worker aimed at this thread through `interrupt_main` is raised here, and it has to
                // be answered by the `try` block this instruction sits in, exactly as CPython's
                // eval-breaker raise is. Outside this `catch` it would skip the frame's handlers and
                // leave `except KeyboardInterrupt:` behind.
                if (++ticks >= Gil.switchTicks()) {
                    ticks = 0;
                    Gil.switchThreads();
                    ThreadModule.deliverPending();
                }
                switch (opcode) {

                    // --- instructions with no observable effect at this stage ---------------
                    //
                    // EXTENDED_ARG carries an argument already folded into the instruction it extends, so
                    // stepping over it is all it needs. RESUME says which of a frame's blocks is being
                    // entered, and the driver already stands at the right instruction to be entering it —
                    // an ordinary call at the first, a generator step at the one the yield parked — so the
                    // argument is read by whoever enters a frame with an exception in flight, not here.
                    case Opcodes.NOP:
                    case Opcodes.CACHE:
                    case Opcodes.EXTENDED_ARG:
                    case Opcodes.NOT_TAKEN:
                    case Opcodes.RESUME:
                        break;

                    // --- pushing values ------------------------------------------------------
                    case Opcodes.PUSH_NULL:
                        frame.push(null);
                        break;
                    case Opcodes.LOAD_CONST:
                        frame.push(frame.constant(arg));
                        break;
                    case Opcodes.LOAD_SMALL_INT:
                        frame.push(PyInt.of(arg));
                        break;
                    case Opcodes.LOAD_COMMON_CONSTANT:
                        frame.push(commonConstant(arg));
                        break;
                    case Opcodes.LOAD_BUILD_CLASS: {
                        // CPython reads the helper from the builtins of the frame rather than from the
                        // interpreter's own, and raises a NameError of its own wording when it is not
                        // there: `__build_class__` is looked up, not compiled in.
                        PyObject builder =
                                readMapping(frame.builtins(), PyStr.interned("__build_class__"));
                        if (builder == null) {
                            throw PyRaise.raise(
                                    ExceptionTypes.NAME_ERROR, "__build_class__ not found");
                        }
                        frame.push(builder);
                        break;
                    }
                    case Opcodes.LOAD_LOCALS:
                        // The frame's own namespace, handed out as it is: the compiler stands this on the
                        // stack twice in a class body, once to fill the hidden `__classdict__` cell and once
                        // directly before `LOAD_FROM_DICT_OR_DEREF`. Both want the mapping the body is
                        // still writing into, not a copy of one moment of it — a method the body itself
                        // calls reads back the names written before that call. When the metaclass prepared
                        // a mapping other than a plain dict, this is that mapping rather than its storage.
                        frame.push(frame.nameHolder());
                        break;
                    case Opcodes.LOAD_FROM_DICT_OR_DEREF: {
                        // The body of a class nested in a function reads an enclosing local through the
                        // dictionary it is writing into before it reads the cell: a name the metaclass put
                        // in that dictionary already answers, and the cell gives its own value only to the
                        // names nobody has written yet. A name the body assigned is not read here at all —
                        // the compiler sends that to `LOAD_NAME` — so the dictionary is asked what came in
                        // through `__prepare__`, which is how the same spelling can name two different
                        // objects in one body.
                        PyObject written = frame.pop();
                        PyObject taken = readMapping(written, PyStr.interned(frame.slotName(arg)));
                        if (taken == null) {
                            PyObject fromCell = frame.cell(arg).value();
                            if (fromCell == null) {
                                throw frame.unbound(arg);
                            }
                            taken = fromCell;
                        }
                        frame.push(taken);
                        break;
                    }
                    case Opcodes.LOAD_FROM_DICT_OR_GLOBALS: {
                        // A class body's PEP 649 annotate function reads the names it spells through
                        // the dictionary the body was filling, so a name the metaclass supplied beats
                        // the module's: the dictionary is asked first, and globals — then builtins —
                        // answer only what it does not hold.
                        PyObject written = frame.pop();
                        String name = frame.name(arg);
                        // A `STRING` evaluation replaces the class dictionary cell with a reference;
                        // the reference's own `__getitem__` refuses `__classdict__` so the name falls
                        // through to the global lookup, which is the text.
                        PyObject taken = written instanceof PyForwardRef reference
                                        && reference.isUnresolved()
                                ? null
                                : readMapping(written, PyStr.interned(name));
                        frame.push(taken != null ? taken : lookupGlobal(frame, name));
                        break;
                    }

                    // --- moving values on the stack ----------------------------------------
                    //
                    // COPY and SWAP both count from the top and both may handle a null left by
                    // PUSH_NULL, which is why they read and write slots rather than popping.
                    case Opcodes.POP_TOP:
                        frame.pop();
                        break;
                    case Opcodes.COPY:
                        frame.push(frame.peek(arg - 1));
                        break;
                    case Opcodes.SWAP: {
                        PyObject top = frame.peek(0);
                        PyObject bottom = frame.peek(arg - 1);
                        frame.replace(arg - 1, top);
                        frame.replace(0, bottom);
                        break;
                    }

                    // --- local variables -----------------------------------------------------
                    case Opcodes.LOAD_FAST:
                    case Opcodes.LOAD_FAST_BORROW:
                    case Opcodes.LOAD_FAST_CHECK: {
                        PyObject value = frame.slot(arg);
                        if (value == null) {
                            throw frame.unbound(arg);
                        }
                        frame.push(value);
                        break;
                    }
                    case Opcodes.LOAD_FAST_LOAD_FAST:
                    case Opcodes.LOAD_FAST_BORROW_LOAD_FAST_BORROW: {
                        pushPair(frame, frame.slot(arg >> 4), frame.slot(arg & 15), arg);
                        break;
                    }
                    case Opcodes.STORE_FAST:
                        frame.setSlot(arg, frame.pop());
                        break;
                    case Opcodes.STORE_FAST_MAYBE_NULL:
                        // The inlined-comprehension cleanup restores a slot that may have held nothing:
                        // the value popped here can be the null `LOAD_FAST_AND_CLEAR` left behind, and
                        // writing it back is the whole instruction — the slot is not read again unless
                        // the name was bound before the comprehension stole it.
                        frame.setSlot(arg, frame.pop());
                        break;
                    case Opcodes.STORE_FAST_LOAD_FAST: {
                        // The two halves are different slots of the same pair: the value stored is
                        // popped, and the value loaded is read back afterwards, so a null under the
                        // store is not the null that pushPair reports as an unbound local.
                        frame.setSlot(arg >> 4, frame.pop());
                        PyObject loaded = frame.slot(arg & 15);
                        if (loaded == null) {
                            throw frame.unbound(arg & 15);
                        }
                        frame.push(loaded);
                        break;
                    }
                    case Opcodes.STORE_FAST_STORE_FAST: {
                        PyObject top = frame.pop();
                        PyObject below = frame.pop();
                        frame.setSlot(arg >> 4, top);
                        frame.setSlot(arg & 15, below);
                        break;
                    }
                    case Opcodes.LOAD_FAST_AND_CLEAR: {
                        // A comprehension's hidden variable borrows the slot and hands it back at the
                        // end, which is how it stays invisible to the enclosing scope.
                        frame.push(frame.slot(arg));
                        frame.setSlot(arg, null);
                        break;
                    }
                    case Opcodes.DELETE_FAST: {
                        if (frame.slot(arg) == null) {
                            throw frame.unbound(arg);
                        }
                        frame.setSlot(arg, null);
                        break;
                    }

                    // --- names ---------------------------------------------------------------
                    case Opcodes.LOAD_NAME:
                        frame.push(loadName(frame, frame.name(arg)));
                        break;
                    case Opcodes.STORE_NAME:
                        storeName(frame, frame.name(arg), frame.pop());
                        break;
                    case Opcodes.DELETE_NAME: {
                        PyStr key = PyStr.interned(frame.name(arg));
                        PyObject holder = frame.nameHolder();
                        if (holder instanceof PyDict dict) {
                            if (dict.get(key) == null) {
                                throw Slots.nameError(frame.name(arg));
                            }
                            dict.remove(key);
                        } else {
                            try {
                                Slots.delItem(holder, key);
                            } catch (PyRaise failed) {
                                // CPython reports a failed DELETE_NAME as a NameError whatever the
                                // mapping raised, because the name is what the body could not delete.
                                throw Slots.nameError(frame.name(arg));
                            }
                        }
                        break;
                    }
                    case Opcodes.LOAD_GLOBAL: {
                        String name = frame.name(arg >> 1);
                        PyObject value = lookupGlobal(frame, name);
                        frame.push(value);
                        if ((arg & 1) != 0) {
                            frame.push(null);
                        }
                        break;
                    }
                    case Opcodes.STORE_GLOBAL:
                        Slots.mappingPut(
                                frame.globals(), PyStr.interned(frame.name(arg)), frame.pop());
                        break;
                    case Opcodes.DELETE_GLOBAL: {
                        PyStr name = PyStr.interned(frame.name(arg));
                        if (readMapping(frame.globals(), name) == null) {
                            throw Slots.nameError(frame.name(arg));
                        }
                        Slots.delItem(frame.globals(), name);
                        break;
                    }

                    // --- cells and free variables --------------------------------------------
                    case Opcodes.MAKE_CELL: {
                        // Always a fresh box: an argument that is itself a cell is a value like any
                        // other, and must not become this frame's cell (`spam(cell)` keeps `cell`).
                        frame.setSlot(arg, new PyCell(frame.slot(arg)));
                        break;
                    }
                    case Opcodes.COPY_FREE_VARS: {
                        // An exec'd code object arrives with no function to copy from: `exec(..., closure=...)`
                        // has already placed the cells in the trailing slots, so the copy is a no-op.
                        if (frame.function != null) {
                            PyCell[] cells = frame.function.closureCells();
                            int offset = frame.code().localCount() - arg;
                            for (int i = 0; i < arg; i++) {
                                frame.setSlot(offset + i, cells[i]);
                            }
                        }
                        break;
                    }
                    case Opcodes.LOAD_DEREF: {
                        PyObject value = frame.cell(arg).value();
                        if (value == null) {
                            throw frame.unbound(arg);
                        }
                        frame.push(value);
                        break;
                    }
                    case Opcodes.STORE_DEREF:
                        frame.cell(arg).set(frame.pop());
                        break;
                    case Opcodes.DELETE_DEREF: {
                        if (frame.cell(arg).value() == null) {
                            throw frame.unbound(arg);
                        }
                        frame.cell(arg).set(null);
                        break;
                    }

                    // --- building containers --------------------------------------------------
                    case Opcodes.BUILD_TUPLE:
                        frame.push(PyTuple.of(frame.take(arg)));
                        break;
                    case Opcodes.BUILD_LIST:
                        frame.push(PyList.of(frame.take(arg)));
                        break;
                    case Opcodes.BUILD_SET: {
                        PySet set = PySet.empty();
                        for (PyObject item : frame.take(arg)) {
                            set.add(item);
                        }
                        frame.push(set);
                        break;
                    }
                    case Opcodes.BUILD_MAP: {
                        PyObject[] entries = frame.take(2 * arg);
                        PyDict map = PyDict.empty();
                        for (int i = 0; i + 1 < entries.length; i += 2) {
                            map.put(entries[i], entries[i + 1]);
                        }
                        frame.push(map);
                        break;
                    }
                    case Opcodes.BUILD_STRING: {
                        StringBuilder out = new StringBuilder();
                        PyObject[] pieces = frame.take(arg);
                        for (int i = 0; i < pieces.length; i++) {
                            if (!(pieces[i] instanceof PyStr text)) {
                                throw Slots.typeError(
                                        "sequence item %d: expected str instance, %s found",
                                        i, pieces[i].getType().name());
                            }
                            out.append(text.getValue());
                        }
                        frame.push(PyStr.of(out.toString()));
                        break;
                    }
                    case Opcodes.BUILD_SLICE: {
                        PyObject[] bounds = frame.take(arg);
                        frame.push(PySlice.of(
                                bounds[0],
                                bounds[1],
                                arg == 3 ? bounds[2] : PyNone.INSTANCE));
                        break;
                    }

                    // --- comprehension and unpacking helpers ---------------------------------
                    case Opcodes.LIST_APPEND:
                        asList(frame.peek(arg)).add(frame.pop());
                        break;
                    case Opcodes.SET_ADD:
                        asSet(frame.peek(arg)).add(frame.pop());
                        break;
                    case Opcodes.MAP_ADD: {
                        PyDict map = asDict(frame.peek(arg + 1));
                        PyObject value = frame.pop();
                        PyObject key = frame.pop();
                        map.put(key, value);
                        break;
                    }
                    case Opcodes.LIST_EXTEND:
                        extend(asList(frame.peek(arg)), frame.pop());
                        break;
                    case Opcodes.SET_UPDATE:
                        update(asSet(frame.peek(arg)), frame.pop());
                        break;
                    case Opcodes.DICT_UPDATE:
                        mergeInto(asDict(frame.peek(arg)), frame.pop(), null);
                        break;
                    case Opcodes.DICT_MERGE:
                        // The call's target is still under the dict and the callable slot; the
                        // merge refusal names it, the way `_PyEval_FormatKwargsError` does.
                        mergeInto(asDict(frame.peek(arg)), frame.pop(), frame.peek(arg + 2));
                        break;

                    case Opcodes.GET_ITER:
                        frame.push(Slots.iterator(frame.pop()));
                        break;
                    case Opcodes.FOR_ITER: {
                        // An exhausted iterator jumps past the END_FOR that closes the loop: CPython's
                        // _FOR_ITER jumps oparg+1 units so that POP_ITER, not END_FOR, pops the iterator.
                        PyObject target = frame.peek(0);
                        if (!(target instanceof PyIterator iterator)) {
                            throw Slots.typeError(
                                    "'%s' object is not an iterator", target.getType().name());
                        }
                        PyObject next = iterator.nextOrNull();
                        if (next == null) {
                            frame.setIp(frame.jumpTarget(index) + 1);
                        } else {
                            frame.push(next);
                        }
                        break;
                    }
                    case Opcodes.END_FOR:
                        // Only reached when a generator's return value is delivered here; the loop
                        // variable it discards is the value on top.
                        frame.pop();
                        break;
                    case Opcodes.POP_ITER:
                        frame.pop();
                        break;

                    case Opcodes.UNPACK_SEQUENCE:
                        unpack(frame, arg, 0, false);
                        break;
                    case Opcodes.UNPACK_EX:
                        unpack(frame, arg & 0xff, arg >> 8, true);
                        break;

                    // --- pattern matching ------------------------------------------------
                    case Opcodes.GET_LEN:
                        // The subject stays where it was: the comparison that follows this one reads
                        // the length off the top and still has to leave the subject for the unpacking.
                        frame.push(Slots.length(frame.peek(0)));
                        break;
                    case Opcodes.MATCH_MAPPING:
                        frame.push(
                                PyBool.of(
                                        (frame.peek(0).getType().patternBits() & PyType.MAPPING)
                                                != 0));
                        break;
                    case Opcodes.MATCH_SEQUENCE:
                        frame.push(
                                PyBool.of(
                                        (frame.peek(0).getType().patternBits() & PyType.SEQUENCE)
                                                != 0));
                        break;
                    case Opcodes.MATCH_KEYS: {
                        // Both the subject and the keys stay: the failure path of the pattern pops them
                        // itself, two POP_TOPs after the None this leaves behind.
                        PyObject keys = frame.pop();
                        PyObject subject = frame.peek(0);
                        frame.push(keys);
                        frame.push(matchedKeys(subject, (PyTuple) keys));
                        break;
                    }
                    case Opcodes.MATCH_CLASS: {
                        // Three down, one up: the attrs tuple on success, None on a failed match.
                        PyTuple names = (PyTuple) frame.pop();
                        PyObject matcher = frame.pop();
                        PyObject subject = frame.pop();
                        frame.push(matchedAttributes(subject, matcher, names, arg));
                        break;
                    }

                    // --- operators ------------------------------------------------------------
                    case Opcodes.BINARY_OP: {
                        PyObject right = frame.pop();
                        PyObject left = frame.pop();
                        if (arg == BinaryOp.SUBSCR_ARG) {
                            frame.push(Slots.getItem(left, right));
                            break;
                        }
                        BinaryOp op = BinaryOp.of(arg);
                        if (op == null) {
                            throw Slots.notImplemented("BINARY_OP argument " + arg);
                        }
                        frame.push(Slots.augmented(op, left, right, BinaryOp.augmented(arg)));
                        break;
                    }
                    case Opcodes.COMPARE_OP: {
                        CompareOp cmp = CompareOp.of(arg);
                        if (cmp == null) {
                            throw Slots.notImplemented("COMPARE_OP argument " + arg);
                        }
                        PyObject right = frame.pop();
                        PyObject left = frame.pop();
                        PyObject result = Slots.compare(cmp, left, right);
                        frame.push(CompareOp.wrapsInBool(arg) ? PyBool.of(Slots.truth(result)) : result);
                        break;
                    }
                    case Opcodes.IS_OP: {
                        PyObject right = frame.pop();
                        PyObject left = frame.pop();
                        frame.push(PyBool.of((left == right) != (arg == 1)));
                        break;
                    }
                    case Opcodes.CONTAINS_OP: {
                        PyObject container = frame.pop();
                        PyObject item = frame.pop();
                        frame.push(PyBool.of(Slots.contains(container, item) != (arg == 1)));
                        break;
                    }
                    case Opcodes.TO_BOOL:
                        frame.push(PyBool.of(Slots.truth(frame.pop())));
                        break;
                    case Opcodes.UNARY_NEGATIVE:
                        frame.push(Slots.unary(UnaryOp.NEGATIVE, frame.pop()));
                        break;
                    case Opcodes.UNARY_INVERT:
                        frame.push(Slots.unary(UnaryOp.INVERT, frame.pop()));
                        break;
                    case Opcodes.UNARY_NOT: {
                        PyObject value = frame.pop();
                        // The compiler guarantees a bool here (TO_BOOL or a test opcode precedes it),
                        // so the general truth test is only the defensive path.
                        frame.push(PyBool.of(!(value instanceof PyBool bool
                                ? bool.getValue()
                                : Slots.truth(value))));
                        break;
                    }
                    case Opcodes.CALL_INTRINSIC_1:
                        frame.push(intrinsic(frame, arg));
                        break;
                    case Opcodes.CALL_INTRINSIC_2:
                        frame.push(intrinsic2(frame, arg));
                        break;

                    // --- jumps ---------------------------------------------------------------
                    case Opcodes.JUMP_FORWARD:
                    case Opcodes.JUMP_BACKWARD:
                    case Opcodes.JUMP_BACKWARD_NO_INTERRUPT:
                        frame.setIp(frame.jumpTarget(index));
                        break;
                    case Opcodes.POP_JUMP_IF_TRUE:
                        jumpIf(frame, index, Slots.truth(frame.pop()));
                        break;
                    case Opcodes.POP_JUMP_IF_FALSE:
                        jumpIf(frame, index, !Slots.truth(frame.pop()));
                        break;
                    case Opcodes.POP_JUMP_IF_NONE:
                        jumpIf(frame, index, frame.pop() == PyNone.INSTANCE);
                        break;
                    case Opcodes.POP_JUMP_IF_NOT_NONE:
                        jumpIf(frame, index, frame.pop() != PyNone.INSTANCE);
                        break;

                    // --- calls ---------------------------------------------------------------
                    case Opcodes.CALL: {
                        PyObject[] args = frame.take(arg);
                        PyObject self = frame.pop();
                        PyObject callable = frame.pop();
                        frame.push(call(frame, callable,
                                self == null ? args : prepend(self, args), null));
                        break;
                    }
                    case Opcodes.CALL_KW: {
                        PyTuple keywords = (PyTuple) frame.pop();
                        PyObject[] args = frame.take(arg);
                        PyObject self = frame.pop();
                        PyObject callable = frame.pop();
                        frame.push(call(frame, callable,
                                self == null ? args : prepend(self, args), keywords));
                        break;
                    }
                    case Opcodes.CALL_FUNCTION_EX: {
                        PyObject keywords = frame.pop();
                        PyObject positional = frame.pop();
                        frame.pop();
                        PyObject callable = frame.pop();
                        PyObject firstArg =
                                positional instanceof PyTuple tuple && tuple.size() > 0
                                        ? tuple.at(0)
                                        : Monitoring.MISSING;
                        boolean profiled = Tracing.callEnter(frame, callable, firstArg, false);
                        PyObject result;
                        try {
                            result = callWithUnpacking(callable, positional, keywords);
                        } catch (PyRaise raised) {
                            Tracing.callRaise(frame, callable, firstArg, raised.value(), profiled);
                            throw raised;
                        }
                        Tracing.callReturn(frame, callable, firstArg, result, profiled);
                        frame.push(result);
                        break;
                    }

                    // --- functions -----------------------------------------------------------
                    case Opcodes.MAKE_FUNCTION:
                        frame.push(makeFunction(frame, frame.pop()));
                        break;
                    case Opcodes.SET_FUNCTION_ATTRIBUTE: {
                        // The function is on top: MAKE_FUNCTION leaves it above the defaults, closure
                        // or annotation value it is about to be given, which is what it did not pop.
                        PyObject function = frame.pop();
                        PyObject attribute = frame.pop();
                        if (!(function instanceof PyFunction python)) {
                            throw Slots.typeError(
                                    "cannot set attribute on %s", function.getType().name());
                        }
                        python.setAttribute(arg, attribute);
                        frame.push(function);
                        break;
                    }

                    // --- attributes ----------------------------------------------------------
                    case Opcodes.LOAD_ATTR: {
                        String attributeName = frame.name(arg >> 1);
                        PyObject owner = frame.pop();
                        PyObject attribute = Slots.getAttr(owner, attributeName);
                        frame.push((arg & 1) != 0 ? attribute.methodForm() : attribute);
                        if ((arg & 1) != 0) {
                            // The method form hands CALL a receiver slot as well, and CPython fills it
                            // only to avoid making a bound method it would immediately take apart. The
                            // lookup above has already bound whatever binds itself — a class's function
                            // reached through one of its values, a Java method to its object, a
                            // classmethod to its class — so what is left is to hand over nothing, and
                            // let an attribute that came back unbound be called as it came: which is
                            // why `self.weight(2)` to a `@staticmethod` and `span.fget(m)` to a
                            // property's getter are both one-argument calls. What is left unbound keeps the
                            // name of its own class for the refusal, which is `methodForm`'s business.
                            frame.push(null);
                        }
                        break;
                    }
                    case Opcodes.LOAD_SUPER_ATTR: {
                        // Three values down: the loaded `super`, then the class to start after and the
                        // value whose order to walk. The compiler puts both there itself — `LOAD_DEREF
                        // __class__` and `LOAD_FAST self` — so this instruction never asks the frame,
                        // and a method with no first argument never reaches it. Not every `super().name`
                        // does reach it: a name write, a one-argument `super(C).name`, and any implicit
                        // form in a module that also names `super` in module-level code are compiled as
                        // a call of whatever `super` loaded to, which is PySuper.fromFrame()'s business.
                        String attributeName = frame.name(arg >> 2);
                        PyObject self = frame.pop();
                        PyObject klass = frame.pop();
                        PyObject loaded = frame.pop();
                        boolean given = (arg & 2) != 0;
                        PyObject proxy =
                                loaded == PyType.SUPER
                                        ? PySuper.of(klass, self)
                                        : Slots.call(
                                                loaded,
                                                given ? new PyObject[] {klass, self} : new PyObject[0],
                                                null);
                        PyObject reached = Slots.getAttr(proxy, attributeName);
                        frame.push((arg & 1) != 0 ? reached.methodForm() : reached);
                        if ((arg & 1) != 0) {
                            frame.push(null);
                        }
                        break;
                    }
                    case Opcodes.STORE_ATTR: {
                        // Owner on top, value below it — which is the opposite of the order the
                        // compiler loads them, and the reason the name index is read before either.
                        PyObject owner = frame.pop();
                        PyObject value = frame.pop();
                        Slots.setAttr(owner, frame.name(arg), value);
                        break;
                    }
                    case Opcodes.DELETE_ATTR:
                        Slots.delAttr(frame.pop(), frame.name(arg));
                        break;

                    // --- subscripting --------------------------------------------------------
                    case Opcodes.BINARY_SLICE: {
                        // a[i:j] builds the slice and indexes with it in one step, so the two bounds
                        // are separate stack entries and there is no step to read.
                        PyObject stop = frame.pop();
                        PyObject start = frame.pop();
                        PyObject container = frame.pop();
                        frame.push(Slots.getItem(
                                container, PySlice.of(start, stop, PyNone.INSTANCE)));
                        break;
                    }
                    case Opcodes.STORE_SLICE: {
                        PyObject stop = frame.pop();
                        PyObject start = frame.pop();
                        PyObject container = frame.pop();
                        PyObject value = frame.pop();
                        Slots.setItem(
                                container,
                                PySlice.of(start, stop, PyNone.INSTANCE),
                                value);
                        break;
                    }
                    case Opcodes.STORE_SUBSCR: {
                        PyObject key = frame.pop();
                        PyObject container = frame.pop();
                        Slots.setItem(container, key, frame.pop());
                        break;
                    }
                    case Opcodes.DELETE_SUBSCR: {
                        PyObject key = frame.pop();
                        Slots.delItem(frame.pop(), key);
                        break;
                    }

                    // --- generators ----------------------------------------------------------
                    //
                    // Both of these are returns: the value goes out to whatever asked, and the frame is
                    // left behind rather than finished — parked on the instruction the next entry runs,
                    // with nothing above it. Neither one raises. CPython's note on YIELD_VALUE says why
                    // that matters: an exception raised while parking would be taken for a failed
                    // {@code close()} or {@code throw()}, and the compiler treats it as exactly that.
                    case Opcodes.RETURN_GENERATOR: {
                        int flags = frame.code().flags();
                        if ((flags & PyCode.CO_ASYNC_GENERATOR) != 0) {
                            // _Py_MakeCoro answers one of three objects by these bits. An async generator
                            // has a body this runtime cannot drive yet — its four protocol methods are
                            // awaitables of their own — so only its creation and type are here.
                            PyAsyncGenerator generator = new PyAsyncGenerator(frame);
                            frame.park(index + 1);
                            return generator;
                        }
                        if ((flags & PyCode.CO_COROUTINE) != 0) {
                            PyCoroutine coroutine = new PyCoroutine(frame);
                            frame.park(index + 1);
                            return coroutine;
                        }
                        // The frame the call was making is handed over with its arguments bound and its
                        // cells shared, and the POP_TOP that would have discarded this call's None is
                        // what the first step runs.
                        PyGenerator generator = new PyGenerator(frame);
                        frame.park(index + 1);
                        return generator;
                    }
                    case Opcodes.GET_AWAITABLE:
                        // The awaitable is replaced by the iterator a SEND loop drives. A coroutine is
                        // already one, a generator is one without saying so, and everything else
                        // declares `__await__` — whose absence is the refusal.
                        frame.push(awaitable(frame.pop(), arg));
                        break;
                    case Opcodes.GET_AITER:
                        // `async for` asks for the iterator once, and the answer is kept as it stands:
                        // the two tests are the reference's, and the second one is why a bad
                        // `__aiter__` is reported at this instruction rather than at the first step.
                        frame.push(asyncIterator(frame.pop()));
                        break;
                    case Opcodes.GET_ANEXT:
                        // The iterator stays where it is and the awaitable goes on top of it, so the
                        // `SEND` loop that follows can replace the awaitable with what it answers
                        // without losing the iterator the next turn asks again.
                        frame.push(asyncNext(frame.peek(0)));
                        break;
                    case Opcodes.END_ASYNC_FOR: {
                        // The landing place of the exception the `SEND` loop's awaitable raises when
                        // the iteration is over: the exit under the exception is the value the waiting
                        // frame reads, and anything else is not an end at all.
                        PyObject thrown = frame.pop();
                        frame.pop();
                        if (!(thrown instanceof PyBaseException error)
                                || !error.matches(ExceptionTypes.STOP_ASYNC_ITERATION)) {
                            throw PyRaise.reraise((PyBaseException) thrown);
                        }
                        break;
                    }
                    case Opcodes.YIELD_VALUE: {
                        // Report the yield while the value is still on the stack, as the reference's
                        // instrumentation does: a trace function that moves the frame from this event
                        // makes the loop continue there instead of yielding, popping whatever the
                        // target line was not compiled with.
                        if (Tracing.active() && Tracing.yieldEvent(frame, index, frame.peek(0))) {
                            continue;
                        }
                        // The argument is the whole of the difference between a yield and a delegation's:
                        // the same park, with the iterator left on the stack under the value that goes out.
                        frame.park(index + 1, arg != 0);
                        return frame.pop();
                    }

                    // --- yield from ------------------------------------------------------------
                    //
                    // A delegation is a loop the compiler wrote, and these four instructions are the loop.
                    // The frame's value stack holds the iterator it stands on under the value the last step
                    // left, and the exception table rows around them say what an error does to that pair:
                    // the ones from before the yield pop the frame to nothing at all — the delegation is
                    // abandoned either way — and the one from the yield itself leaves both in place for
                    // CLEANUP_THROW to decide in.
                    case Opcodes.GET_YIELD_FROM_ITER:
                        // `iter()` on the expression, kept as the object it answers with: the steps ask it,
                        // `gi_yieldfrom` names it, and a delegate Python wrote is asked by attribute.
                        frame.push(Slots.getIter(frame.pop()));
                        break;
                    case Opcodes.SEND: {
                        // The value the caller handed in is what the delegate is stepped with, and the
                        // answer takes its place: `receiver, value -- receiver, retval`, so the loop always
                        // reads the iterator from the same depth.
                        PyObject receiver = frame.peek(1);
                        PyObject sent = frame.pop();
                        PyIterator driver = Slots.asIterator(receiver);
                        PyObject answer;
                        boolean finished;
                        if (sent == PyNone.INSTANCE && driver != null) {
                            // `next()`, at the iteration slot itself. No answer is the end of the loop, and
                            // the exception that ended it is where the value of the expression lives.
                            answer = driver.nextOrNull();
                            finished = answer == null;
                            if (finished) {
                                PyBaseException stopped = driver.exhaustion();
                                answer = stopped == null ? PyNone.INSTANCE : stopped.value();
                                if (stopped != null) {
                                    // The reference raises the ending into this frame and lets the
                                    // END_SEND handler take it, so a trace reports an `exception`
                                    // event here even though this loop keeps the value instead.
                                    Tracing.exception(frame, stopped);
                                }
                            }
                        } else {
                            // `send` is asked of the delegate as an attribute, so a delegate that never
                            // promised one is refused by its own name — and a `StopIteration` it raises
                            // instead of answering with is the same ending the iteration slot's null was.
                            try {
                                answer = Slots.call(
                                        Slots.getAttr(receiver, "send"), new PyObject[] {sent}, null);
                                finished = false;
                            } catch (PyRaise ended) {
                                if (!ended.value().matches(ExceptionTypes.STOP_ITERATION)) {
                                    throw ended;
                                }
                                answer = ended.value().value();
                                finished = true;
                                Tracing.exception(frame, ended.value());
                            }
                        }
                        frame.push(answer);
                        if (finished) {
                            // Past the caches, onto the END_SEND that closes the delegation. Unlike
                            // FOR_ITER's, this jump's target is taken exactly as the argument gives it.
                            frame.setIp(frame.jumpTarget(index));
                        }
                        break;
                    }
                    case Opcodes.END_SEND: {
                        // The delegation is over and its iterator is not needed any more: the value it
                        // ended with moves down into the slot the iterator stood in.
                        PyObject value = frame.pop();
                        frame.replace(0, value);
                        break;
                    }
                    case Opcodes.CLEANUP_THROW: {
                        // An exception thrown into a frame that is parked on a delegation, which the
                        // delegate is not there to answer: the frame decides between ending the delegation
                        // with this exception's value and giving the exception back.
                        PyBaseException thrown = asException(frame.peek(0));
                        if (!thrown.matches(ExceptionTypes.STOP_ITERATION)) {
                            // Left exactly as the handler came in with it, and repeated the way `RERAISE`
                            // repeats one: the error already names where it failed, and this frame is on
                            // the report for this pass once rather than twice.
                            logsFrame = false;
                            throw PyRaise.reraise(thrown);
                        }
                        frame.pop();
                        // The value last sent in, which nothing reads after a delegation has ended, goes
                        // with the exception — and the iterator's slot is filled with `None` rather than
                        // dropped, so that the depth the handler was written at still holds and the jump
                        // back to the END_SEND works exactly as it does for a delegation that ended itself.
                        frame.pop();
                        frame.replace(0, PyNone.INSTANCE);
                        frame.push(thrown.value());
                        break;
                    }

                    // --- returning and raising ----------------------------------------------
                    case Opcodes.RETURN_VALUE:
                        return frame.pop();
                    case Opcodes.RAISE_VARARGS: {
                        Raised raised = raise(frame, arg);
                        logsFrame = raised.logged();
                        throw raised.error();
                    }

                    // --- handling an exception ---------------------------------------------
                    //
                    // A handler is entered with its exception on top of the stack, put there while
                    // unwinding. These four opcodes are the only way it becomes Python-visible state:
                    // there is no block stack and no runtime stack of handlers to consult.
                    case Opcodes.PUSH_EXC_INFO: {
                        // The exception the enclosing handler was running for, if any, goes under this
                        // one so that POP_EXCEPT can put it back; a bare None is "no handler outside me".
                        // Read off the head of the chain rather than by the walk that `sys.exc_info()`
                        // takes: CPython writes and reads this item directly, so a generator that handles
                        // nothing hands back its own None here, not the caller's exception under it.
                        PyObject inHandler = frame.pop();
                        PyObject enclosing = PyRuntime.handlerValue();
                        PyRuntime.setHandledException(inHandler);
                        frame.push(enclosing);
                        frame.push(inHandler);
                        break;
                    }
                    case Opcodes.CHECK_EXC_MATCH: {
                        // Neither value is taken off the stack first: CPython leaves both where they are
                        // when it refuses the clause itself, and the level an unwind pops to discards any
                        // leftovers regardless.
                        PyObject clause = frame.peek(0);
                        frame.replace(0, PyBool.of(catches((PyBaseException) frame.peek(1), clause)));
                        break;
                    }
                    case Opcodes.CHECK_EG_MATCH: {
                        // The two refusals an `except*` makes of its clause, before the value is asked
                        // anything and in this order: every name has to be an exception class, and then
                        // none of them may be a group. A group clause can never select anything, so it is
                        // refused rather than left to catch nothing.
                        PyObject clause = frame.peek(0);
                        PyBaseExceptionGroup.checkClause(clause);
                        PyObject value = frame.peek(1);
                        // `_PyEval_ExceptionGroupMatch` starts with a None test: a clause that took
                        // everything leaves None in this slot for the ones after it, and those
                        // simply match nothing.
                        PyObject[] halves =
                                value == PyNone.INSTANCE
                                        ? new PyObject[] {PyNone.INSTANCE, PyNone.INSTANCE}
                                        : PyBaseExceptionGroup.clause(
                                                (PyBaseException) value, clause, frame);
                        if (halves[1] != PyNone.INSTANCE) {
                            // `PyErr_SetHandledException`: the part that matched is what the body runs for,
                            // so `sys.exc_info()` and a bare `raise` inside an `except*` clause read the
                            // group this clause selected rather than the whole one that was raised.
                            PyRuntime.setHandledException(halves[1]);
                        }
                        // The two slots the value and the clause stood in, in the order the compiler laid
                        // the handler out for: what is left over below, and what this clause got.
                        frame.replace(1, halves[0]);
                        frame.replace(0, halves[1]);
                        break;
                    }
                    case Opcodes.POP_EXCEPT:
                        PyRuntime.setHandledException(frame.pop());
                        break;
                    case Opcodes.RERAISE: {
                        PyObject again = frame.pop();
                        if (arg != 0) {
                            // The offset the handler came in with, kept under the exception for this
                            // moment: the report names where the exception first failed, not this
                            // instruction. The table is still searched from the re-raise itself, which is
                            // why moving the report site must not move the lookup site.
                            frame.restoreRaisedAt(lastiUnit(frame, arg));
                        }
                        // The other jump past the logging: an exception coming back out of the handler it
                        // was caught in keeps the traceback it came in with, so this frame is not entered
                        // again on top of it.
                        logsFrame = false;
                        throw PyRaise.reraise(asException(again));
                    }

                    // --- the with statement --------------------------------------------------
                    //
                    // A `with` is compiled into a value stack a handler can be re-entered on: `__exit__`
                    // and the value it belongs to are put there before the body runs and live under it
                    // the whole time, so the exception path finds them again at a depth the compiler
                    // already knew. These two instructions are the only ones that read that arrangement,
                    // and `POP_EXCEPT`, `PUSH_EXC_INFO` and `RERAISE` above are the rest of it.
                    case Opcodes.LOAD_SPECIAL: {
                        PyObject self = frame.pop();
                        PyType owner = self.getType();
                        PyObject member = Specials.member(owner, SPECIAL_METHODS[arg]);
                        // Read off the type and from nowhere else, which is why this asks Specials
                        // rather than Slots.getAttr: `held.__enter__ = f` does not make a value usable
                        // by `with`, and the refusal says so about the type.
                        if (member == null) {
                            throw Slots.typeError(noSpecialMethod(owner, arg));
                        }
                        // The receiver is left in its slot only for a member that takes it as an argument
                        // — CPython's `Py_TPFLAGS_METHOD_DESCRIPTOR`, which is an unbound built-in method
                        // such as `str.upper` and nothing else. Every other member is read through: a
                        // function binds, a staticmethod unwraps, a property hands back what its getter
                        // says, and a member that answers for nothing at all is handed over as it is with
                        // the receiver gone, which is why `__enter__ = len` is a call of `len()` and
                        // `__enter__ = 1` is CPython's "not callable" rather than a call of `1(self)`.
                        if (member instanceof PyMethodDescriptor unbound) {
                            frame.push(unbound);
                            frame.push(self);
                        } else {
                            frame.push(Descriptors.get(member, self, owner));
                            frame.push(null);
                        }
                        break;
                    }
                    case Opcodes.WITH_EXCEPT_START: {
                        // Five deep, in the order the compiler put them: `__exit__`, its receiver or
                        // nothing, the offset this handler came in with, the exception the enclosing
                        // handler was running for, and this one. Only the last two are read; the rest
                        // stay for POP_EXCEPT and for the three POP_TOPs a suppressed exception ends on.
                        PyBaseException error = (PyBaseException) frame.peek(0);
                        PyObject receiver = frame.peek(3);
                        PyObject exit = frame.peek(4);
                        PyObject[] arguments =
                                new PyObject[] {error.getType(), error, error.traceback()};
                        frame.push(
                                Slots.call(
                                        exit,
                                        receiver == null ? arguments : prepend(receiver, arguments),
                                        null));
                        break;
                    }

                    // --- importing -----------------------------------------------------------
                    case Opcodes.IMPORT_NAME:
                        frame.push(importModule(frame, arg));
                        break;
                    case Opcodes.IMPORT_FROM:
                        frame.push(importFrom(frame, frame.name(arg)));
                        break;

                    // --- f-strings -----------------------------------------------------------
                    case Opcodes.CONVERT_VALUE:
                        frame.push(convertValue(frame.pop(), arg));
                        break;
                    case Opcodes.FORMAT_SIMPLE: {
                        PyObject value = frame.pop();
                        // An exact str needs no work, which is why CPython keeps that case inline.
                        frame.push(value instanceof PyStr text
                                ? text
                                : Formats.formatValue(value, ""));
                        break;
                    }
                    case Opcodes.FORMAT_WITH_SPEC: {
                        PyObject spec = frame.pop();
                        PyObject value = frame.pop();
                        // The specification is turned into text first, so a nested expression that is
                        // not a string formats as its str() rather than being refused.
                        frame.push(Formats.formatValue(value, Slots.str(spec)));
                        break;
                    }

                    // --- t-strings (PEP 750) -------------------------------------------------
                    case Opcodes.BUILD_TEMPLATE: {
                        PyObject interpolations = frame.pop();
                        PyObject strings = frame.pop();
                        frame.push(PyTemplate.build(
                                (PyTuple) strings, (PyTuple) interpolations));
                        break;
                    }
                    case Opcodes.BUILD_INTERPOLATION: {
                        // The low two bits say whether a format spec was pushed; the rest is the
                        // conversion, 0 for none and 1, 2, 3 for !s, !r, !a.
                        PyObject formatSpec = (arg & 1) != 0 ? frame.pop() : null;
                        PyObject expression = frame.pop();
                        PyObject value = frame.pop();
                        frame.push(PyInterpolation.of(value, expression, arg >> 2, formatSpec));
                        break;
                    }

                    case Opcodes.SETUP_ANNOTATIONS: {
                        PyObject holder = frame.nameHolder();
                        PyStr key = PyStr.interned("__annotations__");
                        if (readMapping(holder, key) == null) {
                            putMapping(holder, key, PyDict.empty());
                        }
                        break;
                    }

                    case Opcodes.INTERPRETER_EXIT:
                        throw Slots.runtimeError("INTERPRETER_EXIT outside a frame");

                    default:
                        throw notCovered(opcode, arg);
                }
            } catch (PyRaise raised) {
                if (logsFrame) {
                    PyTraceback.logFrame(frame, raised.value());
                    Tracing.exception(frame, raised.value());
                }
                unwind(frame, raised);
            } catch (StackOverflowError overflow) {
                // CPython counts C recursion, so a slot wrapper that ends up calling itself — `Foo.__repr__
                // = Foo.__str__` makes `str()` and `repr()` trade places until the limit — fails at the
                // call instruction with an ordinary `RecursionError`, and the `try` that surrounds the call
                // catches it. The JVM's overflow arrives as an Error instead; raising it here, where the
                // loop still knows which instruction failed, lets this frame's own handler table route it
                // exactly as CPython's does, instead of losing the frame's handlers to the boundary above.
                PyRaise raised = PyRaise.raise(
                        ExceptionTypes.RECURSION_ERROR, "maximum recursion depth exceeded");
                if (logsFrame) {
                    PyTraceback.logFrame(frame, raised.value());
                    Tracing.exception(frame, raised.value());
                }
                unwind(frame, raised);
            } catch (RuntimeException leaked) {
                // A Java exception the instruction did not intend to raise. Remember the Python line it
                // crossed — the Java stack names only internals — and let it travel unchanged: turning it
                // into a Python exception here would hide a runtime bug behind an ordinary error.
                rememberLeak(frame, index, leaked);
                throw leaked;
            }
        }
        throw Slots.runtimeError(
                "ran off the end of " + frame.code().qualName() + " without returning");
    }

    /**
     * CPython's {@code exception_unwind}, for this frame and this exception only.
     *
     * <p>The row covering the instruction that failed says how much of the value stack the handler
     * expects, whether to leave the offset of the failed instruction below the exception for a
     * {@code RERAISE} to restore, and where to resume. Resuming is done by pointing the instruction
     * pointer there and returning, so the loop above runs a handler as what it always was: more
     * instructions of the same frame, on a stack the compiler already knew the depth of.
     *
     * <p>No exception is stored on the way in: Java is carrying it, and the runtime's handled slot is
     * written by the handler's own {@code PUSH_EXC_INFO}, which is what lets {@code sys.exc_info()}, a
     * bare {@code raise} and an implicit {@code __context__} read the exception a handler is running for
     * rather than whatever is merely in flight.
     *
     * @throws PyRaise unchanged, when this frame has no row covering that instruction
     */
    private static void unwind(Frame frame, PyRaise raised) {
        PyCode.Handler handler = frame.code().handlerFor(frame.executing());
        if (handler == null) {
            throw raised;
        }
        frame.popTo(handler.stackLevel());
        if (handler.pushLasti()) {
            frame.push(PyInt.of(frame.unitRaisedAt()));
        }
        frame.push(raised.value());
        frame.setIp(handler.targetIndex());
    }

    // --- helpers -------------------------------------------------------------------------

    private static void jumpIf(Frame frame, int index, boolean take) {
        if (take) {
            frame.setIp(frame.jumpTarget(index));
        }
    }

    private static void pushPair(Frame frame, PyObject first, PyObject second, int arg) {
        if (first == null) {
            throw frame.unbound(arg >> 4);
        }
        if (second == null) {
            throw frame.unbound(arg & 15);
        }
        frame.push(first);
        frame.push(second);
    }

    /**
     * The five objects {@code LOAD_COMMON_CONSTANT} can name, by 3.14's {@code _common_constants}.
     *
     * <p>3.13's table was three exceptions; 3.14 replaced the last of them with {@code tuple} and added the
     * two builtins that a call with a generator argument is inlined for — {@code all(x for x in y)} compiles
     * to a {@code COPY}/{@code IS_OP} identity check against entry 3, and the loop that follows only runs if
     * the callable really is that object. The two entries therefore have to be the very functions the
     * namespace filed, frozen when it was built: rebinding {@code builtins.all} makes the check fail and the
     * call travel the {@code CALL} path instead, which is what it does in CPython, where {@code
     * interp->common_consts} is written once at startup.
     */
    private static PyObject commonConstant(int arg) {
        return switch (arg) {
            case 0 -> ExceptionTypes.ASSERTION_ERROR;
            case 1 -> ExceptionTypes.NOT_IMPLEMENTED_ERROR;
            case 2 -> PyType.TUPLE;
            case 3 -> Builtins.commonAll;
            case 4 -> Builtins.commonAny;
            default -> throw Slots.notImplemented("common constant " + arg);
        };
    }

    /**
     * What {@code await} is handed: a coroutine as it stands, anything else through its {@code __await__}.
     *
     * <p>This is CPython's {@code _PyEval_GetAwaitable}. A coroutine is its own awaitable — the wrapper a
     * program gets from {@code __await__} is only made when one is asked for — but one that is already
     * standing on a delegation cannot be awaited a second time, and says so rather than being stepped
     * twice. A generator marked by {@code types.coroutine} is its own awaitable too, which is how the
     * standard library turns a generator into a suspension — {@code await async_yield(None)} — while a
     * plain generator is not awaitable at all. The two objects an async generator hands out are the
     * same: their {@code __await__} is themselves, and stepping them is what {@code send} does.
     *
     * <p>Everything else has to name an {@code __await__}, and what it answers with has to be an
     * iterator: a coroutine there is the mistake PEP 492 spells out, and a non-iterator is the other.
     * The argument {@code GET_AWAITABLE} carries says which half of an {@code async with} made the
     * question, which is the whole of the difference in what a type without {@code __await__} is told.
     */
    static PyObject awaitable(PyObject value, int arg) {
        if (value instanceof PyCoroutine coroutine) {
            if (coroutine.awaitingDelegate()) {
                throw Slots.runtimeError("coroutine is being awaited already");
            }
            return coroutine;
        }
        // A plain generator is not awaitable: only the code flag `types.coroutine` sets makes it one.
        if (value instanceof PyGenerator generator) {
            if (generator.isIterableCoroutine()) {
                return value;
            }
        }
        if (value instanceof PyAsyncGenASend || value instanceof PyAsyncGenAThrow) {
            return value;
        }
        PyObject getter;
        try {
            getter = Slots.getAttr(value, "__await__");
        } catch (PyRaise missing) {
            if (!missing.value().matches(ExceptionTypes.ATTRIBUTE_ERROR)) {
                throw missing;
            }
            if (arg == 1) {
                throw Slots.typeError(
                        "'async with' received an object from __aenter__ that does not implement"
                                + " __await__: %s",
                        value.getType().name());
            }
            if (arg == 2) {
                throw Slots.typeError(
                        "'async with' received an object from __aexit__ that does not implement"
                                + " __await__: %s",
                        value.getType().name());
            }
            throw Slots.typeError("'%s' object can't be awaited", value.getType().name());
        }
        PyObject awaitable = Slots.call(getter, new PyObject[0], null);
        if (awaitable instanceof PyCoroutine || awaitable instanceof PyAsyncGenerator) {
            throw Slots.typeError("__await__() returned a coroutine");
        }
        if (Slots.asIterator(awaitable) == null) {
            throw Slots.typeError(
                    "__await__() returned non-iterator of type '%s'",
                    awaitable.getType().name());
        }
        return awaitable;
    }

    /**
     * {@code GET_AITER}: the {@code __aiter__} call, with the two refusals the reference words itself.
     *
     * <p>The result is kept as it stands — not wrapped — because {@code GET_ANEXT} asks <em>that</em>
     * object for every item. The second check is what makes a bad {@code __aiter__} fail at the loop
     * rather than at its first turn.
     */
    private static PyObject asyncIterator(PyObject value) {
        PyObject getter;
        try {
            getter = Slots.getAttr(value, "__aiter__");
        } catch (PyRaise missing) {
            if (!missing.value().matches(ExceptionTypes.ATTRIBUTE_ERROR)) {
                throw missing;
            }
            throw Slots.typeError(
                    "'async for' requires an object with __aiter__ method, got %s",
                    value.getType().filedName());
        }
        PyObject iterator = Slots.call(getter, new PyObject[0], null);
        try {
            Slots.getAttr(iterator, "__anext__");
        } catch (PyRaise missing) {
            if (!missing.value().matches(ExceptionTypes.ATTRIBUTE_ERROR)) {
                throw missing;
            }
            throw Slots.typeError(
                    "'async for' received an object from __aiter__ that does not implement"
                            + " __anext__: %s",
                    iterator.getType().filedName());
        }
        return iterator;
    }

    /**
     * {@code GET_ANEXT}: {@code __anext__()} and then the awaitable that call's answer is.
     *
     * <p>The awaitable is what goes on the stack, because the {@code SEND} loop that follows drives it
     * — an {@code async_generator_asend} for an async generator, a coroutine for an {@code async def}.
     */
    private static PyObject asyncNext(PyObject iterator) {
        PyObject getter;
        try {
            getter = Slots.getAttr(iterator, "__anext__");
        } catch (PyRaise missing) {
            if (!missing.value().matches(ExceptionTypes.ATTRIBUTE_ERROR)) {
                throw missing;
            }
            throw Slots.typeError(
                    "'async for' requires an iterator with __anext__ method, got %s",
                    iterator.getType().filedName());
        }
        PyObject next = Slots.call(getter, new PyObject[0], null);
        try {
            return awaitable(next, 0);
        } catch (PyRaise invalid) {
            if (!invalid.value().matches(ExceptionTypes.TYPE_ERROR)) {
                throw invalid;
            }
            throw Slots.typeError(
                    "'async for' received an invalid object from __anext__: %s",
                    next.getType().filedName());
        }
    }

    private static PyRaise notCovered(int opcode, int arg) {
        String name = Opcodes.name(opcode);
        if (Opcodes.specialised(opcode)) {
            return Slots.notImplemented(
                    "the specialized opcode " + name + "; the code object was not read unspecialized");
        }
        return Slots.notImplemented("the opcode " + name + " (argument " + arg + ")");
    }

    // --- names ---------------------------------------------------------------------------

    /**
     * Read {@code name} from the mapping a class body is filling, or null when it does not hold it.
     *
     * <p>An exact dict answers directly. Any other mapping — a dict subclass is the case that matters,
     * because {@code __prepare__} may return one — is asked through its own {@code __getitem__}, and the
     * KeyError that means "not here" answers null, which is how CPython's {@code PyObject_GetItem}
     * fallback behaves.
     */
    private static PyObject readMapping(PyObject mapping, PyStr name) {
        return Slots.mappingGet(mapping, name);
    }

    private static void putMapping(PyObject mapping, PyStr name, PyObject value) {
        Slots.mappingPut(mapping, name, value);
    }

    private static PyObject loadName(Frame frame, String name) {
        PyStr key = PyStr.interned(name);
        PyObject value = readMapping(frame.nameHolder(), key);
        return value != null ? value : lookupGlobal(frame, name);
    }

    /** Globals, then the frame's own builtins: CPython's order for a name that is not local. */
    private static PyObject lookupGlobal(Frame frame, String name) {
        // A `STRING` evaluation runs with an empty namespace in the reference, so every name — even
        // one the module or the builtins carry — is spelled by its text instead of its value.
        PyObject spelled = AnnotationLib.overridingName(name);
        if (spelled != null) {
            return spelled;
        }
        PyStr key = PyStr.interned(name);
        PyObject value = readMapping(frame.globals(), key);
        if (value != null) {
            return value;
        }
        // The builtins a frame sees are the ones its globals name under `__builtins__`, not the
        // interpreter's own table: a custom mapping is asked through its `__getitem__`, so a missing
        // name is the same NameError while an accessor that raises has its own error travel out.
        value = readMapping(frame.builtins(), key);
        if (value != null) {
            return value;
        }
        // An annotate function called with `FORMAT_FORWARDREF` resolves what it can and spells the
        // rest as `ForwardRef`s, which is how `typing.NamedTuple` reads an annotation that names a
        // module the program only imported under `TYPE_CHECKING`.
        PyObject forward = AnnotationLib.forwardReferenceName(name);
        if (forward != null) {
            return forward;
        }
        throw Slots.nameError(name);
    }

    private static void storeName(Frame frame, String name, PyObject value) {
        putMapping(frame.nameHolder(), PyStr.interned(name), value);
    }

    // --- containers ----------------------------------------------------------------------

    private static PyList asList(PyObject value) {
        if (value instanceof PyList list) {
            return list;
        }
        throw Slots.typeError("'%s' object is not a list", value.getType().name());
    }

    private static PySet asSet(PyObject value) {
        // A frozenset is a set for reading but not for `SET_ADD`/`SET_UPDATE`: those two build a
        // set literal or comprehension, and the reference refuses the frozen type by name.
        if (value instanceof PySet set && !(value instanceof PyFrozenSet)) {
            return set;
        }
        throw Slots.typeError("'%s' object is not a set", value.getType().name());
    }

    private static PyDict asDict(PyObject value) {
        if (value instanceof PyDict map) {
            return map;
        }
        throw Slots.typeError("'%s' object is not a dict", value.getType().name());
    }

    private static void extend(PyList list, PyObject iterable) {
        PyIterator iterator = Slots.iteratorOrNull(iterable);
        if (iterator == null) {
            throw Slots.typeError(
                    "Value after * must be an iterable, not %s", iterable.getType().name());
        }
        list.reserve(Slots.lengthHint(iterable, 8));
        PyObject item;
        while ((item = iterator.nextOrNull()) != null) {
            list.add(item);
        }
    }

    private static void update(PySet set, PyObject iterable) {
        PyIterator iterator = Slots.iterator(iterable);
        PyObject item;
        while ((item = iterator.nextOrNull()) != null) {
            set.add(item);
        }
    }

    /**
     * {@code DICT_UPDATE} and {@code DICT_MERGE}, which differ only in who checks the keys: a call's
     * keyword dictionary is checked by the binder that turns it into keyword names, not here.
     *
     * <p>{@code _PyDict_MergeEx} itself accepts any key; what refuses a non-string one is
     * {@code _PyStack_UnpackDict}, on the way into a Python function, and the C-level {@code tp_init}
     * of a builtin type never sees that step. Keeping the keys as they are is what lets an {@code _ast}
     * node constructor receive them, and {@link #callWithUnpacking} keeps the refusal for everything
     * else.
     */
    private static void mergeInto(PyDict target, PyObject source, PyObject callable) {
        // `DICT_MERGE` (`override == 2`) is the call's keyword collection, and a key that is
        // already there is `_PyEval_FormatKwargsError`'s "got multiple values"; `DICT_UPDATE`
        // (`override == 0`) is a display and overwrites.
        boolean merging = callable != null;
        if (source instanceof PyDict map) {
            for (java.util.Map.Entry<PyObject, PyObject> entry : map.getItems().entrySet()) {
                PyObject key = entry.getKey();
                if (merging && target.hasKey(key)) {
                    throw Slots.typeError(
                            "%s got multiple values for keyword argument '%s'",
                            functionStr(callable), Slots.str(key));
                }
                target.put(key, entry.getValue());
            }
            return;
        }
        // `_PyDict_MergeEx` asks the source for `keys()` and reads each key back, which is why an
        // `os.environ` — a `MutableMapping` wrapper, not a dict — can be unpacked with `{**os.environ}`.
        PyObject keysMethod = Slots.findAttr(source, "keys");
        if (keysMethod == null) {
            if (callable == null) {
                throw Slots.typeError(
                        "'%s' object is not a mapping", source.getType().name());
            }
            // `_PyEval_FormatKwargsError`: a call's merge names the callable it was collecting for,
            // `{**x}` has no callable to name.
            throw Slots.typeError(
                    "%s argument after ** must be a mapping, not %s",
                    functionStr(callable), source.getType().name());
        }
        PyObject keys = Slots.call(keysMethod, new PyObject[0], null);
        PyIterator iterator = Slots.iterator(keys);
        PyObject key;
        while ((key = iterator.nextOrNull()) != null) {
            if (merging && target.hasKey(key)) {
                throw Slots.typeError(
                        "%s got multiple values for keyword argument '%s'",
                        functionStr(callable), Slots.str(key));
            }
            target.put(key, Slots.getItem(source, key));
        }
    }

    // --- unpacking ----------------------------------------------------------------------

    /**
     * {@code UNPACK_SEQUENCE} and {@code UNPACK_EX}, which share the reading and differ in what they
     * leave behind: {@code before} values, a list of the rest, then {@code after} values, with the
     * first element of the sequence on top so that the stores that follow happen in source order.
     *
     * Only {@code UNPACK_EX} passes a nonzero {@code starred}. It matters for the wording: a starred
     * target can absorb the surplus, so it never reports "too many" and its shortage says
     * "at least" — which is what the absence of a fixed expectation looks like from Python.
     */
    private static void unpack(Frame frame, int before, int after, boolean starred) {
        PyObject source = frame.pop();
        java.util.List<PyObject> items = new java.util.ArrayList<>();
        // Only an exact tuple or list takes the measured shortcut: a subclass may declare its own
        // `__iter__`, and CPython's `unpack_iterable` asks the iterator rather than reading the
        // storage, which is observable (`platform.uname_result` yields six values from five items).
        if (source.getType() == PyType.TUPLE) {
            PyTuple tuple = (PyTuple) source;
            for (int i = 0; i < tuple.size(); i++) {
                items.add(tuple.at(i));
            }
        } else if (source.getType() == PyType.LIST) {
            items.addAll(((PyList) source).getItems());
        } else {
            // One `__iter__` call and one only: asking whether the value is iterable and then asking
            // for its iterator would run the method twice, and a profiler watching the two would see
            // one call for a body that ran once. A non-starred target stops one past its count:
            // CPython's `unpack_iterable` reports "too many values" without draining an iterator
            // that may never end (`__getitem__` returning forever), so reading it out is wrong.
            PyIterator iterator = Slots.iteratorOrNull(source);
            if (iterator == null) {
                throw Slots.typeError(
                        "cannot unpack non-iterable %s object", source.getType().name());
            }
            int limit = starred ? Integer.MAX_VALUE : before + after + 1;
            PyObject item;
            while (items.size() < limit && (item = iterator.nextOrNull()) != null) {
                items.add(item);
            }
        }
        int wanted = before + after;
        if (items.size() < wanted) {
            throw Slots.valueError(
                    "not enough values to unpack (expected %s%d, got %d)",
                    starred ? "at least " : "", wanted, items.size());
        }
        if (!starred && items.size() > wanted) {
            // `unpack_iterable` names the total only for the three exact containers it can measure;
            // a plain iterator is stopped one past the count, so its total is unknown.
            if (source instanceof PyTuple || source instanceof PyList) {
                throw Slots.valueError(
                        "too many values to unpack (expected %d, got %d)", wanted, items.size());
            }
            if (source instanceof PyDict dict) {
                throw Slots.valueError(
                        "too many values to unpack (expected %d, got %d)", wanted, dict.size());
            }
            throw Slots.valueError("too many values to unpack (expected %d)", wanted);
        }
        for (int i = items.size() - 1; i >= items.size() - after; i--) {
            frame.push(items.get(i));
        }
        if (starred) {
            frame.push(PyList.of(
                    items.subList(before, items.size() - after).toArray(new PyObject[0])));
        }
        for (int i = before - 1; i >= 0; i--) {
            // Reverse order, so the leftmost element ends up on top and the stores that follow it
            // happen in source order — the convention UNPACK_SEQUENCE is defined by.
            frame.push(items.get(i));
        }
    }

    // --- pattern matching ------------------------------------------------------------------

    /**
     * CPython's {@code dummy = object()} for {@code MATCH_KEYS}.
     *
     * <p>Made here rather than by calling {@code object}, which this runtime refuses as a call because a
     * program has no use for the answer. The identity is the whole of what it is for: {@code get} hands
     * it back untouched when the key is not there, and no value of a mapping can be it. Only a type that
     * carries the mapping flag reaches {@link #matchedKeys}, and none of them shows the default to
     * Python, so the difference between this and a real {@code object()} has no way to be seen.
     */
    private static final PyObject ABSENT = new PyObject(PyType.OBJECT) {};

    /**
     * {@code MATCH_KEYS}: the values behind the keys, in the order the pattern spells them, or {@code
     * None} when one of them is not there.
     *
     * <p>The reading is the two-argument form of the subject's {@code get}, which is what CPython uses
     * and for the two reasons it says: one call both asks for the key and takes the answer back with no
     * exception to clear, and a mapping that would create a key on a miss never gets the chance. A
     * pattern naming no keys asks nothing at all and does not even look the {@code get} up — although
     * the compiler never emits {@code MATCH_KEYS} for one, since {@code case {}} asks only the flag.
     */
    static PyObject matchedKeys(PyObject subject, PyTuple keys) {
        if (keys.size() == 0) {
            return PyTuple.EMPTY;
        }
        PyObject get = Slots.getAttr(subject, "get");
        // Two keys that are equal would hand the same value to two captures, so the reference
        // refuses them before anything is read; the check covers keys a pattern computes at run
        // time, which the compiler could not compare.
        java.util.HashSet<PyObject> seen = new java.util.HashSet<>();
        PyObject[] values = new PyObject[keys.size()];
        for (int i = 0; i < values.length; i++) {
            PyObject key = keys.at(i);
            if (!seen.add(key)) {
                throw Slots.valueError("mapping pattern checks duplicate key (%s)", key);
            }
            PyObject value = Slots.call(get, new PyObject[] {key, ABSENT}, null);
            if (value == ABSENT) {
                return PyNone.INSTANCE;
            }
            values[i] = value;
        }
        return PyTuple.of(values);
    }

    /**
     * {@code MATCH_CLASS}: the attributes the pattern names, or {@code None} when the pattern fails.
     *
     * <p>Three questions, in CPython's order. The name written before the parentheses has to be a class
     * before the subject is asked anything at all, so an ordinary object used as a matcher is an error
     * rather than a failed match — even for a {@code case matcher()} that names nothing inside, because
     * the check comes before the count. The subject then has to be an instance of it, which is the test
     * {@code isinstance} makes, metaclass {@code __instancecheck__} and all, and a subject that is not
     * simply fails. Only then are values read: the positionals named through {@code __match_args__}, the
     * keywords by the name the pattern spells, both in that order and both through the same attribute
     * lookup. A name the subject does not have ends the match the way a wrong value does; a name whose
     * read raises is an error, and it leaves.
     */
    static PyObject matchedAttributes(
            PyObject subject, PyObject matcher, PyTuple names, int nargs) {
        if (!(matcher instanceof PyType kind)) {
            throw Slots.typeError("called match pattern must be a class");
        }
        if (!Classes.instanceOf(subject, kind)) {
            return PyNone.INSTANCE;
        }
        java.util.List<PyObject> attrs = new java.util.ArrayList<>();
        java.util.Set<PyStr> seen = new java.util.HashSet<>();
        if (nargs > 0) {
            // The flag answers only where the class wrote no __match_args__ of its own: redefining the
            // name on a built-in subclass takes the built-in's answer away, as if it were a value.
            PyObject declared = Slots.findAttr(kind, "__match_args__");
            boolean handsItselfBack = false;
            PyTuple order = PyTuple.EMPTY;
            if (declared == null) {
                handsItselfBack = kind.hasFeature(PyType.MATCH_SELF);
            } else if (declared instanceof PyTuple declaredOrder) {
                order = declaredOrder;
            } else {
                throw Slots.typeError(
                        "%s.__match_args__ must be a tuple (got %s)",
                        kind.name(), declared.getType().name());
            }
            int allowed = handsItselfBack ? 1 : order.size();
            if (allowed < nargs) {
                throw Slots.typeError(
                        "%s() accepts %d positional sub-pattern%s (%d given)",
                        kind.name(), allowed, allowed == 1 ? "" : "s", nargs);
            }
            if (handsItselfBack) {
                attrs.add(subject);
            } else {
                for (int i = 0; i < nargs; i++) {
                    PyObject named = order.at(i);
                    if (!(named instanceof PyStr text)) {
                        throw Slots.typeError(
                                "__match_args__ elements must be strings (got %s)",
                                named.getType().name());
                    }
                    PyObject attr = matchedAttr(subject, kind, text, seen);
                    if (attr == null) {
                        return PyNone.INSTANCE;
                    }
                    attrs.add(attr);
                }
            }
        }
        for (int i = 0; i < names.size(); i++) {
            PyObject attr = matchedAttr(subject, kind, (PyStr) names.at(i), seen);
            if (attr == null) {
                return PyNone.INSTANCE;
            }
            attrs.add(attr);
        }
        return PyTuple.of(attrs.toArray(new PyObject[0]));
    }

    /**
     * {@code match_class_attr}: one name read off the subject, with the bookkeeping that refuses a name
     * the pattern already took.
     *
     * <p>The refusal is CPython's and it is about the attribute rather than the name Python bound: a
     * positional whose {@code __match_args__} entry is {@code first} and a keyword spelling {@code first}
     * are two sub-patterns asking for one value. The name is marked before the read, so it counts even
     * when the subject turns out not to have it and the pattern fails.
     *
     * <p>The read is {@code PyObject_GetOptionalAttr}, so a keyword pattern reaches the names
     * {@code object} answers for every value too: {@code case Point(__class__=kind)} binds the class the
     * value reports rather than failing for a name the subject does not have.
     */
    private static PyObject matchedAttr(
            PyObject subject, PyType kind, PyStr name, java.util.Set<PyStr> seen) {
        if (!seen.add(name)) {
            throw Slots.typeError(
                    "%s() got multiple sub-patterns for attribute %s",
                    kind.name(), Slots.repr(name));
        }
        return Slots.findAttr(subject, name.getValue());
    }

    // --- calls --------------------------------------------------------------------------

    /**
     * One call instruction, as the hooks see it: the event before, the one after, or the failure.
     *
     * <p>{@code sys.setprofile} and {@code sys.monitoring} both report calls, so the three call
     * instructions route through here rather than through {@code Slots.call} directly. The failure is
     * reported before it is rethrown so a profiler sees the call it opened closed by the exception,
     * which is what keeps its context stack balanced.
     */
    private static PyObject call(
            Frame frame, PyObject callable, PyObject[] args, PyTuple keywords) {
        PyObject firstArg = args.length == 0 ? Monitoring.MISSING : args[0];
        boolean profiled = Tracing.callEnter(frame, callable, firstArg, true);
        PyObject result;
        try {
            result = Slots.call(callable, args, keywords);
        } catch (PyRaise raised) {
            Tracing.callRaise(frame, callable, firstArg, raised.value(), profiled);
            throw raised;
        }
        Tracing.callReturn(frame, callable, firstArg, result, profiled);
        return result;
    }

    private static PyObject[] prepend(PyObject first, PyObject[] rest) {
        PyObject[] all = new PyObject[rest.length + 1];
        all[0] = first;
        System.arraycopy(rest, 0, all, 1, rest.length);
        return all;
    }

    /**
     * {@code _PyObject_FunctionStr}: how a call-machinery refusal names the callable it refused.
     *
     * <p>A type is answered as {@code module.name()}; everything else asks the object itself for
     * {@code __qualname__}/{@code __module__} and falls back to {@code str(callable)}.
     */
    private static String functionStr(PyObject callable) {
        if (callable instanceof PyType type) {
            String module = type.moduleName();
            return (module == null || module.equals("builtins")
                    ? type.name()
                    : module + "." + type.name()) + "()";
        }
        PyObject qualname = Slots.findAttr(callable, "__qualname__");
        if (qualname == null) {
            return Slots.str(callable);
        }
        String plain = Slots.str(qualname);
        PyObject module = Slots.findAttr(callable, "__module__");
        if (module != null && module != PyNone.INSTANCE) {
            String name = Slots.str(module);
            if (!name.equals("builtins")) {
                return name + "." + plain + "()";
            }
        }
        return plain + "()";
    }

    /** {@code CALL_FUNCTION_EX}: {@code f(*args, **kwargs)} with both halves already built. */
    private static PyObject callWithUnpacking(PyObject callable, PyObject positional, PyObject keywords) {
        java.util.List<PyObject> args = new java.util.ArrayList<>();
        if (positional == null) {
            throw Slots.typeError("argument after * must be an iterable, not NoneType");
        }
        // One `__iter__` call, for the same reason the unpacking opcodes make one: a caller that asks
        // "is it iterable" and then "give me the iterator" runs the method twice.
        PyIterator iterator = Slots.iteratorOrNull(positional);
        if (iterator == null) {
            throw Slots.typeError(
                    "%s argument after * must be an iterable, not %s",
                    functionStr(callable), positional.getType().filedName());
        }
        PyObject item;
        while ((item = iterator.nextOrNull()) != null) {
            args.add(item);
        }
        if (keywords == null) {
            return Slots.call(callable, args.toArray(new PyObject[0]), null);
        }
        if (!(keywords instanceof PyDict map)) {
            throw Slots.typeError(
                    "%s argument after ** must be a mapping, not %s",
                    functionStr(callable), keywords.getType().filedName());
        }
        if (hasNonStringKey(map)) {
            if (acceptsKeywordMapping(callable)) {
                return callWithMapping(callable, args, map);
            }
            // `_PyStack_UnpackDict` checks the keys on the way into a Python function; a C-level
            // constructor is not that step and sees the mapping itself.
            throw Slots.typeError("keywords must be strings");
        }
        PyObject[] names = new PyObject[map.size()];
        int at = 0;
        for (java.util.Map.Entry<PyObject, PyObject> entry : map.getItems().entrySet()) {
            names[at++] = entry.getKey();
            args.add(entry.getValue());
        }
        // An empty mapping hands over no keyword names, and an empty name list is read as none at all by
        // every argument table — which is what lets `f(**{})` reach a method that has no keyword table and
        // be refused by count rather than for giving a keyword.
        return Slots.call(callable, args.toArray(new PyObject[0]), PyTuple.of(names));
    }

    private static boolean hasNonStringKey(PyDict map) {
        for (PyObject key : map.getItems().keySet()) {
            if (!(key instanceof PyStr)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether the callee takes the keyword mapping itself instead of keyword names.
     *
     * <p>{@code _ast} builds its node types in Python, but the reference builds them in C, where
     * {@code tp_init} receives the mapping and a key that is not a string reaches it. The node type
     * carries the marker, so the call can be routed to the Python code that applies the same rules.
     */
    private static boolean acceptsKeywordMapping(PyObject callable) {
        if (callable instanceof PyType type) {
            return Slots.findAttr(type, "_accepts_keyword_mapping") != null;
        }
        PyObject self = Slots.findAttr(callable, "__self__");
        if (self == null) {
            return false;
        }
        PyObject name = Slots.findAttr(callable, "__name__");
        return name != null
                && "__replace__".equals(Slots.str(name))
                && Slots.findAttr(self.getType(), "_accepts_keyword_mapping") != null;
    }

    /** Hand the mapping to the node type's own rule, since no keyword-name table can spell its keys. */
    private static PyObject callWithMapping(
            PyObject callable, java.util.List<PyObject> positional, PyDict mapping) {
        if (callable instanceof PyType type) {
            PyObject init = Slots.findAttr(type, "_init_from_mapping");
            if (init != null) {
                PyObject[] given = positional.toArray(new PyObject[0]);
                PyObject instance = Slots.call(type, given, null);
                return Slots.call(init, new PyObject[] {instance, PyTuple.of(given), mapping}, null);
            }
        }
        PyObject self = Slots.findAttr(callable, "__self__");
        PyObject replace =
                self == null ? null : Slots.findAttr(self.getType(), "_replace_from_mapping");
        if (replace != null) {
            return Slots.call(replace, new PyObject[] {self, mapping}, null);
        }
        throw Slots.typeError("keywords must be strings");
    }

    private static PyObject makeFunction(Frame frame, PyObject value) {
        if (!(value instanceof PyCode code)) {
            throw Slots.typeError(
                    "argument to MAKE_FUNCTION must be a code object, not %s",
                    value.getType().name());
        }
        // The function keeps the frame's globals object itself, which may be a dict subclass whose
        // `__missing__` answers names: `exec("def f(): return x", customdict)` reads through it.
        return new PyFunction(code, frame.globals());
    }

    // --- misc ---------------------------------------------------------------------------

    private static PyObject convertValue(PyObject value, int conversion) {
        return switch (conversion) {
            case 1 -> PyStr.of(Slots.str(value));
            case 2 -> PyStr.of(Slots.repr(value));
            case 3 -> PyStr.of(ascii(value));
            default -> throw Slots.notImplemented("conversion " + conversion);
        };
    }

    /** {@code !a}: repr, with anything above {@code 0x7f} left as an escape. */
    private static String ascii(PyObject value) {
        StringBuilder out = new StringBuilder();
        for (char c : Slots.repr(value).toCharArray()) {
            out.append(c < 0x80 ? c : String.format("\\u%04x", (int) c));
        }
        return out.toString();
    }

    private static String textOrEmpty(PyObject value) {
        return value == null ? "" : Slots.str(value);
    }

    private static PyObject intrinsic(Frame frame, int id) {
        switch (id) {
            case 1: {
                // `single` mode's echo: only an expression statement gets here, and the value it left is
                // handed to sys.displayhook, which prints the repr and does nothing for None. Going
                // through the hook rather than straight to print keeps a replaced displayhook working.
                PyObject value = frame.pop();
                if (value != PyNone.INSTANCE) {
                    PyObject hook = PyRuntime.sysModule().get("displayhook");
                    if (hook == null) {
                        throw Slots.runtimeError("lost sys.displayhook");
                    }
                    Slots.call(hook, new PyObject[] {value}, null);
                }
                return PyNone.INSTANCE;
            }
            case 4:
                // `async_gen_wrap`: a yield in an `async def` body is wrapped before it leaves the
                // frame, so the awaitable that receives it can tell a yielded value from a return.
                return new PyAsyncGenWrapped(frame.pop());
            case 5:
                return Slots.unary(UnaryOp.POSITIVE, frame.pop());
            case 6: {
                PyObject value = frame.pop();
                if (value instanceof PyList list) {
                    PyObject[] items = list.getItems().toArray(new PyObject[0]);
                    return PyTuple.of(items);
                }
                return PyTuple.of(drain(Slots.iterator(value)).toArray(new PyObject[0]));
            }
            case 2:
                // `from m import *`: the module's public names go into the namespace we are in.
                importAll(frame, frame.pop());
                return PyNone.INSTANCE;
            case 3: {
                // `stopiteration_error`: what the implicit handler at the tail of a generator body hands
                // back. It returns rather than raises, because the instruction after it is the `RERAISE`
                // that puts the error in flight — which is what gives the report the generator's own frame
                // exactly once, and the offset the body failed at.
                PyObject value = frame.pop();
                if (!(value instanceof PyBaseException error)) {
                    return value;
                }
                int flags = frame.code().flags();
                String message = null;
                if (error.matches(ExceptionTypes.STOP_ITERATION)) {
                    // The same wrap for all three bodies, and the name in it comes from the code object
                    // rather than from the object that owns the frame: an async generator is not spelled
                    // "generator" even though the engine behind it is one.
                    message = "generator raised StopIteration";
                    if ((flags & PyCode.CO_ASYNC_GENERATOR) != 0) {
                        message = "async generator raised StopIteration";
                    } else if ((flags & PyCode.CO_COROUTINE) != 0) {
                        message = "coroutine raised StopIteration";
                    }
                } else if ((flags & PyCode.CO_ASYNC_GENERATOR) != 0
                        && error.matches(ExceptionTypes.STOP_ASYNC_ITERATION)) {
                    message = "async generator raised StopAsyncIteration";
                }
                if (message == null) {
                    // Any other exception travels out of the body as it came, unchanged and unchained.
                    return value;
                }
                PyObject rebuilt =
                        Slots.call(
                                ExceptionTypes.RUNTIME_ERROR,
                                new PyObject[] {PyStr.of(message)},
                                null);
                PyBaseException error2 = (PyBaseException) rebuilt;
                // The same exception in both chain fields: the `raise from` that a person writes is not
                // what happens here, and a report reads whichever is there.
                error2.setCause(error);
                error2.setContext(error);
                return error2;
            }
            case 7:
                // PEP 695's `T` in `class C[T]` or `def f[T]`: a TypeVar named from the constant.
                return TypingModule.typeVarParameter(PyStr.of(Slots.str(frame.pop())));
            case 8:
                return TypingModule.paramSpecParameter(PyStr.of(Slots.str(frame.pop())));
            case 9:
                return TypingModule.typeVarTupleParameter(PyStr.of(Slots.str(frame.pop())));
            case 10:
                // `class C[T](Base)`: the whole parameter tuple becomes `Generic[params]`, and the
                // `__init_subclass__` that alias drives puts the parameters on the class being built.
                return TypingModule.genericBase(frame.pop());
            case 11: {
                // `type X[T] = value`: the compiler builds (name, params-or-None, value thunk) and the
                // value is only run when `__value__` is read, which is why a forward reference is
                // allowed here. A non-generic alias spells its empty parameter list as None.
                PyTuple args = (PyTuple) frame.pop();
                PyObject params = args.at(1);
                return TypingModule.typeAlias(
                        PyStr.of(Slots.str(args.at(0))),
                        args.at(2),
                        params instanceof PyTuple tuple ? tuple.elements() : new PyObject[0]);
            }
            default:
                throw Slots.notImplemented("intrinsic " + id);
        }
    }

    /**
     * {@code CALL_INTRINSIC_2}, which this stage compiles a frame for in exactly one place: the tail of
     * an {@code except*} chain, where the exceptions its clauses left behind become the one thing that
     * leaves the statement.
     *
     * <p>The list is on top and the exception the {@code try} was raised for under it, in the order the
     * compiler lays them out — and the answer goes in their place, to be raised by the {@code RERAISE}
     * that follows. {@code None} is the answer for a chain that raised nothing, and the driver's
     * {@code POP_TOP} discards it, which is how an {@code except*} that handled everything just ends.
     */
    private static PyObject intrinsic2(Frame frame, int id) {
        PyObject left = frame.pop();
        PyObject original = frame.pop();
        switch (id) {
            case 1 -> {
                if (!(left instanceof PyList clauses)) {
                    // Unreachable from compiled code, which only ever builds the list with BUILD_LIST; the
                    // refusal is CPython's own for the one entry point that checks rather than asserts.
                    throw Slots.typeError("excs must be a list of exception instances");
                }
                return PyBaseExceptionGroup.prepareReraise(original, clauses);
            }
            case 2 -> {
                // `class C[T: bound]`: the bound arrives as a thunk and is run at `__bound__`'s first read.
                return TypingModule.typeVarWithBound(PyStr.of(Slots.str(original)), left);
            }
            case 3 -> {
                // `class C[T: (int, str)]`: the thunk answers the whole constraint tuple when read.
                return TypingModule.typeVarWithConstraints(PyStr.of(Slots.str(original)), left);
            }
            case 4 -> {
                // `def f[T](...)`: the function under the tuple keeps it as `__type_params__`.
                return TypingModule.setFunctionTypeParams(original, left);
            }
            case 5 -> {
                // `class C[T = int]`: the default is a thunk too, and only its read evaluates it.
                return TypingModule.withDefault(original, left);
            }
            default -> throw Slots.notImplemented("intrinsic 2 " + id);
        }
    }

    private static java.util.List<PyObject> drain(PyIterator iterator) {
        java.util.List<PyObject> items = new java.util.ArrayList<>();
        PyObject item;
        while ((item = iterator.nextOrNull()) != null) {
            items.add(item);
        }
        return items;
    }

    /**
     * {@code from m import *}.
     *
     * <p>{@code __all__} is the module's own answer to what the star stands for, and this runtime does not
     * get to guess it — a Java package can only say which of its classes a name like {@code ArrayList}
     * came from by listing them, and a Python module with a private helper has to be able to keep it out.
     * Without a list, the fallback is Python's: every name in the module's dictionary that does not begin
     * with an underscore.
     */
    private static void importAll(Frame frame, PyObject module) {
        PyObject published = module == null ? null : module.getAttr("__all__");
        if (published != null && published != Slots.DECLINED) {
            for (PyObject entry : drain(Slots.iterator(published))) {
                if (!(entry instanceof PyStr name)) {
                    throw Slots.typeError(
                            "Item in %s.__all__ must be str, not %s",
                            textOrEmpty(module.getAttr("__name__")), entry.getType().name());
                }
                // A name on the list that the module does not have is an AttributeError, which is what
                // makes the list a promise rather than a hint.
                storeName(frame, name.getValue(), Slots.getAttr(module, name.getValue()));
            }
            return;
        }
        if (module instanceof PyModule python) {
            for (java.util.Map.Entry<PyObject, PyObject> entry : python.dictionary().getItems().entrySet()) {
                if (!((PyStr) entry.getKey()).getValue().startsWith("_")) {
                    storeName(frame, ((PyStr) entry.getKey()).getValue(), entry.getValue());
                }
            }
            return;
        }
        throw Slots.typeError(
                "cannot import from %s", module == null ? "None" : module.getType().name());
    }

    private static PyObject importModule(Frame frame, int nameIndex) {
        PyObject fromlist = frame.pop();
        PyObject level = frame.pop();
        // `IMPORT_NAME` is a call of the frame's own `__import__`, not of the import machinery: a
        // `__builtins__` that leaves the name out refuses the statement with ImportError, and one that
        // replaces it sees the five arguments the reference passes.
        PyObject importer = readMapping(frame.builtins(), PyStr.interned("__import__"));
        if (importer == null) {
            throw PyRaise.raise(ExceptionTypes.IMPORT_ERROR, "__import__ not found");
        }
        return Slots.call(
                importer,
                new PyObject[] {
                    PyStr.of(frame.name(nameIndex)),
                    frame.globals(),
                    frame.nameHolder(),
                    fromlist,
                    level
                },
                null);
    }

    private static PyObject importFrom(Frame frame, String attribute) {
        PyObject module = frame.peek(0);
        PyObject found = Slots.findAttr(module, attribute);
        if (found != null) {
            return found;
        }
        // A package answers a name it has no attribute for with a submodule of that name, which is what
        // makes `from pkg import sub` work when `pkg/__init__.py` never mentions `sub`. A module that is
        // not a package has no such fallback.
        if (Slots.findAttr(module, "__path__") != null) {
            PyObject submodule = importSubmodule(module, attribute);
            if (submodule != null) {
                return submodule;
            }
        }
        // CPython converts the miss into an ImportError that names both the attribute and the module it
        // was wanted from.
        throw Import.cannotImport(module, attribute);
    }

    /**
     * The submodule an absent from-import name may still stand for, or null when there is no such module.
     *
     * <p>Only a complaint about the module that was asked for is swallowed; a failure while that module
     * runs is the import's own and travels on unchanged.
     */
    private static PyObject importSubmodule(PyObject module, String attribute) {
        String moduleName = Import.moduleName(module);
        if (moduleName.isEmpty()) {
            return null;
        }
        String dotted = moduleName + "." + attribute;
        try {
            return PyRuntime.importModule(dotted);
        } catch (PyRaise missing) {
            if (!missing.value().exceptionType().matches(ExceptionTypes.MODULE_NOT_FOUND_ERROR)) {
                throw missing;
            }
            PyObject name = Slots.findAttr(missing.value(), "name");
            if (name instanceof PyStr text && text.getValue().equals(dotted)) {
                return null;
            }
            throw missing;
        }
    }

    /**
     * {@code RAISE_VARARGS}: turn what is on the stack into an exception, and say whether this frame is
     * logged on its way to the handler table.
     *
     * <p>CPython keeps two pieces of exception state, and only the second is Python-visible: the
     * exception in flight ({@code tstate->current_exception}) and the exception a handler is running
     * for ({@code exc_info->exc_value}). A raise leaves the second alone — {@code PUSH_EXC_INFO} in the
     * handler that catches this one is what changes it — and a bare {@code raise} re-raises exactly that
     * second one, which is why a bare raise works in a function called from a handler. The implicit
     * {@code __context__} is not taken here: {@code do_raise} ends by calling {@code _PyErr_SetObject}
     * the way every other error does, so {@link PyRaise#of} links it for both.
     */
    private static Raised raise(Frame frame, int count) {
        if (count == 0) {
            if (!(PyRuntime.handledException() instanceof PyBaseException active)) {
                // Nothing to repeat is an error of its own, and CPython takes it the way an error is
                // taken: through the label that puts this frame in the traceback.
                return new Raised(
                        Slots.runtimeError("No active exception to reraise"), true);
            }
            // _PyErr_SetRaisedException rather than _PyErr_SetObject: the value keeps the context it was
            // made with instead of being chained onto itself.
            return new Raised(PyRaise.reraise(active), false);
        }
        PyObject cause = count == 2 ? frame.pop() : null;
        PyBaseException raised = asException(frame.pop());
        if (cause != null) {
            // `from None` names no cause but still says the context is not to be reported.
            raised.setCause(
                    cause instanceof PyNone ? null : asException(
                            cause, "exception causes must derive from BaseException"));
        }
        return new Raised(PyRaise.of(raised), true);
    }

    /**
     * What {@code RAISE_VARARGS} settles: the exception to unwind with, and whether this frame is entered
     * in its traceback on the way.
     *
     * <p>The second half is CPython's {@code do_raise} return value, and it answers {@code false} for one
     * case only — a bare raise that found the exception it should repeat. That case is a re-raise, and the
     * traceback it carries already says where the exception failed, so the instruction jumps straight to
     * the handler table past the logging. Every other raise, including the one with nothing to repeat,
     * fails the way any other instruction fails and is logged.
     */
    private record Raised(PyRaise error, boolean logged) {}

    /**
     * Whether {@code clause} catches {@code error}, which is CPython's two steps in its own order:
     * validate the clause, then ask the exception.
     *
     * <p>The validation is one level deep on purpose. {@code except ((TypeError, KeyError), ValueError):}
     * is refused rather than flattened, because a tuple inside the clause is not an exception class, and
     * {@code CHECK_EXC_MATCH} answers with a {@code TypeError} about the clause before the exception is
     * ever compared to it.
     */
    private static boolean catches(PyBaseException error, PyObject clause) {
        if (clause instanceof PyTuple items) {
            for (int i = 0; i < items.size(); i++) {
                requireExceptionClass(items.at(i));
            }
            for (int i = 0; i < items.size(); i++) {
                if (error.matches((PyType) items.at(i))) {
                    return true;
                }
            }
            return false;
        }
        requireExceptionClass(clause);
        return error.matches((PyType) clause);
    }

    /** {@code PyExceptionClass_Check}, whose refusal is the sentence Python users recognise. */
    private static void requireExceptionClass(PyObject clause) {
        if (!(clause instanceof PyType type) || !type.matches(ExceptionTypes.BASE_EXCEPTION)) {
            throw Slots.typeError(
                    "catching classes that do not inherit from BaseException is not allowed");
        }
    }

    /** The offset a {@code RERAISE} restores, read off the value its handler left under the exception. */
    private static int lastiUnit(Frame frame, int kept) {
        PyObject value = frame.peek(kept - 1);
        if (!(value instanceof PyInt offset) || !offset.fitsLong()) {
            throw Slots.runtimeError(
                    "a handler left something that is not an offset for a re-raise to restore");
        }
        return (int) offset.getValue().longValue();
    }

    /**
     * CPython's {@code _Py_SpecialMethods} refusal for a {@code LOAD_SPECIAL} that found nothing,
     * including the second half of the sentence it only says when the type answers for the other
     * protocol: a class with both {@code __aenter__} and {@code __aexit__} and neither synchronous one
     * is told it looks like a context manager that forgot to be used by {@code async with}.
     *
     * <p>Named for the half the type is missing first, which is {@code __exit__} for a value with
     * neither: the compiler loads the exit before the enter, so that is the lookup that fails.
     */
    private static String noSpecialMethod(PyType owner, int index) {
        String name = SPECIAL_METHODS[index];
        boolean asynchronous = index >= 2;
        String protocol = asynchronous ? "asynchronous context manager" : "context manager";
        String complaint =
                "'" + owner.dottedName() + "' object does not support the " + protocol + " protocol"
                        + " (missed " + name + " method)";
        if (!answersForOtherProtocol(owner, asynchronous)) {
            return complaint;
        }
        return asynchronous
                ? complaint + " but it supports the context manager protocol."
                        + " Did you mean to use 'with'?"
                : complaint + " but it supports the asynchronous context manager protocol."
                        + " Did you mean to use 'async with'?";
    }

    /**
     * {@code _PyEval_SpecialMethodCanSuggest}: whether both halves of the protocol this value was not
     * asked for are answered by a descriptor, which a plain value filed under the name is not.
     */
    private static boolean answersForOtherProtocol(PyType owner, boolean wasAsynchronous) {
        String first = wasAsynchronous ? "__enter__" : "__aenter__";
        String second = wasAsynchronous ? "__exit__" : "__aexit__";
        return describedBy(owner, first) && describedBy(owner, second);
    }

    /** {@code type_has_special_method}: the name is on the type, and reading it runs through itself. */
    private static boolean describedBy(PyType owner, String name) {
        PyObject member = Specials.member(owner, name);
        return member != null && Descriptors.binds(member);
    }

    private static PyBaseException asException(PyObject value) {
        return asException(value, "exceptions must derive from BaseException");
    }

    /**
     * What {@code raise} accepts: an instance, or a class to instantiate with no arguments.
     *
     * <p>The refusal differs between the two places CPython checks it, so the message is this
     * function's to name — a bad raise says "exceptions", a bad {@code from} says "exception causes".
     */
    private static PyBaseException asException(PyObject value, String refusal) {
        if (value instanceof PyBaseException exception) {
            return exception;
        }
        if (value instanceof PyType type && type.matches(ExceptionTypes.BASE_EXCEPTION)) {
            // `raise ValueError` names the class: CPython instantiates it with no arguments.
            PyObject instance = Slots.call(type, new PyObject[0], null);
            if (instance instanceof PyBaseException exception) {
                return exception;
            }
            // `_PyErr_CreateException` names the class and what its __new__ answered; the
            // "exception causes must derive" wording is for a value that was never a class.
            throw Slots.typeError(
                    "calling %s should have returned an instance of BaseException, not %s",
                    type.repr(), instance.getType().repr());
        }
        throw Slots.typeError(refusal);
    }
}
