# probes: r1, r2, r3


class Meta(type):
    def __new__(mcls, name, bases, ns, **kw):
        cls = super().__new__(mcls, name, bases, ns)
        for key, value in kw.items():
            setattr(cls, key, value)
        return cls


class Base:
    def hello(self):
        return 'hi'


extra = (Base,)


class C(*extra, metaclass=Meta, **{'tag': 't'}):
    pass


r1 = C.tag
r2 = C().hello()
r3 = type(C).__name__
