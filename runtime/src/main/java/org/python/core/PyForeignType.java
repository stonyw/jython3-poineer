package org.python.core;

/**
 * A type whose values live outside this runtime's object model, and which a Python class may extend.
 *
 * <p>The Java interop module answers {@code Point} with a {@link PyType} of this kind. {@code
 * org.python.core} must not depend on that module, so the two facts the class system needs — whether a
 * Python class may name this type as a base, and how to make a value for one — are declared here and
 * implemented there.
 *
 * <p>{@link #concreteForSubclass()} separates the two shapes a foreign base can have: a Java class
 * supplies storage and can only be the one such base, while an interface supplies none and may be named
 * beside it. {@link #allocateSubclass} builds the Java object and the Python wrapper that share one
 * identity; it is reached from {@link Classes#allocate} once the class has been made.
 */
public abstract class PyForeignType extends PyType {

    protected PyForeignType(String name, PyType parent) {
        super(name, parent);
    }

    /** Whether a Python class may take this type as a base at all. */
    public boolean allowsPythonSubclass() {
        return false;
    }

    /** Whether this type contributes Java storage, as a class does and an interface does not. */
    public boolean concreteForSubclass() {
        return false;
    }

    /**
     * Make the value a Python class over this type describes.
     *
     * @param kind the class Python wrote
     * @param args the arguments the class was called with
     * @param kwNames the trailing keyword names, or null
     * @return the new value, or null when this type cannot supply one
     */
    public PyObject allocateSubclass(PyClass kind, PyObject[] args, PyTuple kwNames) {
        return null;
    }

    /**
     * A member {@code super()} reaches when this type is the owner in the walk.
     *
     * <p>A built-in type's members come from a {@link Members} table and {@code super}'s walk reads
     * class dictionaries, so a foreign type has to answer for itself. The constructor bridge is the one
     * member that matters here: a Python initialiser says {@code super().__init__(...)} because that is
     * how it asks the Java constructor to run.
     *
     * @return the member bound for {@code value}, or null when this type has nothing to offer
     */
    public PyObject superAttribute(String name, PyObject value) {
        return null;
    }
}
