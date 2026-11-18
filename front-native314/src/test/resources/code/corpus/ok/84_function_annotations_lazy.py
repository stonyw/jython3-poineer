# probes: before, after, names
events = []


def note(value):
    events.append(value)
    return int


def f(a: note('ann')) -> None:
    pass


before = list(events)
_ = f.__annotations__
after = list(events)
names = list(f.__annotations__)
