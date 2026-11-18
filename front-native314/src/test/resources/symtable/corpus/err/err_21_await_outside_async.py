def f():
    return [await g() for _ in range(3)]
