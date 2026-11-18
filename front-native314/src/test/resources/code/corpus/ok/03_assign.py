# probes: r1, r2, r3, r4
a = b = 5
r1 = a + b

first, second = 1, 2
first, second = second, first
r2 = [first, second]

head, *middle, tail = [1, 2, 3, 4, 5]
r3 = [head, middle, tail]

[c, d] = [7, 8]
r4 = c * d
