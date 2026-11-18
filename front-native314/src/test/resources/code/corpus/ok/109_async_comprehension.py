# probes: r1, r2, r3, r4, r5, r6


def run(c):
    try:
        c.send(None)
    except StopIteration as exc:
        return exc.value


def first(ag):
    try:
        ag.__anext__().send(None)
    except StopIteration as exc:
        return exc.value


async def agen(n):
    i = 0
    while i < n:
        yield i
        i += 1


async def twice(x):
    return x * 2


async def evens(n):
    return [x * 2 async for x in agen(n) if x % 2 == 0]


async def mapping(n):
    return {x: x * x async for x in agen(n)}


async def mixed(n):
    return [x * 10 + y async for x in agen(n) for y in (0, 1)]


async def awaited(n):
    return [await twice(x) async for x in agen(n)]


async def genexpr(n):
    g = (x + 1 async for x in agen(n))
    out = []
    while True:
        try:
            out.append(first(g))
        except StopAsyncIteration:
            break
    return out


async def nested(n):
    return [[x * 10 + y async for y in agen(2)] async for x in agen(n)]


r1 = run(evens(6))
r2 = run(mapping(4))
r3 = run(mixed(3))
r4 = run(awaited(3))
r5 = run(genexpr(3))
r6 = run(nested(2))
