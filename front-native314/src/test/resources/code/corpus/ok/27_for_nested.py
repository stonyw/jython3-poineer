# probes: r1, r2
total = 0
for i in range(3):
    for j in range(3):
        if j == 1:
            continue
        total += i * 10 + j
r1 = total

found = []
for i in range(5):
    for j in range(5):
        if i * j == 6:
            found.append((i, j))
            break
    else:
        continue
    break
r2 = found
