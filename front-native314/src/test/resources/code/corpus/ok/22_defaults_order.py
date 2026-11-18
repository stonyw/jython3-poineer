# probes: r1
log = []

def note(value):
    log.append(value)
    return value

def f(a=note("a"), b=note("b")):
    return (a, b)

r1 = (log, f.__defaults__)
