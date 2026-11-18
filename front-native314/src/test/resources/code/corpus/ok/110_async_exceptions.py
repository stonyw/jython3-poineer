# probes: r1, r2, r3, r4, r5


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


async def fail(message):
    raise ValueError(message)


async def propagated():
    try:
        await fail('inner')
    except ValueError as exc:
        return str(exc)


class Suppress:
    async def __aenter__(self):
        return 'inside'

    async def __aexit__(self, exc_type, exc, tb):
        return True


async def hidden():
    try:
        async with Suppress():
            raise KeyError('gone')
    except KeyError:
        return 'leaked'
    return 'suppressed'


async def bad_gen():
    raise ValueError('bad')
    yield 1


async def from_gen():
    try:
        async for value in bad_gen():
            pass
    except ValueError as exc:
        return str(exc)


async def throw_late():
    yield 1
    raise KeyError('late')


def drive_late():
    gen = throw_late()
    item = first(gen)
    try:
        gen.__anext__().send(None)
    except KeyError as exc:
        return (item, str(exc))


r1 = run(propagated())
r2 = run(hidden())
r3 = run(from_gen())
r4 = run(propagated())
r5 = drive_late()
