package org.python.core;

/**
 * {@code _io.IncrementalNewlineDecoder}: the newline half of a text stream, and a codec's front end.
 *
 * <p>The decoder is usually a real codec — {@code TextIOWrapper} hands one in — but a {@code None}
 * decoder is legal and turns the object into a plain universal-newline filter, which is how
 * {@code doctest} reads a file it already holds as text. Either way the last {@code \r} of an
 * unfinished buffer is held back until the next call, so {@code \r\n} split across two reads still
 * comes out as one newline.
 */
final class PyIncrementalNewlineDecoder extends PyObject {

    private static final int SEEN_CR = 1;
    private static final int SEEN_LF = 2;
    private static final int SEEN_CRLF = 4;
    private static final int SEEN_ALL = SEEN_CR | SEEN_LF | SEEN_CRLF;

    private static final Members METHODS = Members.of(PyType.INCREMENTAL_NEWLINE_DECODER)
            .addClassNamed("__new__", PyIncrementalNewlineDecoder::newRow)
            .add("__init__", PyIncrementalNewlineDecoder::initRow)
            .add("decode", PyIncrementalNewlineDecoder::decodeRow)
            .addNoArgument("getstate", self -> ((PyIncrementalNewlineDecoder) self).getState())
            .addOne("setstate", (self, state) -> ((PyIncrementalNewlineDecoder) self).setState(state))
            .addNoArgument("reset", self -> ((PyIncrementalNewlineDecoder) self).reset());

    private final PyObject decoder;
    private final boolean translate;
    private boolean pendingCr;
    private int seenNewlines;

    private PyIncrementalNewlineDecoder(PyType type, PyObject decoder, boolean translate) {
        super(type);
        this.decoder = decoder;
        this.translate = translate;
    }

    static PyObject newRow(PyObject kind, PyObject[] args, String[] kwNames) {
        if (!(kind instanceof PyType subtype)) {
            throw Slots.typeError(
                    "_io.IncrementalNewlineDecoder.__new__(X): X is not a type object (%s)",
                    kind.getType().name());
        }
        if (!subtype.matches(PyType.INCREMENTAL_NEWLINE_DECODER)) {
            throw Slots.typeError(
                    "_io.IncrementalNewlineDecoder.__new__(%s): %s is not a subtype of"
                            + " _io.IncrementalNewlineDecoder",
                    subtype.filedName(), subtype.filedName());
        }
        Arguments.exactly("IncrementalNewlineDecoder", args, kwNames, 2);
        return new PyIncrementalNewlineDecoder(
                subtype, args[0], Slots.truth(args[1]));
    }

    private static PyObject initRow(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.exactly("IncrementalNewlineDecoder", args, kwNames, 2);
        return PyNone.INSTANCE;
    }

    private static PyObject decodeRow(PyObject self, PyObject[] args, String[] kwNames) {
        Arguments.exactly("decode", args, kwNames, 2);
        return ((PyIncrementalNewlineDecoder) self)
                .decode(args[0], Slots.truth(args[1]));
    }

    private PyObject decode(PyObject input, boolean last) {
        PyObject output;
        if (decoder != PyNone.INSTANCE) {
            PyObject decoded = Specials.invoke(
                    decoder, "decode", input, last ? PyBool.TRUE : PyBool.FALSE);
            if (!(decoded instanceof PyStr)) {
                throw Slots.typeError("decoder did not return a str object (type is %s)",
                        decoded.getType().filedName());
            }
            output = decoded;
        } else {
            // A None decoder reads text directly; anything else has nothing to decode with.
            if (!(input instanceof PyStr)) {
                throw Slots.typeError(
                        "decoding with a None decoder requires a str, not %s",
                        input.getType().filedName());
            }
            output = input;
        }
        String text = ((PyStr) output).getValue();
        if (pendingCr && (last || !text.isEmpty())) {
            text = "\r" + text;
            pendingCr = false;
        }
        if (!last && text.endsWith("\r")) {
            text = text.substring(0, text.length() - 1);
            pendingCr = true;
        }
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n') {
                seenNewlines |= SEEN_LF;
                out.append(c);
            } else if (c == '\r') {
                if (i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                    seenNewlines |= SEEN_CRLF;
                    i++;
                } else {
                    seenNewlines |= SEEN_CR;
                }
                out.append(translate ? '\n' : '\r');
            } else {
                out.append(c);
            }
        }
        return PyStr.of(out.toString());
    }

    private PyObject getState() {
        PyObject buffer = PyBytes.EMPTY;
        long flag = 0;
        if (decoder != PyNone.INSTANCE) {
            PyObject state = Specials.invoke(decoder, "getstate");
            if (!(state instanceof PyTuple tuple) || tuple.size() != 2) {
                throw Slots.typeError("illegal decoder state");
            }
            buffer = tuple.at(0);
            flag = Numbers.asIndex(tuple.at(1)).longValueExact();
        }
        flag <<= 1;
        if (pendingCr) {
            flag |= 1;
        }
        return PyTuple.of(buffer, PyInt.of(flag));
    }

    private PyObject setState(PyObject state) {
        if (!(state instanceof PyTuple tuple) || tuple.size() != 2) {
            throw Slots.typeError("state argument must be a tuple");
        }
        PyObject buffer = tuple.at(0);
        long flag = Numbers.asIndex(tuple.at(1)).longValueExact();
        pendingCr = (flag & 1) != 0;
        flag >>= 1;
        if (decoder != PyNone.INSTANCE) {
            Specials.invoke(decoder, "setstate", PyTuple.of(buffer, PyInt.of(flag)));
        }
        return PyNone.INSTANCE;
    }

    private PyObject reset() {
        seenNewlines = 0;
        pendingCr = false;
        if (decoder != PyNone.INSTANCE) {
            Specials.invoke(decoder, "reset");
        }
        return PyNone.INSTANCE;
    }

    /** The {@code newlines} read-only field: one spelling when consistent, else None. */
    @Override
    public PyObject getAttr(String name) {
        if ("newlines".equals(name)) {
            return switch (seenNewlines) {
                case SEEN_CR -> PyStr.of("\r");
                case SEEN_LF -> PyStr.of("\n");
                case SEEN_CRLF -> PyStr.of("\r\n");
                default -> PyNone.INSTANCE;
            };
        }
        return super.getAttr(name);
    }
}
