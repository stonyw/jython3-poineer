# probes: r1, r2, r3


def run(c):
    try:
        c.send(None)
    except StopIteration as exc:
        return exc.value


class Context:
    def __init__(self, log):
        self.log = log

    async def __aenter__(self):
        self.log.append('enter')
        return len(self.log)

    async def __aexit__(self, exc_type, exc, tb):
        self.log.append('exit')
        return False


async def early_return():
    log = []
    async with Context(log):
        log.append('body')
        return log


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


async def leaving(n):
    out = []
    async for x in Counter(n):
        if x == 2:
            break
        out.append(x)
    out.append('done')
    return out


async def skipping(n):
    out = []
    async for x in Counter(n):
        if x % 2 == 0:
            continue
        out.append(x)
    return out


r1 = run(early_return())
r2 = run(leaving(4))
r3 = run(skipping(5))
