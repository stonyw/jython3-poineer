# probes: r1
module = compile("f()", "<a>", "exec", 1024)
module.body[0].value.func.id = None
compile(module, "<b>", "exec")
