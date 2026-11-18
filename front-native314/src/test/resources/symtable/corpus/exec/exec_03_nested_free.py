def outer(a):
    b = a + 1

    def inner(c):
        nonlocal b
        b = c
        return a + b

    return inner


def maker():
    n = 0

    def inc():
        return n

    def dec():
        return n

    return inc, dec
