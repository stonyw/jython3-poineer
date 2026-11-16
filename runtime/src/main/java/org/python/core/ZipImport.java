package org.python.core;

/**
 * {@code zipimport}: the module, and the cache its importer reads an archive's directory into.
 *
 * <p>{@link PyZipImporter} is the finder and loader; this class is the module a program imports and
 * the one mapping {@code zipimport._zip_directory_cache}, which the reference keeps at module level
 * so that a program (and the reference's own tests) can clear it. {@code sys.path_hooks} files the
 * importer first, so an entry that is a directory is refused here before {@code FileFinder} sees it.
 */
final class ZipImport {

    /** {@code zipimport._zip_directory_cache}: archive path to that archive's listing. */
    private static final PyDict DIRECTORY_CACHE = PyDict.empty();

    private ZipImport() {
    }

    static PyDict directoryCache() {
        return DIRECTORY_CACHE;
    }

    static PyModule newModule() {
        PyModule module = new PyModule("zipimport");
        module.set("__doc__", PyStr.of("Provides access to the implicit import mechanism "
                + "for ZIP archives."));
        module.set("__package__", PyStr.of(""));
        module.set("__loader__", BuiltinImporter.type());
        module.set("__spec__", PyModuleSpec.builtin("zipimport", BuiltinImporter.type()));
        module.set("__all__", PyList.of(PyStr.of("ZipImportError"), PyStr.of("zipimporter")));
        module.set("ZipImportError", ExceptionTypes.ZIP_IMPORT_ERROR);
        module.set("zipimporter", PyType.ZIP_IMPORTER);
        module.set("_zip_directory_cache", DIRECTORY_CACHE);
        return module;
    }

    /** {@code zipimporter(path)}: the constructor lives with the importer's behaviour. */
    static PyObject zipImporter(PyObject[] args, String[] kwNames) {
        return PyZipImporter.called(args, kwNames);
    }
}
