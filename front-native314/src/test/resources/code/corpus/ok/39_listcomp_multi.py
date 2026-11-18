# probes: r1, r2
r1 = [(x, y) for x in range(3) for y in range(x)]
r2 = [x + y for x in range(3) for y in range(3) if (x + y) % 2 == 0]
