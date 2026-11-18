# probes: r1, r2, r3
def head_tail(v):
    match v:
        case []:
            return ('empty',)
        case [only]:
            return ('one', only)
        case [first, *rest]:
            return ('many', first, rest)


def middle(v):
    match v:
        case [a, *_, b]:
            return (a, b)
        case _:
            return None


r1 = head_tail([])
r2 = head_tail([5, 6, 7])
r3 = middle([1, 2, 3, 4])
