# probes: r1, r2, r3
try:
    try:
        raise ValueError('cause')
    except ValueError as exc:
        raise RuntimeError('effect') from exc
except RuntimeError as exc:
    r1 = str(exc)
    r2 = str(exc.__cause__)
    r3 = type(exc.__cause__).__name__
