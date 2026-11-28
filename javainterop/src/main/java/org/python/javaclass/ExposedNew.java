package org.python.javaclass;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * {@code __new__} for an {@link ExposedType}: a static method that builds the value.
 *
 * <p>Without it, calling the Python class runs the Java constructors. With it, the annotation decides
 * construction entirely — the same rule {@code @ExposedType} applies to every other member: what is
 * annotated is the surface, and nothing else. The method must be static; its return value is converted
 * to Python by the ordinary rules.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ExposedNew {
}
