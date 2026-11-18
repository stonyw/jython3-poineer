def f(n):
    a = [i for i in range(n)]
    b = {i: i * 2 for i in range(n) if i}
    c = {i for i in range(n)}
    d = (i for i in range(n))
    e = [i for j in range(n) for i in range(j)]
    return a, b, c, d, e


class C:
    v = [i for i in range(3)]

    def m(self):
        w = [i for i in range(3)]
        return w
