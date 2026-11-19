# probes: r1, r2, r3, r4, r5
# A comprehension's append opcode names the accumulator by its depth. The accumulator sits below the
# loop's iterators, not below the names the comprehension saves, so a target that unpacks names one
# iterator's worth of values must not move that depth.
pairs = [(1, 2), (3, 4), (5, 6)]

r1 = sorted({x for x, y in pairs if y > 2})
r2 = [x + y for x, y in pairs]
r3 = {(x, y) for x, y in pairs}
r4 = {x: y for x, y in pairs}
r5 = [x for x, y in pairs for z in (y,)]
