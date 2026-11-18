def patterns(subject):
    match subject:
        case 1:
            pass
        case "s" | b"b" | 3.0 | 1j | True | False | None:
            pass
        case -1:
            pass
        case 1 + 2j:
            pass
        case x:
            pass
        case _:
            pass
        case [1, 2, *rest]:
            pass
        case (a, b):
            pass
        case (a,):
            pass
        case []:
            pass
        case [*_]:
            pass
        case {"k": v, **rest}:
            pass
        case {}:
            pass
        case Point(x=0, y=0) as origin:
            pass
        case Point(0, 1):
            pass
        case Point(x=1):
            pass
        case pkg.Point(x):
            pass
        case pkg.Point(x=1):
            pass
        case [Point(x=0)]:
            pass
        case Point() | None:
            pass
        case 3 if subject:
            pass
        case _ if (y := subject):
            pass
    match subject:
        case (1):
            pass
        case ((1)):
            pass
        case (1 | 2):
            pass
        case ((a, b)):
            pass
        case -1.5:
            pass
