# probes: r1, r2, r3
def sign(x):
    return "neg" if x < 0 else "nonneg"

r1 = sign(-1)
r2 = sign(0)

data = [1, 2, 3]
if (n := len(data)) > 2:
    r3 = n * 2
