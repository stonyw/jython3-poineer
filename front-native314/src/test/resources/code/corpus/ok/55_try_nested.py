# probes: r1, r2, r3


def f():
    seen = []
    try:
        try:
            raise ValueError('inner')
        except ValueError:
            seen.append('inner')
            raise
    except ValueError as exc:
        seen.append('outer:' + str(exc))
    return seen


r1 = f()


def g():
    try:
        try:
            raise KeyError('k')
        finally:
            pass
    except (KeyError, ValueError) as exc:
        return type(exc).__name__


r2 = g()

r3 = 'none'
try:
    try:
        x = 1 / 0
    except ZeroDivisionError:
        raise ValueError('converted')
except ValueError as exc:
    r3 = str(exc)
