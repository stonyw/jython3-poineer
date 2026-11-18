# probes: r1, r2, r3, r4
r1 = list(x * 2 for x in range(3))
r2 = list((x, y) for x in range(2) for y in range(2) if x != y)
g = (x for x in range(3))
r3 = next(g)
r4 = list(g)
