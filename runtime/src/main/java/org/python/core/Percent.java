package org.python.core;

import java.math.BigInteger;

/**
 * CPython's {@code %} formatting for {@code str}, the operator whose right operand can be a tuple,
 * a mapping or a single value.
 *
 * Three rules decide what a program sees, and all three are measured rather than guessed. The
 * argument is taken when the format string is parsed rather than when it is used, so
 * {@code "%y" % ()} is "not enough arguments" and {@code "%(a)x" % {}} is a {@code KeyError} about
 * {@code a} rather than a complaint about {@code x}. Only a tuple is taken apart positionally: a
 * list, a dict or an {@code int} is one argument however iterable it looks. And a key conversion
 * spends that argument, which is why {@code "%(a)s %s" % d} has nothing left for the {@code %s}
 * while {@code "%s %(a)s" % d} works.
 *
 * Width, precision and the index in "unsupported format character ... at index N" count code points,
 * as they do everywhere else in {@code str}; the presentation half of a numeric conversion is
 * {@link Formats}'s, since CPython's {@code %f} and {@code format(x, 'f')} are the same function.
 * A field wider than a Java {@code String} can hold is the one place the two runtimes can still be
 * told apart: CPython tries to allocate and fails with {@code MemoryError}, and so does this.
 */
final class Percent {

    /** The largest width CPython can hold in a {@code Py_ssize_t}. */
    private static final BigInteger SSIZE = BigInteger.valueOf(Long.MAX_VALUE);

    /** The largest precision CPython can hold in a C {@code int}. */
    private static final BigInteger INT = BigInteger.valueOf(Integer.MAX_VALUE);

    /**
     * One conversion: the flags between the {@code %} and its type character, the value it takes,
     * and the type character itself, which a message names when it cannot be served.
     */
    private static final class Field {

        PyObject value;
        boolean keyed;
        int width = -1;
        int precision = -1;
        boolean left;
        boolean zero;
        boolean plus;
        boolean space;
        boolean alt;
        char type;
    }

    private final String text;
    private final PyObject argument;
    private final PyObject[] positional;
    private final PyDict mapping;
    private final StringBuilder out;

    /** How many positional arguments have been taken. */
    private int at;

    /** Where the parse is, in UTF-16 units, and the code-point index that goes with it. */
    private int cursor;

    private int column;

    private Percent(String text, PyObject argument) {
        this.text = text;
        this.argument = argument;
        this.positional = argument instanceof PyTuple tuple
                ? tuple.elements()
                : new PyObject[] {argument};
        this.mapping = argument instanceof PyDict dict ? dict : null;
        this.out = new StringBuilder(text.length() + 16);
    }

    /** {@code template % argument}. */
    static PyObject format(PyStr template, PyObject argument) {
        String text = template.getValue();
        // `"%s" % text is text`: the reference's writer takes the operand itself whenever the whole
        // format is one unaltered string conversion and nothing was written before it.
        // The reference's fast path asks for an exact str, so a subclass that overrides `__str__`
        // still has that method called.
        if (argument instanceof PyStr value
                && value.getType() == PyType.STR
                && reuses(text, value)) {
            return value;
        }
        // `text % () is text`: with no conversion at all the writer takes the format itself, and an
        // empty tuple is the one non-subscriptable operand that leaves nothing over.
        if (text.indexOf('%') < 0
                && (subscriptable(argument)
                        || argument instanceof PyTuple tuple && tuple.elements().length == 0)) {
            return template;
        }
        return new Percent(text, argument).render();
    }

    /**
     * Whether a one-conversion template hands back its operand, which is CPython's {@code
     * unicode_format_arg_output} fast path: no sign or blank flag, a width the text already fills
     * and a precision it already satisfies. The template must also be that conversion alone, or the
     * literal text before it would have forced the writer to copy.
     */
    private static boolean reuses(String template, PyStr text) {
        if (!template.startsWith("%")) {
            return false;
        }
        int at = 1;
        while (at < template.length()) {
            char flag = template.charAt(at);
            if (flag == '+' || flag == ' ') {
                return false;
            }
            if ("-#0".indexOf(flag) < 0) {
                break;
            }
            at++;
        }
        int width = -1;
        int start = at;
        while (at < template.length() && Character.isDigit(template.charAt(at))) {
            at++;
        }
        if (at > start) {
            width = Integer.parseInt(template.substring(start, at));
        }
        int precision = -1;
        if (at < template.length() && template.charAt(at) == '.') {
            at++;
            int digits = at;
            while (at < template.length() && Character.isDigit(template.charAt(at))) {
                at++;
            }
            precision = at == digits ? 0 : Integer.parseInt(template.substring(digits, at));
        }
        if (at + 1 != template.length() || template.charAt(at) != 's') {
            return false;
        }
        int length = text.codePointLength();
        return (width < 0 || width <= length) && (precision < 0 || precision >= length);
    }

    private PyObject render() {
        int literal = 0;
        while (cursor < text.length()) {
            int code = text.codePointAt(cursor);
            if (code != '%') {
                cursor += Character.charCount(code);
                column++;
                continue;
            }
            out.append(text, literal, cursor);
            cursor++;
            column++;
            conversion();
            literal = cursor;
        }
        out.append(text, literal, text.length());
        if (at < positional.length && !subscriptable(argument)) {
            throw Slots.typeError("not all arguments converted during string formatting");
        }
        return PyStr.of(out.toString());
    }

    /**
     * Whether an argument left over at the end is forgiven. CPython keeps a subscriptable right
     * operand — a dict, a list, {@code bytes} or a range — in an iterator of its own and never
     * counts it, while a {@code str} is carved out of that rule so that {@code "abc" % "x"} still
     * reports the unused argument.
     */
    private static boolean subscriptable(PyObject value) {
        return value instanceof PyDict
                || value instanceof PyList
                || value instanceof PyBytes
                || value instanceof PyRange;
    }

    private void conversion() {
        if (take('%')) {
            out.append('%');
            return;
        }
        Field field = new Field();
        flags(field);
        int width = digits("width");
        if (width >= 0) {
            field.width = width;
        }
        if (take('.')) {
            int precision = take('*') ? star(true) : digits("precision");
            // A missing precision is zero, and a negative one from "*" is zero too.
            field.precision = precision < 0 ? 0 : precision;
        }
        // CPython ignores one printf length modifier here, after the precision; flags() must not
        // take it, because "%3ld" reaches it only once the width has been read.
        int modifier = peek();
        if (modifier == 'h' || modifier == 'l' || modifier == 'L') {
            skip();
        }
        int code = peek();
        // The format string is judged before an argument is taken, so `'%' % ()` is "incomplete
        // format" rather than a complaint about the missing argument.
        if (code < 0) {
            throw Slots.valueError("incomplete format");
        }
        skip();
        field.type = (char) code;
        if (!field.keyed) {
            field.value = next();
        }
        out.append(pad(convert(field), field, numeric(field.type)));
    }

    /** The flags, the mapping key and any {@code *} width, in the order they appear. */
    private void flags(Field field) {
        while (true) {
            int code = peek();
            if (code == '(') {
                skip();
                key(field);
                continue;
            }
            if (code == '*') {
                skip();
                int width = star(false);
                // A negative width from "*" is the left-align flag, which is how CPython spells it.
                field.left |= width < 0;
                field.width = Math.abs(width);
                continue;
            }
            boolean known = true;
            switch (code) {
                case '-' -> field.left = true;
                case '+' -> field.plus = true;
                case ' ' -> field.space = true;
                case '#' -> field.alt = true;
                case '0' -> field.zero = true;
                default -> known = false;
            }
            if (!known) {
                return;
            }
            skip();
        }
    }

    /**
     * The {@code %(name)} form. The key is the literal text up to the closing parenthesis — a
     * {@code %%} inside it stays two percent signs — and it is looked up here, before the rest of the
     * conversion has been read.
     */
    private void key(Field field) {
        if (mapping == null) {
            throw Slots.typeError("format requires a mapping");
        }
        // Parentheses balance, so `%((foo))s` reads the key `(foo)`.
        int depth = 1;
        int index = cursor;
        while (index < text.length() && depth > 0) {
            int ch = text.codePointAt(index);
            if (ch == ')') {
                depth--;
            } else if (ch == '(') {
                depth++;
            }
            index += Character.charCount(ch);
        }
        if (depth > 0) {
            throw Slots.valueError("incomplete format key");
        }
        String name = text.substring(cursor, index - 1);
        cursor = index;
        column += name.codePointCount(0, name.length()) + 1;
        PyStr key = PyStr.of(name);
        PyObject value = mapping.get(key);
        if (value == null) {
            throw Slots.keyError(key);
        }
        field.value = value;
        field.keyed = true;
        // A mapping conversion leaves nothing for a positional one, which is CPython's order.
        at = positional.length;
    }

    /**
     * A {@code *} width or precision, which CPython reads from the argument list before the value
     * itself. Each half refuses a number it cannot store in its own C type, and only a width is
     * allowed to be negative.
     */
    private int star(boolean precision) {
        BigInteger value = Numbers.asInteger(next());
        if (value == null) {
            throw Slots.typeError("* wants int");
        }
        BigInteger size = value.abs();
        if (precision ? size.compareTo(INT) > 0 : size.compareTo(SSIZE) > 0) {
            throw Slots.overflowError(precision
                    ? "Python int too large to convert to C int"
                    : "Python int too large to convert to C ssize_t");
        }
        if (size.compareTo(INT) > 0) {
            // A field wider than a Java String: CPython asks for the memory and is refused.
            throw PyRaise.raise(ExceptionTypes.MEMORY_ERROR, "");
        }
        return value.signum() < 0 ? -size.intValue() : size.intValue();
    }

    /** The value this conversion takes, or the one a {@code %(name)} key already fetched. */
    private PyObject next() {
        if (at >= positional.length) {
            throw Slots.typeError("not enough arguments for format string");
        }
        return positional[at++];
    }

    private String convert(Field field) {
        PyObject value = field.value;
        return switch (field.type) {
            case 's' -> truncate(Slots.str(value), field.precision);
            case 'r' -> truncate(Slots.repr(value), field.precision);
            case 'a' -> truncate(ascii(Slots.repr(value)), field.precision);
            case 'c' -> character(value);
            case 'd', 'i', 'u', 'o', 'x', 'X', 'e', 'E', 'f', 'F', 'g', 'G' -> number(field, value);
            default -> throw Slots.valueError(
                    "unsupported format character '%s' (0x%x) at index %d",
                    new String(Character.toChars(field.type)),
                    (int) field.type,
                    column - 1);
        };
    }

    /** Whether the {@code 0} flag pads this conversion's field, which only a number accepts. */
    private static boolean numeric(char type) {
        return "diuoxXfFeEgGG".indexOf(type) >= 0;
    }

    /**
     * A numeric conversion, asked of {@link Formats} with the presentation flags and nothing else:
     * the width belongs to {@link #pad}, which counts code points where {@code Formats} counts
     * UTF-16 units.
     *
     * <p>Two converters, and only one of them rewords what it gets. The six integer siblings of
     * {@code %d} are {@code mainformatlong}, whose {@code wrongtype} label replaces a
     * {@code TypeError} with the format's own complaint about what arrived; the six float siblings of
     * {@code %f} are {@code formatfloat}, which is {@code PyFloat_AsDouble} and passes every error on
     * unchanged — so {@code '%f' % Bad()} is {@code must be real number, not Bad} in the converter's own
     * words, and {@code '%f' % FloatRaised()} is the {@code ValueError} raised inside the method.
     */
    private String number(Field field, PyObject value) {
        char type = field.type;
        PyObject converted;
        if ("diuoxX".indexOf(type) >= 0) {
            converted = PyInt.of(counted(field, value));
        } else {
            Double real = Numbers.floatOf(value);
            if (real == null) {
                throw Slots.typeError("must be real number, not %s", value.getType().name());
            }
            converted = PyFloat.of(real);
        }
        // Integer precision is the smallest number of digits to write: `'%.5d' % 1` is `'00001'`,
        // `'%.3d' % 1234` keeps all four, and `'%.0d' % 0` still writes one digit. Only the six
        // float siblings pass the precision to the mini-language.
        boolean integral = "diuoxX".indexOf(type) >= 0;
        String spec = (field.plus ? "+" : "")
                + (field.alt ? "#" : "")
                + (field.precision >= 0 && !integral ? "." + field.precision : "")
                + (type == 'i' || type == 'u' ? "d" : String.valueOf(type));
        String body = Formats.apply(converted, spec);
        if (integral && field.precision > 0) {
            body = integerPrecision(body, field.precision);
        }
        if (field.alt && "fFeEgG".indexOf(type) >= 0) {
            body = forcedPoint(body);
        }
        // The space flag is not the mini-language's, which reads a leading space as an alignment.
        if (field.space && !field.plus && !body.startsWith("-")) {
            body = " " + body;
        }
        return body;
    }

    /**
     * {@code mainformatlong}'s conversion half: the integer a value is once the slot its type files has
     * been asked.
     *
     * <p>Three steps in CPython's order. A value that files none of the three numeric slots is refused by
     * the format before any conversion is tried, which is why {@code '%d' % '12'} is about a real number
     * being required and not about the digits a {@code str} holds. {@code %o}, {@code %x} and {@code %X}
     * then want an index and nothing else — {@code '%x' % 2.7} refuses although {@code '%d' % 2.7} is
     * two — while the three decimal siblings read {@code PyNumber_Long}, which is where an
     * {@code __int__} is asked and a float truncated toward zero.
     *
     * <p>What either conversion raises is reworded only when it is a {@code TypeError}, which is the whole
     * difference between {@code '%d' % IntRaised()} being the {@code ValueError} from inside the method
     * and {@code '%d' % IntBad()} — an {@code __int__} that answers with a str — being the format's own
     * refusal, the same sentence as the class that files nothing at all.
     */
    private static BigInteger counted(Field field, PyObject value) {
        char type = field.type;
        if (!Numbers.isNumber(value)) {
            throw wrongType(type, value);
        }
        BigInteger count = Numbers.asInteger(value);
        if (count != null) {
            return count;
        }
        boolean integral = "xXo".indexOf(type) >= 0;
        if (integral ? !Numbers.isIndex(value) : !Numbers.hasLongForm(value)) {
            throw wrongType(type, value);
        }
        try {
            return integral ? Numbers.asIndex(value) : Numbers.longOf(value);
        } catch (PyRaise refusal) {
            if (!refusal.value().exceptionType().matches(ExceptionTypes.TYPE_ERROR)) {
                throw refusal;
            }
            throw wrongType(type, value);
        }
    }

    /** The refusal CPython's {@code wrongtype} label writes for the conversion character {@code type}. */
    private static PyRaise wrongType(char type, PyObject value) {
        return Slots.typeError(
                "xXo".indexOf(type) >= 0
                        ? "%%%s format: an integer is required, not %s"
                        : "%%%s format: a real number is required, not %s",
                type,
                value.getType().name());
    }

    /**
     * CPython's alternate form for a float: a decimal separator that survives when the digits have
     * none, {@code "%#.1g"} being {@code '1.'} where Java's own alternate flag is not accepted.
     */
    private static String forcedPoint(String body) {
        // `PyOS_double_to_string`'s ALT flag marks a digit run with a point; an infinity or a NaN has
        // no digit run, and `'%#e' % INF` is "inf" rather than "inf.".
        String unsigned = body.startsWith("-") || body.startsWith("+")
                ? body.substring(1)
                : body;
        if (unsigned.regionMatches(true, 0, "inf", 0, 3)
                || unsigned.regionMatches(true, 0, "nan", 0, 3)) {
            return body;
        }
        if (body.indexOf('.') >= 0) {
            return body;
        }
        int exponent = body.indexOf('e');
        if (exponent < 0) {
            exponent = body.indexOf('E');
        }
        return exponent < 0
                ? body + "."
                : body.substring(0, exponent) + "." + body.substring(exponent);
    }

    /**
     * {@code %c}: a code point given as an integer, or as a one-character string.
     *
     * <p>The number is read with {@code PyLong_AsLongAndOverflow}, which asks {@code __index__} of
     * anything that is not already an int — so {@code "%c" % Index()} is {@code '\x02'} — and the
     * {@code TypeError} that conversion raises is replaced by the format's own complaint about what
     * arrived. An error the method itself raises is not, which is why {@code "%c" % Raised()} is the
     * {@code ValueError} from inside it. A number that overflows the read is not a refusal of the
     * conversion but of the range, so {@code %c} of {@code 2 ** 70} is the same {@code OverflowError}
     * as a code point past the planes.
     */
    private static String character(PyObject value) {
        if (value instanceof PyStr text) {
            if (text.codePointLength() != 1) {
                throw Slots.typeError(
                        "%%c requires an int or a unicode character, not a string of length %d",
                        text.codePointLength());
            }
            return text.getValue();
        }
        BigInteger code;
        try {
            code = Numbers.asIndex(value);
        } catch (PyRaise refusal) {
            if (!refusal.value().exceptionType().matches(ExceptionTypes.TYPE_ERROR)) {
                throw refusal;
            }
            throw Slots.typeError(
                    "%%c requires an int or a unicode character, not %s",
                    // The reference spells this one with `%T`, the fully-qualified type name.
                    value.getType() instanceof PyClass klass
                            ? klass.fullyQualifiedName()
                            : value.getType().filedName());
        }
        if (code.signum() < 0
                || !Numbers.fitsInt(code)
                || code.intValue() >= 0x110000) {
            throw Slots.overflowError("%%c arg not in range(0x110000)");
        }
        return new String(Character.toChars(code.intValue()));
    }

    /**
     * {@code ascii()}: what {@code %a} and {@code !a} print — a {@code repr} with the printable
     * non-ASCII code points escaped as well. A surrogate is already escaped by {@code repr} and is
     * left alone, because Python writes it as a backslash-u-d-XXX escape, not as a {@code \U} one.
     */
    static String ascii(String repr) {
        StringBuilder out = new StringBuilder(repr.length());
        for (int i = 0; i < repr.length(); ) {
            int code = repr.codePointAt(i);
            int next = i + Character.charCount(code);
            if (code > 0x7e && !Character.isSurrogate((char) code)) {
                out.append(code < 0x100 ? "\\x" : code < 0x10000 ? "\\u" : "\\U")
                        .append(hex(code, code < 0x100 ? 2 : code < 0x10000 ? 4 : 8));
            } else {
                out.append(repr, i, next);
            }
            i = next;
        }
        return out.toString();
    }

    private static String hex(int code, int digits) {
        String value = Integer.toHexString(code);
        return value.length() >= digits ? value : "0".repeat(digits - value.length()) + value;
    }

    /** A field narrower than the precision it was given, cut at a code-point boundary. */
    private static String truncate(String body, int precision) {
        if (precision < 0) {
            return body;
        }
        int keep = Math.min(precision, body.codePointCount(0, body.length()));
        return body.substring(0, body.offsetByCodePoints(0, keep));
    }

    /**
     * {@code mainformatlong}'s precision: zeroes inserted between the sign or base prefix and the
     * digits, never between the digits themselves.
     */
    private static String integerPrecision(String body, int precision) {
        int head = body.startsWith("-") || body.startsWith("+") ? 1 : 0;
        String rest = body.substring(head);
        if (rest.startsWith("0x") || rest.startsWith("0X") || rest.startsWith("0o")) {
            head += 2;
        }
        String digits = body.substring(head);
        if (digits.length() >= precision) {
            return body;
        }
        return body.substring(0, head) + "0".repeat(precision - digits.length()) + digits;
    }

    /**
     * Padding to the field width. Only a numeric conversion takes the {@code 0} flag, and it pads
     * after a leading sign — which is why {@code "%05d" % -42} is {@code '-0042'} and
     * {@code "%05s" % 'a'} is four spaces.
     */
    private static String pad(String body, Field field, boolean numeric) {
        if (field.width < 0) {
            return body;
        }
        int missing = field.width - body.codePointCount(0, body.length());
        if (missing <= 0) {
            return body;
        }
        if (field.left) {
            return body + " ".repeat(missing);
        }
        if (field.zero && numeric) {
            // The zeroes go between a base prefix and the digits, as the alternate form writes
            // `%#027x` of 1375488932362216742658885 as `0x00001234567890abcdef12345`.
            int glued = body.isEmpty() || "+- ".indexOf(body.charAt(0)) < 0 ? 0 : 1;
            if (body.length() >= glued + 2 && body.charAt(glued) == '0'
                    && "xXob".indexOf(body.charAt(glued + 1)) >= 0) {
                glued += 2;
            }
            return body.substring(0, glued) + "0".repeat(missing) + body.substring(glued);
        }
        return " ".repeat(missing) + body;
    }

    private int peek() {
        return cursor < text.length() ? text.codePointAt(cursor) : -1;
    }

    private boolean take(char expected) {
        if (cursor < text.length() && text.charAt(cursor) == expected) {
            skip();
            return true;
        }
        return false;
    }

    private void skip() {
        cursor += Character.charCount(text.codePointAt(cursor));
        column++;
    }

    /**
     * A run of decimal digits, or -1 when there is none. {@code what} names the thing being counted,
     * because CPython says {@code width too big} and {@code precision too big} rather than one
     * generic overflow for a number of digits no {@code Py_ssize_t} can hold.
     */
    private int digits(String what) {
        long value = 0;
        int start = cursor;
        boolean tooBig = false;
        while (cursor < text.length() && Character.isDigit(text.charAt(cursor))) {
            int digit = text.charAt(cursor) - '0';
            tooBig |= value > (Long.MAX_VALUE - digit) / 10;
            value = value * 10 + digit;
            cursor++;
        }
        if (cursor == start) {
            return -1;
        }
        // Digits are ASCII, so the UTF-16 and code-point distances are the same.
        column += cursor - start;
        if (tooBig) {
            throw Slots.valueError("%s too big", what);
        }
        if (value > Integer.MAX_VALUE) {
            throw PyRaise.raise(ExceptionTypes.MEMORY_ERROR, "");
        }
        return (int) value;
    }
}
