# probes: r1, r2, r3


def f():
    yield 1
    return 'value'


g = f()
r1 = next(g)
try:
    next(g)
except StopIteration as exc:
    r2 = exc.value


def outer():
    got = yield from f()
    return got


g2 = outer()
a = next(g2)
try:
    next(g2)
except StopIteration as exc:
    b = exc.value

r3 = (a, b)
