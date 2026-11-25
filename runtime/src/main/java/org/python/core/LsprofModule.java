package org.python.core;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code _lsprof}: the profiler {@code cProfile} is written over.
 *
 * <p>This is a transcription of CPython 3.14's {@code Modules/_lsprof.c}, and it is wired the way that
 * file is: the collector owns tool id {@link Monitoring#PROFILER_ID} by the name {@code "cProfile"} and
 * registers the same nine callbacks, so every number it reports comes from the interpreter's own event
 * source rather than from a sampling thread. Four details are load-bearing and are copied exactly.
 *
 * <p><b>Calls are keyed by definition, not by object.</b> {@code [].append} and {@code list.append([], 1)}
 * arrive as two different kinds of callable — a bound {@code builtin_function_or_method} and a
 * {@code method_descriptor} — and CPython folds both onto the {@code PyMethodDef} behind them, so one
 * entry collects both and its name is the descriptor's repr. {@link FunctionFields#functionDefinition}
 * is that key here, which is why the entry for a method read off a value and the entry for the
 * descriptor called directly are the same entry.
 *
 * <p><b>The clock is read twice per call.</b> {@code initContext} reads it on entry and {@code Stop}
 * reads it on the way out, so a call's total is the second reading minus the first and the caller's
 * sub-call time grows by the same total. A timer written by Python therefore advances its counter
 * exactly as often as {@code profile.Profile} reads its own.
 *
 * <p><b>Recursion is counted, not flattened.</b> A re-entered entry increments only
 * {@code recursivecallcount} for every level except the outermost, which is what
 * {@code create_stats} subtracts from the total to report primitive calls.
 *
 * <p><b>Disabling releases the tool id before flushing.</b> {@code flush_unmatched} runs the timer for
 * every context still open, and a timer is allowed to call {@code enable()} again — that is the whole
 * point of {@code test_enable_in_external_timer}. Releasing first is what makes a timer's re-arm see a
 * free tool id.
 *
 * <p>The one thing this file does not reproduce is {@code profiler_subentry}'s C struct-sequence
 * type: {@link StatsView} answers the same field names, which is all {@code cProfile.snapshot_stats}
 * reads. It is named in {@code docs/plan/hard-walls-and-deviations.md}.
 */
final class LsprofModule {

    /** The nine monitoring events {@code _lsprof.c}'s callback table registers. */
    private static final int EVENTS =
            Monitoring.PY_START
                    | Monitoring.PY_RESUME
                    | Monitoring.PY_THROW
                    | Monitoring.PY_RETURN
                    | Monitoring.PY_YIELD
                    | Monitoring.PY_UNWIND
                    | Monitoring.CALL
                    | Monitoring.C_RETURN
                    | Monitoring.C_RAISE;

    private LsprofModule() {
    }

    static PyModule newModule() {
        PyModule module = new PyModule("_lsprof");
        PyRuntime.markBuiltIn(module, "_lsprof");
        module.set("Profiler", PyType.PROFILER);
        Profiler.members();
        return module;
    }

    /** {@code _lsprof.Profiler(...)}: the creator reads the four arguments, as {@code tp_init} does. */
    static PyObject constructing(PyType kind, PyObject[] args, String[] kwNames) {
        Profiler profiler = new Profiler(kind);
        profiler.init(args, kwNames);
        return profiler;
    }

    /**
     * {@code Profiler.__new__}: a profiler that has read no arguments yet.
     *
     * <p>CPython's {@code tp_new} here is {@code object.__new__}, which allocates and leaves the four
     * slots at their defaults; the constructor fills them. Keeping the two apart is what lets a subclass
     * declare an {@code __init__} that reads the arguments itself.
     */
    static PyObject allocating(PyType kind) {
        return new Profiler(kind);
    }

    // --- the collector -------------------------------------------------------------------------

    /** One collected function: CPython's {@code ProfilerEntry}. */
    private static final class Entry {

        /** The key collected under: a code object, or the method definition of a builtin. */
        final Object key;

        /** What {@code getstats()} reports as {@code code}: the code object, or the builtin's name. */
        final PyObject code;

        long total;
        long inline;
        int callcount;
        int recursivecallcount;
        int recursionLevel;

        /** The callees this entry was seen calling, in first-seen order, as CPython's hash table. */
        final Map<Entry, SubEntry> calls = new IdentityHashMap<>();

        Entry(Object key, PyObject code) {
            this.key = key;
            this.code = code;
        }
    }

    /** One edge of the call graph: CPython's {@code ProfilerSubEntry}. */
    private static final class SubEntry {

        final Entry entry;
        long total;
        long inline;
        int callcount;
        int recursivecallcount;
        int recursionLevel;

        SubEntry(Entry entry) {
            this.entry = entry;
        }
    }

    /** One call in flight: CPython's {@code ProfilerContext}, which is a stack this file owns. */
    private static final class Context {

        Entry entry;
        long subt;
        long start;
        Context previous;
    }

    /** What {@code _ccall_callback} hands {@code ptrace_enter_call}. */
    private record CallKey(Object key, PyObject name) {}

    static final class Profiler extends PyObject {

        private static Members members;

        private PyObject timer;
        private double timerUnit;
        private boolean subcalls = true;
        private boolean builtins = true;
        private boolean enabled;
        private boolean inTimer;

        private final Map<Object, Entry> entries = new IdentityHashMap<>();
        private Context current;

        /** The heap subclass's dictionary; the static type itself has none. */
        private PyDict dictionary;

        private Profiler(PyType kind) {
            super(kind);
        }

        static Members members() {
            if (members == null) {
                members =
                        Members.of(PyType.PROFILER)
                                .addClassNamed("__new__", Profiler::newRow)
                                .add("__init__", (self, args, kw) -> ((Profiler) self).initRow(args, kw))
                                .add("enable", (self, args, kw) -> ((Profiler) self).enableRow(args, kw))
                                .add("disable", (self, args, kw) -> ((Profiler) self).disableRow(args, kw))
                                .add("getstats", (self, args, kw) -> ((Profiler) self).getstatsRow(args, kw))
                                .add("clear", (self, args, kw) -> ((Profiler) self).clearRow(args, kw))
                                .add("_pystart_callback", (self, args, kw) -> ((Profiler) self).pyStart(args, kw))
                                .add("_pythrow_callback", (self, args, kw) -> ((Profiler) self).pyThrow(args, kw))
                                .add("_pyreturn_callback", (self, args, kw) -> ((Profiler) self).pyReturn(args, kw))
                                .add("_ccall_callback", (self, args, kw) -> ((Profiler) self).ccall(args, kw))
                                .add("_creturn_callback", (self, args, kw) -> ((Profiler) self).creturn(args, kw));
            }
            return members;
        }

        private static PyObject newRow(PyObject kind, PyObject[] args, String[] kwNames) {
            PyType type = PyType.PROFILER;
            if (args.length > 0 && args[0] instanceof PyType given) {
                type = given;
            }
            return new Profiler(type);
        }

        @Override
        public PyObject getAttr(String name) {
            if (dictionary != null) {
                PyObject held = dictionary.get(PyStr.interned(name));
                if (held != null) {
                    return held;
                }
            }
            PyObject member = Members.find(this, name);
            if (member != Slots.DECLINED) {
                return member;
            }
            if (dictionary != null && "__dict__".equals(name)) {
                return dictionary;
            }
            return Slots.DECLINED;
        }

        @Override
        PyDict attributeStore() {
            if (dictionary == null) {
                dictionary = PyDict.empty();
            }
            return dictionary;
        }

        @Override
        void replaceAttributeStore(PyDict replacement) {
            dictionary = replacement;
        }

        // --- construction ---------------------------------------------------------------------

        /** {@code profiler_init}: {@code timer=None, timeunit=0.0, subcalls=True, builtins=True}. */
        private void init(PyObject[] args, String[] kwNames) {
            int positional = Arguments.positional(args, kwNames);
            if (positional > 4) {
                throw Slots.typeError("Profiler() takes at most 4 arguments (%d given)", positional);
            }
            PyObject[] values =
                    Arguments.fill(
                            "Profiler",
                            args,
                            kwNames,
                            new String[] {"timer", "timeunit", "subcalls", "builtins"},
                            new PyObject[] {null, PyFloat.of(0.0), PyInt.of(1), PyInt.of(1)});
            timer = values[0];
            Double unit = Numbers.floatOf(values[1]);
            timerUnit = unit == null ? 0.0 : unit;
            subcalls = Slots.truth(values[2]);
            builtins = Slots.truth(values[3]);
        }

        private PyObject initRow(PyObject[] args, String[] kwNames) {
            init(args, kwNames);
            return PyNone.INSTANCE;
        }

        // --- enabling -------------------------------------------------------------------------

        private PyObject enableRow(PyObject[] args, String[] kwNames) {
            Arguments.none("enable", args, kwNames);
            return enable();
        }

        private PyObject enable() {
            Monitoring.claimTool(Monitoring.PROFILER_ID, "cProfile");
            for (int event : events()) {
                Monitoring.fileCallback(Monitoring.PROFILER_ID, event, callbackFor(event));
            }
            Monitoring.setMask(Monitoring.PROFILER_ID, EVENTS);
            enabled = true;
            return PyNone.INSTANCE;
        }

        private static int[] events() {
            return new int[] {
                Monitoring.PY_START,
                Monitoring.PY_RESUME,
                Monitoring.PY_THROW,
                Monitoring.PY_RETURN,
                Monitoring.PY_YIELD,
                Monitoring.PY_UNWIND,
                Monitoring.CALL,
                Monitoring.C_RETURN,
                Monitoring.C_RAISE
            };
        }

        private PyObject callbackFor(int event) {
            String name =
                    switch (event) {
                        case Monitoring.PY_START, Monitoring.PY_RESUME -> "_pystart_callback";
                        case Monitoring.PY_THROW -> "_pythrow_callback";
                        case Monitoring.PY_RETURN, Monitoring.PY_YIELD, Monitoring.PY_UNWIND ->
                                "_pyreturn_callback";
                        case Monitoring.CALL -> "_ccall_callback";
                        default -> "_creturn_callback";
                    };
            return Members.find(this, name);
        }

        private PyObject disableRow(PyObject[] args, String[] kwNames) {
            Arguments.none("disable", args, kwNames);
            return disable();
        }

        private PyObject disable() {
            if (inTimer) {
                throw PyRaise.raise(
                        ExceptionTypes.RUNTIME_ERROR, "cannot disable profiler in external timer");
            }
            if (enabled) {
                for (int event : events()) {
                    Monitoring.fileCallback(Monitoring.PROFILER_ID, event, PyNone.INSTANCE);
                }
                Monitoring.setMask(Monitoring.PROFILER_ID, 0);
                Monitoring.releaseTool(Monitoring.PROFILER_ID);
                enabled = false;
                flushUnmatched();
            }
            return PyNone.INSTANCE;
        }

        private PyObject clearRow(PyObject[] args, String[] kwNames) {
            Arguments.none("clear", args, kwNames);
            if (inTimer) {
                throw PyRaise.raise(
                        ExceptionTypes.RUNTIME_ERROR, "cannot clear profiler in external timer");
            }
            entries.clear();
            current = null;
            return PyNone.INSTANCE;
        }

        // --- the events -----------------------------------------------------------------------

        private PyObject pyStart(PyObject[] args, String[] kwNames) {
            Arguments.exactly("_pystart_callback", args, kwNames, 2);
            enter(args[0], args[0]);
            return PyNone.INSTANCE;
        }

        private PyObject pyThrow(PyObject[] args, String[] kwNames) {
            Arguments.exactly("_pythrow_callback", args, kwNames, 3);
            enter(args[0], args[0]);
            return PyNone.INSTANCE;
        }

        private PyObject pyReturn(PyObject[] args, String[] kwNames) {
            Arguments.exactly("_pyreturn_callback", args, kwNames, 3);
            leave(args[0]);
            return PyNone.INSTANCE;
        }

        private PyObject ccall(PyObject[] args, String[] kwNames) {
            Arguments.exactly("_ccall_callback", args, kwNames, 4);
            if (!builtins) {
                return PyNone.INSTANCE;
            }
            CallKey call = cfunc(args[2], args[3]);
            if (call != null) {
                enter(call.key(), call.name());
            }
            return PyNone.INSTANCE;
        }

        private PyObject creturn(PyObject[] args, String[] kwNames) {
            Arguments.exactly("_creturn_callback", args, kwNames, 4);
            if (!builtins) {
                return PyNone.INSTANCE;
            }
            CallKey call = cfunc(args[2], args[3]);
            if (call != null) {
                leave(call.key());
            }
            return PyNone.INSTANCE;
        }

        /**
         * {@code get_cfunc_from_callable}: the definition a builtin call is collected under, and the
         * name its entry reports.
         *
         * <p>A method descriptor called directly — {@code list.append(value, 1)} — is bound to the
         * first positional first, because CPython's monitoring {@code CALL} event carries that argument
         * and {@code m_ml} only exists once the descriptor has a receiver. A receiver that does not
         * belong to the descriptor is not an error here: {@code bytes.find(str())} is about to raise
         * from the real call, and the profiler stays out of the way.
         */
        private static CallKey cfunc(PyObject callable, PyObject selfArg) {
            if (callable instanceof PyBoundBuiltin || callable instanceof PyNativeFunction) {
                FunctionFields fields = (FunctionFields) callable;
                return new CallKey(fields.functionDefinition(), builtinName(callable, fields));
            }
            if (callable instanceof PyMethodDescriptor descriptor) {
                if (selfArg == null || selfArg == Monitoring.MISSING) {
                    return null;
                }
                PyObject bound;
                try {
                    bound = descriptor.asAttribute(selfArg, selfArg.getType());
                } catch (PyRaise refused) {
                    return null;
                }
                if (bound instanceof FunctionFields fields) {
                    return new CallKey(fields.functionDefinition(), builtinName(bound, fields));
                }
            }
            return null;
        }

        /**
         * {@code normalizeUserObj}: what a builtin entry is called in the report.
         *
         * <p>A value-bound builtin answers with the repr of the descriptor its type files — which is
         * where {@code {method 'append' of 'list' objects}} comes from. Everything else answers
         * {@code <built-in method module.name>}, the shape 3.14.10 prints for {@code hasattr},
         * {@code max} and {@code sys.exception}: the module functions are themselves bound to their
         * module, so the descriptor lookup finds nothing and the {@code m_module} field is used.
         */
        private static PyObject builtinName(PyObject callable, FunctionFields fields) {
            String name = functionName(callable);
            PyObject self = fields.functionSelf();
            if (self != null) {
                PyObject descriptor = descriptorOf(self.getType(), name);
                if (descriptor != null) {
                    return PyStr.of(Slots.repr(descriptor));
                }
            }
            PyObject module = fields.moduleValue();
            if (module instanceof PyStr text) {
                return PyStr.of("<built-in method " + text.getValue() + "." + name + ">");
            }
            return PyStr.of("<built-in method " + name + ">");
        }

        private static String functionName(PyObject callable) {
            try {
                PyObject name = Slots.getAttr(callable, "__name__");
                if (name instanceof PyStr text) {
                    return text.getValue();
                }
            } catch (PyRaise ignored) {
                // A builtin without a name is still collectable; the report just cannot name it.
            }
            return "?";
        }

        private static PyObject descriptorOf(PyType owner, String name) {
            try {
                PyObject found = owner.getAttr(name);
                if (found != Slots.DECLINED && found instanceof PyMethodDescriptor) {
                    return found;
                }
            } catch (PyRaise ignored) {
                // `_PyType_LookupRef` returning nothing is the normal case for a module-level builtin.
            }
            return null;
        }

        // --- the collector's stack ------------------------------------------------------------

        private void enter(Object key, PyObject code) {
            if (inTimer) {
                return;
            }
            Entry entry = entries.get(key);
            if (entry == null) {
                entry = new Entry(key, code);
                entries.put(key, entry);
            }
            Context context = new Context();
            context.entry = entry;
            context.previous = current;
            current = context;
            entry.recursionLevel++;
            if (subcalls && context.previous != null) {
                Entry caller = context.previous.entry;
                SubEntry sub = caller.calls.get(entry);
                if (sub == null) {
                    sub = new SubEntry(entry);
                    caller.calls.put(entry, sub);
                }
                sub.recursionLevel++;
            }
            context.start = callTimer();
        }

        private void leave(Object key) {
            if (inTimer) {
                return;
            }
            Context context = current;
            if (context == null) {
                return;
            }
            Entry entry = entries.get(key);
            if (entry == null) {
                current = context.previous;
                return;
            }
            stop(context, entry);
        }

        /** {@code Stop}: one reading of the clock, split between this call and its caller. */
        private void stop(Context context, Entry entry) {
            long total = callTimer() - context.start;
            long inline = total - context.subt;
            if (context.previous != null) {
                context.previous.subt += total;
            }
            current = context.previous;
            if (--entry.recursionLevel == 0) {
                entry.total += total;
            } else {
                entry.recursivecallcount++;
            }
            entry.inline += inline;
            entry.callcount++;
            if (subcalls && context.previous != null) {
                SubEntry sub = context.previous.entry.calls.get(entry);
                if (sub != null) {
                    if (--sub.recursionLevel == 0) {
                        sub.total += total;
                    } else {
                        sub.recursivecallcount++;
                    }
                    sub.inline += inline;
                    sub.callcount++;
                }
            }
        }

        private void flushUnmatched() {
            while (current != null) {
                Context context = current;
                stop(context, context.entry);
            }
        }

        // --- the clock ------------------------------------------------------------------------

        /**
         * {@code call_timer}: one reading, in ticks.
         *
         * <p>A timer written by Python runs arbitrary code while a context is still open, so the flag
         * that refuses {@code disable()} and {@code clear()} is up for the whole call — and an error it
         * raises is reported to {@code sys.unraisablehook} rather than allowed out of the event, which
         * is what {@code test_bad_counter_during_dealloc} reads. {@code POF_EXT_TIMER} also makes the
         * callbacks ignore the events that timer's own frames produce; {@link Monitoring} already marks
         * the tool busy for the duration, so nothing reaches this class anyway.
         */
        private long callTimer() {
            if (timer == null) {
                return System.nanoTime();
            }
            inTimer = true;
            PyObject value;
            try {
                value = Slots.call(timer, new PyObject[0], null);
            } catch (PyRaise raised) {
                inTimer = false;
                report(raised.value());
                return 0;
            }
            inTimer = false;
            try {
                return ticks(value);
            } catch (PyRaise raised) {
                report(raised.value());
                return 0;
            }
        }

        private void report(PyBaseException value) {
            Unraisable.report(
                    null,
                    "Exception ignored while calling _lsprof timer " + Slots.repr(timer),
                    value);
        }

        /** {@code _PyTime_FromLong} for a unit-bearing timer, {@code _PyTime_FromSeconds} otherwise. */
        private long ticks(PyObject value) {
            if (timerUnit > 0.0) {
                return Numbers.asIndex(value).longValue();
            }
            Double seconds = Numbers.floatOf(value);
            if (seconds == null) {
                throw Slots.typeError(
                        "'%s' object cannot be interpreted as an integer or float",
                        value.getType().name());
            }
            return (long) Math.floor(seconds * 1e9);
        }

        // --- what the report reads ------------------------------------------------------------

        private PyObject getstatsRow(PyObject[] args, String[] kwNames) {
            Arguments.none("getstats", args, kwNames);
            List<PyObject> rows = new ArrayList<>();
            for (Entry entry : entries.values()) {
                if (entry.callcount != 0) {
                    rows.add(new StatsView(entry, factor()));
                }
            }
            return PyList.of(rows.toArray(new PyObject[0]));
        }

        private double factor() {
            return timerUnit > 0.0 ? timerUnit : 1e-9;
        }
    }

    // --- the views cProfile.snapshot_stats reads -------------------------------------------------

    /** {@code profiler_entry}, as the six fields {@code cProfile} asks for. */
    static final class StatsView extends PyObject {

        private final Entry entry;
        private final double factor;

        StatsView(Entry entry, double factor) {
            super(PyType.OBJECT);
            this.entry = entry;
            this.factor = factor;
        }

        @Override
        public PyObject getAttr(String name) {
            return switch (name) {
                case "code" -> entry.code;
                case "callcount" -> PyInt.of(entry.callcount);
                case "reccallcount" -> PyInt.of(entry.recursivecallcount);
                case "totaltime" -> PyFloat.of(entry.total * factor);
                case "inlinetime" -> PyFloat.of(entry.inline * factor);
                case "calls" -> calls();
                default -> super.getAttr(name);
            };
        }

        private PyObject calls() {
            if (entry.calls.isEmpty()) {
                return PyNone.INSTANCE;
            }
            List<PyObject> subs = new ArrayList<>(entry.calls.size());
            for (SubEntry sub : entry.calls.values()) {
                subs.add(new SubView(sub, factor));
            }
            return PyList.of(subs.toArray(new PyObject[0]));
        }
    }

    /** {@code profiler_subentry}, as the five fields {@code cProfile} asks for. */
    static final class SubView extends PyObject {

        private final SubEntry sub;
        private final double factor;

        SubView(SubEntry sub, double factor) {
            super(PyType.OBJECT);
            this.sub = sub;
            this.factor = factor;
        }

        @Override
        public PyObject getAttr(String name) {
            return switch (name) {
                case "code" -> sub.entry.code;
                case "callcount" -> PyInt.of(sub.callcount);
                case "reccallcount" -> PyInt.of(sub.recursivecallcount);
                case "totaltime" -> PyFloat.of(sub.total * factor);
                case "inlinetime" -> PyFloat.of(sub.inline * factor);
                default -> super.getAttr(name);
            };
        }
    }
}
