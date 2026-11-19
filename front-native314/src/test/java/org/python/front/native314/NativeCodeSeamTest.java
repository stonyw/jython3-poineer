package org.python.front.native314;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.python.core.CodeInstructions;
import org.python.core.Opcodes;
import org.python.core.PyCode;
import org.python.core.PyInt;
import org.python.core.PyModule;
import org.python.core.PyNativeFunction;
import org.python.core.PyNone;
import org.python.core.PyObject;
import org.python.core.PyRuntime;
import org.python.core.PyStr;
import org.python.core.PyTuple;
import org.python.core.Slots;

/**
 * The seam between a native code object and the runtime's interpreter.
 *
 * <p>{@link NativeCode} is only useful if the VM can run it without knowing which front end built
 * it. This test pins the three things that seam consists of, none of them a differential check
 * against CPython — the corpus already does that:
 *
 * <ol>
 *   <li>the {@link PyCode} answers are self-consistent, so a frame that reserves
 *       {@link PyCode#localCount()} slots and jumps where the instruction stream says never runs
 *       off the end: every local, constant and name index is inside the pool, every jump lands on
 *       an instruction, every handler names a real instruction and a stack level the frame has,
 *       and the three views of a unit — {@link CodeInstructions#unitOffsetAt},
 *       {@link CodeInstructions#lastiAt} and {@link CodeInstructions#lineAtLasti} — agree;
 *   <li>the runtime's own entry points accept it: {@code PyRuntime.execMain} runs it as
 *       {@code __main__} with the module attributes a launcher sets;
 *   <li>the attribute protocol serves it: {@code co_name} and friends, {@code __sizeof__} and
 *       {@code replace} all answer through {@code CodeMembers} and {@code Members}.
 * </ol>
 *
 * <p>Any {@code PyCode} answering (1) is runnable by this interpreter; that is what "the interface
 * is the seam" means, and why these checks never mention a code-object encoding.
 */
class NativeCodeSeamTest {

    private static final String NAME = "<seam>";

    /**
     * Every code object the corpus produces, at every nesting depth.
     *
     * <p>One dynamic test per source file, and the failure names the file plus the path to the
     * offending code object (e.g. {@code consts[1].consts[0]}), so a red seam check points at one
     * body instead of a corpus batch.
     */
    @TestFactory
    Stream<DynamicTest> everyCorpusCodeObjectKeepsThePyCodeContract()
            throws IOException, URISyntaxException {
        List<Path> sources = new ArrayList<>();
        sources.addAll(listPyFiles(resourceDir("/code/corpus/ok")));
        sources.addAll(listPyFiles(resourceDir("/code/corpus/err")));
        for (String mode : List.of("eval", "single", "exec")) {
            sources.addAll(listPyFiles(resourceDir("/code/modes/" + mode)));
        }
        return sources.stream()
                .map(source -> DynamicTest.dynamicTest(
                        label(source), () -> assertContract(source)));
    }

    /** {@code execMain} is the launcher's path: the code runs as {@code __main__}, not as a module. */
    @Test
    void execMainRunsNativeCodeAsMain() {
        String source = "print(__name__)\nprint(__file__)\nprint(__cached__)\n";
        NativeCode code = Compiler.compile(Parser.parse(source, "demo.py"), "demo.py");

        String out = capture(code, "/work/demo.py");

        assertThat(out).isEqualTo("__main__\n/work/demo.py\nNone\n");
        assertThat(Slots.repr(PyRuntime.mainModule().get("__file__"))).isEqualTo("'/work/demo.py'");
        assertThat(Slots.repr(PyRuntime.mainModule().get("__spec__"))).isEqualTo("None");
    }

    /** The runtime's attribute protocol answers a native object the way it answers a marshalled one. */
    @Test
    void codeAttributesAnswerThroughTheRuntimeSurface() {
        String source = "def f(a, /, b, *c, d=1, **e):\n    return a\n";
        NativeCode code = Compiler.compile(Parser.parse(source, "attrs.py"), "attrs.py");

        assertThat(Slots.repr(code.getAttr("co_name"))).isEqualTo("'<module>'");
        assertThat(Slots.repr(code.getAttr("co_filename"))).isEqualTo("'attrs.py'");
        assertThat(code.getAttr("co_consts")).isSameAs(code.constants());
        assertThat(code.getAttr("co_names")).isSameAs(code.names());
        assertThat(code.getAttr("co_varnames")).isSameAs(code.varNames());
        assertThat(Slots.repr(code.getAttr("co_nlocals"))).isEqualTo("" + code.varNames().size());
        assertThat(Slots.repr(code.getAttr("co_stacksize"))).isEqualTo("" + code.stackSize());

        PyObject size = Slots.call(code.getAttr("__sizeof__"), new PyObject[0], PyTuple.EMPTY);
        assertThat(size).isInstanceOf(PyInt.class);
        assertThat(((PyInt) size).getValue().intValue()).isGreaterThan(0);

        PyObject replaced = Slots.call(
                code.getAttr("replace"),
                new PyObject[] {PyStr.of("renamed")},
                PyTuple.of(PyStr.of("co_name")));
        assertThat(replaced).isInstanceOf(NativeCode.class);
        assertThat(Slots.repr(((NativeCode) replaced).getAttr("co_name"))).isEqualTo("'renamed'");
        assertThat(Slots.repr(code.getAttr("co_name"))).isEqualTo("'<module>'");
    }

    // ---------------------------------------------------------------- the contract walk

    private static void assertContract(Path source) throws IOException {
        String shown = label(source);
        NativeCode code = compile(source);
        check(shown, code, "");
        for (int i = 0; i < code.constants().size(); i++) {
            if (code.constants().at(i) instanceof NativeCode nested) {
                check(shown, nested, "consts[" + i + "]");
            }
        }
    }

    /**
     * What a frame assumes before it runs one body.
     *
     * <p>The checks are deliberately about the answers, not about this front end's packing: a
     * different {@code PyCode} that passes them can be run by the same driver, and one that fails
     * one of them would make a frame read or write outside the arrays it reserved.
     */
    private static void check(String shown, NativeCode code, String path) {
        String where = shown + (path.isEmpty() ? "" : " " + path) + " (" + code.name() + ")";
        CodeInstructions ins = code.instructions();
        int units = code.unitCount();

        require(units >= ins.length() && ins.length() >= 1,
                "%s: %d units cannot hold %d instructions", where, units, ins.length());
        require(code.localCount() == code.localNames().size(),
                "%s: localCount %d but localNames %d", where,
                code.localCount(), code.localNames().size());
        require(code.localCount() >= code.argCount() + code.kwOnlyArgCount(),
                "%s: %d slots cannot hold %d parameters", where,
                code.localCount(), code.argCount() + code.kwOnlyArgCount());
        require(code.stackSize() >= 1, "%s: stackSize %d", where, code.stackSize());
        Set<String> slots = new HashSet<>();
        for (int i = 0; i < code.localNames().size(); i++) {
            require(code.localNames().at(i) instanceof PyStr,
                    "%s: localNames[%d] is not a str", where, i);
            require(slots.add(((PyStr) code.localNames().at(i)).getValue()),
                    "%s: slot %d repeats the name %s", where, i, Slots.repr(code.localNames().at(i)));
        }

        int previousUnit = -1;
        for (int i = 0; i < ins.length(); i++) {
            int opcode = ins.opcodeAt(i);
            int arg = ins.argAt(i);
            require(Opcodes.valid(opcode), "%s: instruction %d has opcode %d", where, i, opcode);
            require(ins.unitOffsetAt(i) > previousUnit,
                    "%s: instruction %d is not after instruction %d", where, i, i - 1);
            require(ins.unitOffsetAt(i) < units,
                    "%s: instruction %d sits at unit %d of %d", where, i, ins.unitOffsetAt(i), units);
            require(ins.lastiAt(i) == 2 * ins.unitOffsetAt(i),
                    "%s: instruction %d reports lasti %d for unit %d", where, i,
                    ins.lastiAt(i), ins.unitOffsetAt(i));
            previousUnit = ins.unitOffsetAt(i);
            if (Opcodes.hasLocal(opcode) || Opcodes.hasFree(opcode)) {
                require(arg < code.localCount(),
                        "%s: %s at instruction %d names slot %d of %d", where,
                        Opcodes.name(opcode), i, arg, code.localCount());
            }
            if (Opcodes.hasConst(opcode)) {
                require(arg < code.constants().size(),
                        "%s: %s at instruction %d names constant %d of %d", where,
                        Opcodes.name(opcode), i, arg, code.constants().size());
            }
            if (Opcodes.hasName(opcode)) {
                require(nameIndex(opcode, arg) < code.names().size(),
                        "%s: %s at instruction %d names name %d of %d", where,
                        Opcodes.name(opcode), i, nameIndex(opcode, arg), code.names().size());
            }
            if (Opcodes.hasJump(opcode)) {
                int target = ins.jumpTargetAt(i);
                require(target >= 0 && target < ins.length(),
                        "%s: %s at instruction %d lands on %d of %d", where,
                        Opcodes.name(opcode), i, target, ins.length());
            }
        }

        for (int i = 0; i < ins.length(); i++) {
            PyCode.Handler handler = code.handlerFor(i);
            if (handler == null) {
                continue;
            }
            require(handler.targetIndex() >= 0 && handler.targetIndex() < ins.length(),
                    "%s: handler at instruction %d resumes at %d of %d", where,
                    i, handler.targetIndex(), ins.length());
            require(handler.stackLevel() >= 0 && handler.stackLevel() <= code.stackSize(),
                    "%s: handler at instruction %d keeps %d of %d values", where,
                    i, handler.stackLevel(), code.stackSize());
            int unwound = handler.stackLevel() + 1 + (handler.pushLasti() ? 1 : 0);
            require(unwound <= code.stackSize(),
                    "%s: handler at instruction %d unwinds to %d of %d values", where,
                    i, unwound, code.stackSize());
        }

        require(code.positions().size() == units,
                "%s: %d positions for %d units", where, code.positions().size(), units);
        int[] lineOfUnit = new int[units];
        java.util.Arrays.fill(lineOfUnit, -1);
        for (int i = 0; i < code.lineRanges().size(); i++) {
            PyTuple range = (PyTuple) code.lineRanges().at(i);
            int start = ((PyInt) range.at(0)).getValue().intValue();
            int end = ((PyInt) range.at(1)).getValue().intValue();
            int line = range.at(2) instanceof PyNone
                    ? -1
                    : ((PyInt) range.at(2)).getValue().intValue();
            require(start >= 0 && start < end && end <= 2 * units,
                    "%s: line run %d covers bytes %d..%d of %d", where, i, start, end, 2 * units);
            require(start % 2 == 0 && end % 2 == 0,
                    "%s: line run %d is not unit aligned", where, i);
            for (int unit = start / 2; unit < end / 2; unit++) {
                lineOfUnit[unit] = line;
            }
        }
        for (int i = 0; i < ins.length(); i++) {
            int lasti = ins.lastiAt(i);
            int unit = ins.unitOffsetAt(i);
            require(ins.lineAtLasti(lasti) == lineOfUnit[unit],
                    "%s: instruction %d is on line %d in co_lines but %d from lineAtLasti", where,
                    i, lineOfUnit[unit], ins.lineAtLasti(lasti));
        }
    }

    // ---------------------------------------------------------------- helpers

    /**
     * The name a name-using instruction indexes.
     *
     * <p>This is instruction-set semantics rather than a storage format: 3.14 packs a flag below the
     * name index of the two opcodes that can skip a lookup, {@code LOAD_GLOBAL} (push a null before
     * the global) and {@code LOAD_ATTR} (load a method instead of an attribute). The interpreter
     * shifts them back the same way before asking {@link PyCode#names()}.
     */
    private static int nameIndex(int opcode, int arg) {
        return switch (opcode) {
            case Opcodes.LOAD_GLOBAL, Opcodes.LOAD_ATTR -> arg >> 1;
            case Opcodes.LOAD_SUPER_ATTR -> arg >> 2;
            default -> arg;
        };
    }

    private static void require(boolean condition, String format, Object... args) {
        if (!condition) {
            fail(format, args);
        }
    }

    private static String capture(NativeCode code, String fileName) {
        StringBuilder out = new StringBuilder();
        PyModule sink = new PyModule("Sink");
        sink.set(
                "write",
                new PyNativeFunction(
                        "write",
                        (args, keywords) -> {
                            out.append(((PyStr) args[0]).getValue());
                            return PyNone.INSTANCE;
                        }));
        PyObject saved = PyRuntime.sysAttribute("stdout");
        PyRuntime.setSysAttribute("stdout", sink);
        try {
            PyRuntime.execMain(code, fileName);
        } finally {
            PyRuntime.setSysAttribute("stdout", saved);
        }
        return out.toString();
    }

    private static NativeCode compile(Path source) throws IOException {
        String text = Files.readString(source, StandardCharsets.UTF_8);
        String shown = source.getFileName().toString();
        String mode = source.getParent().getFileName().toString();
        Ast root = switch (mode) {
            case "eval" -> Parser.parseExpression(text, shown);
            case "single" -> Parser.parseInteractive(text, shown);
            default -> Parser.parse(text, shown);
        };
        return Compiler.compile(root, shown);
    }

    private static String label(Path source) {
        Path parent = source.getParent();
        String mode = parent.getFileName().toString();
        return switch (mode) {
            case "eval", "single", "exec" -> "modes/" + mode + "/" + source.getFileName();
            default -> parent.getParent().getFileName() + "/" + mode + "/" + source.getFileName();
        };
    }

    private static List<Path> listPyFiles(Path dir) throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(path -> path.toString().endsWith(".py")).sorted().toList();
        }
    }

    private static Path resourceDir(String name) throws URISyntaxException {
        return Path.of(NativeCodeSeamTest.class.getResource(name).toURI());
    }
}
