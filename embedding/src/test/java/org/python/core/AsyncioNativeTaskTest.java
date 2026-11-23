package org.python.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.python.front.cpython314.Cpython314Compiler;

/**
 * The Java Task driven by a real event loop while {@code _asyncio} is not yet importable.
 *
 * <p>The corpus can only reach these classes once the module is registered, but the registration is
 * deliberately a separate step: it is atomic, because {@code Lib/asyncio/futures.py} and
 * {@code tasks.py} fall back to their Python classes when {@code _asyncio} is missing and would fail on
 * a partial module. That leaves the type layer with no witness at all unless a test builds the Java
 * values itself and hands them to the loop the corpus will use.
 *
 * <p>So each case here compiles a real coroutine, makes the Java Task over it with
 * {@link AsyncioModule#taskCalled}, and runs {@code loop.run_forever()} — the pure-Python event loop,
 * unaccelerated, exactly as {@code import asyncio} builds it today. The loop is stopped from a done
 * callback, which proves the callback path as well as the step path. What the corpus would see through
 * {@code asyncio.Task} afterwards is asserted directly on the Java value.
 *
 * <p>The standard library is put on {@code sys.path} by hand because this module runs in-process and
 * {@code PyRuntime} starts with the working directory only. The path is restored afterwards so a later
 * test in the same JVM resolves imports the way it did before.
 */
class AsyncioNativeTaskTest {

    @TempDir
    Path work;

    private List<String> searchPath;

    @BeforeEach
    void searchTheStandardLibrary() {
        searchPath = sysPath();
        Path lib = Path.of(System.getProperty("jy3.root")).resolve("Lib");
        PyRuntime.setSysPath(List.of(lib.toString()));
        // `import asyncio` compiles the package's source files on the way in.
        PyRuntime.setSourceCompiler(Cpython314Compiler.COMPILER);
    }

    @AfterEach
    void restore() {
        PyRuntime.setSysPath(searchPath);
        PyRuntime.setHandledException(PyNone.INSTANCE);
    }

    // --- the loop drives the task ----------------------------------------------------------

    @Test
    void aTaskRunsItsCoroutineAndSchedulesItsDoneCallbackThroughTheLoop() throws Exception {
        PyModule module =
                run(
                        "complete.py",
                        """
                        import asyncio

                        loop = asyncio.new_event_loop()

                        async def body():
                            return 42

                        def stop(task):
                            loop.stop()
                        """);
        PyObject loop = module.get("loop");
        PyObject task = task(reach(module, "body()"), loop);

        assertThat(task.getType()).isSameAs(PyType.ASYNC_TASK);
        // The registration step relies on this: `asyncio.Task` is an `asyncio.Future` to isinstance.
        assertThat(PyType.ASYNC_TASK.matches(PyType.ASYNC_FUTURE)).isTrue();
        assertThat(Slots.getAttr(task, "_loop")).isSameAs(loop);
        assertThat(text(read(task, "_state"))).isEqualTo("PENDING");
        assertThat(call(task, "done")).isSameAs(PyBool.FALSE);

        call(task, "add_done_callback", module.get("stop"));
        Slots.call(Slots.getAttr(loop, "run_forever"), NO_ARGS, null);

        assertThat(text(read(task, "_state"))).isEqualTo("FINISHED");
        assertThat(call(task, "done")).isSameAs(PyBool.TRUE);
        assertThat(call(task, "cancelled")).isSameAs(PyBool.FALSE);
        assertThat(text(call(task, "result"))).isEqualTo("42");
        // A finished task has left the registry the module-level `all_tasks` will read.
        assertThat(((PySet) AsyncioModule.allTasks(loop)).getItems()).isEmpty();
        assertThat(read(task, "_fut_waiter")).isSameAs(PyNone.INSTANCE);
        assertThat(read(task, "_must_cancel")).isSameAs(PyBool.FALSE);
    }

    @Test
    void aTaskAwaitingAJavaFutureWakesOnItsResult() throws Exception {
        PyModule module =
                run(
                        "awaiting.py",
                        """
                        import asyncio

                        loop = asyncio.new_event_loop()

                        async def wait(gate):
                            return await gate

                        def stop(task):
                            loop.stop()
                        """);
        PyObject loop = module.get("loop");
        PyObject gate = AsyncioModule.futureCalled(new PyObject[] {loop}, new String[] {"loop"});
        module.set("gate", gate);
        PyObject task = task(reach(module, "wait(gate)"), loop);
        call(task, "add_done_callback", module.get("stop"));

        // The first step parks the task on the gate; this second handle is what releases it.
        Slots.call(
                Slots.getAttr(loop, "call_soon"),
                new PyObject[] {settle(gate, PyInt.of(99))},
                null);
        Slots.call(Slots.getAttr(loop, "run_forever"), NO_ARGS, null);

        assertThat(text(read(task, "_state"))).isEqualTo("FINISHED");
        assertThat(text(call(task, "result"))).isEqualTo("99");
        // The wakeup discarded the task from the gate, exactly as `FutureIter` expects.
        assertThat(read(gate, "_asyncio_awaited_by")).isSameAs(PyNone.INSTANCE);
        assertThat(read(task, "_fut_waiter")).isSameAs(PyNone.INSTANCE);
        assertThat(((PySet) AsyncioModule.allTasks(loop)).getItems()).isEmpty();
    }

    @Test
    void cancellingBeforeTheFirstStepThrowsIntoTheCoroutine() throws Exception {
        PyModule module =
                run(
                        "cancelling.py",
                        """
                        import asyncio

                        loop = asyncio.new_event_loop()
                        ran = []

                        async def body():
                            ran.append('entered')
                            return 1

                        def stop(task):
                            loop.stop()
                        """);
        PyObject loop = module.get("loop");
        PyObject task = task(reach(module, "body()"), loop);

        assertThat(call(task, "cancel")).isSameAs(PyBool.TRUE);
        assertThat(call(task, "cancelling")).isSameAs(PyInt.of(1));
        assertThat(call(task, "done")).isSameAs(PyBool.FALSE);
        call(task, "add_done_callback", module.get("stop"));
        Slots.call(Slots.getAttr(loop, "run_forever"), NO_ARGS, null);

        assertThat(call(task, "cancelled")).isSameAs(PyBool.TRUE);
        assertThat(call(task, "done")).isSameAs(PyBool.TRUE);
        assertThat(reach(module, "ran")).isInstanceOfSatisfying(
                PyList.class, seen -> assertThat(seen.getItems()).isEmpty());
        assertThatThrownBy(() -> call(task, "result"))
                .isInstanceOfSatisfying(
                        PyRaise.class,
                        raised -> assertThat(raised.value().exceptionType().name())
                                .isEqualTo("CancelledError"));
        // The cancel count survives the cancellation until Python uncancels it.
        assertThat(call(task, "cancelling")).isSameAs(PyInt.of(1));
        assertThat(call(task, "uncancel")).isSameAs(PyInt.of(0));
    }

    // --- the values, made the way `Constructors` will make them ----------------------------

    private static PyObject task(PyObject coro, PyObject loop) {
        return AsyncioModule.taskCalled(
                new PyObject[] {coro, loop}, new String[] {"loop"});
    }

    /** A loop callback that resolves a future the first step is parked on. */
    private static PyObject settle(PyObject future, PyObject value) {
        return PyNativeFunction.method(
                "<settle>",
                (args, kwNames) -> {
                    Slots.call(Slots.getAttr(future, "set_result"), new PyObject[] {value}, null);
                    return PyNone.INSTANCE;
                });
    }

    // --- running --------------------------------------------------------------------------

    /** A program compiled by the reference and run into a namespace of its own. */
    private PyModule run(String name, String program) throws IOException {
        Cpython314Compiler.Compiled compiled =
                Cpython314Compiler.compileFile(Files.writeString(work.resolve(name), program));
        PyModule module = new PyModule("workshop");
        PyRuntime.exec(compiled.code(), module, compiled.fileName());
        return module;
    }

    private static PyObject reach(PyModule module, String expression) {
        return PyRuntime.eval(
                Cpython314Compiler.compileExpression(expression, module.name()), module);
    }

    private static PyObject call(PyObject value, String name, PyObject... arguments) {
        return Slots.call(Slots.getAttr(value, name), arguments, null);
    }

    private static PyObject read(PyObject value, String name) {
        return Slots.getAttr(value, name);
    }

    /** What Python reads as text, or as the {@code repr} of whatever the value turned out to be. */
    private static String text(PyObject value) {
        return value instanceof PyStr string ? string.getValue() : Slots.repr(value);
    }

    private static List<String> sysPath() {
        PyObject path = Slots.getAttr(PyRuntime.importModule("sys"), "path");
        List<String> entries = new ArrayList<>();
        for (int i = 0; i < ((PyList) path).size(); i++) {
            entries.add(((PyStr) ((PyList) path).at(i)).getValue());
        }
        return entries;
    }

    private static final PyObject[] NO_ARGS = new PyObject[0];
}
