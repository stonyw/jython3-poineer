# probes: r1
module = compile("x = 1", "<a>", "exec", 1024)
compile(module.body[0], "<b>", "exec")
