# probes: r1
try:
    raise ExceptionGroup('group', [ValueError('x'), KeyError('y')])
except* ValueError:
    pass

r1 = 1
