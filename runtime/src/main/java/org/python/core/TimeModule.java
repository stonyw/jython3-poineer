package org.python.core;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.math.BigInteger;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.IsoFields;
import java.time.zone.ZoneRules;
import java.time.zone.ZoneOffsetTransition;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * The {@code time} module: clocks, the epoch, and the nine-item time tuple.
 *
 * <p>What a Python program reaches for here is a small core — {@code time}, {@code monotonic},
 * {@code perf_counter}, {@code sleep}, and the {@code gmtime}/{@code localtime}/{@code strftime} family
 * over {@code struct_time}. Everything below that core is implemented; {@code clock_settime} reports
 * the errno the host's {@code clock_settime(2)} would and cannot change the clock (the JVM has no such
 * call), {@code pthread_getcpuclockid} is a named gap, and {@code process_time} is the current thread's
 * CPU time rather than the process's, which is denoted in {@code PLAN.md}. {@code strptime} delegates
 * to {@code _strptime}, the same parser the reference's C body calls.
 *
 * <p>The constants are the reference's macOS values, because that is the platform this runtime is
 * measured on. The zone offsets and abbreviations are read from the JVM's default zone at import time,
 * which is what {@code tzset} would recompute; the no-op is the gap.
 */
final class TimeModule {

    private static final String DOC =
            "This module provides various functions to manipulate time values.\n"
            + "\n"
            + "There are two standard representations of time.  One is the number\n"
            + "of seconds since the Epoch, in UTC (a.k.a. GMT).  It may be an integer\n"
            + "or a floating-point number (to represent fractions of seconds).\n"
            + "The epoch is the point where the time starts, the return value of\n"
            + "time.gmtime(0).  It is January 1, 1970, 00:00:00 (UTC) on all platforms.";

    // The reference's CLOCK_* values for macOS.
    private static final int CLOCK_REALTIME = 0;
    private static final int CLOCK_MONOTONIC = 6;
    private static final int CLOCK_MONOTONIC_RAW = 4;
    private static final int CLOCK_MONOTONIC_RAW_APPROX = 5;
    private static final int CLOCK_PROCESS_CPUTIME_ID = 12;
    private static final int CLOCK_THREAD_CPUTIME_ID = 16;
    private static final int CLOCK_UPTIME_RAW = 8;
    private static final int CLOCK_UPTIME_RAW_APPROX = 9;

    private static final String[] DAY_NAMES = {
        "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"
    };

    private static final String[] MONTH_NAMES = {
        "January", "February", "March", "April", "May", "June", "July", "August", "September",
        "October", "November", "December"
    };

    private static final ThreadMXBean THREADS = ManagementFactory.getThreadMXBean();

    /** The zone the JVM started in; {@code tzset()} with no {@code TZ} returns to it. */
    private static final ZoneId STARTUP_ZONE = ZoneId.systemDefault();

    /** What {@code tzset()} last found, or the startup zone before the first call. */
    private static Zone zone = Zone.named(STARTUP_ZONE);

    private TimeModule() {
    }

    static PyModule newModule() {
        PyModule module = new PyModule("time");
        module.set("__doc__", PyStr.of(DOC));
        PyRuntime.markBuiltIn(module, "time");

        module.set("CLOCK_REALTIME", PyInt.of(CLOCK_REALTIME));
        module.set("CLOCK_MONOTONIC", PyInt.of(CLOCK_MONOTONIC));
        module.set("CLOCK_MONOTONIC_RAW", PyInt.of(CLOCK_MONOTONIC_RAW));
        module.set("CLOCK_MONOTONIC_RAW_APPROX", PyInt.of(CLOCK_MONOTONIC_RAW_APPROX));
        module.set("CLOCK_PROCESS_CPUTIME_ID", PyInt.of(CLOCK_PROCESS_CPUTIME_ID));
        module.set("CLOCK_THREAD_CPUTIME_ID", PyInt.of(CLOCK_THREAD_CPUTIME_ID));
        module.set("CLOCK_UPTIME_RAW", PyInt.of(CLOCK_UPTIME_RAW));
        module.set("CLOCK_UPTIME_RAW_APPROX", PyInt.of(CLOCK_UPTIME_RAW_APPROX));

        module.set("timezone", PyInt.of(zone.standardWest));
        module.set("altzone", PyInt.of(zone.daylightWest));
        module.set("daylight", PyInt.of(zone.daylightName.equals(zone.standardName) ? 0 : 1));
        module.set("tzname", PyTuple.of(PyStr.of(zone.standardName), PyStr.of(zone.daylightName)));
        module.set("_STRUCT_TM_ITEMS", PyInt.of(11));
        module.set("struct_time", PyType.STRUCT_TIME);

        module.set("time", PyNativeFunction.positional("time", args -> PyFloat.of(now())));
        module.set("time_ns",
                PyNativeFunction.positional("time_ns", args -> PyInt.of(epochNanos())));
        module.set("monotonic", PyNativeFunction.positional(
                "monotonic", args -> PyFloat.of(System.nanoTime() / 1_000_000_000.0)));
        module.set("monotonic_ns",
                PyNativeFunction.positional("monotonic_ns", args -> PyInt.of(System.nanoTime())));
        module.set("perf_counter", PyNativeFunction.positional(
                "perf_counter", args -> PyFloat.of(System.nanoTime() / 1_000_000_000.0)));
        module.set("perf_counter_ns",
                PyNativeFunction.positional("perf_counter_ns", args -> PyInt.of(System.nanoTime())));
        module.set("process_time", PyNativeFunction.positional(
                "process_time", args -> PyFloat.of(cpuNanos() / 1_000_000_000.0)));
        module.set("process_time_ns",
                PyNativeFunction.positional("process_time_ns", args -> PyInt.of(cpuNanos())));
        module.set("thread_time", PyNativeFunction.positional(
                "thread_time", args -> PyFloat.of(cpuNanos() / 1_000_000_000.0)));
        module.set("thread_time_ns",
                PyNativeFunction.positional("thread_time_ns", args -> PyInt.of(cpuNanos())));

        module.set("sleep", PyNativeFunction.positional("sleep", TimeModule::sleep));
        module.set("gmtime", PyNativeFunction.positional(
                "gmtime", args -> structural(
                        LocalDateTime.ofInstant(instant(optionalSeconds(args)), ZoneOffset.UTC),
                        "UTC", 0, 0)));
        module.set("localtime", PyNativeFunction.positional(
                "localtime", args -> local(instant(optionalSeconds(args)))));
        module.set("mktime", PyNativeFunction.positional("mktime",
                args -> PyFloat.of(mktime(fields(args, "mktime")))));
        module.set("asctime", PyNativeFunction.positional("asctime",
                args -> PyStr.of(asctime(fields(args, "asctime")))));
        module.set("ctime", PyNativeFunction.positional("ctime", args -> {
            double seconds = optionalSeconds(args);
            return PyStr.of(asctime(fieldsOf(local(instant(seconds)), "ctime")));
        }));
        module.set("strftime", PyNativeFunction.positional("strftime", args -> {
            Arguments.between("strftime", args, null, 1, 2);
            if (!(args[0] instanceof PyStr text)) {
                throw Slots.typeError(
                        "strftime() argument 1 must be str, not %s", args[0].getType().name());
            }
            String format = text.getValue();
            int[] f;
            PyStructTime given = null;
            if (args.length == 2 && args[1] != PyNone.INSTANCE) {
                if (args[1] instanceof PyStructTime time) {
                    given = time;
                }
                f = fields(args, "strftime", 1);
            } else {
                f = fieldsOf(local(instant(now())), "strftime");
            }
            return PyStr.of(strftime(format, f, given));
        }));

        module.set("strptime", PyNativeFunction.positional("strptime", args -> {
            // The reference's `time_strptime` is the `_strptime` module's parser, and the Python
            // implementation is already on the path: hand it the two strings and let it answer the
            // nine-item tuple. Resolved at call time so importing `time` does not import `_strptime`.
            Arguments.exactly("strptime", args, null, 2);
            if (!(args[0] instanceof PyStr)) {
                throw Slots.typeError(
                        "strptime() argument 1 must be str, not %s", args[0].getType().name());
            }
            if (!(args[1] instanceof PyStr)) {
                throw Slots.typeError(
                        "strptime() argument 2 must be str, not %s", args[1].getType().name());
            }
            PyObject parser = Slots.getAttr(
                    PyRuntime.importModule("_strptime"), "_strptime_time");
            return Slots.call(parser, args, null);
        }));

        module.set("get_clock_info", PyNativeFunction.positional("get_clock_info", args -> {
            Arguments.exactlyOne("get_clock_info", args, null);
            return clockInfo(Numbers.asText(args[0]));
        }));
        module.set("clock_gettime",
                PyNativeFunction.positional("clock_gettime", args -> PyFloat.of(clock(args))));
        module.set("clock_gettime_ns", PyNativeFunction.positional(
                "clock_gettime_ns", args -> PyInt.of(Math.round(clock(args) * 1_000_000_000.0))));
        module.set("clock_getres", PyNativeFunction.positional("clock_getres", args -> {
            clock(args);
            return PyFloat.of(1.0000000000000002e-06);
        }));
        module.set("clock_getres_ns", PyNativeFunction.positional("clock_getres_ns", args -> {
            clock(args);
            return PyInt.of(1000);
        }));
        module.set("clock_settime", PyNativeFunction.positional(
                "clock_settime", args -> setClock(args, false)));
        module.set("clock_settime_ns", PyNativeFunction.positional(
                "clock_settime_ns", args -> setClock(args, true)));
        module.set("tzset",
                PyNativeFunction.positional("tzset", args -> {
                    Arguments.none("tzset()", args, null);
                    apply(module, fromEnvironment());
                    return PyNone.INSTANCE;
                }));
        return module;
    }

    // --- clocks --------------------------------------------------------------------------------------

    private static double now() {
        Instant instant = Instant.now();
        return instant.getEpochSecond() + instant.getNano() / 1_000_000_000.0;
    }

    private static java.math.BigInteger epochNanos() {
        Instant instant = Instant.now();
        return java.math.BigInteger.valueOf(instant.getEpochSecond())
                .multiply(java.math.BigInteger.valueOf(1_000_000_000L))
                .add(java.math.BigInteger.valueOf(instant.getNano()));
    }

    private static long cpuNanos() {
        long nanos = THREADS.getCurrentThreadCpuTime();
        return nanos < 0 ? 0 : nanos;
    }

    private static PyObject sleep(PyObject[] args) {
        Arguments.exactlyOne("sleep", args, null);
        // The event precedes the range check, as `time_sleep` audits first and then refuses a
        // negative duration; a hook that raises therefore stops the call either way.
        PyRuntime.raiseAuditEvent("time.sleep", args[0]);
        double seconds = numeric(args[0]);
        if (seconds < 0) {
            throw Slots.valueError("sleep length must be non-negative");
        }
        long total = Math.round(seconds * 1_000_000_000.0);
        int holds = Gil.suspend();
        try {
            Thread.sleep(total / 1_000_000L, (int) (total % 1_000_000L));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            Gil.resume(holds);
        }
        return PyNone.INSTANCE;
    }

    /** {@code clock_gettime(clk_id)}: the wall clock for CLOCK_REALTIME, a monotonic one otherwise. */
    private static double clock(PyObject[] args) {
        Arguments.exactlyOne("clock_gettime", args, null);
        int id = Numbers.asIndex(args[0]).intValueExact();
        if (id == CLOCK_REALTIME) {
            return now();
        }
        if (id == CLOCK_MONOTONIC || id == CLOCK_MONOTONIC_RAW || id == CLOCK_MONOTONIC_RAW_APPROX
                || id == CLOCK_UPTIME_RAW || id == CLOCK_UPTIME_RAW_APPROX) {
            return System.nanoTime() / 1_000_000_000.0;
        }
        if (id == CLOCK_PROCESS_CPUTIME_ID || id == CLOCK_THREAD_CPUTIME_ID) {
            return cpuNanos() / 1_000_000_000.0;
        }
        throw Slots.valueError("invalid clock id");
    }

    /**
     * {@code clock_settime}/{@code clock_settime_ns}: the reference's libc call, which this runtime
     * cannot make.
     *
     * <p>On macOS the reference itself refuses {@code CLOCK_MONOTONIC} with {@code EINVAL}, and an
     * unprivileged {@code CLOCK_REALTIME} with {@code EPERM}; both spellings therefore answer the
     * same errnos here rather than pretending the clock moved.
     */
    private static PyObject setClock(PyObject[] args, boolean nanoseconds) {
        Arguments.exactly(nanoseconds ? "clock_settime_ns()" : "clock_settime()", args, null, 2);
        int id = Numbers.asIndex(args[0]).intValueExact();
        if (nanoseconds) {
            Numbers.asIndex(args[1]);
        } else {
            numeric(args[1]);
        }
        throw PyRaise.of(PyOSError.create(
                id == CLOCK_REALTIME ? ExceptionTypes.PERMISSION_ERROR : ExceptionTypes.OS_ERROR,
                new PyObject[] {
                    PyInt.of(id == CLOCK_REALTIME ? 1 : 22),
                    PyStr.of(id == CLOCK_REALTIME ? "Operation not permitted" : "Invalid argument")
                }));
    }

    /** {@code get_clock_info(name)}: the four attributes the reference's namespace carries. */
    private static PyObject clockInfo(String name) {
        String implementation;
        boolean monotonic;
        boolean adjustable;
        double resolution;
        switch (name) {
            case "time" -> {
                implementation = "clock_gettime(CLOCK_REALTIME)";
                monotonic = false;
                adjustable = true;
                resolution = 1.0000000000000002e-06;
            }
            case "monotonic", "perf_counter" -> {
                implementation = "mach_absolute_time()";
                monotonic = true;
                adjustable = false;
                resolution = 4.166666666666666e-08;
            }
            case "process_time" -> {
                implementation = "clock_gettime(CLOCK_PROCESS_CPUTIME_ID)";
                monotonic = true;
                adjustable = false;
                resolution = 1.0000000000000002e-06;
            }
            case "thread_time" -> {
                implementation = "clock_gettime(CLOCK_THREAD_CPUTIME_ID)";
                monotonic = true;
                adjustable = false;
                resolution = 4.2000000000000006e-08;
            }
            default -> throw Slots.valueError("unknown clock");
        }
        PyNamespace info = new PyNamespace();
        info.set("implementation", PyStr.of(implementation));
        info.set("monotonic", PyBool.of(monotonic));
        info.set("adjustable", PyBool.of(adjustable));
        info.set("resolution", PyFloat.of(resolution));
        return info;
    }

    // --- the time tuple ------------------------------------------------------------------------------

    private static double optionalSeconds(PyObject[] args) {
        Arguments.atMost("time function", args, null, 1);
        if (args.length == 0 || args[0] == PyNone.INSTANCE) {
            return now();
        }
        return numeric(args[0]);
    }

    private static double numeric(PyObject value) {
        Double number = Numeric.doubleOf(value);
        if (number == null) {
            // `_PyTime_FromSecondsObject` replaces whatever `PyLong_AsLongLong` raised with this
            // wording, which `test_sleep_exceptions` pins for a list, text and a complex.
            throw Slots.typeError(
                    "'%s' object cannot be interpreted as an integer or float",
                    value.getType().filedName());
        }
        return number;
    }

    private static Instant instant(double seconds) {
        if (Double.isNaN(seconds)) {
            throw Slots.valueError("Invalid value NaN (not a number)");
        }
        double floored = Math.floor(seconds);
        // The reference converts the double to a 64-bit time_t and lets localtime reject what will not
        // fit in a year: anything outside the word is an OverflowError, a word the calendar cannot
        // reach is the platform's EOVERFLOW. A cast alone saturates silently.
        if (!(floored >= Long.MIN_VALUE && floored < 9.2233720368547758E18)) {
            throw Slots.overflowError("timestamp out of range for platform time_t");
        }
        long whole = (long) floored;
        long nanos = Math.round((seconds - floored) * 1_000_000_000.0);
        if (nanos == 1_000_000_000L) {
            whole++;
            nanos = 0;
        }
        try {
            return Instant.ofEpochSecond(whole, nanos);
        } catch (ArithmeticException | java.time.DateTimeException beyond) {
            // Fits a time_t but not the calendar's own epoch range, as glibc answers with EOVERFLOW.
            throw PyRaise.of(PyOSError.create(
                    ExceptionTypes.OS_ERROR,
                    new PyObject[] {
                        PyInt.of(84),
                        PyStr.of("Value too large to be stored in data type")
                    }));
        }
    }

    private static PyObject local(Instant when) {
        ZoneOffset offset = zone.rules.getOffset(when);
        LocalDateTime local = LocalDateTime.ofEpochSecond(
                when.getEpochSecond(), when.getNano(), offset);
        boolean dst = zone.rules.isDaylightSavings(when);
        return structural(local, dst ? zone.daylightName : zone.standardName,
                offset.getTotalSeconds(), dst ? 1 : 0);
    }

    /** The nine items plus {@code tm_zone} and {@code tm_gmtoff}, as {@link PyStructTime} wants them. */
    private static PyStructTime structural(
            LocalDateTime moment, String zone, int offset, int isdst) {
        PyObject[] items = {
            PyInt.of(moment.getYear()),
            PyInt.of(moment.getMonthValue()),
            PyInt.of(moment.getDayOfMonth()),
            PyInt.of(moment.getHour()),
            PyInt.of(moment.getMinute()),
            PyInt.of(moment.getSecond()),
            PyInt.of(moment.getDayOfWeek().getValue() - 1),
            PyInt.of(moment.getDayOfYear()),
            PyInt.of(isdst)
        };
        return PyStructTime.of(items, PyStr.of(zone), PyInt.of(offset));
    }

    /** The nine integers a function reads out of a time-tuple argument. */
    private static int[] fields(PyObject[] args, String name) {
        Arguments.exactlyOne(name, args, null);
        return fieldsOf(args[0], name);
    }

    private static int[] fields(PyObject[] args, String name, int index) {
        return fieldsOf(args[index], name);
    }

    private static int[] fieldsOf(PyObject value, String name) {
        if (value instanceof PyStructTime time) {
            int[] f = new int[9];
            for (int i = 0; i < f.length; i++) {
                f[i] = tupleField(time.at(i), name);
            }
            return f;
        }
        java.util.List<PyObject> items = new java.util.ArrayList<>();
        PyIterator iterator = Slots.iterator(value);
        for (PyObject item = iterator.nextOrNull(); item != null; item = iterator.nextOrNull()) {
            items.add(item);
        }
        if (items.size() != 9) {
            throw Slots.typeError("%s(): illegal time tuple argument", name);
        }
        int[] f = new int[9];
        for (int i = 0; i < f.length; i++) {
            f[i] = tupleField(items.get(i), name);
        }
        return f;
    }

    /**
     * One field of a time tuple as the C {@code int} that {@code gettmarg} reads. The reference names
     * the wider word first and the narrower limit second, so a value past {@code long} says so before
     * an {@code int} overflow is reported.
     */
    private static int tupleField(PyObject value, String name) {
        BigInteger number = Numbers.asInteger(value);
        if (number == null) {
            throw Slots.typeError("%s(): illegal time tuple argument", name);
        }
        if (number.bitLength() > 63) {
            throw Slots.overflowError("Python int too large to convert to C long");
        }
        long wide = number.longValue();
        if (wide > Integer.MAX_VALUE) {
            throw Slots.overflowError("signed integer is greater than maximum");
        }
        if (wide < Integer.MIN_VALUE) {
            throw Slots.overflowError("signed integer is less than minimum");
        }
        return (int) wide;
    }

    private static double mktime(int[] f) {
        try {
            LocalDateTime local = LocalDateTime.of(f[0], f[1], f[2], f[3], f[4], f[5]);
            return local.toEpochSecond(zone.rules.getOffset(local));
        } catch (RuntimeException outOfRange) {
            throw Slots.valueError("mktime argument out of range");
        }
    }

    // --- formatting ----------------------------------------------------------------------------------

    /**
     * The reference's {@code checktm}: force the zeros that only mean "not known" to their lowest
     * legal value, and refuse the rest by name instead of indexing a name table blindly. The bounds
     * are the C {@code struct tm} ones, so a month of 0 is January and the weekday wraps modulo 7.
     */
    private static void checkTimeTuple(int[] f) {
        if (f[0] < Integer.MIN_VALUE + 1900) {
            throw Slots.overflowError("year out of range");
        }
        if (f[1] == 0) {
            f[1] = 1;
        } else if (f[1] < 0 || f[1] > 12) {
            throw Slots.valueError("month out of range");
        }
        if (f[2] == 0) {
            f[2] = 1;
        } else if (f[2] < 0 || f[2] > 31) {
            throw Slots.valueError("day of month out of range");
        }
        if (f[3] < 0 || f[3] > 23) {
            throw Slots.valueError("hour out of range");
        }
        if (f[4] < 0 || f[4] > 59) {
            throw Slots.valueError("minute out of range");
        }
        if (f[5] < 0 || f[5] > 61) {
            throw Slots.valueError("seconds out of range");
        }
        if ((f[6] + 1) % 7 < 0) {
            throw Slots.valueError("day of week out of range");
        }
        if (f[7] == 0) {
            // The reference decrements to -1 and checktm lifts it to 0, so %j still answers 1.
            f[7] = 1;
        } else if (f[7] < 0 || f[7] > 366) {
            throw Slots.valueError("day of year out of range");
        }
    }

    private static String asctime(int[] f) {
        checkTimeTuple(f);
        return String.format(
                Locale.ROOT,
                "%s %s %2d %02d:%02d:%02d %d",
                DAY_NAMES[Math.floorMod(f[6], 7)].substring(0, 3),
                MONTH_NAMES[f[1] - 1].substring(0, 3),
                f[2],
                f[3],
                f[4],
                f[5],
                f[0]);
    }

    private static String strftime(String format, int[] f, PyStructTime given) {
        checkTimeTuple(f);
        boolean dst = f[8] > 0;
        String zoneText = dst ? zone.daylightName : zone.standardName;
        long offset = -(dst ? zone.daylightWest : zone.standardWest);
        if (given != null) {
            PyObject givenZone = given.getAttr("tm_zone");
            if (givenZone instanceof PyStr text) {
                zoneText = text.getValue();
            }
            PyObject givenOffset = given.getAttr("tm_gmtoff");
            if (givenOffset instanceof PyInt number) {
                offset = number.getValue().longValue();
            }
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < format.length(); i++) {
            char c = format.charAt(i);
            if (c != '%') {
                out.append(c);
                continue;
            }
            if (++i >= format.length()) {
                out.append('%');
                break;
            }
            directive(out, format.charAt(i), f, zoneText, offset);
        }
        return out.toString();
    }

    private static void directive(
            StringBuilder out, char c, int[] f, String zone, long offset) {
        int weekday = Math.floorMod(f[6], 7);
        switch (c) {
            // `%Y` is zero-padded to four digits, sign first: the reference writes `0001`, `0099` and
            // `-001`, which is also what `_Test4dYear` in `test_time` measures.
            case 'Y' -> year(out, f[0]);
            case 'y' -> pad(out, f[0] % 100, 2);
            // The C99 directives macOS' `strftime` answers, which `_pydatetime` relies on: `%F` is
            // `%Y-%m-%d`, `%C` the century, and `%G`/`%g`/`%V` the ISO 8601 week-based year and week.
            case 'F' -> {
                year(out, f[0]);
                out.append('-');
                pad(out, f[1], 2);
                out.append('-');
                pad(out, f[2], 2);
            }
            case 'C' -> pad(out, f[0] / 100, 2);
            case 'G' -> pad(out, isoYear(f), 4);
            case 'g' -> pad(out, Math.floorMod(isoYear(f), 100), 2);
            case 'V' -> pad(out, isoWeek(f), 2);
            case 'm' -> pad(out, f[1], 2);
            case 'd' -> pad(out, f[2], 2);
            case 'e' -> out.append(f[2] < 10 ? " " + f[2] : Integer.toString(f[2]));
            case 'H' -> pad(out, f[3], 2);
            case 'I' -> pad(out, twelveHour(f[3]), 2);
            case 'M' -> pad(out, f[4], 2);
            case 'S' -> pad(out, f[5], 2);
            case 'j' -> pad(out, f[7], 3);
            case 'w' -> out.append((f[6] + 1) % 7);
            case 'u' -> out.append(weekday + 1);
            case 'a' -> out.append(DAY_NAMES[weekday].substring(0, 3));
            case 'A' -> out.append(DAY_NAMES[weekday]);
            case 'b', 'h' -> out.append(MONTH_NAMES[f[1] - 1].substring(0, 3));
            case 'B' -> out.append(MONTH_NAMES[f[1] - 1]);
            case 'p' -> out.append(f[3] < 12 ? "AM" : "PM");
            case 'Z' -> out.append(zone);
            case 'z' -> appendOffset(out, offset);
            case 'c' -> {
                out.append(DAY_NAMES[weekday].substring(0, 3)).append(' ');
                out.append(MONTH_NAMES[f[1] - 1].substring(0, 3)).append(' ');
                out.append(f[2] < 10 ? " " + f[2] : Integer.toString(f[2])).append(' ');
                pad(out, f[3], 2);
                out.append(':');
                pad(out, f[4], 2);
                out.append(':');
                pad(out, f[5], 2);
                out.append(' ').append(f[0]);
            }
            case 'x' -> {
                pad(out, f[1], 2);
                out.append('/');
                pad(out, f[2], 2);
                out.append('/');
                pad(out, f[0] % 100, 2);
            }
            case 'X' -> {
                pad(out, f[3], 2);
                out.append(':');
                pad(out, f[4], 2);
                out.append(':');
                pad(out, f[5], 2);
            }
            case 'U' -> pad(out, sundayWeeks(f), 2);
            case 'W' -> pad(out, mondayWeeks(f), 2);
            // The BSD/C99 shorthands, which macOS' `strftime` expands and this runtime has to match
            // because `_pydatetime` hands every directive except `%f`/`%z`/`%Z` to it.
            case 'D' -> {
                pad(out, f[1], 2);
                out.append('/');
                pad(out, f[2], 2);
                out.append('/');
                pad(out, f[0] % 100, 2);
            }
            case 'T' -> {
                pad(out, f[3], 2);
                out.append(':');
                pad(out, f[4], 2);
                out.append(':');
                pad(out, f[5], 2);
            }
            case 'R' -> {
                pad(out, f[3], 2);
                out.append(':');
                pad(out, f[4], 2);
            }
            case 'r' -> {
                pad(out, twelveHour(f[3]), 2);
                out.append(':');
                pad(out, f[4], 2);
                out.append(':');
                pad(out, f[5], 2);
                out.append(f[3] < 12 ? " AM" : " PM");
            }
            case 'k' -> spacePad(out, f[3], 2);
            case 'l' -> spacePad(out, twelveHour(f[3]), 2);
            case 'n' -> out.append('\n');
            case 't' -> out.append('\t');
            case '%' -> out.append('%');
            // An unknown directive is copied without its `%`, which is what macOS' `strftime` does:
            // `time.strftime('%Q')` is `'Q'`, and `%P` (a glibc-only spelling) is `'P'` rather than
            // the am/pm marker the reference's `datetime` threads never reach.
            default -> out.append(c);
        }
    }

    private static int twelveHour(int hour) {
        int value = hour % 12;
        return value == 0 ? 12 : value;
    }

    private static void pad(StringBuilder out, int value, int width) {
        String text = Integer.toString(Math.abs(value));
        for (int i = text.length(); i < width; i++) {
            out.append('0');
        }
        out.append(value < 0 ? "-" + text : text);
    }

    /** {@code %Y}: at least four digits, with the sign in front of the zeros ({@code -001}). */
    private static void year(StringBuilder out, int value) {
        String digits = Integer.toString(Math.abs(value));
        // The width counts the sign, which is why `-1` is `-001` and not `-0001`.
        int width = value < 0 ? 3 : 4;
        if (value < 0) {
            out.append('-');
        }
        for (int i = digits.length(); i < width; i++) {
            out.append('0');
        }
        out.append(digits);
    }

    /** {@code %k}/{@code %l}: a blank in front of a one-digit hour, as the C library writes it. */
    private static void spacePad(StringBuilder out, int value, int width) {
        String text = Integer.toString(value);
        for (int i = text.length(); i < width; i++) {
            out.append(' ');
        }
        out.append(text);
    }

    /** The ISO 8601 week-based year {@code %G} names: the year of the Thursday of this date's week. */
    private static int isoYear(int[] f) {
        return dateOf(f).get(IsoFields.WEEK_BASED_YEAR);
    }

    /** The ISO 8601 week {@code %V} names, one-based within {@link #isoYear}. */
    private static int isoWeek(int[] f) {
        return dateOf(f).get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
    }

    private static LocalDate dateOf(int[] f) {
        return LocalDate.of(f[0], f[1], f[2]);
    }

    private static void appendOffset(StringBuilder out, long offset) {
        out.append(offset < 0 ? '-' : '+');
        long absolute = Math.abs(offset);
        pad(out, (int) (absolute / 3600), 2);
        pad(out, (int) ((absolute % 3600) / 60), 2);
    }

    /** {@code %U}: week 0 is the days before the first Sunday, then Sunday-start weeks. */
    private static int sundayWeeks(int[] f) {
        // POSIX: (yday + 7 - wday) / 7, with yday zero-based and Sunday the zeroth weekday. The
        // earlier "first Sunday" arithmetic was off by one when January 1 was itself a Sunday.
        int yday = f[7] - 1;
        int sunday = (f[6] + 1) % 7;
        return (yday + 7 - sunday) / 7;
    }

    /** {@code %W}: the same count with Monday as the first day of the week. */
    private static int mondayWeeks(int[] f) {
        int yday = f[7] - 1;
        return (yday + 7 - f[6]) / 7;
    }

    // --- the local zone ------------------------------------------------------------------------------

    /** The zone in force: the rules, the two names and the two offsets {@code time.timezone} reports. */
    private static final class Zone {
        final ZoneRules rules;
        final String standardName;
        final String daylightName;
        /** Seconds west of UTC, the sign {@code time.timezone} uses. */
        final int standardWest;
        final int daylightWest;

        Zone(ZoneRules rules, String standardName, String daylightName,
                int standardWest, int daylightWest) {
            this.rules = rules;
            this.standardName = standardName;
            this.daylightName = daylightName;
            this.standardWest = standardWest;
            this.daylightWest = daylightWest;
        }

        /** An IANA zone, read through the JVM's own tables. */
        static Zone named(ZoneId id) {
            TimeZone tz = TimeZone.getTimeZone(id);
            int standardWest = -tz.getRawOffset() / 1000;
            int savings = tz.getDSTSavings() / 1000;
            String standard = abbreviation(tz, false);
            return new Zone(id.getRules(), standard,
                    savings == 0 ? standard : abbreviation(tz, true),
                    standardWest, standardWest - savings);
        }
    }

    /** The zone {@code TZ} names, falling back to the one the JVM started in. */
    private static Zone fromEnvironment() {
        String value = PosixModule.environmentText("TZ");
        if (value == null || value.isEmpty()) {
            return Zone.named(STARTUP_ZONE);
        }
        return parseZone(value);
    }

    private static void apply(PyModule module, Zone found) {
        zone = found;
        module.set("timezone", PyInt.of(found.standardWest));
        module.set("altzone", PyInt.of(found.daylightWest));
        module.set("daylight",
                PyInt.of(found.daylightName.equals(found.standardName) ? 0 : 1));
        module.set("tzname",
                PyTuple.of(PyStr.of(found.standardName), PyStr.of(found.daylightName)));
    }

    private static String abbreviation(TimeZone tz, boolean dst) {
        // `java.util.TimeZone` files the same abbreviation the reference reads out of the C library —
        // "CST" — where `ZoneId`'s CLDR short name would say "CT".
        String name = tz.getDisplayName(dst, TimeZone.SHORT);
        // A zone without an alphabetic abbreviation reports itself as "GMT+08:00"; tzdata spells the
        // same information "+0800", and a zero offset as "UTC".
        if (name.startsWith("GMT") || name.startsWith("UTC")) {
            int east = tz.getRawOffset() / 1000 + (dst ? tz.getDSTSavings() / 1000 : 0);
            return east == 0 ? "UTC" : offsetName(east);
        }
        return name;
    }

    /** The {@code "+0330"} spelling tzdata uses for a zone that has no abbreviated name. */
    private static String offsetName(int east) {
        int magnitude = Math.abs(east);
        return String.format("%c%02d%02d", east < 0 ? '-' : '+',
                magnitude / 3600, magnitude % 3600 / 60);
    }

    /**
     * A {@code TZ} value: an IANA name where the JVM knows one, otherwise the POSIX
     * {@code std offset [dst [offset] [,start[/time],end[/time]]]} form the C library parses.
     *
     * <p>This is what makes {@code os.environ['TZ'] = ...; time.tzset()} observable: the tests switch to
     * {@code Asia/Tehran} for historical transitions and to rule strings such as
     * {@code EST+05EDT,M3.2.0,M11.1.0} for DST behaviour.
     */
    private static Zone parseZone(String value) {
        String text = value.startsWith(":") ? value.substring(1) : value;
        try {
            return Zone.named(ZoneId.of(text));
        } catch (java.time.DateTimeException notIana) {
            // Not a zone name the JVM knows: the POSIX spelling follows.
        }
        return Posix.parse(text);
    }

    /** A parsed POSIX {@code TZ} value. */
    private static final class Posix {
        /** One transition date: {@code Mm.w.d}, {@code Jn} or the zero-based {@code n}. */
        static final class Rule {
            final int julian;          // -1 for the month form
            final boolean leapCounts;  // the zero-based `n` form counts February 29
            final int month;
            final int week;            // 1..5, 5 meaning "the last one"
            final DayOfWeek weekday;
            final LocalTime time;

            Rule(int julian, boolean leapCounts, int month, int week, DayOfWeek weekday,
                    LocalTime time) {
                this.julian = julian;
                this.leapCounts = leapCounts;
                this.month = month;
                this.week = week;
                this.weekday = weekday;
                this.time = time;
            }

            /** The date this rule names in {@code year}. */
            LocalDate dateIn(int year) {
                if (julian >= 0) {
                    LocalDate januaryFirst = LocalDate.of(year, 1, 1);
                    if (leapCounts) {
                        return januaryFirst.plusDays(julian);
                    }
                    // `Jn` never counts February 29, so a leap year shifts the days after it.
                    LocalDate day = januaryFirst.plusDays(julian - 1L);
                    return day.isLeapYear() && julian >= 60 ? day.plusDays(1) : day;
                }
                LocalDate first = LocalDate.of(year, month, 1);
                if (week == 5) {
                    LocalDate last = LocalDate.of(year, month, first.lengthOfMonth());
                    int back = (last.getDayOfWeek().getValue() - weekday.getValue() + 7) % 7;
                    return last.minusDays(back);
                }
                int forward = (weekday.getValue() - first.getDayOfWeek().getValue() + 7) % 7;
                return first.plusDays(forward + (week - 1L) * 7);
            }
        }

        private final String standardName;
        private final String daylightName;
        private final int standardWest;
        private final int daylightWest;
        private final Rule start;
        private final Rule end;

        private Posix(String standardName, String daylightName, int standardWest,
                int daylightWest, Rule start, Rule end) {
            this.standardName = standardName;
            this.daylightName = daylightName;
            this.standardWest = standardWest;
            this.daylightWest = daylightWest;
            this.start = start;
            this.end = end;
        }

        static Zone parse(String text) {
            Scanner scanner = new Scanner(text);
            String standardName = scanner.name();
            int standardWest = scanner.offset();
            if (scanner.done()) {
                return new Zone(ZoneOffset.ofTotalSeconds(-standardWest).getRules(),
                        standardName, standardName, standardWest, standardWest);
            }
            String daylightName = scanner.name();
            // POSIX says a missing DST offset is one hour ahead of standard time.
            int daylightWest = scanner.offsetOr(standardWest - 3600);
            scanner.expect(',');
            Rule start = scanner.rule();
            scanner.expect(',');
            Rule end = scanner.rule();
            if (!scanner.done()) {
                throw new IllegalArgumentException("trailing characters in TZ");
            }
            return new Zone(rules(standardWest, daylightWest, start, end),
                    standardName, daylightName, standardWest, daylightWest);
        }

        /**
         * The two yearly rules as a {@link ZoneRules}.
         *
         * <p>`ZoneRules.of` only answers from a transition list, so the rules are materialised for the
         * years the calendar can reach; outside that span the standard offset applies, which is also
         * what a C library's synthetic rule would answer for a year it cannot represent.
         */
        private static ZoneRules rules(int standardWest, int daylightWest, Rule start, Rule end) {
            ZoneOffset standard = ZoneOffset.ofTotalSeconds(-standardWest);
            ZoneOffset daylight = ZoneOffset.ofTotalSeconds(-daylightWest);
            List<ZoneOffsetTransition> transitions = new ArrayList<>();
            for (int year = 1600; year <= 3000; year++) {
                transitions.add(ZoneOffsetTransition.of(
                        LocalDateTime.of(start.dateIn(year), start.time), standard, daylight));
                transitions.add(ZoneOffsetTransition.of(
                        LocalDateTime.of(end.dateIn(year), end.time), daylight, standard));
            }
            transitions.sort(Comparator.comparing(ZoneOffsetTransition::getInstant));
            return ZoneRules.of(standard, standard, List.of(), transitions, List.of());
        }

        /** The little scanner the POSIX grammar needs; every failure is an invalid {@code TZ}. */
        private static final class Scanner {
            private final String text;
            private int at;

            Scanner(String text) {
                this.text = text;
            }

            boolean done() {
                return at >= text.length();
            }

            private char peek() {
                if (done()) {
                    throw new IllegalArgumentException("truncated TZ");
                }
                return text.charAt(at);
            }

            void expect(char c) {
                if (peek() != c) {
                    throw new IllegalArgumentException("expected '" + c + "' in TZ");
                }
                at++;
            }

            /** A zone abbreviation: letters, or the quoted {@code <...>} form. */
            String name() {
                if (!done() && peek() == '<') {
                    int close = text.indexOf('>', at);
                    if (close < 0) {
                        throw new IllegalArgumentException("unterminated zone name");
                    }
                    String name = text.substring(at + 1, close);
                    at = close + 1;
                    return name;
                }
                int begin = at;
                while (!done() && Character.isLetter(text.charAt(at))) {
                    at++;
                }
                if (begin == at) {
                    throw new IllegalArgumentException("missing zone name");
                }
                return text.substring(begin, at);
            }

            /** {@code [+-]hh[:mm[:ss]]}, in POSIX seconds west of UTC. */
            int offset() {
                return offsetOr(Integer.MIN_VALUE);
            }

            int offsetOr(int fallback) {
                if (done() || !(peek() == '+' || peek() == '-' || Character.isDigit(peek()))) {
                    if (fallback == Integer.MIN_VALUE) {
                        throw new IllegalArgumentException("missing offset");
                    }
                    return fallback;
                }
                boolean positive = true;
                if (peek() == '+' || peek() == '-') {
                    positive = text.charAt(at) == '+';
                    at++;
                }
                int seconds = hours();
                return positive ? seconds : -seconds;
            }

            /** The offset's {@code hh[:mm[:ss]]} part, and the same shape a rule's {@code /time}. */
            private int hours() {
                int hours = number();
                int minutes = 0;
                int seconds = 0;
                if (!done() && peek() == ':') {
                    at++;
                    minutes = number();
                    if (!done() && peek() == ':') {
                        at++;
                        seconds = number();
                    }
                }
                return hours * 3600 + minutes * 60 + seconds;
            }

            private int number() {
                int begin = at;
                while (!done() && Character.isDigit(text.charAt(at))) {
                    at++;
                }
                if (begin == at) {
                    throw new IllegalArgumentException("missing number in TZ");
                }
                return Integer.parseInt(text.substring(begin, at));
            }

            Rule rule() {
                Rule date;
                char c = peek();
                if (c == 'J') {
                    at++;
                    date = new Rule(number(), false, 0, 0, null, LocalTime.of(2, 0));
                } else if (c == 'M') {
                    at++;
                    int month = number();
                    expect('.');
                    int week = number();
                    expect('.');
                    int weekday = number();
                    date = new Rule(-1, false, month, week,
                            DayOfWeek.of(weekday == 0 ? 7 : weekday), LocalTime.of(2, 0));
                } else {
                    date = new Rule(number(), true, 0, 0, null, LocalTime.of(2, 0));
                }
                if (done() || peek() != '/') {
                    return date;
                }
                at++;
                boolean negative = false;
                if (peek() == '+' || peek() == '-') {
                    negative = text.charAt(at) == '-';
                    at++;
                }
                int seconds = hours();
                int wrapped = Math.floorMod(negative ? -seconds : seconds, 24 * 3600);
                return new Rule(date.julian, date.leapCounts, date.month, date.week, date.weekday,
                        LocalTime.ofSecondOfDay(wrapped));
            }
        }
    }
}
