package org.python.interop.fixtures;

import org.python.javaclass.ExposedGet;
import org.python.javaclass.ExposedNew;
import org.python.javaclass.ExposedType;

/**
 * A class whose construction is a method rather than a constructor.
 *
 * <p>The Java constructor is private, so reflection has nothing to call; {@link ExposedNew} is the only
 * way in, and it also decides what the arguments mean. That is the point of the annotation: on an
 * {@code @ExposedType} the annotated surface is the whole surface, construction included.
 */
@ExposedType(name = "Factory")
public class ExposedFactory {

    private final String label;

    private ExposedFactory(String label) {
        this.label = label;
    }

    @ExposedNew
    public static ExposedFactory build(String label) {
        return new ExposedFactory("made:" + label);
    }

    @ExposedGet(name = "label")
    public String label() {
        return label;
    }
}
