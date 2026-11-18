def f():
    return [1 for z in range(3) if (y := z) for y in range(2)]
