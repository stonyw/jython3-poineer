package org.python.core;

import java.util.ArrayList;
import java.util.List;

/**
 * A Python function: a code object, the globals it was defined in, and what the compiler attached to
 * it.
 *
 * Calling it is entirely the argument-binding step — check the shape of the call, then lay the values
 * into a new frame's variable slots — so {@link #bind} is where Python's calling conventions actually
 * live, and where every one of their errors is spelled the way CPython spells them.
 *
 * The slots are indexed by the code's own variable array, not by {@code co_varnames}: a parameter
 * captured by an inner function is a local <em>and</em> a cell, and appears once in that array, which
 * is the one the bytecodes address.
 *
 * <p>A function is also the reason a method read off a value is bound to it: that is the descriptor
 * protocol, and a function is its simplest case.
 */
public final class PyFunction extends PyObject implements Descriptors.Protocol {

    /**
     * The {@code SET_FUNCTION_ATTRIBUTE} argument values, read off {@code dis} of 3.14.8.
     *
     * There is no docstring flag: a docstring is the first entry of {@code co_consts}, which is why
     * {@code def f(): 'doc'} disassembles to a bare {@code MAKE_FUNCTION}.
     */
    static final int DEFAULTS = 0x1;
    static final int KW_DEFAULTS = 0x2;
    static final int ANNOTATIONS = 0x4;
    static final int CLOSURE = 0x8;
    static final int ANNOTATE = 0x10;

    /**
     * The code object, which {@code __code__} may replace while the function keeps the name it was
     * compiled under.
     */
    private PyCode code;
    private final PyObject globals;

    /**
     * The builtins namespace this function reads names from, captured when it was created.
     *
     * <p>CPython's {@code func_get_builtins} caches the value {@code _PyEval_BuiltinsFromGlobals}
     * found: the dictionary {@code globals["__builtins__"]} names, or — when the globals carry no such
     * key — the builtins of the frame that built the function. Capturing it here is what makes
     * {@code type(f)(f.__code__, {})} inherit the caller's builtins rather than the interpreter's.
     */
    private final PyObject builtins;
    private PyObject name;
    private PyObject qualName;
    private PyObject doc = PyNone.INSTANCE;
    private PyObject module;
    private PyObject[] defaults = new PyObject[0];
    /**
     * Whether {@code __defaults__} was ever filled.
     *
     * <p>CPython keeps {@code func_defaults} as a pointer: absent is {@code None} and an empty tuple is
     * {@code ()}, and the two read differently even though neither binds anything. The binding table
     * here is the same empty array for both, so the distinction is kept beside it.
     */
    private boolean defaultsGiven;
    private PyDict kwDefaults;
    private PyCell[] closure = new PyCell[0];
    private PyDict attributes;

    /**
     * The name a generator or coroutine this function creates is born with.
     *
     * <p>{@code _Py_MakeCoro} copies {@code func_name} and {@code func_qualname} at creation, so a
     * function renamed afterwards still hands its next generator the new name — the code object's
     * {@code co_name} is not what the generator answers to.
     */
    PyObject coroutineName() {
        return name;
    }

    PyObject coroutineQualName() {
        return qualName;
    }

    /** The PEP 649 annotate function, or null when the compiler attached none. */
    private PyObject annotate;

    /** {@code __type_params__}: the PEP 695 parameters, which an intrinsic on the function sets. */
    private PyObject typeParams = PyTuple.EMPTY;

    /**
     * What {@link #annotate} answered for {@code Format.VALUE}, kept the first time it is asked.
     *
     * <p>CPython caches it in {@code func_annotations} rather than in the function's dictionary, which
     * is why {@code f.__annotations__} does not make {@code f.__dict__} grow, and why two reads hand
     * out the same dictionary.
     */
    private PyDict annotations;

    PyFunction(PyCode code, PyObject globals) {
        super(PyType.FUNCTION);
        this.code = code;
        this.globals = globals;
        this.builtins = builtinsFor(globals);
        this.name = PyStr.of(code.name());
        this.qualName = code.qualName() == null ? name : PyStr.of(code.qualName());
        this.module = globalModuleName(globals);
        this.doc = docstringOf(code);
    }

    /**
     * The builtins a function built over {@code globals} reads from, as {@code _PyEval_BuiltinsFromGlobals}
     * answers it.
     *
     * <p>The lookup is a raw dictionary read, not the mapping protocol: a dict subclass with
     * {@code __missing__} must not be asked for {@code __builtins__} when a function is built. A module
     * under the name contributes its dictionary, and a globals mapping with no such key inherits the
     * builtins of the frame building the function.
     */
    private static PyObject builtinsFor(PyObject globals) {
        PyStr key = PyStr.interned("__builtins__");
        PyObject held = globals instanceof PyDict dict
                ? dict.get(key)
                : globals instanceof PyDictInstance instance ? instance.entries().get(key) : null;
        if (held instanceof PyModule module) {
            return module.dictionary();
        }
        if (held != null) {
            return held;
        }
        Frame creator = Interpreter.currentFrame();
        return creator != null ? creator.builtins() : PyRuntime.builtins();
    }

    /**
     * {@code __module__} comes from the raw dictionary, not the mapping protocol: a dict subclass
     * with {@code __missing__} must not be asked for {@code __name__} when a function is built.
     */
    private static PyObject globalModuleName(PyObject globals) {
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
     * Rebuild a callable from the pieces {@code annotationlib} reads: the reference constructs a
     * {@code types.FunctionType} from a callable's {@code __code__}, {@code __globals__},
     * {@code __closure__}, {@code __defaults__} and {@code __kwdefaults__} so that it can run the
     * code in a rewritten environment. The frame addresses the cells by position, which is why the
     * caller hands over a closure already the length its code expects.
     */
    static PyFunction rebuilt(
            PyCode code, PyObject globals, PyObject argDefs, PyCell[] closure, PyDict kwDefaults) {
        PyFunction function = new PyFunction(code, globals);
        if (argDefs instanceof PyTuple tuple) {
            PyObject[] given = new PyObject[tuple.size()];
            for (int i = 0; i < given.length; i++) {
                given[i] = tuple.at(i);
            }
            function.defaults = given;
            function.defaultsGiven = true;
        }
        function.closure = closure;
        function.kwDefaults = kwDefaults;
        return function;
    }

    /**
     * The six parameter names {@code func_new_impl} is declared with, in the order the clinic lists
     * them. {@code name} is still a parameter in 3.14 even though the compiler stopped passing one.
     */
    private static final String[] CONSTRUCTOR_PARAMETERS = {
        "code", "globals", "name", "argdefs", "closure", "kwdefaults"
    };

    /**
     * {@code function(code, globals, name=None, argdefs=None, closure=None, kwdefaults=None)}: the
     * constructor behind {@code types.FunctionType}, which is how a code object cut loose from the
     * function that compiled it is put back together.
     *
     * <p>Every check is an ordinary argument check plus the one structural one: a closure tuple has to
     * match the code object's free variables one for one, because the frame this function will run
     * addresses those cells by their positions in {@code co_freevars}. The refusals are CPython's
     * own — including the {@code ValueError} that names the code object by its qualname rather than
     * counting the cells in the sentence.
     */
    static PyObject called(PyObject[] args, String[] keywordNames) {
        PyObject[] values =
                Arguments.unpackKeywords(
                        "function", args, keywordNames, CONSTRUCTOR_PARAMETERS, 2, 6);
        if (!(values[0] instanceof PyCode made)) {
            throw Slots.typeError(
                    "function() argument 'code' must be code, not %s",
                    values[0].getType().name());
        }
        if (!(values[1] instanceof PyDict) && !(values[1] instanceof PyDictInstance)) {
            throw Slots.typeError(
                    "function() argument 'globals' must be dict, not %s",
                    values[1].getType().name());
        }
        PyObject namespace = values[1];
        PyObject given = values[2];
        if (given != null && given != PyNone.INSTANCE && !(given instanceof PyStr)) {
            throw Slots.typeError("arg 3 (name) must be None or string");
        }
        PyObject defaults = values[3];
        if (defaults != null && defaults != PyNone.INSTANCE && !(defaults instanceof PyTuple)) {
            throw Slots.typeError("arg 4 (defaults) must be None or tuple");
        }
        PyCell[] cells = new PyCell[0];
        PyObject closure = values[4];
        if (closure != null && closure != PyNone.INSTANCE) {
            if (!(closure instanceof PyTuple items)) {
                throw Slots.typeError("arg 5 (closure) must be None or tuple");
            }
            int free = made.freeVars().size();
            if (items.size() != free) {
                throw Slots.valueError(
                        "%s requires closure of length %d, not %d",
                        made.qualName() == null ? made.name() : made.qualName(),
                        free,
                        items.size());
            }
            cells = new PyCell[items.size()];
            for (int i = 0; i < cells.length; i++) {
                if (!(items.at(i) instanceof PyCell cell)) {
                    throw Slots.typeError(
                            "arg 5 (closure) expected cell, found %s",
                            items.at(i).getType().name());
                }
                cells[i] = cell;
            }
        }
        PyObject keywordDefaults = values[5];
        if (keywordDefaults != null
                && keywordDefaults != PyNone.INSTANCE
                && !(keywordDefaults instanceof PyDict)) {
            throw Slots.typeError("arg 6 (kwdefaults) must be None or dict");
        }
        PyFunction function = new PyFunction(made, namespace);
        if (given != null && given != PyNone.INSTANCE) {
            function.name = given;
        }
        if (defaults instanceof PyTuple items) {
            function.defaults = items.getArray();
            function.defaultsGiven = true;
        }
        function.closure = cells;
        if (keywordDefaults instanceof PyDict map) {
            function.kwDefaults = map;
        }
        return function;
    }

    /**
     * The docstring, which 3.14 stores in the code object and marks with a flag.
     *
     * <p>{@code CO_HAS_DOCSTRING} is what makes the first entry of {@code co_consts} a docstring
     * rather than a string the body happens to use: a module compiled with a leading string carries
     * that string for {@code __doc__} to be bound to, and a function built from such a code object
     * must still read {@code None}.
     */
    private static PyObject docstringOf(PyCode code) {
        if ((code.flags() & PyCode.CO_HAS_DOCSTRING) == 0) {
            return PyNone.INSTANCE;
        }
        PyTuple constants = code.constants();
        if (constants.size() == 0) {
            return PyNone.INSTANCE;
        }
        return constants.at(0) instanceof PyStr ? constants.at(0) : PyNone.INSTANCE;
    }

    public PyCode code() {
        return code;
    }

    /**
     * {@code __code__} written: the reference swaps the code object and says so when the value is not
     * one — including the null a {@code del} hands over, which it refuses in the same sentence.
     *
     * <p>The name, qualname and docstring stay what they were, because CPython keeps them beside the
     * code rather than reading them back out of it.
     */
    void recode(PyObject value) {
        if (!(value instanceof PyCode replacement)) {
            throw Slots.typeError("__code__ must be set to a code object");
        }
        // `func_set_code` binds the replacement's free variables to the closure the function
        // already keeps, so the two counts have to agree before the swap.
        int free = replacement.freeVars().size();
        if (closure.length != free) {
            throw Slots.valueError(
                    "%s() requires a code object with %d free vars, not %d",
                    name.str(), closure.length, free);
        }
        // A replacement of another kind — a generator for a plain function and so on — is deprecated
        // before it is prohibited: the three bits `co_flags` uses to say what sort of body this is.
        if (((code.flags() ^ replacement.flags()) & KIND_FLAGS) != 0) {
            PyRuntime.warn(
                    "Assigning a code object of non-matching type to a function is deprecated "
                            + "and will be prohibited in a future version",
                    "DeprecationWarning");
        }
        code = replacement;
    }

    /** The three {@code co_flags} bits that say what sort of body a code object holds. */
    private static final int KIND_FLAGS = 0x20 | 0x80 | 0x200;

    public PyObject globals() {
        return globals;
    }

    /**
     * One {@code SET_FUNCTION_ATTRIBUTE}: take the value the compiler left below the function and
     * attach it.
     *
     * The compiler pushes attributes in ascending flag order beneath the code object, so they arrive
     * here in descending order — a closure is attached before the defaults that sit under it.
     */
    void setAttribute(int flag, PyObject value) {
        switch (flag) {
            case DEFAULTS -> {
                defaults = tupleItems(value, "defaults");
                defaultsGiven = true;
            }
            case KW_DEFAULTS -> kwDefaults = mapping(value, "kwdefaults");
            case CLOSURE -> closure = cells(value);
            case ANNOTATE -> {
                // The compiler builds the annotate function's code object under the bare name
                // `__annotate__`; CPython's SET_FUNCTION_ATTRIBUTE gives it the qualified name its
                // owner spells, which is what `f.__annotate__.__qualname__` reports.
                if (value instanceof PyFunction annotator) {
                    annotator.qualName = PyStr.of(qualName.str() + ".__annotate__");
                }
                annotate = value;
            }
            case ANNOTATIONS -> throw Slots.notImplemented(
                    "the old-style __annotations__ attribute");
            default -> throw Slots.notImplemented("function attribute flag " + flag);
        }
    }

    private static PyObject[] tupleItems(PyObject value, String what) {
        if (value instanceof PyTuple tuple) {
            PyObject[] items = new PyObject[tuple.size()];
            for (int i = 0; i < items.length; i++) {
                items[i] = tuple.at(i);
            }
            return items;
        }
        throw Slots.typeError("%s must be a tuple, not '%s'", what, value.getType().name());
    }

    private static PyDict mapping(PyObject value, String what) {
        if (value instanceof PyDict dict) {
            return dict;
        }
        throw Slots.typeError("%s must be a dict, not '%s'", what, value.getType().name());
    }

    private static PyCell[] cells(PyObject value) {
        PyObject[] items = tupleItems(value, "closure");
        PyCell[] cells = new PyCell[items.length];
        for (int i = 0; i < items.length; i++) {
            if (!(items[i] instanceof PyCell cell)) {
                throw Slots.typeError(
                        "closure item %d is not a cell but '%s'", i, items[i].getType().name());
            }
            cells[i] = cell;
        }
        return cells;
    }

    @Override
    public PyObject call(PyObject[] args, PyTuple kwNames) {
        int positional = kwNames == null ? args.length : args.length - kwNames.size();
        Frame frame = new Frame(code, globals, bind(args, positional, kwNames), builtins);
        frame.function = this;
        return Interpreter.run(frame);
    }

    @Override
    public boolean isCallable() {
        return true;
    }

    /**
     * Run this function as a class body, filling {@code namespace} with what the body defines.
     *
     * <p>The frame is the difference from an ordinary call: its names go to the prepared class
     * dictionary while its global names still come from the module the class is written in. What comes
     * back is what the body returns, which is the {@code __class__} cell when the body mentions
     * {@code __class__} and {@code None} when it does not.
     */
    PyObject runClassBody(PyDict namespace) {
        return runClassBody(namespace, null);
    }

    /**
     * Run this function as a class body whose writes go through {@code mapping}.
     *
     * <p>{@code namespace} is still the dictionary the names land in — a dict subclass keeps its entries
     * in one of its own — while {@code mapping} is the object {@code __prepare__} returned, which is what
     * every {@code STORE_NAME} in the body has to pass through. An {@code EnumDict} needs the second: its
     * {@code __setitem__} is what turns an assignment into an enum member. Null when the prepared namespace
     * was a plain dictionary, and then the two are the same.
     */
    PyObject runClassBody(PyDict namespace, PyObject mapping) {
        Frame frame =
                new Frame(
                        code,
                        globals,
                        namespace,
                        mapping == null || mapping == namespace ? null : mapping,
                        new PyObject[code.localCount()],
                        builtins);
        frame.function = this;
        return Interpreter.run(frame);
    }

    /** The cells an inner function of this one will receive, in {@code co_freevars} order. */
    PyCell[] closureCells() {
        return closure;
    }

    /**
     * Check a call against this function's signature and lay its values into slot order.
     *
     * @param args positional arguments first, then one value per entry of {@code kwNames}
     * @param positional how many of {@code args} arrived without a keyword
     * @param kwNames the keyword names, in the order the caller gave them, or null
     * @throws TypeError in CPython's own words, which are worth matching: they are asserted by
     *     CPython's own test suite
     */
    PyObject[] bind(PyObject[] args, int positional, PyTuple kwNames) {
        int parameters = code.argCount();
        int keywordOnly = code.kwOnlyArgCount();
        boolean varArgs = (code.flags() & PyCode.CO_VARARGS) != 0;
        boolean varKeywords = (code.flags() & PyCode.CO_VARKEYWORDS) != 0;
        PyObject[] slots = new PyObject[code.localCount()];

        for (int i = 0; i < parameters; i++) {
            slots[i] = i < positional ? args[i] : null;
        }
        int varArgsAt = parameters + keywordOnly;
        if (varArgs) {
            // The star tuple is only what the caller gave beyond the declared parameters, and a short call
            // has nothing beyond them: its missing parameters are filled from defaults and keywords, and
            // the values that arrived are all inside the declared range.
            slots[varArgsAt] =
                    positional <= parameters
                            ? PyTuple.of()
                            : PyTuple.of(java.util.Arrays.copyOfRange(args, parameters, positional));
        }

        int varKeywordsAt = varArgsAt + (varArgs ? 1 : 0);
        PyDict collected = varKeywords ? PyDict.empty() : null;
        int keywords = kwNames == null ? 0 : kwNames.size();
        // A parameter before the '/' is invisible to keyword matching, so naming it is a mistake —
        // unless the function gathers keywords, where such a name is simply one of them. CPython
        // reports every offending name at once, inside a single pair of quotes.
        if (!varKeywords) {
            List<String> shadowed = new ArrayList<>();
            for (int i = 0; i < keywords; i++) {
                String name = ((PyStr) kwNames.at(i)).getValue();
                if (parameterSlot(name, 0, code.posOnlyArgCount()) >= 0) {
                    shadowed.add(name);
                }
            }
            if (!shadowed.isEmpty()) {
                throw Slots.typeError(
                        "%s() got some positional-only arguments passed as keyword arguments: '%s'",
                        signature(), String.join(", ", shadowed));
            }
        }
        for (int i = 0; i < keywords; i++) {
            PyStr key = (PyStr) kwNames.at(i);
            PyObject value = args[positional + i];
            int at = parameterSlot(key.getValue(), code.posOnlyArgCount(), parameters + keywordOnly);
            if (at < 0) {
                if (collected == null) {
                    throw unexpectedKeyword(key.getValue(), parameters, keywordOnly);
                }
                collected.put(key, value);
                continue;
            }
            if (at < parameters && at < positional) {
                // Rejected even when the positional came from *args: CPython lifted that exemption in
                // 3.11, and a call like f(*[1], a=2) is a bug worth naming rather than a choice.
                throw Slots.typeError(
                        "%s() got multiple values for argument '%s'", signature(), key.getValue());
            }
            slots[at] = value;
        }
        // CPython raises this only once every keyword has been placed, which is why f(1, 2, a=3)
        // complains about the duplicate `a` rather than about the count.
        if (positional > parameters && !varArgs) {
            throw tooManyPositional(parameters, keywordOnly, positional, slots);
        }
        if (varKeywords) {
            slots[varKeywordsAt] = collected;
        }

        applyDefaults(slots, parameters, keywordOnly);
        return slots;
    }

    /**
     * {@code f() got an unexpected keyword argument 'x'. Did you mean 'y'?}, which CPython offers only
     * when the function gathers no keywords.
     *
     * <p>The candidates are the parameters a call may name — {@code co_varnames} from the positional-only
     * count through the positional and keyword-only parameters — so a name before the {@code /} is never
     * suggested and neither is the {@code *args} or {@code **kwargs} slot's own name.
     */
    private PyRaise unexpectedKeyword(String keyword, int parameters, int keywordOnly) {
        List<String> candidates = new ArrayList<>();
        PyTuple names = code.varNames();
        int total = parameters + keywordOnly;
        for (int i = code.posOnlyArgCount(); i < total; i++) {
            candidates.add(((PyStr) names.at(i)).getValue());
        }
        String guess = Suggestions.closest(candidates, keyword);
        if (guess == null) {
            return Slots.typeError(
                    "%s() got an unexpected keyword argument '%s'", signature(), keyword);
        }
        return Slots.typeError(
                "%s() got an unexpected keyword argument '%s'. Did you mean '%s'?",
                signature(), keyword, guess);
    }

    /**
     * {@code f() takes 1 positional argument but 2 were given}, and its two siblings.
     *
     * <p>Three decisions are made together here, in CPython's {@code too_many_positional}, and all three
     * show up in the sentence a person reads: the signature becomes a range as soon as the function has
     * defaults, the verb agrees with the count — {@code but 1 was given} against {@code but 3 were
     * given} — and a keyword-only argument that arrived is named in a tail of its own.
     *
     * @param slots the arguments already laid out, so the keyword-only ones the call gave can be counted
     */
    private PyRaise tooManyPositional(
            int parameters, int keywordOnly, int positional, PyObject[] slots) {
        int keywordGivens = 0;
        for (int i = 0; i < keywordOnly; i++) {
            if (slots[parameters + i] != null) {
                keywordGivens++;
            }
        }
        String signature;
        boolean plural;
        if (defaults.length > 0) {
            plural = true;
            signature = "from " + (parameters - defaults.length) + " to " + parameters;
        } else {
            plural = parameters != 1;
            signature = String.valueOf(parameters);
        }
        // The tail repeats the word `positional` with the count's own plurality, which is the one part
        // of the sentence that agrees with what was given rather than with what was expected.
        String tail = keywordGivens == 0
                ? ""
                : String.format(
                        " positional argument%s (and %d keyword-only argument%s)",
                        positional == 1 ? "" : "s", keywordGivens, keywordGivens == 1 ? "" : "s");
        return Slots.typeError(
                "%s() takes %s positional argument%s but %d%s %s given",
                signature(),
                signature,
                plural ? "s" : "",
                positional,
                tail,
                positional == 1 && keywordGivens == 0 ? "was" : "were");
    }

    /**
     * The name a call's complaint is filed under.
     *
     * <p>CPython prints the qualified name, which is what makes a method's own arity error read
     * {@code Point.__init__() takes from 2 to 3 positional arguments} — a sentence that says whose
     * initializer was called, and the reason a bare {@code co_name} is not enough. A function that is
     * given a new {@code __qualname__} is then complained about under that one, too.
     */
    private String signature() {
        return qualName.str();
    }

    /**
     * {@code func_hash}: a function hashes by identity, as {@code object}'s slot does.
     *
     * <p>A function defines {@code __eq__} only as identity, so {@code {None, object.__new__}} is a legal
     * set in CPython and has to be one here: {@code enum}'s own import builds exactly that set.
     */
    @Override
    public long hash() {
        return PyHash.avoidMinusOne(System.identityHashCode(this));
    }

    /**
     * Fill what the caller left out, from the defaults the compiler attached.
     *
     * Positional defaults are right-aligned against the parameter list, which is why a parameter
     * after a defaulted one can only be keyword-only; keyword defaults are looked up by name.
     */
    private void applyDefaults(PyObject[] slots, int parameters, int keywordOnly) {
        int firstDefault = parameters - defaults.length;
        List<String> missing = new ArrayList<>();
        for (int i = 0; i < parameters; i++) {
            if (slots[i] != null) {
                continue;
            }
            int at = i - firstDefault;
            if (at >= 0 && at < defaults.length) {
                slots[i] = defaults[at];
            } else {
                missing.add(parameterName(i));
            }
        }
        if (!missing.isEmpty()) {
            throw Slots.typeError(
                    "%s() missing %d required positional argument%s: %s",
                    signature(), missing.size(), missing.size() == 1 ? "" : "s", listed(missing));
        }
        List<String> missingKeyword = new ArrayList<>();
        for (int i = 0; i < keywordOnly; i++) {
            int at = parameters + i;
            if (slots[at] != null) {
                continue;
            }
            PyObject fallback = kwDefaults == null
                    ? null
                    : kwDefaults.get(code.varNames().at(at));
            if (fallback == null) {
                missingKeyword.add(parameterName(at));
            } else {
                slots[at] = fallback;
            }
        }
        if (!missingKeyword.isEmpty()) {
            throw Slots.typeError(
                    "%s() missing %d required keyword-only argument%s: %s",
                    signature(),
                    missingKeyword.size(),
                    missingKeyword.size() == 1 ? "" : "s",
                    listed(missingKeyword));
        }
    }

    /**
     * {@code 'a'}, {@code 'a' and 'b'}, {@code 'a', 'b', and 'c'} — CPython's {@code join_names}.
     *
     * Two names are joined without a comma at all, and the Oxford comma only appears from the third name
     * on. Both are visible in the message a person reads, and neither follows from the other case.
     */
    private static String listed(List<String> names) {
        List<String> quoted = new ArrayList<>(names.size());
        for (String name : names) {
            quoted.add("'" + name + "'");
        }
        if (quoted.size() == 1) {
            return quoted.get(0);
        }
        String last = quoted.remove(quoted.size() - 1);
        if (quoted.size() == 1) {
            return quoted.get(0) + " and " + last;
        }
        String secondToLast = quoted.remove(quoted.size() - 1);
        return String.join(", ", quoted) + ", " + secondToLast + ", and " + last;
    }

    private String parameterName(int index) {
        return ((PyStr) code.varNames().at(index)).getValue();
    }

    /** The slot a keyword names, among the declared parameters, or -1 when it names nothing. */
    private int parameterSlot(String key, int from, int declared) {
        PyTuple names = code.varNames();
        for (int i = from; i < declared; i++) {
            if (((PyStr) names.at(i)).getValue().equals(key)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * The function as an attribute: itself through a class, bound through a value.
     *
     * <p>{@code Point.as_text} is a function and {@code p.as_text} a method, and nothing else about the
     * two differs — which is the whole of what binding is.
     */
    @Override
    public PyObject asAttribute(PyObject obj, PyObject owner) {
        return obj == null ? this : new PyBoundMethod(obj, this);
    }

    @Override
    public PyObject getAttr(String attribute) {
        return switch (attribute) {
            case "__name__" -> name;
            case "__qualname__" -> qualName;
            case "__doc__" -> doc;
            case "__module__" -> module == null ? PyNone.INSTANCE : module;
            case "__code__" -> (PyObject) code;
            case "__defaults__" -> defaultsGiven ? PyTuple.of(defaults) : PyNone.INSTANCE;
            case "__kwdefaults__" -> kwDefaults == null ? PyNone.INSTANCE : kwDefaults;
            case "__closure__" -> closure.length == 0
                    ? PyNone.INSTANCE
                    : PyTuple.of(closure.clone());
            case "__dict__" -> attributes();
            case "__globals__" -> globals;
            case "__builtins__" -> builtins;
            case "__annotate__" -> annotate == null ? PyNone.INSTANCE : annotate;
            case "__annotations__" -> annotations();
            case "__type_params__" -> typeParams;
            case "__get__" -> new PyNativeFunction(
                    "__get__", (args, kwNames) -> Descriptors.called(this, args, kwNames));
            // `func.__call__` is not answered here: CPython files the function's `tp_call` as a slot
            // wrapper on the `function` type, so the read has to make a method-wrapper bound to this
            // function. Answering it in this switch would shadow that row and hand out a plain builtin
            // function with no `__self__`, which is why the row lives in `functionObjectTable` instead.
            default -> {
                PyObject held =
                        attributes == null ? null : attributes.get(PyStr.interned(attribute));
                yield held == null ? Slots.DECLINED : held;
            }
        };
    }

    /** {@code func_dict}: the dictionary {@code f.x = 1} writes and {@code f.x} reads. */
    @Override
    PyDict attributeStore() {
        return attributes();
    }

    @Override
    public PyObject setAttr(String attribute, PyObject value) {
        switch (attribute) {
            case "__name__" -> {
                if (!(value instanceof PyStr)) {
                    throw Slots.typeError("__name__ must be set to a string object");
                }
                name = value;
            }
            case "__qualname__" -> {
                if (!(value instanceof PyStr)) {
                    throw Slots.typeError("__qualname__ must be set to a string object");
                }
                qualName = value;
            }
            case "__doc__" -> doc = value;
            case "__module__" -> module = value;
            case "__type_params__" -> {
                if (!(value instanceof PyTuple)) {
                    throw Slots.typeError("__type_params__ must be set to a tuple");
                }
                typeParams = value;
            }
            // `__dict__` is the one member a function lets a program replace: the new dictionary
            // becomes the store `f.x = 1` writes, so it has to be a real dict.
            case "__dict__" -> {
                if (!(value instanceof PyDict dict)) {
                    throw Slots.typeError(
                            "__dict__ must be set to a dictionary, not a '%s'",
                            value.getType().filedName());
                }
                attributes = dict;
            }
            // CPython files these three as read-only members: a member descriptor with `Py_READONLY`
            // refuses both a write and a delete in the same sentence.
            case "__globals__", "__builtins__", "__closure__" ->
                    throw Slots.attributeError("readonly attribute");
            // PEP 649's annotate function is a slot, not a dictionary entry: `functools.wraps`
            // copies it by name and has to reach the field the read answers from. A new callable
            // invalidates the cached dictionary; clearing the name to None leaves the cache alone.
            case "__annotate__" -> {
                if (value != PyNone.INSTANCE && !Slots.isCallable(value)) {
                    throw Slots.typeError("__annotate__ must be callable or None");
                }
                if (value == PyNone.INSTANCE) {
                    annotate = null;
                } else {
                    annotate = value;
                    annotations = null;
                }
            }
            case "__annotations__" -> {
                if (!(value instanceof PyDict dict)) {
                    throw Slots.typeError("__annotations__ must be set to a dict object");
                }
                annotations = dict;
                annotate = null;
            }
            case "__code__" -> {
                recode(value);
                InternalCapiModule.rareFuncModification();
            }
            case "__defaults__" -> {
                // `collections.namedtuple` fills `__defaults__` after defining `__new__`, so this
                // write has to reach the argument binder rather than the instance dictionary.
                if (value == PyNone.INSTANCE) {
                    defaults = new PyObject[0];
                    defaultsGiven = false;
                } else if (value instanceof PyTuple) {
                    defaults = tupleItems(value, "defaults");
                    defaultsGiven = true;
                } else {
                    throw Slots.typeError("__defaults__ must be set to a tuple object");
                }
                InternalCapiModule.rareFuncModification();
            }
            case "__kwdefaults__" -> {
                // `func_set_kwdefaults` names the member in its refusal rather than the value's
                // kind, which is why the message here differs from the DEFAULT_ARGS one above.
                if (value == PyNone.INSTANCE) {
                    kwDefaults = null;
                } else if (value instanceof PyDict dict) {
                    kwDefaults = dict;
                } else {
                    throw Slots.typeError("__kwdefaults__ must be set to a dict object");
                }
                InternalCapiModule.rareFuncModification();
            }
            default -> attributes().put(PyStr.interned(attribute), value);
        }
        return PyNone.INSTANCE;
    }

    @Override
    public PyObject delAttr(String attribute) {
        // A function's `__module__` is a slot rather than an entry in its dictionary, so removing it
        // clears the slot: the read answers `None` afterwards, as the reference's NULL slot does.
        switch (attribute) {
            case "__module__" -> {
                module = null;
                return PyNone.INSTANCE;
            }
            case "__defaults__" -> {
                defaults = new PyObject[0];
                defaultsGiven = false;
                return PyNone.INSTANCE;
            }
            case "__kwdefaults__" -> {
                kwDefaults = null;
                return PyNone.INSTANCE;
            }
            // Deleting `__doc__` clears the slot and the read answers None afterwards; `__code__`,
            // `__name__`, `__qualname__`, `__type_params__` and `__dict__` refuse the delete in the
            // same words their setters use for the null.
            case "__doc__" -> {
                doc = PyNone.INSTANCE;
                return PyNone.INSTANCE;
            }
            case "__name__" -> throw Slots.typeError("__name__ must be set to a string object");
            case "__qualname__" ->
                    throw Slots.typeError("__qualname__ must be set to a string object");
            case "__code__" -> throw Slots.typeError("__code__ must be set to a code object");
            case "__type_params__" ->
                    throw Slots.typeError("__type_params__ must be set to a tuple");
            case "__dict__" ->
                    throw Slots.typeError(
                            "__dict__ must be set to a dictionary, not a 'NoneType'");
            case "__globals__", "__builtins__", "__closure__" ->
                    throw Slots.attributeError("readonly attribute");
            default -> {
                return super.delAttr(attribute);
            }
        }
    }

    private PyDict attributes() {
        if (attributes == null) {
            attributes = PyDict.empty();
        }
        return attributes;
    }

    /**
     * {@code f.__annotations__}: the annotate function run at {@code Format.VALUE}, once.
     *
     * <p>A function the compiler attached no annotate function to has no annotations and answers a
     * fresh empty dictionary, which is also what a body with no annotations at all compiles to.
     */
    private PyDict annotations() {
        if (annotations == null) {
            PyObject computed = annotate == null
                    ? PyDict.empty()
                    : annotate.call(new PyObject[] {PyInt.of(VALUE_FORMAT)}, null);
            if (!(computed instanceof PyDict dict)) {
                throw Slots.typeError(
                        "__annotate__ returned non-dict of type '%s'",
                        computed.getType().filedName());
            }
            annotations = dict;
        }
        return annotations;
    }

    /**
     * {@code annotationlib.Format.VALUE}, the format {@code __annotations__} asks an annotate function
     * for. The compiler's own guard refuses every number above {@code
     * VALUE_WITH_FAKE_GLOBALS} with {@code NotImplementedError}, so this is the only one the runtime
     * ever spells itself.
     */
    static final int VALUE_FORMAT = 1;

    @Override
    public String repr() {
        return "<function " + qualName.str() + ">";
    }
}
