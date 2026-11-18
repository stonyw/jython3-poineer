# probes: r1, r2, r3
class Outer:
    class Inner:
        def value(self):
            return 42

    def make(self):
        return Outer.Inner()

r1 = Outer.Inner().value()
r2 = Outer().make().value()
r3 = Outer.Inner.__qualname__
