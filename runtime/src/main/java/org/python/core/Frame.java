package org.python.core;

/**
 * One activation of one code object: its variable slots, its value stack and its instruction pointer.
 *
 * The variable slots are CPython's {@code localsplus} array, indexed by the numbers {@code LOAD_FAST},
 * {@code STORE_DEREF} and friends carry. Cells live <em>in</em> that array rather than in a side
 * table, which is why {@code LOAD_FAST} on a captured variable hands over the cell itself and why
 * {@code MAKE_CELL} rewrites a slot in place.
 *
 * The value stack holds Java {@code null} where CPython holds a NULL stack reference — the one the
 * call opcodes leave under a callable, and the one {@code CALL_FUNCTION_EX} uses to say "no keyword
 * arguments". Nothing on the stack may be null by accident, so a slot that expects a value checks.
 */
public final class Frame {

    private final PyCode code;
    /**
     * {@code f_globals}: the namespace the caller handed to {@code exec}/{@code eval}, or a module's
     * dictionary. A dictionary subclass is kept as itself rather than copied, because the reference
     * asks it through its own {@code __getitem__}/{@code __setitem__} — that is what makes a read-only
     * globals mapping observable.
     */
    private final PyObject globals;
    /**
     * {@code __name__} as the frame found it on entry, for {@code sys._getframemodulename}.
     *
     * <p>CPython answers that call from the frame's function, whose {@code __module__} was captured when
     * the function was made; a module-level frame has no function and answers with the name the module
     * started under. Reading the live dictionary would otherwise report a rename — which is how
     * {@code test_metaclass} renames itself before {@code unittest.main()} runs.
     */
    private final PyObject moduleName;
    /**
     * {@code f_builtins}: the mapping a global miss is answered from, fixed when the frame is built.
     *
     * <p>A function call hands its own captured builtins over; a module or an {@code exec} frame reads
     * {@code globals["__builtins__"]} once, here, rather than on every miss. The reference fills this
     * field at push time, which is why a later swap of the globals entry is invisible to a frame that is
     * already running.
     */
    private final PyObject builtins;
    /**
     * {@code f_locals}: the mapping a module or class body writes its names into, null in optimized
     * code. {@code exec}/{@code eval} may be given any mapping here, which is why this is not a
     * dictionary.
     */
    private final PyObject locals;

    /**
     * The mapping a class body writes into when the metaclass's {@code __prepare__} returned something
     * other than a plain dictionary.
     *
     * <p>An {@code EnumDict} is the case that needs it: every name the body binds has to pass through
     * its {@code __setitem__}, which is what turns an assignment into an enum member. {@link #locals}
     * still holds the storage the names land in — a dict subclass keeps its entries in a dictionary of
     * its own — so reads and {@code f_locals} keep working while writes go through the mapping. Null
     * for every other frame.
     */
    private final PyObject namespace;

    private final PyObject[] slots;

    private PyObject[] stack;
    private int sp;
    private int ip;

    /**
     * The instruction this frame is executing, which is CPython's {@code next_instr - 1}.
     *
     * <p>An exception is looked up by this: the row that covers the instruction that just failed names
     * the handler, and after a failed call the failing instruction is the call itself, not whatever the
     * callee was doing.
     */
    private int executing;

    /**
     * The instruction a report would name, which is CPython's {@code instr_ptr} and whose offset is
     * what {@code f_lasti} gives back.
     *
     * <p>The two are the same instruction until a handler re-raises: {@code RERAISE} moves this one
     * back to wherever the exception first failed, so a traceback and a re-entered handler speak of the
     * raise rather than of the instruction that repeated it. The lookup keeps using {@link #executing},
     * because a re-raise is answered by the rows around the re-raise.
     */
    private int raisedAt;

    /** The instruction executed immediately before the one in hand, or -1 before the first. */
    private int tracePrevious = -1;

    /** The function whose closure fills this frame's free variables; null for a module frame. */
    PyFunction function;

    /**
     * The generator this activation belongs to, or null while an ordinary call owns it.
     *
     * <p>Owning is more than keeping: {@code f_generator} answers the owner, and {@code frame.clear()}
     * asks it what state it is in rather than deciding from the loop, because a generator keeps a frame
     * after the run that parked it. Ownership also explains why this frame is never linked under the code
     * that resumed it — CPython's {@code _PyFrame_Copy} leaves {@code previous} NULL and {@code
     * YIELD_VALUE} unlinks the frame on the way out — so {@code f_back} of a generator's frame answers
     * {@code None} however it is reached.
     */
    PyGenerator generator;

    /**
     * The frame that called this one, which is what makes a Python stack exist.
     *
     * <p>CPython keeps the same link as {@code frame->previous} for the interpreter and {@code f_back}
     * for Python, and needs it for two things: a traceback is one entry per frame an error travelled
     * out of, so the entries have to be read back down the chain, and {@code tb_frame.f_back} is a name
     * Python asks. Null only for the outermost frame a run starts, which is where {@code f_back} reads
     * {@code None}.
     */
    private Frame back;

    /**
     * This activation as Python sees it, made the first time anything asks.
     *
     * <p>One per frame, not one per ask, because CPython materialises the {@code PyFrameObject} once and
     * every traceback entry for this activation holds that same object: {@code a.tb_frame is b.tb_frame}
     * is true for two entries of one call, and {@code fr.f_back is} the frame a caller's entry names is
     * true as well.
     */
    private PyFrame frameObject;
    /** The live {@code f_locals} window, made once, for a frame whose names live in slots. */
    private PyFrameLocals frameLocals;
    /** Whether this frame has run its last instruction, which is what {@code frame.clear()} asks. */
    private boolean finished;

    /** Whether {@code clear()} has already dropped this frame's names, which {@code f_locals} reports. */
    private boolean cleared;

    /** Whether this frame is between two runs, which is the state a generator leaves it in. */
    private boolean parked;

    /**
     * Whether this activation has been entered before, which is what tells a resume from a start.
     *
     * <p>{@code sys.monitoring} asks for {@code PY_START} on the first entry and {@code PY_RESUME} on
     * every later one, and a parked frame is unparked before the interpreter re-enters it, so the park
     * state cannot answer this question.
     */
    private boolean entered;

    /** Whether this frame has run before; set by the first {@code enter}. */
    boolean entered() {
        return entered;
    }

    void markEntered() {
        entered = true;
    }

    /**
     * Whether the park holding this frame was a {@code yield from}'s yield rather than a plain one: the one
     * bit CPython keeps apart in {@code gi_frame_state}, and the reason a value under the top of the stack
     * is an iterator rather than a leftover.
     */
    private boolean delegating;

    Frame(PyCode code, PyObject globals, PyObject[] slots) {
        this(code, globals, (code.flags() & PyCode.CO_OPTIMIZED) == 0 ? globals : null, slots);
    }

    /** A function call's frame: the same shape as above, with the function's captured builtins. */
    Frame(PyCode code, PyObject globals, PyObject[] slots, PyObject builtins) {
        this(code, globals, (code.flags() & PyCode.CO_OPTIMIZED) == 0 ? globals : null, null, slots,
                builtins);
    }

    /**
     * A frame whose names go into a dictionary the caller chose.
     *
     * <p>A class body is the case that needs it: its code object is unoptimized, so the rule above would
     * make its names land in the module, while CPython runs the body against the namespace the metaclass
     * prepared. The two dictionaries stay separate — {@code LOAD_NAME} reads the class dictionary first
     * and the module's only for a name the body has not defined.
     */
    Frame(PyCode code, PyObject globals, PyObject locals, PyObject[] slots) {
        this(code, globals, locals, null, slots);
    }

    /**
     * A class-body frame whose writes go through a mapping rather than straight into its dictionary.
     *
     * <p>{@code namespace} is the object {@code __prepare__} returned when that was not a plain dict,
     * and {@code locals} is the dictionary underneath it. CPython runs the body against the mapping
     * itself, which is how {@code EnumDict.__setitem__} sees every member; keeping the dictionary too
     * lets {@code LOAD_NAME} and {@code f_locals} read the same names back without a mapping call.
     */
    Frame(PyCode code, PyObject globals, PyObject locals, PyObject namespace, PyObject[] slots) {
        this(code, globals, locals, namespace, slots, builtinsFrom(globals));
    }

    /**
     * A frame whose builtins were already decided, which is every call of a function.
     *
     * <p>CPython copies {@code func_builtins} into {@code frame.f_builtins} when the call pushes the
     * frame; it does not read {@code globals["__builtins__"]} again. Capturing it in the function is what
     * keeps {@code next} resolvable when a caller swaps the module's {@code __builtins__} between two
     * calls of a function that was defined before the swap.
     */
    Frame(PyCode code, PyObject globals, PyObject locals, PyObject namespace, PyObject[] slots,
            PyObject builtins) {
        this.code = code;
        this.globals = globals;
        this.moduleName = moduleNameIn(globals);
        this.locals = locals;
        this.namespace = namespace;
        this.slots = slots;
        this.builtins = builtins;
        // co_stacksize bounds the frame's own needs; the extra room is for the values a call opcode
        // has not yet moved into the callee.
        this.stack = new PyObject[Math.max(8, code.stackSize() + 8)];
    }

    public PyCode code() {
        return code;
    }

    public PyObject globals() {
        return globals;
    }

    /**
     * {@code f_builtins}: the mapping a global miss is answered from.
     *
     * <p>CPython reads it out of the globals' {@code __builtins__} when the frame is pushed, and a module
     * gives its dictionary there while every other frame is handed the builtins dictionary itself. A
     * custom mapping is kept as it is rather than copied, because a {@code dict} subclass or a
     * {@code mappingproxy} is asked through its own {@code __getitem__} and may answer with an error of
     * its own; that is what makes a read-only or checked builtins table observable.
     */
    PyObject builtins() {
        return builtins;
    }

    /** What {@code _PyEval_BuiltinsFromGlobals} answers for a globals mapping, read once per frame. */
    private static PyObject builtinsFrom(PyObject globals) {
        PyObject value = Slots.mappingGet(globals, PyStr.interned("__builtins__"));
        if (value instanceof PyModule module) {
            return module.dictionary();
        }
        if (value != null) {
            return value;
        }
        Frame creator = Interpreter.currentFrame();
        return creator != null ? creator.builtins() : PyRuntime.builtins();
    }

    /** {@code __name__} from the raw dictionary, read once when the frame is built. */
    private static PyObject moduleNameIn(PyObject globals) {
        PyStr name = PyStr.interned("__name__");
        if (globals instanceof PyDict dict) {
            return dict.get(name);
        }
        if (globals instanceof PyDictInstance instance) {
            return instance.entries().get(name);
        }
        return null;
    }

    /**
     * {@code sys._getframemodulename} for this frame: the function's {@code __module__}, which was
     * captured when the function was made, or the name this module frame started under.
     */
    PyObject moduleName() {
        if (function != null) {
            return Slots.getAttr(function, "__module__");
        }
        return moduleName == null ? PyNone.INSTANCE : moduleName;
    }

    /** The mapping {@code LOAD_NAME} and {@code STORE_NAME} address, or null when there is none. */
    public PyObject locals() {
        return locals;
    }

    /**
     * The object {@code LOAD_LOCALS} hands over and {@code STORE_NAME} writes into: the mapping the
     * class body was given, or the dictionary behind it. Never null at module or class level.
     */
    PyObject nameHolder() {
        if (namespace != null) {
            return namespace;
        }
        return locals != null ? locals : globals;
    }

    /** The frame whose call this one is an activation of, or null for the outermost one. */
    Frame back() {
        return back;
    }

    /**
     * Link this frame under the one that called it, as CPython does when it pushes a frame.
     *
     * <p>Set by {@link Interpreter#run}, which is where the caller is known: the Java recursion that runs
     * a callee keeps the caller in a thread-local, and the link a traceback walks is that same one.
     */
    void setBack(Frame caller) {
        this.back = caller;
    }

    /**
     * {@code f_locals}, as the frame's own view of its names.
     *
     * <p>A module or class-body frame answers with the dictionary it writes its names into, which is the
     * live one — {@code fr.f_locals is fr.f_globals} is true at module level because CPython's frame
     * holds the same pointer twice. A function frame has no dictionary, and CPython builds a proxy over
     * its slots on request; this reads the slots into a new dict in the same order, following a cell to
     * what it holds and leaving a name out while its slot is empty. Once the proxy exists, its extra
     * names are part of the answer, because 3.14's {@code locals()} is {@code dict(frame.f_locals)}.
     */
    PyObject localValues() {
        if (cleared) {
            return PyDict.empty();
        }
        if (locals != null) {
            // A class body's `locals()` is the object `__prepare__` returned, not the dictionary behind
            // it: CPython hands `_EnumDict` itself to the body, and a program may call the mapping's own
            // `update` (enum's collects members that way) or ask its type. The dictionary is the same
            // storage either way.
            return namespace != null ? namespace : locals;
        }
        if (frameLocals != null) {
            // `locals()` is `dict(frame.f_locals)` in 3.14 once the proxy exists, so a name written
            // through the proxy without a slot (`f_locals['y'] = 2`) is a local `locals()` lists.
            return frameLocals.snapshot();
        }
        PyDict names = PyDict.empty();
        PyTuple localsPlus = code.localNames();
        for (int i = 0; i < localsPlus.size() && i < slots.length; i++) {
            PyObject value = slots[i] instanceof PyCell cell ? cell.value() : slots[i];
            PyStr name = (PyStr) localsPlus.at(i);
            // `.native_*` names are the compiler's hidden fast locals, which CPython keeps out of
            // `co_varnames` and therefore out of `locals()`.
            if (value != null && !name.getValue().startsWith(".native_")) {
                names.put(name, value);
            }
        }
        return names;
    }

    /**
     * {@code frame.f_locals} as the reference answers it: the live proxy when this frame's names live in
     * slots, and the frame's own dictionary when it is a module or class body.
     *
     * <p>The proxy is made once and kept, like the frame object it belongs to, and it holds the frame
     * rather than a copy of its names — that is what lets a suspended generator be steered through it.
     */
    PyObject localsView() {
        if (cleared || locals != null) {
            return localValues();
        }
        if (frameLocals == null) {
            frameLocals = new PyFrameLocals(this);
        }
        return frameLocals;
    }

    /**
     * The index {@code name} occupies among the names this frame can address, or -1.
     *
     * <p>This is the locals-plus order — arguments, then the compiler's other locals, then cells and
     * free variables — which is also the order {@code co_varnames + co_cellvars + co_freevars} gives.
     * A generator expression's implicit iterator is {@code .0} there, which is the name the reference
     * lets {@code f_locals} rewrite.
     */
    int localSlotIndex(String name) {
        PyTuple localsPlus = code.localNames();
        for (int i = 0; i < localsPlus.size() && i < slots.length; i++) {
            if (((PyStr) localsPlus.at(i)).getValue().equals(name)) {
                return i;
            }
        }
        return -1;
    }

    /** The name in slot {@code index}, for iterating {@code f_locals} in locals-plus order. */
    PyStr localSlotName(int index) {
        return (PyStr) code.localNames().at(index);
    }

    /** What the slot holds, reading a cell through its box; null while the name is unbound. */
    PyObject localSlotValue(int index) {
        return slots[index] instanceof PyCell cell ? cell.value() : slots[index];
    }

    /**
     * Write a name through {@code f_locals}: a cell takes the new value into its box, because that is
     * where the closure reads it, and a plain slot simply becomes it.
     */
    void writeLocalSlot(int index, PyObject value) {
        if (slots[index] instanceof PyCell cell) {
            cell.set(value);
        } else {
            slots[index] = value;
        }
    }

    /** How many slots there are to address, which stops short of a cleared frame's nulled array. */
    int localSlotCount() {
        return Math.min(code.localNames().size(), slots.length);
    }

    /** Whether {@code clear()} or a finished activation has dropped this frame's names. */
    boolean localsCleared() {
        return cleared;
    }

    // --- frame object ----------------------------------------------------------------------

    /**
     * This activation as a Python value, made once and kept.
     *
     * <p>Every traceback entry for this frame hands out the same object, and so does {@code f_back} from
     * the entry above it, which is the identity CPython's one {@code frame_obj} per activation gives.
     */
    PyFrame frameObject() {
        if (frameObject == null) {
            frameObject = new PyFrame(this);
        }
        return frameObject;
    }

    /** Called once this frame's loop is over, so that {@code frame.clear()} can tell it from a live one. */
    void finish() {
        finished = true;
    }

    /** Whether Python is still running this activation. */
    boolean isFinished() {
        return finished;
    }

    /**
     * Drop every name this frame holds, which is all {@code frame.clear()} does to a finished frame.
     *
     * <p>The slots go to null — including the cells, so a closure made here loses its reference the way
     * CPython's {@code frame_tp_clear} does — and the dictionary a module or class-body frame shared
     * stops being the frame's own answer. It is not emptied: CPython clears the frame's <em>pointer</em>
     * to it, so {@code f_locals} reads back an empty dict while {@code f_globals} still holds every name
     * the module has.
     */
    void clearLocals() {
        java.util.Arrays.fill(slots, null);
        cleared = true;
    }

    // --- instruction pointer -------------------------------------------------------------

    int ip() {
        return ip;
    }

    void setIp(int ip) {
        this.ip = ip;
    }

    /** Leave this frame at {@code index} on a plain yield. */
    void park(int index) {
        park(index, false);
    }

    /**
     * Leave this frame at {@code index}, with nothing of the run that parked it left behind.
     *
     * <p>The three pointers land on the same instruction on purpose, because CPython's {@code instr_ptr}
     * does: both {@code RETURN_GENERATOR} and {@code YIELD_VALUE} step past themselves before they hand the
     * frame over, so what a parked frame waits on is the {@code POP_TOP} after the one that made it, or the
     * {@code RESUME} after the yield that stopped it. That instruction is what the next entry runs, what
     * {@code f_lasti} gives back and what a traceback entry names — and the line a report prints for it is
     * the yield's, because the compiler leaves the resume on the line the yield was written on.
     *
     * <p>Unlinking from the caller is the other half. A yield is an exit from the interpreter's stack, so
     * nothing above this frame is there any more; the generator that owns it is what keeps it alive.
     *
     * @param delegates whether the yield that parked this frame was a {@code yield from}'s, which is the
     *     only thing that says an iterator is standing under the value it left
     */
    void park(int index, boolean delegates) {
        parked = true;
        delegating = delegates;
        setIp(index);
        setExecuting(index);
        back = null;
    }

    /**
     * Move the lookup site back onto the instruction that parked this frame, as an entry with an exception
     * already in flight does.
     *
     * <p>{@code _PyEval_EvalFrame} with the throw flag set skips the resume and goes straight to the
     * handler table, and the table is searched at {@code next_instr - 1}: the yield, not the resume the
     * frame waits at. That is what runs a {@code finally} written around a yield when the exception comes
     * in from outside, and what leaves a throw into a generator that never started with nowhere to be
     * caught. The reported site stays on the resume, because a traceback entry keeps the offset the frame
     * carries rather than the one the table was read at.
     *
     * <p>Both park sites are instructions that carry no cache entries of their own, so the unit before one
     * is always the start of the instruction before it.
     */
    void lookUpFromPreviousUnit() {
        executing = instructions().indexOfUnitAt(instructions().unitOffsetAt(executing) - 1);
    }

    /** Whether this frame is waiting to be entered again, rather than running or finished. */
    boolean isParked() {
        return parked;
    }

    /** Take this frame back off the park, which is the first thing an entry does. */
    void unpark() {
        parked = false;
        delegating = false;
    }

    /** Whether this frame is parked in a delegation, with its iterator under the value it left. */
    boolean isDelegating() {
        return parked && delegating;
    }

    /** The instruction an exception is looked up by: {@link #executing}, not the reported site. */
    int executing() {
        return executing;
    }

    /** Step onto instruction {@code index}; the reported site starts out the same instruction. */
    void setExecuting(int index) {
        this.executing = index;
        this.raisedAt = index;
    }

    /**
     * The instruction executed before the one in hand, which the line event compares against.
     *
     * <p>The reference keeps the previous instruction, not the last reported line: an instruction
     * that is not a line start has no line of its own, so a loop back to a one-line body reports the
     * line again even though the line number never changed.
     */
    int tracePrevious() {
        return tracePrevious;
    }

    void setTracePrevious(int index) {
        this.tracePrevious = index;
    }

    /**
     * Put the reported site back where the exception first failed, as {@code RERAISE} does.
     *
     * @param unit the front-end's own offset of that instruction, which is the form a handler leaves it
     *     in below the exception
     */
    void restoreRaisedAt(int unit) {
        int index = instructions().indexOfUnitAt(unit);
        if (index < 0) {
            throw Slots.runtimeError("a handler left code unit " + unit + " as the reported site, "
                    + "which no instruction starts at (a bug in the interpreter)");
        }
        this.raisedAt = index;
    }

    /** The reported site, in the units a handler's lasti is pushed in. */
    int unitRaisedAt() {
        return instructions().unitOffsetAt(raisedAt);
    }

    /**
     * The reported site as a traceback and {@code f_lasti} keep it: in bytes.
     *
     * <p>CPython's one field answers both — {@code instr_ptr} minus the start of the code, times the
     * width of a unit — and it keeps answering it after the frame has run its last instruction, which is
     * why a dead frame reached through {@code tb_frame} still names where it stopped.
     */
    int lasti() {
        return instructions().lastiAt(raisedAt);
    }

    /**
     * {@code f_lineno}: the line the reported site was compiled from, or -1 where it has no line.
     *
     * <p>Live rather than remembered, exactly as CPython reads it: a frame that caught an exception and
     * went on executing reports the line it is on now, not the one the traceback entry below it names.
     */
    int line() {
        return instructions().lineAtLasti(lasti());
    }

    CodeInstructions instructions() {
        return code.instructions();
    }

    /** Where the jump at {@code index} lands, in instruction indices. */
    int jumpTarget(int index) {
        return code.instructions().jumpTargetAt(index);
    }

    // --- value stack ---------------------------------------------------------------------

    void push(PyObject value) {
        if (sp == stack.length) {
            PyObject[] grown = new PyObject[stack.length * 2];
            System.arraycopy(stack, 0, grown, 0, stack.length);
            stack = grown;
        }
        stack[sp++] = value;
    }

    PyObject pop() {
        if (sp == 0) {
            throw Slots.runtimeError("underflow in the value stack (a bug in the interpreter)");
        }
        PyObject value = stack[--sp];
        stack[sp] = null;
        return value;
    }

    /** The value {@code depth} places below the top; {@code peek(0)} is the top. */
    PyObject peek(int depth) {
        if (depth < 0 || depth >= sp) {
            throw Slots.runtimeError("read past the bottom of the value stack (a bug in the interpreter)");
        }
        return stack[sp - 1 - depth];
    }

    /** Overwrite the value at {@code depth}, which is how {@code SWAP} is implemented. */
    void replace(int depth, PyObject value) {
        stack[sp - 1 - depth] = value;
    }

    int stackDepth() {
        return sp;
    }

    /**
     * Discard everything above {@code level}, which is how a handler gets the stack it was compiled
     * against.
     *
     * <p>The level is the handler's own stack depth counted from the bottom of this frame's stack, so
     * it is comparable with {@link #stackDepth()} without knowing anything about the code object.
     */
    void popTo(int level) {
        if (level > sp) {
            throw Slots.runtimeError("an exception handler for " + code.qualName() + " expects "
                    + level + " values on the value stack, which holds " + sp
                    + " (a bug in the interpreter)");
        }
        while (sp > level) {
            pop();
        }
    }

    /** The {@code n} values on top, in the order they were pushed, leaving them popped. */
    PyObject[] take(int n) {
        PyObject[] args = new PyObject[n];
        for (int i = 0; i < n; i++) {
            args[n - 1 - i] = pop();
        }
        return args;
    }

    // --- variable slots ------------------------------------------------------------------

    PyObject slot(int index) {
        return slots[index];
    }

    void setSlot(int index, PyObject value) {
        slots[index] = value;
    }

    PyObject[] slots() {
        return slots;
    }

    /** The name a slot holds, for the messages CPython prints when it is not bound. */
    String slotName(int index) {
        PyTuple names = code.localNames();
        return index < names.size() ? ((PyStr) names.at(index)).getValue() : "?";
    }

    /**
     * The error CPython raises for a read of slot {@code index} while its cell is empty: a free
     * variable is someone else's local, so it is a {@code NameError} about an enclosing scope, and
     * anything else is an {@code UnboundLocalError} about this one. The two sentences are the same shape
     * and differ in two words each, which is why a program that prints the message cannot confuse them.
     *
     * <p>Only the free-variable one carries the name. CPython attaches it in {@code
     * _PyEval_FormatExcCheckArg}, and only when the class it is about to raise is {@code NameError}; the
     * local slot's error is an {@code UnboundLocalError}, whose own sentence says the variable is not
     * associated with a value without naming it to the exception.
     */
    PyRaise unbound(int index) {
        String name = slotName(index);
        int free = code.freeVars().size();
        if (free > 0 && index >= code.localCount() - free) {
            PyRaise failure =
                    PyRaise.raise(
                            ExceptionTypes.NAME_ERROR,
                            "cannot access free variable '"
                                    + name
                                    + "' where it is not associated with a value in enclosing scope");
            failure.value().asMissingName(name);
            return failure;
        }
        return PyRaise.raise(
                ExceptionTypes.UNBOUND_LOCAL_ERROR,
                "cannot access local variable '" + name + "' where it is not associated with a value");
    }

    // --- constant and name pools ---------------------------------------------------------

    PyObject constant(int index) {
        return code.constants().at(index);
    }

    String name(int index) {
        return ((PyStr) code.names().at(index)).getValue();
    }

    /**
     * The cell {@code co_freevars} names {@code __class__}, or null when this frame's code has no such
     * free variable.
     *
     * <p>A no-argument {@code super()} reads it: the class body made the cell, the compiler handed it
     * down to every function written inside that body, and {@code COPY_FREE_VARS} placed it in the
     * trailing slot the moment this frame started. The cell can be there and still empty, which is a
     * different complaint, so the cell itself comes back rather than its contents.
     */
    PyCell classVar() {
        PyTuple free = code.freeVars();
        int first = code.localCount() - free.size();
        for (int i = 0; i < free.size(); i++) {
            if ("__class__".equals(((PyStr) free.at(i)).getValue())) {
                return slots[first + i] instanceof PyCell cell ? cell : null;
            }
        }
        return null;
    }

    /**
     * The value a method calls {@code self} and a classmethod calls {@code cls}, or null when the frame
     * has deleted it.
     *
     * <p>Slot 0, because that is where CPython's {@code super()} reads it out of {@code f_localsplus} —
     * and a cell when the parameter is also a captured one, which is how a method that stores {@code
     * self} into a variable used by a nested function still hands it over. An emptied cell reads back
     * null like a deleted slot, which is why the caller asks rather than assuming a frame with a
     * parameter has a value in it.
     *
     * <p>Only a parameter the compiler made a cell is stored as one: an ordinary {@code cell} value
     * passed as the argument is a value like any other, and dereferencing it here would hand the
     * callee its contents instead — which is exactly what {@code test_cell_as_self} catches by
     * calling a method with a closure cell as {@code self}.
     */
    PyObject firstArgument() {
        PyObject value = slots[0];
        if (value instanceof PyCell cell && isCellSlot(0)) {
            return cell.value();
        }
        return value;
    }

    /** Whether the slot at {@code index} is one {@code MAKE_CELL} turned into a cell. */
    private boolean isCellSlot(int index) {
        PyBytes kinds = code.localKinds();
        return index < kinds.size() && (kinds.byteAt(index) & 0x40) != 0;
    }

    /**
     * The cell at {@code index}, which {@code LOAD_DEREF}, {@code STORE_DEREF} and {@code DELETE_DEREF}
     * all require: the compiler only emits them for slots it has made into cells.
     */
    PyCell cell(int index) {
        if (slots[index] instanceof PyCell cell) {
            return cell;
        }
        throw Slots.runtimeError(
                "variable '" + slotName(index) + "' is not a cell (a bug in the interpreter)");
    }
}
