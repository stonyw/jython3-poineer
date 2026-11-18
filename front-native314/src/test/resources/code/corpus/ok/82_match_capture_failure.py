# probes: r1, r2, r3
def structural_fail(v):
    x = 'old'
    match v:
        case [x, 2]:
            return ('body', x)
    return ('after', x)


def guard_fail(v):
    x = 'old'
    match v:
        case [x, 2] if x > 5:
            return ('body', x)
    return ('after', x)


r1 = structural_fail([1, 3])
r2 = structural_fail([1, 2])
r3 = guard_fail([1, 2])
