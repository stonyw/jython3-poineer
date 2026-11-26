"""平台边界探测：把「不支持」以明确异常的形式展示出来。

这些是本运行时已登记的结构性边界（硬墙）或有意的行为偏差，不是 bug；
清单与原因见 docs/plan/hard-walls-and-deviations.md。

运行：
    jy3 limits.py
"""

import os
import sys

from java.lang import Integer
from java.util import ArrayList


def show(label, fn):
    try:
        print(f"{label} -> {fn()}")
    except BaseException as exc:
        print(f"{label} -> {type(exc).__name__}: {exc}")


show("sys.getrefcount(None)", lambda: sys.getrefcount(None))
show("sys.getrefcount(obj)", lambda: sys.getrefcount(object()))
show("sys.getsizeof", lambda: sys.getsizeof([1]))
show("subclass Java class", lambda: type("L", (ArrayList,), {}))
show("java exception", lambda: Integer.parseInt("x"))
show("os.fork", lambda: hasattr(os, "fork"))
show("os.execv", lambda: hasattr(os, "execv"))
show("sys._current_frames", lambda: hasattr(sys, "_current_frames"))
show("sys.platform", lambda: sys.platform)
show("sys.implementation.name", lambda: sys.implementation.name)
show("sys.dont_write_bytecode", lambda: sys.dont_write_bytecode)
show("tracemalloc", lambda: __import__("tracemalloc").get_traced_memory())
show("faulthandler", lambda: __import__("faulthandler").is_enabled())
show("readline", lambda: __import__("readline").__name__)
show("sqlite3", lambda: __import__("sqlite3"))
show("compression.zstd", lambda: __import__("compression.zstd"))
show("ssl backend", lambda: __import__("ssl").OPENSSL_VERSION)
