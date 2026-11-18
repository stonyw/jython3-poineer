# probes: r1, r2, r3
def pair(a, b=0):
    return (a, b)

r1 = pair(1)
r2 = pair(*[3, 4])
args = [5]
kw = {"b": 6}
r3 = pair(*args, **kw)
