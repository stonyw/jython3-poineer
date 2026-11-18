# probes: r1, r2, r3
class Meta(type):
    def __new__(cls, name, bases, namespace):
        namespace["tag"] = "made"
        created = super().__new__(cls, name, bases, namespace)
        created.size = 3
        return created

class Widget(metaclass=Meta):
    pass

r1 = Widget.tag
r2 = type(Widget).__name__
r3 = Widget.size
