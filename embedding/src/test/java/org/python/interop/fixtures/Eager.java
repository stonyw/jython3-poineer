package org.python.interop.fixtures;

/**
 * A class whose constructor calls an overridable method, and whose fields cover the access rules a
 * Python subclass meets: a public final field, and a private one.
 *
 * <p>The constructor call happens before a generated subclass can attach its Python value, so Java must
 * see the base implementation at that moment. {@link #seen()} records which one ran.
 */
public class Eager {

    /** Readable from Python, not writable: Java refuses to set a final field. */
    public final int id = 1;

    private int secret = 7;

    private final String seen;

    public Eager() {
        this.seen = describe();
    }

    public String describe() {
        return "java";
    }

    public String seen() {
        return seen;
    }
}
