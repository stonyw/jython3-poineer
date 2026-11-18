# probes: r1, r2, r3, r4, r5, r6


def run(c):
    try:
        c.send(None)
    except StopIteration as exc:
        return exc.value


async def add(a, b=2):
    return a + b


def wrap(fn):
    def inner(*args):
        return fn(*args)
    return inner


@wrap
async def decorated(x: int) -> int:
    return x * 3


async def no_await():
    return 'plain'


r1 = run(add(1))
r2 = run(add(1, 5))
r3 = run(decorated(4))
r4 = run(no_await())
r5 = run(add(0, 0))
r6 = add.__name__
