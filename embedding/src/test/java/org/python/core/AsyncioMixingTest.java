package org.python.core;

import static org.assertj.core.api.Assertions.assertThat;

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
 * The two implementations of the same idea, used together on one event loop.
 *
 * <p>{@code _asyncio} does not replace {@code asyncio.tasks._PyTask} or
 * {@code asyncio.futures._PyFuture}; it sits beside them, and the reference's own answer is that a
 * task can await the other implementation's future while each {@code all_tasks} keeps to its own
 * registry. Those facts are what the corpus script compares byte for byte, but two of them are
 * structural rather than printable — the registries and the {@code awaited_by} bookkeeping — so they
 * are asserted here on the Java values.
 *
 * <p>The loop is the pure-Python one {@code import asyncio} builds, and each case drives it with
 * {@code run_forever()} exactly as {@link AsyncioNativeTaskTest} does: the matrix is a runtime
 * question, not a corpus-only one.
 */
class AsyncioMixingTest {

    @TempDir
    Path work;

    private List<String> searchPath;

    @BeforeEach
    void searchTheStandardLibrary() {
        searchPath = sysPath();
        Path lib = Path.of(System.getProperty("jy3.root")).resolve("Lib");
        PyRuntime.setSysPath(List.of(lib.toString()));
        PyRuntime.setSourceCompiler(Cpython314Compiler.COMPILER);
    }

    @AfterEach
    void restore() {
        PyRuntime.setSysPath(searchPath);
        PyRuntime.setHandledException(PyNone.INSTANCE);
    }

    @Test
    void aNativeTaskWakesOnAPurePythonFutureItIsParkedOn() throws Exception {
        PyModule module =
                run(
                        "native-on-python.py",
                        """
                        import asyncio
                        from asyncio import futures as F

                        loop = asyncio.new_event_loop()

                        async def wait(gate):
                            return await gate

                        def stop(task):
                            loop.stop()
                        """);
        PyObject loop = module.get("loop");
        PyObject gate = reach(module, "F._PyFuture(loop=loop)");
        assertThat(gate.getType()).isNotSameAs(PyType.ASYNC_FUTURE);
        module.set("gate", gate);

        PyObject task = task(reach(module, "wait(gate)"), loop);
        call(task, "add_done_callback", module.get("stop"));
        Slots.call(
                Slots.getAttr(loop, "call_soon"),
                new PyObject[] {settle(gate, PyStr.of("py"))},
                null);
        Slots.call(Slots.getAttr(loop, "run_forever"), NO_ARGS, null);

        assertThat(text(call(task, "result"))).isEqualTo("py");
        assertThat(text(read(gate, "_state"))).isEqualTo("FINISHED");
        // The bookkeeping only records when both ends are native, as the reference's C helper does.
        assertThat(read(gate, "_Future__asyncio_awaited_by")).isSameAs(PyNone.INSTANCE);
        assertThat(read(task, "_fut_waiter")).isSameAs(PyNone.INSTANCE);
        assertThat(((PySet) AsyncioModule.allTasks(loop)).getItems()).isEmpty();
    }

    @Test
    void aPurePythonTaskWakesOnTheNativeFutureItIsParkedOn() throws Exception {
        PyModule module =
                run(
                        "python-on-native.py",
                        """
                        import asyncio
                        from asyncio import tasks as T

                        loop = asyncio.new_event_loop()

                        async def wait(gate):
                            return await gate

                        def stop(task):
                            loop.stop()
                        """);
        PyObject loop = module.get("loop");
        PyObject gate = AsyncioModule.futureCalled(new PyObject[] {loop}, new String[] {"loop"});
        module.set("gate", gate);

        PyObject task = reach(module, "T._PyTask(wait(gate), loop=loop)");
        assertThat(task.getType()).isNotSameAs(PyType.ASYNC_TASK);
        call(task, "add_done_callback", module.get("stop"));
        Slots.call(
                Slots.getAttr(loop, "call_soon"),
                new PyObject[] {settle(gate, PyStr.of("c"))},
                null);
        Slots.call(Slots.getAttr(loop, "run_forever"), NO_ARGS, null);

        assertThat(text(call(task, "result"))).isEqualTo("c");
        assertThat(text(read(gate, "_state"))).isEqualTo("FINISHED");
        // Nothing recorded the pure-Python waiter on the native future, so the set stays unset.
        assertThat(read(gate, "_asyncio_awaited_by")).isSameAs(PyNone.INSTANCE);
        assertThat(read(task, "_fut_waiter")).isSameAs(PyNone.INSTANCE);
    }

    @Test
    void eachAllTasksAnswersForItsOwnRegistryOnly() throws Exception {
        PyModule module =
                run(
                        "visibility.py",
                        """
                        import asyncio
                        from asyncio import futures as F
                        from asyncio import tasks as T

                        loop = asyncio.new_event_loop()
                        gate = loop.create_future()
                        remaining = 2

                        async def waiting(tag):
                            await gate
                            return tag

                        def stop(task):
                            global remaining
                            remaining -= 1
                            if remaining == 0:
                                loop.stop()
                        """);
        PyObject loop = module.get("loop");
        PyObject gate = module.get("gate");

        PyObject nativeTask = task(reach(module, "waiting('c')"), loop);
        PyObject pythonTask = reach(module, "T._PyTask(waiting('p'), loop=loop)");
        call(nativeTask, "add_done_callback", module.get("stop"));
        call(pythonTask, "add_done_callback", module.get("stop"));
        // Let both first steps run so both are parked on the same gate.
        Slots.call(Slots.getAttr(loop, "run_until_complete"),
                new PyObject[] {reach(module, "asyncio.sleep(0)")}, null);

        PySet nativeSeen = (PySet) AsyncioModule.allTasks(loop);
        PySet pythonSeen = (PySet) reach(module, "T._py_all_tasks(loop)");
        assertThat(nativeSeen.getItems()).containsExactlyInAnyOrder(nativeTask);
        assertThat(pythonSeen.getItems()).containsExactlyInAnyOrder(pythonTask);

        Slots.call(Slots.getAttr(loop, "call_soon"),
                new PyObject[] {settle(gate, PyNone.INSTANCE)}, null);
        Slots.call(Slots.getAttr(loop, "run_forever"), NO_ARGS, null);

        assertThat(text(call(nativeTask, "result"))).isEqualTo("c");
        assertThat(text(call(pythonTask, "result"))).isEqualTo("p");
        assertThat(((PySet) AsyncioModule.allTasks(loop)).getItems()).isEmpty();
        assertThat(((PySet) reach(module, "T._py_all_tasks(loop)")).getItems()).isEmpty();
    }

    @Test
    void currentTaskKnowsOnlyTheNativeTask() throws Exception {
        PyModule module =
                run(
                        "current.py",
                        """
                        import asyncio
                        from asyncio import tasks as T

                        loop = asyncio.new_event_loop()

                        async def who():
                            return asyncio.current_task()

                        native = T._CTask(who(), loop=loop)
                        python = T._PyTask(who(), loop=loop)
                        """);
        PyObject loop = module.get("loop");
        Slots.call(Slots.getAttr(loop, "run_until_complete"),
                new PyObject[] {reach(module, "asyncio.sleep(0)")}, null);

        assertThat(reach(module, "native.result()"))
                .isSameAs(module.get("native"));
        // The native `current_task` reads the native registry, which a pure-Python Task never enters.
        assertThat(reach(module, "python.result()")).isSameAs(PyNone.INSTANCE);
    }

    // --- helpers ---------------------------------------------------------------------------

    private static PyObject task(PyObject coro, PyObject loop) {
        return AsyncioModule.taskCalled(
                new PyObject[] {coro, loop}, new String[] {"loop"});
    }

    private static PyObject settle(PyObject future, PyObject value) {
        return PyNativeFunction.method(
                "<settle>",
                (args, kwNames) -> {
                    Slots.call(Slots.getAttr(future, "set_result"), new PyObject[] {value}, null);
                    return PyNone.INSTANCE;
                });
    }

    private PyModule run(String name, String program) throws IOException {
        Cpython314Compiler.Compiled compiled =
                Cpython314Compiler.compileFile(Files.writeString(work.resolve(name), program));
        PyModule module = new PyModule("mixing");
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
