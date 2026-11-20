# probes: r1, r2, r3, r4, r5, r6, r7
import sys


def swallowed():
    try:
        raise ValueError("swallowed")
    finally:
        return "returned"


def escaped():
    for i in range(3):
        try:
            raise ValueError("loop")
        finally:
            break
    return i


def cleaned():
    """a
    b
    """


class Documented:
    """x
    y
    """


def padded():
    """  a\n      b  \n    """


def tabbed():
    """a\n\tb\n\t"""


r1 = swallowed()
r2 = (sys.exc_info()[0], sys.exc_info()[1])
r3 = escaped()
r4 = cleaned.__doc__
r5 = Documented.__doc__
r6 = padded.__doc__
r7 = tabbed.__doc__
