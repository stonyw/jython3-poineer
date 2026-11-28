package org.python.javaclass;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Exposes a zero-argument method of an {@link ExposedType} class as the deleter of an attribute.
 *
 * <p>{@code del thing.token} calls the method, which is the Java shape of a property whose storage
 * the class owns: the reader is {@link ExposedGet}, the writer {@link ExposedSet}, and this is the
 * third accessor Python's {@code del} asks for. A deleter with no reader is still callable, but the
 * attribute will read absent afterwards.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ExposedDelete {

    /** The Python attribute name, or empty to derive it from {@code delX} / the method. */
    String name() default "";
}
