package org.python.javaclass;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A static method exposed as a class method: Python passes the class as the first argument.
 *
 * <p>The Java signature is expected to take the type first, the shape Jython 2.7 uses:
 * {@code static PyObject make(PyType type, PyObject arg)}. Reached through the class or through an
 * instance, the receiver is always the {@link PyJavaType}, which is what makes it a class method rather
 * than an ordinary static one.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ExposedClassMethod {

    /** The Python names, or the Java method's own name when empty. */
    String[] names() default {};
}
