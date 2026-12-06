package org.python.javaclass;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import org.python.core.ModuleFinder;
import org.python.core.PyObject;
import org.python.core.PyRaise;
import org.python.core.PyRuntime;
import org.python.core.Slots;

/**
 * The Java half of the import system, installed as a finder rather than wired into the runtime.
 *
 * <p>{@code org.python.core} stays ignorant of Java: {@link PyRuntime} asks its registered finders for a
 * dotted name in order, and {@link #PACKAGES} answers for the ones that are Java packages. The embedding
 * module calls {@link #install()} at start up, and that call is the only place the two halves of the
 * product meet — which is what lets a build of Jython3 without {@code javainterop} still run Python.
 */
public final class JavaInterop {

    /** A package the JVM can name becomes a module; anything else is not this finder's business. */
    private static final ModuleFinder PACKAGES =
            dotted -> JavaPackage.exists(dotted) ? JavaPackage.of(dotted) : null;

    /** The Jython 2.7 compatibility module for creating Java arrays. */
    private static final ModuleFinder JARRAY =
            dotted -> dotted.equals("jarray") ? JArrayModule.newModule() : null;

    private static volatile boolean installed;

    private JavaInterop() {
    }

    /** Make {@code java.util} and every other package on the JVM importable. Safe to call twice. */
    public static void install() {
        if (!installed) {
            synchronized (JavaInterop.class) {
                if (!installed) {
                    PyRuntime.addModuleFinder(PACKAGES);
                    PyRuntime.addModuleFinder(JARRAY);
                    installed = true;
                }
            }
        }
    }

    /**
     * Make class path entries the JVM was not started with visible to {@code import}.
     *
     * <p>{@code jy3 -cp} is how a user names a jar or a directory of classes that is on neither the
     * JVM's command line nor the module path. Two halves have to learn about it: the package index
     * that answers {@code import pkg}, and the loader a class is fetched through. Both are
     * {@link PackageIndex}'s, and this is the one call that hands the entries over.
     *
     * <p>Call it before the first Java import; an entry that does not exist is skipped, as it is by
     * {@code java -cp} itself.
     */
    public static void addClassPath(List<String> entries) {
        PackageIndex.addClassPath(entries);
    }

    /**
     * The loader the entries given to {@link #addClassPath} are fetched through.
     *
     * <p>A program that stands in for {@code jy3} should set it as the thread's context class loader:
     * that is the loader the JVM's own lookups — {@link java.sql.DriverManager}, {@link
     * java.util.ServiceLoader} — consult, and without it a jar on {@code -cp} is visible to {@code
     * import java} but invisible to them.
     */
    public static ClassLoader classLoader() {
        return PackageIndex.classLoader();
    }

    /**
     * Turn a Java {@code Throwable} into the Python exception of the same name.
     *
     * <p>Its class is the {@link PyJavaType} of the Java class, so {@code e.__class__.__name__} is
     * {@code IllegalStateException} and an uncaught one reports {@code java.lang.IllegalStateException}.
     * {@code Throwable} inherits from Python's {@code Exception}, so the ordinary
     * {@code except Exception} clause reaches across the boundary too. A {@code PyRaise} coming back out
     * of a Java method — because Java called a Python callable, which raised — is passed through
     * unchanged, so a Python exception keeps its identity on the round trip.
     */
    static PyRaise causedBy(Throwable failure) {
        if (failure instanceof PyRaise python) {
            return python;
        }
        return PyRaise.of(new PyJavaThrowable(failure));
    }

    /**
     * A Python value wearing a Java interface.
     *
     * <p>Java's functional interfaces are what a Python caller most wants to satisfy — a comparator, a
     * listener, a {@code Function} — and {@link Proxy} is the JVM's own way to implement an interface at
     * run time, so no bytecode generation is needed here. {@code equals}, {@code hashCode} and
     * {@code toString} go to the value as well, because a proxy that answered them from {@code Object}
     * would surprise anyone who put one in a set.
     *
     * <p>Two shapes are worth distinguishing, because they answer a method call differently. A
     * <em>callable</em> — a function, a lambda, a bound method — has no members to look up, so every
     * abstract method of the interface is forwarded to it; that is what makes a lambda a
     * {@code Function} or a {@code Runnable}. A <em>namespace</em> — a Python instance or a dictionary
     * of methods — is asked for each method by name, which is what lets one namespace implement an
     * interface with four methods in it. A name the namespace does not have is a Java failure rather
     * than a Python one: it is Java that called a method which does not exist, unless the interface
     * supplies a default.
     */
    public static <I> I proxy(PyObject value, Class<I> face) {
        ClassLoader loader = face.getClassLoader() == null
                ? JavaInterop.class.getClassLoader()
                : face.getClassLoader();
        return face.cast(Proxy.newProxyInstance(loader, new Class<?>[] {face}, new ToJava(value, face)));
    }

    /**
     * A Python value wearing every interface a Python class names.
     *
     * <p>{@link #proxy} is the public one-face form. A class like {@code class Runnable(Thing, Runnable)}
     * names more than one, and the proxy also implements {@link PythonProxy} so that handing the object
     * back to Python returns the same value rather than a fresh wrapper.
     */
    static Object proxyInterfaces(PyObject value, Class<?>[] faces) {
        Class<?>[] all = new Class<?>[faces.length + 1];
        all[0] = PythonProxy.class;
        System.arraycopy(faces, 0, all, 1, faces.length);
        ClassLoader loader = faces[0].getClassLoader() == null
                ? JavaInterop.class.getClassLoader()
                : faces[0].getClassLoader();
        return Proxy.newProxyInstance(loader, all, new ToJava(value, faces[0]));
    }

    /** One interface, one Python value, every abstract method forwarded to it or looked up on it. */
    private record ToJava(PyObject value, Class<?> face) implements InvocationHandler {

        @Override
        public Object invoke(Object proxy, Method method, Object[] arguments) throws Throwable {
            Object[] given = arguments == null ? new Object[0] : arguments;
            String name = method.getName();
            if (method.getDeclaringClass() == PythonProxy.class) {
                return name.equals("jy3$python")
                        ? (given.length == 0 ? value : null)
                        : null;
            }
            if (given.length == 0 && name.equals("toString")) {
                return Slots.str(value);
            }
            if (given.length == 0 && name.equals("hashCode")) {
                return Long.valueOf(value.hash());
            }
            if (given.length == 1 && name.equals("equals")) {
                return proxy == given[0];
            }
            PyObject callable = memberOrNull(name);
            if (callable == null) {
                if (method.isDefault()) {
                    // A default method is Java's own code, so a namespace that only supplies the
                    // abstract methods still gets the interface's default behaviour.
                    return InvocationHandler.invokeDefault(proxy, method, arguments);
                }
                throw new AbstractMethodError(
                        face.getName() + " has no member '" + name + "' in " + value.getType().name());
            }
            PyObject[] wrapped = new PyObject[given.length];
            for (int i = 0; i < given.length; i++) {
                wrapped[i] = JavaConvert.toPython(given[i]);
            }
            PyObject result = Slots.call(callable, wrapped, null);
            if (method.getReturnType() == void.class) {
                return null;
            }
            Object converted = JavaConvert.toJava(result, method.getReturnType());
            if (converted == JavaConvert.NO_CONVERSION) {
                throw new ClassCastException(
                        face.getName() + "." + name + "() cannot return " + result.getType().name());
            }
            return converted;
        }

        /**
         * The Python callable for one interface method: the value's member of that name, or the value
         * itself when it is callable.
         *
         * <p>A dictionary is a method table, so its entries are looked up by name just like an
         * instance's attributes. Missing members answer null so the caller can decide whether a
         * default method applies before reporting {@link AbstractMethodError}.
         */
        private PyObject memberOrNull(String name) {
            PyObject member = JavaConvert.interfaceMember(value, name);
            if (member != null) {
                return member;
            }
            return JavaConvert.isCallable(value) ? value : null;
        }
    }
}
