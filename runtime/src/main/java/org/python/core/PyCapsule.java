package org.python.core;

/**
 * A capsule: the value {@code types.CapsuleType} names, and the way one extension module hands a C
 * interface to another.
 *
 * <p>There are no C extensions here, so the pointer is an ordinary Java object the runtime keeps alive
 * rather than an address. What is observable is the name — {@code PyCapsule_Import} looks a capsule up
 * by the string it was made with — and CPython's display, which prints both the name and the address.
 * A capsule is never made by calling the type; it is made by the module that owns the interface, which
 * is why {@link PyType#CAPSULE} refuses construction.
 */
public final class PyCapsule extends PyObject {

    /** The name a C API lookup asks for, such as {@code "datetime.datetime_CAPI"}. */
    private final String name;

    /** What stands in for the C pointer. */
    private final Object pointer;

    public PyCapsule(String name, Object pointer) {
        super(PyType.CAPSULE);
        this.name = name;
        this.pointer = pointer;
    }

    /** The name this capsule was created with. */
    public String name() {
        return name;
    }

    /** The value standing in for the C pointer. */
    public Object pointer() {
        return pointer;
    }

    /** Capsules compare and hash by identity, like any object without {@code __eq__}. */
    @Override
    public long hash() {
        return identityHash();
    }

    @Override
    public String repr() {
        return "<capsule object \"" + name + "\" at 0x"
                + Integer.toHexString(System.identityHashCode(this)) + ">";
    }

    @Override
    public String str() {
        return repr();
    }
}
