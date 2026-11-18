# probes: r1, r2
log = []


class Ctx:
    def __init__(self, tag):
        self.tag = tag

    def __enter__(self):
        log.append('e' + self.tag)
        return self

    def __exit__(self, *exc):
        log.append('x' + self.tag)
        return False


out = []
for i in range(3):
    with Ctx(str(i)):
        if i == 1:
            continue
        out.append(i)
        if i == 2:
            break

r1 = list(out)
r2 = list(log)
