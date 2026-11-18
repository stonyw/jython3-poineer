# probes: r1, r2, r3
add = lambda a, b=10: a + b
r1 = add(1)
r2 = add(1, 2)
scale = lambda x, *, factor=2: x * factor
r3 = scale(3, factor=5)
