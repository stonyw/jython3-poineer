def gen():
    yield 1
    yield from range(3)


def wrap():
    def inner():
        yield from gen()

    return inner


def genexp():
    return (x * 2 for x in range(3))
