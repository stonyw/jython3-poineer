# probes: r1, r2, r3, r4
r1 = 'none'
try:
    raise KeyError('k')
except ValueError:
    r1 = 'value'
except (KeyError, TypeError) as exc:
    r1 = 'key:' + str(exc)

r2 = 'unset'
try:
    x = 1
except Exception:
    r2 = 'bad'
else:
    r2 = 'ok'

r3 = 'none'
try:
    {}['missing']
except LookupError:
    r3 = 'lookup'

r4 = 'none'
try:
    raise ValueError('v')
except Exception:
    try:
        raise RuntimeError('r')
    except RuntimeError as inner:
        r4 = 'nested:' + str(inner)
