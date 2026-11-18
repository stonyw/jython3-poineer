# probes: r1, r2, r3
class Point:
    def __init__(self, x, y):
        self.x = x
        self.y = y

    def total(self):
        return self.x + self.y

p = Point(1, 2)
r1 = p.total()
r2 = p.x
p.x = 10
r3 = p.total()
