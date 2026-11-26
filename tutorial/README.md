# Jython 3 使用教程

本教程面向使用者，讲清楚三件事：**在 JVM 上运行 Python 3.14 代码**、**Python 与 Java 双向互操作**、
**在 Java 程序里嵌入 Python 解释器**。所有示例都在本仓库实测过，命令与预期输出写在对应章节里；
做不到的能力会明确标注，不假装支持（权威清单见
[硬墙与具名偏差](../docs/plan/hard-walls-and-deviations.md)）。

## 这个项目是什么

- 目标：在 JVM 上运行 **CPython 3.14 语义**的 Python（不是 CPython 二进制兼容，不读写 `.pyc`）。
- 编译前端：自研 Java 实现的 3.14 tokenizer + PEG 解析器（默认），可选把 CPython 3.14 当
  「Stage A 编译器」使用（仅调试用）。
- 运行时：`org.python.core` 的 Python 对象模型与解释器；标准库直接分发 CPython 3.14 `Lib/`
  的纯 Python 部分，扩展模块用 Java 重写。
- 运行环境：**JDK 21 LTS 及以上**（本机另在 JDK 25 下跑过全部示例）。

## 五分钟上手

```bash
# 1. 构建安装产物（产物自带标准库，不需要系统里装 Python）
./gradlew :embedding:installDist

# 2. 运行
embedding/build/install/jy3/bin/jy3 -c "print('hello, jvm')"
# 预期输出：hello, jvm
```

## 目录

| 文档 | 内容 |
|---|---|
| [01-run-on-jvm.md](01-run-on-jvm.md) | 安装与运行：脚本、`-c`、`-m`、REPL、`-cp`、退出码、标准库位置 |
| [02-python-language.md](02-python-language.md) | 常见 Python 代码在 JVM 上跑通：语法特性、标准库巡览、已知边界 |
| [03-python-calls-java.md](03-python-calls-java.md) | Python → Java：导入、重载、集合协议、异常、SAM、类型映射 |
| [04-embed-python-in-java.md](04-embed-python-in-java.md) | Java → Python：`PythonInterpreter` 嵌入 API、执行片段、传值、接口代理 |
| [examples/](examples/) | 本教程所有可运行示例的源码 |

## 能力速览

已实测可用的主要面：

- 语言：类/继承/描述符/`dataclass`、生成器、异常组、`with`、f-string、`match`、PEP 695 泛型、
  `async`/`await` + 纯 Python `asyncio`、PEP 750 t-string、REPL 与 `-m`。
- 标准库：297 个 `sys.stdlib_module_names` 里 **259 个可导入**（本机实测，2026-11-26）；
  `bz2`/`lzma`（纯 Java 编解码器）、`pickle`、`dbm`（`dumb` 后端）、`cProfile` 均可用。
- 调试与剖析：`sys.settrace`（`call`/`line`/`return`/`exception`/`opcode` 事件与
  `frame.f_lineno` 跳转）、`sys.setprofile`、`sys.monitoring`（`PY_START`/`PY_RETURN`/`CALL`）、
  `cProfile`/`profile`/`pstats`。
- Java 互操作：`import java.util`、重载选择、bean 属性、集合协议、Java 异常、SAM 代理、`-cp` 加载
  第三方目录/jar（含 JDBC 驱动）；Java 侧可用 `PythonInterpreter` 执行片段、传值、取回结果、
  实现 Java 接口。
- 回归实测（本机，2026-11-26）：`test_json` 225 例全绿（1 skip）、`test_importlib` 335 例全绿
  （38 skip）、`test_types` 128 例全绿（2 skip）、`test_decimal` 584 例全绿（201 skip）、
  `test_bz2` 102 例全绿（1 skip）、`test_sys_settrace` 448 例 432 ok（余 6 例为确定性终结硬墙）、
  `test_runpy` 40 例中 12 例 error（`.pyc` 口径边界，见 [02](02-python-language.md#已知边界)）。

明确不支持的关键项（详见各章）：`sys.getrefcount` 对普通对象的真实计数、`sys.getsizeof`、
`fork`/`exec`、CPython C 扩展（numpy、ctypes、tkinter）、`_sqlite3`（改走 JDBC 路线）、
`zstd`、`__del__` 的确定性终结。
