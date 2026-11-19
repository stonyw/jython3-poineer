# probes: r1, r2, r3, r4
ns = {}
exec(compile("x = 5", "<exec>", "exec"), ns)
r1 = ns["x"]
r2 = eval(compile("1 if True else 2", "<eval>", "eval"))
ns2 = {}
exec(compile("y = 6", "<single>", "single"), ns2)
r3 = ns2["y"]
r4 = compile("z = 7", "<single>", "single").co_name
