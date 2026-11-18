# probes: r1, r2, r3, r4, r5, r6, r7
items = [0, 1, 2, 3, 4, 5]
r1 = items[1:4]
r2 = items[:3]
r3 = items[3:]
r4 = items[::2]
r5 = items[::-1]
items[1:3] = [9]
r6 = items
span = [0, 1, 2, 3, 4]
del span[1:3]
r7 = span
