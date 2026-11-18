def outer():
    y = 1

    def inner():
        y = 2
        nonlocal y

    return inner
