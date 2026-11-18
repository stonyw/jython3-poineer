# probes: r1, r2, r3
v = 42
t = t'{v!s}|{v!r}|{v!a}'
r1 = t.strings
r2 = [i.conversion for i in t.interpolations]
r3 = [i.expression for i in t.interpolations]
