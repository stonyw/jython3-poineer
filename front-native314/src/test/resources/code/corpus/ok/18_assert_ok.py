# probes: r1, r2
def check(x):
    assert x > 0, "must be positive"
    return x * 2

r1 = check(5)
assert True
r2 = "survived"
