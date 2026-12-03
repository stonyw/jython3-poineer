package org.python.core;

import java.util.ArrayList;
import java.util.List;

/**
 * {@code time.struct_time}: the named sequence {@code gmtime}, {@code localtime} and {@code strptime}
 * answer with.
 *
 * <p>It is a {@link PyTuple} of nine items with eleven names, which is what a structseq is: the first
 * nine fields read the items underneath, and {@code tm_zone} and {@code tm_gmtoff} are read from two
 * fields this class carries beside the tuple. A value built from a nine-item sequence has neither, so
 * both answer {@code None}, exactly as the reference's do.
 *
 * <p>The constructor takes a sequence of nine, ten or eleven items and an optional dictionary supplying
 * the two extra names: {@code struct_time(seq, {'tm_zone': 'UTC'})}. A dictionary is not a sequence, so
 * {@code struct_time({})} answers the too-short complaint instead of iterating anything.
 */
public final class PyStructTime extends PyTuple {

    /** The names the nine items are filed under, in item order. */
    static final String[] FIELDS = {
        "tm_year", "tm_mon", "tm_mday", "tm_hour", "tm_min", "tm_sec", "tm_wday", "tm_yday",
        "tm_isdst"
    };

    private static final String[] PARAMETERS = {"sequence", "dict"};

    /** The two names beyond the visible items, which only a sequence or dictionary can supply. */
    private static final String[] HIDDEN = {"tm_zone", "tm_gmtoff"};

    /**
     * The type's dictionary: ten fields, four values and {@code __reduce__}, filed in the order
     * CPython's {@code structseq} declarations write them.
     */
    private static final Members METHODS = Members.of(PyType.STRUCT_TIME)
            .addNoArgument("__reduce__", PyStructTime::reduced)
            .add("__replace__",
                    "Return a copy of the structure with new values for the specified fields.",
                    PyStructTime::replaced)
            .addField("tm_year", "Year with century as a decimal number.")
            .addField("tm_mon", "Month of year, range [1, 12]")
            .addField("tm_mday", "Day of month, range [1, 31]")
            .addField("tm_hour", "Hours, range [0, 23]")
            .addField("tm_min", "Minutes, range [0, 59]")
            .addField("tm_sec", "Seconds, range [0, 61])")
            .addField("tm_wday", "Day of week, range [0, 6], Monday is 0")
            .addField("tm_yday", "Day of year, range [1, 366]")
            .addField("tm_isdst", "1 if summer time is in effect, 0 if not, and -1 if unknown")
            .addField("tm_zone", "Abbreviation of timezone name",
                    self -> ((PyStructTime) self).zone)
            .addField("tm_gmtoff", "Offset from UTC in seconds",
                    self -> ((PyStructTime) self).offset)
            .addValue("__doc__", PyType.STRUCT_TIME.getAttr("__doc__"))
            .addValue("n_sequence_fields", PyInt.of(FIELDS.length))
            .addValue("n_fields", PyInt.of(FIELDS.length + 2))
            .addValue("n_unnamed_fields", PyInt.of(0))
            .addValue("__match_args__", matchArguments());

    /** {@code tm_zone}: a string, or {@code None} where the sequence supplied none. */
    private final PyObject zone;

    /** {@code tm_gmtoff}: an integer number of seconds, or {@code None}. */
    private final PyObject offset;

    private PyStructTime(PyObject[] items, PyObject zone, PyObject offset) {
        super(items, PyType.STRUCT_TIME);
        this.zone = zone;
        this.offset = offset;
    }

    /** A value the runtime builds: {@code gmtime} and {@code localtime} know both extras. */
    static PyStructTime of(PyObject[] items, PyObject zone, PyObject offset) {
        return new PyStructTime(items, zone, offset);
    }

    /**
     * {@code time.struct_time(...)}: {@code sequence[, dict]}, with the reference's reading.
     *
     * <p>A sequence of nine through eleven items fills the visible items and the two hidden names in
     * order; a dictionary may supply the hidden names that the sequence did not reach. Every item is
     * kept as the object it was given — the reference does not convert them, which is why
     * {@code struct_time([[]] * 9)} holds nine lists.
     */
    static PyObject called(PyObject[] args, PyTuple keywordNames) {
        int keywords = keywordNames == null ? 0 : keywordNames.size();
        int positional = args.length - keywords;
        if (positional > PARAMETERS.length) {
            throw Slots.typeError("structseq() takes at most 2 arguments (%d given)", args.length);
        }
        PyObject sequence = null;
        PyObject dictionary = null;
        boolean dictGiven = false;
        for (int i = 0; i < positional; i++) {
            if (i == 0) {
                sequence = args[i];
            } else {
                dictionary = args[i];
                dictGiven = true;
            }
        }
        for (int i = 0; i < keywords; i++) {
            String name = Numbers.asText(keywordNames.at(i));
            PyObject value = args[positional + i];
            if ("sequence".equals(name)) {
                if (sequence != null) {
                    throw Slots.typeError(
                            "argument for structseq() given by name ('sequence') and position (1)");
                }
                sequence = value;
            } else if ("dict".equals(name)) {
                if (dictGiven) {
                    throw Slots.typeError(
                            "argument for structseq() given by name ('dict') and position (2)");
                }
                dictionary = value;
                dictGiven = true;
            } else {
                throw Slots.typeError(
                        "structseq() got an unexpected keyword argument '%s'", name);
            }
        }
        if (sequence == null) {
            throw Slots.typeError("structseq() missing required argument 'sequence' (pos 1)");
        }
        if (dictGiven && (dictionary == null || !dictionary.getType().matches(PyType.DICT))) {
            throw Slots.typeError("time.struct_time() takes a dict as second arg, if any");
        }
        List<PyObject> given = drain(sequence);
        int count = given.size();
        if (count < FIELDS.length) {
            throw Slots.typeError(
                    "time.struct_time() takes an at least %d-sequence (%d-sequence given)",
                    FIELDS.length, count);
        }
        int maximum = FIELDS.length + HIDDEN.length;
        if (count > maximum) {
            throw Slots.typeError(
                    "time.struct_time() takes an at most %d-sequence (%d-sequence given)",
                    maximum, count);
        }
        PyObject[] items = new PyObject[FIELDS.length];
        for (int i = 0; i < items.length; i++) {
            items[i] = given.get(i);
        }
        PyObject[] hidden = {PyNone.INSTANCE, PyNone.INSTANCE};
        for (int i = FIELDS.length; i < count; i++) {
            hidden[i - FIELDS.length] = given.get(i);
        }
        if (dictGiven) {
            PyDict map = (PyDict) dictionary;
            int found = 0;
            for (int i = count; i < maximum; i++) {
                String name = HIDDEN[i - FIELDS.length];
                PyObject value = map.get(PyStr.interned(name));
                if (value != null) {
                    hidden[i - FIELDS.length] = value;
                    found++;
                }
            }
            if (map.size() > found) {
                throw Slots.typeError(
                        "time.struct_time() got duplicate or unexpected field name(s)");
            }
        }
        return new PyStructTime(items, hidden[0], hidden[1]);
    }

    private static List<PyObject> drain(PyObject sequence) {
        List<PyObject> items = new ArrayList<>();
        PyIterator iterator;
        try {
            iterator = Slots.iterator(sequence);
        } catch (PyRaise raise) {
            throw raise;
        }
        for (PyObject item = iterator.nextOrNull(); item != null; item = iterator.nextOrNull()) {
            items.add(item);
        }
        return items;
    }

    private static PyTuple matchArguments() {
        PyObject[] names = new PyObject[FIELDS.length];
        for (int i = 0; i < names.length; i++) {
            names[i] = PyStr.interned(FIELDS[i]);
        }
        return PyTuple.of(names);
    }

    @Override
    public PyObject getAttr(String name) {
        PyObject filed = Members.filed(this, name);
        return filed == Slots.DECLINED ? super.getAttr(name) : filed;
    }

    @Override
    public PyObject setAttr(String name, PyObject value) {
        throw refused(name);
    }

    @Override
    public PyObject delAttr(String name) {
        throw refused(name);
    }

    private PyRaise refused(String name) {
        if (Members.filesField(this, name)) {
            return Slots.attributeError("readonly attribute");
        }
        String kind = getType().filedName();
        if (Members.files(this, name)) {
            return Slots.attributeError("'%s' object attribute '%s' is read-only", kind, name);
        }
        return Slots.attributeError(
                "'%s' object has no attribute '%s' and no __dict__ for setting new attributes",
                kind, name);
    }

    /** The nine items, each named: {@code time.struct_time(tm_year=..., ...)}. */
    @Override
    public String repr() {
        StringBuilder out = new StringBuilder(getType().filedName()).append('(');
        for (int i = 0; i < FIELDS.length; i++) {
            if (i > 0) {
                out.append(", ");
            }
            out.append(FIELDS[i]).append('=').append(at(i).repr());
        }
        return out.append(')').toString();
    }

    /**
     * {@code __reduce__}: {@code (cls, (tuple, {'tm_zone': ..., 'tm_gmtoff': ...}))}.
     *
     * <p>The dictionary is always present, and both names are in it even where the value is
     * {@code None} — {@code structseq_reduce} writes the pair unconditionally.
     */
    private static PyObject reduced(PyObject self) {
        PyStructTime time = (PyStructTime) self;
        PyDict extras = PyDict.empty();
        extras.put(PyStr.interned("tm_zone"), time.zone);
        extras.put(PyStr.interned("tm_gmtoff"), time.offset);
        return PyTuple.of(self.getType(), PyTuple.of(PyTuple.of(time.elements()), extras));
    }

    /** {@code __replace__(**changes)}: a copy with the named fields swapped for the values given. */
    private static PyObject replaced(PyObject self, PyObject[] args, String[] kwNames) {
        if (Arguments.positional(args, kwNames) > 0) {
            throw Slots.typeError("__replace__() takes no positional arguments");
        }
        PyStructTime time = (PyStructTime) self;
        PyObject[] visible = time.elements().clone();
        PyObject[] hidden = {time.zone, time.offset};
        java.util.List<PyObject> unexpected = new java.util.ArrayList<>();
        if (kwNames != null) {
            for (int i = 0; i < kwNames.length; i++) {
                int field = indexOf(FIELDS, kwNames[i]);
                if (field >= 0) {
                    visible[field] = args[i];
                    continue;
                }
                field = indexOf(HIDDEN, kwNames[i]);
                if (field >= 0) {
                    hidden[field] = args[i];
                } else {
                    unexpected.add(PyStr.of(kwNames[i]));
                }
            }
        }
        if (!unexpected.isEmpty()) {
            throw Slots.typeError(
                    "Got unexpected field name(s): %s", PyList.of(unexpected.toArray(new PyObject[0])));
        }
        return new PyStructTime(visible, hidden[0], hidden[1]);
    }

    /** Which entry of a name table is {@code name}, or -1 where it names nothing. */
    private static int indexOf(String[] names, String name) {
        for (int i = 0; i < names.length; i++) {
            if (names[i].equals(name)) {
                return i;
            }
        }
        return -1;
    }
}
