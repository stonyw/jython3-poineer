# probes: r1
try:
    try:
        raise ValueError('boom')
    finally:
        pass
except KeyError:
    pass
