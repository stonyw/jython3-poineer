package org.python.core;

import java.math.BigInteger;

/**
 * Conversions between the numeric types, and the tests that guard them.
 *
 * These are the questions the tower keeps asking — is this an integer, is this usable as an index, does
 * this value file a conversion at all — and they are answered here once so that {@link PyInt},
 * {@link PyFloat} and {@link PyComplex} can each decline in a single line what they cannot compute, and so
 * that the three readers {@code int()}, {@code float()} and {@code %d} share one copy of CPython's
 * {@code PyNumber_Long}, {@code PyFloat_AsDouble} and {@code PyNumber_Check}.
 */
final class Numbers {

    private Numbers() {
    }

    /** The value of {@code o} as an integer, or null when it is not an {@code int} or {@code bool}. */
    static BigInteger asInteger(PyObject o) {
        if (o instanceof PyInt i) {
            return i.getValue();
        }
        if (o instanceof PyBool b) {
            return b.getValue() ? BigInteger.ONE : BigInteger.ZERO;
        }
        return null;
    }

    /**
     * Whether CPython would read {@code value} as an index at all: {@code _PyIndex_Check}.
     *
     * <p>The question is about the type, not about the answer, and it is asked before the answer is read
     * because a caller that skips it refuses in the wrong words. A class files {@code __index__} with
     * anything at all — {@code None}, a number, a {@code staticmethod} — and the class system fills the
     * slot from whatever it finds, so {@code [0,1,2][X()]} for a class holding {@code __index__ = None}
     * is the complaint about calling a {@code NoneType} rather than {@code list indices must be integers
     * or slices, not X}. An integer needs no slot to be an index, and is one whatever it files.
     */
    static boolean isIndex(PyObject value) {
        return asInteger(value) != null || Specials.member(value.getType(), "__index__") != null;
    }

    /**
     * {@code _PyNumber_Index}: the integer a value is when something asks it as an index.
     *
     * <p>Three steps, and the first is why the last two are invisible to an {@code int}. A long — a bool
     * or a subclass included — is handed back unread, so {@code [0,1,2][True]} is {@code 2} and a class
     * that subclasses {@code int} and redefines {@code __index__} is still read as the number it is.
     * Anything else is asked its own {@code __index__} with no arguments, and what answers has to be a
     * long: a str, a float and the value {@code NotImplemented} are each refused as {@code __index__
     * returned non-int (type X)}, naming the answer rather than the value asked.
     *
     * <p>CPython additionally warns when the answer is a strict subclass of {@code int} —
     * {@code __index__} returning {@code True} is a {@code DeprecationWarning} whose value is still
     * {@code 1}. That complaint is written from here, with the number still taken.
     */
    static BigInteger asIndex(PyObject value) {
        BigInteger number = asInteger(value);
        if (number != null) {
            return number;
        }
        if (Specials.member(value.getType(), "__index__") == null) {
            throw Slots.typeError(
                    "'%s' object cannot be interpreted as an integer", value.getType().filedName());
        }
        PyObject answer = asked(value, "__index__");
        BigInteger index = asInteger(answer);
        if (index == null) {
            throw Slots.typeError(
                    "__index__ returned non-int (type %s)", answer.getType().filedName());
        }
        if (answer.getType() != PyType.INT) {
            // `_PyNumber_Index` still takes the value, but says the strict subclass answer is deprecated.
            PyRuntime.warn(
                    "__index__ returned non-int (type " + answer.getType().filedName()
                            + ").  The ability to return an instance of a strict subclass of int "
                            + "is deprecated, and may be removed in a future version of Python.",
                    "DeprecationWarning");
        }
        return index;
    }

    /**
     * The row {@code name} files on {@code value}'s type, asked with no arguments — the way CPython
     * calls a {@code nb_int}, {@code nb_float} or {@code nb_index} slot.
     *
     * <p>Null means the type files no such row, which is a different question from the row answering
     * badly: the caller refuses in its own words when there is nothing to ask and passes on what the
     * asking raised.
     */
    private static PyObject asked(PyObject value, String name) {
        PyObject declared = Specials.member(value.getType(), name);
        if (declared == null) {
            return null;
        }
        return declared instanceof PyFunction
                ? Specials.invoke(value, name)
                : Slots.call(Descriptors.get(declared, value, value.getType()), new PyObject[0], null);
    }

    /**
     * Whether {@code value} is one of the numbers CPython's {@code PyNumber_Check} lets through.
     *
     * <p>The test is only about the slots, and it is asked once, by {@code mainformatlong}, before any
     * conversion is tried — so a value filing none of the three is refused by the format itself, in the
     * words of the conversion character, before {@code int()}'s or {@code float()}'s longer sentence is
     * ever reached. A {@code str} files none of them, and neither does a class with only {@code __len__}
     * or only {@code __str__}; a complex is a number here by name alone, because the test reads
     * {@code PyComplex_Check} instead of its slots, which are empty.
     */
    static boolean isNumber(PyObject value) {
        return asInteger(value) != null
                || value instanceof PyFloat
                || value instanceof PyComplex
                || Specials.member(value.getType(), "__int__") != null
                || Specials.member(value.getType(), "__float__") != null
                || Specials.member(value.getType(), "__index__") != null;
    }

    /**
     * {@code PyNumber_Long}'s answer, or null when {@code value} files no conversion at all.
     *
     * <p>An {@code int} is read without being asked, which is what keeps {@code int(x) is x}; a bool is not
     * that exact int, and is asked its own {@code __int__} like any other class. Then the two slots, in
     * CPython's order: {@code __int__} first — so {@code int(Both())} is the seven it answers with and
     * never the float its {@code __float__} would give — and {@code __index__} for a class that files no
     * {@code __int__}, which keeps arbitrary precision, {@code int(IndexWide())} being the full number.
     *
     * <p>What a slot raises is not caught here. A {@code __int__} that answers with a str is the
     * {@code TypeError} about the answer's type, and one that raises a {@code ValueError} is that
     * {@code ValueError} — the two are told apart by whoever asked, since {@code int()} reports either as
     * its own refusal of the argument while {@code %d} replaces only the {@code TypeError}.
     */
    static BigInteger longOf(PyObject value) {
        if (value instanceof PyInt i) {
            if (value.getType() == PyType.INT) {
                return i.getValue();
            }
            // A subclass that writes its own `__int__` is asked it; one that only carries the number
            // is copied, which is `long_int`'s `_PyLong_Copy` on the inherited slot.
            if (Specials.member(value.getType(), "__int__")
                    == Specials.member(PyType.INT, "__int__")) {
                return i.getValue();
            }
        }
        if (Specials.member(value.getType(), "__int__") != null) {
            PyObject answer = asked(value, "__int__");
            return exactLong(answer, "__int__");
        }
        return isIndex(value) ? asIndex(value) : null;
    }

    /**
     * The answer of an {@code __int__} slot, validated the way {@code PyNumber_Long} validates it.
     *
     * <p>A strict int subclass is still accepted but warns, since the ability to return one is slated
     * for removal; anything else that is not an int is the {@code TypeError} naming its type and no
     * class, because the sentence is the slot's rather than the caller's.
     */
    private static BigInteger exactLong(PyObject answer, String slot) {
        BigInteger value = asInteger(answer);
        if (value == null) {
            throw Slots.typeError(
                    "%s returned non-int (type %s)", slot, answer.getType().filedName());
        }
        if (!(answer instanceof PyInt) || answer.getType() != PyType.INT) {
            PyRuntime.warn(
                    slot
                            + " returned non-int (type "
                            + answer.getType().filedName()
                            + ").  The ability to return an instance of a strict subclass of int is"
                            + " deprecated, and may be removed in a future version of Python.",
                    "DeprecationWarning");
        }
        return value;
    }

    /**
     * {@code PyFloat_AsDouble}'s answer, or null when {@code value} files no conversion at all.
     *
     * <p>Three steps and the {@code __int__} slot is not among them, which is the whole reason
     * {@code float(Int())} refuses while {@code int(Int())} is seven: a value is read as a double through
     * its own {@code __float__}, or through the integer it can answer as an index, or not at all. The
     * complaint about a bad {@code __float__} names both types — the value asked and the answer it gave —
     * where {@code __int__}'s names only the answer, because that is how the two are filed in CPython.
     *
     * <p>The index half is read by {@code PyLong_AsDouble}, so a number wider than a double overflows
     * here rather than arriving rounded.
     */
    static Double floatOf(PyObject value) {
        if (value instanceof PyFloat f) {
            // A float subclass that writes its own `__float__` is asked it — `float(Foo2())` where
            // `Foo2.__float__` is `42.0` is 42.0 — while a subclass that inherits `float_float` is
            // copied from its own double without a Python call.
            if (f.getType() == PyType.FLOAT
                    || Specials.member(f.getType(), "__float__")
                            == Specials.member(PyType.FLOAT, "__float__")) {
                return f.getValue();
            }
        }
        if (Specials.member(value.getType(), "__float__") != null) {
            PyObject answer = asked(value, "__float__");
            if (!(answer instanceof PyFloat number)) {
                throw Slots.typeError(
                        "%s.__float__ returned non-float (type %s)",
                        value.getType().filedName(), answer.getType().filedName());
            }
            if (number.getType() != PyType.FLOAT) {
                // `float_new_impl` still takes a strict subclass answer, but says it is deprecated.
                PyRuntime.warn(
                        "__float__ returned non-float (type "
                                + number.getType().filedName()
                                + ").  The ability to return an instance of a strict subclass of"
                                + " float is deprecated, and may be removed in a future version of"
                                + " Python.",
                        "DeprecationWarning");
            }
            return number.getValue();
        }
        return isIndex(value) ? Numeric.integerAsDouble(asIndex(value)) : null;
    }

    /** Whether {@link #longOf} would convert {@code value} rather than decline it. */
    static boolean hasLongForm(PyObject value) {
        return asInteger(value) != null
                || Specials.member(value.getType(), "__int__") != null
                || isIndex(value);
    }

    /**
     * Whether {@code PyNumber_Long} would take {@code value} through its number slots rather than as
     * text: {@code nb_int} or {@code nb_index}, which a heap str subclass gains by writing either one.
     */
    static boolean hasNumberConversion(PyObject value) {
        return value instanceof PyInt
                || Specials.member(value.getType(), "__int__") != null
                || isIndex(value);
    }

    /**
     * {@code PyComplex_AsCComplex}'s answer, which is what every {@code cmath} function takes.
     *
     * <p>A {@code complex} is itself; anything else with {@code __complex__} is asked it and must answer
     * with a complex; otherwise the value is read as a real through {@link #floatOf} and lifted to
     * {@code real + 0j}. The refusal is {@code PyFloat_AsDouble}'s own sentence, which is why
     * {@code cmath.sin("1+2j")} complains about a str rather than parsing one.
     */
    static PyComplex complexOf(PyObject value) {
        if (value instanceof PyComplex complex) {
            return complex;
        }
        if (Specials.member(value.getType(), "__complex__") != null) {
            PyObject answer = asked(value, "__complex__");
            if (answer instanceof PyComplex complex) {
                return complex;
            }
            throw Slots.typeError(
                    "__complex__ returned non-complex (type %s)", answer.getType().name());
        }
        Double real = floatOf(value);
        if (real == null) {
            throw Slots.typeError("must be real number, not %s", value.getType().name());
        }
        return PyComplex.of(real, 0.0);
    }

    /**
     * Whether {@code PyNumber_Float} would take {@code value} through its number slots rather than as
     * text: {@code nb_float} or {@code nb_index}.
     */
    static boolean hasFloatOrIndex(PyObject value) {
        return Specials.member(value.getType(), "__float__") != null || isIndex(value);
    }

    /**
     * Whether {@code complex()} reads {@code value} as one of its two parts.
     *
     * <p>The gate is {@code nb_float} or {@code nb_index} or the name {@code complex} itself, and
     * {@code nb_int} is deliberately missing from it: {@code complex(Int())} refuses as though the class
     * filed nothing, because the constructor has no way to know that an {@code __int__} is a real number.
     */
    static boolean hasRealForm(PyObject value) {
        return value instanceof PyComplex
                || Specials.member(value.getType(), "__float__") != null
                || isIndex(value);
    }

    /**
     * An index, as a sequence wants it: an integer, or anything with {@code __index__}.
     *
     * @param what the word CPython puts in front of "indices" — "list", "tuple", "range", or "byte" for a
     *     {@code bytes}, which is the one sequence whose refusal names the element rather than itself
     */
    static BigInteger index(PyObject key, String what) {
        if (!isIndex(key)) {
            throw Slots.typeError(
                    "%s indices must be integers or slices, not %s", what, key.getType().filedName());
        }
        return asIndex(key);
    }

    /**
     * A bound of a slice.
     *
     * CPython words this refusal differently from an index's — the slice path can also accept
     * {@code None} and anything with {@code __index__}, and says so.
     */
    static BigInteger sliceIndex(PyObject value) {
        return indexOr(value, "slice indices must be integers or None or have an __index__ method");
    }

    /**
     * The {@code start} or {@code stop} of a {@code list}/{@code tuple} search, where {@code None} is
     * already taken as the whole sequence and so is not in the sentence.
     *
     * <p>The two forms are one function in CPython twice over — {@code _PyEval_SliceIndex} and
     * {@code _PyEval_SliceIndexNotNone} ({@code Python/ceval.c:3091} and {@code :3112}) — and the clinic
     * files the second one only into {@code index} and {@code count}. So {@code "ab"[Bad:None]} blames
     * the slice path with {@code None} in its list of acceptables while
     * {@code [1].index(1, Bad)} says only {@code slice indices must be integers or have an __index__
     * method}.
     */
    static BigInteger searchIndex(PyObject value) {
        return indexOr(value, "slice indices must be integers or have an __index__ method");
    }

    private static BigInteger indexOr(PyObject value, String refusal) {
        if (!isIndex(value)) {
            throw Slots.typeError("%s", refusal);
        }
        return asIndex(value);
    }

    /**
     * A count of work rather than a position: {@code maxsplit}, {@code replace}'s {@code count}.
     *
     * <p>CPython reads these into a {@code Py_ssize_t}, which is wider than the {@code int} an index
     * has to be and refuses an overflow in its own words: {@code split(b'a', 2**40)} is a list of the
     * whole bytes, while {@code split(b'a', 10**30)} is an {@code OverflowError}. Neither of those
     * numbers is ever an index, so neither gets {@link #fitsInt}'s message.
     *
     * <p>The argument's {@code __index__} is asked first, because {@code %n} in CPython's own argument
     * parser is {@code _PyNumber_Index} and {@code PyLong_AsSsize_t} and nothing else: a width may be a
     * value of any class that can answer as a number.
     */
    static long size(PyObject value) {
        BigInteger number = asIndex(value);
        // bitLength() counts the magnitude's bits, and a ssize_t is one signed 64-bit word:
        // 2**63 - 1 and -(2**63) both need 63 of them, and either number one wider does not fit.
        if (number.bitLength() > 63) {
            throw Slots.overflowError("Python int too large to convert to C ssize_t");
        }
        return number.longValue();
    }

    /**
     * {@code PyLong_AsSsize_t} with nothing in front of it: a C {@code Py_ssize_t} read out of an integer
     * and out of nothing else.
     *
     * <p>The gate is {@code PyLong_Check}, so this is the one converter of the three that never asks
     * {@code __index__}: {@code list_iterator.__setstate__(Index())} is refused as {@code an integer is
     * required}, the sentence this function owns, while {@code pop(Index())} walks the protocol and takes
     * the answer. A bool passes for being a subclass of {@code int} rather than for answering as one, and
     * the refusal of a number too wide for the word names the word, not the value.
     */
    static long asSsizeT(PyObject value) {
        BigInteger number = asInteger(value);
        if (number == null) {
            throw Slots.typeError("an integer is required");
        }
        if (number.bitLength() > 63) {
            throw Slots.overflowError("Python int too large to convert to C ssize_t");
        }
        return number.longValue();
    }

    /**
     * {@code PyNumber_AsSsize_t(value, PyExc_ValueError)}: a count asked of a value, with the overflow
     * complained about as a bad value rather than as a type.
     *
     * <p>The second argument is the whole difference from {@link #size} and it is visible in one word of
     * the sentence: {@code OSError.characters_written = 2**70} is {@code ValueError: cannot fit 'int' into
     * an index-sized integer} where {@code to_bytes(2**70)} is the {@code OverflowError} about a C
     * {@code ssize_t}. What arrives is a {@code Py_ssize_t} rather than an index, so the window is the
     * same sixty-four bits and only the refusal changes.
     *
     * <p>The name inside the sentence is the asked value's type, not the index it answered with —
     * {@code characters_written = Big()} where {@code __index__} returns {@code 2**70} is
     * {@code cannot fit 'Big' into an index-sized integer}, because {@code PyNumber_AsSsize_t} formats
     * the object it was handed before it converted it.
     */
    static long count(PyObject value) {
        BigInteger number = asIndex(value);
        if (number.bitLength() > 63) {
            throw Slots.valueError(
                    "cannot fit '%s' into an index-sized integer", value.getType().filedName());
        }
        return number.longValue();
    }

    /**
     * {@code PyNumber_AsSsize_t(value, PyExc_OverflowError)}: the count of a sequence repeat.
     *
     * <p>Of the three forms of this one converter this is the middle: the overflow is an
     * {@code OverflowError} like {@link #size}'s but says "index-sized" like {@link #count}'s, and it is
     * the only one whose refusal of a value with no {@code __index__} at all is not its own — that
     * refusal belongs to the caller, which has to say {@code can't multiply sequence by non-int of type
     * 'X'} where {@code _PyIndex_Check} failed, and {@code __index__ returned non-int} where the answer
     * was not a number.
     */
    static long repeat(PyObject value) {
        BigInteger number = asIndex(value);
        if (number.bitLength() > 63) {
            throw Slots.overflowError(
                    "cannot fit '%s' into an index-sized integer", value.getType().filedName());
        }
        return number.longValue();
    }

    /**
     * {@code _Py_convert_optional_to_ssize_t}: a size that may also be {@code None}.
     *
     * <p>Clinic declares {@code read}'s size and {@code readlines}' hint as {@code Py_ssize_t(accept=
     * {int, NoneType})} and hands both to one function in {@code modsupport.c}. Three routes, and only the
     * middle one reads the value: {@code None} leaves the caller's default standing, anything that can be
     * an index is converted by {@code PyNumber_AsSsize_t(..., PyExc_OverflowError)} — which overflows by
     * naming the asked value's type, {@code cannot fit 'int' into an index-sized integer} — and everything
     * else is refused without being asked, in a sentence none of the other converters of this family
     * writes.
     *
     * <p>A float is refused rather than narrowed, because the gate is {@code _PyIndex_Check} and a float
     * files no {@code __index__}: {@code readlines(1.5)} says {@code argument should be integer or None,
     * not 'float'} where {@code readline(1.5)} — plain {@code Py_ssize_t}, {@link #size} — says {@code
     * 'float' object cannot be interpreted as an integer}.
     */
    static long optionalSize(PyObject value, long whenNone) {
        if (value instanceof PyNone) {
            return whenNone;
        }
        if (!isIndex(value)) {
            throw Slots.typeError(
                    "argument should be integer or None, not '%s'", value.getType().filedName());
        }
        BigInteger number = asIndex(value);
        if (number.bitLength() > 63) {
            throw Slots.overflowError(
                    "cannot fit '%s' into an index-sized integer", value.getType().filedName());
        }
        return number.longValue();
    }

    /**
     * Whether an integer of any size is one Java can hold in an {@code int}, which is what a Python
     * index has to be before it can address anything.
     */
    static boolean fitsInt(BigInteger value) {
        // bitLength() counts the bits a magnitude needs, and an int has one of them for its sign.
        return value.bitLength() < 32;
    }

    /**
     * A length a padding or an expanded run of tabs has asked for, made into one Java can address.
     *
     * <p>The width of a padding is a {@code Py_ssize_t} on both sides, so a request wider than an array
     * gets past {@link #size} and reaches the allocator: CPython's {@code malloc} fails and answers an
     * empty {@code MemoryError}, and a Java string or array cannot even be numbered that far, so this
     * refuses the length the same way rather than inventing a sentence for it. The paddings of
     * {@code bytes} and of {@code str} both end up here; {@code bytes} has a refusal of its own one
     * step earlier, in {@link #byteSize}.
     *
     * <p>The bound is a few octets short of an {@code int} because an array carries a header: HotSpot
     * refuses a {@code byte[]} of the full {@code Integer.MAX_VALUE} with a Java {@code OutOfMemoryError}
     * that no Python {@code except} can catch — it takes {@code 2 ** 31 - 3} here and refuses the two
     * lengths above it — and the JDK's own collections stop at {@code Integer.MAX_VALUE - 8}. Anything
     * this side of that is a length a Java array can hold, so refusing it would be inventing a failure
     * the machine does not have.
     */
    static int total(long length) {
        if (length > ARRAY_MAX) {
            throw Slots.memoryError();
        }
        return (int) length;
    }

    /** The longest array this runtime can hand a Python object, which is short of a full {@code int}. */
    private static final long ARRAY_MAX = Integer.MAX_VALUE - 8L;

    /**
     * The widest {@code bytes} this CPython will try to allocate, which is short of a machine word.
     *
     * <p>{@code _PyBytes_FromSize} refuses a size that would not fit beside the header it gives a bytes
     * object — {@code size > PY_SSIZE_T_MAX - PyBytesObject_SIZE} — and says so before asking the
     * allocator, so a padding that wide answers {@code OverflowError: byte string is too large} where
     * one octet narrower answers {@code MemoryError}. Measured on this build, where the header is
     * {@code 24 + 8 + 1} octets: {@code b'ab'.center(2 ** 63 - 33)} overflows and
     * {@code center(2 ** 63 - 34)} runs out of memory. A {@code str} has no such check, because its
     * {@code pad()} adds the two margins back into the width it was given, which {@link #size} has
     * already bounded — so the widest paddings of {@code str} only ever fail as memory does.
     */
    static void byteSize(long size) {
        if (size > Long.MAX_VALUE - BYTES_HEADER) {
            throw Slots.overflowError("byte string is too large");
        }
    }

    /** What this CPython adds to the octets of a bytes object before it asks for memory. */
    private static final long BYTES_HEADER = 33;

    /**
     * A number CPython reads into a plain C {@code int}, which is half as wide as the word a
     * {@link #size size} is read into.
     *
     * <p>{@code bytes.expandtabs} and {@code str.expandtabs} take their tab size this way, and the
     * narrowness shows: {@code expandtabs(2 ** 31)} overflows while {@code split(sep, 2 ** 31)} is a
     * count like any other. The refusal of a number that is not one is the same sentence {@link #size}
     * uses, because both are read by {@code PyLong_AsInt} and {@code PyLong_AsSsize_t} rather than by a
     * converter that names the parameter.
     */
    static int cInteger(PyObject value) {
        BigInteger number = asIndex(value);
        if (!fitsInt(number)) {
            throw Slots.overflowError("Python int too large to convert to C int");
        }
        return number.intValue();
    }

    /**
     * A number CPython reads into a C {@code long}: the width a {@code lseek} position is asked for.
     *
     * <p>{@code FileIO.seek} converts its position inside {@code portable_lseek}, after the descriptor has
     * already been asked whether it is open at all, and a C {@code long} is what the system call takes. On
     * this platform the word is as wide as the one {@link #size} reads into, so only the sentence that
     * names it differs: {@code raw.seek(2 ** 70)} overflows as {@code C long} where {@code read(2 ** 70)}
     * overflows as {@code index-sized}.
     */
    static long cLong(PyObject value) {
        BigInteger number = asIndex(value);
        if (number.bitLength() > 63) {
            throw Slots.overflowError("Python int too large to convert to C long");
        }
        return number.longValue();
    }

    /**
     * {@code PyNumber_AsSsize_t(value, NULL)}: the clipping form, which refuses nothing for width.
     *
     * <p>A bound that no machine word holds is read as the widest one that does, which is why
     * {@code "abc".center(2 ** 70)} is an overflow while {@code a[2 ** 70:]} is simply an empty slice:
     * the slice path takes this form and the width path takes {@link #size}'s.
     */
    static long clipped(PyObject value) {
        BigInteger number = asIndex(value);
        if (number.bitLength() > 63) {
            return number.signum() < 0 ? Long.MIN_VALUE : Long.MAX_VALUE;
        }
        return number.longValue();
    }

    /**
     * An integer index made non-negative against {@code length}, and checked.
     *
     * @param item the value the index was read from, since the width refusal names its type: a
     *     {@code __index__} of {@code 2 ** 70} is {@code cannot fit 'Big' into an index-sized integer}
     *     while the same number written as a literal says {@code 'int'}
     * @param outOfRange the sequence's whole sentence for an index past the end, since {@code bytes}
     *     says only "index out of range" while the others name themselves
     * @throws IndexError for a value outside the sequence, including one too wide for a machine word
     */
    static int wrapIndex(PyObject item, BigInteger value, int length, String outOfRange) {
        if (value.bitLength() > 63) {
            // CPython checks the width before the bounds, so a huge index is not "out of range".
            throw Slots.indexError(
                    "cannot fit '%s' into an index-sized integer", item.getType().filedName());
        }
        // A word-wide index is still past the end, and only the width refusal above is about width:
        // a[2 ** 40] is an IndexError about a range, not one about an int that will not fit.
        long at = value.longValue();
        if (at < 0) {
            at += length;
        }
        if (at < 0 || at >= length) {
            throw Slots.indexError(outOfRange);
        }
        return (int) at;
    }

    /** {@code o} as a Java {@code String}, if it is a {@code str} and nothing else. */
    static String asText(PyObject o) {
        return o instanceof PyStr s ? s.getValue() : null;
    }

    // --- the decimal digit limit -----------------------------------------------------------

    /** The reference's default for {@code sys.get_int_max_str_digits}. */
    private static final int DEFAULT_MAX_STR_DIGITS = 4300;

    /**
     * {@code interp->long_state.max_str_digits}: the largest decimal digit run int/str conversion
     * allows, or zero for no limit.
     *
     * <p>The reference keeps this beside its thread state and reads it in both directions: a decimal
     * conversion longer than the limit is refused rather than computed. Only non-binary bases are
     * bounded — {@code hex}, {@code oct} and base 16 literals convert any size — and only the decimal
     * spelling of a number, which is why the same value can be written as hex without complaint.
     */
    private static int maxStrDigits = DEFAULT_MAX_STR_DIGITS;

    static int maxStrDigits() {
        return maxStrDigits;
    }

    static void setMaxStrDigits(int digits) {
        maxStrDigits = digits;
    }

    /**
     * The reference's to-str refusal: the limit is named but the value is not, because deciding how many
     * digits a value has is the very thing the limit exists to avoid.
     */
    private static PyRaise tooManyDigitsToStr(int max) {
        return Slots.valueError(
                "Exceeds the limit (%d digits) for integer string conversion; "
                        + "use sys.set_int_max_str_digits() to increase the limit",
                max);
    }

    /** The to-int refusal, which can count the digits because it was handed them. */
    private static PyRaise tooManyDigitsToInt(int max, int digits) {
        return Slots.valueError(
                "Exceeds the limit (%d digits) for integer string conversion: value has %d digits; "
                        + "use sys.set_int_max_str_digits() to increase the limit",
                max, digits);
    }

    /** {@code long_to_decimal_string_internal}'s decimal spelling of a value, bounded by the limit. */
    static String decimal(BigInteger value) {
        int max = maxStrDigits;
        long sizeA = (value.abs().bitLength() + 29) / 30;
        if (max > 0 && value.signum() != 0) {
            // `long_to_decimal_string_internal` bounds the work before it starts: 30 bits per internal
            // digit, and a check that is deliberately a little fuzzy so it can run in constant time.
            long limit = 10L * max / (3 * 30) + 2;
            if (sizeA >= limit && max / (3 * 30) <= (sizeA - 11) / 10) {
                throw tooManyDigitsToStr(max);
            }
        }
        if (sizeA > 1000) {
            // `WITH_PYLONG_MODULE`: past a thousand 30-bit digits the reference hands the conversion
            // to the pure-Python `_pylong.int_to_decimal_string`, which is asymptotically faster and
            // checks the answer's type before trusting it. The digit limit above is already settled,
            // so the delegated text needs no second bound.
            return pylongDecimal(value);
        }
        String text = value.toString();
        if (max > 0 && value.signum() != 0 && text.length() - (value.signum() < 0 ? 1 : 0) > max) {
            throw tooManyDigitsToStr(max);
        }
        return text;
    }

    /** {@code pylong_int_to_decimal_string}: the module's answer, which must be a {@code str}. */
    private static String pylongDecimal(BigInteger value) {
        PyObject function = Slots.getAttr(
                PyRuntime.importModule("_pylong"), "int_to_decimal_string");
        PyObject answer = Slots.call(function, new PyObject[] {PyInt.of(value)}, null);
        if (!(answer instanceof PyStr text)) {
            throw Slots.typeError("_pylong.int_to_decimal_string did not return a str");
        }
        return text.getValue();
    }

    /**
     * {@code pylong_int_from_string}: the asymptotically faster reader the reference uses for a
     * decimal literal longer than 6000 digits.
     *
     * <p>The module answers an {@code int}, and the reference refuses anything else with a
     * {@code TypeError} that names the function — the answer comes from Python, so its type is a
     * boundary check rather than a promise.
     */
    static BigInteger pylongIntFromString(String digits) {
        PyObject function = Slots.getAttr(
                PyRuntime.importModule("_pylong"), "int_from_string");
        PyObject answer = Slots.call(function, new PyObject[] {PyStr.of(digits)}, null);
        if (!(answer instanceof PyInt value)) {
            throw Slots.typeError("_pylong.int_from_string did not return an int");
        }
        return value.getValue();
    }

    /**
     * {@code _PyLong_FromString}'s bound, asked after the literal has validated and for a non-binary
     * base only: a power-of-two base reads linearly whatever its length.
     */
    static void checkParsedDigits(int base, int digits) {
        int max = maxStrDigits;
        boolean binary = Integer.bitCount(base) == 1;
        if (max > 0 && !binary && digits > max) {
            throw tooManyDigitsToInt(max, digits);
        }
    }
}
