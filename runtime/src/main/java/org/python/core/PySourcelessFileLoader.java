package org.python.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;

/**
 * {@code SourcelessFileLoader}: the loader the reference gives a {@code .pyc} that has no source
 * beside it.
 *
 * <p>This runtime compiles source and keeps code in its own form, so a CPython bytecode cache is
 * something it can name but not run. A cache this runtime wrote itself is read back and executed — the
 * payload is {@link CodeCacheFormat}'s, not CPython's marshal stream — while a {@code .pyc} from the
 * reference interpreter is refused by name with an {@link ImportError} that says why. That refusal is
 * the deliberate behaviour of design D2, not an accident of a missing file. The spec, the filename, the
 * file's bytes and the directory it would search are answered exactly as the reference answers them.
 */
public final class PySourcelessFileLoader extends PyObject {

    private static final PyStr NAME = PyStr.interned("name");
    private static final PyStr PATH = PyStr.interned("path");

    private static final Members METHODS = Members.of(PyType.SOURCELESS_FILE_LOADER)
            .add("get_filename", "Return the path to the bytecode file as found by the finder.",
                    PySourcelessFileLoader::getFilename)
            .add("is_package", "Return True if the module is a package.",
                    PySourcelessFileLoader::isPackage)
            .add("create_module", "Create a module from a spec, or None to let the import system.",
                    PySourcelessFileLoader::createModule)
            .add("exec_module", "Execute the module's code in the module's namespace.",
                    PySourcelessFileLoader::execModule)
            .add("load_module", "Load a module by name, the way the old import protocol did.",
                    PySourcelessFileLoader::loadModule)
            .add("get_source", "Return None: a sourceless module has no source.",
                    PySourcelessFileLoader::getSource)
            .add("get_code", "Return the code object a cache written by this runtime carries.",
                    PySourcelessFileLoader::getCode)
            .add("get_data", "Return the file's bytes.", PySourcelessFileLoader::getData)
            .add("path_stats", "Return the mtime and size a cache compares.",
                    PySourcelessFileLoader::pathStats)
            .add("get_resource_reader", "Return a reader for the package's resources.",
                    PySourcelessFileLoader::getResourceReader);

    private final PyDict dictionary;

    PySourcelessFileLoader(String fullname, String path) {
        super(PyType.SOURCELESS_FILE_LOADER);
        this.dictionary = PyDict.empty();
        dictionary.put(NAME, PyStr.of(fullname));
        dictionary.put(PATH, PyStr.of(path));
    }

    /** {@code SourcelessFileLoader(fullname, path)}; the errors name the base class, as 3.14's do. */
    static PySourcelessFileLoader called(PyObject[] args, String[] kwNames) {
        int keywords = kwNames == null ? 0 : kwNames.length;
        int positional = args.length - keywords;
        if (positional > 2) {
            throw Slots.typeError(
                    "FileLoader.__init__() takes 3 positional arguments but %d were given",
                    positional + 1);
        }
        PyObject[] values = ImportArguments.bind(
                "FileLoader.__init__", args, kwNames, new String[] {"fullname", "path"}, 2);
        return new PySourcelessFileLoader(Slots.str(values[0]), Slots.str(values[1]));
    }

    // --- the protocol the import system calls --------------------------------------------

    private static PyObject createModule(PyObject self, PyObject[] args, String[] kwNames) {
        ImportArguments.bind(
                "SourcelessFileLoader.create_module", args, kwNames, new String[] {"spec"}, 1);
        return PyNone.INSTANCE;
    }

    private static PyObject execModule(PyObject self, PyObject[] args, String[] kwNames) {
        ImportArguments.bind(
                "SourcelessFileLoader.exec_module", args, kwNames, new String[] {"module"}, 1);
        PySourcelessFileLoader loader = (PySourcelessFileLoader) self;
        PyObject module = args[0];
        PyObject name = Slots.getAttr(module, "__name__");
        PyCode code = loader.code(Slots.str(name));
        PyRuntime.exec(code, (PyModule) module, null);
        return PyNone.INSTANCE;
    }

    private static PyObject loadModule(PyObject self, PyObject[] args, String[] kwNames) {
        ImportArguments.bind(
                "SourcelessFileLoader.load_module", args, kwNames, new String[] {"fullname"}, 1);
        PySourcelessFileLoader loader = (PySourcelessFileLoader) self;
        loader.checkName(args[0]);
        return PyRuntime.importModule(Slots.str(args[0]));
    }

    // --- what a reader asks ---------------------------------------------------------------

    private static PyObject getFilename(PyObject self, PyObject[] args, String[] kwNames) {
        ImportArguments.bind(
                "SourcelessFileLoader.get_filename", args, kwNames, new String[] {"fullname"}, 1);
        PySourcelessFileLoader loader = (PySourcelessFileLoader) self;
        loader.checkName(args[0]);
        return loader.dictionary.get(PATH);
    }

    private static PyObject isPackage(PyObject self, PyObject[] args, String[] kwNames) {
        ImportArguments.bind(
                "SourcelessFileLoader.is_package", args, kwNames, new String[] {"fullname"}, 1);
        PySourcelessFileLoader loader = (PySourcelessFileLoader) self;
        loader.checkName(args[0]);
        String path = loader.path();
        int slash = path.lastIndexOf('/');
        return PyBool.of(path.substring(slash + 1).startsWith("__init__."));
    }

    private static PyObject getSource(PyObject self, PyObject[] args, String[] kwNames) {
        ImportArguments.bind(
                "SourcelessFileLoader.get_source", args, kwNames, new String[] {"fullname"}, 1);
        ((PySourcelessFileLoader) self).checkName(args[0]);
        return PyNone.INSTANCE;
    }

    private static PyObject getCode(PyObject self, PyObject[] args, String[] kwNames) {
        ImportArguments.bind(
                "SourcelessFileLoader.get_code", args, kwNames, new String[] {"fullname"}, 1);
        PySourcelessFileLoader loader = (PySourcelessFileLoader) self;
        loader.checkName(args[0]);
        return (PyObject) loader.code(Slots.str(args[0]));
    }

    private static PyObject getData(PyObject self, PyObject[] args, String[] kwNames) {
        ImportArguments.bind(
                "SourcelessFileLoader.get_data", args, kwNames, new String[] {"path"}, 1);
        String path = ImportlibExternal.pathString(args[0]);
        try {
            return PyBytes.of(Files.readAllBytes(Path.of(path)));
        } catch (NoSuchFileException missing) {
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

    private static PyObject pathStats(PyObject self, PyObject[] args, String[] kwNames) {
        ImportArguments.bind(
                "SourcelessFileLoader.path_stats", args, kwNames, new String[] {"path"}, 1);
        String path = ImportlibExternal.pathString(args[0]);
        try {
            Instant modified = Files.getLastModifiedTime(Path.of(path)).toInstant();
            PyDict stats = PyDict.empty();
            stats.put(PyStr.interned("mtime"),
                    PyFloat.of(modified.getEpochSecond() + modified.getNano() / 1_000_000_000.0));
            stats.put(PyStr.interned("size"), PyInt.of(Files.size(Path.of(path))));
            return stats;
        } catch (IOException unreadable) {
            throw Slots.osError(
                    "%s", unreadable.getMessage() == null ? path : unreadable.getMessage());
        }
    }

    /** {@code get_resource_reader(fullname)}: the reference's lazy import of {@code FileReader}. */
    private static PyObject getResourceReader(PyObject self, PyObject[] args, String[] kwNames) {
        ImportArguments.bind("SourcelessFileLoader.get_resource_reader", args, kwNames,
                new String[] {"fullname"}, 1);
        return ImportlibExternal.reader("FileReader", self);
    }

    // --- underneath ----------------------------------------------------------------------

    /** The size of the header {@code py_compile} writes: magic, flags, then two stamp fields. */
    private static final int HEADER_SIZE = 16;

    /**
     * Read and decode this loader's file.
     *
     * <p>The header is the reference's, so what decides whether a file is readable is the payload:
     * this runtime's own cache form decodes, and anything else — the marshal stream of a CPython
     * {@code .pyc} above all — is refused by name rather than ignored. A file carrying this runtime's
     * marker but cut short is refused with the damage named, so "somebody else's format" and "ours,
     * broken" do not collapse into one silent failure.
     */
    private PyCode code(String fullname) {
        byte[] data;
        try {
            data = Files.readAllBytes(Path.of(path()));
        } catch (IOException unreadable) {
            throw Slots.importError("cannot read %s", path());
        }
        if (data.length < HEADER_SIZE || !hasMagic(data)) {
            throw bytecodeRefused(path(), fullname);
        }
        PyCode decoded;
        try {
            decoded = PyRuntime.readCachePayload(
                    Arrays.copyOfRange(data, HEADER_SIZE, data.length));
        } catch (IllegalArgumentException broken) {
            throw Slots.importError(
                    "cannot read the bytecode cache '%s' for %s: %s",
                    path(), fullname, broken.getMessage());
        }
        if (decoded == null) {
            throw bytecodeRefused(path(), fullname);
        }
        return decoded;
    }

    private boolean hasMagic(byte[] data) {
        byte[] magic = ImportlibExternal.MAGIC_NUMBER;
        for (int i = 0; i < magic.length; i++) {
            if (data[i] != magic[i]) {
                return false;
            }
        }
        return true;
    }

    /** The refusal {@code get_code} and {@code exec_module} share for a file this runtime cannot read. */
    static PyRaise bytecodeRefused(String path, String fullname) {
        return Slots.importError(
                "cannot read CPython bytecode cache '%s' for %s: this runtime compiles source, "
                        + "not CPython .pyc files",
                path, fullname);
    }

    /** {@code _check_name}: a loader only loads the module it was made for. */
    private void checkName(PyObject fullname) {
        String given = fullname instanceof PyStr text ? text.getValue() : Slots.str(fullname);
        String own = ((PyStr) dictionary.get(NAME)).getValue();
        if (!own.equals(given)) {
            throw Slots.importError("loader for %s cannot handle %s", own, given);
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
