# probes: r1, r2, r3, r4
acc = []
for ch in "abc":
    acc.append(ch)
r1 = acc

total = 0
for value in (1, 2, 3, 4):
    if value == 3:
        break
    total += value
else:
    total = -1
r2 = total

squares = []
for n in range(4):
    squares.append(n * n)
r3 = squares

keys = []
for k in {"a": 1, "b": 2}:
    keys.append(k)
r4 = keys
