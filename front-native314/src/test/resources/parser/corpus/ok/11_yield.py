def gen():
    yield
    yield 1
    x = yield 2
    yield from range(3)
    y = yield from other()
    return x, y


async def agen():
    yield 1
    yield
    await tick()


def target_stars():
    a, *b = [1, 2, 3]
    *c, d = (1, 2, 3)
    (e, f), g = (1, 2), 3
    [h, i] = 1, 2
    j = k = l = 0
    m, = [1]
    del n[0], o.p
    (q) = 1
    r += 1
    s *= 2
    t //= 3
    u **= 2
    v @= w
