# probes: r1, r2, r3, r4
def f(a, b=2, *args, c=3, **kw):
    return (a, b, len(args), c, len(kw))

def g(a, b, /, c):
    return a * 100 + b * 10 + c

r1 = f(1)
r2 = f(1, 5, 7, 8, c=9, d=10)
r3 = f(*[1, 2, 3], **{"c": 4, "e": 5})
r4 = g(1, 2, 3)
