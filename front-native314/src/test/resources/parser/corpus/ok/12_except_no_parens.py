try:
    pass
except ValueError, TypeError:
    pass

try:
    pass
except KeyError, IndexError, LookupError:
    pass

try:
    pass
except* ArithmeticError, OSError:
    pass

try:
    pass
except (ValueError, TypeError) as error:
    pass
