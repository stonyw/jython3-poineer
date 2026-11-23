package org.python.core;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * {@code posix.uname_result}: the five fields {@code os.uname()} answers with.
 *
 * <p>It is a struct sequence like {@link PyTerminalSize}, so the value is a plain {@link PyTuple} whose
 * items are also readable by name. {@code platform.mac_ver} reads {@code .machine} through this type,
 * and the reference's test suites build one from a tuple to check what {@code platform} does with it.
 *
 * <p>The values themselves come from {@code uname(1)}, the same source glibc and macOS's libc read in
 * {@code uname(2)}: the JVM's {@code os.name}/{@code os.version} properties report the product version
 * on macOS ({@code 26.5.1}), not the kernel release ({@code 25.5.0}) the reference prints, so a
 * faithful answer cannot be built from them. A machine with no {@code uname} binary falls back to those
 * properties rather than losing the function altogether.
 */
public final class PyUnameResult extends PyTuple {

    /** The names the five items are filed under, in item order. */
    static final String[] FIELDS = {"sysname", "nodename", "release", "version", "machine"};

    private static final String[] FIELD_DOCS = {
        "operating system name",
        "name of machine on network (implementation-defined)",
        "operating system release",
        "operating system version",
        "hardware identifier"
    };

    /** The type's dictionary: five fields and the four values every struct sequence carries. */
    private static final Members METHODS = Members.of(PyType.UNAME_RESULT)
            .addNoArgument("__reduce__", PyUnameResult::reduced)
            .addField("sysname", FIELD_DOCS[0])
            .addField("nodename", FIELD_DOCS[1])
            .addField("release", FIELD_DOCS[2])
            .addField("version", FIELD_DOCS[3])
            .addField("machine", FIELD_DOCS[4])
            .addValue("__doc__", PyType.UNAME_RESULT.getAttr("__doc__"))
            .addValue("n_sequence_fields", PyInt.of(FIELDS.length))
            .addValue("n_fields", PyInt.of(FIELDS.length))
            .addValue("n_unnamed_fields", PyInt.of(0))
            .addValue("__match_args__", matchArguments());

    private PyUnameResult(PyObject[] items) {
        super(items, PyType.UNAME_RESULT);
    }

    /** {@code os.uname()}: what the operating system says about itself right now. */
    static PyUnameResult current() {
        String[] fields = readUname();
        PyObject[] items = new PyObject[FIELDS.length];
        for (int i = 0; i < items.length; i++) {
            items[i] = PyStr.of(fields[i]);
        }
        return new PyUnameResult(items);
    }

    /** {@code os.uname_result(sequence, /)}: one sequence of exactly five items. */
    static PyObject called(PyObject[] args, String[] keywordNames) {
        PyObject[] values = Arguments.unpackKeywords(
                "structseq", args, keywordNames, new String[] {"sequence"}, 1, 1);
        List<PyObject> sequence;
        try {
            sequence = drain(values[0]);
        } catch (PyRaise notASequence) {
            throw Slots.typeError("constructor requires a sequence");
        }
        if (sequence.size() != FIELDS.length) {
            throw Slots.typeError(
                    "posix.uname_result() takes a %d-sequence (%d-sequence given)",
                    FIELDS.length, sequence.size());
        }
        return new PyUnameResult(sequence.toArray(new PyObject[0]));
    }

    private static List<PyObject> drain(PyObject sequence) {
        List<PyObject> items = new ArrayList<>();
        PyIterator iterator = Slots.iterator(sequence);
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

    /**
     * The five strings {@code uname -snrvm} prints, in that order.
     *
     * <p>The kernel's version field contains spaces, so the last token is the machine and everything
     * between the release and the machine is the version. Every uname that answers {@code -snrvm}
     * prints the fields in the same order; the fallback keeps {@code os.uname} available on machines
     * where neither path names a binary.
     */
    private static String[] readUname() {
        for (String binary : new String[] {"/usr/bin/uname", "/bin/uname"}) {
            if (Files.isExecutable(Path.of(binary))) {
                String[] parsed = runUname(binary);
                if (parsed != null) {
                    return parsed;
                }
            }
        }
        return fallback();
    }

    private static String[] runUname(String binary) {
        try {
            Process process = new ProcessBuilder(binary, "-snrvm").start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (process.waitFor() != 0) {
                return null;
            }
            String[] tokens = output.trim().split("\\s+");
            if (tokens.length < 5) {
                return null;
            }
            String version = String.join(" ", List.of(tokens).subList(3, tokens.length - 1));
            return new String[] {
                tokens[0], tokens[1], tokens[2], version, tokens[tokens.length - 1]
            };
        } catch (IOException | InterruptedException unavailable) {
            if (unavailable instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return null;
        }
    }

    /** What the JVM's own properties can still say when no {@code uname} binary answers. */
    private static String[] fallback() {
        String system = System.getProperty("os.name", "");
        String sysname = system.startsWith("Mac") ? "Darwin" : system.replace(" ", "");
        String nodename;
        try {
            nodename = InetAddress.getLocalHost().getHostName();
        } catch (IOException unknown) {
            nodename = "localhost";
        }
        String release = System.getProperty("os.version", "");
        String arch = System.getProperty("os.arch", "");
        String machine = switch (arch) {
            case "aarch64", "arm64" -> "arm64";
            case "amd64", "x86_64" -> "x86_64";
            default -> arch;
        };
        return new String[] {sysname, nodename, release, release, machine};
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

    /** The five items, each named: {@code posix.uname_result(sysname='Darwin', ...)}. */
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

    /** {@code __reduce__}: {@code (cls, (tuple, {}))}, the empty dictionary included. */
    private static PyObject reduced(PyObject self) {
        PyUnameResult uname = (PyUnameResult) self;
        return PyTuple.of(uname.getType(), PyTuple.of(PyTuple.of(uname.elements()), PyDict.empty()));
    }
}
