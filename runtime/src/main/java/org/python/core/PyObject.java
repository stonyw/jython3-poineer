package org.python.core;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/**
 * Root of the Jython3 object model, and the place every Python slot is declared.
 *
 * The type is held in a field instead of being inferred from the Java class, because a Python-level
 * subclass (M3) has to report its own type without a Java subclass existing.
 *
 * A slot that this type does not implement answers {@link Slots#DECLINED} rather than throwing, and the
 * protocol in {@link Slots} turns that into the complaint the operator makes. The one exception is the
 * two-way protocol — {@link #binaryOp}, {@link #reflectedOp}, {@link #inplaceOp}, {@link #unaryOp} and
 * {@link #richCompare} — where CPython's own refusal is the value {@link PyNotImplemented} and a decline
 * has to be in that currency for the other operand's turn to make sense. {@code hash} and {@code eq}
 * keep throwing/returning definite answers because they sit under {@code PyDict} and {@code PySet},
 * where a refusal would have nowhere to go.
 */
public abstract class PyObject {

    /** Set by every constructor; only {@link PyType}'s registry rewrites it, to close the
     *  "type is an instance of type" cycle. */
    protected PyType type;

    protected PyObject() {
    }

    protected PyObject(PyType type) {
        this.type = type;
    }

    public final PyType getType() {
        return type;
    }

    /**
     * This value as the type that declares an inherited method expects its receiver to look like.
     *
     * <p>{@link Members} walks a value's type in lookup order, so a {@code bool} is answered by the
     * methods {@code int} declares — and those bodies read an integer's storage. In CPython the question
     * does not arise, because a bool <em>is</em> an int object with two more display rules; here the two
     * are separate Java classes, so crossing that gap in an inheritance walk means handing over the
     * value the body was written for. A value that has no such gap, which is every value but {@code bool},
     * answers for itself.
     *
     * @param declaring the type whose table the method was found in
     */
    PyObject adaptedFor(PyType declaring) {
        return this;
    }

    // --- slots: arithmetic -------------------------------------------------------------

    /**
     * {@code self op other}: the operand's own slot.
     *
     * @return the result, or {@link PyNotImplemented} to decline; {@link Slots} then asks the other
     *     operand's reflected slot and raises {@code TypeError} if that declines too
     */
    public PyObject binaryOp(BinaryOp op, PyObject other) {
        return PyNotImplemented.INSTANCE;
    }

    /**
     * {@code other op self}: the reflected half of the same operator, {@code other}'s
     * {@code __radd__} and so on. Declining by default is what lets {@code 1 + 2.0} be a float and
     * {@code "a" + 1} be an error.
     */
    public PyObject reflectedOp(BinaryOp op, PyObject other) {
        return PyNotImplemented.INSTANCE;
    }

    /**
     * The in-place slot ({@code __iadd__}), which Python consults before falling back to
     * {@link #binaryOp}. A type whose values are immutable — every type here until a user-defined
     * class can be mutable — inherits that fallback.
     */
    public PyObject inplaceOp(BinaryOp op, PyObject other) {
        return PyNotImplemented.INSTANCE;
    }

    /**
     * The builtin half of {@code x.__add__(y)}: what the slot answers before any subclass is asked.
     *
     * <p>A wrapper copied into a type's dictionary is reached by name — {@code str.__add__} or a
     * {@code super()} call — and must run the value's own operation rather than dispatch back through
     * the class, which the virtual {@link #binaryOp} does and would otherwise call itself forever.
     */
    PyObject baseBinaryOp(BinaryOp op, PyObject other) {
        return binaryOp(op, other);
    }

    /** The builtin half of {@code x.__eq__(y)}: the value's comparison, with no subclass dispatch. */
    PyObject baseCompare(CompareOp op, PyObject other) {
        return richCompare(op, other);
    }

    /**
     * {@code format(self, spec)} for a value whose type is a Java class with no Python-level
     * {@code __format__} to look up.
     *
     * <p>The built-in families answer through {@link Formats#apply}; a value that refuses formatting
     * — an unresolved forward reference, whose text would be a plausible lie — answers with the
     * complaint here, before the generic writer runs.
     */
    PyObject formatSpec(PyObject spec) {
        return Slots.DECLINED;
    }

    /**
     * The name a failed concatenation quotes — {@code list} for {@code [1] + ()} — or null for the
     * types whose refusal is the generic operand message.
     *
     * <p>CPython's sequence slots decline for a right operand of another type, so a class that writes
     * {@code __radd__} still answers ({@code [1] + UserList([2])} is the UserList's); only once both
     * operands have declined does the concatenation name the left type in its {@code TypeError}.
     */
    String concatenationName() {
        return null;
    }

    /** {@code -self}, {@code ~self}, {@code not self}: see {@link UnaryOp}. */
    public PyObject unaryOp(UnaryOp op) {
        return PyNotImplemented.INSTANCE;
    }

    /**
     * {@code self cmp other}, with {@code cmp} one of CPython's six rich-comparison slots.
     *
     * <p>{@code object_richcompare} answers equality only between a value and itself and declines
     * everything else, so {@code lambda: None == ALWAYS_EQ} reaches {@code ALWAYS_EQ.__eq__}; a value
     * class that gives {@link #eq} content of its own keeps answering through it, since its CPython
     * counterpart writes a {@code tp_richcompare} of its own.
     */
    public PyObject richCompare(CompareOp cmp, PyObject other) {
        switch (cmp) {
            case EQ:
                if (this == other) {
                    return PyBool.TRUE;
                }
                return identityEq()
                        ? PyNotImplemented.INSTANCE
                        : PyBool.of(eq(other));
            case NE:
                if (this == other) {
                    return PyBool.FALSE;
                }
                return identityEq()
                        ? PyNotImplemented.INSTANCE
                        : PyBool.of(!eq(other));
            default:
                return PyNotImplemented.INSTANCE;
        }
    }

    /** Whether this value class leaves {@link #eq} as the identity it starts as. */
    private boolean identityEq() {
        return IDENTITY_EQ.get(getClass());
    }

    private static final ClassValue<Boolean> IDENTITY_EQ =
            new ClassValue<>() {
                @Override
                protected Boolean computeValue(Class<?> type) {
                    try {
                        return type.getMethod("eq", PyObject.class).getDeclaringClass()
                                == PyObject.class;
                    } catch (NoSuchMethodException missing) {
                        return Boolean.FALSE;
                    }
                }
            };

    /**
     * {@code self cmp other} for a type that can put its values in a total order.
     *
     * @param signal negative, zero or positive, as {@code self} sorts before, with or after {@code other}
     */
    protected static PyObject ordered(CompareOp cmp, int signal) {
        return switch (cmp) {
            case LT -> PyBool.of(signal < 0);
            case LE -> PyBool.of(signal <= 0);
            case GT -> PyBool.of(signal > 0);
            case GE -> PyBool.of(signal >= 0);
            case EQ -> PyBool.of(signal == 0);
            case NE -> PyBool.of(signal != 0);
        };
    }

    // --- slots: container protocol -----------------------------------------------------

    /**
     * {@code len(self)}; a refusal means the value has no length.
     *
     * <p>For a value whose class was written in Python this is {@code slot_sq_length} asking the namespace:
     * a class that files {@code None} under the name is not asking the question to go unanswered, because
     * {@code maybe_call_special_no_args} calls what it found and the call machinery refuses — so {@code
     * __len__ = None} says {@code 'NoneType' object is not callable} rather than {@code has no len()}.
     */
    public PyObject length() {
        if (Specials.lookUp(getType(), "__len__") == PyNone.INSTANCE) {
            return Slots.call(PyNone.INSTANCE, new PyObject[0], null);
        }
        return Specials.invoke(this, "__len__");
    }

    /**
     * {@code bool(self)}: a refusal lets {@link Slots} fall back to {@link #length()}.
     *
     * <p>{@code slot_nb_bool} asks the same namespace, but with somewhere to record that the name was found
     * and was {@code None}, and refuses by naming the class when it did. A filed {@code None} is therefore a
     * third answer besides the two a {@code __bool__} usually gives, and is not the same as declaring
     * nothing.
     */
    public PyObject truth() {
        if (Specials.lookUp(getType(), "__bool__") == PyNone.INSTANCE) {
            throw Slots.typeError(
                    "'%s' cannot be interpreted as a boolean", getType().filedName());
        }
        return Specials.invoke(this, "__bool__");
    }

    /** {@code self[key]}, including slices. */
    public PyObject getItem(PyObject key) {
        return Slots.DECLINED;
    }

    /**
     * {@code self[key] = value}. The result is discarded by Python; the {@code null} that a
     * mutation returns here becomes {@code None} in {@link Slots}.
     */
    public PyObject setItem(PyObject key, PyObject value) {
        return Slots.DECLINED;
    }

    public PyObject delItem(PyObject key) {
        return Slots.DECLINED;
    }

    /** {@code item in self}. */
    public PyObject contains(PyObject item) {
        return Slots.DECLINED;
    }

    /** {@code iter(self)}: an iterator over this value, or a refusal. */
    public PyObject iterator() {
        return Slots.DECLINED;
    }

    // --- slots: attributes and calls ---------------------------------------------------

    /**
     * {@code self.name}, looked up on the value itself for the builtin types.
     *
     * <p>A refusal here is not yet a missing attribute: {@link Slots} answers {@code object}'s own names
     * after it, which is how every value reads {@code __class__} without declaring it. See
     * {@link ClassAttribute}.
     */
    public PyObject getAttr(String name) {
        return Slots.DECLINED;
    }

    /**
     * {@code object.__getattribute__(self, name)}: the read that never consults a declared {@code
     * __getattribute__}.
     *
     * <p>Only a class Python wrote can declare that hook, and {@link PyInstance} overrides this to do the
     * generic walk itself. Every other value answers through {@link Slots#getAttr}, which is already the
     * generic read for it, so the two spellings of the same name agree.
     */
    PyObject genericGetAttr(String name) {
        return Slots.getAttr(this, name);
    }

    /**
     * {@code self.name = value}, for the values whose type declares no attribute writing of its own.
     *
     * <p>That is CPython's {@code tp_setattro == PyObject_GenericSetAttr}, and almost every built-in type is
     * one: the refusal a program sees for {@code (1,).__doc__ = 'x'} is {@link GenericAttributes}' answer
     * about the descriptor {@code tuple} files, not a complaint from this class about a name it does not
     * know. A type with storage to keep — an instance of a class Python wrote, an exception, a module —
     * overrides this and says where the name goes.
     */
    public PyObject setAttr(String name, PyObject value) {
        GenericAttributes.write(this, name, value);
        return PyNone.INSTANCE;
    }

    /**
     * The cells a class that wrote {@code __slots__} laid out for this value, keyed by the class that
     * declared each one.
     *
     * <p>An {@link PyInstance} keeps its own map because a class a Python statement built is the usual
     * shape; this one is for the other shape: a value of a class written under a built-in — {@code
     * class Number(complex): __slots__ = ['prec']} — whose own storage is the value it was born with.
     * Null until a field is first written, which is why a value whose class declared no slots pays
     * nothing.
     */
    private java.util.Map<SlotKey, PyObject> slotFields;

    /** One declared field: the class that laid it out and the name it gave it. */
    record SlotKey(PyType owner, String name) {}

    /**
     * {@code self.name} for a field the value's class declared in {@code __slots__} — CPython's {@code
     * T_OBJECT_EX} offset, which this runtime keeps in a storage of its own beside the attributes a value
     * can list.
     *
     * <p>Reached only through the {@code member_descriptor} the class files, so the name is already known
     * to be one of those fields, and an empty one is the {@code AttributeError} the getter of that offset
     * answers with rather than a missing attribute the class dictionary would have to be asked about.
     */
    PyObject slotValue(String name) {
        throw Slots.attributeError(
                "'%s' object has no attribute '%s'", getType().filedName(), name);
    }

    /** {@code self.name = value} for a slot, with null for the {@code del} that empties the field. */
    void writeSlot(String name, PyObject value) {
        throw Slots.attributeError(
                "'%s' object has no attribute '%s'", getType().filedName(), name);
    }

    /**
     * The same read asked by the class that filed the descriptor, because CPython's descriptor carries an
     * offset rather than a name.
     *
     * <p>{@code class Base: __slots__ = ("a",)} and {@code class Sub(Base): __slots__ = ("a",)} keep two
     * cells, so {@code sub.a} and {@code Base.__dict__["a"].__get__(sub)} reach different ones even
     * though both are spelled {@code a}. A store keyed by name alone cannot tell them apart, so the
     * descriptor hands its owner over too. The default forwards to the name-keyed pair for the value
     * shapes that keep one storage under the names their class filed.
     */
    PyObject slotValue(PyType owner, String name) {
        PyObject held = slotFields == null ? null : slotFields.get(new SlotKey(owner, name));
        if (held == null) {
            throw Slots.attributeError(
                    "'%s' object has no attribute '%s'", getType().filedName(), name);
        }
        return held;
    }

    /**
     * The writing half of {@link #slotValue(PyType, String)}.
     *
     * <p>{@code del} is the same call with nothing handed over, and its refusal is the bare name: the
     * {@code member_descriptor}'s delete has no attribute sentence of its own.
     */
    void writeSlot(PyType owner, String name, PyObject value) {
        SlotKey key = new SlotKey(owner, name);
        if (value == null) {
            if (slotFields == null || slotFields.get(key) == null) {
                throw Slots.attributeError("%s", name);
            }
            slotFields.remove(key);
            return;
        }
        if (slotFields == null) {
            slotFields = new java.util.HashMap<>();
        }
        slotFields.put(key, value);
    }

    /**
     * The dictionary a generic write puts a name into — {@code _PyObject_ComputedDictPointer} and its
     * managed-dict cousin, which CPython reaches as a pointer and so reads as absent for a value whose type
     * keeps no storage.
     *
     * <p>Asked only after {@link PyType#hasValueDict()} has said this value's class stores one, so the two
     * together are the answer to {@code dictptr == NULL} and the reason a class with {@code __slots__} is
     * refused by name instead of gaining an attribute. A value with storage of its own overrides this; the
     * built-in types that have none answer null and are refused.
     */
    PyDict attributeStore() {
        return null;
    }

    /**
     * Replaces the dictionary {@link #attributeStore()} answers with: the write half of {@code
     * self.__dict__ = value}. Only a value shape that keeps storage of its own overrides this.
     */
    void replaceAttributeStore(PyDict store) {
        throw Slots.attributeError(
                "'%s' object has no attribute '__dict__'", getType().filedName());
    }

    /**
     * Whether {@code name} is one this value's own class files, rather than one {@code object} answers.
     *
     * <p>The question is only asked about {@code __class__}, and only a class built at Python level can
     * answer it: such a class may file a member under that name, which CPython's lookup then treats as an
     * ordinary attribute and writes to the instance dictionary instead of swapping the type, or may own
     * every write outright through {@code __setattr__} or {@code __delattr__}. A built-in type files
     * nothing, so {@link Slots} runs {@link ClassAttribute}'s rule for its values.
     */
    boolean filedByItsClass(String name) {
        return false;
    }

    /**
     * This value as the method form of {@code LOAD_ATTR} hands it to {@code CALL}.
     *
     * <p>Only a member CPython leaves unbound in that form answers differently: the copy exists so that a
     * refusal about its argument list is written under the class declaring the method rather than under
     * the class the read was made from, which is the difference between {@code e.with_traceback()} and
     * {@code m = e.with_traceback; m()}. Everything else is already bound by the read itself, or is not a
     * method at all.
     */
    PyObject methodForm() {
        return this;
    }

    /**
     * This value's storage given the class {@code x.__class__ = Y} put on it.
     *
     * <p>Only an exception has anything beside the pointer to keep in step: it holds its class twice, once
     * for {@code type(e)} and once as the class whose {@code __init__} and name the display reads.
     */
    void reassignedTo(PyType kind) {
        type = kind;
    }

    /**
     * {@code del self.name}, which is a slot of its own in this runtime rather than {@code setAttr(name,
     * null)}: CPython distinguishes an attribute that can be set to {@code None} from one that can be
     * removed, and a type that supports only the first must not answer the second.
     *
     * <p>The default is the other half of {@link #setAttr}'s, and reaches the same descriptor the write does
     * — CPython hands it {@code NULL} through {@code tp_descr_set} rather than taking a different road,
     * which is why {@code del e.args} answers in the words of the field rather than as a missing attribute.
     */
    public PyObject delAttr(String name) {
        GenericAttributes.delete(this, name);
        return PyNone.INSTANCE;
    }

    /**
     * {@code self(*args, **kwNames)}: the calling convention of CPython's vectorcall, where the
     * keyword values are the {@code kwNames.length} entries at the end of {@code args}.
     *
     * <p>The refusal belongs to the value that cannot answer a call rather than to the call site, because
     * {@link PyNotImplemented} is a legal <em>answer</em>: {@code b'ab'.__eq__('ab')} hands one back, and a
     * caller that read it as "not callable" would report {@code 'method-wrapper' object is not callable}
     * about a method that was called. A type that overrides this is callable; everything else says so in
     * CPython's words here.
     *
     * @param kwNames interned keyword names, or null when every argument is positional
     */
    public PyObject call(PyObject[] args, PyTuple kwNames) {
        throw Slots.typeError("'%s' object is not callable", getType().filedName());
    }

    /**
     * Whether the value has a call slot, which is the whole of what {@code callable()} asks.
     *
     * <p>CPython reads {@code tp_call}, a field its own type layout fills in only for a class that
     * implements the slot, so this is a question about the value's class rather than about a call it might
     * one day refuse. The default answer is no, and every class that overrides {@link #call} says yes
     * beside it; a {@link PyInstance} is the one value whose answer is not its class's, because a class
     * that declares no {@code __call__} has no slot to run.
     */
    public boolean isCallable() {
        return false;
    }

    /** Python {@code hash()}. */
    public long hash() {
        throw PyRaise.raise(ExceptionTypes.TYPE_ERROR,
                "unhashable type: '" + type.name() + "'");
    }

    /**
     * {@code object.__hash__(self)}: CPython's {@code _Py_HashPointer}, which hashes the object rather
     * than its value.
     *
     * <p>This is the default slot, and a class that names {@code object.__hash__} — the reference's own
     * metadata does, and {@code _pydecimal} does for a NaN — must get the pointer answer, not a call back
     * into its own {@code __hash__}. {@link #hash()} is the Python-level question; this one never asks it.
     */
    public long identityHash() {
        return System.identityHashCode(this);
    }

    /** Serial handed out by {@link #identity()} on first use; zero means "not asked yet". */
    private long identitySerial;

    private static final java.util.concurrent.atomic.AtomicLong IDENTITY_SERIALS =
            new java.util.concurrent.atomic.AtomicLong(0x1000);

    /**
     * {@code id(obj)}: a number unique among the objects alive at the same time.
     *
     * <p>The reference uses the address, so two different objects never share it while both live.
     * {@link #identityHash()} is a 32-bit hash and collisions are possible; anything that memoizes by
     * identity — {@code pickle}'s memo is the important one — needs the unique number, not the hash.
     */
    public long identity() {
        long serial = identitySerial;
        if (serial != 0) {
            return serial;
        }
        synchronized (this) {
            if (identitySerial == 0) {
                identitySerial = IDENTITY_SERIALS.getAndIncrement();
            }
            return identitySerial;
        }
    }

    /** Python {@code ==}, for the cases where the answer is definite. */
    public boolean eq(PyObject other) {
        return this == other;
    }

    @Override
    public final boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof PyObject o)) {
            return false;
        }
        // A Java map asks the key it is probing (`this`) whether it equals the key it holds (`o`).
        // CPython's dict does the opposite: `PyObject_RichCompareBool(startkey, key, Py_EQ)` asks the
        // *stored* key first and only reflects onto the probing key when the stored one declines. That
        // order is observable — a stored key whose `__eq__` deletes a class attribute has to run it on a
        // lookup that then misses — so the comparison is handed over with the stored key on the left.
        return Slots.compareTrue(CompareOp.EQ, o, this);
    }

    /** The int form of {@link #hash()}, for use as a Java key. */
    @Override
    public int hashCode() {
        long h = hash();
        return (int) (h ^ (h >>> 32));
    }

    /** Python {@code str()}: what {@code print} shows. */
    public String str() {
        return repr();
    }

    /**
     * What {@code str(x)} hands back when it is not a str already.
     *
     * <p>CPython's {@code PyObject_Str} returns the object {@code __str__} answered as-is, so a str
     * subclass written there reaches the caller unchanged; the string-only {@link #str()} cannot carry
     * that, which is why the identity-aware callers go through here.
     */
    public PyObject strObject() {
        return PyStr.of(str());
    }

    /**
     * What {@code repr(x)} and {@code ascii(x)} hand back.
     *
     * <p>Same rule as {@link #strObject()}: an answer that is already a str — subclass included — is
     * returned rather than copied.
     */
    public PyObject reprObject() {
        return PyStr.of(repr());
    }

    /** Python {@code repr()}. */
    public String repr() {
        // CPython 3.14 writes the module too, but keeps it off for builtins: `<object object at …>`.
        return "<" + type.displayName() + " object at 0x"
                + Integer.toHexString(System.identityHashCode(this)) + ">";
    }

    /**
     * The containers whose {@code repr} is running on this thread: CPython's {@code Py_ReprEnter} /
     * {@code Py_ReprLeave} pair, which is one set per thread state.
     *
     * <p>A list can hold itself, and {@code repr} has to answer {@code '[[...]]'} rather than walk the
     * cycle until the stack ends. CPython keeps the identity of every container whose display is being
     * built; a container met again inside its own display is written as {@code [...]} or {@code {...}}.
     * Java's identity is what the entry has to be keyed on, since two equal lists are two displays.
     */
    private static final ThreadLocal<Set<PyObject>> REPR_STACK =
            ThreadLocal.withInitial(() -> Collections.newSetFromMap(new IdentityHashMap<>()));

    /** {@code Py_ReprEnter}: whether this value is already being displayed further up this thread. */
    static boolean enteringRepr(PyObject value) {
        return !REPR_STACK.get().add(value);
    }

    /** {@code Py_ReprLeave}: the display of this value is finished. */
    static void leavingRepr(PyObject value) {
        REPR_STACK.get().remove(value);
    }

    @Override
    public final String toString() {
        return repr();
    }
}
