# probes: r1, r2, r3, r4, r5
x = "outer"
r1 = [x for x in range(3)]
r2 = x

def f():
    y = 100
    z = [y for y in range(3)]
    return y, z

r3 = f()

def g(limit):
    return [limit * i for i in range(3)]

r4 = g(4)

class C:
    x = 5
    values = [x for x in range(3)]
    keep = x

r5 = (C.values, C.keep)
