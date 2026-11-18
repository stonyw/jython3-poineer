x: int
y: "Z"


def f(a: int, b: "B") -> "R":
    c: int = 1
    return a + c


class C:
    d: int
    e: "E" = 2

    def m(self, p: int) -> "C":
        return self
