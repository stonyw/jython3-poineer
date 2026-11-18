def f(a, /, b, *args, c=1, d, **kwargs):
    """fn doc"""
    return a, b, args, c, d, kwargs


def g(x: int, y: "Y" = 2, *, z: list[int] = []) -> str:
    return ""
