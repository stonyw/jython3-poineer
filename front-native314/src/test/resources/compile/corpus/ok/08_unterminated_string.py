# probes: r1, r2
# A triple-quoted string that never closes is a lexical failure, not a token stream the parser can
# report on. The prompt asks the same question every line, so the answer has to be the tokenizer's
# own sentence with the position it recorded, in every mode.
def fields(exc):
    return (type(exc).__name__, exc.msg, exc.filename, exc.lineno, exc.offset,
            exc.end_lineno, exc.end_offset, exc.text)

try:
    compile("'''abc", "<triple>", "single")
except SyntaxError as exc:
    r1 = fields(exc)

try:
    compile('f"""{1}', "<ftriple>", "single")
except SyntaxError as exc:
    r2 = fields(exc)
