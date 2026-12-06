package org.python.core;

/**
 * {@code os.stat_result}: the named sequence {@code os.stat} and {@code os.lstat} answer with.
 *
 * <p>It is a structseq of ten visible items — mode, inode, device, link count, owner, group, size and
 * the three timestamps — and twelve more named fields beside them: the float forms of the three times,
 * their nanosecond forms, the block sizes, the device of the special file and the birth time. The
 * reference's macOS table marks the last three visible items as <em>unnamed</em>, which is why
 * {@code n_unnamed_fields} is three and {@code __match_args__} stops after {@code st_size}.
 */
public final class PyStatResult extends PyTuple {

    /**
     * The block size this runtime reports for every descriptor, which is also what
     * {@code _io.FileIO._blksize} answers: the JDK exposes no {@code st_blksize}, so the table
     * carries the value a macOS file system gives.
     */
    static final int BLKSIZE = 4096;

    /** The seven visible items that carry a name; items 7–9 are the unnamed timestamps. */
    private static final String[] VISIBLE_NAMES = {
        "st_mode", "st_ino", "st_dev", "st_nlink", "st_uid", "st_gid", "st_size"
    };

    /**
     * The twelve named fields beyond the visible items, in the reference's macOS table order:
     * {@code st_atime}, {@code st_mtime}, {@code st_ctime}, their nanosecond forms, the block sizes,
     * the special-file device, the flags, the generation and the birth time.
     */
    private static final String[] HIDDEN = {
        "st_atime", "st_mtime", "st_ctime",
        "st_atime_ns", "st_mtime_ns", "st_ctime_ns",
        "st_blksize", "st_blocks", "st_rdev", "st_flags", "st_gen", "st_birthtime"
    };

    /** How many items the tuple exposes: the seven named ones and the three unnamed timestamps. */
    private static final int SEQUENCE_FIELDS = 10;

    private static final Members METHODS = Members.of(PyType.STAT_RESULT)
            .addNoArgument("__reduce__", PyStatResult::reduced)
            .add("__replace__",
                    "Return a copy of the structure with new values for the specified fields.",
                    PyStatResult::replaced)
            .addField("st_mode", "protection bits.")
            .addField("st_ino", "inode number.")
            .addField("st_dev", "device.")
            .addField("st_nlink", "number of hard links.")
            .addField("st_uid", "user ID of owner.")
            .addField("st_gid", "group ID of owner.")
            .addField("st_size", "total size, in bytes.")
            // Every item from index 7 up reads a hidden field, because the reference's member table
            // packs the named fields and the visible timestamps are unnamed.
            .addField("st_atime", "time of last access.",
                    self -> ((PyStatResult) self).hidden(0))
            .addField("st_mtime", "time of last modification.",
                    self -> ((PyStatResult) self).hidden(1))
            .addField("st_ctime", "time of last change.",
                    self -> ((PyStatResult) self).hidden(2))
            .addField("st_atime_ns", "time of last access in nanoseconds",
                    self -> ((PyStatResult) self).hidden(3))
            .addField("st_mtime_ns", "time of last modification in nanoseconds",
                    self -> ((PyStatResult) self).hidden(4))
            .addField("st_ctime_ns", "time of last change in nanoseconds",
                    self -> ((PyStatResult) self).hidden(5))
            .addField("st_blksize", "blocksize for filesystem I/O",
                    self -> ((PyStatResult) self).hidden(6))
            .addField("st_blocks", "number of blocks allocated",
                    self -> ((PyStatResult) self).hidden(7))
            .addField("st_rdev", "device type (if inode device).",
                    self -> ((PyStatResult) self).hidden(8))
            .addField("st_flags", "user defined flags for file",
                    self -> ((PyStatResult) self).hidden(9))
            .addField("st_gen", "generation number",
                    self -> ((PyStatResult) self).hidden(10))
            .addField("st_birthtime", "time of creation",
                    self -> ((PyStatResult) self).hidden(11))
            .addValue("__doc__", PyType.STAT_RESULT.getAttr("__doc__"))
            .addValue("n_sequence_fields", PyInt.of(SEQUENCE_FIELDS))
            .addValue("n_fields", PyInt.of(SEQUENCE_FIELDS + HIDDEN.length))
            .addValue("n_unnamed_fields", PyInt.of(3))
            .addValue("__match_args__", matchArguments());

    /** The twelve named fields beyond the visible items; a value built from a sequence may hold None. */
    private final PyObject[] hidden;

    private PyStatResult(PyObject[] items, PyObject[] hidden) {
        super(items, PyType.STAT_RESULT);
        this.hidden = hidden;
    }

    /** A value the file system read, with the fields the ten items cannot hold. */
    static PyStatResult of(
            PyObject[] items, long atimeNs, long mtimeNs, long ctimeNs, long birthtimeNs, long rdev) {
        PyObject[] hidden = {
            PyFloat.of(atimeNs / 1_000_000_000.0),
            PyFloat.of(mtimeNs / 1_000_000_000.0),
            PyFloat.of(ctimeNs / 1_000_000_000.0),
            PyInt.of(atimeNs),
            PyInt.of(mtimeNs),
            PyInt.of(ctimeNs),
            PyInt.of(BLKSIZE),
            PyInt.of(0),
            PyInt.of(rdev),
            PyInt.of(0),
            PyInt.of(0),
            PyFloat.of(birthtimeNs / 1_000_000_000.0),
        };
        return new PyStatResult(items, hidden);
    }

    /**
     * {@code os.stat_result(sequence[, dict])}: ten through twenty-two items, then the named extras.
     *
     * <p>The reference keeps each item as the object it was handed, so a sequence of lists produces a
     * {@code stat_result} whose items are those lists. A dictionary only fills fields the sequence did
     * not reach, and a leftover name is refused as a duplicate.
     */
    static PyObject called(PyObject[] args, PyTuple keywordNames) {
        int keywords = keywordNames == null ? 0 : keywordNames.size();
        int positional = args.length - keywords;
        if (positional > 2) {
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
            throw Slots.typeError("os.stat_result() takes a dict as second arg, if any");
        }
        java.util.List<PyObject> given = new java.util.ArrayList<>();
        PyIterator iterator = Slots.iterator(sequence);
        for (PyObject item = iterator.nextOrNull(); item != null; item = iterator.nextOrNull()) {
            given.add(item);
        }
        int count = given.size();
        if (count < SEQUENCE_FIELDS) {
            throw Slots.typeError(
                    "os.stat_result() takes an at least %d-sequence (%d-sequence given)",
                    SEQUENCE_FIELDS, count);
        }
        int maximum = SEQUENCE_FIELDS + HIDDEN.length;
        if (count > maximum) {
            throw Slots.typeError(
                    "os.stat_result() takes an at most %d-sequence (%d-sequence given)",
                    maximum, count);
        }
        PyObject[] items = new PyObject[SEQUENCE_FIELDS];
        for (int i = 0; i < items.length; i++) {
            items[i] = given.get(i);
        }
        PyObject[] hidden = new PyObject[HIDDEN.length];
        java.util.Arrays.fill(hidden, PyNone.INSTANCE);
        for (int i = SEQUENCE_FIELDS; i < count; i++) {
            hidden[i - SEQUENCE_FIELDS] = given.get(i);
        }
        if (dictGiven) {
            PyDict map = (PyDict) dictionary;
            int found = 0;
            for (int i = count; i < maximum; i++) {
                String name = HIDDEN[i - SEQUENCE_FIELDS];
                PyObject value = map.get(PyStr.interned(name));
                if (value != null) {
                    hidden[i - SEQUENCE_FIELDS] = value;
                    found++;
                }
            }
            if (map.size() > found) {
                throw Slots.typeError(
                        "os.stat_result() got duplicate or unexpected field name(s)");
            }
        }
        // `statresult_new` copies the three visible timestamps into the named slots that a sequence
        // left empty, which is why `os.stat_result(range(10)).st_atime` is the integer 7.
        for (int i = 0; i < 3; i++) {
            if (hidden[i] == PyNone.INSTANCE) {
                hidden[i] = items[7 + i];
            }
        }
        return new PyStatResult(items, hidden);
    }

    /** {@code __reduce__}: the visible items and a dictionary of the twelve named extras. */
    private static PyObject reduced(PyObject self) {
        PyStatResult result = (PyStatResult) self;
        PyDict extras = PyDict.empty();
        for (int i = 0; i < HIDDEN.length; i++) {
            extras.put(PyStr.interned(HIDDEN[i]), result.hidden[i]);
        }
        return PyTuple.of(self.getType(),
                PyTuple.of(PyTuple.of(result.elements()), extras));
    }

    /** A structseq with unnamed fields has no meaningful {@code __replace__}. */
    private static PyObject replaced(PyObject self, PyObject[] args, String[] kwNames) {
        throw Slots.typeError(
                "__replace__() is not supported for os.stat_result because it has unnamed field(s)");
    }

    private static PyTuple matchArguments() {
        PyObject[] names = new PyObject[VISIBLE_NAMES.length];
        for (int i = 0; i < names.length; i++) {
            names[i] = PyStr.interned(VISIBLE_NAMES[i]);
        }
        return PyTuple.of(names);
    }

    /** One of the twelve named fields beyond the visible items. */
    private PyObject hidden(int index) {
        return hidden[index];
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
                kind,
                name);
    }

    /**
     * The ten visible items, each named: the seven named items then the three timestamps, whose names
     * are the first three hidden fields — which is what the reference's packed member table prints.
     */
    @Override
    public String repr() {
        StringBuilder out = new StringBuilder(getType().filedName()).append('(');
        for (int i = 0; i < SEQUENCE_FIELDS; i++) {
            if (i > 0) {
                out.append(", ");
            }
            String name = i < VISIBLE_NAMES.length
                    ? VISIBLE_NAMES[i]
                    : HIDDEN[i - VISIBLE_NAMES.length];
            out.append(name).append('=').append(at(i).repr());
        }
        return out.append(')').toString();
    }
}
