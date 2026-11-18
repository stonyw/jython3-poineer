# probes: r1, r2, r3, r4


def run(c):
    try:
        c.send(None)
    except StopIteration as exc:
        return exc.value


class Context:
    def __init__(self, log, suppress=False):
        self.log = log
        self.suppress = suppress

    async def __aenter__(self):
        self.log.append('enter')
        return len(self.log)

    async def __aexit__(self, exc_type, exc, tb):
        self.log.append('exit')
        if exc_type is not None:
            self.log.append(exc_type.__name__)
        return self.suppress


async def use():
    log = []
    async with Context(log) as value:
        log.append(value)
    log.append('after')
    return log


async def two():
    log = []
    async with Context(log) as first, Context(log) as second:
        log.append(first + second)
    return log


async def suppressed():
    log = []
    async with Context(log, True):
        raise ValueError('hidden')
    log.append('survived')
    return log


async def raised():
    log = []
    try:
        async with Context(log):
            raise ValueError('visible')
    except ValueError as exc:
        log.append(str(exc))
    return log


r1 = run(use())
r2 = run(two())
r3 = run(suppressed())
r4 = run(raised())
