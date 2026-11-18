# probes: r1, r2, r3
def lookup(v):
    match v:
        case {}:
            if not v:
                return 'empty'
            return 'mapping'
    return 'not'


def fields(v):
    match v:
        case {'x': x, 'y': y}:
            return (x, y)
    return None


def rest_fields(v):
    match v:
        case {'a': a, **rest}:
            return (a, rest)
    return None


r1 = fields({'x': 1, 'y': 2})
r2 = rest_fields({'a': 1, 'b': 2, 'c': 3})
r3 = lookup({})
