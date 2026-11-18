# probes: r1, r2, r3


def sub():
    yield 1
    return 'done'


def outer():
    got = yield from sub()
    yield got


r1 = list(outer())


def chain():
    yield from [10, 20]
    yield from (x + 1 for x in (1, 2))


r2 = list(chain())


def echo():
    total = 0
    while True:
        v = yield
        if v is None:
            return
        total += v
        yield total


def drive():
    return (yield from echo())


g = drive()
next(g)
a = g.send(3)
b = g.send(4)
r3 = [a, b]
