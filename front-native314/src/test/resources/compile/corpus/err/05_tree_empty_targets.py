# probes: r1
module = compile("x = 1", "<a>", "exec", 1024)
module.body[0].targets = []
compile(module, "<b>", "exec")
