type Simple = int
type TupleAlias = tuple[int, str]
type Bounded[T: int] = list[T]
type Constrained[T: (int, str)] = dict[str, T]
type Variadic[*Ts] = tuple[*Ts]
type Params[**P] = Callable[P, int]
type Mixed[T, *Ts, **P] = tuple[T, *Ts]
type Nested[T] = list[list[T]]


def f[T: object](x: T) -> T:
    return x


def g[T = int](x: T) -> T:
    return x


def h[*Ts, **P](*args: *Ts) -> None:
    pass


class C[T: (int, str), *Ts, **P]:
    pass


async def af[T](x: T) -> T:
    return x


def use():
    type Local = int
    return Local
