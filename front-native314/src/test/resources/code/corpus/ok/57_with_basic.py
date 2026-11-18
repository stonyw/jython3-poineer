# probes: r1, r2, r3, r4
log = []


class Ctx:
    def __init__(self, tag):
        self.tag = tag

    def __enter__(self):
        log.append('enter:' + self.tag)
        return self.tag

    def __exit__(self, exc_type, exc, tb):
        log.append('exit:' + self.tag + ':' + str(exc_type is None))
        return False


def f():
    with Ctx('a') as x:
        return 'ret:' + x


r1 = f()
r2 = list(log)

r3 = 'none'
try:
    with Ctx('b'):
        raise ValueError('v')
except ValueError as exc:
    r3 = 'caught:' + str(exc)

r4 = list(log)
