package org.python.core;

import java.util.List;

/**
 * {@code cmath}: the complex counterparts of {@code math}.
 *
 * <p>The module is a transcription of {@code Modules/cmathmodule.c} and the {@code _Py_c_*} helpers in
 * {@code Objects/complexobject.c} from CPython 3.14.10, including the seven-way {@code special_type}
 * classification and the eleven 7x7 tables of C99 Annex G results, so that special values (signed
 * zeros, infinities and NaNs) come out exactly as the reference produces them. {@code CmathModuleTest}
 * is the drift check: it drives every table through all 49 real/imaginary special phases on both
 * runtimes and compares the outcome (value or raised exception), so a table copied from a different
 * CPython revision cannot go stale unnoticed.
 *
 * <p>Where the C code consults {@code errno}, this class keeps the same single {@code errno} field.
 * That matters beyond style: {@code log(z, base)} calls {@code c_log} twice, and C's second call
 * overwrites the first call's {@code EDOM}, which is why {@code cmath.log(0, 2)} answers
 * {@code (-inf+nanj)} rather than raising. Reproducing the overwrite keeps that quirk.
 *
 * <p>As in the reference, the real part of a result is computed through the platform's real
 * functions; the runtime uses {@code java.lang.Math}, which is within an ulp of the libm CPython
 * links against, so finite results can differ in the last bit or two. The test suite's tolerances
 * allow that; special values do not differ at all.
 */
final class CmathModule {

    private CmathModule() {}

    private static final String MODULE_DOC =
            "This module provides access to mathematical functions for complex\nnumbers.";

    // ---------------------------------------------------------------------------------------
    // Constants mirroring cmathmodule.c. CM_LARGE_DOUBLE and friends are computed from the
    // largest finite double rather than written out, exactly as the C source does.
    // ---------------------------------------------------------------------------------------

    private static final double PI = Math.PI;
    private static final double E = Math.E;
    private static final double TAU = 2.0 * Math.PI;
    private static final double LN2 = 0.6931471805599453094;
    private static final double LN10 = 2.302585092994045684;

    private static final double P = PI;
    private static final double P14 = 0.25 * PI;
    private static final double P12 = 0.5 * PI;
    private static final double P34 = 0.75 * PI;
    private static final double INF = Double.POSITIVE_INFINITY;
    /** {@code Py_NAN}, the positive quiet NaN the C code writes into its tables. */
    private static final double N = Double.NaN;
    /** The "unlikely value" placeholder the C tables use for unreachable cells. */
    private static final double U = -9.5426319407711027e33;

    private static final double LARGE = Double.MAX_VALUE / 4.0;
    private static final double SQRT_LARGE = Math.sqrt(LARGE);
    private static final double LOG_LARGE = Math.log(LARGE);
    private static final double SQRT_MIN = Math.sqrt(Double.MIN_NORMAL);

    private static final int SCALE_UP = 2 * (53 / 2) + 1;
    private static final int SCALE_DOWN = -(SCALE_UP + 1) / 2;

    private static final int EDOM = 1;
    private static final int ERANGE = 2;

    /** C's process-wide {@code errno} for these functions; see the class comment. */
    private static int errno;

    // ---------------------------------------------------------------------------------------
    // Complex values and the helpers from complexobject.c.
    // ---------------------------------------------------------------------------------------

    /** The counterpart of {@code Py_complex}. */
    private record C(double real, double imag) {}

    /** {@code PyComplex_AsCComplex}: the argument every function here takes. */
    private static C complexArg(PyObject value) {
        PyComplex z = Numbers.complexOf(value);
        return new C(z.real(), z.imaginary());
    }

    private static C diff(C a, C b) {
        return new C(a.real - b.real, a.imag - b.imag);
    }

    private static C neg(C a) {
        return new C(-a.real, -a.imag);
    }

    private static C quot(C a, C b) {
        C r;
        double absBreal = Math.abs(b.real);
        double absBimag = Math.abs(b.imag);
        if (absBreal >= absBimag) {
            if (absBreal == 0.0) {
                errno = EDOM;
                r = new C(0.0, 0.0);
            } else {
                double ratio = b.imag / b.real;
                double denom = b.real + b.imag * ratio;
                r = new C(
                        (a.real + a.imag * ratio) / denom,
                        (a.imag - a.real * ratio) / denom);
            }
        } else {
            double ratio = b.real / b.imag;
            double denom = b.real * ratio + b.imag;
            r = new C(
                    (a.real * ratio + a.imag) / denom,
                    (a.imag * ratio - a.real) / denom);
        }
        if (Double.isNaN(r.real) && Double.isNaN(r.imag)) {
            if ((Double.isInfinite(a.real) || Double.isInfinite(a.imag))
                    && isFinite(b.real) && isFinite(b.imag)) {
                double x = Math.copySign(Double.isInfinite(a.real) ? 1.0 : 0.0, a.real);
                double y = Math.copySign(Double.isInfinite(a.imag) ? 1.0 : 0.0, a.imag);
                r = new C(INF * (x * b.real + y * b.imag), INF * (y * b.real - x * b.imag));
            } else if ((Double.isInfinite(absBreal) || Double.isInfinite(absBimag))
                    && isFinite(a.real) && isFinite(a.imag)) {
                double x = Math.copySign(Double.isInfinite(b.real) ? 1.0 : 0.0, b.real);
                double y = Math.copySign(Double.isInfinite(b.imag) ? 1.0 : 0.0, b.imag);
                r = new C(0.0 * (a.real * x + a.imag * y), 0.0 * (a.imag * x - a.real * y));
            }
        }
        return r;
    }

    private static double abs(C z) {
        if (!isFinite(z.real) || !isFinite(z.imag)) {
            if (Double.isInfinite(z.real)) {
                errno = 0;
                return Math.abs(z.real);
            }
            if (Double.isInfinite(z.imag)) {
                errno = 0;
                return Math.abs(z.imag);
            }
            return N;
        }
        double result = Math.hypot(z.real, z.imag);
        errno = Double.isInfinite(result) ? ERANGE : 0;
        return result;
    }

    /** {@code _Py_log1p}: {@code log1p}, except that a signed zero passes through unchanged. */
    private static double log1p(double x) {
        return x == 0.0 ? x : Math.log1p(x);
    }

    // Accurate real inverse hyperbolic functions. The reference calls libm's; these are the fdlibm
    // formulations, which stay within an ulp and, unlike the naive log(x + sqrt(x*x+1)), do not
    // overflow or lose the sign for large magnitudes.
    private static double asinh(double x) {
        if (Double.isNaN(x) || Double.isInfinite(x) || x == 0.0) {
            return x;
        }
        double ax = Math.abs(x);
        double result;
        if (ax > 0x1p28) {
            result = Math.log(ax) + LN2;
        } else if (ax > 2.0) {
            result = Math.log(2.0 * ax + 1.0 / (Math.sqrt(ax * ax + 1.0) + ax));
        } else {
            double ax2 = ax * ax;
            result = Math.log1p(ax + ax2 / (1.0 + Math.sqrt(1.0 + ax2)));
        }
        return Math.copySign(result, x);
    }

    private static double acosh(double x) {
        if (x < 1.0) {
            return N;
        }
        if (x > 0x1p28) {
            return Math.log(x) + LN2;
        }
        if (x > 2.0) {
            return Math.log(2.0 * x - 1.0 / (x + Math.sqrt(x * x - 1.0)));
        }
        double t = x - 1.0;
        return Math.log1p(t + Math.sqrt(2.0 * t + t * t));
    }

    private static double atanh(double x) {
        if (Double.isNaN(x)) {
            return x;
        }
        if (x < 0.0) {
            return -atanh(-x);
        }
        if (x == 0.0) {
            return x;
        }
        if (x == 1.0) {
            return INF;
        }
        if (x > 1.0) {
            return N;
        }
        return 0.5 * Math.log1p(2.0 * x / (1.0 - x));
    }

    private static boolean isFinite(double d) {
        return !Double.isInfinite(d) && !Double.isNaN(d);
    }

    // ---------------------------------------------------------------------------------------
    // special_type and the tables.
    // ---------------------------------------------------------------------------------------

    private static final int ST_NINF = 0;
    private static final int ST_NEG = 1;
    private static final int ST_NZERO = 2;
    private static final int ST_PZERO = 3;
    private static final int ST_POS = 4;
    private static final int ST_PINF = 5;
    private static final int ST_NAN = 6;

    private static int specialType(double d) {
        if (isFinite(d)) {
            if (d != 0.0) {
                return Math.copySign(1.0, d) == 1.0 ? ST_POS : ST_NEG;
            }
            return Math.copySign(1.0, d) == 1.0 ? ST_PZERO : ST_NZERO;
        }
        if (Double.isNaN(d)) {
            return ST_NAN;
        }
        return Math.copySign(1.0, d) == 1.0 ? ST_PINF : ST_NINF;
    }

    private static boolean hasSpecial(C z) {
        return !isFinite(z.real) || !isFinite(z.imag);
    }

    /** {@code SPECIAL_VALUE}: answer from the table when either part is not finite. */
    private static C special(C z, C[][] table) {
        errno = 0;
        return table[specialType(z.real)][specialType(z.imag)];
    }

    // ---------------------------------------------------------------------------------------
    // The C functions that do the real work, in the order cmathmodule.c defines them.
    // ---------------------------------------------------------------------------------------

    private static C acos(C z) {
        if (hasSpecial(z)) {
            return special(z, ACOS_VALUES);
        }
        C r;
        if (Math.abs(z.real) > LARGE || Math.abs(z.imag) > LARGE) {
            r = new C(
                    Math.atan2(Math.abs(z.imag), z.real),
                    -Math.copySign(Math.log(Math.hypot(z.real / 2.0, z.imag / 2.0)) + LN2 * 2.0,
                            z.imag));
        } else {
            C s1 = sqrt(new C(1.0 - z.real, -z.imag));
            C s2 = sqrt(new C(1.0 + z.real, z.imag));
            r = new C(
                    2.0 * Math.atan2(s1.real, s2.real),
                    asinh(s2.real * s1.imag - s2.imag * s1.real));
        }
        errno = 0;
        return r;
    }

    private static C acosh(C z) {
        if (hasSpecial(z)) {
            return special(z, ACOSH_VALUES);
        }
        C r;
        if (Math.abs(z.real) > LARGE || Math.abs(z.imag) > LARGE) {
            r = new C(
                    Math.log(Math.hypot(z.real / 2.0, z.imag / 2.0)) + LN2 * 2.0,
                    Math.atan2(z.imag, z.real));
        } else {
            C s1 = sqrt(new C(z.real - 1.0, z.imag));
            C s2 = sqrt(new C(z.real + 1.0, z.imag));
            r = new C(
                    asinh(s1.real * s2.real + s1.imag * s2.imag),
                    2.0 * Math.atan2(s1.imag, s2.real));
        }
        errno = 0;
        return r;
    }

    private static C asin(C z) {
        C s = asinh(new C(-z.imag, z.real));
        return new C(s.imag, -s.real);
    }

    private static C asinh(C z) {
        if (hasSpecial(z)) {
            return special(z, ASINH_VALUES);
        }
        C r;
        if (Math.abs(z.real) > LARGE || Math.abs(z.imag) > LARGE) {
            if (z.imag >= 0.0) {
                r = new C(
                        Math.copySign(
                                Math.log(Math.hypot(z.real / 2.0, z.imag / 2.0)) + LN2 * 2.0,
                                z.real),
                        Math.atan2(z.imag, Math.abs(z.real)));
            } else {
                r = new C(
                        -Math.copySign(
                                Math.log(Math.hypot(z.real / 2.0, z.imag / 2.0)) + LN2 * 2.0,
                                -z.real),
                        Math.atan2(z.imag, Math.abs(z.real)));
            }
        } else {
            C s1 = sqrt(new C(1.0 + z.imag, -z.real));
            C s2 = sqrt(new C(1.0 - z.imag, z.real));
            r = new C(
                    asinh(s1.real * s2.imag - s2.real * s1.imag),
                    Math.atan2(z.imag, s1.real * s2.real - s1.imag * s2.imag));
        }
        errno = 0;
        return r;
    }

    private static C atan(C z) {
        C s = atanh(new C(-z.imag, z.real));
        return new C(s.imag, -s.real);
    }

    private static C atanh(C z) {
        if (hasSpecial(z)) {
            return special(z, ATANH_VALUES);
        }
        if (z.real < 0.0) {
            return neg(atanh(neg(z)));
        }
        C r;
        double ay = Math.abs(z.imag);
        if (z.real > SQRT_LARGE || ay > SQRT_LARGE) {
            double h = Math.hypot(z.real / 2.0, z.imag / 2.0);
            r = new C(z.real / 4.0 / h / h, Math.copySign(PI / 2.0, z.imag));
            errno = 0;
        } else if (z.real == 1.0 && ay < SQRT_MIN) {
            if (ay == 0.0) {
                r = new C(INF, z.imag);
                errno = EDOM;
            } else {
                r = new C(
                        -Math.log(Math.sqrt(ay) / Math.sqrt(Math.hypot(ay, 2.0))),
                        Math.copySign(Math.atan2(2.0, -ay) / 2.0, z.imag));
                errno = 0;
            }
        } else {
            r = new C(
                    log1p(4.0 * z.real / ((1.0 - z.real) * (1.0 - z.real) + ay * ay)) / 4.0,
                    -Math.atan2(-2.0 * z.imag, (1.0 - z.real) * (1.0 + z.real) - ay * ay) / 2.0);
            errno = 0;
        }
        return r;
    }

    private static C cos(C z) {
        return cosh(new C(-z.imag, z.real));
    }

    private static C cosh(C z) {
        if (hasSpecial(z)) {
            C r;
            if (Double.isInfinite(z.real) && isFinite(z.imag) && z.imag != 0.0) {
                if (z.real > 0.0) {
                    r = new C(Math.copySign(INF, Math.cos(z.imag)),
                            Math.copySign(INF, Math.sin(z.imag)));
                } else {
                    r = new C(Math.copySign(INF, Math.cos(z.imag)),
                            -Math.copySign(INF, Math.sin(z.imag)));
                }
            } else {
                r = special(z, COSH_VALUES);
            }
            errno = Double.isInfinite(z.imag) && !Double.isNaN(z.real) ? EDOM : 0;
            return r;
        }
        C r;
        if (Math.abs(z.real) > LOG_LARGE) {
            double xMinusOne = z.real - Math.copySign(1.0, z.real);
            r = new C(
                    Math.cos(z.imag) * Math.cosh(xMinusOne) * E,
                    Math.sin(z.imag) * Math.sinh(xMinusOne) * E);
        } else {
            r = new C(
                    Math.cos(z.imag) * Math.cosh(z.real),
                    Math.sin(z.imag) * Math.sinh(z.real));
        }
        errno = Double.isInfinite(r.real) || Double.isInfinite(r.imag) ? ERANGE : 0;
        return r;
    }

    private static C exp(C z) {
        if (hasSpecial(z)) {
            C r;
            if (Double.isInfinite(z.real) && isFinite(z.imag) && z.imag != 0.0) {
                if (z.real > 0.0) {
                    r = new C(Math.copySign(INF, Math.cos(z.imag)),
                            Math.copySign(INF, Math.sin(z.imag)));
                } else {
                    r = new C(Math.copySign(0.0, Math.cos(z.imag)),
                            Math.copySign(0.0, Math.sin(z.imag)));
                }
            } else {
                r = special(z, EXP_VALUES);
            }
            errno = Double.isInfinite(z.imag)
                            && (isFinite(z.real) || (Double.isInfinite(z.real) && z.real > 0.0))
                    ? EDOM
                    : 0;
            return r;
        }
        C r;
        if (z.real > LOG_LARGE) {
            double l = Math.exp(z.real - 1.0);
            r = new C(l * Math.cos(z.imag) * E, l * Math.sin(z.imag) * E);
        } else {
            double l = Math.exp(z.real);
            r = new C(l * Math.cos(z.imag), l * Math.sin(z.imag));
        }
        errno = Double.isInfinite(r.real) || Double.isInfinite(r.imag) ? ERANGE : 0;
        return r;
    }

    /** {@code c_log}: the natural logarithm behind {@code log}, {@code log10} and the base case. */
    private static C cLog(C z) {
        if (hasSpecial(z)) {
            return special(z, LOG_VALUES);
        }
        double ax = Math.abs(z.real);
        double ay = Math.abs(z.imag);
        double real;
        if (ax > LARGE || ay > LARGE) {
            real = Math.log(Math.hypot(ax / 2.0, ay / 2.0)) + LN2;
        } else if (ax < Double.MIN_NORMAL && ay < Double.MIN_NORMAL) {
            if (ax > 0.0 || ay > 0.0) {
                real = Math.log(Math.hypot(Math.scalb(ax, 53), Math.scalb(ay, 53))) - 53 * LN2;
            } else {
                C r = new C(-INF, Math.atan2(z.imag, z.real));
                errno = EDOM;
                return r;
            }
        } else {
            double h = Math.hypot(ax, ay);
            if (0.71 <= h && h <= 1.73) {
                double am = Math.max(ax, ay);
                double an = Math.min(ax, ay);
                real = log1p((am - 1.0) * (am + 1.0) + an * an) / 2.0;
            } else {
                real = Math.log(h);
            }
        }
        C r = new C(real, Math.atan2(z.imag, z.real));
        errno = 0;
        return r;
    }

    private static C log10(C z) {
        C r = cLog(z);
        int saved = errno;
        r = new C(r.real / LN10, r.imag / LN10);
        errno = saved;
        return r;
    }

    private static C sin(C z) {
        C s = sinh(new C(-z.imag, z.real));
        return new C(s.imag, -s.real);
    }

    private static C sinh(C z) {
        if (hasSpecial(z)) {
            C r;
            if (Double.isInfinite(z.real) && isFinite(z.imag) && z.imag != 0.0) {
                if (z.real > 0.0) {
                    r = new C(Math.copySign(INF, Math.cos(z.imag)),
                            Math.copySign(INF, Math.sin(z.imag)));
                } else {
                    r = new C(-Math.copySign(INF, Math.cos(z.imag)),
                            Math.copySign(INF, Math.sin(z.imag)));
                }
            } else {
                r = special(z, SINH_VALUES);
            }
            errno = Double.isInfinite(z.imag) && !Double.isNaN(z.real) ? EDOM : 0;
            return r;
        }
        C r;
        if (Math.abs(z.real) > LOG_LARGE) {
            double xMinusOne = z.real - Math.copySign(1.0, z.real);
            r = new C(
                    Math.cos(z.imag) * Math.sinh(xMinusOne) * E,
                    Math.sin(z.imag) * Math.cosh(xMinusOne) * E);
        } else {
            r = new C(
                    Math.cos(z.imag) * Math.sinh(z.real),
                    Math.sin(z.imag) * Math.cosh(z.real));
        }
        errno = Double.isInfinite(r.real) || Double.isInfinite(r.imag) ? ERANGE : 0;
        return r;
    }

    private static C sqrt(C z) {
        if (hasSpecial(z)) {
            return special(z, SQRT_VALUES);
        }
        if (z.real == 0.0 && z.imag == 0.0) {
            return new C(0.0, z.imag);
        }
        double ax = Math.abs(z.real);
        double ay = Math.abs(z.imag);
        double s;
        if (ax < Double.MIN_NORMAL && ay < Double.MIN_NORMAL) {
            ax = Math.scalb(ax, SCALE_UP);
            s = Math.scalb(Math.sqrt(ax + Math.hypot(ax, Math.scalb(ay, SCALE_UP))), SCALE_DOWN);
        } else {
            ax /= 8.0;
            s = 2.0 * Math.sqrt(ax + Math.hypot(ax, ay / 8.0));
        }
        double d = ay / (2.0 * s);
        C r;
        if (z.real >= 0.0) {
            r = new C(s, Math.copySign(d, z.imag));
        } else {
            r = new C(d, Math.copySign(s, z.imag));
        }
        errno = 0;
        return r;
    }

    private static C tan(C z) {
        C s = tanh(new C(-z.imag, z.real));
        return new C(s.imag, -s.real);
    }

    private static C tanh(C z) {
        if (hasSpecial(z)) {
            C r;
            if (Double.isInfinite(z.real) && isFinite(z.imag) && z.imag != 0.0) {
                double zero = Math.copySign(0.0, 2.0 * Math.sin(z.imag) * Math.cos(z.imag));
                r = new C(z.real > 0.0 ? 1.0 : -1.0, zero);
            } else {
                r = special(z, TANH_VALUES);
            }
            errno = Double.isInfinite(z.imag) && isFinite(z.real) ? EDOM : 0;
            return r;
        }
        C r;
        if (Math.abs(z.real) > LOG_LARGE) {
            r = new C(
                    Math.copySign(1.0, z.real),
                    4.0 * Math.sin(z.imag) * Math.cos(z.imag) * Math.exp(-2.0 * Math.abs(z.real)));
        } else {
            double tx = Math.tanh(z.real);
            double ty = Math.tan(z.imag);
            double cx = 1.0 / Math.cosh(z.real);
            double txty = tx * ty;
            double denom = 1.0 + txty * txty;
            r = new C(tx * (1.0 + ty * ty) / denom, (ty / denom) * cx * cx);
        }
        errno = 0;
        return r;
    }

    // ---------------------------------------------------------------------------------------
    // The module-level implementations, in clinic-definition order.
    // ---------------------------------------------------------------------------------------

    private static PyObject mathError() {
        if (errno == EDOM) {
            throw Slots.valueError("math domain error");
        }
        if (errno == ERANGE) {
            throw Slots.overflowError("math range error");
        }
        throw Slots.valueError("math domain error");
    }

    private static PyObject phase(PyObject[] args, String[] kwNames) {
        Arguments.exactlyOne("cmath.phase()", args, kwNames);
        C z = complexArg(args[0]);
        errno = 0;
        double phi = Math.atan2(z.imag, z.real);
        if (errno != 0) {
            return mathError();
        }
        return PyFloat.of(phi);
    }

    private static PyObject polar(PyObject[] args, String[] kwNames) {
        Arguments.exactlyOne("cmath.polar()", args, kwNames);
        C z = complexArg(args[0]);
        double phi = Math.atan2(z.imag, z.real);
        errno = 0;
        double r = abs(z);
        if (errno != 0) {
            return mathError();
        }
        return PyTuple.of(PyFloat.of(r), PyFloat.of(phi));
    }

    private static PyObject rect(PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("cmath.rect()", kwNames);
        Arguments.exactly("rect", args, kwNames, 2);
        double r = real(args[0]);
        double phi = real(args[1]);
        errno = 0;
        C z;
        if (!isFinite(r) || !isFinite(phi)) {
            if (Double.isInfinite(r) && isFinite(phi) && phi != 0.0) {
                if (r > 0.0) {
                    z = new C(Math.copySign(INF, Math.cos(phi)), Math.copySign(INF, Math.sin(phi)));
                } else {
                    z = new C(-Math.copySign(INF, Math.cos(phi)),
                            -Math.copySign(INF, Math.sin(phi)));
                }
            } else {
                z = RECT_VALUES[specialType(r)][specialType(phi)];
            }
            errno = r != 0.0 && !Double.isNaN(r) && Double.isInfinite(phi) ? EDOM : 0;
        } else if (phi == 0.0) {
            z = new C(r, r * phi);
            errno = 0;
        } else {
            z = new C(r * Math.cos(phi), r * Math.sin(phi));
            errno = 0;
        }
        if (errno != 0) {
            return mathError();
        }
        return PyComplex.of(z.real, z.imag);
    }

    private static PyObject log(PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("cmath.log()", kwNames);
        Arguments.between("log", args, kwNames, 1, 2);
        errno = 0;
        C x = cLog(complexArg(args[0]));
        if (args.length == 2) {
            C y = cLog(complexArg(args[1]));
            x = quot(x, y);
        }
        if (errno != 0) {
            return mathError();
        }
        return PyComplex.of(x.real, x.imag);
    }

    private static PyObject isclose(PyObject[] args, String[] kwNames) {
        PyObject[] values = Arguments.unpackKeywords(
                "isclose", args, kwNames, new String[] {"a", "b", "rel_tol", "abs_tol"}, 2, 2);
        C a = complexArg(values[0]);
        C b = complexArg(values[1]);
        double relTol = values[2] == null ? 1e-9 : real(values[2]);
        double absTol = values[3] == null ? 0.0 : real(values[3]);
        if (relTol < 0.0 || absTol < 0.0) {
            throw Slots.valueError("tolerances must be non-negative");
        }
        if (a.real == b.real && a.imag == b.imag) {
            return PyBool.of(true);
        }
        if (Double.isInfinite(a.real) || Double.isInfinite(a.imag)
                || Double.isInfinite(b.real) || Double.isInfinite(b.imag)) {
            return PyBool.of(false);
        }
        double difference = abs(diff(a, b));
        return PyBool.of(
                difference <= relTol * abs(b)
                        || difference <= relTol * abs(a)
                        || difference <= absTol);
    }

    private static PyObject isfinite(PyObject[] args, String[] kwNames) {
        Arguments.exactlyOne("cmath.isfinite()", args, kwNames);
        C z = complexArg(args[0]);
        return PyBool.of(isFinite(z.real) && isFinite(z.imag));
    }

    private static PyObject isnan(PyObject[] args, String[] kwNames) {
        Arguments.exactlyOne("cmath.isnan()", args, kwNames);
        C z = complexArg(args[0]);
        return PyBool.of(Double.isNaN(z.real) || Double.isNaN(z.imag));
    }

    private static PyObject isinf(PyObject[] args, String[] kwNames) {
        Arguments.exactlyOne("cmath.isinf()", args, kwNames);
        C z = complexArg(args[0]);
        return PyBool.of(Double.isInfinite(z.real) || Double.isInfinite(z.imag));
    }

    /** {@code PyFloat_AsDouble}: the value through {@code __float__}/{@code __index__}, or the refusal. */
    private static double real(PyObject value) {
        Double number = Numbers.floatOf(value);
        if (number == null) {
            throw Slots.typeError("must be real number, not %s", value.getType().name());
        }
        return number;
    }

    // ---------------------------------------------------------------------------------------
    // Registration.
    // ---------------------------------------------------------------------------------------

    private interface Unary {
        C apply(C z);
    }

    private static PyNativeFunction unary(String name, String signature, String doc, Unary op) {
        return new PyNativeFunction("cmath." + name, (args, kwNames) -> {
                    Arguments.exactlyOne("cmath." + name + "()", args, kwNames);
                    C result = op.apply(complexArg(args[0]));
                    if (errno != 0) {
                        return mathError();
                    }
                    return PyComplex.of(result.real, result.imag);
                })
                .documented(signature + "\n--\n\n" + doc);
    }

    static PyModule newModule() {
        PyModule module = new PyModule("cmath");
        module.set("__doc__", PyStr.of(MODULE_DOC));
        PyRuntime.markBuiltIn(module, "cmath");
        module.set("pi", PyFloat.of(PI));
        module.set("e", PyFloat.of(E));
        module.set("tau", PyFloat.of(TAU));
        module.set("inf", PyFloat.of(INF));
        module.set("infj", PyComplex.of(0.0, INF));
        module.set("nan", PyFloat.of(N));
        module.set("nanj", PyComplex.of(0.0, N));

        module.set("acos", unary("acos", "acos($module, z, /)", "Return the arc cosine of z.",
                CmathModule::acos));
        module.set("acosh", unary("acosh", "acosh($module, z, /)",
                "Return the inverse hyperbolic cosine of z.", CmathModule::acosh));
        module.set("asin", unary("asin", "asin($module, z, /)", "Return the arc sine of z.",
                CmathModule::asin));
        module.set("asinh", unary("asinh", "asinh($module, z, /)",
                "Return the inverse hyperbolic sine of z.", CmathModule::asinh));
        module.set("atan", unary("atan", "atan($module, z, /)", "Return the arc tangent of z.",
                CmathModule::atan));
        module.set("atanh", unary("atanh", "atanh($module, z, /)",
                "Return the inverse hyperbolic tangent of z.", CmathModule::atanh));
        module.set("cos", unary("cos", "cos($module, z, /)", "Return the cosine of z.",
                CmathModule::cos));
        module.set("cosh", unary("cosh", "cosh($module, z, /)", "Return the hyperbolic cosine of z.",
                CmathModule::cosh));
        module.set("exp", unary("exp", "exp($module, z, /)", "Return the exponential value e**z.",
                CmathModule::exp));
        module.set("log10", unary("log10", "log10($module, z, /)",
                "Return the base-10 logarithm of z.", CmathModule::log10));
        module.set("sin", unary("sin", "sin($module, z, /)", "Return the sine of z.",
                CmathModule::sin));
        module.set("sinh", unary("sinh", "sinh($module, z, /)", "Return the hyperbolic sine of z.",
                CmathModule::sinh));
        module.set("sqrt", unary("sqrt", "sqrt($module, z, /)", "Return the square root of z.",
                CmathModule::sqrt));
        module.set("tan", unary("tan", "tan($module, z, /)", "Return the tangent of z.",
                CmathModule::tan));
        module.set("tanh", unary("tanh", "tanh($module, z, /)",
                "Return the hyperbolic tangent of z.", CmathModule::tanh));

        module.set("phase", new PyNativeFunction("cmath.phase", CmathModule::phase)
                .documented("phase($module, z, /)\n--\n\n"
                        + "Return argument, also known as the phase angle, of a complex."));
        module.set("polar", new PyNativeFunction("cmath.polar", CmathModule::polar)
                .documented("polar($module, z, /)\n--\n\n"
                        + "Convert a complex from rectangular coordinates to polar\n"
                        + "coordinates.\n\n"
                        + "r is the distance from 0 and phi the phase angle."));
        module.set("rect", new PyNativeFunction("cmath.rect", CmathModule::rect)
                .documented("rect($module, r, phi, /)\n--\n\n"
                        + "Convert from polar coordinates to rectangular coordinates."));
        module.set("log", new PyNativeFunction("cmath.log", CmathModule::log)
                .documented("log($module, z, base=<unrepresentable>, /)\n--\n\n"
                        + "log(z[, base]) -> the logarithm of z to the given base.\n\n"
                        + "If the base is not specified, returns the natural logarithm (base e)\n"
                        + "of z."));
        module.set("isclose", new PyNativeFunction("cmath.isclose", CmathModule::isclose)
                .documented("isclose($module, /, a, b, *, rel_tol=1e-09, abs_tol=0.0)\n--\n\n"
                        + "Determine whether two complex numbers are close in value.\n\n"
                        + "  rel_tol\n"
                        + "    maximum difference for being considered \"close\", relative to the\n"
                        + "    magnitude of the input values\n"
                        + "  abs_tol\n"
                        + "    maximum difference for being considered \"close\", regardless of the\n"
                        + "    magnitude of the input values\n\n"
                        + "Return True if a is close in value to b, and False otherwise.\n\n"
                        + "For the values to be considered close, the difference between them must\n"
                        + "be smaller than at least one of the tolerances.\n\n"
                        + "-inf, inf and NaN behave similarly to the IEEE 754 Standard.  That is,\n"
                        + "NaN is not close to anything, even itself. inf and -inf are only close\n"
                        + "to themselves."));
        module.set("isfinite", new PyNativeFunction("cmath.isfinite", CmathModule::isfinite)
                .documented("isfinite($module, z, /)\n--\n\n"
                        + "Return True if both the real and imaginary parts of z are finite, "
                        + "else False."));
        module.set("isnan", new PyNativeFunction("cmath.isnan", CmathModule::isnan)
                .documented("isnan($module, z, /)\n--\n\n"
                        + "Checks if the real or imaginary part of z not a number (NaN)."));
        module.set("isinf", new PyNativeFunction("cmath.isinf", CmathModule::isinf)
                .documented("isinf($module, z, /)\n--\n\n"
                        + "Checks if the real or imaginary part of z is infinite."));
        return module;
    }

    /** {@code acos_special_values} from cmathmodule.c. */
    private static final C[][] ACOS_VALUES = {
        {new C(P34, INF), new C(P, INF), new C(P, INF), new C(P, -INF), new C(P, -INF), new C(P34, -INF), new C(N, INF)},
        {new C(P12, INF), new C(U, U), new C(U, U), new C(U, U), new C(U, U), new C(P12, -INF), new C(N, N)},
        {new C(P12, INF), new C(U, U), new C(P12, 0.0), new C(P12, -0.0), new C(U, U), new C(P12, -INF), new C(P12, N)},
        {new C(P12, INF), new C(U, U), new C(P12, 0.0), new C(P12, -0.0), new C(U, U), new C(P12, -INF), new C(P12, N)},
        {new C(P12, INF), new C(U, U), new C(U, U), new C(U, U), new C(U, U), new C(P12, -INF), new C(N, N)},
        {new C(P14, INF), new C(0.0, INF), new C(0.0, INF), new C(0.0, -INF), new C(0.0, -INF), new C(P14, -INF), new C(N, INF)},
        {new C(N, INF), new C(N, N), new C(N, N), new C(N, N), new C(N, N), new C(N, -INF), new C(N, N)},
    };

    /** {@code acosh_special_values} from cmathmodule.c. */
    private static final C[][] ACOSH_VALUES = {
        {new C(INF, -P34), new C(INF, -P), new C(INF, -P), new C(INF, P), new C(INF, P), new C(INF, P34), new C(INF, N)},
        {new C(INF, -P12), new C(U, U), new C(U, U), new C(U, U), new C(U, U), new C(INF, P12), new C(N, N)},
        {new C(INF, -P12), new C(U, U), new C(0.0, -P12), new C(0.0, P12), new C(U, U), new C(INF, P12), new C(N, P12)},
        {new C(INF, -P12), new C(U, U), new C(0.0, -P12), new C(0.0, P12), new C(U, U), new C(INF, P12), new C(N, P12)},
        {new C(INF, -P12), new C(U, U), new C(U, U), new C(U, U), new C(U, U), new C(INF, P12), new C(N, N)},
        {new C(INF, -P14), new C(INF, -0.0), new C(INF, -0.0), new C(INF, 0.0), new C(INF, 0.0), new C(INF, P14), new C(INF, N)},
        {new C(INF, N), new C(N, N), new C(N, N), new C(N, N), new C(N, N), new C(INF, N), new C(N, N)},
    };

    /** {@code asinh_special_values} from cmathmodule.c. */
    private static final C[][] ASINH_VALUES = {
        {new C(-INF, -P14), new C(-INF, -0.0), new C(-INF, -0.0), new C(-INF, 0.0), new C(-INF, 0.0), new C(-INF, P14), new C(-INF, N)},
        {new C(-INF, -P12), new C(U, U), new C(U, U), new C(U, U), new C(U, U), new C(-INF, P12), new C(N, N)},
        {new C(-INF, -P12), new C(U, U), new C(-0.0, -0.0), new C(-0.0, 0.0), new C(U, U), new C(-INF, P12), new C(N, N)},
        {new C(INF, -P12), new C(U, U), new C(0.0, -0.0), new C(0.0, 0.0), new C(U, U), new C(INF, P12), new C(N, N)},
        {new C(INF, -P12), new C(U, U), new C(U, U), new C(U, U), new C(U, U), new C(INF, P12), new C(N, N)},
        {new C(INF, -P14), new C(INF, -0.0), new C(INF, -0.0), new C(INF, 0.0), new C(INF, 0.0), new C(INF, P14), new C(INF, N)},
        {new C(INF, N), new C(N, N), new C(N, -0.0), new C(N, 0.0), new C(N, N), new C(INF, N), new C(N, N)},
    };

    /** {@code atanh_special_values} from cmathmodule.c. */
    private static final C[][] ATANH_VALUES = {
        {new C(-0.0, -P12), new C(-0.0, -P12), new C(-0.0, -P12), new C(-0.0, P12), new C(-0.0, P12), new C(-0.0, P12), new C(-0.0, N)},
        {new C(-0.0, -P12), new C(U, U), new C(U, U), new C(U, U), new C(U, U), new C(-0.0, P12), new C(N, N)},
        {new C(-0.0, -P12), new C(U, U), new C(-0.0, -0.0), new C(-0.0, 0.0), new C(U, U), new C(-0.0, P12), new C(-0.0, N)},
        {new C(0.0, -P12), new C(U, U), new C(0.0, -0.0), new C(0.0, 0.0), new C(U, U), new C(0.0, P12), new C(0.0, N)},
        {new C(0.0, -P12), new C(U, U), new C(U, U), new C(U, U), new C(U, U), new C(0.0, P12), new C(N, N)},
        {new C(0.0, -P12), new C(0.0, -P12), new C(0.0, -P12), new C(0.0, P12), new C(0.0, P12), new C(0.0, P12), new C(0.0, N)},
        {new C(0.0, -P12), new C(N, N), new C(N, N), new C(N, N), new C(N, N), new C(0.0, P12), new C(N, N)},
    };

    /** {@code cosh_special_values} from cmathmodule.c. */
    private static final C[][] COSH_VALUES = {
        {new C(INF, N), new C(U, U), new C(INF, 0.0), new C(INF, -0.0), new C(U, U), new C(INF, N), new C(INF, N)},
        {new C(N, N), new C(U, U), new C(U, U), new C(U, U), new C(U, U), new C(N, N), new C(N, N)},
        {new C(N, 0.0), new C(U, U), new C(1.0, 0.0), new C(1.0, -0.0), new C(U, U), new C(N, 0.0), new C(N, 0.0)},
        {new C(N, 0.0), new C(U, U), new C(1.0, -0.0), new C(1.0, 0.0), new C(U, U), new C(N, 0.0), new C(N, 0.0)},
        {new C(N, N), new C(U, U), new C(U, U), new C(U, U), new C(U, U), new C(N, N), new C(N, N)},
        {new C(INF, N), new C(U, U), new C(INF, -0.0), new C(INF, 0.0), new C(U, U), new C(INF, N), new C(INF, N)},
        {new C(N, N), new C(N, N), new C(N, 0.0), new C(N, 0.0), new C(N, N), new C(N, N), new C(N, N)},
    };

    /** {@code exp_special_values} from cmathmodule.c. */
    private static final C[][] EXP_VALUES = {
        {new C(0.0, 0.0), new C(U, U), new C(0.0, -0.0), new C(0.0, 0.0), new C(U, U), new C(0.0, 0.0), new C(0.0, 0.0)},
        {new C(N, N), new C(U, U), new C(U, U), new C(U, U), new C(U, U), new C(N, N), new C(N, N)},
        {new C(N, N), new C(U, U), new C(1.0, -0.0), new C(1.0, 0.0), new C(U, U), new C(N, N), new C(N, N)},
        {new C(N, N), new C(U, U), new C(1.0, -0.0), new C(1.0, 0.0), new C(U, U), new C(N, N), new C(N, N)},
        {new C(N, N), new C(U, U), new C(U, U), new C(U, U), new C(U, U), new C(N, N), new C(N, N)},
        {new C(INF, N), new C(U, U), new C(INF, -0.0), new C(INF, 0.0), new C(U, U), new C(INF, N), new C(INF, N)},
        {new C(N, N), new C(N, N), new C(N, -0.0), new C(N, 0.0), new C(N, N), new C(N, N), new C(N, N)},
    };

    /** {@code log_special_values} from cmathmodule.c. */
    private static final C[][] LOG_VALUES = {
        {new C(INF, -P34), new C(INF, -P), new C(INF, -P), new C(INF, P), new C(INF, P), new C(INF, P34), new C(INF, N)},
        {new C(INF, -P12), new C(U, U), new C(U, U), new C(U, U), new C(U, U), new C(INF, P12), new C(N, N)},
        {new C(INF, -P12), new C(U, U), new C(-INF, -P), new C(-INF, P), new C(U, U), new C(INF, P12), new C(N, N)},
        {new C(INF, -P12), new C(U, U), new C(-INF, -0.0), new C(-INF, 0.0), new C(U, U), new C(INF, P12), new C(N, N)},
        {new C(INF, -P12), new C(U, U), new C(U, U), new C(U, U), new C(U, U), new C(INF, P12), new C(N, N)},
        {new C(INF, -P14), new C(INF, -0.0), new C(INF, -0.0), new C(INF, 0.0), new C(INF, 0.0), new C(INF, P14), new C(INF, N)},
        {new C(INF, N), new C(N, N), new C(N, N), new C(N, N), new C(N, N), new C(INF, N), new C(N, N)},
    };

    /** {@code rect_special_values} from cmathmodule.c. */
    private static final C[][] RECT_VALUES = {
        {new C(INF, N), new C(U, U), new C(-INF, 0.0), new C(-INF, -0.0), new C(U, U), new C(INF, N), new C(INF, N)},
        {new C(N, N), new C(U, U), new C(U, U), new C(U, U), new C(U, U), new C(N, N), new C(N, N)},
        {new C(0.0, 0.0), new C(U, U), new C(-0.0, 0.0), new C(-0.0, -0.0), new C(U, U), new C(0.0, 0.0), new C(0.0, 0.0)},
        {new C(0.0, 0.0), new C(U, U), new C(0.0, -0.0), new C(0.0, 0.0), new C(U, U), new C(0.0, 0.0), new C(0.0, 0.0)},
        {new C(N, N), new C(U, U), new C(U, U), new C(U, U), new C(U, U), new C(N, N), new C(N, N)},
        {new C(INF, N), new C(U, U), new C(INF, -0.0), new C(INF, 0.0), new C(U, U), new C(INF, N), new C(INF, N)},
        {new C(N, N), new C(N, N), new C(N, 0.0), new C(N, 0.0), new C(N, N), new C(N, N), new C(N, N)},
    };

    /** {@code sinh_special_values} from cmathmodule.c. */
    private static final C[][] SINH_VALUES = {
        {new C(INF, N), new C(U, U), new C(-INF, -0.0), new C(-INF, 0.0), new C(U, U), new C(INF, N), new C(INF, N)},
        {new C(N, N), new C(U, U), new C(U, U), new C(U, U), new C(U, U), new C(N, N), new C(N, N)},
        {new C(0.0, N), new C(U, U), new C(-0.0, -0.0), new C(-0.0, 0.0), new C(U, U), new C(0.0, N), new C(0.0, N)},
        {new C(0.0, N), new C(U, U), new C(0.0, -0.0), new C(0.0, 0.0), new C(U, U), new C(0.0, N), new C(0.0, N)},
        {new C(N, N), new C(U, U), new C(U, U), new C(U, U), new C(U, U), new C(N, N), new C(N, N)},
        {new C(INF, N), new C(U, U), new C(INF, -0.0), new C(INF, 0.0), new C(U, U), new C(INF, N), new C(INF, N)},
        {new C(N, N), new C(N, N), new C(N, -0.0), new C(N, 0.0), new C(N, N), new C(N, N), new C(N, N)},
    };

    /** {@code sqrt_special_values} from cmathmodule.c. */
    private static final C[][] SQRT_VALUES = {
        {new C(INF, -INF), new C(0.0, -INF), new C(0.0, -INF), new C(0.0, INF), new C(0.0, INF), new C(INF, INF), new C(N, INF)},
        {new C(INF, -INF), new C(U, U), new C(U, U), new C(U, U), new C(U, U), new C(INF, INF), new C(N, N)},
        {new C(INF, -INF), new C(U, U), new C(0.0, -0.0), new C(0.0, 0.0), new C(U, U), new C(INF, INF), new C(N, N)},
        {new C(INF, -INF), new C(U, U), new C(0.0, -0.0), new C(0.0, 0.0), new C(U, U), new C(INF, INF), new C(N, N)},
        {new C(INF, -INF), new C(U, U), new C(U, U), new C(U, U), new C(U, U), new C(INF, INF), new C(N, N)},
        {new C(INF, -INF), new C(INF, -0.0), new C(INF, -0.0), new C(INF, 0.0), new C(INF, 0.0), new C(INF, INF), new C(INF, N)},
        {new C(INF, -INF), new C(N, N), new C(N, N), new C(N, N), new C(N, N), new C(INF, INF), new C(N, N)},
    };

    /** {@code tanh_special_values} from cmathmodule.c. */
    private static final C[][] TANH_VALUES = {
        {new C(-1.0, 0.0), new C(U, U), new C(-1.0, -0.0), new C(-1.0, 0.0), new C(U, U), new C(-1.0, 0.0), new C(-1.0, 0.0)},
        {new C(N, N), new C(U, U), new C(U, U), new C(U, U), new C(U, U), new C(N, N), new C(N, N)},
        {new C(-0.0, N), new C(U, U), new C(-0.0, -0.0), new C(-0.0, 0.0), new C(U, U), new C(-0.0, N), new C(-0.0, N)},
        {new C(0.0, N), new C(U, U), new C(0.0, -0.0), new C(0.0, 0.0), new C(U, U), new C(0.0, N), new C(0.0, N)},
        {new C(N, N), new C(U, U), new C(U, U), new C(U, U), new C(U, U), new C(N, N), new C(N, N)},
        {new C(1.0, 0.0), new C(U, U), new C(1.0, -0.0), new C(1.0, 0.0), new C(U, U), new C(1.0, 0.0), new C(1.0, 0.0)},
        {new C(N, N), new C(N, N), new C(N, -0.0), new C(N, 0.0), new C(N, N), new C(N, N), new C(N, N)},
    };
}
