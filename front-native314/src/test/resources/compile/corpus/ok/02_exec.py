# probes: r1, r2, r3
ns = {}
exec("a = 2\nb = a ** 3\n", ns)
r1 = sorted(ns)
r2 = ns["b"]
exec("c = 4", globals())
r3 = c
