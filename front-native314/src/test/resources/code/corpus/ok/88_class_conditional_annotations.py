# probes: names, types
cond = False


class C:
    if cond:
        a: int
    b: str


names = list(C.__annotations__)
types = [C.__annotations__[name].__name__ for name in names]
