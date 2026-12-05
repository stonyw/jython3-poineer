package org.python.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@code SourceFileLoader}: the loader {@link PathFinder} hands back for a {@code .py} file.
 *
 * <p>It is the part of the import system a script can see. {@code module.__loader__} is one of these,
 * and its methods are the protocol the import system itself calls: {@code create_module} builds the
 * module, {@code exec_module} runs it, and {@code get_filename}/{@code is_package}/{@code get_source}
 * answer what a reader asks about the file behind it.
 *
 * <p>Compilation is not this class's: {@link PyRuntime#compileSource} hands the source to whatever
 * front end the build installed, which keeps design D2's direction — this module does not depend on
 * {@code front-cpython314}.
 */
public final class PySourceFileLoader extends PyObject {

    private static final PyStr NAME = PyStr.interned("name");
    private static final PyStr PATH = PyStr.interned("path");

    private static final Members METHODS = Members.of(PyType.SOURCE_FILE_LOADER)
            .add("get_filename", "Return the path to the source file as found by the finder.",
                    PySourceFileLoader::getFilename)
            .add("is_package", "Return True if the module is a package.",
                    PySourceFileLoader::isPackage)
            .add("create_module", "Create a module from a spec, or None to let the import system.",
                    PySourceFileLoader::createModule)
            .add("exec_module", "Execute the module's code in the module's namespace.",
                    PySourceFileLoader::execModule)
            .add("load_module", "Load a module by name, the way the old import protocol did.",
                    PySourceFileLoader::loadModule)
            .add("get_source", "Return the text of the source file.",
                    PySourceFileLoader::getSource)
            .add("get_code", "Compile the source file and return its code object.",
                    PySourceFileLoader::getCode)
            .add("get_data", "Return the file's bytes, which is what a cache writer is handed.",
                    PySourceFileLoader::getData)
            .add("source_to_code", "Compile source bytes or text into a code object.",
                    PySourceFileLoader::sourceToCode)
            .add("path_stats", "Return the mtime and size a timestamp cache compares.",
                    PySourceFileLoader::pathStats)
            .add("get_resource_reader", "Return a reader for the package's resources.",
                    PySourceFileLoader::getResourceReader);

    private final PyDict dictionary;

    /**
     * Compiled source by path, so a file imported twice is compiled once.
     *
     * <p>This is the whole of the cache: an entry is reused only while the file's modification time
     * and size are unchanged, and nothing is written beside the source. A disk cache under a
     * Jython-style name is the named follow-up in {@code PLAN.md}; until then this map is what keeps a
     * second import from re-reading the front end's work.
     */
    private static final Map<String, Compiled> COMPILED = new ConcurrentHashMap<>();

    /** One cache entry: the two file facts it is keyed on, and the code they produced. */
    private record Compiled(long modified, long size, PyCode code) {
    }

    PySourceFileLoader(String fullname, String path) {
        super(PyType.SOURCE_FILE_LOADER);
        this.dictionary = PyDict.empty();
        dictionary.put(NAME, PyStr.of(fullname));
        dictionary.put(PATH, PyStr.of(path));
    }

    /** {@code SourceFileLoader(fullname, path)}; the errors name the base class, as 3.14's do. */
    static PySourceFileLoader called(PyObject[] args, String[] kwNames) {
        int keywords = kwNames == null ? 0 : kwNames.length;
        int positional = args.length - keywords;
        if (positional > 2) {
            throw Slots.typeError(
                    "FileLoader.__init__() takes 3 positional arguments but %d were given",
                    positional + 1);
        }
        PyObject[] values = ImportArguments.bind(
                "FileLoader.__init__", args, kwNames, new String[] {"fullname", "path"}, 2);
        return new PySourceFileLoader(Slots.str(values[0]), Slots.str(values[1]));
    }

    // --- the protocol the import system calls --------------------------------------------

    private static PyObject createModule(PyObject self, PyObject[] args, String[] kwNames) {
        ImportArguments.bind(
                "SourceFileLoader.create_module", args, kwNames, new String[] {"spec"}, 1);
        // The import system builds the module when a loader has nothing special to say.
        return PyNone.INSTANCE;
    }

    private static PyObject execModule(PyObject self, PyObject[] args, String[] kwNames) {
        ImportArguments.bind(
                "SourceFileLoader.exec_module", args, kwNames, new String[] {"module"}, 1);
        PySourceFileLoader loader = (PySourceFileLoader) self;
        PyObject module = args[0];
        PyObject name = Slots.getAttr(module, "__name__");
        PyCode code = loader.codeFor(name);
        PyRuntime.exec(code, (PyModule) module, null);
        // `sysconfig` ships with the reference installation's absolute install-scheme paths; they are
        // made relative to this runtime's prefix before anyone can ask for a path (see
        // `SysconfigModule.relocateInstallSchemes`).
        if (name instanceof PyStr text && text.getValue().equals("sysconfig")) {
            PyObject namespace = Slots.getAttr(module, "__dict__");
            if (namespace instanceof PyDict dict) {
                SysconfigModule.relocateInstallSchemes(dict);
            }
        }
        return PyNone.INSTANCE;
    }

    private static PyObject loadModule(PyObject self, PyObject[] args, String[] kwNames) {
        ImportArguments.bind(
                "SourceFileLoader.load_module", args, kwNames, new String[] {"fullname"}, 1);
        PySourceFileLoader loader = (PySourceFileLoader) self;
        loader.checkName(args[0]);
        return PyRuntime.importModule(Slots.str(args[0]));
    }

    // --- reading the file ----------------------------------------------------------------

    private static PyObject getFilename(PyObject self, PyObject[] args, String[] kwNames) {
        ImportArguments.bind(
                "SourceFileLoader.get_filename", args, kwNames, new String[] {"fullname"}, 1);
        PySourceFileLoader loader = (PySourceFileLoader) self;
        loader.checkName(args[0]);
        return loader.dictionary.get(PATH);
    }

    private static PyObject isPackage(PyObject self, PyObject[] args, String[] kwNames) {
        ImportArguments.bind(
                "SourceFileLoader.is_package", args, kwNames, new String[] {"fullname"}, 1);
        PySourceFileLoader loader = (PySourceFileLoader) self;
        loader.checkName(args[0]);
        String path = loader.path();
        int slash = path.lastIndexOf('/');
        String base = path.substring(slash + 1);
        // The reference also requires that the module's own tail is not `__init__`: asking whether
        // `package.__init__` is a package must answer False, or a loader that is asked for the
        // package's `__init__` looks like the directory it came from and its caller recurses forever.
        String fullname = Slots.str(args[0]);
        int dot = fullname.lastIndexOf('.');
        String tail = dot < 0 ? fullname : fullname.substring(dot + 1);
        return PyBool.of(base.startsWith("__init__.") && !tail.equals("__init__"));
    }

    private static PyObject getSource(PyObject self, PyObject[] args, String[] kwNames) {
        ImportArguments.bind(
                "SourceFileLoader.get_source", args, kwNames, new String[] {"fullname"}, 1);
        PySourceFileLoader loader = (PySourceFileLoader) self;
        loader.checkName(args[0]);
        String source = loader.source();
        return source == null ? PyNone.INSTANCE : PyStr.of(source);
    }

    private static PyObject getCode(PyObject self, PyObject[] args, String[] kwNames) {
        ImportArguments.bind(
                "SourceFileLoader.get_code", args, kwNames, new String[] {"fullname"}, 1);
        // A front end's code object implements PyCode and is a PyObject, which is the same assumption
        // `PyFunction.__code__` makes when it hands one to a program.
        return (PyObject) ((PySourceFileLoader) self).codeFor(args[0]);
    }

    /**
     * {@code get_data(path)}: the file's bytes, which is what {@code py_compile} hands to
     * {@code source_to_code} and later hashes.
     */
    private static PyObject getData(PyObject self, PyObject[] args, String[] kwNames) {
        ImportArguments.bind(
                "SourceFileLoader.get_data", args, kwNames, new String[] {"path"}, 1);
        String path = ImportlibExternal.pathString(args[0]);
        try {
            // A relative name is relative to the runtime's working directory, which `os.chdir` moves;
            // the JVM's own directory never moves, so `Path.of` alone would look in the wrong place.
            return PyBytes.of(Files.readAllBytes(PosixModule.resolve(path)));
        } catch (NoSuchFileException missing) {
            // `_io.open_code` reports a missing file as ENOENT, which is what `py_compile` turns into
            // its "can't open file" report.
            throw PyRaise.of(PyOSError.create(
                    ExceptionTypes.FILE_NOT_FOUND_ERROR,
                    new PyObject[] {
                        PyInt.of(2), PyStr.of("No such file or directory"), PyStr.of(path)
                    }));
        } catch (IOException unreadable) {
            throw Slots.osError(
                    "%s", unreadable.getMessage() == null ? path : unreadable.getMessage());
        }
    }

    /**
     * {@code source_to_code(data, path, *, _optimize=-1)}.
     *
     * <p>{@code data} may be text or bytes, as {@code compile} allows; bytes keep their PEP 263
     * declaration because the reference passes them to {@code compile()} undecoded. {@code _optimize}
     * is accepted and ignored: this runtime compiles at the one level {@code sys.flags.optimize}
     * reports, and {@link PyRuntime#compileSource} has no other.
     */
    private static PyObject sourceToCode(PyObject self, PyObject[] args, String[] kwNames) {
        PyObject[] values = Arguments.unpackKeywords(
                "SourceLoader.source_to_code", args, kwNames,
                new String[] {"data", "path", "_optimize"}, 2, 2);
        String path = ImportlibExternal.pathString(values[1]);
        if (values[0] instanceof PyStr text) {
            return (PyObject) PyRuntime.compileSource(text.getValue(), path);
        }
        if (values[0] instanceof PyBytes || values[0] instanceof PyByteArray
                || values[0] instanceof PyMemoryView) {
            // `source_to_code` hands bytes straight to compile(), so a PEP 263 declaration and a
            // BOM are still visible to the lexer.
            return (PyObject) PyRuntime.compileBytesUnit(
                    PyMemoryView.bufferOctets(values[0]), path, "exec", 0, -1, -1);
        }
        throw Slots.typeError("compile() arg 1 must be a string, bytes or AST object");
    }

    /** {@code path_stats(path)}: the two fields timestamp invalidation compares. */
    private static PyObject pathStats(PyObject self, PyObject[] args, String[] kwNames) {
        ImportArguments.bind(
                "SourceFileLoader.path_stats", args, kwNames, new String[] {"path"}, 1);
        String path = ImportlibExternal.pathString(args[0]);
        try {
            Path statPath = PosixModule.resolve(path);
            Instant modified = Files.getLastModifiedTime(statPath).toInstant();
            PyDict stats = PyDict.empty();
            stats.put(PyStr.interned("mtime"),
                    PyFloat.of(modified.getEpochSecond() + modified.getNano() / 1_000_000_000.0));
            stats.put(PyStr.interned("size"), PyInt.of(Files.size(statPath)));
            return stats;
        } catch (IOException unreadable) {
            throw Slots.osError(
                    "%s", unreadable.getMessage() == null ? path : unreadable.getMessage());
        }
    }

    /** {@code get_resource_reader(fullname)}: the reference's lazy import of {@code FileReader}. */
    private static PyObject getResourceReader(PyObject self, PyObject[] args, String[] kwNames) {
        ImportArguments.bind("SourceFileLoader.get_resource_reader", args, kwNames,
                new String[] {"fullname"}, 1);
        return ImportlibExternal.reader("FileReader", self);
    }

    // --- underneath ----------------------------------------------------------------------

    /** {@code _check_name}: a loader only loads the module it was made for. */
    private void checkName(PyObject fullname) {
        String given = fullname instanceof PyStr text ? text.getValue() : Slots.str(fullname);
        String own = ((PyStr) dictionary.get(NAME)).getValue();
        if (!own.equals(given)) {
            throw Slots.importError("loader for %s cannot handle %s", own, given);
        }
    }

    private PyCode codeFor(PyObject fullname) {
        checkName(fullname);
        String path = path();
        Path file = Path.of(path);
        long size;
        long modified;
        try {
            Instant stamp = Files.getLastModifiedTime(file).toInstant();
            modified = stamp.getEpochSecond() * 1_000_000_000L + stamp.getNano();
            size = Files.size(file);
        } catch (IOException missing) {
            throw Slots.importError("cannot read %s", path);
        }
        Compiled cached = COMPILED.get(path);
        if (cached != null && cached.modified() == modified && cached.size() == size) {
            return cached.code();
        }
        byte[] source;
        try {
            source = Files.readAllBytes(file);
        } catch (IOException missing) {
            throw Slots.importError("cannot read %s", path);
        }
        // The file's own declaration picks the codec; reading it as UTF-8 here would lose it.
        PyCode code = PyRuntime.compileBytesUnit(source, path, "exec", 0, -1, -1);
        COMPILED.put(path, new Compiled(modified, size, code));
        return code;
    }

    private String source() {
        try {
            return Files.readString(Path.of(path()), StandardCharsets.UTF_8);
        } catch (IOException missing) {
            return null;
        }
    }

    private String path() {
        return ((PyStr) dictionary.get(PATH)).getValue();
    }

    // --- attributes ----------------------------------------------------------------------

    @Override
    public PyObject getAttr(String attribute) {
        if (attribute.equals("__dict__")) {
            return dictionary;
        }
        PyObject value = dictionary.get(PyStr.interned(attribute));
        return value != null ? value : Members.find(this, attribute);
    }

    @Override
    public PyObject setAttr(String attribute, PyObject value) {
        dictionary.put(PyStr.interned(attribute), value);
        return PyNone.INSTANCE;
    }

    @Override
    public PyObject delAttr(String attribute) {
        return dictionary.remove(PyStr.interned(attribute)) == null
                ? Slots.DECLINED
                : PyNone.INSTANCE;
    }

    @Override
    public PyDict attributeStore() {
        return dictionary;
    }
}
