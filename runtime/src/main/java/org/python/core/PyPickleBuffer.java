package org.python.core;

/**
 * {@code pickle.PickleBuffer}: a buffer handed out of band by a protocol-5 pickle, or taken from one.
 *
 * <p>The reference builds this type in {@code _pickle.c} beside the pickler; here the pickler is the
 * Python engine ({@link PickleModule} says why), so the type is the one piece that is written in Java:
 * it has to export a buffer, and this runtime's buffer protocol reads a value's Java class rather than
 * a Python-level {@code __buffer__}. A value made from {@code b"abc"} answers those octets to
 * {@code bytes()}, {@code bytearray()} and {@code memoryview()}, and {@code raw()} answers a
 * {@code memoryview} over them.
 *
 * <p>What it deliberately is not is a sequence: {@code len(pb)}, {@code pb[0]} and iteration are the
 * {@code TypeError} the reference gives, which a {@code memoryview} subclass would have got wrong. It
 * also keeps its own released flag, because the sentence a read after {@code release()} raises names a
 * {@code PickleBuffer} rather than a {@code memoryview}.
 */
final class PyPickleBuffer extends PyObject {

    /** The view over the source, until {@code release()} clears it. */
    private PyMemoryView view;

    private PyPickleBuffer(PyMemoryView view) {
        super(PyType.PICKLE_BUFFER);
        this.view = view;
    }

    /** {@code PickleBuffer(source)}: a view over whatever buffer {@code source} exports. */
    static PyObject called(PyObject[] args, String[] keywordNames) {
        Arguments.between("PickleBuffer", args, keywordNames, 1, 1);
        return new PyPickleBuffer(PyMemoryView.of(args[0]));
    }

    /** The view, or the sentence a read after {@code release()} raises. */
    private PyMemoryView opened() {
        if (view == null) {
            throw Slots.valueError("operation forbidden on released PickleBuffer object");
        }
        return view;
    }

    /** What {@code bytes(pb)}, {@code bytearray(pb)} and {@code memoryview(pb)} copy from. */
    PyMemoryView view() {
        return opened();
    }

    /** The octets, in the reference's order: a PickleBuffer exports one basic C-contiguous run. */
    PyBytes octets() {
        return opened().toBytes("C");
    }

    /** The copy {@code raw()} answers, which shares the source but is its own header. */
    PyMemoryView rawView() {
        return opened().exportedCopy();
    }

    /** A PickleBuffer compares and hashes by identity, like every object without {@code __eq__}. */
    @Override
    public long hash() {
        return identityHash();
    }

    static {
        Members.of(PyType.PICKLE_BUFFER)
                .addNoArgument("raw", self -> ((PyPickleBuffer) self).rawView())
                .addNoArgument("release", self -> {
                    ((PyPickleBuffer) self).view = null;
                    return PyNone.INSTANCE;
                });
    }
}
