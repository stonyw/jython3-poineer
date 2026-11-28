package org.python.interop.fixtures;

import org.python.core.PyType;
import org.python.javaclass.ExposedClassMethod;
import org.python.javaclass.ExposedDelete;
import org.python.javaclass.ExposedGet;
import org.python.javaclass.ExposedMethod;
import org.python.javaclass.ExposedSet;
import org.python.javaclass.ExposedType;

/**
 * A class that chooses its Python surface instead of letting reflection choose it.
 *
 * <p>{@code @ExposedType} switches the class from "everything public" to "everything annotated": the
 * Python name is {@code Gadget}, {@code computeArea} is {@code area}, {@code resize} is the writer of
 * the {@code size} attribute, and the public methods and field at the bottom are deliberately absent
 * from Python. The package-private {@code secret} is the other half — a member Java would not let an
 * outside caller name, which the annotation opens for the Python reader.
 */
@ExposedType(name = "Gadget")
public class ExposedWidget {

    private int size;
    private String label;
    private String token = "open";

    @ExposedGet(name = "serial")
    @ExposedSet(name = "serial")
    private int serial = 7;

    public ExposedWidget(int size) {
        this.size = size;
        this.label = "gadget";
    }

    @ExposedMethod(names = "area")
    public int computeArea() {
        return size * size;
    }

    @ExposedMethod
    public String label() {
        return label;
    }

    @ExposedMethod(names = "grown")
    public static String grown(int size) {
        return "gadget:" + size;
    }

    @ExposedClassMethod(names = "made")
    public static String made(PyType type, int size) {
        return type.name() + ":" + size;
    }

    @ExposedGet(name = "size")
    public int size() {
        return size;
    }

    @ExposedSet(name = "size")
    public void resize(int size) {
        this.size = size;
    }

    @ExposedGet(name = "token")
    public String token() {
        return token;
    }

    @ExposedDelete(name = "token")
    public void clearToken() {
        token = "closed";
    }

    @ExposedMethod(names = "secret")
    int secret() {
        return size * 10;
    }

    // --- deliberately not on the Python side ---------------------------------------------

    public int hidden() {
        return 42;
    }

    public static int hiddenStatic() {
        return 7;
    }

    public int exposedNowhere = 5;
}
