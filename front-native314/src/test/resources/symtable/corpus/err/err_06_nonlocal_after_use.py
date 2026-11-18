def outer():
    y = 1

    def inner():
        print(y)
        nonlocal y

    return inner
