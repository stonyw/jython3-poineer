package org.python.javaclass;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.python.core.PyBoundMethod;
import org.python.core.PyClass;
import org.python.core.PyForeignType;
import org.python.core.PyNone;
import org.python.core.PyObject;
import org.python.core.PyTuple;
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
        String name = "org.python.javaclass.PySubclass$" + (counter++);
        byte[] bytes = new ClassFile(name, base.javaClass()).toBytes();
        try {
            Class<?> made = MethodHandles.privateLookupIn(JavaSubclass.class, MethodHandles.lookup())
                    .defineClass(bytes);
            GENERATED.put(kind, made);
            return made;
        } catch (IllegalAccessException | LinkageError refused) {
            throw Slots.typeError(
                    "cannot generate a subclass of %s: %s: %s", base.javaClass().getName(),
                    refused.getClass().getSimpleName(), refused.getMessage());
        }
    }

    /** The class file writer, limited to the shapes this generator emits. */
    private static final class ClassFile {

        private static final int ACC_PUBLIC = 0x0001;
        private static final int ACC_PRIVATE = 0x0002;
        private static final int ACC_SUPER = 0x0020;

        private final String thisName;
        private final Class<?> superclass;
        private final ByteArrayOutputStream pool = new ByteArrayOutputStream();
        private final Map<String, Integer> constants = new HashMap<>();
        private final List<byte[]> methods = new ArrayList<>();
        private int nextConstant = 1;

        ClassFile(String thisName, Class<?> superclass) {
            this.thisName = thisName;
            this.superclass = superclass;
        }

        byte[] toBytes() {
            int proxyInterface = classConstant("org/python/javaclass/PythonProxy");
            int thisClass = classConstant(internalName(thisName));
            int superClass = classConstant(internalName(superclass.getName()));
            int field = addField(
                    "jy3$python", "Lorg/python/core/PyObject;");
            addGetSet(field);
            addConstructors();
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
                out.writeShort(1);
                out.writeShort(proxyInterface);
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
                // A package-private constructor is only callable from the same package, and the
                // generated class lives in `org.python.javaclass`, so it cannot be bridged.
                if (!Modifier.isPublic(modifiers) && !Modifier.isProtected(modifiers)) {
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
