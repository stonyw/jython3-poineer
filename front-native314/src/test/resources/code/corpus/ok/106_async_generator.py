# probes: r1, r2, r3, r4, r5, r6


def first(ag):
    try:
        ag.__anext__().send(None)
    except StopIteration as exc:
        return exc.value


async def squares(n):
    i = 0
    while i < n:
        yield i * i
        i += 1


async def echo(n):
    i = 0
    while i < n:
        got = yield i
        if got is not None:
            i = got
        else:
            i += 1


a = squares(3)
r1 = first(a)
r2 = first(a)
r3 = first(a)
try:
    first(a)
except StopAsyncIteration:
    r4 = 'stop'

b = echo(5)
first(b)
try:
    b.asend(4).send(None)
except StopIteration as exc:
    r5 = exc.value

c = squares(0)
r6 = type(c).__name__
