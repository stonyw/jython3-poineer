class C:
    type Alias = int

    def m(self):
        type Inner[T] = list[T]
        return Inner


def f():
    type T = int
    return T
