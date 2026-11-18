# probes: r1, r2
try:
    try:
        raise ExceptionGroup('g', [ValueError('v'), TypeError('t')])
    except* ValueError:
        raise RuntimeError('from value')
    except* TypeError:
        raise RuntimeError('from type')
except BaseException as e:
    r1 = type(e).__name__
    r2 = [str(x) for x in e.exceptions]
