package org.python.javaclass;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a Java class as declaring its Python surface with annotations.
 *
 * <p>Without this annotation a class is exposed reflectively: its public methods, fields and nested
 * classes are what Python sees, under Java's own names, and a member Java hides stays hidden. With it,
 * the surface is exactly what {@link ExposedMethod}, {@link ExposedGet} and {@link ExposedSet} declare
 * — a public method nobody annotated is not reachable from Python. That is the same two-path split
 * Jython 2.7 makes between {@code JavaMembers} and {@code TypeExposer}, and it is what lets an author
 * say "this is the Python view" rather than "this happens to be public".
 *
 * <p>{@code name} is the Python name of the type, answered by {@code type(x).__name__}. An empty name
 * keeps Java's simple name, which is what a class that only wants to choose its members needs.
 *
 * <p>A class with this annotation is still constructed through its public Java constructors: the
 * annotation surface covers members, not the {@code __new__} spelling. Jython's {@code @ExposedNew}
 * is not implemented, and that is written down rather than guessed at.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface ExposedType {

    /** The Python name of the type, or empty to keep the Java simple name. */
    String name() default "";
}
