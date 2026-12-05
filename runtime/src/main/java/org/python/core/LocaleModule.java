package org.python.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Collator;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * {@code _locale}: the POSIX locale switch the reference's {@code locale.py} wraps.
 *
 * <p>The reference answers through libc's {@code setlocale}, {@code localeconv} and
 * {@code nl_langinfo}; a JVM has no such calls, so this module keeps the bookkeeping the Python side
 * observes and answers the C locale's tables where libc would read a locale file:
 *
 * <ul>
 *   <li>{@code setlocale} tracks the six categories and validates a name against {@code locale -a},
 *       the same list the reference's {@code setlocale} accepts, so accepting a name here and there
 *       agree. The empty string reads {@code LC_ALL}, then the category's own variable and
 *       {@code LANG}, and the {@code C}/{@code POSIX} locale named for {@code LC_CTYPE} is coerced to
 *       {@code C.UTF-8}, which is what PEP 538 makes the reference report at startup.
 *   <li>{@code getencoding} and {@code nl_langinfo(CODESET)} read the encoding out of the
 *       {@code LC_CTYPE} name, its default falling back to {@code US-ASCII} for the C locales and
 *       {@code utf-8} for every other name, as macOS resolves them.
 *   <li>{@code localeconv} and {@code nl_langinfo} answer the C and en_US tables transcribed from the
 *       reference; no other locale's libc data is loaded, so other names contribute the C values. The
 *       two tables are checked against the reference by {@code LocaleModuleTest}.
 *   <li>{@code strcoll} and {@code strxfrm} compare with Java's {@link Collator} for a non-C
 *       {@code LC_COLLATE} and with code-point order for the C one. The C locale's {@code strcoll}
 *       returns a {@code wcscoll} difference and its {@code strxfrm} a {@code wcsxfrm} buffer in the
 *       reference; only the ordering those two imply is reproduced here.
 * </ul>
 *
 * <p>{@code Error} is filed under {@code locale}: the reference creates the exception in
 * {@code _locale}'s initializer, which is why {@code locale.Error} is this very type even though the
 * {@code locale} module imports it.
 */
final class LocaleModule {

    private LocaleModule() {
    }

    // --- the categories, with macOS's numbering (what the reference on this platform reports) ------

    static final int LC_ALL = 0;
    static final int LC_COLLATE = 1;
    static final int LC_CTYPE = 2;
    static final int LC_MONETARY = 3;
    static final int LC_NUMERIC = 4;
    static final int LC_TIME = 5;
    static final int LC_MESSAGES = 6;

    /** How many real categories {@code LC_ALL} stands for. */
    private static final int CATEGORIES = 6;

    // --- the langinfo item numbers ---------------------------------------------------------------

    static final int CODESET = 0;
    static final int D_T_FMT = 1;
    static final int D_FMT = 2;
    static final int T_FMT = 3;
    static final int T_FMT_AMPM = 4;
    static final int AM_STR = 5;
    static final int PM_STR = 6;
    static final int DAY_1 = 7;
    static final int ABDAY_1 = 14;
    static final int MON_1 = 21;
    static final int ABMON_1 = 33;
    static final int ERA = 45;
    static final int ERA_D_FMT = 46;
    static final int ERA_D_T_FMT = 47;
    static final int ERA_T_FMT = 48;
    static final int ALT_DIGITS = 49;
    static final int RADIXCHAR = 50;
    static final int THOUSEP = 51;
    static final int YESEXPR = 52;
    static final int NOEXPR = 53;
    static final int CRNCYSTR = 56;

    /** {@code CHAR_MAX} is a libc macro rather than an item, and {@code nl_langinfo} refuses it. */
    static final int CHAR_MAX = 127;

    /**
     * The C locale's {@code nl_langinfo} table, indexed by item number.
     *
     * <p>Transcribed from the reference (CPython 3.14.10 on macOS 26) by running
     * {@code _locale.nl_langinfo(k)} for every {@code k} under {@code setlocale(LC_ALL, "C")}; the two
     * nulls are the item numbers libc does not define. {@code LocaleModuleTest} re-runs that loop
     * against the reference, so an item that changes upstream fails the test rather than silently
     * answering a stale string.
     */
    private static final String[] C_LANGINFO = {
        null, // CODESET, answered from LC_CTYPE
        "%a %b %e %H:%M:%S %Y",
        "%m/%d/%y",
        "%H:%M:%S",
        "%I:%M:%S %p",
        "AM",
        "PM",
        "Sunday",
        "Monday",
        "Tuesday",
        "Wednesday",
        "Thursday",
        "Friday",
        "Saturday",
        "Sun",
        "Mon",
        "Tue",
        "Wed",
        "Thu",
        "Fri",
        "Sat",
        "January",
        "February",
        "March",
        "April",
        "May",
        "June",
        "July",
        "August",
        "September",
        "October",
        "November",
        "December",
        "Jan",
        "Feb",
        "Mar",
        "Apr",
        "May",
        "Jun",
        "Jul",
        "Aug",
        "Sep",
        "Oct",
        "Nov",
        "Dec",
        "",
        "",
        "",
        "",
        "",
        ".",
        "",
        "^[yY]",
        "^[nN]",
        null,
        null,
        ""
    };

    private static final Object LOCK = new Object();

    /** The six category names in category order: {@code LC_COLLATE} first, {@code LC_MESSAGES} last. */
    private static final String[] CURRENT = initialCategories();

    /** {@code locale -a}'s names plus the three the C library always has, filled on first use. */
    private static Set<String> available;

    static PyModule newModule() {
        PyModule module = new PyModule("_locale");
        module.set("__doc__", PyStr.of("Support for POSIX locales."));
        module.set("Error", ExceptionTypes.LOCALE_ERROR);

        module.set("LC_ALL", PyInt.of(LC_ALL));
        module.set("LC_COLLATE", PyInt.of(LC_COLLATE));
        module.set("LC_CTYPE", PyInt.of(LC_CTYPE));
        module.set("LC_MONETARY", PyInt.of(LC_MONETARY));
        module.set("LC_NUMERIC", PyInt.of(LC_NUMERIC));
        module.set("LC_TIME", PyInt.of(LC_TIME));
        module.set("LC_MESSAGES", PyInt.of(LC_MESSAGES));

        module.set("CODESET", PyInt.of(CODESET));
        module.set("D_T_FMT", PyInt.of(D_T_FMT));
        module.set("D_FMT", PyInt.of(D_FMT));
        module.set("T_FMT", PyInt.of(T_FMT));
        module.set("T_FMT_AMPM", PyInt.of(T_FMT_AMPM));
        module.set("AM_STR", PyInt.of(AM_STR));
        module.set("PM_STR", PyInt.of(PM_STR));
        for (int i = 0; i < 7; i++) {
            module.set("DAY_" + (i + 1), PyInt.of(DAY_1 + i));
            module.set("ABDAY_" + (i + 1), PyInt.of(ABDAY_1 + i));
        }
        for (int i = 0; i < 12; i++) {
            module.set("MON_" + (i + 1), PyInt.of(MON_1 + i));
            module.set("ABMON_" + (i + 1), PyInt.of(ABMON_1 + i));
        }
        module.set("ERA", PyInt.of(ERA));
        module.set("ERA_D_FMT", PyInt.of(ERA_D_FMT));
        module.set("ERA_D_T_FMT", PyInt.of(ERA_D_T_FMT));
        module.set("ERA_T_FMT", PyInt.of(ERA_T_FMT));
        module.set("ALT_DIGITS", PyInt.of(ALT_DIGITS));
        module.set("RADIXCHAR", PyInt.of(RADIXCHAR));
        module.set("THOUSEP", PyInt.of(THOUSEP));
        module.set("YESEXPR", PyInt.of(YESEXPR));
        module.set("NOEXPR", PyInt.of(NOEXPR));
        module.set("CRNCYSTR", PyInt.of(CRNCYSTR));
        module.set("CHAR_MAX", PyInt.of(CHAR_MAX));

        module.set("setlocale", new PyNativeFunction("setlocale", LocaleModule::setlocale)
                .documented("($module, category, locale=None, /)\n--\n\n"
                        + "Activates/queries locale processing."));
        module.set("localeconv", new PyNativeFunction("localeconv",
                        (args, kwNames) -> {
                            Arguments.none("_locale.localeconv()", args, kwNames);
                            return localeconv();
                        })
                .documented("($module, /)\n--\n\n"
                        + "Returns numeric and monetary locale-specific parameters."));
        module.set("nl_langinfo", new PyNativeFunction("nl_langinfo", LocaleModule::nlLanginfo)
                .documented("($module, key, /)\n--\n\n"
                        + "Return the value for the locale information associated with key."));
        module.set("getencoding", new PyNativeFunction("getencoding",
                        (args, kwNames) -> {
                            Arguments.none("_locale.getencoding()", args, kwNames);
                            synchronized (LOCK) {
                                return PyStr.of(encoding());
                            }
                        })
                .documented("($module, /)\n--\n\nGet the current locale encoding."));
        module.set("strcoll", new PyNativeFunction("strcoll",
                        (args, kwNames) -> {
                            Arguments.noKeywords("_locale.strcoll()", kwNames);
                            Arguments.exactly("strcoll", args, null, 2);
                            String os1 = text(args[0], 1, "strcoll");
                            String os2 = text(args[1], 2, "strcoll");
                            return PyInt.of(compare(os1, os2));
                        })
                .documented("($module, os1, os2, /)\n--\n\n"
                        + "Compares two strings according to the locale."));
        module.set("strxfrm", new PyNativeFunction("strxfrm",
                        (args, kwNames) -> {
                            Arguments.noKeywords("_locale.strxfrm()", kwNames);
                            Arguments.exactlyOne("_locale.strxfrm()", args, kwNames);
                            return PyStr.of(transform(text(args[0], 0, "strxfrm")));
                        })
                .documented("($module, string, /)\n--\n\n"
                        + "Return a string that can be used as a key for locale-aware comparisons."));
        return module;
    }

    // --- setlocale -------------------------------------------------------------------------------

    private static PyObject setlocale(PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("_locale.setlocale()", kwNames);
        Arguments.between("setlocale", args, null, 1, 2);
        int category = Numbers.cInteger(args[0]);
        PyObject value = args.length == 2 ? args[1] : PyNone.INSTANCE;
        if (value == PyNone.INSTANCE) {
            if (category < 0 || category > LC_MESSAGES) {
                throw error("locale query failed");
            }
            synchronized (LOCK) {
                return PyStr.of(query(category));
            }
        }
        if (!(value instanceof PyStr named)) {
            throw Slots.typeError(
                    "setlocale() argument 2 must be str or None, not %s", Slots.argumentName(value));
        }
        if (category < 0 || category > LC_MESSAGES) {
            throw error("unsupported locale setting");
        }
        String name = named.getValue();
        if (name.isEmpty()) {
            return PyStr.of(fromEnvironment(category));
        }
        if (category == LC_ALL && name.indexOf('/') >= 0) {
            return PyStr.of(assignComposite(name));
        }
        if (!supported(name, category)) {
            throw error("unsupported locale setting");
        }
        synchronized (LOCK) {
            return PyStr.of(assign(category, name));
        }
    }

    /**
     * {@code setlocale(LC_ALL, "a/b/c/d/e/f")}: libc's per-category list, in
     * {@code LC_COLLATE}..{@code LC_MESSAGES} order.
     *
     * <p>A list shorter than six repeats its last name for the rest; anything past the sixth is ignored
     * unread, so a trailing slash or a bogus seventh name does not fail. Every part a category will see
     * is validated first and the six are written together, which is why a refused list leaves the
     * previous locales in place, as libc's does.
     */
    private static String assignComposite(String name) {
        String[] parts = name.split("/", -1);
        int count = Math.min(parts.length, CATEGORIES);
        String[] wanted = new String[CATEGORIES];
        for (int i = 0; i < CATEGORIES; i++) {
            String part = parts[Math.min(i, count - 1)];
            if (part.isEmpty() || !supported(part, i + 1)) {
                throw error("unsupported locale setting");
            }
            wanted[i] = part;
        }
        synchronized (LOCK) {
            System.arraycopy(wanted, 0, CURRENT, 0, CATEGORIES);
            return query(LC_ALL);
        }
    }

    /** Query: {@code LC_ALL} reads the six names, joined the way the C library joins them. */
    private static String query(int category) {
        if (category != LC_ALL) {
            return CURRENT[category - 1];
        }
        String first = CURRENT[0];
        for (int i = 1; i < CATEGORIES; i++) {
            if (!CURRENT[i].equals(first)) {
                return String.join("/", CURRENT);
            }
        }
        return first;
    }

    /** Set one category or all of them; the answer is the name, or the joined names for {@code LC_ALL}. */
    private static String assign(int category, String name) {
        if (category == LC_ALL) {
            for (int i = 0; i < CATEGORIES; i++) {
                CURRENT[i] = name;
            }
            return name;
        }
        CURRENT[category - 1] = name;
        return name;
    }

    /**
     * {@code setlocale(category, "")}: what the environment names, with the reference's startup
     * coercion — a C {@code LC_CTYPE} becomes {@code C.UTF-8}, and nothing else does.
     */
    private static String fromEnvironment(int category) {
        String all = System.getenv("LC_ALL");
        if (all != null && !all.isEmpty()) {
            assign(category == LC_ALL ? LC_ALL : category, coerced(category, all));
            return query(category);
        }
        if (category != LC_ALL) {
            return assign(category, coerced(category, environment(category)));
        }
        for (int i = 1; i <= CATEGORIES; i++) {
            assign(i, coerced(i, environment(i)));
        }
        return query(LC_ALL);
    }

    private static String environment(int category) {
        String name = switch (category) {
            case LC_COLLATE -> System.getenv("LC_COLLATE");
            case LC_CTYPE -> System.getenv("LC_CTYPE");
            case LC_MONETARY -> System.getenv("LC_MONETARY");
            case LC_NUMERIC -> System.getenv("LC_NUMERIC");
            case LC_TIME -> System.getenv("LC_TIME");
            default -> System.getenv("LC_MESSAGES");
        };
        if (name == null || name.isEmpty()) {
            name = System.getenv("LANG");
        }
        if (name == null || name.isEmpty() || !available().contains(name)) {
            return "C";
        }
        return name;
    }

    private static String coerced(int category, String name) {
        return category == LC_CTYPE && isC(name) ? "C.UTF-8" : name;
    }

    /** The environment the process started in, before anything asked for a different locale. */
    private static String[] initialCategories() {
        String[] categories = {"C", "C", "C", "C", "C", "C"};
        String name = System.getenv("LC_ALL");
        if (name == null || name.isEmpty()) {
            name = System.getenv("LC_CTYPE");
        }
        if (name == null || name.isEmpty()) {
            name = System.getenv("LANG");
        }
        categories[LC_CTYPE - 1] = name == null || name.isEmpty() ? "C.UTF-8" : coerced(LC_CTYPE, name);
        return categories;
    }

    private static boolean isC(String name) {
        return name.equals("C") || name.equals("POSIX");
    }

    /** The three names PEP 538 coerces a C {@code LC_CTYPE} to, in the order it tries them. */
    private static boolean isCoercionTarget(String name) {
        return name.equals("C.UTF-8") || name.equals("C.utf8") || name.equals("UTF-8");
    }

    /** The line the reference prints when {@code PYTHONCOERCECLOCALE=warn} and coercion ran. */
    private static final String CLI_COERCION_WARNING =
            "Python detected LC_CTYPE=C: LC_CTYPE coerced to C.UTF-8 (set another locale or "
                    + "PYTHONCOERCECLOCALE=0 to disable this locale coercion behavior).\n";

    /**
     * The line the reference prints when {@code PYTHONCOERCECLOCALE=warn} but the locale stayed C,
     * because {@code LC_ALL} pinned it or coercion was disabled.
     */
    private static final String LEGACY_LOCALE_WARNING =
            "Python runtime initialized with LC_CTYPE=C (a locale with default ASCII encoding), "
                    + "which may cause Unicode compatibility problems. Using C.UTF-8, C.utf8, or "
                    + "UTF-8 (if available) as alternative Unicode-compatible locales is "
                    + "recommended.\n";

    /**
     * What start-up resolved {@code LC_CTYPE} to, and the facts the three streams read off it.
     *
     * @param ctype the locale name after PEP 538's coercion, which is what {@code locale} sees too
     * @param coerced whether the process environment's {@code LC_CTYPE} is rewritten to {@code ctype}
     * @param ascii whether the locale encodes as ASCII, so the streams report {@code 'ascii'}
     * @param surrogateEscape whether stdin and stdout default to {@code surrogateescape}
     * @param warning the line stderr gets at start-up, or {@code null}
     */
    record Startup(String ctype, boolean coerced, boolean ascii, boolean surrogateEscape,
            String warning) {
    }

    /**
     * PEP 538's start-up locale query: {@code setlocale(LC_CTYPE, "")} as the reference performs it
     * once the launcher has rewritten the environment.
     *
     * <p>An empty variable counts as unset, {@code LC_ALL} wins over {@code LC_CTYPE} and
     * {@code LC_CTYPE} over {@code LANG}, and a name libc does not know falls back to {@code C}.
     * A C locale is coerced to {@code C.UTF-8} when {@code LC_ALL} is not pinning it and
     * {@code PYTHONCOERCECLOCALE} is not {@code 0}; the environment is rewritten so that
     * {@code os.environ} and child processes see the target, and {@code PYTHONCOERCECLOCALE=warn}
     * asks for the warning line. {@code -E} keeps the setting out of reach but leaves coercion on,
     * as in the reference.
     */
    static Startup startupLocale(boolean ignoreEnvironment) {
        String all = environmentText("LC_ALL");
        String ctype = environmentText("LC_CTYPE");
        String lang = environmentText("LANG");
        String setting = ignoreEnvironment ? null : environmentText("PYTHONCOERCECLOCALE");

        String effective;
        if (all != null) {
            effective = acceptedLocale(all) ? all : "C";
        } else {
            String candidate = ctype != null ? ctype : lang != null ? lang : "C";
            effective = acceptedLocale(candidate) ? candidate : "C";
        }

        boolean ascii = isC(effective);
        boolean coerced = false;
        String warning = null;
        if (all == null && ascii && !"0".equals(setting) && available().contains("C.UTF-8")) {
            effective = "C.UTF-8";
            coerced = true;
            ascii = false;
            if ("warn".equals(setting)) {
                warning = CLI_COERCION_WARNING;
            }
        } else if (ascii && "warn".equals(setting)) {
            warning = LEGACY_LOCALE_WARNING;
        }
        return new Startup(effective, coerced, ascii, ascii || isCoercionTarget(effective), warning);
    }

    /** One variable as text, or {@code null} when it is unset or empty. */
    private static String environmentText(String name) {
        String value = System.getenv(name);
        return value == null || value.isEmpty() ? null : value;
    }

    /**
     * Whether libc would land on this name instead of falling back to {@code C}.
     *
     * <p>The C names and the UTF-8 spellings need no table lookup — every C library has them — and
     * the remaining names are checked against {@code locale -a} exactly as {@code setlocale} does.
     */
    private static boolean acceptedLocale(String name) {
        if (isC(name) || isCoercionTarget(name)) {
            return true;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.contains("utf-8") || lower.contains("utf8")) {
            return true;
        }
        return supported(name, LC_CTYPE);
    }

    /**
     * Whether libc would accept {@code name} for {@code category} on this platform.
     *
     * <p>The rule is macOS libc's, non-ASCII quirks included: a name that {@code locale -a} lists is
     * accepted whatever its case ({@code EN_us.UTF-8} is {@code en_US.UTF-8}), a {@code C.} prefix is
     * accepted verbatim for every category but {@code LC_CTYPE} ({@code setlocale(LC_COLLATE,
     * "C.bogus")} succeeds in the reference, {@code setlocale(LC_CTYPE, "C.bogus")} does not), and
     * {@code LC_ALL} is held to the {@code LC_CTYPE} rule because setting every category includes it.
     * The reference answers the name it was given rather than the canonical spelling, which is why this
     * only decides acceptance.
     */
    private static boolean supported(String name, int category) {
        if (category != LC_ALL && category != LC_CTYPE && name.startsWith("C.")) {
            return true;
        }
        for (String known : available()) {
            if (known.equalsIgnoreCase(name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The names {@code setlocale} accepts: exactly what {@code locale -a} lists, the same list libc's
     * {@code setlocale} consults, plus the three names every C library has even when not installed.
     */
    private static Set<String> available() {
        synchronized (LOCK) {
            if (available != null) {
                return available;
            }
            Set<String> names = new LinkedHashSet<>();
            names.add("C");
            names.add("POSIX");
            names.add("C.UTF-8");
            for (String binary : new String[] {"/usr/bin/locale", "/bin/locale"}) {
                if (!Files.isExecutable(Path.of(binary))) {
                    continue;
                }
                try {
                    Process process = new ProcessBuilder(binary, "-a").start();
                    String listing = new String(
                            process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                    if (process.waitFor() == 0) {
                        for (String line : listing.split("\n")) {
                            String trimmed = line.trim();
                            if (!trimmed.isEmpty()) {
                                names.add(trimmed);
                            }
                        }
                        break;
                    }
                } catch (IOException | InterruptedException unavailable) {
                    if (unavailable instanceof InterruptedException) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
            available = names;
            return names;
        }
    }

    // --- getencoding and nl_langinfo -------------------------------------------------------------

    /** The codeset of the current {@code LC_CTYPE}, which is what {@code getencoding} reports. */
    private static String encoding() {
        String name = CURRENT[LC_CTYPE - 1];
        int dot = name.indexOf('.');
        if (dot >= 0) {
            String codeset = name.substring(dot + 1);
            int modifier = codeset.indexOf('@');
            return modifier < 0 ? codeset : codeset.substring(0, modifier);
        }
        return isC(name) ? "US-ASCII" : "utf-8";
    }

    private static PyObject nlLanginfo(PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("_locale.nl_langinfo()", kwNames);
        Arguments.exactlyOne("_locale.nl_langinfo()", args, kwNames);
        int key = Numbers.cInteger(args[0]);
        if (key < 0 || key >= C_LANGINFO.length) {
            throw Slots.valueError("unsupported langinfo constant");
        }
        if (key == CODESET) {
            synchronized (LOCK) {
                return PyStr.of(encoding());
            }
        }
        if (C_LANGINFO[key] == null) {
            throw Slots.valueError("unsupported langinfo constant");
        }
        return PyStr.of(C_LANGINFO[key]);
    }

    // --- localeconv ------------------------------------------------------------------------------

    /** The numeric and monetary parameters of the current categories, C values where unknown. */
    private static PyObject localeconv() {
        synchronized (LOCK) {
            boolean englishNumbers = isEnglish(CURRENT[LC_NUMERIC - 1]);
            boolean englishMoney = isEnglish(CURRENT[LC_MONETARY - 1]);
            PyDict conventions = PyDict.empty();
            // The reference's `fill_localeconv` writes the monetary half first and the numeric half
            // after it, and a dictionary keeps that order — so `repr(localeconv())` reads the same.
            if (englishMoney) {
                conventions.put(PyStr.interned("int_curr_symbol"), PyStr.interned("USD "));
                conventions.put(PyStr.interned("currency_symbol"), PyStr.interned("$"));
                conventions.put(PyStr.interned("mon_decimal_point"), PyStr.interned("."));
                conventions.put(PyStr.interned("mon_thousands_sep"), PyStr.interned(","));
                conventions.put(PyStr.interned("mon_grouping"), numbers(3, 0));
                conventions.put(PyStr.interned("positive_sign"), PyStr.interned(""));
                conventions.put(PyStr.interned("negative_sign"), PyStr.interned("-"));
                conventions.put(PyStr.interned("int_frac_digits"), PyInt.of(2));
                conventions.put(PyStr.interned("frac_digits"), PyInt.of(2));
                conventions.put(PyStr.interned("p_cs_precedes"), PyInt.of(1));
                conventions.put(PyStr.interned("p_sep_by_space"), PyInt.of(0));
                conventions.put(PyStr.interned("n_cs_precedes"), PyInt.of(1));
                conventions.put(PyStr.interned("n_sep_by_space"), PyInt.of(0));
                conventions.put(PyStr.interned("p_sign_posn"), PyInt.of(1));
                conventions.put(PyStr.interned("n_sign_posn"), PyInt.of(1));
            } else {
                conventions.put(PyStr.interned("int_curr_symbol"), PyStr.interned(""));
                conventions.put(PyStr.interned("currency_symbol"), PyStr.interned(""));
                conventions.put(PyStr.interned("mon_decimal_point"), PyStr.interned(""));
                conventions.put(PyStr.interned("mon_thousands_sep"), PyStr.interned(""));
                conventions.put(PyStr.interned("mon_grouping"), PyList.of());
                conventions.put(PyStr.interned("positive_sign"), PyStr.interned(""));
                conventions.put(PyStr.interned("negative_sign"), PyStr.interned(""));
                conventions.put(PyStr.interned("int_frac_digits"), PyInt.of(CHAR_MAX));
                conventions.put(PyStr.interned("frac_digits"), PyInt.of(CHAR_MAX));
                conventions.put(PyStr.interned("p_cs_precedes"), PyInt.of(CHAR_MAX));
                conventions.put(PyStr.interned("p_sep_by_space"), PyInt.of(CHAR_MAX));
                conventions.put(PyStr.interned("n_cs_precedes"), PyInt.of(CHAR_MAX));
                conventions.put(PyStr.interned("n_sep_by_space"), PyInt.of(CHAR_MAX));
                conventions.put(PyStr.interned("p_sign_posn"), PyInt.of(CHAR_MAX));
                conventions.put(PyStr.interned("n_sign_posn"), PyInt.of(CHAR_MAX));
            }
            if (englishNumbers) {
                conventions.put(PyStr.interned("decimal_point"), PyStr.interned("."));
                conventions.put(PyStr.interned("thousands_sep"), PyStr.interned(","));
                conventions.put(PyStr.interned("grouping"), numbers(3, 0));
            } else {
                conventions.put(PyStr.interned("decimal_point"), PyStr.interned("."));
                conventions.put(PyStr.interned("thousands_sep"), PyStr.interned(""));
                conventions.put(PyStr.interned("grouping"), PyList.of());
            }
            return conventions;
        }
    }

    private static PyList numbers(int... values) {
        PyObject[] items = new PyObject[values.length];
        for (int i = 0; i < values.length; i++) {
            items[i] = PyInt.of(values[i]);
        }
        return PyList.of(items);
    }

    /** Whether a locale name is one of the English locales whose tables this module carries. */
    private static boolean isEnglish(String name) {
        return name.equals("en") || name.startsWith("en_");
    }

    // --- strcoll and strxfrm ---------------------------------------------------------------------

    private static String text(PyObject value, int position, String function) {
        if (value instanceof PyStr text) {
            return text.getValue();
        }
        if (position > 0) {
            throw Slots.typeError(
                    "%s() argument %d must be str, not %s", function, position, Slots.argumentName(value));
        }
        throw Slots.typeError(
                "%s() argument must be str, not %s", function, Slots.argumentName(value));
    }

    private static int compare(String os1, String os2) {
        refuseNull(os1);
        refuseNull(os2);
        synchronized (LOCK) {
            String collate = CURRENT[LC_COLLATE - 1];
            if (isC(collate)) {
                // `wcscoll` under the C locale is a code-point comparison and answers the difference of
                // the first pair that differs, not merely its sign: `strcoll('', 'a')` is -97 and
                // `strcoll('A', 'a')` is -32. A string that runs out stands in as a zero code point.
                return compareCodePoints(os1, os2);
            }
            return Integer.signum(collator(collate).compare(os1, os2));
        }
    }

    private static int compareCodePoints(String os1, String os2) {
        int left = 0;
        int right = 0;
        while (left < os1.length() && right < os2.length()) {
            int a = os1.codePointAt(left);
            int b = os2.codePointAt(right);
            if (a != b) {
                return a - b;
            }
            left += Character.charCount(a);
            right += Character.charCount(b);
        }
        if (left < os1.length()) {
            return os1.codePointAt(left);
        }
        if (right < os2.length()) {
            return -os2.codePointAt(right);
        }
        return 0;
    }

    private static String transform(String string) {
        refuseNull(string);
        synchronized (LOCK) {
            String collate = CURRENT[LC_COLLATE - 1];
            if (isC(collate)) {
                return string;
            }
            byte[] key = collator(collate).getCollationKey(string).toByteArray();
            return new String(key, StandardCharsets.ISO_8859_1);
        }
    }

    private static void refuseNull(String string) {
        if (string.indexOf('\0') >= 0) {
            throw Slots.valueError("embedded null character");
        }
    }

    private static Collator collator(String name) {
        String base = name;
        int dot = base.indexOf('.');
        if (dot >= 0) {
            base = base.substring(0, dot);
        }
        int modifier = base.indexOf('@');
        if (modifier >= 0) {
            base = base.substring(0, modifier);
        }
        int underscore = base.indexOf('_');
        Locale locale = underscore > 0
                ? new Locale(base.substring(0, underscore), base.substring(underscore + 1))
                : new Locale(base);
        return Collator.getInstance(locale);
    }

    private static PyRaise error(String message) {
        return PyRaise.raise(ExceptionTypes.LOCALE_ERROR, message);
    }
}
