package org.python.core;

/**
 * A {@code structseq}: a tuple whose type files names for its items.
 *
 * <p>{@link PyVersionInfo} is the same idea with its five names written out as a table of its own; the
 * values {@code sys} reports build — {@code sys.flags}, {@code sys.float_info}, {@code sys.int_info},
 * {@code sys.hash_info} and {@code sys.thread_info} — have nothing to say that the item order does not,
 * so they share one class and name their items from the array they were built with.
 *
 * <p>Only the visible items are in the tuple. A sequence may also file invisible names — {@code
 * sys.flags.gil} is one — and those are values in the type's table rather than items, which is why
 * {@code len(sys.flags)} counts the eighteen a program can loop over and the other names still answer.
 */
final class PyStructSeq extends PyTuple {

    /** The visible items' names, in item order. */
    private final String[] names;

    private PyStructSeq(PyObject[] items, PyType type, String[] names) {
        super(items, type);
        this.names = names;
    }

    /**
     * A named sequence of {@code items}, with a field declared for each name.
     *
     * <p>The table is registered here because it is the only moment the names are known. A caller that
     * has more to file on the type — an invisible value, say — reads the same table back afterwards.
     */
    static PyStructSeq of(PyType type, String[] names, PyObject[] items) {
        Members table = Members.of(type);
        for (String name : names) {
            table.addField(name, name);
        }
        return new PyStructSeq(items, type, names);
    }

    /** Replace one visible item, for the members the interpreter itself updates in place. */
    void set(int index, PyObject value) {
        elements()[index] = value;
    }

    /** {@code self.name}: a field first, then the methods the tuple underneath declares. */
    @Override
    public PyObject getAttr(String name) {
        PyObject filed = Members.filed(this, name);
        return filed == Slots.DECLINED ? super.getAttr(name) : filed;
    }

    @Override
    public PyObject setAttr(String name, PyObject value) {
        throw refused(name);
    }

    @Override
    public PyObject delAttr(String name) {
        throw refused(name);
    }

    /** The refusal CPython's {@code _PyObject_GenericSetAttrWithDict} makes for this name. */
    private PyRaise refused(String name) {
        if (Members.filesField(this, name)) {
            return Slots.attributeError("readonly attribute");
        }
        String kind = getType().filedName();
        if (Members.files(this, name)) {
            return Slots.attributeError("'%s' object attribute '%s' is read-only", kind, name);
        }
        return Slots.attributeError(
                "'%s' object has no attribute '%s' and no __dict__ for setting new attributes",
                kind,
                name);
    }

    /** {@code repr(self)}: the visible items named, in the order the type files them. */
    @Override
    public String repr() {
        StringBuilder out = new StringBuilder(getType().filedName()).append('(');
        for (int i = 0; i < names.length; i++) {
            if (i > 0) {
                out.append(", ");
            }
            out.append(names[i]).append('=').append(at(i).repr());
        }
        return out.append(')').toString();
    }
}
