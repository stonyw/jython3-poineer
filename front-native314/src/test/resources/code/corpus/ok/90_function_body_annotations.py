# probes: result, unbound, annotate
def f():
    x: int
    y: str = 'v'
    return y, 'x' in locals()


result = f()
unbound = result[1]
annotate = f.__annotate__ is None
