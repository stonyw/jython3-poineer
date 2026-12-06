package org.python.core;

/**
 * {@code _sre.SRE_Scanner}, the cursor {@code Pattern.scanner} hands out: each {@code match} or
 * {@code search} reads from the last stopping point and moves it past the match it found.
 */
final class PySreScanner extends PyObject {

    private static final Members METHODS = Members.of(PyType.SRE_SCANNER)
            .addNoArgument("match", self -> ((PySreScanner) self).step(0))
            .addNoArgument("search", self -> ((PySreScanner) self).step(2));

    private final PySrePattern pattern;
    private final PyObject subject;
    private final int endpos;
    private int pos;

    PySreScanner(PySrePattern pattern, PyObject subject, int pos, int endpos) {
        super(PyType.SRE_SCANNER);
        this.pattern = pattern;
        this.subject = subject;
        this.pos = pos;
        this.endpos = endpos;
    }

    private PyObject step(int kind) {
        if (pos > endpos) {
            return PyNone.INSTANCE;
        }
        PyObject found = pattern.match(
                new PyObject[] {subject, PyInt.of(pos), PyInt.of(endpos)}, null, kind);
        if (found instanceof PySreMatch match) {
            int end = match.endOf(0);
            // A zero-width match at the cursor still has to move it, or the next search repeats it.
            pos = end == pos ? end + 1 : end;
        }
        return found;
    }
}
