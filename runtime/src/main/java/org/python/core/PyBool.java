package org.python.core;

import java.math.BigInteger;

public final class PyBool extends PyObject {

    public static final PyBool TRUE = new PyBool(true);
    public static final PyBool FALSE = new PyBool(false);

    private static final BigInteger ONE = BigInteger.ONE;
    private static final BigInteger ZERO = BigInteger.ZERO;

    private final boolean value;

    private PyBool(boolean value) {
        super(PyType.BOOL);
        this.value = value;
    }

    public static PyBool of(boolean value) {
        return value ? TRUE : FALSE;
    }

    public boolean getValue() {
        return value;
    }

    // --- numeric slots ---------------------------------------------------------------------
    //
    // A bool computes as the integer it stands for, which is why every one of these answers is an
    // {@code int} rather than another bool: {@code True + True} is {@code 2}. The bitwise three are
    // the exception CPython writes twice over: two bools keep a bool ({@code True & True} is
    // {@code True}), while a bool and anything else falls through to the integer slot
    // ({@code True & 1} is {@code 1}).

    @Override
    public PyObject binaryOp(BinaryOp op, PyObject other) {
        if (other instanceof PyBool b && isBitwise(op)) {
            return bothTruthValues(op, this, b);
        }
        return Numeric.integerSlot(op, this, other);
    }

    @Override
    public PyObject reflectedOp(BinaryOp op, PyObject other) {
        if (other instanceof PyBool b && isBitwise(op)) {
            return bothTruthValues(op, b, this);
        }
        return Numeric.integerSlot(op, other, this);
    }

    private static boolean isBitwise(BinaryOp op) {
        return op == BinaryOp.AND || op == BinaryOp.OR || op == BinaryOp.XOR;
    }

    private static PyObject bothTruthValues(BinaryOp op, PyBool left, PyBool right) {
        return of(
                switch (op) {
                    case AND -> left.value && right.value;
                    case OR -> left.value || right.value;
                    default -> left.value != right.value;
                });
    }

    @Override
    public PyObject unaryOp(UnaryOp op) {
        if (op == UnaryOp.INVERT) {
            warnInverted();
        }
        return Numeric.unary(op, this);
    }

    /** {@code bool_invert}'s DeprecationWarning, written by the operator and by {@code __invert__}. */
    static void warnInverted() {
        PyRuntime.warn(
                "Bitwise inversion '~' on bool is deprecated and will be removed "
                        + "in Python 3.16. This returns the bitwise inversion of the "
                        + "underlying int object and is usually not what you expect from "
                        + "negating a bool. Use the 'not' operator for boolean negation or "
                        + "~int(x) if you really want the bitwise inversion of the "
                        + "underlying int.",
                "DeprecationWarning");
    }

    @Override
    public PyObject richCompare(CompareOp cmp, PyObject other) {
        return Numeric.compare(cmp, this, other);
    }

    /** {@code bool(False)} is false, which the fallthrough to {@code __len__} would not say. */
    @Override
    public PyObject truth() {
        return this;
    }

    /**
     * The attributes a {@code bool} answers.
     *
     * <p>Every one of them — {@code real} and the other three numeric properties included — is a row in
     * {@code int}'s table that the lookup order reaches, so nothing here is special-cased. See {@link
     * #adaptedFor}, which is what lets an {@code int} body run on a receiver that is a {@code bool} in
     * Java.
     */
    @Override
    public PyObject getAttr(String name) {
        return Members.find(this, name);
    }

    /** An {@code int} method asked of a {@code bool} runs on the integer the bool is. */
    @Override
    PyObject adaptedFor(PyType declaring) {
        return declaring == PyType.INT ? asInt() : this;
    }

    private PyInt asInt() {
        return PyInt.of(value ? 1 : 0);
    }

    /** {@code hash(True) == hash(1)} is an invariant of the numeric tower, not an optimisation. */
    @Override
    public long hash() {
        return value ? 1 : 0;
    }

    @Override
    public boolean eq(PyObject other) {
        if (other instanceof PyBool b) {
            return value == b.value;
        }
        if (other instanceof PyInt i) {
            return i.getValue().equals(value ? ONE : ZERO);
        }
        return other instanceof PyFloat f && f.getValue() == (value ? 1.0 : 0.0);
    }

    @Override
    public String str() {
        return value ? "True" : "False";
    }

    @Override
    public String repr() {
        return str();
    }
}
