# probes: r1, r2
data = b"# -*- coding: latin-1 -*-\nname = 'caf\xe9'\n"
ns = {}
exec(compile(data, "<bytes>", "exec"), ns)
r1 = ns["name"]
r2 = eval(compile(b"1 + 1", "<bytes>", "eval"))
