# probes: r1, r2, r3, r4
events = []


def f(x):
    try:
        events.append('body')
        return x * 10
    finally:
        events.append('finally')

        def helper(value: int = x) -> int:
            return value + 1

        class Box:
            inner = 7

        events.append(helper())
        events.append(Box.inner)


r1 = f(2)
r2 = list(events)


def g():
    try:
        raise ValueError('boom')
    finally:
        def nested():
            return 'nested'

        global r3
        r3 = nested()


try:
    g()
except ValueError as exc:
    r4 = str(exc)
