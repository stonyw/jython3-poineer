"""常用标准库进阶巡览：enum/abc/typing/itertools/线程池/queue/weakref/pickle/argparse 等。

运行：
    jy3 advanced.py
"""

import abc
import argparse
import base64
import bisect
import configparser
import copy
import enum
import functools
import gc
import heapq
import inspect
import itertools
import pickle
import queue
import struct
import textwrap
import threading
import traceback
import typing
import unittest
import uuid
import warnings
import weakref
from collections import Counter
from concurrent.futures import ThreadPoolExecutor


class Color(enum.Enum):
    RED = 1

    def label(self):
        return self.name.lower()


class Shape(abc.ABC):
    @abc.abstractmethod
    def area(self):
        ...


class Square(Shape):
    def __init__(self, side):
        self.side = side

    def area(self):
        return self.side ** 2


print("enum:", Color.RED.label(), list(Color))
print("abc:", Square(3).area())
print("functools:", functools.reduce(lambda a, b: a * b, range(1, 6)))
print("itertools:", list(itertools.islice(itertools.count(1, 2), 4)))
print("heapq:", heapq.nsmallest(3, [5, 1, 4, 2, 3]))
print("bisect:", bisect.bisect_left([1, 3, 5], 3))
print("struct:", struct.unpack(">I", struct.pack(">I", 42))[0])
print("base64:", base64.b64encode(b"jy3").decode())
print("uuid:", uuid.UUID(int=0))
print("copy:", copy.deepcopy({"a": [1, {"b": 2}]}))


class Box:
    pass


box = Box()
ref = weakref.ref(box)
print("weakref:", ref() is box)


class Payload:
    def __init__(self, value):
        self.value = value


print("pickle:", pickle.loads(pickle.dumps(Payload(7))).value)
print("gc enabled:", gc.isenabled())


def add(a: int, b: int = 2) -> int:
    """两数相加。"""
    return a + b


print("inspect:", inspect.signature(add), "|", inspect.getdoc(add))

try:
    1 / 0
except ZeroDivisionError:
    print("traceback:", traceback.format_exc().splitlines()[-1])

with warnings.catch_warnings(record=True) as caught:
    warnings.simplefilter("always")
    warnings.warn("hi")
    print("warnings:", len(caught), caught[0].message)

print("textwrap:", textwrap.shorten("a b c d e", width=7))

parser = argparse.ArgumentParser(prog="tour")
parser.add_argument("--n", type=int, default=1)
print("argparse:", parser.parse_args(["--n", "9"]).n)

conf = configparser.ConfigParser()
conf.read_string("[s]\nk=v\n")
print("configparser:", conf["s"]["k"])

with ThreadPoolExecutor(max_workers=4) as pool:
    print("threadpool:", sorted(pool.map(lambda x: x * x, range(5))))

q = queue.Queue()
for i in range(3):
    q.put(i)
print("queue:", [q.get() for _ in range(3)])

lock = threading.Lock()
counter = [0]


def bump():
    for _ in range(1000):
        with lock:
            counter[0] += 1


threads = [threading.Thread(target=bump) for _ in range(4)]
for t in threads:
    t.start()
for t in threads:
    t.join()
print("threads:", counter[0])

print("typing:", typing.get_origin(list[int]), typing.get_args(dict[str, int]))
print("unittest:", unittest.TestCase.__name__, "|", Counter("ab").most_common())
