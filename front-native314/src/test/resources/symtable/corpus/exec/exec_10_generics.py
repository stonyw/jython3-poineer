def f[T, *Ts, **P](x: T, *args: Ts, **kw: P) -> T:
    return x


class C[T: int, U = str]:
    def m(self, x: T, y: U) -> None:
        pass


type Alias[T] = list[T]
type Plain = int
