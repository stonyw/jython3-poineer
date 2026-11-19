# probes: r1
expression = compile("a < b", "<a>", "eval", 1024)
expression.body.ops = []
compile(expression, "<b>", "eval")
