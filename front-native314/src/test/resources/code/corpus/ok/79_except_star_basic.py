# probes: r1, r2, r3
caught = []

try:
    raise ExceptionGroup('g', [ValueError('a'), TypeError('b')])
except* ValueError as e:
    caught.append(('value', e.exceptions[0].args[0]))
except* TypeError as e:
    caught.append(('type', e.exceptions[0].args[0]))

try:
    raise ExceptionGroup('g', [ValueError('x'), ValueError('y')])
except* ValueError as e:
    r2 = (type(e).__name__, len(e.exceptions))

try:
    try:
        raise ExceptionGroup('g', [ValueError('v'), KeyError('k')])
    except* ValueError:
        pass
except ExceptionGroup as e:
    r3 = [type(x).__name__ for x in e.exceptions]

r1 = caught
