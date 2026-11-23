# Two implementations of one idea in one loop: `_asyncio`'s Task and Future beside the pure-Python
# `asyncio.tasks._PyTask` and `asyncio.futures._PyFuture`. The reference does not merge them, and the
# answers below record exactly how far apart they stay: a task awaits the other implementation's
# future, but each `all_tasks` sees only its own registry and `current_task` only knows its own kind.
import asyncio
from asyncio import futures as F
from asyncio import tasks as T

print("impls", asyncio.Task is T._CTask, asyncio.Future is F._CFuture)
print("distinct", T.Task is not T._PyTask, F.Future is not F._PyFuture)
print("native-all-tasks", T.all_tasks is T._c_all_tasks, T.current_task is T._c_current_task)


async def main():
    loop = asyncio.get_running_loop()
    log = []

    # A native Task parked on a pure-Python Future.
    py_future = F._PyFuture(loop=loop)

    async def on_py_future():
        log.append("c-start")
        value = await py_future
        log.append("c-done")
        return value

    c_on_py = T._CTask(on_py_future(), loop=loop)
    await asyncio.sleep(0)
    print("c-awaits-py", c_on_py._fut_waiter is py_future, c_on_py.done(),
          py_future._state, py_future._Future__asyncio_awaited_by)
    py_future.set_result("py")
    print("c-awaits-py-result", await c_on_py, log)

    # A pure-Python Task parked on a native Future. Neither side records the other in
    # `_asyncio_awaited_by`: that bookkeeping only happens when both ends are native.
    c_future = F._CFuture(loop=loop)

    async def on_c_future():
        log.append("p-start")
        value = await c_future
        log.append("p-done")
        return value

    p_on_c = T._PyTask(on_c_future(), loop=loop)
    await asyncio.sleep(0)
    print("p-awaits-c", p_on_c._fut_waiter is c_future, p_on_c.done(),
          c_future._state, c_future._asyncio_awaited_by)
    c_future.set_result("c")
    print("p-awaits-c-result", await p_on_c, log)

    # Both pending on the same loop: each `all_tasks` answers for its own registry only.
    gate = loop.create_future()

    async def waiting(tag):
        log.append(tag)
        await gate
        return tag

    c_pending = T._CTask(waiting("c"), loop=loop)
    p_pending = T._PyTask(waiting("p"), loop=loop)
    await asyncio.sleep(0)
    native_seen = asyncio.all_tasks()
    python_seen = T._py_all_tasks()
    print("visibility", c_pending in native_seen, p_pending in native_seen,
          c_pending in python_seen, p_pending in python_seen)
    gate.set_result(None)
    print("visibility-results", await c_pending, await p_pending)
    print("visibility-after", c_pending in asyncio.all_tasks(),
          p_pending in T._py_all_tasks())

    # `gather`, `wait` and a `TaskGroup` take either implementation, and a factory that answers
    # one child with the pure-Python Task is enough to mix them inside a group.
    async def value(tag):
        await asyncio.sleep(0)
        return tag

    gathered = await asyncio.gather(
        T._CTask(value("gc"), loop=loop), T._PyTask(value("gp"), loop=loop))
    print("gather", gathered)

    done, pending = await asyncio.wait({
        T._CTask(value("wc"), loop=loop), T._PyTask(value("wp"), loop=loop)})
    print("wait", sorted(task.result() for task in done), len(pending))

    saved = loop.get_task_factory()
    calls = []

    def factory(target_loop, coro, **kwargs):
        calls.append(1)
        if len(calls) == 1:
            return T._PyTask(coro, loop=target_loop, **kwargs)
        return T._CTask(coro, loop=target_loop, **kwargs)

    loop.set_task_factory(factory)
    async with asyncio.TaskGroup() as group:
        first = group.create_task(value("tg-p"))
        second = group.create_task(value("tg-c"))
    loop.set_task_factory(saved)
    print("taskgroup", type(first) is T._PyTask, type(second) is T._CTask,
          first.result(), second.result())

    # `current_task` is the native implementation's answer: it knows a native Task and not a
    # Python one, even while that Python Task is stepping.
    async def who():
        return asyncio.current_task()

    native_who = T._CTask(who(), loop=loop)
    python_who = T._PyTask(who(), loop=loop)
    print("current-task", await native_who is native_who, await python_who)

    # Cancelling either Task reaches the future it is parked on, whichever implementation made it.
    py_gate = F._PyFuture(loop=loop)

    async def parked_on_py():
        return await py_gate

    cancel_py = T._CTask(parked_on_py(), loop=loop)
    await asyncio.sleep(0)
    cancel_py.cancel()
    await asyncio.sleep(0)
    print("cancel-c-on-py", cancel_py.cancelled(), py_gate.cancelled(), py_gate._state)

    c_gate = F._CFuture(loop=loop)

    async def parked_on_c():
        return await c_gate

    cancel_c = T._PyTask(parked_on_c(), loop=loop)
    await asyncio.sleep(0)
    cancel_c.cancel()
    await asyncio.sleep(0)
    print("cancel-p-on-c", cancel_c.cancelled(), c_gate.cancelled(), c_gate._state)


asyncio.run(main())
