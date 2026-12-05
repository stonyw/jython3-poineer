package org.python.core;

/**
 * A cell: the box a variable shared between scopes lives in.
 *
 * A frame's variable slot holds either the value or, once {@code MAKE_CELL} has run on it, a cell
 * containing the value. Both {@code LOAD_FAST} and {@code LOAD_DEREF} accept either, and which one
 * they hand out differs: {@code LOAD_DEREF} reads through the box, {@code LOAD_FAST} hands the box
 * itself over — which is how a closure tuple of cells gets built by ordinary-looking code.
 */
public final class PyCell extends PyObject {

    private PyObject value;

    PyCell(PyObject value) {
        super(PyType.CELL);
        this.value = value;
    }

    /**
     * The box's content, or null when it is empty.
     *
     * An empty cell is reachable: read a shared variable before its scope has bound it. The name of
     * the variable is not known here — only the frame that indexes the cell does — so the reading
     * code raises, with {@link Frame} as the place that can spell the message out.
     */
    public PyObject value() {
        return value;
    }

    public boolean empty() {
        return value == null;
    }

    public void set(PyObject value) {
        this.value = value;
    }

    /**
     * Cells compare by what they hold, and an empty cell comes before anything — CPython's
     * {@code cell_compare_impl} over the two contents, with the two "is empty" flags standing in when
     * either side has none.
     */
    @Override
    public PyObject richCompare(CompareOp comparison, PyObject other) {
        if (!(other instanceof PyCell cell)) {
            return PyNotImplemented.INSTANCE;
        }
        if (value != null && cell.value != null) {
            return Slots.compare(comparison, value, cell.value);
        }
        // `Py_RETURN_RICHCOMPARE(b == NULL, a == NULL, op)`: the right operand's emptiness is the left
        // value and this cell's is the right value, which is what puts an empty cell first.
        int left = cell.value == null ? 1 : 0;
        int right = value == null ? 1 : 0;
        return PyBool.of(
                switch (comparison) {
                    case LT -> left < right;
                    case LE -> left <= right;
                    case GT -> left > right;
                    case GE -> left >= right;
                    case EQ -> left == right;
                    case NE -> left != right;
                });
    }

    @Override
    public String repr() {
        // `<cell at 0x…: int object at 0x…>`: both the box and its content name their address.
        StringBuilder sb = new StringBuilder("<cell at 0x");
        sb.append(Integer.toHexString(System.identityHashCode(this))).append(": ");
        if (value == null) {
            sb.append("empty");
        } else {
            sb.append(value.getType().name())
                    .append(" object at 0x")
                    .append(Integer.toHexString(System.identityHashCode(value)));
        }
        return sb.append('>').toString();
    }
}
