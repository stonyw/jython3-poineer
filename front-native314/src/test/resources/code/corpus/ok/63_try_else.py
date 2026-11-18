# probes: r1, r2, r3
log = []


def f(fail):
    try:
        log.append('try')
        if fail:
            raise ValueError('x')
    except ValueError:
        log.append('except')
        return 'except'
    else:
        log.append('else')
        return 'else'
    finally:
        log.append('finally')


r1 = f(False)
r2 = f(True)
r3 = list(log)
