# probes: names, types, is_int, qual, ret
def f(a: int, b: str = 'x', *args: float, c: bytes = b'z', **kw: bool) -> None:
    return (a, b, args, c, kw)


names = list(f.__annotations__)
types = [f.__annotations__[name].__name__ for name in names if name != 'return']
is_int = f.__annotations__['a'] is int
qual = f.__annotate__.__qualname__
ret = f.__annotations__['return'] is None
