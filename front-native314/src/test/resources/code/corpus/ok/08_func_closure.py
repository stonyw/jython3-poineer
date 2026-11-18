# probes: r1, r2, r3
def outer(a):
    b = 10

    def middle(c):
        def inner(d):
            nonlocal b
            b += 1
            return a + b + c + d
        return inner

    return middle

f = outer(1)(2)
r1 = f(3)
r2 = f(3)
r3 = f(3)
