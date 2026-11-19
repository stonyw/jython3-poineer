# probes: r1, r2, r3, r4
def fields(exc):
    return (type(exc).__name__, exc.msg, exc.filename, exc.lineno, exc.offset,
            exc.end_lineno, exc.end_offset, exc.text)

try:
    compile("1 +", "<eval>", "eval")
except SyntaxError as exc:
    r1 = fields(exc)

try:
    compile("1 +", "<single>", "single")
except SyntaxError as exc:
    r2 = fields(exc)

try:
    compile("1 +", "<exec>", "exec")
except SyntaxError as exc:
    r3 = fields(exc)

try:
    compile("\n\n", "<blank>", "eval")
except SyntaxError as exc:
    r4 = fields(exc)
