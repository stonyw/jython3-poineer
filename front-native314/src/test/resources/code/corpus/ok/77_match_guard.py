# probes: r1, r2, r3
def sign(v):
    match v:
        case n if n < 0:
            return 'neg'
        case 0:
            return 'zero'
        case n if n > 0:
            return 'pos'
    return 'nan'


def guarded_pair(v):
    match v:
        case [x, y] if x == y:
            return ('same', x)
        case [x, y]:
            return ('diff', x, y)
    return None


r1 = sign(-4)
r2 = sign(0)
r3 = guarded_pair([3, 3])
