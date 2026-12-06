package org.python.core;

/**
 * {@code _pickle}: the seat the accelerator fills, answered here by the reference's own engine.
 *
 * <p>CPython's {@code _pickle} is a C state machine. The same protocol is also written in Python in
 * {@code Lib/pickle.py}, and {@code pickle.py} itself is the reference file: it defines {@code _Pickler}
 * and {@code _Unpickler}, and its last statement swaps in the accelerator's classes when one exists.
 * This module hands back those classes — the same objects, not a second implementation — so the bytes
 * on the wire, the memo, the framing and the reducers are the reference's rather than an imitation.
 *
 * <p>What is <em>not</em> here is the C lay-out, and the tests that ask for it are the price of that:
 * {@code Pickler} stays the engine's own class, so the C-only pickler contract tests skip themselves the
 * way they do for any Python engine; the unpickling half is restated by the subclass in {@link #FACADE},
 * which also reads the memo through a proxy, so a truncated stream raises {@code UnpicklingError} and
 * {@code unpickler.memo} has the C shape. The bytes, framing and reducers remain the reference's, and an
 * out-of-band buffer read back is still the raw buffer rather than a {@code PickleBuffer}. What remains
 * is named in {@code PLAN-progress.md} with the counts it costs; {@code PickleBuffer} itself is the one
 * piece written in Java, because this runtime's buffer protocol reads Java classes rather than a
 * Python-level {@code __buffer__}.
 *
 * <p>Built on first import: {@code pickle} imports it from module scope, and the delegation below can
 * only answer once {@code pickle} is far enough through its own body to have defined the names.
 */
final class PickleModule {

    /**
     * The names {@code _pickle} answers with the engine's, and the member each one is read from.
     *
     * <p>Only the names that may be read before the engine has finished executing are listed here:
     * the classes and the exceptions are defined early enough in {@code pickle.py}'s body, while the
     * four functions are filed eagerly by {@link #install()} (see {@link #forwarded}) so that
     * {@code pickle}'s own {@code from _pickle import dump, ...} gets a native function that does not
     * bind when it is reachable through an instance — a plain Python function would, turning
     * {@code self.dump(obj, file, proto)} into a four-argument call.
     */
    private static final String[][] DELEGATED = {
        {"Pickler", "_Pickler"},
        {"PickleError", "PickleError"},
        {"PicklingError", "PicklingError"},
        {"UnpicklingError", "UnpicklingError"},
        {"HIGHEST_PROTOCOL", "HIGHEST_PROTOCOL"},
    };

    /** The module-level functions, paired with the engine spelling each one forwards to. */
    private static final String[][] FORWARDED = {
        {"dump", "_dump"},
        {"dumps", "_dumps"},
        {"load", "_facade_load"},
        {"loads", "_facade_loads"},
    };

    /**
     * The one class this module defines itself, and the two helpers its {@code load} functions call.
     *
     * <p>The unpickling half is where the C engine's contract is visible from Python: a truncated or
     * corrupt stream is an {@code UnpicklingError} there, while the engine this module delegates to
     * lets the exception its own stack operations raised escape — {@code IndexError} for an empty
     * stack, {@code EOFError} for a cut-off read, {@code struct.error} for a short length prefix. The
     * subclass restates the C contract at the one boundary the tests read, leaving {@code pickle}'s
     * private {@code _Unpickler} untouched so the pure-Python tests keep seeing their own errors.
     */
    private static final String FACADE = String.join("\n",
            "from pickle import _Unpickler as _EngineUnpickler",
            "from pickle import UnpicklingError as _UnpicklingError",
            "import io as _io",
            "import struct as _struct",
            "",
            "# The memo is a dict in the Python engine and an opaque proxy in C. The proxy forwards the",
            "# handful of operations the engine and callers use, so the engine can keep its own storage",
            "# while `unpickler.memo.copy()` answers a real dict as the C test expects.",
            "class _MemoProxy:",
            "    __slots__ = ('memo',)",
            "    def __init__(self, memo):",
            "        object.__setattr__(self, 'memo', memo)",
            "    def copy(self): return self.memo.copy()",
            "    def __len__(self): return len(self.memo)",
            "    def __iter__(self): return iter(self.memo)",
            "    def __contains__(self, key): return key in self.memo",
            "    def __getitem__(self, key): return self.memo[key]",
            "    def __setitem__(self, key, value): self.memo[key] = value",
            "    def __delitem__(self, key): del self.memo[key]",
            "    def get(self, key, default=None): return self.memo.get(key, default)",
            "    def clear(self): self.memo.clear()",
            "    def __repr__(self): return repr(self.memo)",
            "",
            "class Unpickler(_EngineUnpickler):",
            "    def __init__(self, file, *, fix_imports=True, encoding='ASCII',",
            "                 errors='strict', buffers=None):",
            "        super().__init__(file, fix_imports=fix_imports, encoding=encoding,",
            "                         errors=errors, buffers=buffers)",
            "        # The engine reads payloads through the file's own read/readline and",
            "        # never checks that a read delivered the count it asked for, so a cut",
            "        # stream reaches STOP's absence instead of the C engine's truncation",
            "        # error. These wrappers remember a short payload read, which is exactly",
            "        # what C calls 'pickle data was truncated'. The dispatch loop's own",
            "        # one-byte opcode read is left alone on purpose: an empty answer there",
            "        # is the clean end of the stream, and C raises EOFError for it.",
            "        file_read = self._file_read",
            "        file_readline = self._file_readline",
            "        self._short = False",
            "",
            "        def tracking_read(n):",
            "            data = file_read(n)",
            "            if n > 1 and len(data) < n:",
            "                self._short = True",
            "            return data",
            "",
            "        def tracking_readline():",
            "            data = file_readline()",
            "            if data[-1:] != b'\\n':",
            "                self._short = True",
            "            return data",
            "",
            "        self._file_read = tracking_read",
            "        self._file_readline = tracking_readline",
            "",
            "    @property",
            "    def memo(self): return _MemoProxy(self.__dict__['_memo'])",
            "    @memo.setter",
            "    def memo(self, value):",
            "        if isinstance(value, _MemoProxy):",
            "            self.__dict__['_memo'] = value.memo",
            "        elif isinstance(value, dict):",
            "            for key in value:",
            "                if not isinstance(key, int):",
            "                    raise ValueError(\"memo key must be integers\")",
            "                if key < 0:",
            "                    raise ValueError(\"memo key must be positive integers.\")",
            "            self.__dict__['_memo'] = value",
            "        else:",
            "            raise TypeError(\"must be an UnpicklerMemoProxy\")",
            "    @memo.deleter",
            "    def memo(self): raise TypeError(\"attribute deletion is not supported\")",
            "",
            "    def load_global(self):",
            "        # C reports an empty module or name on the GLOBAL opcode as a cut",
            "        # stream, where the Python engine goes on to __import__('') or",
            "        # getattr(module, '') and raises ValueError or AttributeError. The",
            "        # decoding is the engine's, so a non-UTF-8 operand still raises",
            "        # UnicodeDecodeError exactly as it does there.",
            "        module = self.readline()[:-1].decode('utf-8')",
            "        name = self.readline()[:-1].decode('utf-8')",
            "        if not module or not name:",
            "            raise _UnpicklingError('pickle data was truncated')",
            "        self.append(self.find_class(module, name))",
            "",
            "    # The engine dispatches GLOBAL straight to the function it captured at class",
            "    # creation, so overriding alone would not be reached; re-point that one entry.",
            "    dispatch = dict(_EngineUnpickler.dispatch)",
            "    dispatch[b'c'[0]] = load_global",
            "",
            "    def load(self):",
            "        self._short = False",
            "        try:",
            "            return super().load()",
            "        except _UnpicklingError:",
            "            raise",
            "        except (IndexError, _struct.error) as exc:",
            "            raise _UnpicklingError(str(exc)) from None",
            "        except Exception:",
            "            # Any failure on a stream already seen to be cut is the C engine's",
            "            # truncation error, whatever the Python engine happened to raise.",
            "            if self._short:",
            "                raise _UnpicklingError('pickle data was truncated') from None",
            "            raise",
            "",
            "def _facade_load(file, fix_imports=True, encoding='ASCII',",
            "                 errors='strict', buffers=None):",
            "    return Unpickler(file, fix_imports=fix_imports, encoding=encoding,",
            "                     errors=errors, buffers=buffers).load()",
            "",
            "def _facade_loads(s, fix_imports=True, encoding='ASCII',",
            "                  errors='strict', buffers=None):",
            "    return Unpickler(_io.BytesIO(s), fix_imports=fix_imports,",
            "                     encoding=encoding, errors=errors,",
            "                     buffers=buffers).load()",
            "",
            "# The C engine refuses a second dump/load on an object already busy with one; the Python",
            "# engine it delegates to has no such guard. These wrappers put the guard back on the",
            "# engine's own classes, without changing their identity, so the C-only contract tests",
            "# still skip themselves while the reentrancy tests see the reference's RuntimeError.",
            "def _install_guards():",
            "    import pickle as _engine",
            "    pickler = _engine._Pickler",
            "    if getattr(pickler, '_jy3_guarded', False):",
            "        return",
            "    orig_dump = pickler.dump",
            "    orig_pinit = pickler.__init__",
            "",
            "    def dump(self, obj):",
            "        if getattr(self, '_busy', False):",
            "            raise RuntimeError('Pickler objects cannot be pickled concurrently')",
            "        self._busy = True",
            "        try:",
            "            return orig_dump(self, obj)",
            "        finally:",
            "            self._busy = False",
            "",
            "    # The C type spells all four arguments positional-or-keyword, and `inspect.signature`",
            "    # reads this wrapper's own parameter list, so restate that list rather than `*args`.",
            "    def pickler_init(self, file, protocol=None, fix_imports=True, buffer_callback=None):",
            "        if getattr(self, '_busy', False):",
            "            raise RuntimeError('Pickler objects cannot be initialized concurrently')",
            "        orig_pinit(self, file, protocol, fix_imports=fix_imports,",
            "                   buffer_callback=buffer_callback)",
            "",
            "    pickler.dump = dump",
            "    pickler.__init__ = pickler_init",
            "    pickler._jy3_guarded = True",
            "",
            "    unpickler = _engine._Unpickler",
            "    orig_load = unpickler.load",
            "    orig_uinit = unpickler.__init__",
            "",
            "    def load(self):",
            "        if getattr(self, '_busy', False):",
            "            raise RuntimeError('Unpickler objects cannot be loaded concurrently')",
            "        self._busy = True",
            "        try:",
            "            return orig_load(self)",
            "        finally:",
            "            self._busy = False",
            "",
            "    def unpickler_init(self, *args, **kwargs):",
            "        if getattr(self, '_busy', False):",
            "            raise RuntimeError('Unpickler objects cannot be initialized concurrently')",
            "        orig_uinit(self, *args, **kwargs)",
            "",
            "    unpickler.load = load",
            "    unpickler.__init__ = unpickler_init",
            "",
            "_install_guards()",
            "");

    private static PyModule module;

    /** Whether {@link #buildFacade()} has run; the source is executed at most once. */
    private static boolean facadeBuilt;

    private PickleModule() {
    }

    /** The module, built on first import. Synchronized because two frames may import it in one process. */
    static synchronized PyModule install() {
        if (module != null) {
            return module;
        }
        if (!PyRuntime.hasSourceCompiler()) {
            throw Slots.notImplemented("_pickle needs a compiler (setSourceCompiler)");
        }
        PyModule built = PyRuntime.namespace(new PyModule("_pickle"));
        PyRuntime.markBuiltIn(built, "_pickle");
        built.set("PickleBuffer", PyType.PICKLE_BUFFER);
        for (String[] entry : FORWARDED) {
            built.set(entry[0], forwarded(entry[1]));
        }
        built.set("__getattr__", new PyNativeFunction("__getattr__", PickleModule::delegated)
                .documented("Deferred lookup of the reference engine's names."));
        PyRuntime.registerBuiltInModule("_pickle", built);
        module = built;
        return built;
    }

    /**
     * Build this module's own unpickler class, once, the first time something asks for it.
     *
     * <p>It cannot be built during {@link #install()}: {@code pickle} imports {@code _pickle} at its
     * top (for {@code PickleBuffer}) and again at its bottom (for the classes), and the source below
     * needs {@code pickle._Unpickler}, which exists only after the first import has returned. So the
     * build is deferred to the first attribute that needs it, by which time the engine's class is
     * defined.
     */
    private static void buildFacade() {
        if (facadeBuilt) {
            return;
        }
        facadeBuilt = true;
        PyRuntime.runIn(PyRuntime.compileSource(FACADE, "<_pickle>"),
                module.dictionary(), module.dictionary());
    }

    /**
     * One function of the module, forwarding its arguments to the engine's own private spelling.
     *
     * <p>The body resolves the engine at call time rather than at install time: {@code pickle} imports
     * this module from its own module scope, so the engine's module object exists but is only partly
     * executed when {@link #install()} runs. {@code _dump} and its three companions are defined above
     * that import, so resolving them lazily costs nothing and removes the ordering question.
     */
    private static PyNativeFunction forwarded(String member) {
        return new PyNativeFunction(member, (args, keywordNames) -> {
            // The `_facade_*` helpers live in this module; the rest are the engine's own spellings.
            PyObject target = member.startsWith("_facade_")
                    ? selfMember(member)
                    : Slots.getAttr(PyRuntime.importModule("pickle"), member);
            return Slots.call(target, args, keywordTuple(keywordNames));
        }).documented("Delegates to the reference pickle engine.");
    }

    /** A name this module defines in its own source, built on first use. */
    private static PyObject selfMember(String name) {
        buildFacade();
        PyObject value = module.dictionary().get(PyStr.interned(name));
        if (value == null) {
            throw Slots.attributeError("module '_pickle' has no attribute '%s'", name);
        }
        return value;
    }

    /** The keyword names a native body receives, as the tuple {@link Slots#call} takes. */
    static PyTuple keywordTuple(String[] names) {
        if (names == null || names.length == 0) {
            return null;
        }
        PyObject[] spellings = new PyObject[names.length];
        for (int i = 0; i < names.length; i++) {
            spellings[i] = PyStr.interned(names[i]);
        }
        return PyTuple.of(spellings);
    }

    /**
     * Answer one delegated name, and keep it so the next read does not come back through here.
     *
     * <p>Only the name that was asked for is looked up: the engine's classes are not copied over
     * eagerly, because {@code pickle} is still being executed when this module is first imported and
     * its later half has not defined them yet.
     */
    private static PyObject delegated(PyObject[] args, String[] keywordNames) {
        Arguments.exactlyOne("__getattr__", args, keywordNames);
        if (!(args[0] instanceof PyStr asked)) {
            throw Slots.typeError("attribute name must be string, not '%s'",
                    args[0].getType().filedName());
        }
        String name = asked.getValue();
        if (name.equals("Unpickler") || name.startsWith("_facade_")) {
            return selfMember(name);
        }
        if (name.equals("Pickler")) {
            // Building the facade is also what installs the reentrancy guards on the engine's
            // classes; the pickler is the engine's own class, so nothing else would trigger it.
            buildFacade();
        }
        String member = null;
        for (String[] entry : DELEGATED) {
            if (entry[0].equals(name)) {
                member = entry[1];
                break;
            }
        }
        if (member == null) {
            throw Slots.attributeError("module '_pickle' has no attribute '%s'", name);
        }
        PyObject engine = PyRuntime.importModule("pickle");
        PyObject value = Slots.getAttr(engine, member);
        module.set(name, value);
        return value;
    }
}
