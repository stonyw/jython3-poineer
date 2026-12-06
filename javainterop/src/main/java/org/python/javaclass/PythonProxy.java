package org.python.javaclass;

import org.python.core.PyObject;

/**
 * The Java half of a Python class that extends a Java class.
 *
 * <p>A generated subclass keeps one field of this shape so that the Java object and the Python value
 * can find each other: the field holds the Python wrapper, and the wrapper holds the Java object. Both
 * directions are needed. Java calls an overridden method on the object and has to reach the Python
 * method with the Python value as {@code self}; Python reads a field or calls an inherited method and
 * has to reach the same Java object, not a copy.
 */
public interface PythonProxy {

    /** The Python value this Java object belongs to, or null while a constructor is still running. */
    PyObject jy3$python();

    /** Attach the Python value once construction has finished. */
    void jy3$python(PyObject value);
}
