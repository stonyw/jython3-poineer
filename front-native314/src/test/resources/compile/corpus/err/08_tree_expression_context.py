# probes: r1
module = compile("x = 1", "<a>", "exec", 1024)
store = module.body[0].targets[0].ctx
name = compile("x", "<b>", "eval", 1024)
name.body.ctx = store
compile(name, "<c>", "eval")
