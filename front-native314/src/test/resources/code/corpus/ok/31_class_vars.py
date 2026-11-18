# probes: r1, r2, r3, r4
class Counter:
    count = 0

    def bump(self):
        Counter.count = Counter.count + 1
        return Counter.count

c = Counter()
r1 = c.bump()
r2 = Counter.count
Counter.count = 100
r3 = c.count
r4 = Counter.bump(c)
