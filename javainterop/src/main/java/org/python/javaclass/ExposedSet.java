package org.python.javaclass;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Exposes a one-argument method of an {@link ExposedType} class as a writable attribute.
 *
 * <p>{@code thing.color = "red"} calls the method; the argument is converted to the parameter type by
 * the same table a normal call uses. A setter with no readable partner is still a data attribute
 * Python cannot read, which is Java's own asymmetry and not something this layer papers over.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ExposedSet {

    /** The Python attribute name, or empty to derive it from {@code setX} / the method. */
    String name() default "";
}
