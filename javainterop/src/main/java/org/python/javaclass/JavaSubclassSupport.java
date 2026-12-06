package org.python.javaclass;

import org.python.core.PyInstance;
import org.python.core.PyObject;
import org.python.core.Slots;

/**
 * What a generated subclass calls when Java invokes an override.
 *
 * <p>The generated method has already boxed the arguments and knows the Java signature, so this class
 * only has to find the Python member by name, convert the arguments, and convert the answer back. It is
 * reached from a static call rather than from a method on the value because the generated class has no
 * compile-time knowledge of this runtime's object model.
 */
public final class JavaSubclassSupport {

    private JavaSubclassSupport() {
    }

    /** Invoke the Python override the generated method stands for. */
    public static Object invoke(Object proxy, String name, String descriptor, Object[] arguments) {
        PyObject python = ((PythonProxy) proxy).jy3$python();
        if (python == null) {
            // The generated method checks this before it calls; reaching here means the field was
            // cleared between the two reads, which no program can do.
            throw new IllegalStateException(name + "() called before the Python value was attached");
        }
        PyObject member = python instanceof PyInstance instance
                ? instance.pythonMember(name)
                : python.getAttr(name);
        if (member == null) {
            throw new AbstractMethodError(
                    python.getType().name() + " has no member '" + name + "'");
        }
        PyObject[] given = new PyObject[arguments.length];
        for (int i = 0; i < given.length; i++) {
            given[i] = JavaConvert.toPython(arguments[i]);
        }
        PyObject result = Slots.call(member, given, null);
        Class<?> returnType = returnType(descriptor);
        if (returnType == void.class) {
            return null;
        }
        Object converted = JavaConvert.toJava(result, returnType);
        if (converted == JavaConvert.NO_CONVERSION) {
            throw new ClassCastException(
                    python.getType().name() + "." + name + "() cannot return "
                            + result.getType().name());
        }
        return converted;
    }

    /** The exception a generated abstract method throws when the Python value is not attached. */
    public static RuntimeException abstractError(String member) {
        return JavaInterop.causedBy(new AbstractMethodError(
                "abstract method " + member + " has no Python implementation"));
    }

    /** The declared return type of a method descriptor. */
    private static Class<?> returnType(String descriptor) {
        String declared = descriptor.substring(descriptor.indexOf(')') + 1);
        return switch (declared.charAt(0)) {
            case 'V' -> void.class;
            case 'Z' -> boolean.class;
            case 'B' -> byte.class;
            case 'C' -> char.class;
            case 'S' -> short.class;
            case 'I' -> int.class;
            case 'J' -> long.class;
            case 'F' -> float.class;
            case 'D' -> double.class;
            case 'L' -> load(declared.substring(1, declared.length() - 1).replace('/', '.'));
            case '[' -> load(declared.replace('/', '.'));
            default -> throw new IllegalArgumentException("bad descriptor: " + descriptor);
        };
    }

    private static Class<?> load(String name) {
        try {
            return Class.forName(name, false, JavaSubclassSupport.class.getClassLoader());
        } catch (ClassNotFoundException absent) {
            throw new LinkageError("cannot resolve " + name, absent);
        }
    }
}
