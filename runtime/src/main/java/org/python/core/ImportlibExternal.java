package org.python.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

/**
 * {@code importlib._bootstrap_external}: the part of the import machinery that names files.
 *
 * <p>This is a named approximation, not a port. The reference module is frozen bytecode built from
 * {@code Lib/importlib/_bootstrap_external.py}, and running that source would need {@code _imp},
 * {@code _io}, {@code _warnings} and the frozen-module bootstrap before this runtime's own importer
 * could exist — a replacement rather than a slice. What is here is the surface {@code py_compile}
 * and {@code importlib.util} actually read: the magic number, the two {@code .pyc} header writers,
 * the two path functions that name a cache file, and the three small helpers around them.
 *
 * <p>{@code _code_to_timestamp_pyc} and {@code _code_to_hash_pyc} glue a header to the code object's
 * payload. The header keeps the reference's layout and magic number; the payload is this runtime's own
 * {@link CodeCacheFormat}, so a {@code .pyc} written here is not a file the reference interpreter can
 * load or execute. Only {@code SourcelessFileLoader} on this side reads it back. A code object the
 * installed format cannot describe makes the writers refuse by name rather than write a header over
 * nothing.
 *
 * <p>Known gaps, all named: no {@code _classify_pyc} / {@code _validate_*_pyc} / {@code _fix_up_module}
 * / {@code _bless_my_loader}, and no {@code _get_supported_file_loaders}. {@code _LoaderBasics},
 * {@code FileLoader} and {@code SourceLoader} are assembled as heap types from the reference's bodies,
 * except that {@code SourceLoader.get_code} does not read or write a {@code .pyc} (this runtime has no
 * readable cache format yet). {@code debug_override} is honoured but does not warn, and
 * {@code _write_atomic} takes its permission from the process umask instead of the {@code mode}
 * argument, because this runtime has no {@code fchmod}.
 */
final class ImportlibExternal {

    /**
     * The four bytes every 3.14 {@code .pyc} begins with: {@code _imp.pyc_magic_number_token}
     * packed little-endian, with the {@code \r\n} that keeps a cache file from looking like text.
     */
    static final byte[] MAGIC_NUMBER = {0x2b, 0x0e, 0x0d, 0x0a};

    /** The reference's {@code path_sep} and {@code path_separators} on POSIX. */
    private static final String PATH_SEP = "/";

    private ImportlibExternal() {
    }

    static PyModule newModule() {
        PyModule module = new PyModule("importlib._bootstrap_external");
        module.set("__doc__", PyStr.of(
                "Access to the import machinery's file naming, as this runtime implements it."));
        module.set("__package__", PyStr.of("importlib"));
        // The reference publishes this frozen module under a name of its own, `_frozen_importlib_external`,
        // while `importlib._bootstrap_external` is the same module object and the name its own source
        // uses. The loader and spec say frozen rather than built-in for the same reason.
        module.set("__loader__", PyType.FROZEN_IMPORTER);
        module.set("__spec__", PyModuleSpec.frozen("_frozen_importlib_external"));
        module.set("MAGIC_NUMBER", PyBytes.of(MAGIC_NUMBER));
        module.set("_classify_pyc",
                new PyNativeFunction("_classify_pyc", ImportlibExternal::classifyPyc)
                        .documented(
                                "_classify_pyc(data, name, exc_details)\n"
                                        + "--\n"
                                        + "\n"
                                        + "Perform basic validity checking of a pyc header and return"
                                        + " the flags field."));
        module.set("path_sep", PyStr.of(PATH_SEP));
        module.set("path_separators", PyStr.of(PATH_SEP));

        PyList sources = PyList.of(PyStr.of(".py"));
        PyList bytecode = PyList.of(PyStr.of(".pyc"));
        PyList extensions = PyList.empty();
        module.set("SOURCE_SUFFIXES", sources);
        module.set("BYTECODE_SUFFIXES", bytecode);
        module.set("DEBUG_BYTECODE_SUFFIXES", bytecode);
        module.set("OPTIMIZED_BYTECODE_SUFFIXES", bytecode);
        module.set("EXTENSION_SUFFIXES", extensions);

        module.set("SourceFileLoader", PyType.SOURCE_FILE_LOADER);
        module.set("SourcelessFileLoader", PyType.SOURCELESS_FILE_LOADER);
        module.set("ExtensionFileLoader", PyType.EXTENSION_FILE_LOADER);
        // The reference declares this right after `FileFinder`, without a platform guard, and the
        // metadata tests read it from this module by name.
        module.set("AppleFrameworkLoader", PyType.APPLE_FRAMEWORK_LOADER);
        module.set("NamespaceLoader", PyType.NAMESPACE_LOADER);
        // `importlib.abc` registers these three against the frozen classes, looking each name up in
        // `_frozen_importlib` first and here when that module does not have it. All three live in this
        // module in the reference, so `importlib.abc` — and everything built on it — needs them here.
        module.set("PathFinder", PathFinder.type());
        module.set("FileFinder", PyType.FILE_FINDER);
        module.set("WindowsRegistryFinder", PyType.WINDOWS_REGISTRY_FINDER);

        module.set("_pack_uint32", PyNativeFunction.positional("_pack_uint32", args -> {
            Arguments.exactly("_pack_uint32", args, null, 1);
            return PyBytes.of(packUint32(asLong(args[0])));
        }).documented("Pack a non-negative int into four bytes, little-endian."));

        module.set("_code_to_timestamp_pyc",
                new PyNativeFunction("_code_to_timestamp_pyc", ImportlibExternal::codeToTimestampPyc)
                        .documented("Create a .pyc from a code object with timestamp invalidation."));
        module.set("_code_to_hash_pyc",
                new PyNativeFunction("_code_to_hash_pyc", ImportlibExternal::codeToHashPyc)
                        .documented("Create a .pyc from a code object with hash-based invalidation."));
        module.set("_calc_mode",
                PyNativeFunction.positional("_calc_mode", ImportlibExternal::calcMode)
                        .documented("Return the mode bits a cache file should be given."));
        module.set("_write_atomic",
                new PyNativeFunction("_write_atomic", ImportlibExternal::writeAtomic)
                        .documented("Write bytes to a file by way of a temporary neighbour."));
        module.set("cache_from_source",
                new PyNativeFunction("cache_from_source", ImportlibExternal::cacheFromSource)
                        .documented("Given a source path, return the path of its cache file."));
        module.set("source_from_cache",
                PyNativeFunction.positional("source_from_cache",
                                ImportlibExternal::sourceFromCache)
                        .documented("Given a cache path, return the path of its source."));
        module.set("decode_source",
                PyNativeFunction.positional("decode_source", ImportlibExternal::decodeSource)
                        .documented("Decode source bytes to text with universal newlines."));
        module.set("_get_sourcefile",
                PyNativeFunction.positional("_get_sourcefile",
                                ImportlibExternal::getSourceFile)
                        .documented("Convert a bytecode file path to a source path, where possible."));
        module.set("_get_cached",
                PyNativeFunction.positional("_get_cached", ImportlibExternal::getCached)
                        .documented("Return the cache path for a source name, if it has one."));
        module.set("_LoaderBasics", loaderBasics = newLoaderBasics());
        module.set("FileLoader", newFileLoader());
        module.set("SourceLoader", newSourceLoader(loaderBasics));
        return module;
    }

    /** The {@code _LoaderBasics} type built for this module, so {@code FileLoader.load_module} can reach it. */
    private static PyType loaderBasics;

    // --- _LoaderBasics -------------------------------------------------------------------

    /**
     * {@code _LoaderBasics}: the four bodies {@code SourceLoader} and {@code SourcelessFileLoader}
     * inherit, and the two {@code importlib.abc} copies onto {@code InspectLoader}.
     *
     * <p>The reference declares the class in this module's own source. This runtime builds
     * {@code _bootstrap_external} while the interpreter is still starting, before it has a compiler,
     * so the class is assembled from the same four bodies as a heap type instead of being compiled
     * from text. {@code importlib.abc} reads {@code exec_module} and {@code load_module} off it at
     * import time and installs them in its own class bodies, so both have to be genuine
     * descriptor-bound functions rather than placeholders.
     */
    private static PyType newLoaderBasics() {
        PyDict namespace = PyDict.empty();
        namespace.put(PyStr.interned("__module__"), PyStr.of("_frozen_importlib_external"));
        namespace.put(PyStr.interned("__qualname__"), PyStr.of("_LoaderBasics"));
        namespace.put(PyStr.interned("__doc__"), PyStr.of(
                "Base class of common code needed by both SourceLoader and\n"
                        + "SourcelessFileLoader."));
        namespace.put(PyStr.interned("is_package"),
                PyNativeFunction.method("is_package", ImportlibExternal::isPackageByFilename));
        namespace.put(PyStr.interned("create_module"),
                PyNativeFunction.method("create_module", ImportlibExternal::createModule));
        namespace.put(PyStr.interned("exec_module"),
                PyNativeFunction.method("exec_module", ImportlibExternal::execModule));
        namespace.put(PyStr.interned("load_module"),
                PyNativeFunction.method("load_module", ImportlibExternal::loadModule));
        PyType made = (PyType) Classes.newType(
                PyType.TYPE,
                new PyObject[] {
                    PyStr.of("_LoaderBasics"), PyTuple.of(PyType.OBJECT), namespace
                },
                null);
        return made.filedUnder("_frozen_importlib_external._LoaderBasics");
    }

    /**
     * {@code is_package(fullname)}: whether {@code get_filename}'s stem is {@code __init__} while the
     * module's own tail is not.
     *
     * <p>The reference splits the path with {@code _path_split} and then cuts the extension with
     * {@code rsplit('.', 1)}; on POSIX the first split is at the last {@code /}, which is what this
     * does. A name that is not text is refused the way the reference's {@code rpartition} refuses it.
     */
    private static PyObject isPackageByFilename(PyObject[] args, String[] kwNames) {
        PyObject[] values = ImportArguments.bind(
                "_LoaderBasics.is_package", args, kwNames, new String[] {"self", "fullname"}, 2);
        PyObject fullname = values[1];
        if (!(fullname instanceof PyStr name)) {
            throw Slots.attributeError(
                    "'%s' object has no attribute 'rpartition'", fullname.getType().filedName());
        }
        PyObject filename = Slots.call(
                Slots.getAttr(values[0], "get_filename"), new PyObject[] {fullname}, null);
        String path = pathString(filename);
        int slash = path.lastIndexOf('/');
        String tail = slash < 0 ? path : path.substring(slash + 1);
        int dot = tail.lastIndexOf('.');
        String stem = dot < 0 ? tail : tail.substring(0, dot);
        String text = name.getValue();
        int last = text.lastIndexOf('.');
        String tailName = last < 0 ? text : text.substring(last + 1);
        return stem.equals("__init__") && !tailName.equals("__init__")
                ? PyBool.TRUE
                : PyBool.FALSE;
    }

    /** {@code create_module(spec)}: the reference's implicit {@code None}, "use default semantics". */
    private static PyObject createModule(PyObject[] args, String[] kwNames) {
        ImportArguments.bind(
                "_LoaderBasics.create_module", args, kwNames, new String[] {"self", "spec"}, 2);
        return PyNone.INSTANCE;
    }

    /**
     * {@code exec_module(module)}: compile the module's code and run it in the module's dictionary.
     *
     * <p>The reference goes through {@code _bootstrap._call_with_frames_removed(exec, code,
     * module.__dict__)}; that helper is exactly {@code exec(*args)}, so the call is made directly.
     */
    private static PyObject execModule(PyObject[] args, String[] kwNames) {
        PyObject[] values = ImportArguments.bind(
                "_LoaderBasics.exec_module", args, kwNames, new String[] {"self", "module"}, 2);
        PyObject module = values[1];
        PyObject name = Slots.getAttr(module, "__name__");
        PyObject code = Slots.call(
                Slots.getAttr(values[0], "get_code"), new PyObject[] {name}, null);
        if (code instanceof PyNone) {
            throw Slots.importError(
                    "cannot load module %s when get_code() returns None", Slots.repr(name));
        }
        PyObject namespace = Slots.getAttr(module, "__dict__");
        PyObject result = Slots.call(
                PyRuntime.builtin("exec"), new PyObject[] {code, namespace}, null);
        if (name instanceof PyStr text
                && text.getValue().equals("sysconfig")
                && namespace instanceof PyDict dict) {
            SysconfigModule.relocateInstallSchemes(dict);
        }
        return result;
    }

    /** {@code load_module(fullname)}: the deprecated shim, which lives in {@code importlib._bootstrap}. */
    private static PyObject loadModule(PyObject[] args, String[] kwNames) {
        PyObject[] values = ImportArguments.bind(
                "_LoaderBasics.load_module", args, kwNames, new String[] {"self", "fullname"}, 2);
        PyModule bootstrap = (PyModule) PyRuntime.importModule("importlib._bootstrap");
        return Slots.call(
                Slots.getAttr(bootstrap, "_load_module_shim"),
                new PyObject[] {values[0], values[1]},
                null);
    }

    // --- FileLoader and SourceLoader ------------------------------------------------------

    /**
     * {@code FileLoader}: the file-system half of the loader protocol, on plain {@code object}.
     *
     * <p>The reference's class body is small and every method is genuinely useful to a loader written
     * in Python that inherits from {@code importlib.abc.FileLoader}, so the bodies are the reference's
     * own: {@code __init__} files {@code name} and {@code path}, {@code get_filename} answers the
     * path, {@code get_data} reads bytes, {@code get_resource_reader} hands back a {@code FileReader}.
     */
    private static PyType newFileLoader() {
        PyDict namespace = PyDict.empty();
        namespace.put(PyStr.interned("__module__"), PyStr.of("_frozen_importlib_external"));
        namespace.put(PyStr.interned("__qualname__"), PyStr.of("FileLoader"));
        namespace.put(PyStr.interned("__doc__"), PyStr.of(
                "Base file loader class which implements the loader protocol methods that\n"
                        + "require file system usage."));
        namespace.put(PyStr.interned("__init__"),
                PyNativeFunction.method("__init__", ImportlibExternal::fileLoaderInit));
        namespace.put(PyStr.interned("__eq__"),
                PyNativeFunction.method("__eq__", ImportlibExternal::fileLoaderEq));
        namespace.put(PyStr.interned("__hash__"),
                PyNativeFunction.method("__hash__", ImportlibExternal::fileLoaderHash));
        namespace.put(PyStr.interned("load_module"),
                PyNativeFunction.method("load_module", ImportlibExternal::fileLoaderLoadModule));
        namespace.put(PyStr.interned("get_filename"),
                PyNativeFunction.method("get_filename", ImportlibExternal::fileLoaderGetFilename));
        namespace.put(PyStr.interned("get_data"),
                PyNativeFunction.method("get_data", ImportlibExternal::fileLoaderGetData));
        namespace.put(PyStr.interned("get_resource_reader"),
                PyNativeFunction.method(
                        "get_resource_reader", ImportlibExternal::fileLoaderGetResourceReader));
        return Classes.declare(
                        "FileLoader", PyTuple.of(PyType.OBJECT), namespace, PyType.TYPE,
                        new PyObject[0], null)
                .filedUnder("_frozen_importlib_external.FileLoader");
    }

    /**
     * {@code SourceLoader(_LoaderBasics)}: compiling a file to code, and optionally caching it.
     *
     * <p>Only the bytecode-cache half is absent: {@code get_code} reads the source and compiles it,
     * but does not look for or write a {@code .pyc}, because this runtime's own cache format is the
     * open item from the previous slice and a CPython cache is refused by name rather than read.
     * Everything else — {@code get_source}, {@code source_to_code}, {@code set_data},
     * {@code _cache_bytecode}, and the two stat hooks — is the reference's body.
     */
    private static PyType newSourceLoader(PyType basics) {
        PyDict namespace = PyDict.empty();
        namespace.put(PyStr.interned("__module__"), PyStr.of("_frozen_importlib_external"));
        namespace.put(PyStr.interned("__qualname__"), PyStr.of("SourceLoader"));
        namespace.put(PyStr.interned("__doc__"), PyStr.of(
                "Abstract base class for loading source code (and optionally any corresponding\n"
                        + "bytecode)."));
        namespace.put(PyStr.interned("path_mtime"),
                PyNativeFunction.method("path_mtime", ImportlibExternal::sourceLoaderPathMtime));
        namespace.put(PyStr.interned("path_stats"),
                PyNativeFunction.method("path_stats", ImportlibExternal::sourceLoaderPathStats));
        namespace.put(PyStr.interned("_cache_bytecode"),
                PyNativeFunction.method(
                        "_cache_bytecode", ImportlibExternal::sourceLoaderCacheBytecode));
        namespace.put(PyStr.interned("set_data"),
                PyNativeFunction.method("set_data", ImportlibExternal::sourceLoaderSetData));
        namespace.put(PyStr.interned("get_source"),
                PyNativeFunction.method("get_source", ImportlibExternal::sourceLoaderGetSource));
        namespace.put(PyStr.interned("source_to_code"),
                PyNativeFunction.method(
                        "source_to_code", ImportlibExternal::sourceLoaderSourceToCode));
        namespace.put(PyStr.interned("get_code"),
                PyNativeFunction.method("get_code", ImportlibExternal::sourceLoaderGetCode));
        return Classes.declare(
                        "SourceLoader", PyTuple.of(basics), namespace, PyType.TYPE,
                        new PyObject[0], null)
                .filedUnder("_frozen_importlib_external.SourceLoader");
    }

    /** {@code FileLoader.__init__(fullname, path)}: the two attributes every other method reads. */
    private static PyObject fileLoaderInit(PyObject[] args, String[] kwNames) {
        PyObject[] values = Arguments.unpackKeywords(
                "FileLoader", args, kwNames, new String[] {"self", "fullname", "path"}, 3, 3);
        Slots.setAttr(values[0], "name", values[1]);
        Slots.setAttr(values[0], "path", values[2]);
        return PyNone.INSTANCE;
    }

    /** {@code FileLoader.__eq__(other)}: same class and same instance dictionary. */
    private static PyObject fileLoaderEq(PyObject[] args, String[] kwNames) {
        PyObject[] values = Arguments.unpackKeywords(
                "FileLoader.__eq__", args, kwNames, new String[] {"self", "other"}, 2, 2);
        if (values[0].getType() != values[1].getType()) {
            return PyBool.FALSE;
        }
        return Slots.compareTrue(
                        CompareOp.EQ,
                        Slots.getAttr(values[0], "__dict__"),
                        Slots.getAttr(values[1], "__dict__"))
                ? PyBool.TRUE
                : PyBool.FALSE;
    }

    /** {@code FileLoader.__hash__()}: {@code hash(name) ^ hash(path)}, as the reference answers. */
    private static PyObject fileLoaderHash(PyObject[] args, String[] kwNames) {
        PyObject[] values = Arguments.unpackKeywords(
                "FileLoader.__hash__", args, kwNames, new String[] {"self"}, 1, 1);
        return PyInt.of(
                Slots.getAttr(values[0], "name").hash() ^ Slots.getAttr(values[0], "path").hash());
    }

    /** {@code FileLoader.load_module(fullname=None)}: the name check, then the shared shim. */
    private static PyObject fileLoaderLoadModule(PyObject[] args, String[] kwNames) {
        PyObject[] values = Arguments.unpackKeywords(
                "FileLoader.load_module", args, kwNames,
                new String[] {"self", "fullname"}, 1, 2);
        PyObject fullname = checkedName(values[0], values[1]);
        return Slots.call(
                Slots.getAttr(loaderBasics, "load_module"),
                new PyObject[] {values[0], fullname},
                null);
    }

    /** {@code FileLoader.get_filename(fullname=None)}: the name check, then {@code self.path}. */
    private static PyObject fileLoaderGetFilename(PyObject[] args, String[] kwNames) {
        PyObject[] values = Arguments.unpackKeywords(
                "FileLoader.get_filename", args, kwNames,
                new String[] {"self", "fullname"}, 1, 2);
        checkedName(values[0], values[1]);
        return Slots.getAttr(values[0], "path");
    }

    /** {@code FileLoader.get_data(path)}: the file's bytes, through {@code os.fspath}'s rule. */
    private static PyObject fileLoaderGetData(PyObject[] args, String[] kwNames) {
        PyObject[] values = Arguments.unpackKeywords(
                "FileLoader.get_data", args, kwNames, new String[] {"self", "path"}, 2, 2);
        return readData(pathString(values[1]));
    }

    /**
     * {@code FileLoader.get_resource_reader(module=None)}: the reference's {@code FileReader}.
     *
     * <p>The reference decorates this one with {@code _check_name} too, so the module name is checked
     * before the reader is built.
     */
    private static PyObject fileLoaderGetResourceReader(PyObject[] args, String[] kwNames) {
        PyObject[] values = Arguments.unpackKeywords(
                "FileLoader.get_resource_reader", args, kwNames,
                new String[] {"self", "module"}, 1, 2);
        checkedName(values[0], values[1]);
        return reader("FileReader", values[0]);
    }

    /** {@code SourceLoader.path_mtime(path)}: the base hook refuses, as the reference's does. */
    private static PyObject sourceLoaderPathMtime(PyObject[] args, String[] kwNames) {
        Arguments.unpackKeywords(
                "SourceLoader.path_mtime", args, kwNames, new String[] {"self", "path"}, 2, 2);
        throw PyRaise.of(PyOSError.create(ExceptionTypes.OS_ERROR, new PyObject[0]));
    }

    /** {@code SourceLoader.path_stats(path)}: a one-key dictionary over {@code path_mtime}. */
    private static PyObject sourceLoaderPathStats(PyObject[] args, String[] kwNames) {
        PyObject[] values = Arguments.unpackKeywords(
                "SourceLoader.path_stats", args, kwNames, new String[] {"self", "path"}, 2, 2);
        PyDict stats = PyDict.empty();
        stats.put(PyStr.interned("mtime"),
                Slots.call(
                        Slots.getAttr(values[0], "path_mtime"),
                        new PyObject[] {values[1]},
                        null));
        return stats;
    }

    /** {@code SourceLoader._cache_bytecode(source_path, bytecode_path, data)}: delegates to set_data. */
    private static PyObject sourceLoaderCacheBytecode(PyObject[] args, String[] kwNames) {
        PyObject[] values = Arguments.unpackKeywords(
                "SourceLoader._cache_bytecode", args, kwNames,
                new String[] {"self", "source_path", "bytecode_path", "data"}, 4, 4);
        return Slots.call(
                Slots.getAttr(values[0], "set_data"),
                new PyObject[] {values[2], values[3]},
                null);
    }

    /** {@code SourceLoader.set_data(path, data)}: the base body is empty, so it answers None. */
    private static PyObject sourceLoaderSetData(PyObject[] args, String[] kwNames) {
        Arguments.unpackKeywords(
                "SourceLoader.set_data", args, kwNames,
                new String[] {"self", "path", "data", "_mode"}, 3, 4);
        return PyNone.INSTANCE;
    }

    /** {@code SourceLoader.get_source(fullname)}: read and decode, or ImportError. */
    private static PyObject sourceLoaderGetSource(PyObject[] args, String[] kwNames) {
        PyObject[] values = Arguments.unpackKeywords(
                "SourceLoader.get_source", args, kwNames,
                new String[] {"self", "fullname"}, 2, 2);
        PyObject path = Slots.call(
                Slots.getAttr(values[0], "get_filename"), new PyObject[] {values[1]}, null);
        PyObject data;
        try {
            data = Slots.call(
                    Slots.getAttr(values[0], "get_data"), new PyObject[] {path}, null);
        } catch (PyRaise failure) {
            if (Classes.instanceOf(failure.value(), ExceptionTypes.OS_ERROR)) {
                throw Slots.importError(
                        "source not available through get_data()");
            }
            throw failure;
        }
        return PyStr.of(decodeSourceText(data));
    }

    /** {@code SourceLoader.source_to_code(data, path, *, _optimize=-1)}: {@code compile}. */
    private static PyObject sourceLoaderSourceToCode(PyObject[] args, String[] kwNames) {
        PyObject[] values = Arguments.unpackKeywords(
                "SourceLoader.source_to_code", args, kwNames,
                new String[] {"self", "data", "path", "_optimize"}, 3, 4);
        String source;
        if (values[1] instanceof PyStr text) {
            source = text.getValue();
        } else if (values[1] instanceof PyBytes || values[1] instanceof PyByteArray) {
            source = decodeSourceText(values[1]);
        } else {
            throw Slots.typeError(
                    "compile() arg 1 must be a string, bytes or AST object");
        }
        return (PyObject) PyRuntime.compileSource(source, pathString(values[2]));
    }

    /**
     * {@code SourceLoader.get_code(fullname)}: the source compiled, without the {@code .pyc} branch.
     *
     * <p>The reference first tries the cache beside the source and only compiles when that fails. This
     * runtime has no readable cache format yet (the previous slice left {@code .pyc} output open), so
     * the compile path is taken every time; what {@code get_code} answers for a loader that has no
     * usable cache is therefore the same code object the reference would produce.
     */
    private static PyObject sourceLoaderGetCode(PyObject[] args, String[] kwNames) {
        PyObject[] values = Arguments.unpackKeywords(
                "SourceLoader.get_code", args, kwNames,
                new String[] {"self", "fullname"}, 2, 2);
        PyObject path = Slots.call(
                Slots.getAttr(values[0], "get_filename"), new PyObject[] {values[1]}, null);
        PyObject data = Slots.call(
                Slots.getAttr(values[0], "get_data"), new PyObject[] {path}, null);
        return Slots.call(
                Slots.getAttr(values[0], "source_to_code"), new PyObject[] {data, path}, null);
    }

    /** {@code _check_name}'s body: a loader only answers for the module it was made for. */
    private static PyObject checkedName(PyObject self, PyObject fullname) {
        PyObject own = Slots.getAttr(self, "name");
        if (fullname == null || fullname instanceof PyNone) {
            return own;
        }
        if (!Slots.compareTrue(CompareOp.EQ, fullname, own)) {
            throw Slots.importError(
                    "loader for %s cannot handle %s", Slots.repr(own), Slots.repr(fullname));
        }
        return fullname;
    }

    /** A file's bytes, with a missing file reported as {@code FileNotFoundError}. */
    private static PyObject readData(String path) {
        try {
            return PyBytes.of(Files.readAllBytes(Path.of(path)));
        } catch (java.nio.file.NoSuchFileException missing) {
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

    // --- .pyc writers --------------------------------------------------------------------

    /**
     * {@code _code_to_timestamp_pyc(code, mtime=0, source_size=0)}.
     *
     * <p>Header is magic, a zero flags word, the source's mtime and its size, each as four
     * little-endian bytes; the payload is the code object's marshal stream.
     */
    private static PyObject codeToTimestampPyc(PyObject[] args, String[] kwNames) {
        PyObject[] values = Arguments.unpackKeywords(
                "_code_to_timestamp_pyc", args, kwNames,
                new String[] {"code", "mtime", "source_size"}, 1, 3);
        byte[] payload = payloadOf(values[0]);
        long mtime = values[1] == null ? 0 : asLong(values[1]);
        long size = values[2] == null ? 0 : asLong(values[2]);
        ByteArrayOutputStream out = new ByteArrayOutputStream(payload.length + 16);
        out.writeBytes(MAGIC_NUMBER);
        out.writeBytes(packUint32(0));
        out.writeBytes(packUint32(mtime));
        out.writeBytes(packUint32(size));
        out.writeBytes(payload);
        return PyByteArray.of(out.toByteArray());
    }

    /**
     * {@code _code_to_hash_pyc(code, source_hash, checked=True)}.
     *
     * <p>Flags is {@code 0b1 | checked << 1}: bit 0 says "hash", bit 1 says "checked". Then the
     * source hash's eight bytes, then the payload.
     */
    private static PyObject codeToHashPyc(PyObject[] args, String[] kwNames) {
        PyObject[] values = Arguments.unpackKeywords(
                "_code_to_hash_pyc", args, kwNames,
                new String[] {"code", "source_hash", "checked"}, 2, 3);
        byte[] payload = payloadOf(values[0]);
        byte[] sourceHash = octets("_code_to_hash_pyc", values[1]);
        if (sourceHash.length != 8) {
            throw Slots.valueError("source_hash must be 8 bytes, not %d", sourceHash.length);
        }
        int flags = 1;
        if (values[2] == null || Slots.truth(values[2])) {
            flags |= 2;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(payload.length + 16);
        out.writeBytes(MAGIC_NUMBER);
        out.writeBytes(packUint32(flags));
        out.writeBytes(sourceHash);
        out.writeBytes(payload);
        return PyByteArray.of(out.toByteArray());
    }

    /**
     * The payload of this runtime's own cache form, which is what a {@code .pyc} carries after its
     * header.
     *
     * <p>It is not a marshal stream: the header keeps the reference's layout and magic number, but the
     * bytes behind it belong to the front end that built the code object, so the reference interpreter
     * cannot execute the file. {@link CodeCacheFormat} is that form, handed down through
     * {@link PyRuntime#cachePayload}.
     */
    private static byte[] payloadOf(PyObject code) {
        if (!(code instanceof PyCode pyCode)) {
            throw Slots.typeError(
                    "_code_to_*_pyc() argument 1 must be a code object, not %s",
                    Slots.argumentName(code));
        }
        byte[] payload = PyRuntime.cachePayload(pyCode);
        if (payload == null) {
            throw Slots.typeError(
                    "this code object has no cache form to write: the installed front end does not "
                            + "describe it");
        }
        return payload;
    }

    /**
     * {@code _classify_pyc(data, name, exc_details)}: the reference's header check, returning the
     * flags word.
     *
     * <p>The magic is the reference's own four bytes, which every cache this runtime writes carries,
     * so a file written by {@code py_compile} and one read back here agree. Only the first sixteen
     * bytes are read; a shorter buffer is an {@code EOFError}, and flags outside the two defined
     * bits are an {@code ImportError}. {@code exc_details} only enriches the reference's exception
     * and is not carried here.
     */
    private static PyObject classifyPyc(PyObject[] args, String[] kwNames) {
        PyObject[] values = Arguments.unpackKeywords(
                "_classify_pyc", args, kwNames,
                new String[] {"data", "name", "exc_details"}, 3, 3);
        byte[] data = octets("_classify_pyc", values[0]);
        String name = Slots.repr(values[1]);
        byte[] magic = java.util.Arrays.copyOf(data, Math.min(4, data.length));
        if (!java.util.Arrays.equals(magic, MAGIC_NUMBER)) {
            throw Slots.importError(
                    "bad magic number in %s: %s", name, PyBytes.of(magic).repr());
        }
        if (data.length < 16) {
            throw PyRaise.raise(
                    ExceptionTypes.EOF_ERROR,
                    "reached EOF while reading pyc header of " + name);
        }
        long flags = (data[4] & 0xFFL)
                | ((data[5] & 0xFFL) << 8)
                | ((data[6] & 0xFFL) << 16)
                | ((data[7] & 0xFFL) << 24);
        if ((flags & ~0b11L) != 0) {
            throw Slots.importError("invalid flags %s in %s", flags, name);
        }
        return PyInt.of(flags);
    }

    private static byte[] packUint32(long value) {
        byte[] packed = new byte[4];
        for (int i = 0; i < 4; i++) {
            packed[i] = (byte) (value >>> (8 * i));
        }
        return packed;
    }

    // --- the two path functions ----------------------------------------------------------

    /**
     * {@code cache_from_source(path, debug_override=None, *, optimization=None)}.
     *
     * <p>{@code sys.pycache_prefix} is {@code None} in this runtime, so the cache always lives in a
     * {@code __pycache__} directory beside the source.
     */
    private static PyObject cacheFromSource(PyObject[] args, String[] kwNames) {
        PyObject[] values = Arguments.unpackKeywords(
                "cache_from_source", args, kwNames,
                new String[] {"path", "debug_override", "optimization"}, 1, 2);
        PyObject optimization = values[2];
        if (values[1] != null) {
            if (optimization != null) {
                throw Slots.typeError("debug_override or optimization must be set to None");
            }
            // The reference also warns here; this runtime has no DeprecationWarning to raise from a
            // built-in, and the value it computes is the whole of what the caller sees.
            optimization = Slots.truth(values[1]) ? PyStr.of("") : PyInt.of(1);
        }
        String text = pathString(values[0]);
        int slash = text.lastIndexOf(PATH_SEP);
        String head = slash < 0 ? "" : text.substring(0, slash);
        String tail = slash < 0 ? text : text.substring(slash + 1);
        int dot = tail.lastIndexOf('.');
        String base = dot < 0 ? "" : tail.substring(0, dot);
        String sep = dot < 0 ? "" : ".";
        String rest = dot < 0 ? tail : tail.substring(dot + 1);
        String tag = PyRuntime.cacheTag();
        String almost = (base.isEmpty() ? rest : base) + sep + tag;
        // `sys.flags.optimize` is 0 in this runtime, which is the empty optimization level.
        String level = "";
        if (optimization != null && optimization != PyNone.INSTANCE) {
            level = Slots.str(optimization);
            if (!level.isEmpty()) {
                if (!isAlnum(level)) {
                    throw Slots.valueError("%s is not alphanumeric", PyStr.of(level).repr());
                }
                almost = almost + ".opt-" + level;
            }
        }
        String filename = almost + ".pyc";
        return PyStr.of(head.isEmpty() ? "__pycache__" + PATH_SEP + filename
                : head + PATH_SEP + "__pycache__" + PATH_SEP + filename);
    }

    /**
     * {@code source_from_cache(path)}: the inverse of {@link #cacheFromSource}, and, like the
     * reference, without a check that the tag is this interpreter's.
     */
    private static PyObject sourceFromCache(PyObject[] args) {
        Arguments.exactly("source_from_cache", args, null, 1);
        return PyStr.of(sourceFromCachePath(pathString(args[0])));
    }

    /** The body of {@link #sourceFromCache}, shared with {@code _get_sourcefile}. */
    private static String sourceFromCachePath(String path) {
        int slash = path.lastIndexOf(PATH_SEP);
        String head = slash < 0 ? "" : path.substring(0, slash);
        String filename = slash < 0 ? path : path.substring(slash + 1);
        int parentSlash = head.lastIndexOf(PATH_SEP);
        String parentHead = parentSlash < 0 ? "" : head.substring(0, parentSlash);
        String pycache = parentSlash < 0 ? head : head.substring(parentSlash + 1);
        if (!pycache.equals("__pycache__")) {
            throw Slots.valueError("__pycache__ not bottom-level directory in %s",
                    PyStr.of(path).repr());
        }
        int dots = 0;
        for (int i = 0; i < filename.length(); i++) {
            if (filename.charAt(i) == '.') {
                dots++;
            }
        }
        if (dots != 2 && dots != 3) {
            throw Slots.valueError("expected only 2 or 3 dots in %s", PyStr.of(filename).repr());
        }
        if (dots == 3) {
            int last = filename.lastIndexOf('.');
            String middle = filename.substring(0, last);
            String optimization = middle.substring(middle.lastIndexOf('.') + 1);
            if (!optimization.startsWith("opt-")) {
                throw Slots.valueError("optimization portion of filename does not start with 'opt-'");
            }
            String level = optimization.substring(4);
            if (!isAlnum(level)) {
                throw Slots.valueError("optimization level %s is not an alphanumeric value",
                        PyStr.of(optimization).repr());
            }
        }
        String base = filename.substring(0, filename.indexOf('.'));
        String sourceName = base + ".py";
        return parentHead.isEmpty() ? sourceName : parentHead + PATH_SEP + sourceName;
    }

    // --- the small helpers py_compile reads ----------------------------------------------

    /**
     * {@code _calc_mode(path)}: the mode a cache file is given, which keeps the source's own bits
     * and always adds write permission for the owner.
     */
    private static PyObject calcMode(PyObject[] args) {
        Arguments.exactly("_calc_mode", args, null, 1);
        String path = pathString(args[0]);
        long mode;
        try {
            Object value = Files.readAttributes(Path.of(path), "unix:mode").get("mode");
            mode = ((Number) value).longValue();
        } catch (IOException | RuntimeException e) {
            // The reference answers 0o666 when the stat fails, and this runtime has no other mode to
            // report on a file system that does not expose unix attributes.
            mode = 0x1B6; // 0o666
        }
        return PyInt.of(mode | 0x80); // 0o200
    }

    /** {@code _write_atomic(path, data, mode=0o666)}: write a neighbour, then replace. */
    private static PyObject writeAtomic(PyObject[] args, String[] kwNames) {
        PyObject[] values = Arguments.unpackKeywords(
                "_write_atomic", args, kwNames, new String[] {"path", "data", "mode"}, 2, 3);
        String target = pathString(values[0]);
        byte[] content = octets("_write_atomic", values[1]);
        // `mode` would go to `os.open`; the JVM has no fchmod, so the file keeps what the umask
        // gives it. Named in the class comment.
        String temporary = target + "." + Integer.toHexString(System.identityHashCode(values[0]));
        // A relative target follows the runtime's working directory, which `os.chdir` moves; the
        // JVM's own directory never moves, so `Path.of` alone would write beside the launcher.
        Path temporaryPath = PosixModule.resolve(temporary);
        Path targetPath = PosixModule.resolve(target);
        try {
            try (OutputStream out = Files.newOutputStream(
                    temporaryPath, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                out.write(content);
            }
            try {
                Files.move(temporaryPath, targetPath,
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporaryPath, targetPath, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            try {
                Files.deleteIfExists(temporaryPath);
            } catch (IOException ignored) {
                // The reference also ignores the unlink: the write's failure is the error to report.
            }
            throw Slots.osError("%s", e.getMessage() == null ? target : e.getMessage());
        }
        return PyNone.INSTANCE;
    }

    /**
     * {@code decode_source(source_bytes)}: bytes to text, with the newlines universalised.
     *
     * <p>The PEP 263 coding cookie on the first two lines selects the codec; without one the bytes
     * are UTF-8, and a leading BOM is dropped.
     */
    private static PyObject decodeSource(PyObject[] args) {
        Arguments.exactlyOne("decode_source", args, null);
        return PyStr.of(decodeSourceText(args[0]));
    }

    /** The bytes-to-text step, shared with {@code SourceLoader.source_to_code}. */
    static String decodeSourceText(PyObject value) {
        byte[] data = octets("decode_source", value);
        int start = 0;
        boolean bom = false;
        if (data.length >= 3 && data[0] == (byte) 0xEF && data[1] == (byte) 0xBB
                && data[2] == (byte) 0xBF) {
            start = 3;
            bom = true;
        }
        java.nio.charset.Charset charset = bom ? StandardCharsets.UTF_8 : sourceCharset(data);
        String text = new String(data, start, data.length - start, charset);
        return text.replace("\r\n", "\n").replace('\r', '\n');
    }

    /** The first two lines' {@code coding:} cookie, as {@code tokenize.detect_encoding} reads it. */
    private static java.nio.charset.Charset sourceCharset(byte[] data) {
        java.util.regex.Matcher m = SOURCE_CODING.matcher(new String(data, StandardCharsets.ISO_8859_1));
        String name = null;
        if (m.find()) {
            name = m.group(1);
        } else {
            // A cookie is only honoured on line 2 when line 1 is a comment or blank.
            int first = 0;
            while (first < data.length && data[first] != '\n') {
                first++;
            }
            String firstLine = new String(data, 0, first, StandardCharsets.ISO_8859_1).trim();
            if (first < data.length && (firstLine.isEmpty() || firstLine.startsWith("#"))) {
                String rest = new String(data, first + 1, data.length - first - 1,
                        StandardCharsets.ISO_8859_1);
                java.util.regex.Matcher second = SOURCE_CODING.matcher(rest);
                if (second.find()) {
                    name = second.group(1);
                }
            }
        }
        if (name == null) {
            return StandardCharsets.UTF_8;
        }
        String lower = name.toLowerCase(java.util.Locale.ROOT).replace('_', '-');
        switch (lower) {
            case "latin-1", "latin1", "iso-8859-1", "iso8859-1", "iso-latin-1":
                return StandardCharsets.ISO_8859_1;
            case "utf-8", "utf8", "utf-8-sig":
                return StandardCharsets.UTF_8;
            case "ascii", "us-ascii":
                return StandardCharsets.US_ASCII;
            default:
                try {
                    return java.nio.charset.Charset.forName(name);
                } catch (RuntimeException unsupported) {
                    return StandardCharsets.UTF_8;
                }
        }
    }

    private static final java.util.regex.Pattern SOURCE_CODING =
            java.util.regex.Pattern.compile("^[ \\t\\f]*#.*?coding[:=][ \\t]*([-\\w.]+)");

    /** {@code _get_sourcefile(bytecode_path)}: the shape {@code test.test_import} imports. */
    private static PyObject getSourceFile(PyObject[] args) {
        Arguments.exactly("_get_sourcefile", args, null, 1);
        String bytecodePath = pathString(args[0]);
        if (bytecodePath.isEmpty()) {
            return PyNone.INSTANCE;
        }
        int dot = bytecodePath.lastIndexOf('.');
        String rest = dot < 0 ? "" : bytecodePath.substring(0, dot);
        String extension = dot < 0 ? bytecodePath : bytecodePath.substring(dot + 1);
        String lower = extension.toLowerCase();
        // `extension.lower()[-3:-1] != 'py'`: Python's slice clamps, so a two-letter extension
        // answers one character and fails this test.
        boolean pyExtension = lower.length() >= 3
                && lower.substring(lower.length() - 3, lower.length() - 1).equals("py");
        if (rest.isEmpty() || !pyExtension) {
            return PyStr.of(bytecodePath);
        }
        String sourcePath;
        try {
            sourcePath = sourceFromCachePath(bytecodePath);
        } catch (PyRaise e) {
            sourcePath = bytecodePath.substring(0, bytecodePath.length() - 1);
        }
        return Files.isRegularFile(Path.of(sourcePath))
                ? PyStr.of(sourcePath) : PyStr.of(bytecodePath);
    }

    /** {@code _get_cached(filename)}: a source name's cache, a cache's own name, or {@code None}. */
    private static PyObject getCached(PyObject[] args) {
        Arguments.exactly("_get_cached", args, null, 1);
        String filename = pathString(args[0]);
        if (filename.endsWith(".py")) {
            return cacheFromSource(new PyObject[] {PyStr.of(filename)}, new String[0]);
        }
        return filename.endsWith(".pyc") ? PyStr.of(filename) : PyNone.INSTANCE;
    }

    // --- shared conversions --------------------------------------------------------------

    /**
     * Instantiates a reader from {@code importlib.readers}. The reference's loaders import that
     * module lazily inside {@code get_resource_reader}; this is the same construction made from the
     * Java side, so the splitter, the directory cache and {@code pathlib} stay in one place.
     */
    static PyObject reader(String className, PyObject... arguments) {
        PyModule readers = (PyModule) PyRuntime.importModule("importlib.readers");
        return Slots.call(readers.get(className), arguments, null);
    }

    /** A path argument as text: {@code os.fspath}'s rule, which accepts PathLike values too. */
    static String pathString(PyObject value) {
        if (value instanceof PyStr str) {
            return str.getValue();
        }
        if (value instanceof PyBytes || value instanceof PyByteArray) {
            return new String(PyBytes.octets(value), StandardCharsets.UTF_8);
        }
        if (Specials.member(value.getType(), "__fspath__") != null) {
            return pathString(Slots.call(
                    Slots.getAttr(value, "__fspath__"), new PyObject[0], null));
        }
        throw Slots.typeError(
                "expected str, bytes or os.PathLike object, not %s",
                value.getType().filedName());
    }

    /** A bytes-like argument as a byte array. */
    private static byte[] octets(String function, PyObject value) {
        if (value instanceof PyBytes || value instanceof PyByteArray) {
            return PyBytes.octets(value);
        }
        throw Slots.typeError("%s() argument must be a bytes-like object, not %s",
                function, Slots.argumentName(value));
    }

    /** A number read as the integer part, which is what {@code int(x)} does in the writers. */
    private static long asLong(PyObject value) {
        if (value instanceof PyFloat number) {
            return (long) number.getValue();
        }
        java.math.BigInteger integer = Numbers.longOf(value);
        if (integer == null) {
            throw Slots.typeError("an integer is required (got type %s)",
                    value.getType().filedName());
        }
        return integer.longValue();
    }

    /** Python's {@code str.isalnum} for the optimization levels the cache name may carry. */
    private static boolean isAlnum(String text) {
        if (text.isEmpty()) {
            return false;
        }
        for (int i = 0; i < text.length(); ) {
            int codePoint = text.codePointAt(i);
            if (!Character.isLetterOrDigit(codePoint)) {
                return false;
            }
            i += Character.charCount(codePoint);
        }
        return true;
    }
}
