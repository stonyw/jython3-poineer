# probes: r1, r2, r3, r4, r5, r6, r7, r8
class Base:
    def tag(self):
        return "base"


class Widget(Base):
    def tag(self):
        return "widget+" + super().tag()

    def __private(self):
        return "private"

    def reached(self):
        return self.__private()

    def with_parameter(self, __value):
        return __value

    def counted(self):
        return [n for n in range(3) if (lambda: n)() >= 0]


def outer():
    shared = "outer-local"

    class Body:
        shared = "class-local"
        listed = [shared for _ in range(1)]

        def reads(self):
            return shared

    return Body


class Keys:
    def __getitem__(self, key):
        return key


r1 = Widget().tag()
r2 = Widget().reached()
r3 = Widget().with_parameter(7)
r4 = Widget().counted()
r5 = [True & True, True & 1, False | False, True ^ True]
r6 = Keys()[1:3,]
r7 = outer().listed
r8 = outer()().reads()
