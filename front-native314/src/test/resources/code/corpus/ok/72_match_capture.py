# probes: r1, r2, r3
def swap(a, b):
    match (a, b):
        case (x, y):
            return (y, x)


def whole(v):
    match v:
        case [1, 2] as pair:
            return ('pair', pair)
        case _ as other:
            return ('other', other)


r1 = swap(1, 2)
r2 = whole([1, 2])
r3 = whole([3])
