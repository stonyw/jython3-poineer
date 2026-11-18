# leading comment
x = 1
y = x + 2  # trailing comment

def f(a, b=2, *args, **kwargs) -> int:
    if a:
        return a
    elif b:
        return b
    else:
        return 0

class C:
    pass

while x:
    x -= 1
    if x == 0:
        break

for i in range(3):
    continue

match x:
    case 1:
        pass
    case _:
        pass

type Alias = int

with open("f") as fh:
    data = fh.read()

try:
    raise ValueError("x")
except ValueError as exc:
    print(exc)
finally:
    pass

lam = lambda q, *rest, k=1, **kw: (q, rest, k, kw)
del x
assert x, "message"
global y
