package org.python.core;

/**
 * {@code _collections._tuplegetter}: the data descriptor a named tuple installs for each field.
 *
 * <p>{@code collections.namedtuple} imports this type and keeps a {@code property} when the import
 * fails, so the difference is visible from Python: a property has no {@code __set__} of its own and
 * no readable {@code __doc__} slot on the class, cannot be pickled, and prints as
 * {@code <property object at 0x...>}. The reference instead has a small record holding a field
 * index and the alias documentation, and that record is what the tests pickle.
 */
final class PyTupleGetter extends PyObject implements Descriptors.Protocol {

    static final PyType TYPE =
            PyType.builtin("_tuplegetter").filedUnder("_collections._tuplegetter");

    private static final Members METHODS = Members.of(TYPE)
            .addClassNamed("__new__", PyTupleGetter::newRow)
            .add("__get__", PyTupleGetter::getRow)
            .add("__set__", PyTupleGetter::setRow)
            .add("__delete__", PyTupleGetter::deleteRow)
            .add("__reduce__", PyTupleGetter::reduceRow)
            .addValue(
                    "__doc__",
                    new PyGetSetDescriptor(
                            TYPE,
                            "__doc__",
                            null,
                            self -> ((PyTupleGetter) self).doc(),
                            (self, value) -> ((PyTupleGetter) self).setDoc(value)));

    private final int index;

    private PyObject doc;

    private PyTupleGetter(PyType type, int index, PyObject doc) {
        super(type);
        this.index = index;
        this.doc = doc;
    }

    /** The creator {@link Constructors} reaches for {@code _tuplegetter(index, doc)}. */
    static PyObject construct(PyObject kind, PyObject[] args, String[] kwNames) {
        return newRow(kind, args, kwNames);
    }

    private static PyObject newRow(PyObject kind, PyObject[] args, String[] kwNames) {        if (!(kind instanceof PyType subtype)) {
            throw Slots.typeError(
                    "_tuplegetter.__new__(X): X is not a type object (%s)", kind.getType().name());
        }
        if (kwNames != null) {
            throw Slots.typeError("_tuplegetter() takes no keyword arguments");
        }
        if (args.length != 2) {
            throw Slots.typeError(
                    "_tuplegetter() takes exactly 2 arguments (%d given)", args.length);
        }
        if (!(args[0] instanceof PyInt field)) {
            throw Slots.typeError(
                    "argument 1 must be int, not %s", Slots.argumentName(args[0]));
        }
        PyObject doc = PyNone.INSTANCE;
        if (args[1] != PyNone.INSTANCE) {
            if (!(args[1] instanceof PyStr given)) {
                throw Slots.typeError(
                        "argument 2 must be str or None, not %s", Slots.argumentName(args[1]));
            }
            // Keep the exact object: namedtuple interns the alias documentation, and the tests
            // compare the `__doc__` values of equal fields across named tuples by identity.
            doc = given;
        }
        return new PyTupleGetter(subtype, field.getValue().intValue(), doc);
    }

    private static PyObject getRow(PyObject self, PyObject[] args, String[] kwNames) {
        if (kwNames != null) {
            throw Slots.typeError("__get__() takes no keyword arguments");
        }
        PyTupleGetter getter = (PyTupleGetter) self;
        if (args.length < 1 || args.length > 2) {
            throw Slots.typeError("__get__ expected 1 or 2 arguments, got %d", args.length);
        }
        if (args[0] == PyNone.INSTANCE) {
            return getter;
        }
        return Slots.getItem(args[0], PyInt.of(getter.index));
    }

    private static PyObject setRow(PyObject self, PyObject[] args, String[] kwNames) {
        throw Slots.attributeError("can't set attribute");
    }

    private static PyObject deleteRow(PyObject self, PyObject[] args, String[] kwNames) {
        throw Slots.attributeError("can't delete attribute");
    }

    private static PyObject reduceRow(PyObject self, PyObject[] args, String[] kwNames) {
        PyTupleGetter getter = (PyTupleGetter) self;
        PyObject doc = getter.doc();
        return PyTuple.of(TYPE, PyTuple.of(PyInt.of(getter.index), doc));
    }

    private PyObject doc() {
        return doc;
    }

    private void setDoc(PyObject value) {
        if (value != PyNone.INSTANCE && !(value instanceof PyStr)) {
            throw Slots.typeError(
                    "__doc__ must be str or None, not %s", Slots.argumentName(value));
        }
        doc = value;
    }

    @Override
    public PyObject asAttribute(PyObject obj, PyObject owner) {
        return obj == null ? this : Slots.getItem(obj, PyInt.of(index));
    }

    @Override
    public boolean writes() {
        return true;
    }

    @Override
    public void write(PyObject obj, PyObject value) {
        throw Slots.attributeError(value == null ? "can't delete attribute" : "can't set attribute");
    }

    @Override
    public String repr() {
        return "_tuplegetter(%d, %s)".formatted(index, doc.repr());
    }
}
