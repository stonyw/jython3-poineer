def f():
    x = 1
    del x
    g = lambda a, b=x: a + b
    return g


class C:
    global CLASSLET

    CLASSLET = 1
