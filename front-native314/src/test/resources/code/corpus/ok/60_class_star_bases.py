# probes: r1, r2, r3


class A:
    def a(self):
        return 'a'


class B:
    def b(self):
        return 'b'


bases = (A,)


class C(*bases, B):
    pass


c = C()
r1 = c.a() + c.b()


def make():
    extra = (A,)

    class D(*extra):
        def d(self):
            return 'd'

    return D


r2 = make()().d() + make()().a()

kw = {'answer': 42}


class E(**kw):
    pass


r3 = E.answer
