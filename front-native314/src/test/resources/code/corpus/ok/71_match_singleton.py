# probes: r1, r2, r3
def what(x):
    match x:
        case None:
            return 'none'
        case True:
            return 'true'
        case False:
            return 'false'
    return 'other'


r1 = what(None)
r2 = what(True)
r3 = what(False)
