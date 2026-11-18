# probes: r1, r2
events = []

try:
    raise ExceptionGroup('g', [ValueError('a')])
except* ValueError:
    events.append('clause')
finally:
    events.append('finally')

r1 = events
r2 = 'done'
