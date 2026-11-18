# probes: names, types, value, static, method_names
class C:
    x: int
    y: str = 'a'

    def m(self, p: bytes) -> bool:
        return True


names = list(C.__annotations__)
types = [C.__annotations__[name].__name__ for name in names]
value = C.y
static = C.__static_attributes__
method_names = list(C.m.__annotations__)
