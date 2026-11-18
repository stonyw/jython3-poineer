# probes: r1, r2, r3, r4
name = 'x'
t = t'hello {name}'
r1 = type(t).__name__
r2 = t.strings
r3 = [i.value for i in t.interpolations]
r4 = [i.expression for i in t.interpolations]
