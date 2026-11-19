# probes: r1, r2, r3, r4, r5, r6, r7, r8, r9

# A Module tree the seam produced compiles back and runs.
tree = compile("total = a + b", "<tree>", "exec", 1024)
ns = {"a": 2, "b": 3}
exec(compile(tree, "<tree>", "exec"), ns)
r1 = ns["total"]

# The root kind decides the mode: Expression stays eval, Interactive stays single.
r2 = eval(compile(compile("a * b", "<expr>", "eval", 1024), "<expr>", "eval"), {"a": 6, "b": 7})
ns2 = {}
exec(compile(compile("y = 5", "<single>", "single", 1024), "<single>", "single"), ns2)
r3 = ns2["y"]

# The end positions the parser did not write come back equal to the start.
rebuilt = compile(compile("x = 1", "<a>", "exec", 1024), "<b>", "exec", 1024).body[0]
r4 = (type(rebuilt).__name__, rebuilt.lineno, rebuilt.col_offset,
      rebuilt.end_lineno, rebuilt.end_col_offset)

# Optional fields come back as None and list fields as empty lists, not omitted.
text = "def f(a, *, b=2):\n    return a"
back = compile(compile(text, "<a>", "exec", 1024), "<b>", "exec", 1024).body[0]
r5 = (back.type_comment, back.returns, back.decorator_list, back.type_params,
      back.args.vararg, back.args.kwarg, back.args.kw_defaults[0].value)

# Constants cross the seam as values, including the ones source text cannot spell.
ns3 = {}
exec(compile(compile(compile("v = (1, 2, 1e999, b'hi', 2j)", "<a>", "exec", 1024),
                     "<b>", "exec", 1024), "<c>", "exec"), ns3)
value = ns3["v"]
r6 = (value[0], value[1], value[2] > 1e308, value[3], value[4])

# ImportFrom keeps its level, including the 0 an absent level is converted to.
r7 = compile(compile("from os import path", "<a>", "exec", 1024), "<b>", "exec", 1024).body[0].level
r8 = compile(compile("from . import x", "<a>", "exec", 1024), "<b>", "exec", 1024).body[0].level

# A rebuilt Expression still evaluates to the same value.
r9 = eval(compile(compile("1 + 2", "<a>", "eval", 1024), "<b>", "eval"), {})
