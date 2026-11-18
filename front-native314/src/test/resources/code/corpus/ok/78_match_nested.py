# probes: r1, r2, r3
def deep(v):
    match v:
        case {'kind': 'pair', 'value': [a, {'n': n}]}:
            return (a, n)
        case ['cmd', *args] if args:
            return ('cmd', args)
        case _:
            return 'no'


r1 = deep({'kind': 'pair', 'value': [1, {'n': 2}]})
r2 = deep(['cmd', 1, 2])
r3 = deep(['cmd'])
