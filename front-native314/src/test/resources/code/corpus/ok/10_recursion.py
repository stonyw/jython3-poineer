# probes: r1, r2
def fact(n):
    if n <= 1:
        return 1
    return n * fact(n - 1)

r1 = fact(5)
r2 = fact(10)
