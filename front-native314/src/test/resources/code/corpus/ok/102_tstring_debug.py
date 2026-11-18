# probes: r1, r2, r3, r4, r5
x = 7
t = t'{x=} {x = !s} {x=:>4}'
r1 = t.strings
r2 = [i.expression for i in t.interpolations]
r3 = [i.conversion for i in t.interpolations]
r4 = [i.format_spec for i in t.interpolations]
r5 = [i.value for i in t.interpolations]
