# probes: r1, r2, r3, r4
class Base:
    def name(self):
        return "Base"

    def greet(self):
        return "hello"

class Child(Base):
    def name(self):
        return "Child"

    def greet(self):
        return "hi " + self.name()

b = Base()
c = Child()
r1 = b.greet()
r2 = c.greet()
r3 = c.name()
r4 = isinstance(c, Base)
