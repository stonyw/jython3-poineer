package org.python.core;

/**
 * The slot protocols: the rules for who gets asked, in what order, and what the message says when
 * nobody answers.
 *
 * Every method here is a translation of CPython's {@code Objects/typeobject.c} of the same name,
 * kept out of {@link PyObject} because the order of attempts is the part worth reading once, and
 * because a value's own slot methods ({@link PyObject#binaryOp} and friends) should stay busy
 * answering for their type instead of negotiating with the other operand.
 *
 * Two rules from CPython are reproduced rather than approximated. The left operand is asked first
 * and the right operand's reflected slot only after a refusal — with the exception of a proper
 * subclass on the right, which CPython asks first and {@link #compare} does too. And a refusal of
 * those two-way slots is {@link PyNotImplemented}, never an error: only the protocol knows whether
 * both sides declined.
 *
 * <p>A third rule is visible in every message here: a type is named by {@link PyType#filedName()}, the
 * name it is written down as, and not by the bare half Python reads as {@code __name__}. For all but a
 * named sequence the two are one string, and for that one the difference is the whole of the report —
 * {@code 'sys.version_info' object has no attribute 'nope'}.
 */
public final class Slots {

    /**
     * What a slot answers when the type behind the value fills that slot with nothing.
     *
     * <p>It is deliberately not {@link PyNotImplemented}. For the slots that run the reflected-operator
     * protocol — the {@code nb_*} and {@code sq_compare} families and their reflected twins — CPython's
     * refusal <em>is</em> that value, and {@link #binary}, {@link #unary} and {@link #compare} read it as
     * one. Every other slot is a function that simply returns what it was given: {@code PyObject_GetItem}
     * hands back whatever {@code mp_subscript} answered, so {@code {"k": NotImplemented}["k"]} reads the
     * value, while the same answer from a type with no subscript at all is {@code 'dict' object is not
     * subscriptable}. Sharing one object between the two made the first look like the second.
     *
     * <p>Public because a value defined outside this package still has to decline: the Java interop's
     * wrappers override {@link PyObject#getAttr} and the container slots, and the only way one of them can
     * say "ask the next one" is to answer with this marker. A {@link PyNotImplemented} from such an
     * override is the value, exactly as it is for a dict holding it.
     */
    public static final PyObject DECLINED = new Declined();

    /** A marker with no Python-visible behaviour: a value reaching it from Python code is a bug. */
    private static final class Declined extends PyObject {

        @Override
        public String repr() {
            return "<slot declination>";
        }
    }

    /**
     * Whether an answer declines a question that runs the reflected protocol. Both currencies count:
     * {@link #DECLINED} for a Java slot with no body behind it, {@link PyNotImplemented} for a slot — built
     * in or written in Python — that answered with the value CPython itself reads as a decline.
     */
    static boolean declined(PyObject answer) {
        return answer == DECLINED || answer == PyNotImplemented.INSTANCE;
    }

    private Slots() {
    }

    /**
     * {@code left op right}: CPython's three attempts, in its order.
     *
     * <p>Usually the left operand answers and the right one is never asked. The exception is a right
     * operand whose type is a proper subclass of the left operand's and which writes the reflected half
     * of the pair — {@code 1 // B(1)} for a {@code B(int)} with an {@code __rfloordiv__}. CPython calls
     * that reflected method first, so the subclass gets to describe the operation even though the base
     * class has a slot of its own; otherwise {@code 1 // B(1)} would answer {@code 1} and the method
     * would never run.
     *
     * <p>The pre-emptive call is narrow on purpose. It asks only for the reflected name, and only when
     * the right type's answer differs from the left type's — a subclass that inherits the same method
     * does not get a second chance to answer, which is what keeps {@code D() // C()} on
     * {@code D.__floordiv__} rather than falling back to {@code C.__rfloordiv__}.
     */
    public static PyObject binary(BinaryOp op, PyObject left, PyObject right) {
        return binary(op, left, right, op.symbol());
    }

    /**
     * The two-argument {@code **} of {@code pow()}, which names both spellings in its refusal:
     * {@code pow(a, b)} reports {@code ** or pow()}, while the operator reports {@code **} alone.
     */
    static PyObject powerBinary(PyObject left, PyObject right) {
        return binary(BinaryOp.POW, left, right, "** or pow()");
    }

    /** {@link #binary} with the spelling its refusal quotes, which differs for an augmented statement. */
    private static PyObject binary(BinaryOp op, PyObject left, PyObject right, String symbol) {
        PyType leftType = left.getType();
        PyType rightType = right.getType();
        if (preemptiveReflected(op, leftType, rightType)) {
            PyObject answer = right.reflectedOp(op, left);
            if (!declined(answer)) {
                return answer;
            }
        }
        PyObject result = left.binaryOp(op, right);
        if (!declined(result)) {
            return result;
        }
        result = right.reflectedOp(op, left);
        if (!declined(result)) {
            return result;
        }
        // A sequence's concat slot names itself in its refusal, and CPython reports that text after
        // both operands have declined — which is why it is not thrown from the slot itself.
        String concatenated = op == BinaryOp.ADD ? left.concatenationName() : null;
        if (concatenated != null) {
            throw typeError(
                    "can only concatenate %s (not \"%s\") to %s",
                    concatenated, rightType.filedName(), concatenated);
        }
        throw typeError(
                "unsupported operand type(s) for %s: '%s' and '%s'",
                symbol, leftType.filedName(), rightType.filedName());
    }

    /**
     * The right operand's answer to the reflected half of {@code left op right}, or the decline.
     *
     * <p>This is {@link #binary}'s reflected steps without its final refusal, for a slot that has a
     * fallback of its own after the number protocol — {@code list += x} extends only once every
     * reflected add has declined.
     */
    static PyObject reflected(BinaryOp op, PyObject left, PyObject right) {
        PyType leftType = left.getType();
        PyType rightType = right.getType();
        if (preemptiveReflected(op, leftType, rightType)) {
            PyObject answer = right.reflectedOp(op, left);
            if (!declined(answer)) {
                return answer;
            }
        }
        return right.reflectedOp(op, left);
    }

    /** Whether the pair asks the right operand first, before the left operand's own slot. */
    private static boolean preemptiveReflected(BinaryOp op, PyType leftType, PyType rightType) {
        return rightType != leftType
                && rightType.matches(leftType)
                && overloadsReflected(leftType, rightType, op);
    }

    /**
     * Whether {@code rightType}'s reflected method is one {@code leftType} does not already share.
     *
     * <p>This is CPython's {@code method_is_overloaded}: a right type that writes nothing under
     * {@code __rfloordiv__} inherits its base's slot and is not asked ahead of it, while one that writes
     * its own is. A subclass that merely inherits the base's function reaches the same object and is
     * likewise not overloaded.
     */
    private static boolean overloadsReflected(PyType leftType, PyType rightType, BinaryOp op) {
        PyObject theirs = Specials.member(rightType, op.reflectedDunder());
        if (theirs == null) {
            return false;
        }
        return Specials.member(leftType, op.reflectedDunder()) != theirs;
    }

    /**
     * {@code pow(base, exponent, modulus)}: the three-argument form, which is the ternary slot
     * {@code nb_power} rather than {@link #binary}'s pair.
     *
     * <p>A class that writes {@code __pow__} is handed the modulus as a third argument, and a subclass on
     * the right that writes {@code __rpow__} is asked before the base's slot for the same reason
     * {@link #binary} asks it — {@code pow(2, I(3), 5)} is {@code I(3)}, not the number's own answer. The
     * plain integers reach neither method and fall through to the builtin's arithmetic.
     *
     * @return the answer, or {@link #DECLINED} when neither operand's type writes a power method
     */
    static PyObject power(PyObject base, PyObject exponent, PyObject modulus) {
        PyType baseType = base.getType();
        PyType exponentType = exponent.getType();
        // `ternary_op` reads a None modulus as no modulus at all, turning `pow(a, b, None)` into
        // `a ** b` before any slot is asked.
        boolean twoArgument = modulus == null || modulus == PyNone.INSTANCE;
        if (exponentType != baseType
                && exponentType.matches(baseType)
                && overloadsReflected(baseType, exponentType, BinaryOp.POW)) {
            PyObject answer = twoArgument
                    ? Specials.invoke(exponent, "__rpow__", base)
                    : Specials.invoke(exponent, "__rpow__", base, modulus);
            if (!declined(answer)) {
                return answer;
            }
        }
        PyObject answer = twoArgument
                ? Specials.invoke(base, "__pow__", exponent)
                : Specials.invoke(base, "__pow__", exponent, modulus);
        if (!declined(answer)) {
            return answer;
        }
        // Built-in numeric types file their ternary slot in the type table rather than in a Python
        // namespace, which is why `pow(1+1j, 1+1j, 1+1j)` reaches `complex_pow` and its "complex
        // modulo" instead of falling through to the integer path.
        PyObject javaModulus = twoArgument ? PyNone.INSTANCE : modulus;
        if (base instanceof PyComplex) {
            return Numeric.complexPower(base, exponent, javaModulus);
        }
        if (base instanceof PyFloat) {
            return Numeric.floatPower(base, exponent, javaModulus);
        }
        return twoArgument
                ? Specials.invoke(exponent, "__rpow__", base)
                : Specials.invoke(exponent, "__rpow__", base, modulus);
    }

    /**
     * {@code left op= right}, which is {@link #binary} unless {@code augmented} says the target may
     * change in place. {@code left} is then replaced by whatever this returns — CPython does the same,
     * and a type that mutates returns itself.
     */
    public static PyObject augmented(BinaryOp op, PyObject left, PyObject right, boolean augmented) {
        if (augmented) {
            PyObject inPlace = left.inplaceOp(op, right);
            if (!declined(inPlace)) {
                return inPlace;
            }
            // An augmented statement that falls through to the binary slot quotes the augmented
            // spelling in its refusal: `x **= 2` complains about `**=`, not `**`.
            return binary(op, left, right, op.augmentedSymbol());
        }
        return binary(op, left, right);
    }

    public static PyObject unary(UnaryOp op, PyObject value) {
        PyObject result = value.unaryOp(op);
        if (!declined(result)) {
            return result;
        }
        throw typeError(
                "bad operand type for unary %s: '%s'", op.symbol(), value.getType().filedName());
    }

    /**
     * {@code abs(x)}.
     *
     * It is a slot ({@code nb_absolute}) but not an operator Python spells with a symbol, so its
     * refusal reads differently from {@link #unary}'s — {@code bad operand type for abs(): 'str'} —
     * which is why it does not share that method's message.
     */
    public static PyObject absolute(PyObject value) {
        PyObject result = value.unaryOp(UnaryOp.ABSOLUTE);
        if (!declined(result)) {
            return result;
        }
        throw typeError("bad operand type for abs(): '%s'", value.getType().filedName());
    }

    /**
     * {@code left cmp right}.
     *
     * When both sides refuse an equality test the answer is identity, which is CPython's fallback and
     * not an optimisation: {@code [] == []} is False because {@code list.__eq__} answered, while
     * {@code object() == object()} reaches here. For an ordering test there is no fallback — refusing
     * twice is a {@code TypeError}.
     *
     * <p>CPython asks the right operand first when its type is a proper subclass of the left's, because
     * a subclass is the more specific answer to the question. That priority holds for the built-in
     * types too, not only for classes Python wrote: {@code 1 == True} runs {@code bool}'s comparison
     * first because {@code bool} is a proper subtype of {@code int}, and that comparison answers the
     * arithmetic question all the same. A subclass that overrides nothing therefore sees no change.
     */
    public static PyObject compare(CompareOp cmp, PyObject left, PyObject right) {
        boolean reversedFirst = false;
        if (right.getType() != left.getType()
                && right.getType().matches(left.getType())) {
            PyObject result = right.richCompare(cmp.reflected(), left);
            if (!declined(result)) {
                return result;
            }
            reversedFirst = true;
        }
        PyObject result = left.richCompare(cmp, right);
        if (!declined(result)) {
            return result;
        }
        if (!reversedFirst) {
            result = right.richCompare(cmp.reflected(), left);
            if (!declined(result)) {
                return result;
            }
        }
        if (cmp == CompareOp.EQ) {
            return PyBool.of(left == right);
        }
        if (cmp == CompareOp.NE) {
            return PyBool.of(left != right);
        }
        throw typeError(
                "'%s' not supported between instances of '%s' and '%s'",
                cmp.symbol(), left.getType().filedName(), right.getType().filedName());
    }

    /** {@code left cmp right} already reduced to a Java boolean, as an {@code if} needs. */
    public static boolean compareTrue(CompareOp cmp, PyObject left, PyObject right) {
        // `PyObject_RichCompareBool` answers identity before it asks either operand: a value that is not
        // equal to itself — a NaN — is still equal to the same object, and an identical pair orders equal.
        if (left == right) {
            if (cmp == CompareOp.EQ) {
                return true;
            }
            if (cmp == CompareOp.NE) {
                return false;
            }
        }
        return truth(compare(cmp, left, right));
    }

    /**
     * {@code bool(x)}: {@code __bool__}, then {@code __len__}, then true.
     *
     * <p>The fallthrough order is CPython's {@code PyObject_IsTrue}, and it is what makes an empty tuple
     * false without {@code PyTuple} having to say so. An answer that is the value {@code NotImplemented} is
     * not a fallthrough: {@code notimplemented_bool} ({@code Objects/object.c:2365}) is the only entry of
     * {@code notimplemented_as_number}, so a bare {@code bool(NotImplemented)} — and every {@code if} that
     * reaches it — refuses in those words rather than borrowing the length.
     */
    public static boolean truth(PyObject value) {
        PyObject answer = value.truth();
        if (answer == DECLINED) {
            return !isEmpty(value);
        }
        if (answer instanceof PyBool bool) {
            return bool.getValue();
        }
        throw typeError("__bool__ should return bool, returned %s", answer.getType().filedName());
    }

    private static boolean isEmpty(PyObject value) {
        PyObject length = value.length();
        if (length == DECLINED) {
            return false;
        }
        return counted(length) == 0;
    }

    /** {@code len(x)} as a Python value, so a huge length stays a Python int. */
    public static PyObject length(PyObject value) {
        PyObject answer = value.length();
        if (answer == DECLINED) {
            throw typeError("object of type '%s' has no len()", value.getType().filedName());
        }
        return PyInt.of(counted(answer));
    }

    /**
     * {@code PyObject_LengthHint}: how many values an iterable says it holds, for the constructors that
     * size themselves before they fill — {@code list()}, {@code [*x]} and {@code bytes(x)}.
     *
     * <p>3.14 asks {@code len()} first, which is why a list subclass that overrides
     * {@code __length_hint__} is never asked: the {@code __len__} it inherits answers first. Only a
     * {@code TypeError} from {@code len} — no {@code __len__} at all, or one that refused in those words —
     * lets the hint be asked; a {@code ValueError} or an {@code OverflowError} is the answer already.
     *
     * <p>The hint must be an {@code int}, and {@code True} counts as one; a value with only an
     * {@code __index__} does not. Its two refusals are checked in CPython's order, so a hint of
     * {@code -(2 ** 70)} is an {@code OverflowError} rather than the {@code ValueError} a negative count
     * gets — the machine-word conversion is asked before the sign.
     *
     * <p>The answer is only ever used as room to reserve, so it is capped here: capacity is invisible, and
     * a hint beyond what a JVM can hold should not decide whether the call completes. What the reference
     * answers instead at that size is a {@code MemoryError}, which this runtime does not reproduce.
     */
    public static int lengthHint(PyObject source, int fallback) {
        try {
            return capped(((PyInt) Slots.length(source)).getValue().longValue());
        } catch (PyRaise refusal) {
            if (!refusal.value().exceptionType().matches(ExceptionTypes.TYPE_ERROR)) {
                throw refusal;
            }
        }
        PyObject special = Dirs.lookupSpecial(source, "__length_hint__");
        // A declaration that cannot be called is no declaration at all: `__length_hint__ = None` on a
        // class is answered by the default, the way CPython's `PyCallable_Check` makes it.
        if (special == null || !isCallable(special)) {
            return fallback;
        }
        PyObject answer;
        try {
            answer = Slots.call(special, new PyObject[0], null);
        } catch (PyRaise refusal) {
            // `PyObject_LengthHint` treats a `TypeError` from the hint as no hint at all — an endless
            // `repeat` says `len() of unsized object` — while every other exception is the answer.
            if (refusal.value().exceptionType().matches(ExceptionTypes.TYPE_ERROR)) {
                return fallback;
            }
            throw refusal;
        }
        // `NotImplemented` from `__length_hint__` is the method saying it has no estimate, which is the
        // same answer as writing no method at all.
        if (declined(answer)) {
            return fallback;
        }
        java.math.BigInteger hint = Numbers.asInteger(answer);
        if (hint == null) {
            throw typeError(
                    "__length_hint__ must be an integer, not %s", answer.getType().name());
        }
        if (hint.bitLength() > 63) {
            throw overflowError("Python int too large to convert to C ssize_t");
        }
        if (hint.signum() < 0) {
            throw valueError("__length_hint__() should return >= 0");
        }
        return capped(hint.longValue());
    }

    /** How much room a hint may reserve; the number itself is kept out of reach of a lying hint. */
    private static int capped(long hint) {
        return (int) Math.min(hint, CAPACITY_LIMIT);
    }

    private static final int CAPACITY_LIMIT = 1 << 16;

    /**
     * A {@code __len__} answer reduced to a size, which is what {@code slot_sq_length} does with a
     * Python-level one.
     *
     * <p>The three refusals are CPython's and each is a different exception: an answer that is not an
     * integer at all is a {@code TypeError} about interpretation, one too wide for a machine word is an
     * {@code OverflowError}, and a negative one is a {@code ValueError} — a length is a count, and only
     * the last of those is about the number rather than its type.
     *
     * <p>The order is the source's: {@code _PyNumber_Index} first, then {@code _PyLong_IsNegative}, then
     * {@code PyNumber_AsSsize_t}, so {@code __len__} returning {@code -(2 ** 70)} is refused for being
     * negative rather than for not fitting. What the last step names is {@code int}, always, because the
     * object it looks at is the number the conversion produced rather than the answer that arrived.
     */
    private static long counted(PyObject answer) {
        java.math.BigInteger value = Numbers.asIndex(answer);
        if (value.signum() < 0) {
            throw valueError("__len__() should return >= 0");
        }
        if (value.bitLength() > 63) {
            throw overflowError("cannot fit 'int' into an index-sized integer");
        }
        return value.longValue();
    }

    /**
     * {@code x[key]}.
     *
     * <p>A class is named by what it is rather than by its metatype, because {@code int[x]} has to say
     * {@code type 'int' is not subscriptable} while every other value says {@code '<type>' object is not
     * subscriptable} — the two wordings CPython keeps in {@code PyObject_GetItem} itself.
     *
     * <p>Whatever the subscript answers is handed back, including the value {@code NotImplemented}:
     * {@code PyObject_GetItem} never looks at the result, so {@code {"k": NotImplemented}["k"]} and a class
     * whose {@code __getitem__} returns it both read the value. Only a type with no {@code mp_subscript}
     * behind it declines, and that is {@link #DECLINED}. The same rule holds for the two writing halves.
     */
    public static PyObject getItem(PyObject container, PyObject key) {
        PyObject answer = container.getItem(key);
        if (answer != DECLINED) {
            return answer;
        }
        if (container instanceof PyType kind) {
            throw typeError("type '%s' is not subscriptable", kind.filedName());
        }
        throw typeError(
                "'%s' object is not subscriptable", container.getType().filedName());
    }

    public static void setItem(PyObject container, PyObject key, PyObject value) {
        PyObject answer = container.setItem(key, value);
        if (answer != DECLINED) {
            return;
        }
        throw typeError(
                "'%s' object does not support item assignment", container.getType().filedName());
    }

    public static void delItem(PyObject container, PyObject key) {
        PyObject answer = container.delItem(key);
        if (answer != DECLINED) {
            return;
        }
        throw typeError(
                "'%s' object does not support item deletion", container.getType().filedName());
    }

    /**
     * {@code mapping[key]} with a {@code KeyError} read as "the name is not there": the read half of
     * {@code LOAD_NAME}, {@code STORE_NAME} and {@code globals()}.
     *
     * <p>The reference asks a namespace through {@code PyObject_GetItem}, so a dictionary subclass that
     * overrides {@code __getitem__} is asked its own way; only an exact dictionary takes the plain
     * lookup. {@link PyDict} is final, so the type test <em>is</em> the exactness test. Any exception
     * other than {@code KeyError} is the mapping's own answer and travels out.
     */
    static PyObject mappingGet(PyObject mapping, PyObject key) {
        if (mapping instanceof PyDict dict) {
            return dict.get(key);
        }
        try {
            return getItem(mapping, key);
        } catch (PyRaise missing) {
            if (!missing.value().exceptionType().matches(ExceptionTypes.KEY_ERROR)) {
                throw missing;
            }
            return null;
        }
    }

    /** {@code mapping[key] = value}: the write half, with the same exact-dictionary fast path. */
    static void mappingPut(PyObject mapping, PyObject key, PyObject value) {
        if (mapping instanceof PyDict dict) {
            dict.put(key, value);
        } else {
            setItem(mapping, key, value);
        }
    }

    /**
     * {@code item in container}, as {@code CONTAINS_OP} wants it: both sides get a chance, and a
     * refusal for a value that has neither {@code __contains__} nor an iteration protocol is an
     * error rather than a false.
     *
     * <p>An answer that is not a bool is tested for truth rather than read as a decline, which is what
     * {@code slot_sq_contains} does with whatever {@code __contains__} handed back — and the value {@code
     * NotImplemented} is truth-tested like anything else, so {@code 1 in x} says the boolean-context refusal
     * where {@code x.__contains__(1)} says the value.
     */
    public static boolean contains(PyObject container, PyObject item) {
        PyObject answer = container.contains(item);
        if (answer instanceof PyBool bool) {
            return bool.getValue();
        }
        if (answer != DECLINED) {
            return truth(answer);
        }
        if (container.iterator() == DECLINED) {
            // 3.14's wording for `1 in 2`, which is not the same message as `iter(1)`: containment
            // asks for a container, and gets an answer neither way.
            throw typeError(
                    "argument of type '%s' is not a container or iterable",
                    container.getType().filedName());
        }
        PyIterator iterator = iterator(container);
        while (true) {
            PyObject found = iterator.nextOrNull();
            if (found == null) {
                return false;
            }
            if (compareTrue(CompareOp.EQ, found, item)) {
                return true;
            }
        }
    }

    /** {@code iter(x)}. */
    public static PyIterator iterator(PyObject iterable) {
        PyIterator iterator = iteratorOrNull(iterable);
        if (iterator == null) {
            throw typeError("'%s' object is not iterable", iterable.getType().filedName());
        }
        return iterator;
    }

    /**
     * The iterator {@code iterable} answers with, or null when it has no iteration at all.
     *
     * <p>{@code __iter__} is called once and once only, which matters because a caller that first asks
     * whether an object is iterable and then asks for its iterator would otherwise run the method twice.
     * A caller with its own words for "not iterable" — the unpacking opcodes say "Value after * must be
     * an iterable" — uses the null; a {@code __iter__} that returns something without {@code __next__}
     * is still CPython's TypeError here, since that is not a question about the caller.
     */
    public static PyIterator iteratorOrNull(PyObject iterable) {
        PyObject answer = iterable.iterator();
        if (answer == DECLINED) {
            return null;
        }
        if (answer instanceof PyIterator iterator) {
            return iterator;
        }
        // A __iter__ that returns something that is not an iterator is CPython's next TypeError. That
        // question is the same one asIterator answers: a value of a class that declares __next__ *is* an
        // iterator, however ordinary a PyInstance it looks like from Java.
        PyIterator iterator = asIterator(answer);
        if (iterator != null) {
            return iterator;
        }
        throw typeError("iter() returned non-iterator of type '%s'", answer.getType().filedName());
    }

    /**
     * The iterator of Python's older sequence protocol: index from zero and stop at the first
     * {@code IndexError}.
     *
     * <p>This is what a class with {@code __getitem__} and no {@code __iter__} iterates by, whichever
     * Java value it is: {@link PyInstance} and an exception class that also inherits a sequence base
     * ask through the same name, so the loop lives here rather than in either of them.
     */
    static PyIterator indexed(PyObject source) {
        return new Indexed(source);
    }

    private static final class Indexed extends PyIterator {

        private static final Members METHODS = Members.of(PyType.SEQ_ITERATOR)
                .addNoArgument(
                        "__iter__",
                        "Implement iter(self).",
                        self -> self.iterator())
                .addNoArgument(
                        "__next__",
                        "Implement next(self).",
                        self -> ((PyIterator) self).stepped())
                .addNoArgument(
                        "__length_hint__",
                        "Private method returning an estimate of len(list(it)).",
                        self -> ((Indexed) self).hint())
                .addNoArgument(
                        "__reduce__",
                        "Return state information for pickling.",
                        self -> ((Indexed) self).reduce())
                .addOne(
                        "__setstate__",
                        "Set state information for unpickling.",
                        (self, state) -> {
                            ((Indexed) self).setState(state);
                            return PyNone.INSTANCE;
                        });

        /** Null once a step has run past the end, which is CPython's spent {@code it_seq}. */
        private PyObject source;

        private long at;

        Indexed(PyObject source) {
            super(PyType.SEQ_ITERATOR);
            this.source = source;
        }

        @Override
        public PyObject getAttr(String name) {
            return Members.find(this, name);
        }

        @Override
        public PyObject nextOrNull() {
            if (source == null) {
                return null;
            }
            if (at == Long.MAX_VALUE) {
                throw Slots.overflowError("iter index too large");
            }
            PyObject value;
            try {
                value = Slots.getItem(source, PyInt.of(at));
            } catch (PyRaise past) {
                // `PySeqIter_Next` clears both refusals: `IndexError` is the sequence running out, and
                // `StopIteration` from a `__getitem__` is the older spelling of the same thing — which is
                // what `test_enumerate`'s hand-written `A.__getitem__` writes. Running out is a sink
                // state: the source is dropped, so growing it later does not revive this iterator.
                PyType kind = past.value().exceptionType();
                if (!kind.matches(ExceptionTypes.INDEX_ERROR)
                        && !kind.matches(ExceptionTypes.STOP_ITERATION)) {
                    throw past;
                }
                source = null;
                return null;
            }
            at++;
            return value;
        }

        /**
         * {@code iter_len}: the source's length minus the index, or {@code NotImplemented} when the
         * source has no length at all. A spent iterator estimates nothing left.
         */
        private PyObject hint() {
            if (source == null) {
                return PyInt.of(0);
            }
            PyObject size = source.length();
            if (size == DECLINED) {
                return PyNotImplemented.INSTANCE;
            }
            long left = Numbers.size(size) - at;
            return PyInt.of(left >= 0 ? left : 0);
        }

        /**
         * {@code iter_reduce}: the builtin is fetched before the source is read, because looking it up
         * may compare keys with an {@code __eq__} that exhausts this very iterator (issue #101765).
         */
        private PyObject reduce() {
            PyObject builtin = PyRuntime.builtin("iter");
            return source != null
                    ? PyTuple.of(builtin, PyTuple.of(source), PyInt.of(at))
                    : PyTuple.of(builtin, PyTuple.of(PyTuple.EMPTY));
        }

        /** {@code iter_setstate}: the index is read as a {@code Py_ssize_t} even when spent. */
        private void setState(PyObject state) {
            long index = Numbers.size(state);
            if (source != null) {
                at = index < 0 ? 0 : index;
            }
        }
    }

    /**
     * The iterator an object answers with, or null when it is not one.
     *
     * <p>CPython's test is {@code PyIter_Check}: the type has to have an iteration slot, and for a class
     * Python wrote that means a {@code __next__}. A {@link PyIterator} is the runtime's own answer to the
     * same question, so both are accepted. The two callers word their refusal differently — {@code iter()}
     * complains about what it was handed, {@code next()} about what it was asked to drive — so the choice
     * of message stays with them.
     */
    public static PyIterator asIterator(PyObject value) {
        if (value instanceof PyIterator iterator) {
            return iterator;
        }
        if (value instanceof PyInstance instance) {
            return instance.declaredIterator();
        }
        return null;
    }

    /**
     * {@code GET_YIELD_FROM_ITER}: the iterator a delegation stands on, kept as the value it is.
     *
     * <p>Not {@link #iterator}: {@code yield from} puts the answer of {@code __iter__} straight on the
     * frame's value stack and asks <em>that</em> object for every step, because {@code gi_yieldfrom} names
     * it and because {@code send}, {@code throw} and {@code close} are called on it. Wrapping a class
     * written in Python in the runtime's own driver would lose both. The two refusals are {@code iter()}'s,
     * since this is {@code PyObject_GetIter} with the result kept rather than converted.
     */
    public static PyObject getIter(PyObject iterable) {
        PyObject answer = iterable.iterator();
        if (answer == DECLINED) {
            throw typeError("'%s' object is not iterable", iterable.getType().filedName());
        }
        if (asIterator(answer) != null) {
            return answer;
        }
        throw typeError("iter() returned non-iterator of type '%s'", answer.getType().filedName());
    }

    /** {@code getattr(x, name)} for the builtin types. */
    public static PyObject getAttr(PyObject target, String name) {
        PyObject answer = target.getAttr(name);
        if (answer != DECLINED) {
            return answer;
        }
        if (name.equals(ClassAttribute.NAME)) {
            return ClassAttribute.read(target);
        }
        // CPython names a class by what it is, because the reader of `str.nonsense` has to be told the
        // attribute was looked up on the type rather than on one of its values.
        if (target instanceof PyType kind) {
            throw failedRead(
                    target, name, "type object '%s' has no attribute '%s'", kind.filedName(), name);
        }
        // A module names itself, for the same reason again: `sys.excepthook` after the name has been
        // deleted is a question about which namespace was asked, and module_getattro answers it with the
        // module's own __name__ rather than with the type every module shares. A __name__ that is missing
        // or is not a string leaves the sentence without one, which is the reference's `module has no
        // attribute '...'`.
        if (target instanceof PyModule module) {
            // A module's own read answers only its dictionary, so the walk over its type — module has
            // object as its base — is what a missing name still has to make before the refusal, and is
            // where `copy.copy(module)` reads `__reduce_ex__` from.
            PyObject published = TypeDict.read(target, name);
            if (published != DECLINED) {
                return published;
            }
            // PEP 562: after the dictionary and the type have both declined, a module's own
            // `__getattr__` is asked. `typing.Match` and `typing.Pattern` are answered this way in 3.14,
            // which is what `from typing import Match` in `_pyrepl.utils` reads. It is looked up in the
            // dictionary rather than through this read so that asking for `__getattr__` itself cannot
            // come back here, and a module that does not define one keeps the refusal below.
            PyObject fallback = module.get("__getattr__");
            if (fallback != null && fallback != PyNone.INSTANCE) {
                return Slots.call(fallback, new PyObject[] {PyStr.of(name)}, null);
            }
            PyObject shown = module.get("__name__");
            if (shown instanceof PyStr text) {
                throw failedRead(
                        target, name, "module '%s' has no attribute '%s'", text.getValue(), name);
            }
            throw failedRead(target, name, "module has no attribute '%s'", name);
        }
        // The generic read, in CPython's order: a data descriptor the type files under the name answers
        // first, whatever the dictionary holds; otherwise the instance dictionary is read before the type's
        // entry, which is what lets a property subclass keep its `__doc__` beside the class's; and only a
        // miss there reaches the first MRO entry, run through its descriptor. That last step is how a
        // built-in value answers `__doc__` — a plain string its type files — and how the members a type
        // publishes but this runtime reads from a C field anyway are answered twice the same way.
        PyType targetType = target.getType();
        PyObject member = Specials.member(targetType, name);
        if (member != null && Descriptors.writes(member) && Descriptors.binds(member)) {
            return TypeDict.read(target, name);
        }
        if (targetType.hasValueDict()) {
            PyDict store = target.attributeStore();
            if (store != null) {
                PyObject found = store.get(PyStr.interned(name));
                if (found != null) {
                    return found;
                }
            }
        }
        PyObject published = TypeDict.read(target, name);
        if (published != DECLINED) {
            return published;
        }
        throw failedRead(
                target, name, "'%s' object has no attribute '%s'", target.getType().filedName(), name);
    }

    /**
     * CPython's {@code PyObject_GetOptionalAttr}: the member under {@code name}, or null where there is
     * none — and no complaint, which is the whole difference from {@link #getAttr}.
     *
     * <p>A protocol that is offered rather than required is read this way. A delegation asks its delegate
     * for {@code throw} and for {@code close} and takes the absence of either as the answer: an iterator
     * that cannot be thrown into is one the exception goes back to the delegating frame for, and one with
     * no close needs no closing.
     *
     * <p>The last step is the same one {@link #getAttr} takes, because it is the same lookup with a
     * different refusal: {@code functools_wraps} asks a wrapped value for its four names with this
     * function, and one of those four — {@code __doc__} — is not a member of any value but a sentence its
     * type files. So {@code staticmethod(5).__dict__} holds an {@code int}'s {@code __doc__} and nothing
     * else, which needs the class dictionary to be walked here as much as it is in the complaining read.
     */
    public static PyObject findAttr(PyObject target, String name) {
        if (target instanceof PyModule) {
            // A module's read is not only its dictionary: PEP 562's `__getattr__` sits behind the miss,
            // and `from typing import Match` asks this way rather than through `getattr`. CPython's
            // GetOptionalAttr is the complaining read with one refusal swallowed, so the module goes
            // through that read and only the AttributeError it ends with is turned into "no name here".
            try {
                return getAttr(target, name);
            } catch (PyRaise failure) {
                if (!failure.value().matches(ExceptionTypes.ATTRIBUTE_ERROR)) {
                    throw failure;
                }
                return null;
            }
        }
        PyObject answer = target.getAttr(name);
        if (answer != DECLINED) {
            return answer;
        }
        if (name.equals(ClassAttribute.NAME)) {
            return ClassAttribute.read(target);
        }
        PyObject published = TypeDict.read(target, name);
        return published == DECLINED ? null : published;
    }

    /**
     * {@code target.name = value}: CPython's {@code PyObject_SetAttr}, which is the value's own {@code
     * tp_setattro} and nothing else.
     *
     * <p>A value that writes no attributes of its own — a Java object reached through the interop layer —
     * falls back to {@link GenericAttributes}, so the one algorithm that knows the difference between a
     * read-only member and a missing one answers for it too. Every runtime type writes its own attributes
     * or uses that algorithm directly, which is why {@code object.__setattr__} is not routed through here:
     * it must not consult the {@code __setattr__} the value's class declared, or {@code
     * super().__setattr__(name, value)} would only come back round to the same method.
     */
    public static void setAttr(PyObject target, String name, PyObject value) {
        if (name.equals(ClassAttribute.NAME) && !target.filedByItsClass(name)) {
            ClassAttribute.write(target, value);
            return;
        }
        PyObject answer = target.setAttr(name, value);
        if (answer != DECLINED) {
            return;
        }
        GenericAttributes.write(target, name, value);
    }

    /** {@code del target.name}, which a type may refuse even when it accepts an assignment. */
    public static void delAttr(PyObject target, String name) {
        if (name.equals(ClassAttribute.NAME) && !target.filedByItsClass(name)) {
            ClassAttribute.delete();
            return;
        }
        PyObject answer = target.delAttr(name);
        if (answer != DECLINED) {
            return;
        }
        GenericAttributes.delete(target, name);
    }

    /** Whether {@code value} can be iterated, which is what {@code *} and {@code in} ask before failing. */
    public static boolean isIterable(PyObject value) {
        return value.iterator() != DECLINED;
    }

    /**
     * Whether {@code value} may be merged as a mapping.
     *
     * CPython answers this with a type flag, {@code Py_TPFLAGS_MAPPING}, which is set when a class
     * declares {@code keys} or inherits it from {@code dict}. A pattern match asks that flag directly and
     * gets CPython's answer — see {@link PyType#MAPPING}; what is reachable here are the two types that set
     * the flag beside {@code dict} itself, so a window over a type's namespace unpacks as its mapping does
     * and a class that merely declares {@code keys} still does not.
     */
    public static boolean isMapping(PyObject value) {
        return value instanceof PyDict || value instanceof PyMappingProxy;
    }

    /**
     * Whether {@code value} may be called, which is what {@code callable()} answers and what any caller
     * of {@link #call} is about to find out the hard way.
     *
     * <p>One question, read by both the builtin and the interop layer: a caller who is told
     * {@code callable(x)} is true and then gets a {@code TypeError} from a Java parameter has been lied
     * to. The answer is the value's own, because CPython reads {@code tp_call} off the type and a type
     * fills that slot by implementing it — see {@link PyObject#isCallable}. A class Python wrote joins
     * only when it declares {@code __call__}, which is CPython's rule too: an instance of a class that
     * defines no {@code __call__} has no call slot, and {@code callable(Marker())} is false. Of the three
     * descriptor builtins only a {@code staticmethod} answers calls, because CPython made it callable in
     * 3.11 and left {@code classmethod} and {@code property} out: {@code callable(C.__dict__["m"])} is
     * false. An exception <em>instance</em> is not callable either, which is what makes
     * {@code callable(ValueError("x"))} false and lets {@code split(ValueError("x"))} refuse the matcher
     * before trying to call it.
     */
    public static boolean isCallable(PyObject value) {
        return value.isCallable();
    }

    /**
     * {@code callable(*args, **kwNames)}: the calling convention the interpreter uses, in which the
     * keyword values are the trailing entries of {@code args}.
     *
     * <p>Nothing is decided here. A value that has no call slot refuses in {@link PyObject#call}, which
     * leaves {@link PyNotImplemented} free to be what it is — the answer a comparison gives when it does
     * not know how to compare.
     */
    public static PyObject call(PyObject callable, PyObject[] args, PyTuple kwNames) {
        return callable.call(args, kwNames);
    }

    public static String str(PyObject value) {
        return value.str();
    }

    public static String repr(PyObject value) {
        return value.repr();
    }

    /**
     * How a refusal of an argument names the value it refused: the type's name, except for {@code None}.
     *
     * <p>{@code _PyArg_BadArgument} and {@code converterr} both write {@code None} where the rest of the
     * interpreter writes {@code NoneType}, because those two sentences are about the argument rather than
     * about a type: {@code b''.center(5, None)} says {@code must be a byte string of length 1, not None}
     * while {@code None in b''} says {@code argument should be integer or bytes-like object, not 'NoneType'}.
     * The name printed is the type's {@code tp_name}, so a named sequence is called by its dotted name.
     */
    static String argumentName(PyObject value) {
        return value == PyNone.INSTANCE ? "None" : value.getType().filedName();
    }

    // --- raising, with CPython's wording -------------------------------------------------

    public static PyRaise typeError(String format, Object... args) {
        return PyRaise.raise(ExceptionTypes.TYPE_ERROR, text(format, args));
    }

    public static PyRaise valueError(String format, Object... args) {
        return PyRaise.raise(ExceptionTypes.VALUE_ERROR, text(format, args));
    }

    public static PyRaise indexError(String format, Object... args) {
        return PyRaise.raise(ExceptionTypes.INDEX_ERROR, text(format, args));
    }

    /**
     * {@code OSError} with a sentence and no errno, which is what a descriptor that simply fails reports.
     *
     * <p>The reference gets its errno from the system call that failed; this runtime reads through Java,
     * which hands back an exception rather than a number, so the sentence carries only what went wrong.
     * A stream that is open but going the wrong way does not report here — see {@link
     * #unsupportedOperation}.
     */
    public static PyRaise osError(String format, Object... args) {
        return PyRaise.raise(ExceptionTypes.OS_ERROR, text(format, args));
    }

    /**
     * {@code io.UnsupportedOperation} with a sentence and no errno: the refusal of a stream asked to do
     * what its own kind cannot.
     *
     * <p>{@code _PyIO_raise_error} and {@code _unsupported} in {@code _io} raise this for {@code
     * "not readable"}, {@code "underlying stream is not seekable"} and the bare {@code "truncate"} a
     * read-only buffer answers. It is a subclass of both {@code OSError} and {@code ValueError}, so a
     * program that caught either by those names still catches it — which is how the reference's own test
     * suite reads these three sentences.
     */
    public static PyRaise unsupportedOperation(String format, Object... args) {
        // It is an OSError subclass, so it has to be built as one: the plain exception object
        // `raise(type, message)` makes carries none of the errno/filename fields, and reading them
        // walks into a cast that fails.
        return PyRaise.of(
                PyOSError.create(
                        ExceptionTypes.UNSUPPORTED_OPERATION,
                        new PyObject[] {PyStr.of(text(format, args))}));
    }

    public static PyRaise keyError(PyObject missing) {
        return PyRaise.of(new PyBaseException(ExceptionTypes.KEY_ERROR, new PyObject[] {missing}));
    }

    public static PyRaise attributeError(String format, Object... args) {
        return PyRaise.raise(ExceptionTypes.ATTRIBUTE_ERROR, text(format, args));
    }

    /**
     * {@code AttributeError} for a read that could not find the name, with the two members CPython hangs on
     * it before the report is written.
     *
     * <p>{@code _PyObject_SetAttributeErrorContext} is called by every route that fails a member read —
     * {@code PyObject_GetAttr}, {@code _PyObject_GetMethod}, the generic read, and the refusal of a write
     * to an object with no dictionary — and never by the routes that complain about a member that exists
     * and will not be written. Which of those a failure is decides which of jy3's raises arrive named.
     */
    public static PyRaise failedRead(PyObject target, String name, String format, Object... args) {
        PyRaise failure = attributeError(format, args);
        failure.value().asFailedRead(target, name);
        return failure;
    }

    /**
     * {@code NameError} for a name that was not there, carrying the name it missed the way {@code
     * _PyEval_FormatExcCheckArg} does.
     */
    public static PyRaise nameError(String name) {
        PyRaise failure =
                PyRaise.raise(ExceptionTypes.NAME_ERROR, "name '" + name + "' is not defined");
        failure.value().asMissingName(name);
        return failure;
    }

    public static PyRaise importError(String format, Object... args) {
        return PyRaise.raise(ExceptionTypes.IMPORT_ERROR, text(format, args));
    }

    /**
     * A codec name with no codec behind it.
     *
     * CPython's {@code LookupError} from {@code codecs.lookup} carries no name, unlike
     * {@code KeyError}, so it takes a message here.
     */
    public static PyRaise lookupError(String message) {
        return PyRaise.raise(ExceptionTypes.LOOKUP_ERROR, message);
    }

    /**
     * {@code make_encode_exception} ({@code Objects/unicodeobject.c:7279}): the leaf called with the range a
     * codec gave up on.
     *
     * <p>Five fields, not one sentence: {@code UnicodeEncodeError_str} writes the message out of the
     * encoding, the object and the range, so a value that carries only a message reads back the empty
     * string. {@code start} and {@code end} count code points, and a run of consecutive characters the
     * codec cannot write is one range rather than the first character of it.
     */
    public static PyRaise unicodeEncode(
            String encoding, String text, long start, long end, String reason) {
        return PyBaseException.unicodeError(
                ExceptionTypes.UNICODE_ENCODE_ERROR,
                PyStr.of(encoding),
                PyStr.of(text),
                start,
                end,
                PyStr.of(reason));
    }

    /** {@code PyUnicodeDecodeError_Create}: the same five fields, with the octets in place of the text. */
    public static PyRaise unicodeDecode(
            String encoding, byte[] octets, long start, long end, String reason) {
        return PyBaseException.unicodeError(
                ExceptionTypes.UNICODE_DECODE_ERROR,
                PyStr.of(encoding),
                PyBytes.of(octets),
                start,
                end,
                PyStr.of(reason));
    }

    public static PyRaise zeroDivision(String message) {
        return PyRaise.raise(ExceptionTypes.ZERO_DIVISION_ERROR, message);
    }

    public static PyRaise overflowError(String format, Object... args) {
        return PyRaise.raise(ExceptionTypes.OVERFLOW_ERROR, text(format, args));
    }

    public static PyRaise runtimeError(String message) {
        return PyRaise.raise(ExceptionTypes.RUNTIME_ERROR, message);
    }

    /**
     * {@code PyErr_BadInternalCall} and {@code intern_strings}: the two refusals of a C API that says the
     * caller handed it something no caller should.
     *
     * <p>The reference names the C file and line the call came from, which is where the difference between
     * the two builds shows: {@code jy3} says only what was refused. Both of them are unreachable from
     * Python except by building a code object by hand, which is the one thing that reads this back.
     */
    public static PyRaise systemError(String message) {
        return PyRaise.raise(ExceptionTypes.SYSTEM_ERROR, message);
    }

    /**
     * An allocation Java would have failed at anyway, raised before asking for it.
     *
     * CPython's {@code MemoryError} comes out of a failed {@code malloc} and carries no message; an
     * integer this runtime declines to build is the same outcome reached by a different route, and is
     * reported with the same empty exception rather than a sentence invented to fill the gap.
     */
    public static PyRaise memoryError() {
        return PyRaise.of(new PyBaseException(ExceptionTypes.MEMORY_ERROR, new PyObject[0]));
    }

    /** A feature this slice does not cover yet, reported instead of quietly half-done. */
    public static PyRaise notImplemented(String what) {
        return PyRaise.raise(ExceptionTypes.NOT_IMPLEMENTED_ERROR, what + " is not implemented");
    }

    /**
     * {@code BufferError}: what the buffer protocol answers a request it cannot grant with.
     *
     * <p>It is a sibling of {@code Exception} rather than of {@code ValueError}, which is why a read of
     * {@code b''.__buffer__(1)} is refused as this and not as a number out of range.
     */
    public static PyRaise bufferError(String format, Object... args) {
        return PyRaise.raise(ExceptionTypes.BUFFER_ERROR, text(format, args));
    }

    /**
     * {@code %s}/{@code %d} formatting with Python's type names already quoted, so a message reads
     * like CPython's rather than like a Java stack trace. The one exception is {@code %.200s}, which
     * CPython uses to bound a name; it is accepted and not truncated, because names here come from
     * the code object.
     */
    private static String text(String format, Object... args) {
        Object[] converted = new Object[args.length];
        for (int i = 0; i < args.length; i++) {
            converted[i] = args[i] instanceof PyObject value ? value.repr() : args[i];
        }
        return format.replace("%.200s", "%s").formatted(converted);
    }
}
