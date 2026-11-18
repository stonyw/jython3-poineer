# probes: r1, r2, r3
first, *rest = [1, 2, 3, 4]
r1 = (first, rest)

*a, b = "xyz"
r2 = (a, b)

def call(*args):
    return len(args)

r3 = call(*[1, 2, 3], 9)
