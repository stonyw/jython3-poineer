package org.python.core;

/**
 * What turns the values of a marshal {@code TYPE_CODE} record into a code object of the installed
 * front end's own form.
 *
 * <p>Writing is the other half and needs no hook: every value a record carries is asked for through
 * {@link PyCode} — the five counts and the flags, {@code co_code}, {@code co_consts}, {@code co_names},
 * the localsplus pair ({@link PyCode#localNames()} and {@link PyCode#localKinds()}), the three names,
 * the first line and the two byte tables. Reading is the half with a choice in it, because the record
 * says nothing about which front end's instruction stream it holds. A code object can only be built by
 * the front end that will run it, exactly as a cache payload is decoded by the front end that wrote it
 * ({@link CodeCacheFormat}), so the runtime asks the one it was handed.
 *
 * <p>This is also what keeps a {@code .pyc}'s own stance: a record written under the native front end
 * carries that front end's wordcode and tables, so only this runtime builds a body from it. A record
 * written under Stage A carries CPython 3.14 bytecode and is the reference's to read back.
 */
public interface CodeMarshalFormat {

    /**
     * One {@code TYPE_CODE} record, in the order {@code marshal.c}'s {@code r_object} reads it: five
     * counts, the instruction stream and the two runs a body indexes, the localsplus pair, the three
     * names, the first line and the two byte tables.
     *
     * @param localsPlusNames {@code co_localsplusnames}, with a captured local appearing once
     * @param localsPlusKinds {@code co_localspluskinds}, one kind octet per slot of the names
     */
    record Fields(
            int argCount,
            int posOnlyArgCount,
            int kwOnlyArgCount,
            int stackSize,
            int flags,
            PyBytes code,
            PyTuple constants,
            PyTuple names,
            PyTuple localsPlusNames,
            PyBytes localsPlusKinds,
            String fileName,
            String name,
            String qualName,
            int firstLine,
            PyBytes lineTable,
            PyBytes exceptionTable) {}

    /**
     * The code object these values describe, in this front end's form.
     *
     * <p>The refusals a builder makes are its own: a localsplus pair whose halves disagree, or a
     * {@code co_code} that is not the width this front end writes, is a {@link PyRaise} of
     * {@code ValueError} naming the damage rather than an object that would fail later.
     */
    PyCode decode(Fields fields);
}
