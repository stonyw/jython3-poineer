# probes: r1
module = compile("if True:\n    pass", "<a>", "exec", 1024)
module.body[0].body = []
compile(module, "<b>", "exec")
