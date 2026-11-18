# probes: r1, r2, r3, r4, r5
x = 2
w = 4
t = t'{x:{w}d}|{f"v={x}"}|{x + 1}|{t"inner"}'
r1 = t.strings
r2 = [i.expression for i in t.interpolations]
r3 = [i.format_spec for i in t.interpolations]
r4 = [i.value for i in t.interpolations]
r5 = [type(i.value).__name__ for i in t.interpolations]
