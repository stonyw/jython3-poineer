def f(subject):
    match subject:
        case [a, b, *rest]:
            return a, b, rest
        case {"k": v, **extra}:
            return v, extra
        case C(x=xx, y=1) as whole if xx:
            return whole
        case None | True:
            return None
        case _:
            return subject
