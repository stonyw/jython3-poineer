counter = 0


def bump():
    global counter
    counter += 1


def outer():
    value = 0

    def inner():
        nonlocal value
        value += 1
        return value

    return inner
