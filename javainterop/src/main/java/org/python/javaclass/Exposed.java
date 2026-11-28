package org.python.javaclass;

import java.lang.reflect.Field;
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

    /** The field behind a readable attribute, or null. */
    static Field readableField(Class<?> type, String name) {
        Surface surface = surfaceOf(type);
        return surface == null ? null : surface.readable.get(name);
    }

    /** The one-argument method behind a writable attribute, or null. */
    static Method setterNamed(Class<?> type, String name) {
        Surface surface = surfaceOf(type);
        return surface == null ? null : surface.setters.get(name);
    }

    /** The field behind a writable attribute, or null. */
    static Field writableField(Class<?> type, String name) {
        Surface surface = surfaceOf(type);
        return surface == null ? null : surface.writable.get(name);
    }

    /** The zero-argument method that deletes an attribute, or null. */
    static Method deleterNamed(Class<?> type, String name) {
        Surface surface = surfaceOf(type);
        return surface == null ? null : surface.deleters.get(name);
    }

    /** The static methods annotated {@link ExposedNew}, or an empty list. */
    static List<Method> newMethods(Class<?> type) {
        Surface surface = surfaceOf(type);
        return surface == null ? List.of() : surface.news;
    }

    /** The static methods annotated {@link ExposedClassMethod} under {@code name}, or empty. */
    static List<Method> classMethodsNamed(Class<?> type, String name) {
        Surface surface = surfaceOf(type);
        return surface == null ? List.of() : surface.classMethods.getOrDefault(name, List.of());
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
                exposedNew(surface, method);
                exposedClassMethod(surface, method);
                exposedGet(surface, method);
                exposedSet(surface, method);
                exposedDelete(surface, method);
            }
            for (Field field : walk.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                exposedField(surface, field);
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

    private static void exposedNew(Surface surface, Method method) {
        if (method.getAnnotation(ExposedNew.class) == null) {
            return;
        }
        open(method);
        surface.news.add(method);
    }

    private static void exposedClassMethod(Surface surface, Method method) {
        ExposedClassMethod exposed = method.getAnnotation(ExposedClassMethod.class);
        if (exposed == null) {
            return;
        }
        open(method);
        String[] names = exposed.names();
        if (names.length == 0) {
            names = new String[] {method.getName()};
        }
        for (String name : names) {
            surface.classMethods.computeIfAbsent(name, one -> new ArrayList<>()).add(method);
        }
    }

    private static void exposedGet(Surface surface, Method method) {        ExposedGet exposed = method.getAnnotation(ExposedGet.class);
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

    private static void exposedDelete(Surface surface, Method method) {
        ExposedDelete exposed = method.getAnnotation(ExposedDelete.class);
        if (exposed == null || method.getParameterCount() != 0) {
            return;
        }
        open(method);
        surface.deleters.putIfAbsent(attributeName(exposed.name(), method, "del"), method);
    }

    /**
     * A field can carry one or both of the accessor annotations; the field's own name is the default.
     *
     * <p>Unlike a method there is no prefix to strip, so an empty {@code name} keeps the field name,
     * which is the only spelling an author could mean. A final field is not offered for writing because
     * reflection's write would fail anyway and the failure would arrive without a Python-shaped reason.
     */
    private static void exposedField(Surface surface, Field field) {
        String name = null;
        ExposedGet readable = field.getAnnotation(ExposedGet.class);
        if (readable != null) {
            trySetAccessible(field);
            name = readable.name().isEmpty() ? field.getName() : readable.name();
            surface.readable.putIfAbsent(name, field);
        }
        ExposedSet writable = field.getAnnotation(ExposedSet.class);
        if (writable != null && !Modifier.isFinal(field.getModifiers())) {
            trySetAccessible(field);
            surface.writable.putIfAbsent(
                    writable.name().isEmpty() ? field.getName() : writable.name(), field);
        }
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

    /** The field's counterpart of {@link #open}: same rule, same JVM refusal when it cannot be granted. */
    private static void trySetAccessible(Field field) {
        if (!Modifier.isPublic(field.getModifiers())
                || !Modifier.isPublic(field.getDeclaringClass().getModifiers())) {
            field.trySetAccessible();
        }
    }

    /** One class's declared surface. */
    private static final class Surface {
        private final Map<String, List<Method>> methods = new LinkedHashMap<>();
        private final Map<String, List<Method>> classMethods = new LinkedHashMap<>();
        private final List<Method> news = new ArrayList<>();
        private final Map<String, Method> getters = new LinkedHashMap<>();
        private final Map<String, Method> setters = new LinkedHashMap<>();
        private final Map<String, Method> deleters = new LinkedHashMap<>();
        private final Map<String, Field> readable = new LinkedHashMap<>();
        private final Map<String, Field> writable = new LinkedHashMap<>();
    }
}
