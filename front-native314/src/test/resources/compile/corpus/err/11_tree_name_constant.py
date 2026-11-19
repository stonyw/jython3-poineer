# probes: r1
expression = compile("x", "<a>", "eval", 1024)
expression.body.id = "None"
compile(expression, "<b>", "eval")
