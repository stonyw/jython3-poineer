"""Module docstring."""

import os
import os.path as osp
from . import sibling
from ..pkg import (a as b, c)
from module import *

x = 1
y = x = 2
a, b = b, a
(a) = 3
z: int
w: list[int] = []
q: int = 1
i = j = k = 0
x += 1
x -= 1
x *= 2
x /= 2
x //= 2
x %= 2
x **= 2
x <<= 1
x >>= 1
x &= 3
x |= 3
x ^= 3
del a
del a, b
pass
assert x
assert x, "boom"
global g1, g2


def scope():
    nonlocal_target = 1

    def inner():
        nonlocal nonlocal_target
        nonlocal_target = 2
    return inner
