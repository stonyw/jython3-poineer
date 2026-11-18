# probes: r1, r2, r3
class A:
    def who(self):
        return "A"

class B:
    def who(self):
        return "B"

    def other(self):
        return 2

class C(A, B):
    pass

c = C()
r1 = c.who()
r2 = c.other()
r3 = len(C.__bases__)
