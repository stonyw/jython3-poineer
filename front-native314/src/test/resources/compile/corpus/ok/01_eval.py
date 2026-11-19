# probes: r1, r2, r3
x = 10
r1 = eval("1 + 2")
r2 = eval("x * 3")
r3 = eval(compile("x - 4", "<expr>", "eval"))
