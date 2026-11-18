# probes: r1, r2, r3, r4, r5


def run(c):
    try:
        c.send(None)
    except StopIteration as exc:
        return exc.value


class Counter:
    def __init__(self, n):
        self.n = n
        self.i = 0

    def __aiter__(self):
        return self

    async def __anext__(self):
        if self.i >= self.n:
            raise StopAsyncIteration
        self.i += 1
        return self.i


class Boom(Counter):
    async def __anext__(self):
        if self.i >= self.n:
            raise StopAsyncIteration
        self.i += 1
        if self.i == 2:
            raise ValueError('boom')
        return self.i


async def collect(n):
    out = []
    async for x in Counter(n):
        out.append(x)
    return out


async def broken(n):
    out = []
    async for x in Counter(n):
        if x == 2:
            break
        out.append(x)
    else:
        out.append(99)
    return out


async def exhausted(n):
    out = []
    async for x in Counter(n):
        out.append(x)
    else:
        out.append(99)
    return out


async def guarded(n):
    out = []
    try:
        async for x in Boom(n):
            out.append(x)
    except ValueError as exc:
        out.append(str(exc))
    return out


r1 = run(collect(3))
r2 = run(broken(4))
r3 = run(exhausted(2))
r4 = run(collect(0))
r5 = run(guarded(3))
