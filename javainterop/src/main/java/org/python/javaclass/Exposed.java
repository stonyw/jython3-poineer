package org.python.javaclass;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * The Python surface a class declares with {@link ExposedType} and its member annotations.
 *
 * <p>One scan per class, kept because a member read must not walk the hierarchy afresh and because the
 * accessibility request is allowed to happen once. The scan walks the superclass chain so a base class
 * can contribute exposed members the same way it contributes public ones in the reflective path.
 *
 * <p>A name may be claimed by more than one method — an overload set — so the methods table keeps a
 * list and lets {@link JavaMethods} choose by argument. Attribute getters and setters are single
 * methods: a bean attribute has one read and one write, and the first declaration wins.
 */
final class Exposed {

    private static final ConcurrentMap<Class<?>, Surface> SURFACES = new ConcurrentHashMap<>();

    private Exposed() {
    }

    /** Whether the class declares its members with annotations rather than by reflection. */
    static boolean annotated(Class<?> type) {
        return type.isAnnotationPresent(ExposedType.class);
    }

    /** The Python name the class asks for, or Java's simple name when it asks for none. */
    static String typeName(Class<?> type) {
        ExposedType declared = type.getAnnotation(ExposedType.class);
        if (declared == null || declared.name().isEmpty()) {
            return type.getSimpleName();
        }
        return declared.name();
    }

    /** The exposed methods python calls {@code name}, or an empty list. */
    static List<Method> methodsNamed(Class<?> type, String name) {
        Surface surface = surfaceOf(type);
        return surface == null ? List.of() : surface.methods.getOrDefault(name, List.of());
    }

    /** The zero-argument method behind a readable attribute, or null. */
    static Method getterNamed(Class<?> type, String name) {
        Surface surface = surfaceOf(type);
        return surface == null ? null : surface.getters.get(name);
    }

    /** The one-argument method behind a writable attribute, or null. */
    static Method setterNamed(Class<?> type, String name) {
        Surface surface = surfaceOf(type);
        return surface == null ? null : surface.setters.get(name);
    }

    private static Surface surfaceOf(Class<?> type) {
        if (!annotated(type)) {
            return null;
        }
        return SURFACES.computeIfAbsent(type, Exposed::scan);
    }

    private static Surface scan(Class<?> type) {
        Surface surface = new Surface();
        for (Class<?> walk = type; walk != null && walk != Object.class; walk = walk.getSuperclass()) {
            for (Method method : walk.getDeclaredMethods()) {
                if (method.isBridge() || method.isSynthetic()) {
                    continue;
                }
                exposedMethod(surface, method);
                exposedGet(surface, method);
                exposedSet(surface, method);
            }
        }
        return surface;
    }

    private static void exposedMethod(Surface surface, Method method) {
        ExposedMethod exposed = method.getAnnotation(ExposedMethod.class);
        if (exposed == null) {
            return;
        }
        open(method);
        String[] names = exposed.names();
        if (names.length == 0) {
            names = new String[] {method.getName()};
        }
        for (String name : names) {
            surface.methods.computeIfAbsent(name, one -> new ArrayList<>()).add(method);
        }
    }

    private static void exposedGet(Surface surface, Method method) {
        ExposedGet exposed = method.getAnnotation(ExposedGet.class);
        if (exposed == null || method.getParameterCount() != 0) {
            return;
        }
        open(method);
        surface.getters.putIfAbsent(attributeName(exposed.name(), method, "get", "is"), method);
    }

    private static void exposedSet(Surface surface, Method method) {
        ExposedSet exposed = method.getAnnotation(ExposedSet.class);
        if (exposed == null || method.getParameterCount() != 1) {
            return;
        }
        open(method);
        surface.setters.putIfAbsent(attributeName(exposed.name(), method, "set"), method);
    }

    /**
     * The attribute an accessor names: the annotation's own name, else the bean spelling.
     *
     * <p>{@code getColor} and {@code isReady} are {@code color} and {@code ready}; a method that has no
     * {@code get} / {@code is} / {@code set} prefix keeps its name, which is what an author who writes
     * {@code @ExposedGet} on {@code color()} means.
     */
    private static String attributeName(String declared, Method method, String... prefixes) {
        if (!declared.isEmpty()) {
            return declared;
        }
        for (String prefix : prefixes) {
            String property = JavaMembers.propertyName(method.getName(), prefix);
            if (property != null) {
                return property;
            }
        }
        return method.getName();
    }

    /**
     * Let reflection reach a member Java would refuse from outside its package.
     *
     * <p>{@code trySetAccessible} answers false rather than throwing when a module does not open the
     * package, so an exposed member that a module guards still fails at the call with the JVM's own
     * {@code IllegalAccessException} — the same boundary the unannotated path meets.
     */
    private static void open(Method method) {
        if (!Modifier.isPublic(method.getModifiers())
                || !Modifier.isPublic(method.getDeclaringClass().getModifiers())) {
            method.trySetAccessible();
        }
    }

    /** One class's declared surface. */
    private static final class Surface {
        private final Map<String, List<Method>> methods = new LinkedHashMap<>();
        private final Map<String, Method> getters = new LinkedHashMap<>();
        private final Map<String, Method> setters = new LinkedHashMap<>();
    }
}
