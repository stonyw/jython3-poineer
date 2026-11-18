# probes: r1, r2
try:
    raise ValueError('boom')
except ValueError as e:
    r1 = str(e)

try:
    e
except NameError:
    r2 = 'cleared'
