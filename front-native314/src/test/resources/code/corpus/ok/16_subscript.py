# probes: r1, r2, r3, r4
grid = [[1, 2], [3, 4]]
r1 = grid[1][0]
r2 = grid[-1][-1]

counts = {"a": 1}
counts["b"] = 2
r3 = counts
counts["a"] += 10
r4 = counts
