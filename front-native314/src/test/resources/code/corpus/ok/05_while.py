# probes: r1, r2, r3
i = 0
total = 0
while i < 10:
    i += 1
    if i % 2:
        continue
    if i > 6:
        break
    total += i
else:
    total = -1
r1 = total
r2 = i

j = 0
while j < 3:
    j += 1
else:
    j += 10
r3 = j
