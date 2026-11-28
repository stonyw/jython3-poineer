package org.python.javaclass;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Exposes a zero-argument method of an {@link ExposedType} class as a readable attribute.
 *
 * <p>This is the explicit form of the bean rule: {@code @ExposedGet} on {@code color()} makes
 * {@code thing.color} work without a {@code getColor} name, and {@code name} chooses the attribute
 * when the method is not named after it. The write side is {@link ExposedSet}.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ExposedGet {

    /** The Python attribute name, or empty to derive it from {@code getX} / {@code isX} / the method. */
    String name() default "";
}
