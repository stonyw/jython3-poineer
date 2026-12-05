package org.python.core;

import java.util.Arrays;

/**
 * Argument-count checking for native methods, in CPython's words.
 *
 * The two families of message are not interchangeable and both appear in CPython's own tests. A method
 * declared with the modern vectorcall signature says {@code str.upper() takes no arguments (1 given)},
 * naming itself qualified, and counts a keyword among its arguments: {@code pow(2, 3, 5, mod=7)} is
 * "takes at most 3 arguments (4 given)". A method still using the legacy
 * {@code _PyArg_UnpackStack} says {@code getattr expected at least 2 arguments, got 1}, naming itself
 * bare and counting only what arrived positionally — {@code min(default=0, key=None)} has no argument
 * at all in that sense. Which family a method belongs to is a property of CPython's source, so each
 * helper here takes the name in the form its family prints and reads the count its family uses.
 *
 * Argument lists follow CPython's vectorcall layout, which {@link PyFunction} also relies on: the
 * keyword values are the trailing entries of {@code args}, so a call gave {@code args.length}
 * arguments altogether and only the prefix {@link #positional} gave them positionally.
 */
final class Arguments {

    private Arguments() {
    }

    /** A method that takes nothing: {@code upper()}, {@code bit_length()}, {@code is_integer()}. */
    static void none(String qualified, PyObject[] args, String[] kwNames) {
        if (kwNames != null) {
            throw Slots.typeError("%s takes no keyword arguments", qualified);
        }
        if (args.length != 0) {
            throw Slots.typeError("%s takes no arguments (%d given)", qualified, args.length);
        }
    }

    /** A METH_O method: exactly one argument, and the message counts what arrived. */
    static void exactlyOne(String qualified, PyObject[] args, String[] kwNames) {
        if (kwNames != null) {
            throw Slots.typeError("%s takes no keyword arguments", qualified);
        }
        if (args.length != 1) {
            throw Slots.typeError("%s takes exactly one argument (%d given)", qualified, args.length);
        }
    }

    /** The bare-named legacy form, which counts only what arrived positionally. */
    static void atLeast(String plain, PyObject[] args, String[] kwNames, int wanted) {
        unpack(plain, args, kwNames, wanted, Integer.MAX_VALUE);
    }

    static void atMost(String plain, PyObject[] args, String[] kwNames, int limit) {
        unpack(plain, args, kwNames, 0, limit);
    }

    /** Both bounds at once, which is what most of the legacy methods actually declare. */
    static void between(String plain, PyObject[] args, String[] kwNames, int wanted, int limit) {
        unpack(plain, args, kwNames, wanted, limit);
    }

    /** A legacy method taking exactly {@code wanted} arguments: {@code insert expected 2 arguments, got 1}. */
    static void exactly(String plain, PyObject[] args, String[] kwNames, int wanted) {
        unpack(plain, args, kwNames, wanted, wanted);
    }

    /**
     * {@code _PyArg_CheckPositional} over a parameter list that cannot be named at all.
     *
     * <p>A keyword fills nothing here, so {@code FileIO.write(data=b'x')} is counted as no arguments at all
     * and answers the too-few sentence — and the too-few sentence of a method whose minimum is its maximum
     * says {@code exactly}: {@code write() takes exactly 1 positional argument (0 given)}. The too-many
     * half keeps the ordinary qualifier and drops the word {@code positional}, because a count that
     * overshoots is about the arguments, not about how they arrived: {@code write(b'a', b'b')} is
     * {@code write() takes at most 1 argument (2 given)}.
     */
    static void onlyPositional(String name, PyObject[] args, String[] kwNames, int wanted) {
        int given = positional(args, kwNames);
        if (given > wanted) {
            throw Slots.typeError(
                    "%s() takes at most %d argument%s (%d given)", name, wanted, plural(wanted), given);
        }
        if (given < wanted) {
            throw Slots.typeError(
                    "%s() takes exactly %d positional argument%s (%d given)",
                    name, wanted, plural(wanted), given);
        }
    }

    /**
     * {@code _PyArg_UnpackStack}'s three messages, chosen by how the method declares itself.
     *
     * A method with one bound says "at most" or "at least"; a method whose minimum is its maximum
     * drops the qualifier and names that one number whichever way the call went wrong — which is why
     * {@code hasattr(1)} and {@code hasattr(1, 2, 3)} both say {@code expected 2 arguments}.
     */
    private static void unpack(
            String plain, PyObject[] args, String[] kwNames, int wanted, int limit) {
        int given = positional(args, kwNames);
        if (given >= wanted && given <= limit) {
            return;
        }
        if (wanted == limit) {
            throw Slots.typeError(
                    "%s expected %d argument%s, got %d", plain, wanted, plural(wanted), given);
        }
        if (given > limit) {
            throw Slots.typeError(
                    "%s expected at most %d argument%s, got %d", plain, limit, plural(limit), given);
        }
        throw Slots.typeError(
                "%s expected at least %d argument%s, got %d", plain, wanted, plural(wanted), given);
    }

    private static String plural(int count) {
        return count == 1 ? "" : "s";
    }

    /**
     * {@code expected 1 argument, got 0}: the one unpacking with no method to name.
     *
     * <p>{@code member_descriptor.__delete__} counts its arguments this way because CPython hands its
     * {@code PyArg_UnpackTuple} no name at all, while {@code __set__} beside it does name itself — the
     * two halves of one {@code tp_descr_set} disagree about who was asked.
     */
    static void exactlyUnnamed(PyObject[] args, int wanted) {
        if (args.length != wanted) {
            throw Slots.typeError(
                    "expected %d argument%s, got %d", wanted, plural(wanted), args.length);
        }
    }

    /**
     * The keyword refusal of a descriptor's own wrapper: {@code wrapper __set__() takes no keyword
     * arguments}.
     *
     * <p>Worded differently from {@link #noKeywords} because the sentence is assembled by the wrapper
     * rather than by the method, and it says {@code wrapper} where a vectorcall method says nothing.
     */
    static void noWrapperKeywords(String plain, String[] kwNames) {
        if (kwNames != null) {
            throw Slots.typeError("wrapper %s() takes no keyword arguments", plain);
        }
    }

    /**
     * Parameters that may also be given by keyword, laid out in positional order.
     *
     * @param defaults the trailing defaults, right-aligned against {@code names} as Python's are
     */
    static PyObject[] fill(
            String qualified,
            PyObject[] args,
            String[] kwNames,
            String[] names,
            PyObject[] defaults) {
        PyObject[] values = new PyObject[names.length];
        for (int i = 0; i < values.length; i++) {
            int fromEnd = values.length - 1 - i;
            values[i] = fromEnd < defaults.length ? defaults[defaults.length - 1 - fromEnd] : null;
        }
        int positional = positional(args, kwNames);
        for (int i = 0; i < positional; i++) {
            values[i] = args[i];
        }
        if (kwNames == null) {
            return values;
        }
        for (int i = 0; i < kwNames.length; i++) {
            int at = position(names, kwNames[i]);
            if (at < 0) {
                throw unexpectedKeyword(qualified, kwNames[i], names);
            }
            if (at < positional) {
                throw Slots.typeError(
                        "%s() got multiple values for argument '%s'", qualified, kwNames[i]);
            }
            values[at] = args[positional + i];
        }
        return values;
    }

    /**
     * The keyword-taking methods laid out in parameter order, with CPython's four refusals in its
     * order: too few positional, too many of anything, a name used twice, and a name it does not
     * have. {@code args} carries the keyword values after the positional ones, which is why the
     * positional count is the total less the number of names.
     *
     * <p>{@link #fill} cannot be used for this: its keyword values sit at the end of the same array
     * it indexes from the front, and it says {@code got multiple values} where 3.14 says
     * {@code given by name ('sep') and position (1)} — the wording both {@code str.split} and
     * {@code bytes.split} were measured with.
     */
    static PyObject[] parameters(
            String name,
            PyObject[] args,
            String[] kwNames,
            String[] names,
            PyObject[] defaults,
            int required) {
        int keywords = kwNames == null ? 0 : kwNames.length;
        int positional = positional(args, kwNames);
        if (positional < required) {
            // One is singular: `translate() takes at least 1 positional argument (0 given)`, which is
            // CPython's `(num_required < 2 ? "" : "s")` and the reason the message is built per count.
            throw Slots.typeError(
                    "%s() takes at least %d positional argument%s (%d given)",
                    name, required, required == 1 ? "" : "s", positional);
        }
        if (args.length > names.length) {
            throw Slots.typeError(
                    "%s() takes at most %d %sargument%s (%d given)",
                    name,
                    names.length,
                    keywords > 0 && positional == 0 ? "keyword " : "",
                    names.length == 1 ? "" : "s",
                    args.length);
        }
        PyObject[] values = new PyObject[names.length];
        for (int i = 0; i < values.length; i++) {
            int fromEnd = values.length - 1 - i;
            values[i] = fromEnd < defaults.length ? defaults[defaults.length - 1 - fromEnd] : null;
        }
        System.arraycopy(args, 0, values, 0, positional);
        for (int i = 0; i < keywords; i++) {
            int at = position(names, kwNames[i]);
            if (at < 0) {
                throw unexpectedKeyword(name, kwNames[i], names);
            }
            if (at < positional) {
                // CPython counts the receiver as position zero, so `split(" ", sep=...)` is position 1.
                throw Slots.typeError(
                        "argument for %s() given by name ('%s') and position (%d)",
                        name, kwNames[i], at + 1);
            }
            values[at] = args[positional + i];
        }
        return values;
    }

    /**
     * {@code _PyArg_UnpackKeywords}: a clinic-parsed method's arity and keyword questions, every one of
     * them answered before a converter has looked at a value.
     *
     * <p>Two bounds and the names drive the four refusals: {@code minPositional} how many parameters a
     * call has to fill by position, {@code maxPositional} how many it may, and {@code names} how many
     * there are altogether. A call that gives more than that last number is refused by the count of
     * everything it gave — {@code to_bytes(1, "big", 2, 3)} is four arguments and the message says four —
     * while one with room in the names but not in the position bound is refused by that bound, because a
     * parameter it has room for was only reached the wrong way. {@code keyword} joins the first of the two
     * when nothing arrived positionally, which is CPython's guard against the wrong sentence for a call
     * that named all four of its arguments.
     *
     * <p>A name missing from a required position is complained about before a name nobody has, because
     * the copy loop runs first and the leftover scan runs after it: {@code from_bytes(byte="x")} is about
     * the {@code bytes} that never arrived, not about the name that was.
     *
     * @param names the parser's keyword tuple, in parameter order
     * @return one slot per name, null where the call left that parameter out for its default to fill
     */
    static PyObject[] unpackKeywords(
            String name,
            PyObject[] args,
            String[] kwNames,
            String[] names,
            int minPositional,
            int maxPositional) {
        int keywords = kwNames == null ? 0 : kwNames.length;
        int positional = positional(args, kwNames);
        // parser->pos: the parameters a call may not reach by keyword, and so the ones the copy loop
        // starts after rather than filling with a name nobody can write.
        int posonly = 0;
        while (posonly < names.length && names[posonly].isEmpty()) {
            posonly++;
        }
        if (keywords == 0 && minPositional <= positional && positional <= maxPositional) {
            // CPython's fast path hands the caller `args` itself; the extra slots are its defaults.
            return Arrays.copyOf(args, names.length);
        }
        if (positional + keywords > names.length) {
            throw Slots.typeError(
                    "%s() takes at most %d %sargument%s (%d given)",
                    name,
                    names.length,
                    positional == 0 ? "keyword " : "",
                    names.length == 1 ? "" : "s",
                    positional + keywords);
        }
        if (positional > maxPositional) {
            if (maxPositional == 0) {
                throw Slots.typeError("%s() takes no positional arguments", name);
            }
            throw Slots.typeError(
                    "%s() takes %s %d positional argument%s (%d given)",
                    name,
                    minPositional < maxPositional ? "at most" : "exactly",
                    maxPositional,
                    maxPositional == 1 ? "" : "s",
                    positional);
        }
        int minposonly = Math.min(posonly, minPositional);
        if (positional < minposonly) {
            throw Slots.typeError(
                    "%s() takes %s %d positional argument%s (%d given)",
                    name,
                    minposonly < maxPositional ? "at least" : "exactly",
                    minposonly,
                    minposonly == 1 ? "" : "s",
                    positional);
        }
        PyObject[] values = new PyObject[names.length];
        System.arraycopy(args, 0, values, 0, positional);
        int left = keywords;
        for (int i = Math.max(positional, posonly); i < values.length; i++) {
            values[i] = left == 0 ? null : behind(args, positional, kwNames, names[i]);
            if (values[i] != null) {
                left--;
            } else if (i < minPositional) {
                throw Slots.typeError(
                        "%s() missing required argument '%s' (pos %d)", name, names[i], i + 1);
            }
        }
        if (left > 0) {
            // The receiver counts as position zero here too, so `f(x, sep=y)` is position one.
            for (int i = 0; i < positional; i++) {
                if (behind(args, positional, kwNames, names[i]) != null) {
                    throw Slots.typeError(
                            "argument for %s() given by name ('%s') and position (%d)",
                            name, names[i], i + 1);
                }
            }
            unexpected(name, args, positional, kwNames, names);
        }
        return values;
    }

    /**
     * {@code PyArg_ParseTupleAndKeywords} over an <em>empty</em> tuple and a {@code |$OO} table: the
     * keyword-only parse the three exception initialisers that name their fields use.
     *
     * <p>CPython hands the parser a tuple it has just made empty, so a positional is not among the
     * arguments the table counts and cannot be refused by it: {@code AttributeError('a', 1, name='n')}
     * binds, and the sentence that says {@code takes at most 2 keyword arguments (3 given)} counts only the
     * names. That is what {@link #unpackKeywords} with no room for a positional answers, and each of its
     * slots is the value the call named or null — which an exception field reads as {@code None} but does
     * not treat as {@code None}, because {@code Py_XSETREF} stores the pointer the parser left.
     */
    static PyObject[] keywordOnly(
            String name, PyObject[] args, String[] kwNames, String[] names) {
        return unpackKeywords(
                name,
                Arrays.copyOfRange(args, positional(args, kwNames), args.length),
                kwNames,
                names,
                0,
                0);
    }

    /**
     * {@code PyArg_ParseTuple} over a format with no name after the colon: the arity refusals {@code
     * SyntaxError_init} and the three Unicode initialisers answer with.
     *
     * <p>The function is called {@code function} because {@code seterror} has nothing better to call it —
     * the format string named no function and the C code never hands one over — and it is written without
     * the parentheses a named one gets. Which bound the sentence quotes is the one the call broke: a short
     * call names the minimum, a long call the maximum, and a format with no optional half says {@code
     * exactly} whichever way it went. Only positionals count, because the tuple being parsed has no names in
     * it: {@code UnicodeEncodeError(encoding='utf-8')} is refused by {@code BaseException_init} long before
     * this parser sees anything.
     */
    static void parsed(int given, int required, int allowed) {
        if (given >= required && given <= allowed) {
            return;
        }
        int bound = given < required ? required : allowed;
        throw Slots.typeError(
                "function takes %s %d argument%s (%d given)",
                required == allowed ? "exactly" : given < required ? "at least" : "at most",
                bound,
                bound == 1 ? "" : "s",
                given);
    }

    /**
     * The {@code 'U'} converter, naming the position of the argument it cannot take.
     *
     * <p>Nothing quotes the type that arrived: this is {@code converterr}'s sentence, {@code argument 1 must
     * be str, not bytes}, and not the buffer protocol's {@code a bytes-like object is required, not 'str'}
     * beside it. A subclass of {@code str} passes, as {@code PyUnicode_Check} lets it, and {@code None} is
     * named as {@code None} rather than as its type, which is the rule {@code converterr} writes at every
     * one of its three sites.
     */
    static PyObject text(int at, PyObject value) {
        if (!(value instanceof PyStr)) {
            throw Slots.typeError("argument %d must be str, not %s", at, Slots.argumentName(value));
        }
        return value;
    }

    /** {@code find_keyword}: the value stacked behind that name, or null when the call gave none. */
    private static PyObject behind(PyObject[] args, int positional, String[] kwNames, String name) {
        for (int i = 0; i < kwNames.length; i++) {
            if (kwNames[i].equals(name)) {
                return args[positional + i];
            }
        }
        return null;
    }

    /**
     * {@code error_unexpected_keyword_arg}: the first name the parameters do not have, with the nearest
     * one they do.
     *
     * <p>The candidate list is the parameters in their own order and nothing else, and the sentence is
     * joined with a period rather than the colon {@code AttributeError} uses. A leftover name that every
     * parameter has is the case CPython says it does not bother to work out.
     *
     * <p>Only the names the parser can match are candidates: {@code new_kwtuple} copies the tuple from the
     * first parameter a call may reach by keyword onwards, so a positional-only parameter — whose slot in
     * the list is an empty string — never appears in the suggestion. That is why {@code int(x=1)} says
     * nothing about {@code ''} while a method whose parameters all have names offers a neighbour.
     */
    private static void unexpected(
            String name, PyObject[] args, int positional, String[] kwNames, String[] names) {
        for (String keyword : kwNames) {
            if (position(names, keyword) < 0) {
                throw unexpectedKeyword(name, keyword, names);
            }
        }
        throw Slots.typeError("invalid keyword argument for %s()", name);
    }

    /**
     * {@code error_unexpected_keyword_arg}'s sentence: the leftover name, and the parameter nearest it.
     *
     * <p>{@code _Py_CalculateSuggestions} chooses among the parameters in their own order and refuses a
     * positional-only slot, which is an empty string rather than a name. CPython writes
     * {@code '. Did you mean '...'?'} after a full stop, not the colon {@code AttributeError} uses.
     */
    private static PyRaise unexpectedKeyword(String qualified, String keyword, String[] names) {
        java.util.List<String> parameters = new java.util.ArrayList<>();
        for (String parameter : names) {
            if (!parameter.isEmpty()) {
                parameters.add(parameter);
            }
        }
        String guess = Suggestions.closest(parameters, keyword);
        if (guess == null) {
            return Slots.typeError(
                    "%s() got an unexpected keyword argument '%s'", qualified, keyword);
        }
        return Slots.typeError(
                "%s() got an unexpected keyword argument '%s'. Did you mean '%s'?",
                qualified, keyword, guess);
    }

    /** A positional-only signature: {@code getattr() takes no keyword arguments}. */
    static void noKeywords(String qualified, String[] kwNames) {
        if (kwNames != null) {
            throw Slots.typeError("%s takes no keyword arguments", qualified);
        }
    }

    /** {@code pow() takes at most 3 arguments (4 given)}, which counts keywords as arguments. */
    static void atMostQualified(String qualified, PyObject[] args, String[] kwNames, int limit) {
        if (count(args, kwNames) > limit) {
            throw Slots.typeError(
                    "%s() takes at most %d argument%s (%d given)",
                    qualified, limit, limit == 1 ? "" : "s", count(args, kwNames));
        }
    }

    /** {@code sum() takes at least 1 positional argument (0 given)}, which does not. */
    static void positionalAtLeast(String qualified, PyObject[] args, String[] kwNames, int wanted) {
        int given = positional(args, kwNames);
        if (given < wanted) {
            throw Slots.typeError(
                    "%s() takes at least %d positional argument%s (%d given)",
                    qualified, wanted, wanted == 1 ? "" : "s", given);
        }
    }

    /** {@code pow() missing required argument 'exp' (pos 2)}, for a named parameter with no default. */
    static void required(String qualified, String[] names, PyObject[] values, int index) {
        if (values[index] == null) {
            throw Slots.typeError(
                    "%s() missing required argument '%s' (pos %d)",
                    qualified, names[index], index + 1);
        }
    }

    /**
     * {@code 'x' is an invalid keyword argument for enumerate()}, which is a third family again.
     *
     * Only the few builtins written against {@code PyArg_ParseTupleAndKeywords} say it this way; the
     * rest use {@link #fill}'s complaint.
     */
    static void rejectKeywords(String plain, String[] kwNames, String[] names) {
        if (kwNames == null) {
            return;
        }
        for (String keyword : kwNames) {
            if (position(names, keyword) < 0) {
                throw Slots.typeError(
                        "'%s' is an invalid keyword argument for %s()", keyword, plain);
            }
        }
    }

    private static int position(String[] names, String keyword) {
        for (int i = 0; i < names.length; i++) {
            if (names[i].equals(keyword)) {
                return i;
            }
        }
        return -1;
    }

    /** How many arguments the call site pushed, keyword values included. */
    static int count(PyObject[] args, String[] kwNames) {
        return args.length;
    }

    /** How many of them arrived positionally, which is the prefix {@link #fill} reads first. */
    static int positional(PyObject[] args, String[] kwNames) {
        return args.length - (kwNames == null ? 0 : kwNames.length);
    }

    /**
     * The arguments a call gave positionally, as a list rather than a count.
     *
     * <p>A legacy method declared with {@code PyArg_ParseTuple} parses this prefix and never sees the
     * keyword values that trail it, which is why such a method counts an argument twice over: the arity
     * complaint reads {@code (3 given)} for a call that gave three positionals and a name.
     */
    static PyObject[] positionals(PyObject[] args, String[] kwNames) {
        return Arrays.copyOf(args, positional(args, kwNames));
    }
}
