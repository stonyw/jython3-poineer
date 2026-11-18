# probes: r1, r2, r3, r4, r5


def gen():
    a = yield 1
    b = yield a + 10
    return b * 2


g = gen()
r1 = next(g)
r2 = g.send(5)
try:
    g.send(7)
except StopIteration as exc:
    r3 = exc.value

r4 = list(x * x for x in range(4) if x % 2 == 0)


def delegated():
    yield from range(3)


r5 = list(delegated())
