package org.python.core;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.util.List;

/**
 * The {@code math} module: the C library's floating-point functions over Python numbers.
 *
 * <p>Every function here reads its arguments exactly as CPython's {@code math_1} and {@code math_2}
 * converters do: a value with no {@code __float__} is refused with {@code must be real number, not X},
 * and the C library's two errno answers become the two Python exceptions — {@code ValueError: math domain
 * error} for a value outside the function's domain and {@code OverflowError: math range error} for a
 * result too large to represent. The integer functions ({@code factorial}, {@code isqrt}, {@code comb},
 * {@code perm}, {@code gcd}, {@code lcm}) do their arithmetic in {@link BigInteger} and never round.
 *
 * <p>{@code erf} is absent. Java's standard library has no implementation of it, and nothing this runtime
 * can import asks for one; {@code erfc} is here because {@code statistics} imports it at module level.
 * {@code gamma}, {@code lgamma} and {@code erfc} are not libm calls but approximations — Lanczos for the
 * first two and the regularized incomplete gamma for the third — so a value may differ from the reference
 * in the last few ulp, the deviation {@code PLAN.md} names.
 */
final class MathModule {

    private static final String DOC =
            "This module provides access to the mathematical functions\n"
            + "defined by the C standard.";

    private static final BigInteger ZERO = BigInteger.ZERO;
    private static final BigInteger ONE = BigInteger.ONE;
    private static final BigInteger LONG_MAX = BigInteger.valueOf(Long.MAX_VALUE);
    private static final BigInteger LONG_MIN = BigInteger.valueOf(Long.MIN_VALUE);

    private MathModule() {
    }

    static PyModule newModule() {
        PyModule module = new PyModule("math");
        module.set("__doc__", PyStr.of(DOC));
        PyRuntime.markBuiltIn(module, "math");
        module.set("pi", PyFloat.of(Math.PI));
        module.set("e", PyFloat.of(Math.E));
        module.set("tau", PyFloat.of(Math.PI * 2));
        module.set("inf", PyFloat.of(Double.POSITIVE_INFINITY));
        module.set("nan", PyFloat.of(Double.NaN));

        module.set("sqrt", unary("sqrt", x -> {
            if (x < 0) {
                throw Slots.valueError("expected a nonnegative input, got %s",
                        PyFloat.of(x).repr());
            }
            return Math.sqrt(x);
        }));
        module.set("exp", unary("exp", Math::exp));
        module.set("exp2", unary("exp2", x -> Math.pow(2, x)));
        module.set("expm1", unary("expm1", Math::expm1));
        module.set("log", logarithmlike());
        module.set("log2", logOne("log2", MathModule::logarithm2));
        module.set("log10", logOne("log10", Math::log10));
        module.set("log1p", unary("log1p", x -> {
            if (x <= -1) {
                throw Slots.valueError("expected argument value > -1, got %s",
                        PyFloat.of(x).repr());
            }
            return Math.log1p(x);
        }));
        module.set("sin", finiteArgument("sin", Math::sin));
        module.set("cos", finiteArgument("cos", Math::cos));
        module.set("tan", finiteArgument("tan", Math::tan));
        module.set("asin", unary("asin", x -> boundedUnit(x, Math.asin(x))));
        module.set("acos", unary("acos", x -> boundedUnit(x, Math.acos(x))));
        module.set("atan", unary("atan", Math::atan));
        module.set("sinh", unary("sinh", Math::sinh));
        module.set("cosh", unary("cosh", Math::cosh));
        module.set("tanh", unary("tanh", Math::tanh));
        module.set("asinh", unary("asinh", MathModule::inverseHyperbolicSine));
        module.set("acosh", unary("acosh", x -> {
            if (x < 1) {
                throw Slots.valueError("expected argument value not less than 1, got %s",
                        PyFloat.of(x).repr());
            }
            // `log(x + sqrt(x²-1))` overflows for large x and cancels near 1; each branch below
            // stays in range and keeps the digits the data file asks for.
            if (x > 1e154) {
                return StrictMath.log(x) + 0.6931471805599453;
            }
            double difference = x - 1;
            return StrictMath.log1p(difference + Math.sqrt(difference * (x + 1)));
        }));
        module.set("atanh", unary("atanh", x -> {
            if (x <= -1 || x >= 1) {
                throw Slots.valueError("expected a number between -1 and 1, got %s",
                        PyFloat.of(x).repr());
            }
            // atanh(x) = (log(1+x) - log(1-x)) / 2. The quotient form `log1p(2x/(1-x))` rounds
            // 2x/(1-x) to -1 for x just above -1 and answers -inf; the two logarithms keep their
            // own digits, and being opposite in sign they add rather than cancel near zero.
            return 0.5 * (StrictMath.log1p(x) - StrictMath.log1p(-x));
        }));
        module.set("degrees", unary("degrees", Math::toDegrees));
        module.set("radians", unary("radians", Math::toRadians));
        module.set("fabs", unary("fabs", Math::abs));
        module.set("cbrt", unary("cbrt", Math::cbrt));
        module.set("floor", integral("floor", Math::floor));
        module.set("ceil", integral("ceil", Math::ceil));
        module.set("trunc", truncating());

        module.set("isinf", predicate("isinf", Double::isInfinite));
        module.set("isnan", predicate("isnan", Double::isNaN));
        module.set("isfinite", predicate("isfinite", Double::isFinite));

        module.set("atan2", binary("atan2", Math::atan2));
        module.set("copysign", binary("copysign", Math::copySign));
        module.set("fmod", binary("fmod", (x, y) -> {
            // A NaN operand propagates before the zero check: `fmod(nan, 0)` is NaN, not a domain error.
            if (Double.isNaN(x) || Double.isNaN(y)) {
                return Double.NaN;
            }
            if (y == 0 || (Double.isInfinite(x) && Double.isFinite(y))) {
                throw domain();
            }
            double answer = x % y;
            if (Double.isNaN(answer)) {
                throw domain();
            }
            return answer;
        }));
        module.set("remainder", binary("remainder", (x, y) -> {
            if (Double.isNaN(x)) {
                return x;
            }
            if (Double.isNaN(y)) {
                return y;
            }
            if (y == 0 || (Double.isInfinite(x) && Double.isFinite(y))) {
                throw domain();
            }
            return Math.IEEEremainder(x, y);
        }));
        module.set("pow", binary("pow", MathModule::power));
        module.set("nextafter", nextafter());
        module.set("fma", new PyNativeFunction("fma", (args, kwNames) -> {
            Arguments.between("fma", args, kwNames, 3, 3);
            double x = real(args[0]);
            double y = real(args[1]);
            double z = real(args[2]);
            double answer = Math.fma(x, y, z);
            // `math_fma_impl`'s two refusals: the IEEE answers for inf*0 and inf-inf are NaN, but
            // the reference reports the invalid operation and the finite-inputs overflow instead.
            if (Double.isFinite(answer)) {
                return PyFloat.of(answer);
            }
            if (Double.isNaN(answer)) {
                if (!Double.isNaN(x) && !Double.isNaN(y) && !Double.isNaN(z)) {
                    throw Slots.valueError("invalid operation in fma");
                }
            } else if (Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)) {
                throw Slots.overflowError("overflow in fma");
            }
            return PyFloat.of(answer);
        }));
        module.set("ldexp", new PyNativeFunction("ldexp", (args, kwNames) -> {
            Arguments.between("ldexp", args, kwNames, 2, 2);
            double x = real(args[0]);
            // A C long that does not fit saturates, as `PyLong_AsLongAndOverflow` makes it: the
            // exponent may be `10**40` and the answer is still defined for zeros and infinities.
            BigInteger given = Numbers.asIndex(args[1]);
            long exponent;
            if (given.compareTo(LONG_MAX) > 0) {
                exponent = Long.MAX_VALUE;
            } else if (given.compareTo(LONG_MIN) < 0) {
                exponent = Long.MIN_VALUE;
            } else {
                exponent = given.longValueExact();
            }
            double answer;
            if (x == 0.0 || !Double.isFinite(x)) {
                answer = x;
            } else if (exponent > Integer.MAX_VALUE) {
                answer = Math.copySign(Double.POSITIVE_INFINITY, x);
            } else if (exponent < Integer.MIN_VALUE) {
                answer = Math.copySign(0.0, x);
            } else {
                answer = Math.scalb(x, (int) exponent);
            }
            if (Double.isInfinite(answer) && Double.isFinite(x)) {
                throw Slots.overflowError("math range error");
            }
            return PyFloat.of(answer);
        }));
        module.set("hypot", new PyNativeFunction("hypot", (args, kwNames) -> {
            refuseKeywords("hypot", kwNames);
            double[] coordinates = new double[args.length];
            double max = 0.0;
            boolean foundNan = false;
            for (int i = 0; i < args.length; i++) {
                double value = Math.abs(real(args[i]));
                coordinates[i] = value;
                foundNan |= Double.isNaN(value);
                if (value > max) {
                    max = value;
                }
            }
            return PyFloat.of(vectorNorm(coordinates, max, foundNan));
        }));
        module.set("dist", new PyNativeFunction("dist", (args, kwNames) -> {
            Arguments.between("dist", args, kwNames, 2, 2);
            List<PyObject> p = drain(args[0]);
            List<PyObject> q = drain(args[1]);
            if (p.size() != q.size()) {
                throw Slots.valueError("both points must have the same number of dimensions");
            }
            double[] differences = new double[p.size()];
            double max = 0.0;
            boolean foundNan = false;
            for (int i = 0; i < p.size(); i++) {
                double difference = Math.abs(real(p.get(i)) - real(q.get(i)));
                differences[i] = difference;
                foundNan |= Double.isNaN(difference);
                if (difference > max) {
                    max = difference;
                }
            }
            return PyFloat.of(vectorNorm(differences, max, foundNan));
        }));

        module.set("frexp", unaryPair("frexp", MathModule::frexp));
        module.set("modf", unaryPair("modf", MathModule::modf));
        module.set("isclose", isclose());
        module.set("ulp", unary("ulp", MathModule::ulp));
        module.set("gamma", unary("gamma", MathModule::gamma));
        module.set("lgamma", unary("lgamma", MathModule::logGamma));
        module.set("erf", unary("erf", MathModule::errorFunction));
        module.set("erfc", unary("erfc", MathModule::complementaryError));

        module.set("factorial", new PyNativeFunction("factorial", (args, kwNames) -> {
            Arguments.exactlyOne("math.factorial()", args, kwNames);
            return PyInt.of(factorial(Numbers.asIndex(args[0])));
        }));
        module.set("isqrt", new PyNativeFunction("isqrt", (args, kwNames) -> {
            Arguments.exactlyOne("math.isqrt()", args, kwNames);
            BigInteger n = Numbers.asIndex(args[0]);
            if (n.signum() < 0) {
                throw Slots.valueError("isqrt() argument must be nonnegative");
            }
            return PyInt.of(n.sqrt());
        }));
        module.set("comb", new PyNativeFunction("comb", (args, kwNames) -> {
            Arguments.between("comb", args, kwNames, 2, 2);
            BigInteger n = Numbers.asIndex(args[0]);
            BigInteger k = Numbers.asIndex(args[1]);
            nonNegative("n", n);
            nonNegative("k", k);
            return PyInt.of(combinations(n, k));
        }));
        module.set("perm", new PyNativeFunction("perm", (args, kwNames) -> {
            Arguments.between("perm", args, kwNames, 1, 2);
            BigInteger n = Numbers.asIndex(args[0]);
            // `perm(n, None)` is `factorial(n)`, the reference's own shortcut.
            if (args.length > 1 && args[1] == PyNone.INSTANCE) {
                return PyInt.of(factorial(n));
            }
            BigInteger k = args.length > 1 ? Numbers.asIndex(args[1]) : n;
            nonNegative("n", n);
            nonNegative("k", k);
            return PyInt.of(permutations(n, k));
        }));
        module.set("gcd", new PyNativeFunction("gcd", (args, kwNames) -> {
            refuseKeywords("gcd", kwNames);
            BigInteger answer = ZERO;
            for (PyObject arg : args) {
                answer = answer.gcd(Numbers.asIndex(arg));
            }
            return PyInt.of(answer);
        }));
        module.set("lcm", new PyNativeFunction("lcm", (args, kwNames) -> {
            refuseKeywords("lcm", kwNames);
            BigInteger answer = ONE;
            boolean zero = false;
            for (PyObject arg : args) {
                // Every argument is indexed even after a zero has been seen: `lcm(120, 0, 84.0)`
                // still refuses the float, which is what the reference's loop checks on each turn.
                BigInteger value = Numbers.asIndex(arg).abs();
                if (value.signum() == 0) {
                    zero = true;
                } else if (!zero) {
                    answer = answer.divide(answer.gcd(value)).multiply(value);
                }
            }
            return PyInt.of(zero ? ZERO : answer);
        }));
        module.set("prod", prod());
        module.set("fsum", fsum());
        module.set("sumprod", sumprod());
        return module;
    }

    /** {@code log(sqrt(pi))}, the exact {@code lgamma(0.5)} the {@code erfc} expansions divide by. */
    private static final double LOG_SQRT_PI = 0.5723649429247001;

    // --- the Lanczos approximation -----------------------------------------------------------------
    //
    // The reference does not call the platform's tgamma/lgamma: mathmodule.c carries its own Lanczos
    // approximation (N=13, g=6.02468004077673) because libm's versions disagree across platforms
    // (gh-70309). Java has neither function at all, so this is that code transcribed — the same
    // coefficients, the same separation of the positive and negative branches, and the same
    // correction for the rounding of `x + g - 0.5`. The reflection formula supplies x < 0.

    private static final double LANCZOS_G = 6.024680040776729583740234375;
    private static final double LANCZOS_G_MINUS_HALF = 5.524680040776729583740234375;

    private static final double[] LANCZOS_NUM = {
        23531376880.410759688572007674451636754734846804940,
        42919803642.649098768957899047001988850926355848959,
        35711959237.355668049440185451547166705960488635843,
        17921034426.037209699919755754458931112671403265390,
        6039542586.3520280050642916443072979210699388420708,
        1439720407.3117216736632230727949123939715485786772,
        248874557.86205415651146038641322942321632125127801,
        31426415.585400194380614231628318205362874684987640,
        2876370.6289353724412254090516208496135991145378768,
        186056.26539522349504029498971604569928220784236328,
        8071.6720023658162106380029022722506138218516325024,
        210.82427775157934587250973392071336271166969580291,
        2.5066282746310002701649081771338373386264310793408,
    };

    /** The denominator is {@code x(x+1)...(x+LANCZOS_N-2)}. */
    private static final double[] LANCZOS_DEN = {
        0.0, 39916800.0, 120543840.0, 150917976.0, 105258076.0, 45995730.0,
        13339535.0, 2637558.0, 357423.0, 32670.0, 1925.0, 66.0, 1.0,
    };

    /** {@code n!} for {@code n} from 1 through {@link #GAMMA_INTEGRAL.length}. */
    private static final double[] GAMMA_INTEGRAL = {
        1.0, 1.0, 2.0, 6.0, 24.0, 120.0, 720.0, 5040.0, 40320.0, 362880.0,
        3628800.0, 39916800.0, 479001600.0, 6227020800.0, 87178291200.0,
        1307674368000.0, 20922789888000.0, 355687428096000.0,
        6402373705728000.0, 121645100408832000.0, 2432902008176640000.0,
        51090942171709440000.0, 1124000727777607680000.0,
    };

    private static final double LOGPI = 1.144729885849400174143427351353058711647;

    /** {@code L_g(x)}, the Lanczos sum, for positive x. */
    private static double lanczosSum(double x) {
        double num = 0.0;
        double den = 0.0;
        if (x < 5.0) {
            for (int i = LANCZOS_NUM.length; --i >= 0; ) {
                num = num * x + LANCZOS_NUM[i];
                den = den * x + LANCZOS_DEN[i];
            }
        } else {
            // The obvious evaluation overflows for large x; rescaling numerator and denominator by
            // x**(1-N) turns the polynomial into one in 1/x and also cuts the rounding error.
            for (int i = 0; i < LANCZOS_NUM.length; i++) {
                num = num / x + LANCZOS_NUM[i];
                den = den / x + LANCZOS_DEN[i];
            }
        }
        return num / den;
    }

    /**
     * {@code sin(πx)}, the reflection formula's factor, reduced to a quadrant before the sine.
     *
     * <p>Computing {@code π*x} first rounds away the digits that matter near an integer; the
     * reference folds {@code |x|} into {@code [0, 2]} and then picks sine or cosine of a small
     * multiple, which keeps {@code sin(πx)} exact at the integers' neighbours.
     */
    private static double sinPi(double x) {
        double y = Math.abs(x) % 2.0;
        int quadrant = (int) Math.round(2.0 * y);
        double answer;
        switch (quadrant) {
            case 0 -> answer = Math.sin(Math.PI * y);
            case 1 -> answer = Math.cos(Math.PI * (y - 0.5));
            // -sin(π(y-1)) is not equivalent: it would give -0.0 where the reference gives 0.0.
            case 2 -> answer = Math.sin(Math.PI * (1.0 - y));
            case 3 -> answer = -Math.cos(Math.PI * (y - 1.5));
            default -> answer = Math.sin(Math.PI * (y - 2.0));
        }
        return Math.copySign(1.0, x) * answer;
    }

    /**
     * {@code gamma(x)}: the reference's {@code m_tgamma}, a rational Lanczos approximation.
     *
     * <p>The two refusals carry the reference's C errno answers: a pole or a negative integer sets
     * {@code EDOM} (the {@code ValueError} below), and a result the double cannot hold sets
     * {@code ERANGE} (the {@code OverflowError}). Negative arguments below {@code -200} underflow
     * to a signed zero rather than overflowing, which is why the branch divides instead of
     * multiplying out.
     */
    private static double gamma(double x) {
        if (!Double.isFinite(x)) {
            if (Double.isNaN(x) || x > 0.0) {
                return x;
            }
            throw Slots.valueError("expected a noninteger or positive integer, got %s",
                    PyFloat.of(x).repr());
        }
        if (x == 0.0) {
            throw Slots.valueError("expected a noninteger or positive integer, got %s",
                    PyFloat.of(x).repr());
        }
        if (x == Math.floor(x)) {
            if (x < 0.0) {
                throw Slots.valueError("expected a noninteger or positive integer, got %s",
                        PyFloat.of(x).repr());
            }
            if (x <= GAMMA_INTEGRAL.length) {
                return GAMMA_INTEGRAL[(int) x - 1];
            }
        }
        double absx = Math.abs(x);
        if (absx < 1e-20) {
            // gamma(x) ~ 1/x here, and 1/x is exact enough to be the answer itself.
            double answer = 1.0 / x;
            if (Double.isInfinite(answer)) {
                throw Slots.overflowError("math range error");
            }
            return answer;
        }
        if (absx > 200.0) {
            if (x < 0.0) {
                return 0.0 / sinPi(x);
            }
            throw Slots.overflowError("math range error");
        }
        double y = absx + LANCZOS_G_MINUS_HALF;
        // `z` is the relative error of `y`: |y - (absx + g - 1/2)| / y, measured without subtracting
        // two nearly equal values.
        double z;
        if (absx > LANCZOS_G_MINUS_HALF) {
            double q = y - absx;
            z = q - LANCZOS_G_MINUS_HALF;
        } else {
            double q = y - LANCZOS_G_MINUS_HALF;
            z = q - absx;
        }
        z = z * LANCZOS_G / y;
        double answer;
        if (x < 0.0) {
            answer = -Math.PI / sinPi(absx) / absx * Math.exp(y) / lanczosSum(absx);
            answer -= z * answer;
            if (absx < 140.0) {
                answer /= Math.pow(y, absx - 0.5);
            } else {
                double sqrtpow = Math.pow(y, absx / 2.0 - 0.25);
                answer /= sqrtpow;
                answer /= sqrtpow;
            }
        } else {
            answer = lanczosSum(absx) / Math.exp(y);
            answer += z * answer;
            if (absx < 140.0) {
                answer *= Math.pow(y, absx - 0.5);
            } else {
                double sqrtpow = Math.pow(y, absx / 2.0 - 0.25);
                answer *= sqrtpow;
                answer *= sqrtpow;
            }
        }
        if (Double.isInfinite(answer)) {
            throw Slots.overflowError("math range error");
        }
        return answer;
    }

    /**
     * {@code lgamma(x)}: the reference's {@code m_lgamma}, the same Lanczos sum under a logarithm.
     *
     * <p>The reflection branch replaces {@code log|Γ(x)|} by
     * {@code log π - log|sin πx| - log|x| - log Γ(|x|)}; note that it uses {@code |x|}, not
     * {@code 1-x}, so the value stays close to the reference for large negative arguments. A result
     * that overflows the double is the reference's {@code ERANGE} answer.
     */
    private static double logGamma(double x) {
        if (!Double.isFinite(x)) {
            return Double.isNaN(x) ? x : Double.POSITIVE_INFINITY;
        }
        if (x == Math.floor(x) && x <= 2.0) {
            if (x <= 0.0) {
                throw Slots.valueError("expected a noninteger or positive integer, got %s",
                        PyFloat.of(x).repr());
            }
            return 0.0;
        }
        double absx = Math.abs(x);
        if (absx < 1e-20) {
            return -StrictMath.log(absx);
        }
        double answer = StrictMath.log(lanczosSum(absx)) - LANCZOS_G;
        answer += (absx - 0.5) * (StrictMath.log(absx + LANCZOS_G_MINUS_HALF) - 1);
        if (x < 0.0) {
            answer = LOGPI - StrictMath.log(Math.abs(sinPi(absx)))
                    - StrictMath.log(absx) - answer;
        }
        if (Double.isInfinite(answer)) {
            throw Slots.overflowError("math range error");
        }
        return answer;
    }

    /**
     * {@code erfc(x)}: the tail of the error function, through the regularized incomplete gamma.
     *
     * <p>{@code erf(x)} is {@code sign(x) * P(1/2, x²)} and {@code erfc} is its complement, so the tail
     * {@code Q(1/2, x²)} is computed directly and the sign folded in — subtracting {@code P} from one
     * would lose every digit of a small {@code erfc}. The two expansions switch at {@code x² = 1.5}, where
     * the series below and the continued fraction above both converge in a few dozen terms.
     */
    /** {@code asinh}: the odd extension, with the stable form for arguments near zero. */
    private static double inverseHyperbolicSine(double x) {
        if (Double.isNaN(x) || Double.isInfinite(x) || x == 0.0) {
            return x;
        }
        double magnitude = Math.abs(x);
        double answer;
        if (magnitude > 1e154) {
            // magnitude² would overflow; `log(x) + log(2)` is right to the last bit this far out.
            answer = StrictMath.log(magnitude) + 0.6931471805599453;
        } else {
            answer = StrictMath.log1p(
                    magnitude + magnitude * magnitude / (1.0 + Math.sqrt(1.0 + magnitude * magnitude)));
        }
        return x < 0 ? -answer : answer;
    }

    /**
     * {@code erf(x)}: {@code sign(x) * P(1/2, x²)}, the series {@code erfc} is the complement of.
     *
     * <p>Taking {@code 1 - erfc(x)} would lose every digit near the top of the range, where
     * {@code erf} is within a few ulp of one; the lower incomplete gamma is computed directly.
     */
    private static double errorFunction(double x) {
        if (Double.isNaN(x)) {
            return x;
        }
        if (Double.isInfinite(x)) {
            return x > 0 ? 1.0 : -1.0;
        }
        if (x == 0.0) {
            // erf is odd, and IEEE keeps the zero's sign: erf(-0.0) is -0.0. The series below would
            // cancel -0.0 against its own cube and hand back +0.0.
            return x;
        }
        double magnitude = Math.abs(x);
        if (magnitude < 1e-4) {
            // The incomplete-gamma prefactor loses the small argument's digits; here the first two
            // Taylor terms are already exact to the last bit. `copySign` keeps erf(-0.0) == -0.0.
            return (x - x * x * x / 3.0) * (2.0 / Math.sqrt(Math.PI));
        }
        if (magnitude > 6.0) {
            // |erf| is 1 to within the last bit from here on; the continued fraction's z = x² would
            // overflow for the largest arguments.
            return Math.copySign(1.0, x);
        }
        double z = x * x;
        double lower = z < 1.5 ? gammaSeries(0.5, z) : 1.0 - gammaContinuedFraction(0.5, z);
        return x < 0 ? -lower : lower;
    }

    private static double complementaryError(double x) {
        if (Double.isNaN(x)) {
            return x;
        }
        if (Double.isInfinite(x)) {
            return x > 0 ? 0.0 : 2.0;
        }
        if (Math.abs(x) > 28.0) {
            return x > 0 ? 0.0 : 2.0;
        }
        double z = x * x;
        double tail = z < 1.5 ? 1.0 - gammaSeries(0.5, z) : gammaContinuedFraction(0.5, z);
        return x < 0 ? 2.0 - tail : tail;
    }

    /** {@code P(a, x)} by its power series, for {@code x} below {@code a + 1}. */
    private static double gammaSeries(double a, double x) {
        if (x <= 0) {
            return 0.0;
        }
        double ap = a;
        double del = 1.0 / a;
        double sum = del;
        for (int n = 0; n < 500; n++) {
            ap += 1;
            del *= x / ap;
            sum += del;
            if (Math.abs(del) < Math.abs(sum) * 1e-16) {
                break;
            }
        }
        return sum * prefactor(a, x);
    }

    /** {@code Q(a, x)} by Lentz's continued fraction, for {@code x} at or above {@code a + 1}. */
    private static double gammaContinuedFraction(double a, double x) {
        final double tiny = 1e-300;
        double b = x + 1 - a;
        double c = 1 / tiny;
        double d = 1 / b;
        double h = d;
        for (int i = 1; i < 500; i++) {
            double an = -i * (i - a);
            b += 2;
            d = an * d + b;
            if (Math.abs(d) < tiny) {
                d = tiny;
            }
            c = b + an / c;
            if (Math.abs(c) < tiny) {
                c = tiny;
            }
            d = 1 / d;
            double del = d * c;
            h *= del;
            if (Math.abs(del - 1) < 1e-15) {
                break;
            }
        }
        return prefactor(a, x) * h;
    }

    /**
     * {@code x**a * e**-x / Gamma(a)}, the factor both incomplete-gamma expansions share.
     *
     * <p>{@code erfc} only ever asks for {@code a = 1/2}, where {@code Gamma(1/2)} is exactly
     * {@code sqrt(pi)} — so the {@code log(sqrt(pi))} constant is written down rather than reached through
     * the Lanczos sum, whose one-ulp error in {@code lgamma(0.5)} would otherwise show up in the last
     * digit of every answer.
     */
    private static double prefactor(double a, double x) {
        return Math.exp(-x + a * Math.log(x) - LOG_SQRT_PI);
    }

    // --- conversion and the two errno answers ------------------------------------------------------

    /**
     * {@code PyFloat_AsDouble}: a real number, or the refusal CPython's converter makes.
     *
     * <p>{@link Numbers#floatOf} is that converter, {@code __float__} included, which is how
     * {@code math.sqrt(Decimal("2"))} and a {@code Fraction} are read. {@link Numeric#doubleOf} would
     * accept only the built-in numbers and refuse both.
     */
    private static double real(PyObject value) {
        Double number = Numbers.floatOf(value);
        if (number == null) {
            throw Slots.typeError("must be real number, not %s", value.getType().name());
        }
        return number;
    }

    private static PyRaise domain() {
        return Slots.valueError("math domain error");
    }

    /** The C library's results after the fact: a NaN is a domain error, an infinity an overflow. */
    private static double errno(String name, double argument, double answer) {
        if (Double.isNaN(answer) && !Double.isNaN(argument)) {
            throw domain();
        }
        if (Double.isInfinite(answer) && Double.isFinite(argument)) {
            throw Slots.overflowError("math range error");
        }
        return answer;
    }

    /**
     * {@code loghelper}: an integer is measured without becoming a float first.
     *
     * <p>{@code math.log2(10**1000)} is 3321.9 in the reference, while converting that integer to a
     * double overflows long before the logarithm is asked for. CPython's {@code loghelper} takes the
     * integer apart as {@code m * 2**e} with {@code 0.5 <= m < 1} — and {@code log(m) + e*log(2)}
     * carries the answer without the detour. A negative integer is refused without quoting its value,
     * because that value may be arbitrarily large.
     */
    private static double loghelper(PyObject arg, java.util.function.DoubleUnaryOperator function) {
        if (arg instanceof PyInt integer) {
            BigInteger n = integer.getValue();
            if (n.signum() <= 0) {
                throw Slots.valueError("expected a positive input");
            }
            double x = n.doubleValue();
            if (Double.isInfinite(x)) {
                int bits = n.bitLength();
                double mantissa =
                        new BigDecimal(n.shiftRight(bits - 53)).doubleValue() / Math.pow(2.0, 53);
                return function.applyAsDouble(mantissa) + function.applyAsDouble(2.0) * bits;
            }
            return function.applyAsDouble(x);
        }
        double x = real(arg);
        // The message quotes the double, as `PyOS_double_to_string(x, 'r', ...)` does: a Decimal
        // or a Fraction is named by the value it converted to.
        if (x <= 0) {
            throw Slots.valueError("expected a positive input, got %s", PyFloat.of(x).repr());
        }
        return function.applyAsDouble(x);
    }

    private static PyNativeFunction logOne(
            String name, java.util.function.DoubleUnaryOperator function) {
        return new PyNativeFunction(name, (args, kwNames) -> {
            Arguments.exactlyOne("math." + name + "()", args, kwNames);
            return PyFloat.of(loghelper(args[0], function));
        });
    }

    /** {@code math.log(x[, base])}. */
    private static PyNativeFunction logarithmlike() {
        return new PyNativeFunction("log", (args, kwNames) -> {
            Arguments.between("log", args, kwNames, 1, 2);
            double x = loghelper(args[0], Math::log);
            if (args.length == 1) {
                return PyFloat.of(x);
            }
            double base = loghelper(args[1], Math::log);
            if (base == 0) {
                throw Slots.zeroDivision("division by zero");
            }
            return PyFloat.of(x / base);
        });
    }

    private static double boundedUnit(double x, double answer) {
        if (x < -1 || x > 1) {
            throw Slots.valueError("expected a number in range from -1 up to 1, got %s",
                    PyFloat.of(x).repr());
        }
        return answer;
    }

    private static void refuseKeywords(String name, String[] kwNames) {
        if (kwNames != null) {
            throw Slots.typeError("%s() takes no keyword arguments", name);
        }
    }

    // --- shapes ------------------------------------------------------------------------------------

    private static PyNativeFunction unary(
            String name, java.util.function.DoubleUnaryOperator operation) {
        return new PyNativeFunction(name, (args, kwNames) -> {
            Arguments.exactlyOne("math." + name + "()", args, kwNames);
            double x = real(args[0]);
            return PyFloat.of(errno(name, x, operation.applyAsDouble(x)));
        });
    }

    /**
     * {@code sin}/{@code cos}/{@code tan}: the reference refuses an infinite argument rather than
     * answering NaN, with the message {@code math_1} files for them.
     */
    private static PyNativeFunction finiteArgument(
            String name, java.util.function.DoubleUnaryOperator operation) {
        return new PyNativeFunction(name, (args, kwNames) -> {
            Arguments.exactlyOne("math." + name + "()", args, kwNames);
            double x = real(args[0]);
            if (Double.isInfinite(x)) {
                throw Slots.valueError(
                        "expected a finite input, got %s", PyFloat.of(x).repr());
            }
            return PyFloat.of(operation.applyAsDouble(x));
        });
    }

    /**
     * {@code math.floor}/{@code ceil}/{@code trunc}: the same three names CPython's wrappers ask of a
     * value that is not a float.
     *
     * <p>CPython calls {@code __floor__} and its two siblings before it reaches for a double, which is
     * how {@code math.floor(Decimal('1.7'))} answers an {@code int} without rounding through a float.
     * The built-in numbers declare none of these names to {@link Specials#invoke}, so they still take
     * the conversion path below; an integer is its own floor and truncation, as in the reference.
     */
    private static PyNativeFunction integral(
            String name, java.util.function.DoubleUnaryOperator operation) {
        return new PyNativeFunction(name, (args, kwNames) -> {
            Arguments.exactlyOne("math." + name + "()", args, kwNames);
            PyObject value = args[0];
            if (value instanceof PyInt) {
                return value;
            }
            if (value.getType() != PyType.FLOAT) {
                // Only an exact float goes straight to the double: a float subclass with its own
                // `__ceil__` must answer through it, which is `FloatCeil()` in the reference tests.
                PyObject answer = Specials.invoke(value, "__" + name + "__");
                if (!Slots.declined(answer)) {
                    return answer;
                }
            }
            double x = real(value);
            if (Double.isNaN(x)) {
                throw Slots.valueError("cannot convert float NaN to integer");
            }
            if (Double.isInfinite(x)) {
                throw Slots.overflowError("cannot convert float infinity to integer");
            }
            // The double may be far outside the long range — `math.floor(1e300)` is a 300-digit
            // integer — so the exact value is taken rather than a cast.
            return Numeric.longFromDouble(operation.applyAsDouble(x));
        });
    }

    /**
     * {@code math.trunc}: only an exact float takes the double path, and every other value must write
     * {@code __trunc__} — 3.14 no longer accepts an object that merely converts through
     * {@code __float__}, which is why {@code math.trunc(FloatLike(23.5))} is a {@code TypeError}.
     */
    private static PyNativeFunction truncating() {
        return new PyNativeFunction("trunc", (args, kwNames) -> {
            Arguments.exactlyOne("math.trunc()", args, kwNames);
            PyObject value = args[0];
            if (value instanceof PyInt) {
                return value;
            }
            if (value.getType() == PyType.FLOAT) {
                return Numeric.longFromDouble(real(value));
            }
            PyObject answer = Specials.invoke(value, "__trunc__");
            if (!Slots.declined(answer)) {
                return answer;
            }
            throw Slots.typeError(
                    "type %s doesn't define __trunc__ method", value.getType().name());
        });
    }

    private static PyNativeFunction predicate(
            String name, java.util.function.DoublePredicate test) {
        return new PyNativeFunction(name, (args, kwNames) -> {
            Arguments.exactlyOne("math." + name + "()", args, kwNames);
            return PyBool.of(test.test(real(args[0])));
        });
    }

    private static PyNativeFunction binary(
            String name, java.util.function.DoubleBinaryOperator operation) {
        return new PyNativeFunction(name, (args, kwNames) -> {
            Arguments.between(name, args, kwNames, 2, 2);
            double x = real(args[0]);
            double y = real(args[1]);
            return PyFloat.of(errno2(name, x, y, operation.applyAsDouble(x, y)));
        });
    }

    /**
     * {@code math_2}'s error test: both operands count, so {@code atan2(0., nan)},
     * {@code fmod(1., nan)} and {@code remainder(nan, 1.)} are the NaN they compute rather than a
     * domain error.
     */
    private static double errno2(String name, double x, double y, double answer) {
        if (Double.isNaN(answer) && !Double.isNaN(x) && !Double.isNaN(y)) {
            throw domain();
        }
        if (Double.isInfinite(answer) && Double.isFinite(x) && Double.isFinite(y)) {
            throw Slots.overflowError("math range error");
        }
        return answer;
    }

    /** A one-argument function that answers with a pair instead of a float. */
    private static PyNativeFunction unaryPair(
            String name, java.util.function.DoubleFunction<PyObject> pair) {
        return new PyNativeFunction(name, (args, kwNames) -> {
            Arguments.exactlyOne("math." + name + "()", args, kwNames);
            return pair.apply(real(args[0]));
        });
    }

    private static PyNativeFunction taking(
            String name, int count, java.util.function.DoubleBinaryOperator operation) {
        return new PyNativeFunction(name, (args, kwNames) -> {
            Arguments.onlyPositional(name, args, kwNames, count);
            return PyFloat.of(errno(name, real(args[0]), operation.applyAsDouble(
                    real(args[0]), real(args[1]))));
        });
    }

    /** {@code math.pow}: the IEEE specials, then the domain and overflow reports. */
    private static double power(double x, double y) {
        if (!Double.isFinite(x) || !Double.isFinite(y)) {
            // CPython carries these cases itself because libm platforms disagree about them.
            if (Double.isNaN(x)) {
                return y == 0.0 ? 1.0 : x; // NaN**0 = 1
            }
            if (Double.isNaN(y)) {
                return x == 1.0 ? 1.0 : y; // 1**NaN = 1
            }
            if (Double.isInfinite(x)) {
                boolean oddY = Double.isFinite(y) && Math.abs(y % 2.0) == 1.0;
                if (y > 0) {
                    return oddY ? x : Math.abs(x);
                }
                if (y == 0) {
                    return 1.0;
                }
                return oddY ? Math.copySign(0.0, x) : 0.0;
            }
            double magnitude = Math.abs(x);
            if (magnitude == 1.0) {
                return 1.0;
            }
            if (y > 0 && magnitude > 1.0) {
                return y;
            }
            if (y < 0 && magnitude < 1.0) {
                return -y;
            }
            return 0.0;
        }
        double answer = Math.pow(x, y);
        if (Double.isNaN(answer)) {
            // Only a negative base with a non-integral exponent lands here.
            throw domain();
        }
        if (Double.isInfinite(answer)) {
            if (x == 0.0) {
                throw domain();
            }
            throw Slots.overflowError("math range error");
        }
        return answer;
    }

    /** {@code math.frexp(x) -> (m, e)}. */
    private static PyObject frexp(double x) {
        if (x == 0 || Double.isNaN(x) || Double.isInfinite(x)) {
            return PyTuple.of(PyFloat.of(x), PyInt.of(0));
        }
        int exponent = Math.getExponent(x);
        if (exponent == Double.MIN_EXPONENT - 1) {
            // A subnormal: normalize it by scaling up first.
            double scaled = Math.scalb(x, 54);
            exponent = Math.getExponent(scaled) - 54;
            x = scaled;
        }
        int e = exponent + 1;
        return PyTuple.of(PyFloat.of(Math.scalb(x, -e)), PyInt.of(e));
    }

    /** {@code math.modf(x) -> (fraction, integer)}. */
    private static PyObject modf(double x) {
        if (Double.isNaN(x)) {
            return PyTuple.of(PyFloat.of(Double.NaN), PyFloat.of(Double.NaN));
        }
        if (Double.isInfinite(x)) {
            return PyTuple.of(PyFloat.of(Math.copySign(0.0, x)), PyFloat.of(x));
        }
        double whole = Math.copySign(Math.floor(Math.abs(x)), x);
        return PyTuple.of(PyFloat.of(x - whole), PyFloat.of(whole));
    }

    private static PyNativeFunction isclose() {
        return new PyNativeFunction("isclose", (args, kwNames) -> {
            int positional = Arguments.positional(args, kwNames);
            if (positional > 2) {
                throw Slots.typeError(
                        "isclose() takes 2 positional arguments but %d were given", positional);
            }
            PyObject[] values = new PyObject[4];
            values[0] = positional > 0 ? args[0] : null;
            values[1] = positional > 1 ? args[1] : null;
            values[2] = PyFloat.of(1e-09);
            values[3] = PyFloat.of(0.0);
            if (kwNames != null) {
                for (int i = 0; i < kwNames.length; i++) {
                    int at = indexOf(new String[] {"a", "b", "rel_tol", "abs_tol"}, kwNames[i]);
                    if (at < 0) {
                        throw Slots.typeError(
                                "isclose() got an unexpected keyword argument '%s'", kwNames[i]);
                    }
                    if (at < 2) {
                        if (values[at] != null) {
                            throw Slots.typeError(
                                    "isclose() got multiple values for argument '%s'", kwNames[i]);
                        }
                    }
                    values[at] = args[positional + i];
                }
            }
            if (values[0] == null) {
                throw Slots.typeError("isclose() missing required argument 'a' (pos 1)");
            }
            if (values[1] == null) {
                throw Slots.typeError("isclose() missing required argument 'b' (pos 2)");
            }
            double a = real(values[0]);
            double b = real(values[1]);
            double relative = real(values[2]);
            double absolute = real(values[3]);
            if (relative < 0 || absolute < 0) {
                throw Slots.valueError("tolerances must be non-negative");
            }
            if (a == b) {
                return PyBool.TRUE;
            }
            if (Double.isInfinite(a) || Double.isInfinite(b)) {
                return PyBool.FALSE;
            }
            double difference = Math.abs(a - b);
            return PyBool.of(difference <= Math.max(relative * Math.max(Math.abs(a), Math.abs(b)),
                    absolute));
        });
    }

    private static int indexOf(String[] names, String name) {
        for (int i = 0; i < names.length; i++) {
            if (names[i].equals(name)) {
                return i;
            }
        }
        return -1;
    }

    /** {@code math.ulp(x)}: the distance to the next representable float. */
    private static double ulp(double x) {
        if (Double.isNaN(x)) {
            return Double.NaN;
        }
        if (Double.isInfinite(x)) {
            return Double.POSITIVE_INFINITY;
        }
        double magnitude = Math.abs(x);
        if (magnitude == Double.MAX_VALUE) {
            // The next float up is infinite, which cannot be the distance; the gap below the
            // largest finite double is the answer the reference reports.
            return magnitude - Math.nextDown(magnitude);
        }
        return magnitude == 0 ? Double.MIN_VALUE : Math.nextUp(magnitude) - magnitude;
    }

    private static PyNativeFunction prod() {
        return new PyNativeFunction("prod", (args, kwNames) -> {
            Arguments.onlyPositional("prod", args, kwNames, 1);
            PyObject start = PyInt.of(1);
            if (kwNames != null) {
                for (int i = 0; i < kwNames.length; i++) {
                    if (!kwNames[i].equals("start")) {
                        throw Slots.typeError(
                                "prod() got an unexpected keyword argument '%s'", kwNames[i]);
                    }
                    start = args[args.length - 1];
                }
            }
            PyObject answer = start;
            PyIterator iterator = Slots.iterator(args[0]);
            for (PyObject item = iterator.nextOrNull(); item != null; item = iterator.nextOrNull()) {
                answer = multiply(answer, item);
            }
            return answer;
        });
    }

    /**
     * {@code math.prod}'s multiplication: the number protocol, not a conversion to double.
     *
     * <p>{@code prod} and {@code sumprod} run {@code PyNumber_Multiply} and {@code PyNumber_Add} on whatever
     * the iterable yields, so a {@code Decimal} stays a {@code Decimal} and a {@code Fraction} stays
     * exact. Converting through {@link #real} first — which is what this did — made
     * {@code math.prod(map(Decimal, ...))} answer a float.
     */
    private static PyObject multiply(PyObject left, PyObject right) {
        if (left.getClass() == PyInt.class && right.getClass() == PyInt.class) {
            return PyInt.of(((PyInt) left).getValue().multiply(((PyInt) right).getValue()));
        }
        return Slots.binary(BinaryOp.MUL, left, right);
    }

    private static PyObject add(PyObject left, PyObject right) {
        if (left.getClass() == PyInt.class && right.getClass() == PyInt.class) {
            return PyInt.of(((PyInt) left).getValue().add(((PyInt) right).getValue()));
        }
        return Slots.binary(BinaryOp.ADD, left, right);
    }

    private static PyNativeFunction fsum() {
        return new PyNativeFunction("fsum", (args, kwNames) -> {
            Arguments.onlyPositional("fsum", args, kwNames, 1);
            BigDecimal sum = BigDecimal.ZERO;
            boolean sawNaN = false;
            boolean sawPositive = false;
            boolean sawNegative = false;
            PyIterator iterator = Slots.iterator(args[0]);
            for (PyObject item = iterator.nextOrNull(); item != null; item = iterator.nextOrNull()) {
                double value = real(item);
                if (Double.isNaN(value)) {
                    sawNaN = true;
                } else if (value == Double.POSITIVE_INFINITY) {
                    sawPositive = true;
                } else if (value == Double.NEGATIVE_INFINITY) {
                    sawNegative = true;
                } else {
                    sum = sum.add(new BigDecimal(value));
                }
            }
            if (sawPositive && sawNegative) {
                throw Slots.valueError("-inf + inf in fsum");
            }
            if (sawNaN) {
                return PyFloat.of(Double.NaN);
            }
            if (sawPositive) {
                return PyFloat.of(Double.POSITIVE_INFINITY);
            }
            if (sawNegative) {
                return PyFloat.of(Double.NEGATIVE_INFINITY);
            }
            // The exact decimal sum rounds once, in `BigDecimal.doubleValue`. Rounding it to 17
            // significant digits first rounds twice, which is how 2**53 - 1 came out as 2**53.
            double answer = sum.doubleValue();
            if (Double.isInfinite(answer)) {
                // All summands were finite, so the infinity is the intermediate overflow the
                // reference refuses rather than a value to hand back.
                throw Slots.overflowError("intermediate overflow in fsum");
            }
            return PyFloat.of(answer);
        });
    }

    /**
     * {@code math.sumprod(p, q)}: the sum of the pairwise products, exact for floats.
     *
     * <p>For a pair of floats the answer is the correctly rounded exact sum, which plain
     * {@code sum(a * b)} is not — {@code sumprod((x, h), (y, -h))} is what {@code statistics._sqrtprod}
     * adds its correction from, and it agrees with a 200-digit reference where the naive sum does not.
     * Each product is split into its high and lost-low halves with {@link Math#fma}, and the four
     * terms are accumulated with Neumaier's compensation. A term that is not a float (a {@code Decimal},
     * a {@code Fraction}) flushes the pending double total and continues in the number protocol, so the
     * type of the sum is conserved as it is for {@code math.prod}.
     */
    private static PyNativeFunction sumprod() {
        return new PyNativeFunction("sumprod", (args, kwNames) -> {
            Arguments.between("sumprod", args, kwNames, 2, 2);
            PyIterator p = Slots.iterator(args[0]);
            PyIterator q = Slots.iterator(args[1]);
            PyObject sum = PyInt.of(0);
            // `flt_total`: the triple-length accumulator the reference keeps for the float path.
            double[] flt = {0.0, 0.0, 0.0};
            boolean fltInUse = false;
            boolean fltPathEnabled = true;
            while (true) {
                PyObject left = p.nextOrNull();
                PyObject right = q.nextOrNull();
                if (left == null && right == null) {
                    return fltInUse ? add(sum, PyFloat.of(tripleLengthToDouble(flt))) : sum;
                }
                if (left == null || right == null) {
                    throw Slots.valueError("Inputs are not the same length");
                }
                // The float path is for exact floats and exact int/bool partners, never subclasses:
                // a subclass dispatches its own `__mul__` and the sum keeps its type. Like the
                // reference, one pair outside the float path disables it for the rest of the sum,
                // which keeps the left-to-right rounding the plain loop would have.
                if (fltPathEnabled && usesFloatPath(left, right)) {
                    double x = exactDouble(left);
                    double y = exactDouble(right);
                    if (!Double.isInfinite(x) && !Double.isInfinite(y)) {
                        double[] next = tripleLengthFma(x, y, flt);
                        if (Double.isFinite(next[0])) {
                            flt = next;
                            fltInUse = true;
                            continue;
                        }
                    }
                }
                // Finished, overflowed, or met a value the float path refuses: fold the accumulator
                // into the total first, then add the product the ordinary number protocol gives.
                if (fltInUse) {
                    sum = add(sum, PyFloat.of(tripleLengthToDouble(flt)));
                    flt[0] = 0.0;
                    flt[1] = 0.0;
                    flt[2] = 0.0;
                    fltInUse = false;
                }
                fltPathEnabled = false;
                sum = add(sum, multiply(left, right));
            }
        });
    }

    /** Whether both operands are exact float/int/bool with at least one exact float. */
    private static boolean usesFloatPath(PyObject left, PyObject right) {
        return (isExactFloat(left) && (isExactFloat(right) || isExactNumber(right)))
                || (isExactFloat(right) && isExactNumber(left));
    }

    private static boolean isExactFloat(PyObject value) {
        return value instanceof PyFloat && !(value instanceof PyFloatSubclass);
    }

    private static boolean isExactNumber(PyObject value) {
        return (value instanceof PyInt && !(value instanceof PyIntSubclass))
                || value instanceof PyBool;
    }

    /** The value of an exact float/int/bool as the double the float path uses. */
    private static double exactDouble(PyObject value) {
        if (value instanceof PyFloat number) {
            return number.getValue();
        }
        if (value instanceof PyBool flag) {
            return flag.getValue() ? 1.0 : 0.0;
        }
        return ((PyInt) value).getValue().doubleValue();
    }

    /** {@code tl_fma}: one product folded into a triple-length running sum (Algorithm 5.10, K=3). */
    private static double[] tripleLengthFma(double x, double y, double[] total) {
        double[] product = doubleLengthMultiply(x, y);
        double[] sm = doubleLengthSum(total[0], product[0]);
        double[] r1 = doubleLengthSum(total[1], product[1]);
        double[] r2 = doubleLengthSum(r1[0], sm[1]);
        return new double[] {sm[0], r2[0], total[2] + r1[1] + r2[1]};
    }

    private static double tripleLengthToDouble(double[] total) {
        double[] last = doubleLengthSum(total[1], total[0]);
        return total[2] + last[1] + last[0];
    }

    /**
     * {@code math.hypot}'s {@code vector_norm}: the Euclidean norm with a compensated square sum.
     *
     * <p>Scaling by the largest coordinate keeps every square in range and lossless; the sum of the
     * squares is kept as a {@code (hi, lo)} pair — the product split by {@link Math#fma} and added
     * with compensation — so the square root rounds once at the end instead of once per coordinate.
     * A final differential correction makes the answer correctly rounded for the usual cases, which
     * is what the reference's accuracy tests compare bit for bit.
     */
    private static double vectorNorm(double[] vec, double max, boolean foundNan) {
        if (Double.isInfinite(max)) {
            return max;
        }
        if (foundNan) {
            return Double.NaN;
        }
        int n = vec.length;
        if (max == 0.0 || n <= 1) {
            return max;
        }
        int maxE = Math.getExponent(max);
        if (maxE == Double.MIN_EXPONENT - 1) {
            // A subnormal maximum: `ldexp(1.0, -max_e)` would itself be subnormal here, so the
            // reference normalises the coordinates first and scales the answer back afterwards.
            // (`DBL_MIN` is the smallest *normal* double, not Java's smallest subnormal.)
            double[] scaled = new double[n];
            for (int i = 0; i < n; i++) {
                scaled[i] = vec[i] / Double.MIN_NORMAL;
            }
            return Double.MIN_NORMAL * vectorNorm(scaled, max / Double.MIN_NORMAL, false);
        }
        int exponent = maxE + 1;
        double scale = Math.scalb(1.0, -exponent);
        double csum = 1.0;
        double frac1 = 0.0;
        double frac2 = 0.0;
        for (double value : vec) {
            double x = value * scale;
            double[] product = doubleLengthMultiply(x, x);
            double[] sum = doubleLengthFastSum(csum, product[0]);
            csum = sum[0];
            frac1 += product[1];
            frac2 += sum[1];
        }
        double h = Math.sqrt(csum - 1.0 + (frac1 + frac2));
        double[] product = doubleLengthMultiply(-h, h);
        double[] sum = doubleLengthFastSum(csum, product[0]);
        csum = sum[0];
        frac1 += product[1];
        frac2 += sum[1];
        double x = csum - 1.0 + (frac1 + frac2);
        h += x / (2.0 * h);
        return h / scale;
    }

    /** {@code dl_mul}: a product as an unevaluated {@code (hi, lo)} pair. */
    private static double[] doubleLengthMultiply(double x, double y) {
        double hi = x * y;
        double lo = Math.fma(x, y, -hi);
        return new double[] {hi, lo};
    }

    /** {@code dl_fast_sum}: two magnitudes with {@code |a| >= |b|}, split without rounding loss. */
    private static double[] doubleLengthFastSum(double a, double b) {
        double hi = a + b;
        double lo = (a - hi) + b;
        return new double[] {hi, lo};
    }

    /** {@code dl_sum}: an error-free transformation of the sum, for any two values. */
    private static double[] doubleLengthSum(double a, double b) {
        double hi = a + b;
        double z = hi - a;
        double lo = (a - (hi - z)) + (b - z);
        return new double[] {hi, lo};
    }

    /**
     * {@code math.nextafter(x, y, steps=...)}: {@code steps} IEEE 754 values from {@code x} towards
     * {@code y}.
     *
     * <p>The reference walks the raw bit patterns rather than calling {@code nextafter} in a loop:
     * with both values positive, the magnitudes are ordered the same way as their encodings, so a
     * step count is plain unsigned arithmetic; opposite signs additionally have to cross zero, and a
     * count that reaches the target's magnitude answers {@code y} itself (which keeps {@code -0.0}
     * and {@code +0.0} distinct).
     */
    private static PyNativeFunction nextafter() {
        return new PyNativeFunction("nextafter", (args, kwNames) -> {
            int positional = Arguments.positional(args, kwNames);
            if (positional > 2) {
                throw Slots.typeError(
                        "nextafter() takes exactly 2 positional arguments (%d given)", positional);
            }
            if (positional < 2) {
                throw Slots.typeError(
                        "nextafter() missing required argument '%s' (pos %d)",
                        positional == 0 ? "x" : "y", positional + 1);
            }
            PyObject stepsArg = PyNone.INSTANCE;
            if (kwNames != null) {
                for (int i = 0; i < kwNames.length; i++) {
                    if (!kwNames[i].equals("steps")) {
                        throw Slots.typeError(
                                "nextafter() got an unexpected keyword argument '%s'", kwNames[i]);
                    }
                    if (stepsArg != PyNone.INSTANCE) {
                        throw Slots.typeError("nextafter() got multiple values for argument 'steps'");
                    }
                    stepsArg = args[positional + i];
                }
            }
            double x = real(args[0]);
            double y = real(args[1]);
            if (stepsArg instanceof PyNone) {
                return PyFloat.of(Math.nextAfter(x, y));
            }
            BigInteger given = Numbers.asIndex(stepsArg);
            if (given.signum() < 0) {
                throw Slots.valueError("steps must be a non-negative integer");
            }
            BigInteger limit = BigInteger.ONE.shiftLeft(64).subtract(BigInteger.ONE);
            long usteps = given.compareTo(limit) >= 0 ? -1L : given.longValueExact();
            if (usteps == 0) {
                return PyFloat.of(x);
            }
            if (Double.isNaN(x)) {
                return PyFloat.of(x);
            }
            if (Double.isNaN(y)) {
                return PyFloat.of(y);
            }
            long ux = Double.doubleToRawLongBits(x);
            long uy = Double.doubleToRawLongBits(y);
            if (ux == uy) {
                return PyFloat.of(x);
            }
            long sign = 1L << 63;
            long ax = ux & ~sign;
            long ay = uy & ~sign;
            if (((ux ^ uy) & sign) != 0) {
                if (Long.compareUnsigned(ax + ay, usteps) <= 0) {
                    return PyFloat.of(y);
                }
                if (Long.compareUnsigned(ax, usteps) < 0) {
                    return PyFloat.of(Double.longBitsToDouble((uy & sign) | (usteps - ax)));
                }
                return PyFloat.of(Double.longBitsToDouble(ux - usteps));
            }
            if (Long.compareUnsigned(ax, ay) > 0) {
                return PyFloat.of(Long.compareUnsigned(ax - ay, usteps) >= 0
                        ? Double.longBitsToDouble(ux - usteps)
                        : y);
            }
            return PyFloat.of(Long.compareUnsigned(ay - ax, usteps) >= 0
                    ? Double.longBitsToDouble(ux + usteps)
                    : y);
        });
    }

    /**
     * {@code math.log2}: exact for powers of two, as the C library's {@code log2} is.
     *
     * <p>Dividing {@code log(x)} by {@code log(2)} is a rounding away from every exact answer —
     * {@code log2(2**-1067)} came out as {@code -1066.0000000000002}. Reading the exponent straight
     * from the bit pattern is both faster and exact, including the subnormal range where the
     * implicit exponent is {@code -1074} plus the position of the single set mantissa bit.
     */
    private static double logarithm2(double x) {
        if (x > 0 && Double.isFinite(x)) {
            long bits = Double.doubleToRawLongBits(x);
            int exponentBits = (int) ((bits >>> 52) & 0x7ff);
            long mantissa = bits & 0x000f_ffff_ffff_ffffL;
            if (mantissa == 0) {
                if (exponentBits != 0) {
                    return exponentBits - 1023;
                }
            } else if (exponentBits == 0 && (mantissa & (mantissa - 1)) == 0) {
                return -1074.0 + Long.numberOfTrailingZeros(mantissa);
            }
        }
        return Math.log(x) / Math.log(2.0);
    }

    private static List<PyObject> drain(PyObject iterable) {
        java.util.ArrayList<PyObject> items = new java.util.ArrayList<>();
        PyIterator iterator = Slots.iterator(iterable);
        for (PyObject item = iterator.nextOrNull(); item != null; item = iterator.nextOrNull()) {
            items.add(item);
        }
        return items;
    }

    private static void nonNegative(String name, BigInteger value) {
        if (value.signum() < 0) {
            throw Slots.valueError("%s must be a non-negative integer", name);
        }
    }

    /** {@code math_factorial}'s refusal and loop, shared with {@code perm(n, None)}. */
    private static BigInteger factorial(BigInteger n) {
        if (n.signum() < 0) {
            throw Slots.valueError("factorial() not defined for negative values");
        }
        // The argument is read as a C long and refused past it before computing; the loop below
        // must not start for `factorial(10**100)`.
        if (n.compareTo(LONG_MAX) > 0) {
            throw Slots.overflowError(
                    "factorial() argument should not exceed %d", Long.MAX_VALUE);
        }
        BigInteger answer = ONE;
        for (BigInteger i = BigInteger.valueOf(2); i.compareTo(n) <= 0; i = i.add(ONE)) {
            answer = answer.multiply(i);
        }
        return answer;
    }

    private static BigInteger combinations(BigInteger n, BigInteger k) {
        if (k.compareTo(n) > 0) {
            return ZERO;
        }
        if (k.compareTo(n.subtract(k)) > 0) {
            k = n.subtract(k);
        }
        // `math_comb_impl` refuses before the loop when the reduction still exceeds a C long, which
        // is why `comb(2**1000, 2**999)` is an OverflowError rather than an endless walk.
        if (k.compareTo(LONG_MAX) > 0) {
            throw Slots.overflowError(
                    "min(n - k, k) must not exceed %d", Long.MAX_VALUE);
        }
        BigInteger answer = ONE;
        for (BigInteger i = ONE; i.compareTo(k) <= 0; i = i.add(ONE)) {
            answer = answer.multiply(n.subtract(k).add(i)).divide(i);
        }
        return answer;
    }

    private static BigInteger permutations(BigInteger n, BigInteger k) {
        if (k.compareTo(n) > 0) {
            return ZERO;
        }
        if (k.compareTo(LONG_MAX) > 0) {
            throw Slots.overflowError("k must not exceed %d", Long.MAX_VALUE);
        }
        BigInteger answer = ONE;
        for (BigInteger i = ZERO; i.compareTo(k) < 0; i = i.add(ONE)) {
            answer = answer.multiply(n.subtract(i));
        }
        return answer;
    }
}
