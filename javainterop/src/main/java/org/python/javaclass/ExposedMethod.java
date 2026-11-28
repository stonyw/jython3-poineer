package org.python.javaclass;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Names a method of an {@link ExposedType} class for Python.
 *
 * <p>The method is reachable under each of {@code names}; an empty list keeps the Java method's own
 * name. A static method stays a class attribute and an instance method stays an instance attribute,
 * so the annotation renames a member without changing which side of the class it belongs to.
 *
 * <p>The method may be non-public. Reflection's accessibility check is what the interop layer
 * otherwise leaves to {@code --add-opens} / {@code --add-exports}; an annotated member asks the JVM
 * to open itself instead, which is the role 2.7's exposed types play for Jython's own package-private
 * classes. On a module that does not open its package the JVM still refuses, and the refusal arrives
 * with Java's own name.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ExposedMethod {

    /** The Python names of this method, or empty for the Java name. */
    String[] names() default {};
}
