package org.python.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The seven cursors the two hash tables hand out, which are one book filed seven times.
 *
 * <p>CPython writes the book twice and points the types at it. {@code dictiter_methods} ({@code
 * Objects/dictobject.c:5211}) is the {@code tp_methods} of all six dict cursors — the three that read the
 * table forwards, made by {@code dict_iter} ({@code :4978}), {@code dictvalues_iter} ({@code :6703}) and
 * {@code dictitems_iter} ({@code :6591}), and the three that read it backwards, which are the same struct
 * started at the last entry and share one {@code tp_iternext} that asks its own type which of the three to
 * hand back ({@code :5840}) — and {@code setiter_methods} ({@code Objects/setobject.c:895}) is the table of
 * the one {@code set_iterator}, which {@code set} and {@code frozenset} share, and which a {@code
 * mappingproxy} hands out for its own keys by asking the dictionary underneath. Both tables are two {@code
 * PyMethodDef} rows, the estimate and the pickle, and neither has a {@code __setstate__} beside them: a
 * cursor over a hash table is a position in a table that may have been rebuilt since, so there is nothing
 * to put back.
 *
 * <p>What the two C structs hold is a pointer, a position, a count and the count the table had when the
 * cursor was made — {@code di_dict}, {@code di_pos}, {@code len}, {@code di_used}, and the set's four with
 * {@code si_} in front. The last of the four is why these cursors are the ones that complain: every step
 * compares it against the live size and refuses when they have parted, and the refusal marks the cursor
 * {@code -1}, which no later change to the table can talk out of being a refusal.
 *
 * <p>The dict cursor reads the dictionary's <em>slots</em> — the entry array {@code dk_nentries} measures,
 * tombstones and all — because {@code di_pos} is a position in that array and not an index into the keys
 * that are still there. That is what lets a reversed cursor that outlived a {@code clear()} stop instead of
 * walking a rebuilt table, and what lets one still inside the rebuilt table say the keys changed when it
 * reaches an entry its remaining count no longer expected. The set cursor has no such array here, so it
 * still walks the elements a snapshot took, and only the size guard can stop it.
 */
final class HashIterators {

    /** {@code length_hint_doc}, written once in each of the two files that needs it. */
    private static final String LENGTH_HINT_DOC =
            "Private method returning an estimate of len(list(it)).";

    /** {@code reduce_doc}, the same sentence as the sequence cursors' and for the same reason. */
    private static final String REDUCE_DOC = "Return state information for pickling.";

    /** Which of the three things a dict cursor hands out; the set cursor has only one. */
    private static final int KEY = 0;
    private static final int VALUE = 1;
    private static final int ITEM = 2;

    /**
     * The two rows of one {@code Xiter_methods} list.
     *
     * <p>{@code __iter__} and {@code __next__} are not here: they are slot wrappers, which {@code TypeDict}
     * files beside these from the value's own slots, as it does for the range's and the sequences' cursors.
     * There is no third row either — none of the seven C types can be restarted from a saved state.
     */
    private static Members book(PyType owner) {
        return Members.of(owner)
                .addNoArgument(
                        "__length_hint__", LENGTH_HINT_DOC, self -> ((Cursor) self).hint())
                .addNoArgument("__reduce__", REDUCE_DOC, self -> ((Cursor) self).reduce());
    }

    private static final Members KEYS = book(PyType.DICT_KEY_ITERATOR);
    private static final Members VALUES = book(PyType.DICT_VALUE_ITERATOR);
    private static final Members ITEMS = book(PyType.DICT_ITEM_ITERATOR);
    private static final Members KEYS_BACK = book(PyType.DICT_REVERSE_KEY_ITERATOR);
    private static final Members VALUES_BACK = book(PyType.DICT_REVERSE_VALUE_ITERATOR);
    private static final Members ITEMS_BACK = book(PyType.DICT_REVERSE_ITEM_ITERATOR);
    private static final Members SET = book(PyType.SET_ITERATOR);

    private HashIterators() {
    }

    /** {@code dict_iter} and {@code dictkeys_iter}: the keys in the order they were written. */
    static PyIterator keys(PyDict source) {
        return new DictCursor(PyType.DICT_KEY_ITERATOR, source, KEY, false);
    }

    /** {@code dictvalues_iter}: the values in that order. */
    static PyIterator values(PyDict source) {
        return new DictCursor(PyType.DICT_VALUE_ITERATOR, source, VALUE, false);
    }

    /** {@code dictitems_iter}: the pairs, each built as the step that hands it out reaches it. */
    static PyIterator items(PyDict source) {
        return new DictCursor(PyType.DICT_ITEM_ITERATOR, source, ITEM, false);
    }

    /** {@code dict.__reversed__}: the keys from the last entry of the table back to the first. */
    static PyIterator backwardsKeys(PyDict source) {
        return new DictCursor(PyType.DICT_REVERSE_KEY_ITERATOR, source, KEY, true);
    }

    /** The values of {@code reversed(d.values())}, read from the tail of the table. */
    static PyIterator backwardsValues(PyDict source) {
        return new DictCursor(PyType.DICT_REVERSE_VALUE_ITERATOR, source, VALUE, true);
    }

    /** The pairs of {@code reversed(d.items())}, read from the tail of the table. */
    static PyIterator backwardsItems(PyDict source) {
        return new DictCursor(PyType.DICT_REVERSE_ITEM_ITERATOR, source, ITEM, true);
    }

    /** {@code set_iter}: the one cursor two set types and a window's keys all hand out. */
    static PyIterator over(PySet source) {
        return new SetCursor(PyType.SET_ITERATOR, source, source.elements());
    }

    /**
     * CPython's four words: a table, a position in it, the count still to hand out, and the size the table
     * had when the cursor was made.
     */
    private abstract static class Cursor extends PyIterator {

        /** {@code di_dict} and {@code si_set}: null once a step has run past the last entry. */
        PyObject source;

        /** The entries a set cursor walks; null for a dict cursor, which reads the table instead. */
        final PyObject[] itinerary;

        /** {@code di_used} and {@code si_used}: {@code -1} once a step has refused the table. */
        int used;

        /** {@code di_pos} and {@code si_pos}: the next entry for a forward cursor, the last for a reverse. */
        int at;

        /** {@code di->len}: the count still expected, which is what an unexpected entry overshoots. */
        int left;

        /** Which of the seven walks this is. */
        final int kind;

        /** Whether the walk reads the table from its tail. */
        final boolean backward;

        Cursor(PyType type, PyObject source, PyObject[] itinerary, int kind, boolean backward) {
            super(type);
            this.source = source;
            this.itinerary = itinerary;
            this.kind = kind;
            this.backward = backward;
            this.used = count();
        }

        @Override
        public PyObject getAttr(String name) {
            return Members.find(this, name);
        }

        @Override
        public String repr() {
            return "<" + getType().name() + " object at 0x"
                    + Integer.toHexString(System.identityHashCode(this)) + ">";
        }

        /** What a dict cursor hands out for the entry it reached. */
        abstract PyObject compose(PyObject key, PyObject value);

        /**
         * {@code ma_used} or {@code so->used}: the count the C guard compares its captured one against.
         *
         * <p>Only a size, which is the whole of what a cursor here notices at the guard: writing a value
         * over a key that is already in the table moves nothing and is not complained about, and a table
         * cut down and rebuilt to the same count is not a size change — it is the walk that then finds an
         * entry its count no longer expected, which is the second message.
         */
        final int count() {
            return source instanceof PyDict dict ? dict.size() : ((PySet) source).size();
        }

        /** Which of the two files wrote the refusal this cursor makes. */
        final String refusal() {
            return source instanceof PyDict
                    ? "dictionary changed size during iteration"
                    : "Set changed size during iteration";
        }

        /** {@code dictiter_len} and {@code setiter_len}: the count, or nought once the two have parted. */
        PyObject hint() {
            if (source == null || used != count()) {
                return PyInt.of(0);
            }
            return PyInt.of(itinerary != null ? Math.max(0, itinerary.length - at) : left);
        }

        /**
         * {@code "N(N)"} over a list of what the walk still has, which is the one payload shape of the
         * seven: {@code dictiter_reduce} and {@code setiter_reduce} are the same six lines.
         *
         * <p>The list is made by driving a <em>copy</em> of the cursor through {@code PySequence_List}, so
         * the cursor a program holds is neither consumed by the question nor marked by the refusal it may
         * bring back — the copy is the one that runs out, or the one that says the table changed.
         */
        PyObject reduce() {
            PyObject[] rest = reported();
            return PyTuple.of(PyRuntime.builtin("iter"), PyTuple.of(PyList.of(rest)));
        }

        /** The rest of the walk, asked the way {@code PySequence_List} asks it and without marking. */
        private PyObject[] reported() {
            if (source == null) {
                return new PyObject[0];
            }
            if (used != count()) {
                throw Slots.runtimeError(refusal());
            }
            if (itinerary != null) {
                return Arrays.copyOfRange(itinerary, at, itinerary.length);
            }
            PyDict dict = (PyDict) source;
            List<PyObject> rest = new ArrayList<>();
            int index = at;
            int entries = dict.entryCount();
            int budget = left;
            while (true) {
                if (backward) {
                    if (index < 0 || index >= entries) {
                        break;
                    }
                    while (index >= 0 && dict.slotAt(index) == null) {
                        index--;
                    }
                    if (index < 0) {
                        break;
                    }
                } else {
                    while (index < entries && dict.slotAt(index) == null) {
                        index++;
                    }
                    if (index >= entries) {
                        break;
                    }
                }
                if (budget == 0) {
                    throw Slots.runtimeError("dictionary keys changed during iteration");
                }
                PyObject[] slot = dict.slotAt(index);
                rest.add(compose(slot[0], slot[1]));
                budget--;
                index = backward ? index - 1 : index + 1;
            }
            return rest.toArray(new PyObject[0]);
        }

        /**
         * The step, in the order C writes it: a spent cursor stops without asking anything, a table that
         * has changed size is refused and the refusal kept, and only then is the position read.
         */
        @Override
        public final PyObject nextOrNull() {
            if (source == null) {
                return null;
            }
            if (used != count()) {
                used = -1;
                throw Slots.runtimeError(refusal());
            }
            if (itinerary != null) {
                if (at >= itinerary.length) {
                    source = null;
                    return null;
                }
                return itinerary[at++];
            }
            PyDict dict = (PyDict) source;
            int index = at;
            int entries = dict.entryCount();
            if (backward) {
                if (index < 0 || index >= entries) {
                    source = null;
                    return null;
                }
                while (index >= 0 && dict.slotAt(index) == null) {
                    index--;
                }
                if (index < 0) {
                    source = null;
                    return null;
                }
            } else {
                while (index < entries && dict.slotAt(index) == null) {
                    index++;
                }
                if (index >= entries) {
                    source = null;
                    return null;
                }
            }
            // An entry is here, but the count this cursor captured said there would be no more: the table
            // was cut down and rebuilt, and the keys below this position are not the ones it started on.
            if (left == 0) {
                source = null;
                throw Slots.runtimeError("dictionary keys changed during iteration");
            }
            PyObject[] slot = dict.slotAt(index);
            at = backward ? index - 1 : index + 1;
            left--;
            return compose(slot[0], slot[1]);
        }
    }

    /** The six dict cursors, which share the table walk and differ only in what an entry becomes. */
    private static final class DictCursor extends Cursor {

        DictCursor(PyType type, PyDict source, int kind, boolean backward) {
            super(type, source, null, kind, backward);
            this.left = source.size();
            this.at = backward ? source.entryCount() - 1 : 0;
        }

        @Override
        PyObject compose(PyObject key, PyObject value) {
            return switch (kind) {
                case KEY -> key;
                case VALUE -> value;
                default -> PyTuple.of(key, value);
            };
        }
    }

    /**
     * The one set cursor.
     *
     * <p>It walks the elements a snapshot took, because this runtime keeps no entry array for a set; the
     * size guard is the only one CPython's set cursor makes as well.
     */
    private static final class SetCursor extends Cursor {

        SetCursor(PyType type, PySet source, PyObject[] elements) {
            super(type, source, elements, KEY, false);
        }

        @Override
        PyObject compose(PyObject key, PyObject value) {
            return key;
        }
    }
}
