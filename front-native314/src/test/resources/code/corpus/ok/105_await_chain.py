# probes: r1, r2, r3, r4, r5


def run(c):
    try:
        c.send(None)
    except StopIteration as exc:
        return exc.value


async def inner(x):
    return x + 1


async def middle(x):
    y = await inner(x)
    z = await inner(y)
    return y * 10 + z


async def loop(n):
    total = 0
    i = 0
    while i < n:
        total = total + await inner(i)
        i += 1
    return total


async def nested():
    return await middle(await inner(0))


r1 = run(inner(1))
r2 = run(middle(1))
r3 = run(loop(4))
r4 = run(nested())
r5 = run(middle(0))
