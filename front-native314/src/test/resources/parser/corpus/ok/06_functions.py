import functools
import functools as ft


@functools.wraps
@functools.wraps(func)
@ft.wraps()
def decorated(a, b=1):
    return a + b


def full(a, b, /, c, d=4, *args, e, f=6, **kw):
    return a, b, c, d, args, e, f, kw


def only_kw(*, x):
    return x


def ann(a: int, b: str = "s") -> bool:
    return True


async def coro(a, *, b=None):
    return await a(b)


class Plain:
    pass


class WithBases(dict, list, metaclass=type):
    attr = 1

    def method(self):
        return self.attr


@decorator
class Decorated(Base, x=1):
    pass


type Alias = int
type GenericAlias[T] = list[T]


def generic[T, *Ts, **P](x: T) -> T:
    return x


class GenericClass[T]:
    pass


lam = lambda: 0
lam2 = lambda x, y=2, *a, z, **k: (x, y, a, z, k)
