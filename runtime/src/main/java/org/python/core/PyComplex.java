package org.python.core;

public class PyComplex extends PyObject {

    private final double real;
    private final double imaginary;

    PyComplex(PyType kind, double real, double imaginary) {
        super(kind);
        this.real = real;
        this.imaginary = imaginary;
    }

    private PyComplex(double real, double imaginary) {
        this(PyType.COMPLEX, real, imaginary);
    }

    public static PyComplex of(double real, double imaginary) {
        return new PyComplex(real, imaginary);
    }

    public double real() {
        return real;
    }

    public double imaginary() {
        return imaginary;
    }

    PyFloat realPart() {
        return PyFloat.of(real);
    }

    boolean imaginaryIsZero() {
        return imaginary == 0.0;
    }

    // --- numeric slots ---------------------------------------------------------------------

    @Override
    public PyObject binaryOp(BinaryOp op, PyObject other) {
        return Numeric.complexSlot(op, this, other);
    }

    @Override
    public PyObject reflectedOp(BinaryOp op, PyObject other) {
        // `complex_<op>` called as `slotw(v, w)`: the operand order is the expression's, not ours.
        return Numeric.complexSlot(op, other, this);
    }

    @Override
    public PyObject unaryOp(UnaryOp op) {
        return Numeric.unary(op, this);
    }

    /**
     * {@code complex_richcompare}: equality against the rest of the tower, and a decline for anything
     * else so the other operand — or the operator — gets its say.
     *
     * <p>Only {@code int}, {@code float} and {@code complex} are read here, exactly as the C
     * {@code COMPLEX_BINOP} gate reads them: {@code (2+0j) == Cmp(2.0)} declines, and it is
     * {@code Cmp.__eq__} that answers. An integer is compared through the float of the real part so a
     * number too wide for a double still compares exactly.
     */
    @Override
    public PyObject richCompare(CompareOp cmp, PyObject other) {
        if (cmp != CompareOp.EQ && cmp != CompareOp.NE) {
            return PyNotImplemented.INSTANCE;
        }
        boolean equal;
        if (other instanceof PyComplex part) {
            equal = real == part.real && imaginary == part.imaginary;
        } else if (other instanceof PyFloat f) {
            equal = imaginary == 0.0 && real == f.getValue();
        } else if (other instanceof PyInt || other instanceof PyBool) {
            if (imaginary != 0.0) {
                return PyBool.of(cmp == CompareOp.NE);
            }
            return PyFloat.of(real).richCompare(cmp, other);
        } else {
            return PyNotImplemented.INSTANCE;
        }
        return PyBool.of(cmp == CompareOp.EQ ? equal : !equal);
    }

    /**
     * A complex is false only when both parts are zero.
     *
     * Ordering is not here because it is not a slot of {@code complex} in CPython either: the base
     * class declines an ordering test, and {@link Slots} turns two declinations into the error that
     * names both types.
     */
    @Override
    public PyObject truth() {
        return PyBool.of(real != 0.0 || imaginary != 0.0);
    }

    /**
     * The five names of {@code complex_methods}, bound.
     *
     * <p>{@code real} and {@code imag} are not here: they are {@code member_descriptor}s filed in the
     * type's own dictionary, which the ordinary read reaches through {@link TypeDict} — and they are read
     * twice over in this file, once by the descriptor and once by {@link #realPart()}.
     */
    @Override
    public PyObject getAttr(String name) {
        return Members.find(this, name);
    }

    private static final Members METHODS = Members.of(PyType.COMPLEX)
            .addNoArgument("conjugate", PyComplex::conjugated)
            .addNoArgument("__complex__", PyComplex::exactly)
            .addNoArgument("__getnewargs__", PyComplex::newArguments)
            .addOne("__format__", PyComplex::formatted)
            .addClassNamed("from_number", PyComplex::fromNumber)
            // The five sentences `complex_methods` files (Objects/complexobject.c:1331), every one of them
            // read out of `Objects/clinic/complexobject.c.h` through the `*_METHODDEF` macro the table
            // names — `complex` writes no row by hand, and so all five carry a table of their own.
            // `__getnewargs__` is the silence of a table with nothing written under it, `from_number` is
            // the one `$type` row whose `METH_CLASS` flag makes `complex.__dict__` file a
            // `classmethod_descriptor` while the other four are plain `method_descriptor`s, and
            // `__format__` is the one `METH_O`.
            .document(
                    "from_number",
                    "from_number($type, number, /)\n"
                            + "--\n"
                            + "\n"
                            + "Convert number to a complex floating-point number.")
            .document(
                    "conjugate",
                    "conjugate($self, /)\n"
                            + "--\n"
                            + "\n"
                            + "Return the complex conjugate of its argument."
                            + " (3-4j).conjugate() == 3+4j.")
            .document(
                    "__complex__",
                    "__complex__($self, /)\n"
                            + "--\n"
                            + "\n"
                            + "Convert this value to exact type complex.")
            .document("__getnewargs__", "__getnewargs__($self, /)\n--\n\n")
            .document(
                    "__format__",
                    "__format__($self, format_spec, /)\n"
                            + "--\n"
                            + "\n"
                            + "Convert to a string according to format_spec.");

    /** {@code complex_conjugate}: the same real part and the imaginary part the other sign. */
    private static PyObject conjugated(PyObject self) {
        PyComplex z = (PyComplex) self;
        return PyComplex.of(z.real(), -z.imaginary());
    }

    /** {@code complex___complex___impl}: the value itself if exact, else an exact copy of the pair. */
    private static PyObject exactly(PyObject self) {
        PyComplex z = (PyComplex) self;
        if (z.getType() == PyType.COMPLEX) {
            return z;
        }
        return PyComplex.of(z.real, z.imaginary);
    }

    /** {@code complex___getnewargs___impl}: the two doubles {@code __new__} was built from. */
    private static PyObject newArguments(PyObject self) {
        PyComplex z = (PyComplex) self;
        return PyTuple.of(PyFloat.of(z.real()), PyFloat.of(z.imaginary()));
    }

    /** {@code complex.__format__}: {@code str(self)} for no spec, else the complex writer's reading. */
    private static PyObject formatted(PyObject self, PyObject spec) {
        if (!(spec instanceof PyStr text)) {
            throw Slots.typeError(
                    "__format__() argument must be str, not %s", Slots.argumentName(spec));
        }
        if (text.getValue().isEmpty()) {
            return PyStr.of(self.str());
        }
        PyComplex z = (PyComplex) self;
        return PyStr.of(
                Formats.complex(
                        z.real(), z.imaginary(), text.getValue(), self.getType().name()));
    }

    /**
     * {@code complex_from_number}: the number read as the pair it stands for.
     *
     * <p>An exact complex asked of the exact type passes straight through — {@code
     * complex.from_number(z) is z} — while anything else is converted by {@code PyComplex_AsCComplex},
     * which is why a complex subclass is copied and a class with {@code __complex__} is asked it.
     * On a subclass the answer is built with the plain pair and wrapped by calling the class, as
     * {@code PyObject_CallOneArg((PyObject *)type, result)} does.
     */
    private static PyObject fromNumber(PyObject type, PyObject[] args, String[] kwNames) {
        Arguments.exactlyOne("complex.from_number()", args, kwNames);
        PyObject number = args[0];
        if (number instanceof PyComplex taken
                && taken.getType() == PyType.COMPLEX
                && type == PyType.COMPLEX) {
            return taken;
        }
        PyComplex converted = Numbers.complexOf(number);
        PyObject result = PyComplex.of(converted.real(), converted.imaginary());
        if (type != PyType.COMPLEX) {
            return Slots.call(type, new PyObject[] {result}, null);
        }
        return result;
    }

    @Override
    public long hash() {
        return PyHash.complexHash(real, imaginary);
    }

    /**
     * A complex is the most general of the numeric types, so it answers comparisons with float and
     * int itself rather than passing them back — {@code float} and {@code int} both defer here, and
     * a complex that deferred too would recurse.
     */
    @Override
    public boolean eq(PyObject other) {
        if (other instanceof PyComplex c) {
            return real == c.real && imaginary == c.imaginary;
        }
        if (other instanceof PyFloat f) {
            return imaginary == 0.0 && real == f.getValue();
        }
        if (other instanceof PyInt || other instanceof PyBool) {
            return imaginary == 0.0 && realPart().eq(other);
        }
        // CPython's complex_richcompare converts with PyComplex_AsCComplex, which asks `__complex__`.
        // That is how `(0.25+0j) == Decimal('0.25')` is True: the Decimal names itself a complex value.
        if (other instanceof PyInstance) {
            PyObject converted;
            try {
                converted = Specials.invoke(other, "__complex__");
            } catch (PyRaise raised) {
                if (!raised.value().exceptionType().matches(ExceptionTypes.TYPE_ERROR)) {
                    throw raised;
                }
                return false;
            }
            if (!Slots.declined(converted) && converted instanceof PyComplex c) {
                return eq(c);
            }
        }
        return false;
    }

    /**
     * CPython's {@code complex_repr}: a positive real zero hides the real part and the parentheses
     * with it, every part is a float repr without the {@code .0}, and the imaginary part always
     * carries a sign.
     */
    @Override
    public String repr() {
        if (real == 0.0 && Double.compare(real, -0.0) != 0) {
            return PyFloat.format(imaginary, false) + "j";
        }
        return "(" + PyFloat.format(real, false) + signedImaginary() + "j)";
    }

    private String signedImaginary() {
        String part = PyFloat.format(imaginary, false);
        return part.startsWith("-") ? part : "+" + part;
    }
}
