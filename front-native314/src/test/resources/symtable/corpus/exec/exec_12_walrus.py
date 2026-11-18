def g():
    return [y for x in range(3) if (y := x + 1)]


def h():
    if (n := 10) > 5:
        return n
    return 0


def k():
    total = 0
    return [total for x in range(3)]


def m():
    values = [x for x in range(3)]
    return [(z := v) for v in values]
