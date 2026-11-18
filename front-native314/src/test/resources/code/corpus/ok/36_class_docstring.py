# probes: r1, r2, r3
class Documented:
    """A documented class."""

    def __init__(self):
        self.value = 7

class Undocumented:
    pass

r1 = Documented.__doc__
r2 = Documented.__name__
r3 = Documented().value
