from os import *


def f():
    import sys
    from json import loads as parse
    return sys, parse


def g():
    from . import sibling
    return sibling
