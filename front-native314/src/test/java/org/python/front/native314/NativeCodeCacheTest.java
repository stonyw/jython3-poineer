package org.python.front.native314;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.python.core.PyBool;
import org.python.core.PyBytes;
import org.python.core.PyCode;
import org.python.core.PyComplex;
import org.python.core.PyEllipsis;
import org.python.core.PyFloat;
import org.python.core.PyFrozenSet;
import org.python.core.PyInt;
import org.python.core.PyModule;
import org.python.core.PyNone;
import org.python.core.PyObject;
import org.python.core.PyRuntime;
import org.python.core.PyStr;
import org.python.core.PyTuple;
import org.python.core.Slots;

/**
 * The cache form of a native code object: what a {@code .pyc} written by this front end carries.
 *
 * <p>There is no reference counterpart to compare against — a file in this form is deliberately not
 * a CPython cache — so the checks are the two a cache has to pass: every field that came out is the
 * field that went in, and a decoded body runs to the same result as the body it was written from.
 */
class NativeCodeCacheTest {

    private static final String NAME = "<cache>";

    @Test
    void everyFieldSurvivesTheRoundTrip() {
        NativeCode code = compiled(
                "x = 1\n"
                        + "def outer(a, /, b, *rest, c=2, **kw):\n"
                        + "    y = (1, 2.5, 3j, b'hi', None, True, ...)\n"
                        + "    def inner():\n"
                        + "        return a + b\n"
                        + "    return inner\n"
                        + "class C:\n"
                        + "    pass\n");

        assertSameBody(code, roundTrip(code));
    }

    @Test
    void everyConstantTagSurvivesTheRoundTrip() {
        NativeCode code = constantsCode(
                PyNone.INSTANCE,
                PyBool.TRUE,
                PyBool.FALSE,
                PyEllipsis.INSTANCE,
                PyInt.of(new BigInteger("123456789012345678901234567890")),
                PyInt.of(-7),
                PyFloat.of(-0.0),
                PyFloat.of(Double.NaN),
                PyComplex.of(1.5, -2.5),
                PyStr.of("h\u00e9llo"),
                PyBytes.wrap(new byte[] {0, (byte) 255}),
                PyTuple.of(PyInt.of(1), PyStr.of("two")),
                PyFrozenSet.of(PyInt.of(9)));

        NativeCode copy = roundTrip(code);

        assertThat(copy.constants().size()).isEqualTo(code.constants().size());
        for (int i = 0; i < code.constants().size(); i++) {
            assertSameConstant(code.constants().at(i), copy.constants().at(i));
        }
    }

    @Test
    void decodedCodeRunsTheSameWay() {
        NativeCode original = compiled(
                "def add(a, b=2):\n"
                        + "    return a + b\n"
                        + "x = 0\n"
                        + "for i in range(3):\n"
                        + "    x = add(x, i)\n"
                        + "result = add(1, 2)\n");

        assertThat(run(roundTrip(original))).isEqualTo(run(original));
    }

    @Test
    void payloadsInAnotherFormAreNotRead() {
        assertThat(NativeCodeCache.FORMAT.decode("NOTJY3C".getBytes(StandardCharsets.UTF_8)))
                .isNull();
        assertThat(NativeCodeCache.FORMAT.decode("JY3".getBytes(StandardCharsets.UTF_8)))
                .isNull();
    }

    @Test
    void aPayloadThatCannotBeReadSaysWhy() {
        assertThatThrownBy(() -> NativeCodeCache.FORMAT.decode(markerThen(1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cache format version 1 is not 2");
        assertThatThrownBy(() -> NativeCodeCache.FORMAT.decode(markerThen(2)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("truncated payload");
    }

    // ---------------------------------------------------------------- helpers

    private static NativeCode compiled(String source) {
        return Compiler.compile(Parser.parse(source, NAME), NAME);
    }

    /** A body that is never run: only its constant pool matters to the cache. */
    private static NativeCode constantsCode(PyObject... constants) {
        return new NativeCode(
                0, 0, 0, 1, 0, NAME, "<module>", "<module>", 1,
                PyTuple.of(constants), PyTuple.EMPTY, PyTuple.EMPTY, PyTuple.EMPTY, PyTuple.EMPTY,
                new byte[0], new byte[0], new byte[0]);
    }

    private static NativeCode roundTrip(NativeCode code) {
        byte[] payload = NativeCodeCache.FORMAT.encode(code);
        assertThat(payload).isNotNull();
        PyCode back = NativeCodeCache.FORMAT.decode(payload);
        assertThat(back).isInstanceOf(NativeCode.class);
        return (NativeCode) back;
    }

    private static void assertSameBody(NativeCode expected, NativeCode actual) {
        assertThat(actual.argCount()).isEqualTo(expected.argCount());
        assertThat(actual.posOnlyArgCount()).isEqualTo(expected.posOnlyArgCount());
        assertThat(actual.kwOnlyArgCount()).isEqualTo(expected.kwOnlyArgCount());
        assertThat(actual.stackSize()).isEqualTo(expected.stackSize());
        assertThat(actual.flags()).isEqualTo(expected.flags());
        assertThat(actual.firstLine()).isEqualTo(expected.firstLine());
        assertThat(actual.fileName()).isEqualTo(expected.fileName());
        assertThat(actual.name()).isEqualTo(expected.name());
        assertThat(actual.qualName()).isEqualTo(expected.qualName());
        assertThat(actual.codeArray()).containsExactly(expected.codeArray());
        assertThat(bytes(actual, "co_linetable")).containsExactly(bytes(expected, "co_linetable"));
        assertThat(bytes(actual, "co_exceptiontable"))
                .containsExactly(bytes(expected, "co_exceptiontable"));
        assertThat(strings(actual.varNames())).isEqualTo(strings(expected.varNames()));
        assertThat(strings(actual.cellVars())).isEqualTo(strings(expected.cellVars()));
        assertThat(strings(actual.freeVars())).isEqualTo(strings(expected.freeVars()));
        assertThat(strings(actual.names())).isEqualTo(strings(expected.names()));
        assertThat(actual.constants().size()).isEqualTo(expected.constants().size());
        for (int i = 0; i < expected.constants().size(); i++) {
            assertSameConstant(expected.constants().at(i), actual.constants().at(i));
        }
    }

    private static void assertSameConstant(PyObject expected, PyObject actual) {
        if (expected instanceof NativeCode nested) {
            assertThat(actual).isInstanceOf(NativeCode.class);
            assertSameBody(nested, (NativeCode) actual);
            return;
        }
        assertThat(actual.getClass()).isEqualTo(expected.getClass());
        assertThat(Slots.repr(actual)).isEqualTo(Slots.repr(expected));
    }

    private static byte[] bytes(NativeCode code, String attribute) {
        return ((PyBytes) code.getAttr(attribute)).getValue();
    }

    private static List<String> strings(PyTuple names) {
        List<String> text = new ArrayList<>(names.size());
        for (PyObject item : names.getArray()) {
            text.add(((PyStr) item).getValue());
        }
        return text;
    }

    private static String run(NativeCode code) {
        PyModule module = PyRuntime.namespace(new PyModule("__main__"));
        PyRuntime.exec(code, module, NAME);
        return Slots.repr(module.get("x")) + "/" + Slots.repr(module.get("result"));
    }

    private static byte[] markerThen(int version) {
        byte[] marker = "JY3C".getBytes(StandardCharsets.UTF_8);
        byte[] payload = new byte[marker.length + 1];
        System.arraycopy(marker, 0, payload, 0, marker.length);
        payload[marker.length] = (byte) version;
        return payload;
    }
}
