# probes: r1, r2, r3, r4
value = 3
width = 6
t = t'[{value:>{width}d}][{value:03}]'
r1 = t.strings
r2 = [i.format_spec for i in t.interpolations]
r3 = [i.value for i in t.interpolations]
r4 = [i.expression for i in t.interpolations]
