package org.python.javaclass;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Exposes a zero-argument method, or a field, of an {@link ExposedType} class as a readable attribute.
 *
 * <p>On a method this is the explicit form of the bean rule: {@code @ExposedGet} on {@code color()}
 * makes {@code thing.color} work without a {@code getColor} name, and {@code name} chooses the
 * attribute when the method is not named after it. On a field it names the field's own value, which
 * is how a class keeps a field readable without opening every public field the way the reflective
 * path would. The write side is {@link ExposedSet}.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.FIELD})
public @interface ExposedGet {

    /** The Python attribute name, or empty to derive it from {@code getX} / {@code isX} / the member. */
    String name() default "";
}
