package org.python.javaclass;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.python.core.PyBoundMethod;
import org.python.core.PyClass;
import org.python.core.PyForeignType;
import org.python.core.PyInstance;
import org.python.core.PyNone;
import org.python.core.PyObject;
import org.python.core.PyTuple;
import org.python.core.PyType;
import org.python.core.Slots;

/**
 * The generated Java subclass a Python class over a Java class is built from.
 *
 * <p>The JVM has no way to add a superclass to a class after the fact, so the only honest route is a
 * class file: one is written here, extending the Java class and carrying a {@link PythonProxy} field,
 * then defined through {@link MethodHandles.Lookup#defineClass}. Writing the class file directly keeps
 * the dependency list empty — the JDK's bytecode library is not exported — and the format needed is
 * small: constructors first, and later the method overrides.
 *
 * <p>The generated class is cached per Python class, because a class is a stable thing in Python and
 * generating a second JVM class would give its values a second identity to Java.
 */
final class JavaSubclass {

    /** One generated Java class per Python class. Identity, because a class is its own key. */
    private static final Map<PyClass, Class<?>> GENERATED = new IdentityHashMap<>();

    /**
     * The super bridges of each generated class, by Python name and by Java name.
     *
     * <p>A Python override that wants the Java body cannot call the method virtually — that call would
     * come straight back to the override. The generated class therefore carries a second, uniquely named
     * method per overridden signature whose body is an {@code invokespecial} of the base method, and this
     * table is how {@code super()} finds them once the class is defined.
     */
    private static final Map<PyClass, Map<String, List<Method>>> SUPER = new IdentityHashMap<>();

    /** The lookup a generated class would be defined with, per base, or null when its package refuses. */
    private static final Map<Class<?>, MethodHandles.Lookup> HOME = new ConcurrentHashMap<>();

    private static int counter;

    private JavaSubclass() {
    }

    /**
     * Build the Java object and the Python value that share one identity.
     *
     * <p>The Java object is constructed first, because Java requires a superclass constructor to run
     * before anything else; the Python value is attached immediately afterwards. The Python initialiser
     * then runs from {@code Classes.construct} through the class's own {@code __init__}.
     */
    static PyObject allocate(
            PyJavaType base, PyClass kind, PyObject[] args, PyTuple kwNames) {
        requireAbstractMethods(base.javaClass(), interfacesOf(kind), kind);
        Class<?> generated = generatedClass(base, kind);
        Constructor<?>[] constructors = generated.getConstructors();
        if (constructors.length == 0) {
            throw Slots.typeError(
                    "%s has no constructor a subclass may call", base.javaClass().getName());
        }
        Overloads.Construction call =
                Overloads.selectConstructor(kind.name(), List.of(constructors), args,
                        keywordNames(kwNames));
        PyJavaInstance instance = new PyJavaInstance(kind);
        Object target;
        try {
            target = call.constructor().newInstance(call.arguments());
        } catch (InvocationTargetException failure) {
            throw JavaInterop.causedBy(failure.getTargetException());
        } catch (ReflectiveOperationException refused) {
            throw Slots.typeError(
                    "cannot construct %s: %s", kind.name(), refused.getMessage());
        }
        instance.attach(target);
        if (target instanceof PythonProxy proxy) {
            proxy.jy3$python(instance);
        }
        return instance;
    }

    /**
     * A Python class that names only interfaces is a {@link java.lang.reflect.Proxy}.
     *
     * <p>Interfaces have no constructor and no storage, so generating a class would add nothing Java's
     * own proxy does not already do. The proxy also implements {@link PythonProxy}, which is what makes
     * the value handed back to Python the same wrapper. Abstract methods still have to be declared by
     * the Python class before the value exists; otherwise this is a failure at instantiation, as Jython
     * reports it, rather than a later failure inside a Java call.
     */
    static PyObject allocateInterface(
            PyJavaType base, PyClass kind, PyObject[] args, PyTuple kwNames) {
        List<Class<?>> faces = interfacesOf(kind);
        if (faces.isEmpty()) {
            throw Slots.typeError("%s names no Java interface", kind.name());
        }
        requireAbstractMethods(null, faces, kind);
        if (args.length > 0 && !kind.declaresPythonMember("__init__")) {
            throw Slots.typeError("%s() takes no arguments", kind.name());
        }
        PyJavaInstance instance = new PyJavaInstance(kind);
        Object proxy = JavaInterop.proxyInterfaces(instance, faces.toArray(new Class<?>[0]));
        instance.attach(proxy);
        if (proxy instanceof PythonProxy python) {
            python.jy3$python(instance);
        }
        return instance;
    }

    /**
     * The methods a subclass may override: public and protected instance methods of the class chain,
     * plus package-private ones when the generated class shares their package.
     *
     * <p>{@link Class#getMethods()} sees only public members, but an abstract protected method still has
     * to be filled in or the generated class cannot be instantiated. Walking {@code getDeclaredMethods}
     * covers both; the nearest declaration of a signature wins, as Java's own lookup does. Java's access
     * rules make a package-private method inherited only inside its own package, so the test is the
     * package of the class that declared the method against the package the class is generated into —
     * not the package of the base as a whole, because a superclass may sit elsewhere.
     */
    private static List<Method> inheritableMethods(Class<?> type, String generatedPackage) {
        List<Method> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            boolean samePackage = generatedPackage != null
                    && generatedPackage.equals(packageOf(current.getName()));
            for (Method method : current.getDeclaredMethods()) {
                int modifiers = method.getModifiers();
                if (Modifier.isPrivate(modifiers)
                        || Modifier.isStatic(modifiers)
                        || method.isBridge()
                        || method.isSynthetic()) {
                    continue;
                }
                boolean visible = Modifier.isPublic(modifiers) || Modifier.isProtected(modifiers);
                if (!visible && !samePackage) {
                    continue;
                }
                String key = method.getName()
                        + ClassFile.methodDescriptor(
                                method.getParameterTypes(), method.getReturnType());
                if (seen.add(key)) {
                    out.add(method);
                }
            }
        }
        return out;
    }

    /** The package a binary name belongs to, or the empty string for the unnamed one. */
    private static String packageOf(String binaryName) {
        int dot = binaryName.lastIndexOf('.');
        return dot < 0 ? "" : binaryName.substring(0, dot);
    }

    /** The package the generated class for {@code base} lives in. */
    private static String generatedPackage(Class<?> base) {
        return publiclyNamed(base) ? "org.python.javaclass" : packageOf(base.getName());
    }

    /**
     * Whether an outside caller may name {@code type}, which is what reflection requires to reach it.
     *
     * <p>Every enclosing class counts: {@code Outer$Inner} is no more reachable than {@code Outer}.
     */
    private static boolean publiclyNamed(Class<?> type) {
        for (Class<?> current = type; current != null; current = current.getEnclosingClass()) {
            if (!Modifier.isPublic(current.getModifiers())) {
                return false;
            }
        }
        return true;
    }

    /** Whether a class is private, to its nestmates only, and so cannot be named by generated code. */
    private static boolean privatelyNamed(Class<?> type) {
        for (Class<?> current = type; current != null; current = current.getEnclosingClass()) {
            if (Modifier.isPrivate(current.getModifiers())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether a Python class may extend {@code type} at all.
     *
     * <p>A public class is reachable from the interop package, as before. A package-private one is only
     * reachable by a class generated into its own package, so the question is whether the module system
     * lets this runtime define a class there. {@code java.util}'s package-private collections answer no,
     * which keeps the refusal that always applied to them.
     */
    static boolean canSubclass(Class<?> type) {
        if (privatelyNamed(type)) {
            return false;
        }
        return publiclyNamed(type) || canDefineIn(type);
    }

    /** The lookup that defines a class alongside {@code base}, or null when its package refuses. */
    private static MethodHandles.Lookup home(Class<?> base) {
        return HOME.computeIfAbsent(base, type -> {
            try {
                return MethodHandles.privateLookupIn(type, MethodHandles.lookup());
            } catch (IllegalAccessException | RuntimeException refused) {
                return null;
            }
        });
    }

    /** Whether {@code base}'s package accepts a generated class, which package-private access needs. */
    static boolean canDefineIn(Class<?> base) {
        return home(base) != null;
    }

    /** The public Java interfaces in this Python class's order, in MRO order without duplicates. */
    static List<Class<?>> interfacesOf(PyClass kind) {
        List<Class<?>> faces = new ArrayList<>();
        for (org.python.core.PyType owner : kind.mro()) {
            if (owner instanceof PyJavaType java && java.javaClass().isInterface()) {
                Class<?> face = java.javaClass();
                if (Modifier.isPublic(face.getModifiers()) && !faces.contains(face)) {
                    faces.add(face);
                }
            }
        }
        return faces;
    }

    /**
     * Refuse an instance while an abstract method still has no Python implementation.
     *
     * <p>Java reports an unimplemented abstract method when it is called, but a Python class that
     * claims to implement an interface and then leaves a method out is already wrong when it is
     * instantiated. Reporting it here, as {@link AbstractMethodError} crossed into Python, keeps the
     * failure at the line that made the object.
     */
    private static void requireAbstractMethods(Class<?> base, List<Class<?>> faces, PyClass kind) {
        List<Class<?>> owners = new ArrayList<>();
        if (base != null) {
            owners.add(base);
        }
        owners.addAll(faces);
        String generatedPackage = base == null ? null : generatedPackage(base);
        Set<String> seen = new HashSet<>();
        for (Class<?> owner : owners) {
            List<Method> declared = owner.isInterface()
                    ? List.of(owner.getMethods())
                    : inheritableMethods(owner, generatedPackage);
            for (Method method : declared) {
                if (!Modifier.isAbstract(method.getModifiers())
                        || Modifier.isStatic(method.getModifiers())) {
                    continue;
                }
                String key = method.getName() + ClassFile.methodDescriptor(
                        method.getParameterTypes(), method.getReturnType());
                if (!seen.add(key) || kind.declaresPythonMember(method.getName())) {
                    continue;
                }
                if (owner.isInterface() && base != null && concreteIn(base, method)) {
                    // The Java superclass already has a body, so naming the interface beside it does
                    // not make the method Python's to implement.
                    continue;
                }
                throw JavaInterop.causedBy(new AbstractMethodError(
                        owner.getName() + "." + method.getName() + " is abstract and "
                                + kind.name() + " does not override it"));
            }
        }
    }

    /** Whether {@code base} has a body for this signature, inherited or declared. */
    private static boolean concreteIn(Class<?> base, Method method) {
        try {
            Method found = base.getMethod(method.getName(), method.getParameterTypes());
            return !Modifier.isAbstract(found.getModifiers());
        } catch (NoSuchMethodException absent) {
            return false;
        }
    }

    /** The initialiser a Python class over a Java class inherits from the Java constructor. */    static PyObject initializer(PyObject value) {
        return new PyBoundMethod(
                value == null ? PyNone.INSTANCE : value,
                "__init__",
                (self, args, kwNames) -> PyNone.INSTANCE);
    }

    /** The trailing keyword names of a vectorcall list, as Java strings. */
    private static String[] keywordNames(PyTuple kwNames) {
        if (kwNames == null) {
            return null;
        }
        String[] out = new String[kwNames.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = ((org.python.core.PyStr) kwNames.at(i)).getValue();
        }
        return out;
    }

    /** The generated class for this Python class, writing and defining it on first use. */
    static synchronized Class<?> generatedClass(PyJavaType base, PyClass kind) {
        Class<?> known = GENERATED.get(kind);
        if (known != null) {
            return known;
        }
        Class<?> parent = base.javaClass();
        try {
            // A package-private base can only be named from its own package, so the generated class
            // moves there when the module system allows it. A public base keeps the interop package,
            // which is always open to this runtime and needs no cooperation from the base's module.
            MethodHandles.Lookup lookup = publiclyNamed(parent)
                    ? MethodHandles.privateLookupIn(JavaSubclass.class, MethodHandles.lookup())
                    : home(parent);
            String packageName = packageOf(lookup.lookupClass().getName());
            String name = (packageName.isEmpty() ? "" : packageName + ".")
                    + "PySubclass$" + (counter++);
            ClassFile generated = new ClassFile(name, parent, kind);
            Class<?> made = lookup.defineClass(generated.toBytes());
            GENERATED.put(kind, made);
            SUPER.put(kind, bridgesOf(made, generated.superBridges()));
            return made;
        } catch (IllegalAccessException | LinkageError refused) {
            throw Slots.typeError(
                    "cannot generate a subclass of %s: %s: %s", parent.getName(),
                    refused.getClass().getSimpleName(), refused.getMessage());
        }
    }

    /** The bridge methods of a defined class, under every name {@code super()} may ask for. */
    private static Map<String, List<Method>> bridgesOf(
            Class<?> made, List<ClassFile.SuperBridge> bridges) {
        Map<String, List<Method>> byName = new HashMap<>();
        for (ClassFile.SuperBridge bridge : bridges) {
            Method method;
            try {
                method = made.getDeclaredMethod(bridge.name(), bridge.parameters());
            } catch (NoSuchMethodException impossible) {
                throw new IllegalStateException(impossible);
            }
            byName.computeIfAbsent(bridge.pythonName(), name -> new ArrayList<>()).add(method);
            if (!bridge.javaName().equals(bridge.pythonName())) {
                byName.computeIfAbsent(bridge.javaName(), name -> new ArrayList<>()).add(method);
            }
        }
        return byName;
    }

    /**
     * The Java implementation {@code super().name} should reach, bound to {@code value}.
     *
     * <p>The bridge is invoked reflectively with the Java object as receiver, so its body runs
     * {@code invokespecial} against the class that declared the base method. Invoking the original
     * method instead would dispatch back to the Python override, which is the one answer {@code super}
     * exists to avoid.
     */
    static PyObject superMember(String name, PyObject value) {
        if (!(value instanceof PyInstance instance)) {
            return null;
        }
        PyType type = value.getType();
        if (!(type instanceof PyClass kind) || !(instance instanceof PyJavaInstance java)) {
            return null;
        }
        Map<String, List<Method>> byName = SUPER.get(kind);
        if (byName == null) {
            return null;
        }
        List<Method> bridges = byName.get(name);
        Object target = java.target();
        if (bridges == null || target == null) {
            return null;
        }
        return new PyBoundMethod(
                value, name, (self, args, kwNames) ->
                        Overloads.call(name, bridges, args, kwNames, target));
    }

    /** The class file writer, limited to the shapes this generator emits. */
    private static final class ClassFile {

        private static final int ACC_PUBLIC = 0x0001;
        private static final int ACC_PRIVATE = 0x0002;
        private static final int ACC_SUPER = 0x0020;

        private final String thisName;
        private final Class<?> superclass;
        private final PyClass kind;
        private final String thisPackage;
        private final ByteArrayOutputStream pool = new ByteArrayOutputStream();
        private final Map<String, Integer> constants = new HashMap<>();
        private final List<byte[]> methods = new ArrayList<>();
        private final List<SuperBridge> superBridges = new ArrayList<>();
        private int nextConstant = 1;

        ClassFile(String thisName, Class<?> superclass, PyClass kind) {
            this.thisName = thisName;
            this.superclass = superclass;
            this.kind = kind;
            this.thisPackage = packageOf(thisName);
        }

        /** Whether this generated class lives in {@code type}'s package, where Java inherits access. */
        private boolean sharesPackage(Class<?> type) {
            return thisPackage.equals(packageOf(type.getName()));
        }

        /** Whether this generated class may name {@code type} in its constant pool. */
        private boolean mayName(Class<?> type) {
            return publiclyNamed(type) || sharesPackage(type);
        }

        /** A method of the generated class that calls one base implementation non-virtually. */
        record SuperBridge(
                String pythonName, String javaName, String name, Class<?>[] parameters) {}

        List<SuperBridge> superBridges() {
            return superBridges;
        }

        byte[] toBytes() {
            int proxyInterface = classConstant("org/python/javaclass/PythonProxy");
            int thisClass = classConstant(internalName(thisName));
            int superClass = classConstant(internalName(superclass.getName()));
            List<Integer> implemented = new ArrayList<>();
            implemented.add(proxyInterface);
            for (Class<?> face : interfacesOf(kind)) {
                if (!face.isAssignableFrom(superclass)) {
                    implemented.add(classConstant(internalName(face.getName())));
                }
            }
            int field = addField(
                    "jy3$python", "Lorg/python/core/PyObject;");
            addGetSet(field);
            addConstructors();
            addOverrides();
            try {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                DataOutputStream out = new DataOutputStream(bytes);
                out.writeInt(0xCAFEBABE);
                out.writeShort(0);
                // Version 49 leaves the verifier on the old rules, which do not require a
                // StackMapTable for the one branch an override may carry.
                out.writeShort(49);
                out.writeShort(nextConstant);
                out.write(pool.toByteArray());
                out.writeShort(ACC_PUBLIC | ACC_SUPER);
                out.writeShort(thisClass);
                out.writeShort(superClass);
                out.writeShort(implemented.size());
                for (int face : implemented) {
                    out.writeShort(face);
                }
                out.writeShort(1);
                out.writeShort(ACC_PRIVATE);
                out.writeShort(utf8("jy3$python"));
                out.writeShort(utf8("Lorg/python/core/PyObject;"));
                out.writeShort(0);
                out.writeShort(methods.size());
                for (byte[] method : methods) {
                    out.write(method);
                }
                out.writeShort(0);
                out.flush();
                return bytes.toByteArray();
            } catch (IOException impossible) {
                throw new IllegalStateException(impossible);
            }
        }

        private int addField(String name, String descriptor) {
            int field = utf8(name);
            int desc = utf8(descriptor);
            return addNameAndType(field, desc);
        }

        private void addGetSet(int field) {
            int name = utf8("jy3$python");
            int desc = utf8("Lorg/python/core/PyObject;");
            int ref = addFieldref(classConstant(internalName(thisName)), field);
            int setRef = ref;

            // public PyObject jy3$python() { return this.jy3$python; }
            ByteArrayOutputStream getter = new ByteArrayOutputStream();
            emit(getter, 0x2a); // aload_0
            emit(getter, 0xb4); // getfield
            writeShort(getter, ref);
            emit(getter, 0xb0); // areturn
            addMethod(ACC_PUBLIC, "jy3$python", "()Lorg/python/core/PyObject;", 1, 1, getter);

            // public void jy3$python(PyObject value) { this.jy3$python = value; }
            ByteArrayOutputStream setter = new ByteArrayOutputStream();
            emit(setter, 0x2a); // aload_0
            emit(setter, 0x2b); // aload_1
            emit(setter, 0xb5); // putfield
            writeShort(setter, setRef);
            emit(setter, 0xb1); // return
            addMethod(
                    ACC_PUBLIC, "jy3$python", "(Lorg/python/core/PyObject;)V", 2, 2, setter);
        }

        private void addConstructors() {
            for (Constructor<?> constructor : superclass.getDeclaredConstructors()) {
                int modifiers = constructor.getModifiers();
                if (Modifier.isPrivate(modifiers) || constructor.isSynthetic()) {
                    continue;
                }
                // A package-private constructor is callable only from the same package; the generated
                // class lives there whenever the base itself is package-private.
                if (!Modifier.isPublic(modifiers)
                        && !Modifier.isProtected(modifiers)
                        && !sharesPackage(superclass)) {
                    continue;
                }
                Class<?>[] parameters = constructor.getParameterTypes();
                String descriptor = methodDescriptor(parameters, void.class);
                ByteArrayOutputStream code = new ByteArrayOutputStream();
                emit(code, 0x2a); // aload_0
                int slot = 1;
                for (Class<?> parameter : parameters) {
                    emitLoad(code, parameter, slot);
                    slot += slots(parameter);
                }
                emit(code, 0xb7); // invokespecial
                writeShort(
                        code,
                        addMethodref(
                                classConstant(internalName(superclass.getName())),
                                utf8("<init>"),
                                utf8(descriptor)));
                emit(code, 0xb1); // return
                addMethod(ACC_PUBLIC, "<init>", descriptor, slot, slot, code);
            }
        }

        /**
         * The visible methods the Python class overrides, one generated method per Java signature.
         *
         * <p>Java chooses an overload before the call, so every signature of a name Python declares is
         * generated. What the method body does is bridge the call: read the Python value, convert the
         * arguments, call the Python member, and convert the answer back. A call during a superclass
         * constructor — before the Python value is attached — falls back to the Java implementation,
         * which is the only behaviour available at that point.
         */
        private void addOverrides() {
            Set<String> done = new HashSet<>();
            int pyField = addFieldref(
                    classConstant(internalName(thisName)),
                    addField("jy3$python", "Lorg/python/core/PyObject;"));
            List<Method> candidates = new ArrayList<>(inheritableMethods(superclass, thisPackage));
            for (Class<?> face : interfacesOf(kind)) {
                for (Method method : face.getMethods()) {
                    candidates.add(method);
                }
            }
            for (Method method : candidates) {
                int modifiers = method.getModifiers();
                if (Modifier.isStatic(modifiers)
                        || Modifier.isFinal(modifiers)
                        || method.isBridge()
                        || method.isSynthetic()) {
                    continue;
                }
                String pythonName = pythonName(method);
                if (!kind.declaresPythonMember(pythonName)) {
                    continue;
                }
                Class<?>[] parameters = method.getParameterTypes();
                String descriptor = methodDescriptor(parameters, method.getReturnType());
                if (!done.add(method.getName() + descriptor)) {
                    continue;
                }
                boolean javaBody = !Modifier.isAbstract(modifiers)
                        && !method.getDeclaringClass().isInterface()
                        && mayName(method.getDeclaringClass());
                addOverride(method, pythonName, descriptor, parameters, javaBody, pyField);
                if (javaBody) {
                    addSuperBridge(method, pythonName, descriptor, parameters);
                }
            }
        }

        /**
         * The bridge {@code super().name} calls: the same arguments, then the base body non-virtually.
         *
         * <p>{@code invokespecial} names the class that declared the method, so it reaches that
         * implementation even though the generated class overrides it. The bridge is public and uniquely
         * named so {@link Overloads} can choose among overloads by the arguments Python passed.
         */
        private void addSuperBridge(
                Method method, String pythonName, String descriptor, Class<?>[] parameters) {
            String bridgeName = "jy3$super$" + superBridges.size();
            ByteArrayOutputStream code = new ByteArrayOutputStream();
            emit(code, 0x2a); // aload_0
            int slot = 1;
            for (Class<?> parameter : parameters) {
                emitLoad(code, parameter, slot);
                slot += slots(parameter);
            }
            emit(code, 0xb7); // invokespecial
            writeShort(
                    code,
                    addMethodref(
                            classConstant(internalName(method.getDeclaringClass().getName())),
                            utf8(method.getName()),
                            utf8(descriptor)));
            emitReturn(code, method.getReturnType());
            addMethod(ACC_PUBLIC, bridgeName, descriptor, slot, slot, code);
            superBridges.add(
                    new SuperBridge(pythonName, method.getName(), bridgeName, parameters));
        }

        /**
         * The Python member that answers a Java method.
         *
         * <p>{@code __str__}, {@code __eq__} and {@code __hash__} are Python's names for the contract
         * every Java object has. A class that writes them is overriding {@code toString}, {@code equals}
         * and {@code hashCode}, so those three Java methods are generated under the Python name.
         */
        private String pythonName(Method method) {
            if (kind.declaresPythonMember(method.getName())) {
                return method.getName();
            }
            Class<?>[] parameters = method.getParameterTypes();
            if (method.getName().equals("toString")
                    && parameters.length == 0
                    && method.getReturnType() == String.class) {
                return "__str__";
            }
            if (method.getName().equals("equals")
                    && parameters.length == 1
                    && parameters[0] == Object.class
                    && method.getReturnType() == boolean.class) {
                return "__eq__";
            }
            if (method.getName().equals("hashCode")
                    && parameters.length == 0
                    && method.getReturnType() == int.class) {
                return "__hash__";
            }
            return method.getName();
        }

        private void addOverride(
                Method method, String pythonName, String descriptor, Class<?>[] parameters,
                boolean javaBody, int pyField) {
            ByteArrayOutputStream code = new ByteArrayOutputStream();
            emit(code, 0x2a); // aload_0
            emit(code, 0xb4); // getfield
            writeShort(code, pyField);
            int branchAt = code.size();
            emit(code, 0xc7); // ifnonnull
            writeShort(code, 0); // patched below
            int maxLocals = 1;
            for (Class<?> parameter : parameters) {
                maxLocals += slots(parameter);
            }
            if (javaBody) {
                // The Java implementation, used only before the Python value is attached.
                emit(code, 0x2a); // aload_0
                int slot = 1;
                for (Class<?> parameter : parameters) {
                    emitLoad(code, parameter, slot);
                    slot += slots(parameter);
                }
                emit(code, 0xb7); // invokespecial
                writeShort(
                        code,
                        addMethodref(
                                classConstant(internalName(method.getDeclaringClass().getName())),
                                utf8(method.getName()),
                                utf8(descriptor)));
                emitReturn(code, method.getReturnType());
            } else {
                emit(code, 0x12); // ldc
                code.write(stringConstant(pythonName + descriptor));
                emit(code, 0xb8); // invokestatic
                writeShort(
                        code,
                        addMethodref(
                                classConstant("org/python/javaclass/JavaSubclassSupport"),
                                utf8("abstractError"),
                                utf8("(Ljava/lang/String;)Ljava/lang/RuntimeException;")));
                emit(code, 0xbf); // athrow
            }

            int dispatchAt = code.size();
            int offset = dispatchAt - branchAt;
            byte[] partial = code.toByteArray();
            partial[branchAt + 1] = (byte) (offset >>> 8);
            partial[branchAt + 2] = (byte) offset;
            ByteArrayOutputStream dispatch = new ByteArrayOutputStream();
            dispatch.writeBytes(partial);

            emit(dispatch, 0x2a); // aload_0
            emit(dispatch, 0x12); // ldc
            dispatch.write(stringConstant(pythonName));
            emit(dispatch, 0x12); // ldc
            dispatch.write(stringConstant(descriptor));
            pushInt(dispatch, parameters.length);
            emit(dispatch, 0xbd); // anewarray
            writeShort(dispatch, classConstant("java/lang/Object"));
            for (int i = 0; i < parameters.length; i++) {
                emit(dispatch, 0x59); // dup
                pushInt(dispatch, i);
                emitLoad(dispatch, parameters[i], argumentSlots(parameters, i));
                box(dispatch, parameters[i]);
                emit(dispatch, 0x53); // aastore
            }
            emit(dispatch, 0xb8); // invokestatic
            writeShort(
                    dispatch,
                    addMethodref(
                            classConstant("org/python/javaclass/JavaSubclassSupport"),
                            utf8("invoke"),
                            utf8("(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;"
                                    + "[Ljava/lang/Object;)Ljava/lang/Object;")));
            unbox(dispatch, method.getReturnType());
            addMethod(ACC_PUBLIC, method.getName(), descriptor, 8 + 2 * parameters.length,
                    maxLocals, dispatch);
        }

        private static int argumentSlots(Class<?>[] parameters, int upTo) {
            int slot = 1;
            for (int i = 0; i < upTo; i++) {
                slot += slots(parameters[i]);
            }
            return slot;
        }

        private static void pushInt(ByteArrayOutputStream code, int value) {
            if (value >= -1 && value <= 5) {
                emit(code, 0x03 + value); // iconst_<n>
            } else if (value >= Byte.MIN_VALUE && value <= Byte.MAX_VALUE) {
                emit(code, 0x10); // bipush
                code.write(value);
            } else if (value >= Short.MIN_VALUE && value <= Short.MAX_VALUE) {
                emit(code, 0x11); // sipush
                writeShort(code, value);
            } else {
                emit(code, 0x12); // ldc
                writeShort(code, 0);
            }
        }

        private void box(ByteArrayOutputStream code, Class<?> type) {
            if (!type.isPrimitive()) {
                return;
            }
            String owner;
            String descriptor;
            if (type == int.class) {
                owner = "java/lang/Integer";
                descriptor = "(I)Ljava/lang/Integer;";
            } else if (type == long.class) {
                owner = "java/lang/Long";
                descriptor = "(J)Ljava/lang/Long;";
            } else if (type == float.class) {
                owner = "java/lang/Float";
                descriptor = "(F)Ljava/lang/Float;";
            } else if (type == double.class) {
                owner = "java/lang/Double";
                descriptor = "(D)Ljava/lang/Double;";
            } else if (type == boolean.class) {
                owner = "java/lang/Boolean";
                descriptor = "(Z)Ljava/lang/Boolean;";
            } else if (type == char.class) {
                owner = "java/lang/Character";
                descriptor = "(C)Ljava/lang/Character;";
            } else if (type == byte.class) {
                emit(code, 0x91); // i2b
                owner = "java/lang/Integer";
                descriptor = "(I)Ljava/lang/Integer;";
            } else {
                emit(code, 0x93); // i2s
                owner = "java/lang/Integer";
                descriptor = "(I)Ljava/lang/Integer;";
            }
            emit(code, 0xb8); // invokestatic
            writeShort(code, addMethodref(classConstant(owner), utf8("valueOf"), utf8(descriptor)));
        }

        private void unbox(ByteArrayOutputStream code, Class<?> type) {
            if (type == void.class) {
                emit(code, 0x57); // pop
                emit(code, 0xb1); // return
                return;
            }
            if (!type.isPrimitive()) {
                emit(code, 0xc0); // checkcast
                writeShort(code, classConstant(internalName(type.isArray()
                        ? type.getName().replace('.', '/')
                        : type.getName())));
                emit(code, 0xb0); // areturn
                return;
            }
            String owner;
            String name;
            String descriptor;
            if (type == boolean.class) {
                owner = "java/lang/Boolean";
                name = "booleanValue";
                descriptor = "()Z";
            } else if (type == char.class) {
                owner = "java/lang/Character";
                name = "charValue";
                descriptor = "()C";
            } else {
                owner = "java/lang/Number";
                name = type.getName() + "Value";
                descriptor = "()" + descriptor(type);
            }
            emit(code, 0xc0); // checkcast
            writeShort(code, classConstant(owner));
            emit(code, 0xb6); // invokevirtual
            writeShort(code, addMethodref(classConstant(owner), utf8(name), utf8(descriptor)));
            switch (descriptor(type)) {
                case "Z", "C", "B", "S", "I" -> emit(code, 0xac); // ireturn
                case "J" -> emit(code, 0xad); // lreturn
                case "F" -> emit(code, 0xae); // freturn
                default -> emit(code, 0xaf); // dreturn
            }
        }

        private static void emitReturn(ByteArrayOutputStream code, Class<?> type) {
            if (type == void.class) {
                emit(code, 0xb1);
            } else if (type == long.class) {
                emit(code, 0xad);
            } else if (type == float.class) {
                emit(code, 0xae);
            } else if (type == double.class) {
                emit(code, 0xaf);
            } else if (type.isPrimitive()) {
                emit(code, 0xac);
            } else {
                emit(code, 0xb0);
            }
        }

        private int stringConstant(String value) {
            int text = utf8(value);
            return add("S:" + value, 8, data -> data.writeShort(text));
        }

        private void addMethod(
                int access, String name, String descriptor, int maxStack, int maxLocals,
                ByteArrayOutputStream code) {
            try {
                ByteArrayOutputStream method = new ByteArrayOutputStream();
                DataOutputStream out = new DataOutputStream(method);
                out.writeShort(access);
                out.writeShort(utf8(name));
                out.writeShort(utf8(descriptor));
                out.writeShort(1);
                out.writeShort(utf8("Code"));
                byte[] body = code.toByteArray();
                out.writeInt(12 + body.length);
                out.writeShort(maxStack);
                out.writeShort(maxLocals);
                out.writeInt(body.length);
                out.write(body);
                out.writeShort(0);
                out.writeShort(0);
                out.flush();
                methods.add(method.toByteArray());
            } catch (IOException impossible) {
                throw new IllegalStateException(impossible);
            }
        }

        // --- constant pool -------------------------------------------------------------

        private int utf8(String value) {
            return add("U:" + value, 1, data -> data.writeUTF(value));
        }

        private int classConstant(String internalName) {
            int name = utf8(internalName);
            return add("C:" + internalName, 7, data -> data.writeShort(name));
        }

        private int addNameAndType(int name, int descriptor) {
            return add(
                    "N:" + name + ":" + descriptor,
                    12,
                    data -> {
                        data.writeShort(name);
                        data.writeShort(descriptor);
                    });
        }

        private int addFieldref(int owner, int nameAndType) {
            return add(
                    "F:" + owner + ":" + nameAndType,
                    9,
                    data -> {
                        data.writeShort(owner);
                        data.writeShort(nameAndType);
                    });
        }

        private int addMethodref(int owner, int name, int descriptor) {
            int nameAndType = addNameAndType(name, descriptor);
            return add(
                    "M:" + owner + ":" + nameAndType,
                    10,
                    data -> {
                        data.writeShort(owner);
                        data.writeShort(nameAndType);
                    });
        }

        private interface Writer {
            void write(DataOutputStream data) throws IOException;
        }

        private int add(String key, int tag, Writer body) {
            Integer known = constants.get(key);
            if (known != null) {
                return known;
            }
            int index = nextConstant++;
            constants.put(key, index);
            try {
                DataOutputStream data = new DataOutputStream(pool);
                data.writeByte(tag);
                body.write(data);
                data.flush();
            } catch (IOException impossible) {
                throw new IllegalStateException(impossible);
            }
            return index;
        }

        // --- bytecode ------------------------------------------------------------------

        private static void emit(ByteArrayOutputStream out, int opcode) {
            out.write(opcode);
        }

        private static void writeShort(ByteArrayOutputStream out, int value) {
            out.write((value >>> 8) & 0xff);
            out.write(value & 0xff);
        }

        private static void emitLoad(ByteArrayOutputStream out, Class<?> type, int slot) {
            if (type == long.class) {
                emit(out, 0x16); // lload
                out.write(slot);
            } else if (type == float.class) {
                emit(out, 0x17); // fload
                out.write(slot);
            } else if (type == double.class) {
                emit(out, 0x18); // dload
                out.write(slot);
            } else if (type.isPrimitive()) {
                emit(out, 0x15); // iload
                out.write(slot);
            } else {
                emit(out, 0x19); // aload
                out.write(slot);
            }
        }

        private static int slots(Class<?> type) {
            return type == long.class || type == double.class ? 2 : 1;
        }

        private static String internalName(String name) {
            return name.replace('.', '/');
        }

        private static String methodDescriptor(Class<?>[] parameters, Class<?> returnType) {
            StringBuilder out = new StringBuilder("(");
            for (Class<?> parameter : parameters) {
                out.append(descriptor(parameter));
            }
            return out.append(')').append(descriptor(returnType)).toString();
        }

        private static String descriptor(Class<?> type) {
            if (type == void.class) {
                return "V";
            }
            if (type == boolean.class) {
                return "Z";
            }
            if (type == byte.class) {
                return "B";
            }
            if (type == char.class) {
                return "C";
            }
            if (type == short.class) {
                return "S";
            }
            if (type == int.class) {
                return "I";
            }
            if (type == long.class) {
                return "J";
            }
            if (type == float.class) {
                return "F";
            }
            if (type == double.class) {
                return "D";
            }
            if (type.isArray()) {
                return type.getName().replace('.', '/');
            }
            return "L" + internalName(type.getName()) + ";";
        }
    }
}
