package org.python.core;

import java.math.BigInteger;

/**
 * A value of a class Python wrote under {@code enumerate}: the cursor {@link Enumerate.Cursor} already
 * is, plus the attributes a class statement promises.
 *
 * <p>CPython embeds a {@code PyEnumObject} in the larger object a subclass needs; this runtime spells
 * that as a subclass of the cursor, so the walk and the count keep working on the same fields. What the
 * class adds is storage and the right of its own methods to win — {@code test_enumerate}'s
 * {@code class MyEnum(enumerate)} is the class that needs it.
 */
final class PyEnumSubclass extends Enumerate.Cursor {

    private PyDict dictionary = PyDict.empty();

    PyEnumSubclass(PyType kind, PyIterator source, BigInteger at) {
        super(kind, source, at);
    }

    @Override
    public PyObject getAttr(String name) {
        return SubclassValue.getAttr(this, dictionary, name);
    }

    @Override
    public PyObject setAttr(String name, PyObject value) {
        return SubclassValue.setAttr(this, name, value);
    }

    @Override
    public PyObject delAttr(String name) {
        return SubclassValue.delAttr(this, name);
    }

    @Override
    PyDict attributeStore() {
        return dictionary;
    }

    @Override
    void replaceAttributeStore(PyDict store) {
        dictionary = store;
    }

    @Override
    boolean filedByItsClass(String name) {
        return SubclassValue.filedByItsClass(getType(), name);
    }
}
