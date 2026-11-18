# probes: r1, r2, r3, r4
log = []


def source():
    log.append('source')
    yield 10
    yield 20


expr = (x + 1 for x in source())
r1 = list(log)
r2 = next(expr)
r3 = list(log)
r4 = list(expr)
