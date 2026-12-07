package org.python.core;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

/**
 * The {@code _codecs} module: the registry the {@code codecs} module is written on top of.
 *
 * <p>{@code codecs.py} begins with {@code from _codecs import *}, so every public name here becomes a
 * name in {@code codecs} as well. The four that matter are {@code encode}, {@code decode},
 * {@code lookup} and {@code register}; the per-codec functions ({@code utf_8_encode} and its
 * neighbours) are the last group, and the escape and charmap families are named gaps — nothing in the
 * measured stdlib reaches for them before the import machinery is complete.
 *
 * <p>{@code lookup} consults the built-in seventeen first and the registered search functions afterwards.
 * CPython consults the registry first and lets an entry override a built-in; the difference is only
 * visible to a program that registers a replacement for one of the seventeen, which is not a thing the
 * stdlib does.
 */
final class CodecsModule {

    private static final String DOC =
            "Codec registry and base classes.\n"
            + "\n"
            + "This module defines base classes for standard Python codecs (encoders and\n"
            + "decoders) and provides access to the internal Python codec registry.";

    /**
     * The name a codec reports from {@code encoding}: {@code latin1} is spelled {@code iso8859-1},
     * the canonical display name the registry files its seventeen under. A name that is not one of
     * them is handed back as it was written, which is what the reference does for codecs the
     * standard library registers in Python.
     */
    static String displayName(String encoding) {
        String canonical;
        try {
            canonical = Encoder.codec(encoding);
        } catch (PyRaise unknown) {
            return encoding;
        }
        for (String[] codec : CODECS) {
            if (codec[0].equals(canonical)) {
                return codec[1];
            }
        }
        return encoding;
    }

    /** The canonical names {@link Encoder} knows and the names {@code lookup} files them under. */
    private static final String[][] CODECS = {
        {"ascii", "ascii"},
        {"latin_1", "iso8859-1"},
        {"utf_8", "utf-8"},
        {"utf_8_sig", "utf-8-sig"},
        {"utf_16", "utf-16"},
        {"utf_16_le", "utf-16-le"},
        {"utf_16_be", "utf-16-be"},
        {"utf_32", "utf-32"},
        {"utf_32_le", "utf-32-le"},
        {"utf_32_be", "utf-32-be"},
        {"utf_7", "utf-7"},
        {"cp1252", "cp1252"},
        {"cp1251", "cp1251"},
        {"cp437", "cp437"},
        {"iso8859_7", "iso8859-7"},
        {"unicode_escape", "unicode-escape"},
        {"raw_unicode_escape", "raw-unicode-escape"}
    };

    /** The search functions {@code codecs.register} filed, most recent last. */
    private static final List<PyObject> SEARCHES = new ArrayList<>();

    private CodecsModule() {
    }

    static PyModule newModule() {
        PyModule module = new PyModule("_codecs");
        module.set("__doc__", PyStr.of(DOC));
        PyRuntime.markBuiltIn(module, "_codecs");

        String[] codecArguments = {"obj", "encoding", "errors"};
        PyObject[] codecDefaults = {PyStr.of("utf-8"), PyStr.of("strict")};
        module.set("encode", new PyNativeFunction("encode", (args, kwNames) -> {
            PyObject[] values = Arguments.parameters(
                    "encode", args, kwNames, codecArguments, codecDefaults, 0);
            if (values[0] == null) {
                throw Slots.typeError("encode() missing required argument 'obj' (pos 1)");
            }
            return codecEncode(values[0], Numbers.asText(values[1]),
                    Numbers.asText(values[2]));
        }));
        module.set("decode", new PyNativeFunction("decode", (args, kwNames) -> {
            PyObject[] values = Arguments.parameters(
                    "decode", args, kwNames, codecArguments, codecDefaults, 0);
            if (values[0] == null) {
                throw Slots.typeError("decode() missing required argument 'obj' (pos 1)");
            }
            return codecDecode(values[0], Numbers.asText(values[1]),
                    Numbers.asText(values[2]));
        }));
        module.set("lookup", PyNativeFunction.positional("lookup", args -> {
            Arguments.exactlyOne("lookup", args, null);
            return lookup(Numbers.asText(args[0]));
        }));
        module.set("register", PyNativeFunction.positional("register", args -> {
            Arguments.exactlyOne("register", args, null);
            if (args[0] instanceof PyNone || !Slots.isCallable(args[0])) {
                throw Slots.typeError("argument must be callable");
            }
            SEARCHES.add(args[0]);
            return PyNone.INSTANCE;
        }));
        module.set("unregister", PyNativeFunction.positional("unregister", args -> {
            Arguments.exactlyOne("unregister", args, null);
            // CPython's PyCodec_Unregister compares the function by identity: a search function with an
            // eager __eq__ (unittest.mock.Mock is the one the stdlib's own test registers) must not take
            // the place of an earlier entry.
            for (int at = 0; at < SEARCHES.size(); at++) {
                if (SEARCHES.get(at) == args[0]) {
                    SEARCHES.remove(at);
                    break;
                }
            }
            return PyNone.INSTANCE;
        }));
        module.set("register_error", new PyNativeFunction("register_error", (args, kwNames) -> {
            if (kwNames != null) {
                throw Slots.typeError("_codecs.register_error() takes no keyword arguments");
            }
            if (args.length != 2) {
                throw Slots.typeError("register_error expected 2 arguments, got %d", args.length);
            }
            ErrorHandlers.register(
                    name(args[0], "register_error() argument 1 must be str, not %s"), args[1]);
            return PyNone.INSTANCE;
        }));
        module.set("lookup_error", new PyNativeFunction("lookup_error", (args, kwNames) -> {
            if (kwNames != null) {
                throw Slots.typeError("_codecs.lookup_error() takes no keyword arguments");
            }
            if (args.length != 1) {
                throw Slots.typeError(
                        "_codecs.lookup_error() takes exactly one argument (%d given)", args.length);
            }
            return ErrorHandlers.lookup(
                    name(args[0], "lookup_error() argument must be str, not %s"));
        }));
        module.set("_unregister_error", new PyNativeFunction("_unregister_error", (args, kwNames) -> {
            if (kwNames != null) {
                throw Slots.typeError("_codecs._unregister_error() takes no keyword arguments");
            }
            if (args.length != 1) {
                throw Slots.typeError(
                        "_codecs._unregister_error() takes exactly one argument (%d given)",
                        args.length);
            }
            return PyBool.of(ErrorHandlers.unregister(
                    name(args[0], "_unregister_error() argument must be str, not %s")));
        }));

        for (String[] codec : CODECS) {
            addCodec(module, codec[0], codec[1]);
        }
        addEscapeDecode(module, "unicode_escape");
        addEscapeDecode(module, "raw_unicode_escape");
        addExtendedDecode(module, "utf_16");
        addExtendedDecode(module, "utf_32");

        module.set("readbuffer_encode", PyNativeFunction.positional("readbuffer_encode", args -> {
            Arguments.between("readbuffer_encode", args, null, 1, 2);
            // The reference asks for a buffer, so an array or memoryview is read the way a bytes is.
            byte[] data = args[0] instanceof PyStr text
                    ? text.getValue().getBytes(java.nio.charset.StandardCharsets.UTF_8)
                    : PyMemoryView.bufferOctets(args[0]);
            return PyTuple.of(PyBytes.wrap(data), PyInt.of(data.length));
        }));
        module.set("escape_decode", PyNativeFunction.positional("escape_decode", args -> {
            Arguments.between("escape_decode", args, null, 1, 2);
            String errors = "strict";
            if (args.length > 1 && args[1] != PyNone.INSTANCE) {
                if (!(args[1] instanceof PyStr given)) {
                    throw Slots.typeError(
                            "escape_decode() argument 2 must be str or None, not %s",
                            args[1].getType().filedName());
                }
                errors = given.getValue();
            }
            byte[] data = args[0] instanceof PyStr text
                    ? text.getValue().getBytes(java.nio.charset.StandardCharsets.UTF_8)
                    : octets(args[0]);
            return escapeDecode(data, errors);
        }));
        module.set("escape_encode", PyNativeFunction.positional("escape_encode", args -> {
            Arguments.between("escape_encode", args, null, 1, 2);
            if (!(args[0] instanceof PyBytes text)) {
                throw Slots.typeError("escape_encode() argument 1 must be bytes, not %s",
                        args[0].getType().filedName());
            }
            byte[] data = text.getValue();
            return PyTuple.of(PyBytes.wrap(escapeEncode(data)), PyInt.of(data.length));
        }));
        module.set("charmap_build", PyNativeFunction.positional("charmap_build", args -> {
            Arguments.exactlyOne("charmap_build", args, null);
            if (!(args[0] instanceof PyStr text)) {
                throw Slots.typeError("charmap_build() argument must be a string");
            }
            PyDict mapping = PyDict.empty();
            int unit = 0;
            int at = 0;
            while (unit < text.getValue().length()) {
                int codePoint = text.getValue().codePointAt(unit);
                unit += Character.charCount(codePoint);
                if (mapping.get(PyInt.of(codePoint)) == null) {
                    mapping.put(PyInt.of(codePoint), PyInt.of(at));
                }
                at++;
            }
            return mapping;
        }));
        module.set("charmap_encode", PyNativeFunction.positional("charmap_encode", args -> {
            Arguments.between("charmap_encode", args, null, 1, 3);
            if (!(args[0] instanceof PyStr text)) {
                throw Slots.typeError("charmap_encode() argument 1 must be str, not %s",
                        args[0].getType().filedName());
            }
            String errors = "strict";
            if (args.length > 1 && args[1] != PyNone.INSTANCE) {
                if (!(args[1] instanceof PyStr given)) {
                    throw Slots.typeError(
                            "charmap_encode() argument 2 must be str or None, not %s",
                            args[1].getType().filedName());
                }
                errors = given.getValue();
            }
            return charmapEncode(
                    text.getValue(), errors, args.length > 2 ? args[2] : PyNone.INSTANCE);
        }));
        module.set("charmap_decode", PyNativeFunction.positional("charmap_decode", args -> {
            Arguments.between("charmap_decode", args, null, 1, 3);
            String errors = "strict";
            if (args.length > 1 && args[1] != PyNone.INSTANCE) {
                if (!(args[1] instanceof PyStr given)) {
                    throw Slots.typeError(
                            "charmap_decode() argument 2 must be str or None, not %s",
                            args[1].getType().filedName());
                }
                errors = given.getValue();
            }
            return charmapDecode(
                    octets(args[0]), errors, args.length > 2 ? args[2] : PyNone.INSTANCE);
        }));
        return module;
    }

    /**
     * {@code _codecs.charmap_encode}: one character at a time through a table.
     *
     * <p>The table is either the one {@code charmap_build} made — code point to one octet, or to the
     * bytes a multi-octet spelling needs — or the identity the reference falls back on when no table
     * is given, which is why that path's errors name {@code latin-1} and say {@code ordinal not in
     * range(256)} rather than naming {@code charmap}. A name the table has no entry for, or maps to
     * {@code None}, is a run of refused characters, and the error handler gets the whole run the way
     * {@code PyUnicode_EncodeCharmap} hands it over.
     *
     * <p>The second item of the answer is the number of <em>characters</em> consumed, not the number
     * of UTF-16 units: a supplementary character the table spells in bytes still counts once.
     */
    private static PyObject charmapEncode(String text, String errors, PyObject mapping) {
        boolean latin1 = mapping == PyNone.INSTANCE;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int unit = 0;
        int at = 0;
        while (unit < text.length()) {
            int codePoint = text.codePointAt(unit);
            byte[] direct = latin1 ? latin1(codePoint) : charmapLookup(mapping, codePoint);
            if (direct != null) {
                out.writeBytes(direct);
                unit += Character.charCount(codePoint);
                at++;
                continue;
            }
            int stopUnit = unit + Character.charCount(codePoint);
            int stopAt = at + 1;
            while (stopUnit < text.length()) {
                int following = text.codePointAt(stopUnit);
                byte[] again = latin1 ? latin1(following) : charmapLookup(mapping, following);
                if (again != null) {
                    break;
                }
                stopUnit += Character.charCount(following);
                stopAt++;
            }
            int resumed = charmapSubstitute(
                    text, errors, mapping, latin1, at, stopAt, out);
            at = resumed;
            unit = unitOf(text, at);
        }
        return PyTuple.of(PyBytes.wrap(out.toByteArray()), PyInt.of(at));
    }

    /** The identity the no-table path stands for: one octet, or nothing for a wider character. */
    private static byte[] latin1(int codePoint) {
        return codePoint <= 0xFF ? new byte[] {(byte) codePoint} : null;
    }

    /** What the table spells {@code codePoint} as, or null when it refuses it. */
    private static byte[] charmapLookup(PyObject mapping, int codePoint) {
        PyObject value;
        if (mapping instanceof PyDict dict) {
            value = dict.get(PyInt.of(codePoint));
        } else {
            try {
                value = Slots.getItem(mapping, PyInt.of(codePoint));
            } catch (PyRaise missing) {
                // `charmapencode_lookup` reads a `LookupError` — `KeyError` for a dict, `IndexError` for
                // a sequence — as "no mapping found"; anything else is the mapping's own failure.
                if (!missing.value().exceptionType().matches(ExceptionTypes.LOOKUP_ERROR)) {
                    throw missing;
                }
                value = null;
            }
        }
        if (value == null || value == PyNone.INSTANCE) {
            return null;
        }
        if (value instanceof PyBytes octets) {
            return octets.getValue();
        }
        BigInteger number = Numbers.asInteger(value);
        if (number == null) {
            throw Slots.typeError(
                    "character mapping must return integer, bytes or None, not %s",
                    value.getType().filedName());
        }
        if (number.signum() < 0 || number.bitLength() > 8) {
            throw Slots.typeError("character mapping must be in range(256)");
        }
        return new byte[] {(byte) number.intValue()};
    }

    /**
     * Ask the error handler for the run at {@code [from, to)} and write what it answers; return the
     * character index the walk resumes at.
     *
     * <p>{@code replace} and the three escapes answer text, and the reference maps that text back
     * through the same table — so a table that cannot spell {@code ?} or {@code &#8364;} raises the
     * original {@code character maps to <undefined>} complaint rather than falling back to ASCII.
     */
    private static int charmapSubstitute(
            String text,
            String errors,
            PyObject mapping,
            boolean latin1,
            int from,
            int to,
            ByteArrayOutputStream out) {
        String reported = latin1 ? "latin-1" : "charmap";
        String reason = latin1 ? "ordinal not in range(256)" : "character maps to <undefined>";
        PyRaise error = Slots.unicodeEncode(reported, text, from, to, reason);
        PyObject answer = Slots.call(
                ErrorHandlers.lookup(errors), new PyObject[] {error.value()}, null);
        PyObject[] pair = answer instanceof PyTuple tuple ? tuple.getArray() : null;
        if (pair == null || pair.length != 2) {
            throw Slots.typeError("encoding error handler must return (str, bytes) tuple");
        }
        if (pair[0] instanceof PyBytes octets) {
            out.writeBytes(octets.getValue());
        } else if (pair[0] instanceof PyStr replacement) {
            int unit = 0;
            while (unit < replacement.getValue().length()) {
                int codePoint = replacement.getValue().codePointAt(unit);
                byte[] spelt = latin1 ? latin1(codePoint) : charmapLookup(mapping, codePoint);
                if (spelt == null) {
                    throw error;
                }
                out.writeBytes(spelt);
                unit += Character.charCount(codePoint);
            }
        } else {
            throw Slots.typeError("encoding error handler must return (str, bytes) tuple");
        }
        BigInteger resume = Numbers.asInteger(pair[1]);
        if (resume == null) {
            throw Slots.typeError("encoding error handler must return a (str, int) tuple");
        }
        return resume.intValue();
    }

    /** The UTF-16 offset of the {@code codePoints}-th character of {@code text}. */
    private static int unitOf(String text, int codePoints) {
        int unit = 0;
        for (int at = 0; at < codePoints; at++) {
            unit += Character.charCount(text.codePointAt(unit));
        }
        return unit;
    }

    /**
     * {@code _codecs.charmap_decode}: one octet at a time through a table.
     *
     * <p>With no table the answer is latin-1, which is the identity of the two hundred and fifty-six
     * ordinals. A table is either the 256-character string the {@code encodings} modules carry — the
     * reference's fast path, where octet {@code b} is simply the character at index {@code b} — or a
     * mapping read one key at a time. There, {@code None} and {@code 0xFFFE} mean "no mapping", an
     * integer is a code point, a one-character string is that character, and a longer string is
     * spliced in whole, which is how a multi-octet spelling comes back out.
     *
     * <p>Unlike encoding, a refused octet is reported one at a time: the reference hands the handler
     * {@code [at, at+1)} rather than the run, because a byte has no width to group by.
     */
    private static PyObject charmapDecode(byte[] data, String errors, PyObject mapping) {
        StringBuilder out = new StringBuilder(data.length);
        if (mapping == PyNone.INSTANCE) {
            for (byte octet : data) {
                out.append((char) (octet & 0xFF));
            }
            return PyTuple.of(PyStr.of(out.toString()), PyInt.of(data.length));
        }
        if (mapping instanceof PyStr table && table.getValue().length() >= 256) {
            // A table spells an undefined octet as U+FFFE; it must reach the error handler just like a
            // missing key from a dict, or surrogateescape/replace would be ignored on every charmap codec.
            int at = 0;
            while (at < data.length) {
                char spelt = table.getValue().charAt(data[at] & 0xFF);
                if (spelt != '\ufffe') {
                    out.append(spelt);
                    at++;
                    continue;
                }
                at = charmapUndefined(data, errors, at, out);
            }
            return PyTuple.of(PyStr.of(out.toString()), PyInt.of(at));
        }
        int at = 0;
        while (at < data.length) {
            PyObject value;
            if (mapping instanceof PyDict dict) {
                value = dict.get(PyInt.of(data[at] & 0xFF));
            } else {
                try {
                    value = Slots.getItem(mapping, PyInt.of(data[at] & 0xFF));
                } catch (PyRaise missing) {
                    if (!missing.value().exceptionType().matches(ExceptionTypes.LOOKUP_ERROR)) {
                        throw missing;
                    }
                    value = null;
                }
            }
            String spelt = charmapRead(value);
            if (spelt != null) {
                out.append(spelt);
                at++;
                continue;
            }
            at = charmapUndefined(data, errors, at, out);
        }
        return PyTuple.of(PyStr.of(out.toString()), PyInt.of(at));
    }

    /** One octet the charmap does not map: hand it to the error handler and answer where to resume. */
    private static int charmapUndefined(
            byte[] data, String errors, int at, StringBuilder out) {
        PyRaise error =
                Slots.unicodeDecode("charmap", data, at, at + 1, "character maps to <undefined>");
        PyObject answer = Slots.call(
                ErrorHandlers.lookup(errors), new PyObject[] {error.value()}, null);
        PyObject[] pair = answer instanceof PyTuple tuple ? tuple.getArray() : null;
        if (pair == null || pair.length != 2 || !(pair[0] instanceof PyStr replacement)) {
            throw Slots.typeError("decoding error handler must return (str, int) tuple");
        }
        BigInteger resume = Numbers.asInteger(pair[1]);
        if (resume == null) {
            throw Slots.typeError("decoding error handler must return (str, int) tuple");
        }
        out.append(replacement.getValue());
        return resume.intValue();
    }

    /** What a table maps an octet to, or null when it refuses it. */
    private static String charmapRead(PyObject value) {
        if (value == null || value == PyNone.INSTANCE) {
            return null;
        }
        if (value instanceof PyStr text) {
            String spelt = text.getValue();
            if (spelt.codePointCount(0, spelt.length()) == 1) {
                return spelt.codePointAt(0) == 0xFFFE ? null : spelt;
            }
            return spelt;
        }
        BigInteger number = Numbers.asInteger(value);
        if (number == null) {
            throw Slots.typeError("character mapping must return integer, None or str");
        }
        if (number.longValue() == 0xFFFE) {
            return null;
        }
        if (number.signum() < 0 || number.longValue() > 0x10FFFF) {
            throw Slots.typeError("character mapping must be in range(0x110000)");
        }
        return new String(Character.toChars(number.intValue()));
    }

    // --- the registry --------------------------------------------------------------------------------

    /**
     * Whether {@code encodings} has been imported. CPython imports the package while the interpreter
     * starts, and the package is what registers the search function that finds every codec outside the
     * seventeen; importing it on first use is the same thing at a later moment. The flag is set before
     * the import so a codec module that looks up a name while it loads cannot come back through here.
     */
    private static boolean encodingsLoaded;

    private static void loadEncodings() {
        if (encodingsLoaded) {
            return;
        }
        encodingsLoaded = true;
        try {
            PyRuntime.importModule("encodings");
        } catch (PyRaise failure) {
            // A runtime with no stdlib on its path (the unit tests boot that way) has nothing to
            // register; lookup still owes the caller "unknown encoding" in the registry's words.
        }
    }

    /**
     * {@code codecs.lookup}: the registered search functions first, then the seventeen.
     *
     * <p>CPython's registry is built the same way: {@code encodings} registers the search function that
     * knows every codec module, so a built-in name is answered by the module (and therefore carries its
     * {@code streamreader}, {@code streamwriter} and incremental classes). The hardcoded seventeen are
     * only the fallback for a runtime booted without a stdlib, where
     * {@link #loadEncodings()} registers nothing.
     *
     * <p>The name handed to a search function is normalized the way {@code _PyCodec_Lookup} does it:
     * lowercased, with every run of punctuation folded into one underscore, except for the dot that
     * names a codec module.
     */
    static PyObject lookup(String name) {
        // `_PyCodec_Lookup` normalizes the name through its UTF-8 spelling: a lone surrogate is a
        // `UnicodeEncodeError` and an embedded NUL a `ValueError` before the registry is asked.
        for (int i = 0; i < name.length(); i++) {
            char unit = name.charAt(i);
            if (unit == '\0') {
                throw Slots.valueError("embedded null character");
            }
            if (Character.isHighSurrogate(unit)
                    && i + 1 < name.length()
                    && Character.isLowSurrogate(name.charAt(i + 1))) {
                i++;
                continue;
            }
            if (Character.isSurrogate(unit)) {
                throw Slots.unicodeEncode(
                        "utf-8", name, i, i + 1, "surrogates not allowed");
            }
        }
        loadEncodings();
        String normalized = Encoder.normalize(name);
        for (PyObject search : SEARCHES) {
            PyObject answer =
                    Slots.call(search, new PyObject[] {PyStr.of(normalized)}, null);
            if (answer != PyNone.INSTANCE) {
                return asCodecInfo(answer);
            }
        }
        String canonical = null;
        try {
            canonical = Encoder.codec(name);
        } catch (PyRaise unknown) {
            // Not one of the seventeen: a dotted name may still name a module.
        }
        if (canonical != null) {
            for (String[] codec : CODECS) {
                if (codec[0].equals(canonical)) {
                    return codecInfo(codec[0], codec[1]);
                }
            }
        }
        if (name.indexOf('.') >= 0) {
            return asCodecInfo(PyRuntime.importModule(name).getAttr("getregentry")
                    .call(new PyObject[0], null));
        }
        throw Slots.lookupError("unknown encoding: " + name);
    }

    /**
     * {@code _codecs.encode}: call the registered encoder and answer its first item.
     *
     * <p>The reference does not require a str: a search function may register a codec for a type of its
     * own, and {@code codecs.encode(None, name)} is the weakness the stdlib's tests pin. Only a value
     * that fails inside the encoder is refused, and the exception then carries the "encoding with ..."
     * note the reference attaches.
     */
    private static PyObject codecEncode(PyObject value, String encoding, String errors) {
        PyObject info = lookup(encoding);
        PyObject answer;
        try {
            answer = Slots.call(info.getAttr("encode"),
                    new PyObject[] {value, PyStr.of(errors)}, null);
        } catch (PyRaise failure) {
            annotate(failure, "encoding", encoding);
            throw failure;
        }
        return firstOf("encoder", answer);
    }

    /** {@code _codecs.decode}: the decoder's side of {@link #codecEncode}. */
    private static PyObject codecDecode(PyObject value, String encoding, String errors) {
        PyObject info = lookup(encoding);
        PyObject answer;
        try {
            answer = Slots.call(info.getAttr("decode"),
                    new PyObject[] {value, PyStr.of(errors)}, null);
        } catch (PyRaise failure) {
            annotate(failure, "decoding", encoding);
            throw failure;
        }
        return firstOf("decoder", answer);
    }

    /** The first item of the {@code (object, integer)} pair a codec answers. */
    private static PyObject firstOf(String codec, PyObject answer) {
        if (!(answer instanceof PyTuple tuple) || tuple.getArray().length != 2) {
            throw Slots.typeError("%s must return a tuple (object, integer)", codec);
        }
        return tuple.getArray()[0];
    }

    /** {@code _PyErr_FormatNote}: the sentence a failed codec call hangs on its exception. */
    static void annotate(PyRaise failure, String operation, String encoding) {
        failure.value().appendNote(
                operation + " with '" + encoding + "' codec failed");
    }

    /**
     * The text of an argument the registry requires to be a str, refused the way {@code PyArg_Parse}
     * refuses it — with the name of the type it was handed, and {@code None} rather than {@code
     * NoneType}, which is the {@code tp_name} that type files.
     */
    private static String name(PyObject value, String format) {
        if (!(value instanceof PyStr text)) {
            throw Slots.typeError(
                    format, value == PyNone.INSTANCE ? "None" : value.getType().name());
        }
        return text.getValue();
    }

    private static PyObject codecInfo(String canonical, String display) {
        PyObject encode = PyNativeFunction.positional(canonical + "_encode", args -> {
            Arguments.between(canonical + "_encode", args, null, 1, 2);
            String errors = args.length > 1 ? Numbers.asText(args[1]) : "strict";
            String text = Numbers.asText(args[0]);
            return PyTuple.of(
                    Encoder.encode(text, canonical, errors),
                    PyInt.of(text.codePointCount(0, text.length())));
        });
        PyObject decode = PyNativeFunction.positional(canonical + "_decode", args -> {
            Arguments.between(canonical + "_decode", args, null, 1, 3);
            String errors = args.length > 1 ? Numbers.asText(args[1]) : "strict";
            byte[] data = octets(args[0]);
            return PyTuple.of(PyStr.of(Decoder.decode(data, canonical, errors)),
                    PyInt.of(data.length));
        });
        return PyCodecInfo.of(
                encode, decode,
                Incremental.encoder(canonical), Incremental.decoder(canonical),
                PyStr.of(display));
    }

    /**
     * A search function must answer with a four-item tuple ({@code None} means "not mine").
     *
     * <p>A subclass of {@code tuple} — the {@code codecs.CodecInfo} the stdlib's own search function
     * returns — is handed back as it is, because that object's attribute dictionary is what carries
     * {@code name}, {@code streamreader} and the rest. A plain tuple is dressed in the built-in
     * {@code CodecInfo} so the caller can still read those names.
     */
    private static PyObject asCodecInfo(PyObject answer) {
        if (!(answer instanceof PyTuple tuple) || tuple.getArray().length != 4) {
            throw Slots.typeError("codec search functions must return 4-tuples");
        }
        if (tuple.getType() != PyType.TUPLE) {
            return tuple;
        }
        PyObject[] items = tuple.getArray();
        return new PyCodecInfo(
                new PyObject[] {items[0], items[1], items[2], items[3]},
                PyNone.INSTANCE, PyNone.INSTANCE, PyNone.INSTANCE);
    }

    // --- the per-codec functions ---------------------------------------------------------------------

    private static void addCodec(PyModule module, String canonical, String display) {
        module.set(canonical + "_encode", PyNativeFunction.positional(
                canonical + "_encode", args -> {
                    Arguments.between(canonical + "_encode", args, null, 1, 2);
                    String errors = args.length > 1 ? Numbers.asText(args[1]) : "strict";
                    if (!(args[0] instanceof PyStr text)) {
                        throw Slots.typeError(
                                "argument should be a str object, not '%s'",
                                args[0].getType().filedName());
                    }
                    return PyTuple.of(Encoder.encode(text.getValue(), canonical, errors),
                            PyInt.of(text.getValue().codePointCount(
                                    0, text.getValue().length())));
                }));
        module.set(canonical + "_decode", PyNativeFunction.positional(
                canonical + "_decode", args -> {
                    Arguments.between(canonical + "_decode", args, null, 1, 3);
                    String errors = args.length > 1 ? Numbers.asText(args[1]) : "strict";
                    byte[] data = octets(args[0]);
                    boolean last = args.length >= 3 && Slots.truth(args[2]);
                    int complete = last ? data.length : Incremental.complete(canonical, data);
                    return PyTuple.of(PyStr.of(Decoder.decode(
                                    java.util.Arrays.copyOf(data, complete), canonical, errors)),
                            PyInt.of(complete));
                }));
    }

    /**
     * {@code unicode_escape_decode} and {@code raw_unicode_escape_decode}: the two decode functions whose
     * clinic signature differs from the rest.
     *
     * <p>Their {@code final} argument defaults to <em>true</em> ({@code Modules/_codecsmodule.c:491}), so a
     * call without it answers the whole run and a truncated escape is the refusal the strict handler wants;
     * the other decoders' {@code final} defaults to false. Their {@code data} also accepts a {@code str},
     * read as its UTF-8 octets, which the bytes-only {@link #octets} helper does not.
     */
    private static void addEscapeDecode(PyModule module, String canonical) {
        module.set(canonical + "_decode", PyNativeFunction.positional(
                canonical + "_decode", args -> {
                    Arguments.between(canonical + "_decode", args, null, 1, 3);
                    String errors = args.length > 1 && args[1] != PyNone.INSTANCE
                            ? Numbers.asText(args[1])
                            : "strict";
                    byte[] data = args[0] instanceof PyStr text
                            ? text.getValue().getBytes(
                                    java.nio.charset.StandardCharsets.UTF_8)
                            : PyMemoryView.bufferOctets(args[0]);
                    boolean last = args.length < 3 || Slots.truth(args[2]);
                    int complete = last ? data.length : Incremental.complete(canonical, data);
                    return PyTuple.of(
                            PyStr.of(Decoder.decode(
                                    java.util.Arrays.copyOf(data, complete), canonical, errors)),
                            PyInt.of(complete));
                }));
    }

    /** {@code utf_16_ex_decode}: the text, how much was consumed, and the byte order it settled on. */
    private static void addExtendedDecode(PyModule module, String canonical) {
        module.set(canonical + "_ex_decode", PyNativeFunction.positional(
                canonical + "_ex_decode", args -> {
                    Arguments.between(canonical + "_ex_decode", args, null, 2, 4);
                    String errors = Numbers.asText(args[1]);
                    byte[] data = octets(args[0]);
                    boolean last = args.length >= 4 && Slots.truth(args[3]);
                    int complete = last ? data.length : Incremental.complete(canonical, data);
                    int order = canonical.equals("utf_16") ? utf16Order(data) : utf32Order(data);
                    return PyTuple.of(PyStr.of(Decoder.decode(
                                    java.util.Arrays.copyOf(data, complete), canonical, errors)),
                            PyInt.of(complete), PyInt.of(order));
                }));
    }

    /** {@code -1} for little-endian, {@code 1} for big-endian, {@code 0} when no mark says either. */
    private static int utf16Order(byte[] data) {
        if (data.length >= 2) {
            if ((data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xFE) {
                return -1;
            }
            if ((data[0] & 0xFF) == 0xFE && (data[1] & 0xFF) == 0xFF) {
                return 1;
            }
        }
        return 0;
    }

    private static int utf32Order(byte[] data) {
        if (data.length >= 4) {
            if (data[0] == (byte) 0xFF && data[1] == (byte) 0xFE
                    && data[2] == 0 && data[3] == 0) {
                return -1;
            }
            if (data[0] == 0 && data[1] == 0 && data[2] == (byte) 0xFE
                    && data[3] == (byte) 0xFF) {
                return 1;
            }
        }
        return 0;
    }

    // --- reading a bytes argument --------------------------------------------------------------------

    private static byte[] octets(PyObject value) {
        if (value instanceof PyBytes || value instanceof PyByteArray) {
            return PyBytes.octets(value);
        }
        throw Slots.typeError("a bytes-like object is required, not '%s'",
                value.getType().filedName());
    }

    // --- the escape codec ------------------------------------------------------------------------

    /**
     * {@code _codecs.escape_decode}: the backslash escapes of a bytes literal, decoded.
     *
     * <p>It is what {@code codecs.escape_decode} is, and {@code pickletools} reads protocol-0 pickles
     * through it. The eight single-character escapes, up to three octal digits and two hex digits are
     * the whole grammar; everything else is copied through with a {@code DeprecationWarning}, which is
     * the reference's notice that the spelling will stop being accepted. An octal value above
     * {@code 0o377} keeps its low eight bits and warns the same way.
     *
     * <p>{@code errors} is one of the three names the reference accepts here — {@code strict},
     * {@code replace} and {@code ignore}; a registered handler is deliberately not consulted, and any
     * other name is refused with the sentence {@code escape_decode} uses. A trailing backslash is a
     * {@code ValueError} under all three, because there is no character to decode.
     *
     * <p>The second item of the answer is the number of bytes read, which is always the whole argument:
     * the reference decodes one call's worth in a single pass.
     */
    private static PyObject escapeDecode(byte[] data, String errors) {
        boolean replace = errors.equals("replace");
        boolean ignore = errors.equals("ignore");
        if (!replace && !ignore && !errors.equals("strict")) {
            throw Slots.valueError("decoding error; unknown error handling code: %s", errors);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(data.length);
        int at = 0;
        while (at < data.length) {
            int unit = data[at] & 0xFF;
            if (unit != '\\') {
                out.write(unit);
                at++;
                continue;
            }
            int start = at;
            at++;
            if (at >= data.length) {
                throw Slots.valueError("Trailing \\ in string");
            }
            int escape = data[at] & 0xFF;
            if (escape == '\n') {
                // A backslash-newline is a line continuation, dropped as the reference drops it.
                at++;
                continue;
            }
            int direct = switch (escape) {
                case 'n' -> '\n';
                case 't' -> '\t';
                case 'r' -> '\r';
                case '\\' -> '\\';
                case '\'' -> '\'';
                case '"' -> '"';
                case 'a' -> 0x07;
                case 'b' -> 0x08;
                case 'f' -> 0x0C;
                case 'v' -> 0x0B;
                default -> -1;
            };
            if (direct >= 0) {
                out.write(direct);
                at++;
                continue;
            }
            if (escape >= '0' && escape <= '7') {
                int value = 0;
                int digits = 0;
                while (digits < 3 && at < data.length
                        && (data[at] & 0xFF) >= '0' && (data[at] & 0xFF) <= '7') {
                    value = (value << 3) + ((data[at] & 0xFF) - '0');
                    at++;
                    digits++;
                }
                if (value > 0xFF) {
                    PyRuntime.warn(
                            "b\"\\" + octal(digits, data, start + 1)
                                    + "\" is an invalid octal escape sequence. "
                                    + "Such sequences will not work in the future. ",
                            "DeprecationWarning");
                }
                out.write(value & 0xFF);
                continue;
            }
            if (escape == 'x') {
                int digits = 0;
                int value = 0;
                while (digits < 2 && at + 1 < data.length
                        && hexValue(data[at + 1] & 0xFF) >= 0) {
                    value = (value << 4) + hexValue(data[at + 1] & 0xFF);
                    at++;
                    digits++;
                }
                if (digits == 2) {
                    out.write(value);
                    at++;
                    continue;
                }
                if (!replace && !ignore) {
                    throw Slots.valueError("invalid \\x escape at position %d", start);
                }
                if (replace) {
                    out.write('?');
                }
                at++;
                continue;
            }
            PyRuntime.warn(
                    "b\"\\" + escapeText(data, start + 1)
                            + "\" is an invalid escape sequence. "
                            + "Such sequences will not work in the future. ",
                    "DeprecationWarning");
            out.write('\\');
            out.write(escape);
            at++;
        }
        return PyTuple.of(PyBytes.wrap(out.toByteArray()), PyInt.of(data.length));
    }

    /** The octal digits as they were spelled, for the warning that says the spelling will go away. */
    private static String octal(int digits, byte[] data, int from) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < digits; i++) {
            text.append((char) (data[from + i] & 0xFF));
        }
        return text.toString();
    }

    /**
     * The spelling of an unrecognised escape: its letter, and for {@code \N} the brace group that
     * follows, which is what the reference's warning quotes.
     */
    private static String escapeText(byte[] data, int from) {
        StringBuilder text = new StringBuilder();
        text.append((char) (data[from] & 0xFF));
        if (text.charAt(0) == 'N' && from + 1 < data.length && data[from + 1] == '{') {
            int at = from + 1;
            while (at < data.length && text.length() < 40) {
                text.append((char) (data[at] & 0xFF));
                if (data[at] == '}') {
                    break;
                }
                at++;
            }
        }
        return text.toString();
    }

    /** The value of an ASCII hex digit, or {@code -1} when the octet is not one. */
    private static int hexValue(int unit) {
        if (unit >= '0' && unit <= '9') {
            return unit - '0';
        }
        if (unit >= 'a' && unit <= 'f') {
            return unit - 'a' + 10;
        }
        if (unit >= 'A' && unit <= 'F') {
            return unit - 'A' + 10;
        }
        return -1;
    }

    /**
     * {@code _codecs.escape_encode}: every octet that cannot appear in a bytes literal spelled with a
     * backslash escape. {@code \t}, {@code \n}, {@code \r}, the quote and the backslash are the named
     * ones; the rest of printable ASCII is left alone and everything else is written {@code \xNN} in
     * lower-case hexadecimal, in the reference's order and with its second item — the count of octets
     * read — the argument's own length.
     */
    private static byte[] escapeEncode(byte[] data) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(data.length);
        for (byte octet : data) {
            int unit = octet & 0xFF;
            switch (unit) {
                case '\t' -> {
                    out.write('\\');
                    out.write('t');
                }
                case '\n' -> {
                    out.write('\\');
                    out.write('n');
                }
                case '\r' -> {
                    out.write('\\');
                    out.write('r');
                }
                case '\'' -> {
                    out.write('\\');
                    out.write('\'');
                }
                case '\\' -> {
                    out.write('\\');
                    out.write('\\');
                }
                default -> {
                    if (unit >= 0x20 && unit < 0x7F) {
                        out.write(unit);
                    } else {
                        out.write('\\');
                        out.write('x');
                        out.write(Character.toLowerCase(Character.forDigit(unit >> 4, 16)));
                        out.write(Character.toLowerCase(Character.forDigit(unit & 0xF, 16)));
                    }
                }
            }
        }
        return out.toByteArray();
    }
}
