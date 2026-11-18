# probes: r1, r2
class Base:
    def hello(self):
        return "base"

class Child(Base):
    def hello(self):
        return "child+" + super().hello()

class Loud(Base):
    def hello(self):
        return super().hello().upper()

r1 = Child().hello()
r2 = Loud().hello()
