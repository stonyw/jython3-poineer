# probes: r1, r2, r3
def kind(v):
    match v:
        case 1 | 2 | 3:
            return 'small'
        case [x] | (x,):
            return ('single', x)
        case _:
            return 'other'


r1 = kind(2)
r2 = kind([9])
r3 = kind((8,))
