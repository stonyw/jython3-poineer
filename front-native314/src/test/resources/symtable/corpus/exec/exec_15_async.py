async def f(xs, lock):
    async for x in xs:
        await x
    async with lock:
        pass
    return [i async for i in xs]


async def g():
    return [j async for j in aiter()]


def sync():
    return [x for x in range(3)]
