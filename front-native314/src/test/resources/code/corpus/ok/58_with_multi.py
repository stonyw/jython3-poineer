# probes: r1, r2, r3, r4
log = []


class Ctx:
    def __init__(self, tag, suppress=False):
        self.tag = tag
        self.suppress = suppress

    def __enter__(self):
        log.append('enter' + self.tag)
        return self

    def __exit__(self, *exc):
        log.append('exit' + self.tag)
        return self.suppress


def f():
    with Ctx('a') as a, Ctx('b') as b:
        log.append('body')
        return 'done'


r1 = f()
r2 = list(log)

log.clear()
with Ctx('x'), Ctx('y', True):
    raise ValueError('swallowed')

r3 = 'after'
r4 = list(log)
