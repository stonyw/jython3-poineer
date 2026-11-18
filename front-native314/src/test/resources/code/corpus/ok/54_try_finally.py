# probes: r1, r2, r3, r4
log = []


def f():
    try:
        log.append('body')
        return 'returned'
    finally:
        log.append('finally')


r1 = f()
r2 = list(log)

r3 = 'none'
try:
    try:
        raise ValueError('x')
    finally:
        r3 = 'cleaned'
except ValueError:
    r3 = r3 + '+caught'


def g():
    try:
        return 'try'
    finally:
        return 'finally'


r4 = g()
