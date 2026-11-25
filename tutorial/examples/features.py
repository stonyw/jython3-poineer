"""语言特性巡览：本文件在 Jython 3（JVM）与 CPython 3.14 下输出一致。

运行：
    jy3 features.py
"""

from dataclasses import dataclass, field


@dataclass
class Point:
    x: int
    y: int
    tags: list[str] = field(default_factory=list)

    def norm2(self) -> int:
        return self.x ** 2 + self.y ** 2


def gen(n):
    for i in range(n):
        yield i * i


def outer():
    total = 0

    def inner(v):
        nonlocal total
        total += v
        return total

    return inner


class Counter:
    def __init__(self):
        self._n = 0

    @property
    def n(self):
        return self._n

    def bump(self):
        self._n += 1
        return self


p = Point(3, 4, ["origin"])
print("dataclass:", p, p.norm2())

print("generator:", list(gen(5)))

f = outer()
print("closure:", f(2), f(3))

print("f-string:", f"{3.14159:.2f} {'x'!r:>4}")

match {"kind": "vec", "value": [1, 2]}:
    case {"kind": "vec", "value": [a, b]}:
        print("match:", a, b)
    case _:
        print("match: no")

try:
    1 / 0
except ZeroDivisionError as exc:
    print("exception:", exc)

print("with:", end=" ")
with open(__file__, encoding="utf-8") as fh:
    first = fh.readline().strip()
print(first)

print("counter:", Counter().bump().bump().n)

# PEP 695 泛型
def first_item[T](items: list[T]) -> T:
    return items[0]

print("generic:", first_item([10, 20]))

# PEP 750 模板字符串
name = "world"
print("t-string:", t"hello {name}")
