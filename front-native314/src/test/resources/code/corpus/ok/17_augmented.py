# probes: r1, r2, r3, r4, r5
def holder():
    pass

holder.level = 4
holder.level += 3
r1 = holder.level

values = [1, 2, 3]
values[0] += 10
r2 = values

table = {"k": 5}
table["k"] **= 2
r3 = table

n = 7
n //= 2
r4 = n
n <<= 3
r5 = n
