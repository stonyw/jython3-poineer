package org.python.javaclass;

import org.python.core.PyInstance;
import org.python.core.PyObject;
import org.python.core.PyType;
import org.python.core.Slots;

/**
 * A Python value whose Java superclass is a real class.
 *
 * <p>It is a {@link PyInstance} because that is where a Python class's dictionary, descriptors and
 * hooks live, and it is the same value Java sees: {@link #target()} is the generated subclass object.
 * That is what keeps {@code isinstance(x, Point)}, {@code x.x = 3}, and a Java listener's call back into
 * Python all talking about one object.
 *
 * <p>Java members are inherited rather than declared: a field or method the Python class did not
 * override is reached through {@link #inherited}, which is the same step a class over a built-in base
 * uses. A fat field write goes through {@link #writeAttribute} for the same reason — the Python
 * dictionary is only the fallback once Java has no field or setter under the name.
 */
final class PyJavaInstance extends PyInstance {

    private Object target;

    PyJavaInstance(PyType kind) {
        super(kind);
    }

    /** Attach the Java object once its constructor has run. */
    void attach(Object target) {
        this.target = target;
    }

    /** The Java object behind this Python value. */
    Object target() {
        return target;
    }

    @Override
    protected PyObject inherited(String name) {
        if (target == null) {
            return Slots.DECLINED;
        }
        return PyJavaObject.memberOf(target, this, name);
    }

    @Override
    protected void writeAttribute(String name, PyObject value) {
        if (target != null && PyJavaObject.writeMember(target, this, name, value)) {
            return;
        }
        super.writeAttribute(name, value);
    }
}
