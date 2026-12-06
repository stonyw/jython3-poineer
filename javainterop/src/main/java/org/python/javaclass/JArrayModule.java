package org.python.javaclass;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.python.core.PyIterator;
import org.python.core.PyModule;
import org.python.core.PyNativeFunction;
import org.python.core.PyObject;
import org.python.core.PyStr;
import org.python.core.Slots;

/**
 * Jython 2.7's {@code jarray}: a way to ask for a Java array by element type.
 *
 * <p>The M7 interop surface already hands Java arrays back and forth; what was missing is the small
 * module Python code uses to <em>create</em> one when a Java method needs it. The type argument is
 * either one of Jython's type codes or a Java class, so {@code array([1, 2], 'i')} and {@code
 * array([1, 2], Integer)} both work.
 */
final class JArrayModule {

    private static final Map<Character, Class<?>> TYPE_CODES = Map.of(
            'z', boolean.class,
            'c', char.class,
            'b', byte.class,
            'h', short.class,
            'i', int.class,
            'l', long.class,
            'f', float.class,
            'd', double.class);

    private JArrayModule() {
    }

    static PyModule newModule() {
        PyModule module = new PyModule("jarray");
        module.set("array", new PyNativeFunction("array", JArrayModule::array));
        module.set("zeros", new PyNativeFunction("zeros", JArrayModule::zeros));
        module.set("array_class", new PyNativeFunction("array_class", JArrayModule::arrayClass));
        return module;
    }

    private static PyObject array(PyObject[] args, String[] kwNames) {
        requireTwo("array", args, kwNames);
        Class<?> component = elementType(args[1]);
        List<Object> items = new ArrayList<>();
        PyIterator source = Slots.iterator(args[0]);
        for (PyObject item = source.nextOrNull(); item != null; item = source.nextOrNull()) {
            Object converted = JavaConvert.toJava(item, component);
            if (converted == JavaConvert.NO_CONVERSION) {
                throw Slots.typeError(
                        "array item of type '%s' cannot be converted to %s",
                        item.getType().filedName(), component.getName());
            }
            items.add(converted);
        }
        Object result = Array.newInstance(component, items.size());
        for (int i = 0; i < items.size(); i++) {
            Array.set(result, i, items.get(i));
        }
        return JavaConvert.toPython(result);
    }

    private static PyObject zeros(PyObject[] args, String[] kwNames) {
        requireTwo("zeros", args, kwNames);
        Class<?> component = elementType(args[1]);
        Object size = JavaConvert.toJava(args[0], Integer.class);
        if (!(size instanceof Integer length)) {
            throw Slots.typeError("zeros() length must be an integer");
        }
        if (length < 0) {
            throw Slots.valueError("negative count");
        }
        return JavaConvert.toPython(Array.newInstance(component, length));
    }

    private static PyObject arrayClass(PyObject[] args, String[] kwNames) {
        if (kwNames != null || args.length != 1) {
            throw Slots.typeError(
                    "array_class() takes exactly 1 argument (%d given)", args.length);
        }
        Class<?> component = elementType(args[0]);
        return JavaConvert.toPython(Array.newInstance(component, 0).getClass());
    }

    private static void requireTwo(String name, PyObject[] args, String[] kwNames) {
        if (kwNames != null || args.length != 2) {
            throw Slots.typeError(
                    "%s() takes exactly 2 arguments (%d given)", name, args.length);
        }
    }

    /**
     * The element class named by a type code or a Java class object.
     *
     * <p>A one-character string is Jython's own spelling; anything else is converted as a Java
     * {@code Class}, which is what a Python caller gets from {@code java.lang.Integer} or
     * {@code Integer.TYPE}.
     */
    private static Class<?> elementType(PyObject type) {
        if (type instanceof PyStr text) {
            String code = text.getValue();
            if (code.length() == 1) {
                Class<?> named = TYPE_CODES.get(code.charAt(0));
                if (named != null) {
                    return named;
                }
            }
            throw Slots.typeError("bad typecode (must be one of 'zcbhilfd')");
        }
        if (type instanceof PyJavaType javaType) {
            return javaType.javaClass();
        }
        Object converted = JavaConvert.toJava(type, Class.class);
        if (converted instanceof Class<?> klass) {
            return klass;
        }
        throw Slots.typeError("type must be a typecode or a Java class");
    }
}
