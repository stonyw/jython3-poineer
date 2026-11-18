# probes: r1, r2, r3, r4, r5
def between(x):
    return 1 < x <= 3

r1 = between(2)
r2 = between(4)
r3 = 2 in [1, 2, 3]
text = "a"
r4 = None is None and text is not None
r5 = (1, 2) < (1, 3)
