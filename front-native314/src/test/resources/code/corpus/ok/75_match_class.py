# probes: r1, r2, r3, r4
class Point:
    __match_args__ = ('x', 'y')

    def __init__(self, x, y):
        self.x = x
        self.y = y


class Named:
    def __init__(self, name, value):
        self.name = name
        self.value = value


def classify(p):
    match p:
        case Point(0, 0):
            return 'origin'
        case Point(0, y):
            return ('on y', y)
        case Point(x, y):
            return ('point', x, y)
        case Named(value=0):
            return ('named zero',)
        case Named(name=n, value=v):
            return ('named', n, v)
    return 'other'


r1 = classify(Point(0, 0))
r2 = classify(Point(0, 5))
r3 = classify(Named('a', 7))
r4 = classify(3)
