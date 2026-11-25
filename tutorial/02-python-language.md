# 02 · 常见 Python 代码在 JVM 上跑通

Jython 3 编译并执行的是 **CPython 3.14 语义**的源码，因此绝大多数纯 Python 代码可以原样运行。
本章给出实测过的能力清单与已知边界。

## 1. 语言特性

运行 [examples/features.py](examples/features.py)：

```bash
jy3 tutorial/examples/features.py
```

预期输出（本机实测）：

```
dataclass: Point(x=3, y=4, tags=['origin']) 25
generator: [0, 1, 4, 9, 16]
closure: 2 5
f-string: 3.14  'x'
match: 1 2
exception: division by zero
with: """语言特性巡览：本文件在 Jython 3（JVM）与 CPython 3.14 下输出一致。
counter: 2
generic: 10
t-string: Template(strings=('hello ', ''), interpolations=(Interpolation('world', 'name', None, ''),))
```

已实测可用：

| 能力 | 说明 |
|---|---|
| 类 / 继承 / 多继承 / `super()` | 含 `__slots__`、描述符、`property`、类方法、静态方法、`__init_subclass__` |
| 元类 | `type()` 三参调用、`metaclass=`；ABCMeta 正常工作 |
| 数据模型 | `__eq__`/`__hash__`/`__getattr__`/`__iter__`/`__enter__`/运算符协议 |
| 函数 | 默认参数、仅关键字参数、`*args`/`**kwargs`、闭包与 `nonlocal`、装饰器、lambda |
| 生成器 / 迭代器 | `yield`、`yield from`、生成器表达式、`send`/`throw`/`close` |
| 推导式 | 列表/字典/集合/生成器，含多 `for` 与 `if` |
| 异常 | `try/except/else/finally`、`raise ... from`、异常组 `except*`、`traceback` |
| 上下文管理 | `with`、`contextlib.contextmanager`、`ExitStack` |
| 字符串 | f-string（含 `=`、嵌套、格式规格）、PEP 750 `t"..."` 模板字符串 |
| 模式匹配 | `match`/`case`：字面量、类模式、序列/映射模式、守卫、`as` |
| 类型语法 | PEP 695 `def f[T](...)`、`class C[T]`、`type X = ...`；`typing` 运行时可查询 |
| 异步 | `async def`/`await`/`async for`/`async with`、纯 Python `asyncio` |
| REPL / `-m` | 与 CPython 一致（见 [01](01-run-on-jvm.md)） |

## 2. 标准库

标准库发行版是 CPython 3.14 的纯 Python 部分：153 个顶层模块 + 36 个包，共 716 个 `.py` 文件
（约 23 MB）；扩展模块由 Java 实现并注册到 Java 侧模块表。

### 2.1 常见模块巡览

```bash
jy3 tutorial/examples/stdlib_tour.py
```

预期输出：

```
json: {"items": [{"name": "bolt", "qty": 3}]}
pathlib: /opt/lib/x.so
re: a#b#
csv: ['bolt', '3']
hashlib: ba7816bf8f01cfea
decimal: 3.3
fractions: 1/2
datetime: 2026-11-25
collections: [('a', 5), ('b', 2)]
elementtree: 1
INFO:logging works
asyncio ok
stdlib names: 297 | implementation: cpython
sqlite3: No module named '_sqlite3'
```

```bash
jy3 tutorial/examples/advanced.py
```

预期输出：

```
enum: red [<Color.RED: 1>]
abc: 9
functools: 120
itertools: [1, 3, 5, 7]
heapq: [1, 2, 3]
bisect: 1
struct: 42
base64: ankz
uuid: 00000000-0000-0000-0000-000000000000
copy: {'a': [1, {'b': 2}]}
weakref: True
pickle: 7
gc enabled: True
inspect: (a: int, b: int = 2) -> int | 两数相加。
traceback: ZeroDivisionError: division by zero
warnings: 1 hi
textwrap: a [...]
argparse: 9
configparser: v
threadpool: [0, 1, 4, 9, 16]
queue: [0, 1, 2]
threads: 4000
typing: <class 'list'> (<class 'str'>, <class 'int'>)
unittest: TestCase | [('a', 1), ('b', 1)]
```

### 2.2 可导入面（297 名普查）

本机 2026-11-25 实测：`sys.stdlib_module_names` 共 **297** 个，**252 个可导入**，43 个不可导入，
2 个（`this`、`antigravity`）按惯例跳过。43 个缺失项归为四类：

| 类别 | 模块 |
|---|---|
| CPython C 扩展（无对应实现） | `_bz2` `_ctypes` `_curses` `_curses_panel` `_dbm` `_gdbm` `_lsprof` `_lzma` `_pickle` `_posixshmem` `_sqlite3` `_tkinter` `_tracemalloc` `_zoneinfo` `_zstd` `_decimal` |
| 由上述扩展直接支撑的 Python 模块 | `bz2` `cProfile` `ctypes` `curses` `faulthandler` `lzma` `readline` `sqlite3` `tkinter` `tracemalloc` `turtle` |
| Windows / 平台专属 | `msvcrt` `nt` `_winapi` `_wmi` `_overlapped` `winreg` `winsound` `fcntl` `grp` `pwd` `syslog` |
| 子解释器 / 多进程 / 远程调试 | `_interpchannels` `_interpqueues` `_interpreters` `_multiprocessing` `multiprocessing` `_remote_debugging` |

其中若干项有**纯 Python 回退**，因此对应高层模块仍可用：

- `pickle` → 使用纯 Python 实现（`_pickle` 缺失只影响加速）。
- `decimal` → 使用 `_pydecimal`。
- `zoneinfo` → `ZoneInfo("Asia/Shanghai")` 实测可用（走 Java 时区数据）。

已验证可用的网络/归档面：`socket`、`selectors`、`ssl`（JSSE 后端，`urllib.request` 访问
HTTPS 实测 200）、`http.client`、`urllib.parse`、`zipfile`、`tarfile`、`gzip`、`tempfile`、
`shutil`、`dbm`（无可用后端时 `whichdb` 返回 `None`）。

## 3. 导入系统与字节码口径

- 导入时编译源码，**不写 CPython `.pyc`**，也不读 `__pycache__` 里的 CPython 字节码。
- `py_compile.compile()` / `compileall` 可用，产物沿用 `__pycache__/<name>.cpython-314.pyc`
  的**文件名与布局**，但内容是自有 `JY3C` 格式（magic `2b 0e 0d 0a`）。CPython 3.14 读取会报
  `ValueError: bad marshal data`；本运行时能读回。
- 「只有 `.pyc`、没有 `.py`」的模块导入时给出点名原因的 `ImportError`，例如：

  ```
  ImportError: cannot read CPython bytecode cache '/tmp/x/legacy.pyc' for legacy:
  this runtime compiles source, not CPython .pyc files
  ```

- zipimport 可用：把 `.zip`/`.jar` 加入 `sys.path` 后可按语义导入其中源码，且绝不向归档写回。

`test_runpy` 的 12 个 error 全部源自测试辅助函数 `test/support/import_helper.py:make_legacy_pyc`
需要真实的 CPython `.pyc`（`__pycache__/xxx.cpython-314.pyc`），而本运行时不产出该文件；
这不是 `runpy` 语义缺失——`jy3 -m json.tool`、`-m unittest` 实测均正常。

## 4. 已知边界

运行 [examples/limits.py](examples/limits.py) 可复现下表：

| 探测 | 实测结果 | 原因 |
|---|---|---|
| `sys.getrefcount(None)` | `3221225472`（即 `3 << 30`） | 不可变单例的哨兵值 |
| `sys.getrefcount(obj)` | `NotImplementedError` | JVM 不维护引用计数，无法给出真实计数 |
| `sys.getsizeof` | `AttributeError` | 对象布局由 JVM 决定，没有有意义的大小 |
| `class L(ArrayList)` | `NotImplementedError: subclassing 'ArrayList' is not implemented` | 继承 Java 类未实现 |
| `os.fork` / `os.execv` | 不存在 | 进程模型不支持 fork/exec |
| `sys._current_frames` | 不存在 | 无 CPython 帧对象可枚举 |
| `sys.platform` | `darwin` | 为兼容标准库分支而报告宿主平台 |
| `sys.implementation.name` | `cpython` | 为使标准库走 CPython 分支而报告的兼容值 |
| `sys.dont_write_bytecode` | `False`（默认值，可设置） | 属性语义保留；本运行时不写 `.pyc` 与此无关 |
| `tracemalloc` / `faulthandler` / `readline` | `ModuleNotFoundError` | 对应 C 扩展未实现 |
| `ssl.OPENSSL_VERSION` | `Jy3 JSSE (not OpenSSL)` | TLS 走 JDK 实现 |
| `__del__` 执行时机 | 不确定 | JVM 无引用计数归零时点，依赖终结器的逻辑不可对齐 |

还有一类「能跑但语义有偏差」的项（`-O` 不改变 `__debug__`、`sys.getrecursionlimit` 固定为
1000 等），完整清单以 [硬墙与具名偏差](../docs/plan/hard-walls-and-deviations.md) 为准。

## 5. 并发与 GC 提示

- `threading`、`queue`、`concurrent.futures.ThreadPoolExecutor` 实测可用（4 线程各 1000 次
  自增得 4000）。
- `asyncio` 走纯 Python 实现 + Java 侧 `_asyncio` 注册的 `_CFuture`/`_CTask`；事件循环基于
  `selectors`。
- 不要依赖 `weakref` 回调或 `__del__` 的**时点**：JVM GC 何时回收由 JVM 决定。
- `sys.getrecursionlimit()` 返回 1000，但实际深度受 JVM 栈限制；需要深递归时用显式栈或调大
  JVM 的 `-Xss`。
