# probes: r1, r2, r3


def make(n):
    offset = n
    return (x + offset for x in (1, 2))


r1 = list(make(10))

base = 5
r2 = list(x * base for x in range(3))


def nested(n):
    def inner():
        return (x * n for x in range(3))

    return list(inner())


r3 = nested(2)
