package org.python.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * {@code zipimporter}: the finder and loader a zip archive on {@code sys.path} answers with.
 *
 * <p>The reference reads an archive's central directory once and serves the modules inside it from
 * that listing; this class does the same, through {@link ZipFile}, and keeps the listing in
 * {@code zipimport._zip_directory_cache} under the same key the reference uses, so
 * {@code invalidate_caches} and a program that reads that name see one cache rather than two.
 *
 * <p>The one deliberate difference is bytecode. The reference prefers {@code .pyc} entries and
 * unmarshals them; this runtime does not read CPython bytecode, so the search order puts the source
 * first, ignores a {@code .pyc} that sits next to a {@code .py}, and reads an entry that only has
 * bytecode when that entry carries this runtime's own cache form. An entry it cannot decode is
 * refused with an {@link ExceptionTypes#ZIP_IMPORT_ERROR} naming the file and the reason. Nothing is
 * ever written back into an archive: a read-only zip imports exactly as a writable one does.
 *
 * <p>The public surface follows 3.14's {@code zipimport.zipimporter}: {@code archive}, {@code prefix},
 * {@code find_spec}, {@code get_code}, {@code get_data}, {@code get_filename}, {@code get_source},
 * {@code is_package}, {@code create_module}, {@code exec_module}, {@code load_module},
 * {@code invalidate_caches} and the private {@code _get_files} the reference's own tests read.
 */
final class PyZipImporter extends PyObject {

    private static final PyStr ARCHIVE = PyStr.interned("archive");
    private static final PyStr PREFIX = PyStr.interned("prefix");

    /** The two source suffixes, in the order this runtime prefers them. */
    private static final String PACKAGE_SOURCE = "/__init__.py";
    private static final String MODULE_SOURCE = ".py";
    private static final String PACKAGE_BYTECODE = "/__init__.pyc";
    private static final String MODULE_BYTECODE = ".pyc";

    private static final Members METHODS = Members.of(PyType.ZIP_IMPORTER)
            .add("find_spec", "Create a ModuleSpec for the specified module.",
                    PyZipImporter::findSpec)
            .add("get_code", "Return the code object for the specified module.",
                    PyZipImporter::getCode)
            .add("get_data", "Return the data associated with the path.",
                    PyZipImporter::getData)
            .add("get_filename", "Return __file__ for the named module.",
                    PyZipImporter::getFilename)
            .add("get_source", "Return the source code for the specified module.",
                    PyZipImporter::getSource)
            .add("is_package", "Return True if the module is a package.",
                    PyZipImporter::isPackage)
            .add("create_module", "Create a module from a spec, or None to let the import system.",
                    PyZipImporter::createModule)
            .add("exec_module", "Execute the module's code in the module's namespace.",
                    PyZipImporter::execModule)
            .add("load_module", "Load a module by name, the way the old import protocol did.",
                    PyZipImporter::loadModule)
            .add("invalidate_caches", "Invalidate the cache of file data of the archive path.",
                    PyZipImporter::invalidateCaches)
            .add("_get_files", "Return the files within the archive path.",
                    PyZipImporter::getFiles)
            .add("get_resource_reader", "Return a reader for the package's resources.",
                    PyZipImporter::getResourceReader);

    private final PyDict dictionary;

    /** The archive path exactly as it was written, which is what {@code archive} answers. */
    private final String archive;

    /** The directory inside the archive this importer serves, with a trailing slash, or "". */
    private final String prefix;

    private PyZipImporter(String archive, String prefix) {
        super(PyType.ZIP_IMPORTER);
        this.archive = archive;
        this.prefix = prefix;
        this.dictionary = PyDict.empty();
        dictionary.put(ARCHIVE, PyStr.of(archive));
        dictionary.put(PREFIX, PyStr.of(prefix));
    }

    /**
     * {@code zipimporter(path)}: an archive, or an archive plus a directory inside it.
     *
     * <p>The reference walks up the path an element at a time until something exists; what it found
     * is the archive and the elements it walked past are the prefix, which need not exist inside the
     * archive. A path that never reaches a regular file is "not a Zip file" with no path in the
     * sentence; a regular file that is not an archive names itself. Only a {@code str} is accepted —
     * bytes, bytearray and memoryview are refused before anything is opened.
     */
    static PyZipImporter called(PyObject[] args, String[] kwNames) {
        int keywords = kwNames == null ? 0 : kwNames.length;
        int positional = args.length - keywords;
        if (positional != 1) {
            throw Slots.typeError(
                    "zipimporter.__init__() takes exactly one argument (%d given)", positional);
        }
        ImportArguments.bind("zipimporter.__init__", args, kwNames, new String[] {"path"}, 1);
        PyObject given = args[0];
        if (!(given instanceof PyStr text)) {
            throw Slots.typeError(
                    "expected str, not <class '%s'>", given.getType().filedName());
        }
        String path = text.getValue();
        if (path.isEmpty()) {
            throw zipError("archive path is empty");
        }

        List<String> walked = new java.util.ArrayList<>();
        Path archivePath = null;
        try {
            while (true) {
                // `Path.of` resolves against the JVM's own directory, which `os.chdir` never moves;
                // the runtime's working directory is the one the reference would use.
                archivePath = Path.of(path);
                if (!archivePath.isAbsolute()) {
                    archivePath = Path.of(PosixModule.workingDirectory(), path);
                }
                if (Files.exists(archivePath)) {
                    if (!Files.isRegularFile(archivePath)) {
                        throw zipError("not a Zip file");
                    }
                    break;
                }
                int slash = path.lastIndexOf('/');
                if (slash <= 0) {
                    throw zipError("not a Zip file");
                }
                walked.add(0, path.substring(slash + 1));
                path = path.substring(0, slash);
            }
        } catch (java.nio.file.InvalidPathException unencodable) {
            // A `sys.path` entry decoded with surrogateescape cannot be handed to the JVM's path API.
            // The reference simply finds nothing there; for a zip hook that is the same answer as a
            // path that is not an archive, and it lets the other path hooks keep looking.
            throw zipError("not a Zip file");
        }
        try (ZipFile opened = new ZipFile(archivePath.toFile())) {
            // The constructor only proves the archive can be read; the listing is built on demand.
        } catch (IOException notZip) {
            throw zipError("not a Zip file: '" + path + "'");
        }
        String prefix = walked.isEmpty() ? "" : String.join("/", walked) + "/";
        return new PyZipImporter(path, prefix);
    }

    // --- the protocol the import system calls --------------------------------------------

    private static PyObject findSpec(PyObject self, PyObject[] args, String[] kwNames) {
        PyObject[] values = Arguments.unpackKeywords(
                "zipimporter.find_spec", args, kwNames,
                new String[] {"fullname", "target"}, 1, 2);
        PyZipImporter loader = (PyZipImporter) self;
        String fullname = Slots.str(values[0]);
        String modulePath = loader.prefix + lastComponent(fullname);
        Entry entry = loader.entry(modulePath);
        if (entry != null) {
            String origin = loader.archive + "/" + modulePath + entry.suffix;
            PyObject locations = entry.isPackage
                    ? PyList.of(PyStr.of(loader.archive + "/" + modulePath))
                    : PyNone.INSTANCE;
            return PyModuleSpec.located(fullname, loader, origin, locations);
        }
        // A directory with no __init__ is a portion of a namespace package; the reference keeps the
        // path in the spec's locations, trailing separator removed.
        if (loader.files().get(PyStr.of(modulePath + "/")) != null) {
            return PyModuleSpec.namespace(
                    fullname, PyList.of(PyStr.of(loader.archive + "/" + modulePath)));
        }
        return PyNone.INSTANCE;
    }

    private static PyObject getCode(PyObject self, PyObject[] args, String[] kwNames) {
        ImportArguments.bind(
                "zipimporter.get_code", args, kwNames, new String[] {"fullname"}, 1);
        PyZipImporter loader = (PyZipImporter) self;
        String fullname = Slots.str(args[0]);
        return (PyObject) loader.codeFor(fullname);
    }

    private static PyObject getData(PyObject self, PyObject[] args, String[] kwNames) {
        ImportArguments.bind(
                "zipimporter.get_data", args, kwNames, new String[] {"pathname"}, 1);
        PyZipImporter loader = (PyZipImporter) self;
        String pathname = Slots.str(args[0]);
        String key = pathname;
        String inside = loader.archive + "/";
        if (pathname.startsWith(inside)) {
            key = pathname.substring(inside.length());
        }
        if (loader.files().get(PyStr.of(key)) == null) {
            // The reference raises OSError(0, '', key): the errno is zero and strerror is empty.
            throw PyRaise.of(PyOSError.create(
                    ExceptionTypes.OS_ERROR,
                    new PyObject[] {PyInt.of(0), PyStr.of(""), PyStr.of(key)}));
        }
        return PyBytes.of(loader.entryBytes(key));
    }

    /** {@code get_resource_reader(fullname)}: the reference's lazy import of {@code ZipReader}. */
    private static PyObject getResourceReader(PyObject self, PyObject[] args, String[] kwNames) {
        ImportArguments.bind("zipimporter.get_resource_reader", args, kwNames,
                new String[] {"fullname"}, 1);
        return ImportlibExternal.reader("ZipReader", self, args[0]);
    }

    private static PyObject getFilename(PyObject self, PyObject[] args, String[] kwNames) {
        ImportArguments.bind(
                "zipimporter.get_filename", args, kwNames, new String[] {"fullname"}, 1);
        PyZipImporter loader = (PyZipImporter) self;
        return PyStr.of(loader.originOf(Slots.str(args[0])));
    }

    private static PyObject getSource(PyObject self, PyObject[] args, String[] kwNames) {
        ImportArguments.bind(
                "zipimporter.get_source", args, kwNames, new String[] {"fullname"}, 1);
        PyZipImporter loader = (PyZipImporter) self;
        String fullname = Slots.str(args[0]);
        String modulePath = loader.prefix + lastComponent(fullname);
        Entry entry = loader.entry(modulePath);
        if (entry == null) {
            throw zipError("can't find module '" + fullname + "'");
        }
        if (entry.bytecodeOnly) {
            // The archive has no source to hand back; its bytecode is not readable here.
            return PyNone.INSTANCE;
        }
        byte[] source = loader.entryBytes(modulePath + entry.suffix);
        return PyStr.of(new String(source, StandardCharsets.UTF_8));
    }

    private static PyObject isPackage(PyObject self, PyObject[] args, String[] kwNames) {
        ImportArguments.bind(
                "zipimporter.is_package", args, kwNames, new String[] {"fullname"}, 1);
        PyZipImporter loader = (PyZipImporter) self;
        String fullname = Slots.str(args[0]);
        Entry entry = loader.entry(loader.prefix + lastComponent(fullname));
        if (entry == null) {
            throw zipError("can't find module '" + fullname + "'");
        }
        return PyBool.of(entry.isPackage);
    }

    private static PyObject createModule(PyObject self, PyObject[] args, String[] kwNames) {
        ImportArguments.bind(
                "zipimporter.create_module", args, kwNames, new String[] {"spec"}, 1);
        return PyNone.INSTANCE;
    }

    private static PyObject execModule(PyObject self, PyObject[] args, String[] kwNames) {
        ImportArguments.bind(
                "zipimporter.exec_module", args, kwNames, new String[] {"module"}, 1);
        PyZipImporter loader = (PyZipImporter) self;
        PyObject module = args[0];
        String fullname = Slots.str(Slots.getAttr(module, "__name__"));
        PyCode code = loader.codeFor(fullname);
        PyRuntime.exec(code, (PyModule) module, null);
        return PyNone.INSTANCE;
    }

    private static PyObject loadModule(PyObject self, PyObject[] args, String[] kwNames) {
        ImportArguments.bind(
                "zipimporter.load_module", args, kwNames, new String[] {"fullname"}, 1);
        PyZipImporter loader = (PyZipImporter) self;
        String fullname = Slots.str(args[0]);
        loader.originOf(fullname);
        return PyRuntime.importModule(fullname);
    }

    private static PyObject invalidateCaches(PyObject self, PyObject[] args, String[] kwNames) {
        ImportArguments.bind(
                "zipimporter.invalidate_caches", args, kwNames, new String[0], 0);
        PyZipImporter loader = (PyZipImporter) self;
        ZipImport.directoryCache().remove(PyStr.of(loader.archive));
        return PyNone.INSTANCE;
    }

    private static PyObject getFiles(PyObject self, PyObject[] args, String[] kwNames) {
        ImportArguments.bind("zipimporter._get_files", args, kwNames, new String[0], 0);
        return ((PyZipImporter) self).files();
    }

    // --- the archive ---------------------------------------------------------------------

    /** What the search order found for one module path. */
    private static final class Entry {
        final String suffix;
        final boolean isPackage;
        final boolean bytecodeOnly;

        Entry(String suffix, boolean isPackage, boolean bytecodeOnly) {
            this.suffix = suffix;
            this.isPackage = isPackage;
            this.bytecodeOnly = bytecodeOnly;
        }
    }

    /**
     * The source first and bytecode last, so that an archive holding both imports its source and one
     * holding only {@code .pyc} still finds a name — and then decodes it if it is this runtime's own
     * cache form, or refuses it with a sentence.
     */
    private Entry entry(String modulePath) {
        PyDict listing = files();
        String[][] order = {
                {PACKAGE_SOURCE, "package", "source"},
                {MODULE_SOURCE, "module", "source"},
                {PACKAGE_BYTECODE, "package", "bytecode"},
                {MODULE_BYTECODE, "module", "bytecode"},
        };
        for (String[] candidate : order) {
            if (listing.get(PyStr.of(modulePath + candidate[0])) != null) {
                return new Entry(
                        candidate[0],
                        candidate[1].equals("package"),
                        candidate[2].equals("bytecode"));
            }
        }
        return null;
    }

    private String originOf(String fullname) {
        String modulePath = prefix + lastComponent(fullname);
        Entry entry = entry(modulePath);
        if (entry == null) {
            throw zipError("can't find module '" + fullname + "'");
        }
        return archive + "/" + modulePath + entry.suffix;
    }

    private PyCode codeFor(String fullname) {
        String modulePath = prefix + lastComponent(fullname);
        Entry entry = entry(modulePath);
        if (entry == null) {
            throw zipError("can't find module '" + fullname + "'");
        }
        String origin = archive + "/" + modulePath + entry.suffix;
        if (entry.bytecodeOnly) {
            PyCode decoded;
            try {
                decoded = PyRuntime.readCacheFile(entryBytes(modulePath + entry.suffix));
            } catch (IllegalArgumentException broken) {
                throw zipError("cannot read the bytecode cache in '" + origin
                        + "': " + broken.getMessage());
            }
            if (decoded == null) {
                throw zipError("cannot run CPython bytecode in '" + origin
                        + "': this runtime reads source, not CPython bytecode cache files");
            }
            return decoded;
        }
        String source = ImportlibExternal.decodeSourceText(
                PyBytes.of(entryBytes(modulePath + entry.suffix)));
        return PyRuntime.compileSource(source, origin);
    }

    /**
     * The archive as a file this JVM can open. {@code archive} stays exactly as the user wrote it —
     * that is what {@code __file__} and {@code zipimporter.archive} report — but opening a relative
     * one has to go through the runtime's working directory, not the JVM's.
     */
    private java.io.File archiveFile() {
        Path path = Path.of(archive);
        if (!path.isAbsolute()) {
            path = Path.of(PosixModule.workingDirectory(), archive);
        }
        return path.toFile();
    }

    /** The archive's listing, shared with {@code zipimport._zip_directory_cache}. */
    private PyDict files() {
        PyDict cache = ZipImport.directoryCache();
        PyObject known = cache.get(PyStr.of(archive));
        if (known instanceof PyDict listing) {
            return listing;
        }
        PyDict listing = PyDict.empty();
        try (ZipFile opened = new ZipFile(archiveFile())) {
            Enumeration<? extends ZipEntry> entries = opened.entries();
            while (entries.hasMoreElements()) {
                listing.put(PyStr.of(entries.nextElement().getName()), PyNone.INSTANCE);
            }
        } catch (IOException | RuntimeException unreadable) {
            // The reference keeps an empty mapping too, so a deleted archive is not reopened for
            // every question the import system asks about it.
        }
        // An archive written without directory entries still names directories through its files'
        // prefixes; the reference adds each of those with a trailing separator, and `_is_dir` (and so
        // a namespace package inside the archive) is exactly a lookup of one.
        for (PyObject key : listing.getItems().keySet().toArray(new PyObject[0])) {
            String name = ((PyStr) key).getValue();
            while (true) {
                int end = name.endsWith("/") ? name.length() - 2 : name.length() - 1;
                int slash = end < 0 ? -1 : name.lastIndexOf('/', end);
                if (slash < 0) {
                    break;
                }
                String directory = name.substring(0, slash + 1);
                if (listing.get(PyStr.of(directory)) != null) {
                    break;
                }
                listing.put(PyStr.of(directory), PyNone.INSTANCE);
                name = directory;
            }
        }
        cache.put(PyStr.of(archive), listing);
        return listing;
    }

    private byte[] entryBytes(String name) {
        try (ZipFile opened = new ZipFile(archiveFile())) {
            ZipEntry entry = opened.getEntry(name);
            if (entry == null) {
                throw zipError("can't find module '" + name + "'");
            }
            if (entry.isDirectory()) {
                return new byte[0];
            }
            try (InputStream stream = opened.getInputStream(entry)) {
                return stream.readAllBytes();
            }
        } catch (IOException unreadable) {
            throw zipError("can't read '" + name + "' from '" + archive + "'");
        }
    }

    private static String lastComponent(String fullname) {
        int dot = fullname.lastIndexOf('.');
        return dot < 0 ? fullname : fullname.substring(dot + 1);
    }

    private static PyRaise zipError(String message) {
        return PyRaise.raise(ExceptionTypes.ZIP_IMPORT_ERROR, message);
    }

    // --- attributes ----------------------------------------------------------------------

    @Override
    public String repr() {
        return "<zipimporter object \"" + archive + "/" + prefix + "\">";
    }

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
