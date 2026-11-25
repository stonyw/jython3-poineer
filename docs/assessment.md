# Jython 3 整体评估（2026-11-25）

> 本文只做核实与结论：给出当前可用面、待安排的工作、以及**分口径**的完成度估计。
> 所有数字都来自本机实测或已在计划文档登记的终值；未复测的项会标注来源。
> 配套的使用文档见 [tutorial/](../tutorial/README.md)。

## 1. 结论摘要

| 口径 | 含义 | 估计完成度 |
|---|---|---|
| **A. 对标 CPython 3.14 全功能** | 含 CPython C 扩展 ABI 生态（numpy/ctypes/tkinter…） | **约 70%**（±5） |
| **B. Jython 3 自定目标** | py3.14 语言语义 + 纯 Python 标准库 + Java 互操作与嵌入；不含 CPython C-ABI | **约 85%**（±5） |
| **C. MVP 验收判据** | PLAN §0 的四条能力 + M5 §3.1 的七条判据 | **100%**（已全部实测兑现） |

口径 A 主要被「C 扩展 ABI 兼容」这一整块拖低：它被明确列为不做（PLAN §8），但确实属于
「CPython 完整功能」的一部分，所以给出两个数字而不是一个。若只看「在 JVM 上跑 Python 3.14 代码」
这个项目目标，应读口径 B。

## 2. 完成度的构成（权重与打分）

### 2.1 分项打分

| 分项 | 权重（A） | 打分 | 判据 |
|---|---|---|---|
| 语言前端 + 运行时语义 | 35% | 92 | M5 §3.1 七条全部实测通过；17 套回归 A/B 逐测试名对拍、15 套零差异；`test_types`/`test_importlib`/`test_json` 现全绿；余量只落在 12 条硬墙 |
| 标准库可用面 | 30% | 82 | 297 名中 252 可导入（85%）；但导入不等于功能完整（`ssl` 无 `_wrap_bio`、`hashlib` 部分算法、无 `sqlite3`、无 `bz2`/`lzma`） |
| C 扩展 / C-API 兼容 | 20% | 8 | 明确不做；已用 Java 重写的部分（`_elementtree`、`_queue`、`_hashlib`、`_datetime` 胶囊等）按「Java 实现」计分，不具备 CPython ABI |
| Java 互操作 | 10% | 78 | MVP 四条达成；缺口：Java 类子类化、`@Exposed`、数组切片、`__tojava__` 另一侧、泛型签名 |
| 工具链 / 分发 / 嵌入 | 5% | 75 | `installDist`/`distZip`、`-cp`、`PythonInterpreter` 可用；缺：`.class` 导出与 JIT（D3 后置）、Maven 发布、pip 安装第三方包 |

加权（口径 A）：`0.35×0.92 + 0.30×0.82 + 0.20×0.08 + 0.10×0.78 + 0.05×0.75 = 0.6995 ≈ 70%`。

口径 B 把「C 扩展 ABI」的 20% 权重剔除后按剩余 80% 归一：
`(0.322 + 0.246 + 0.078 + 0.0375) / 0.80 ≈ 85%`。

### 2.2 为什么不是更高

- 标准库 43 个模块缺失或不可导入，其中 `sqlite3`/`multiprocessing`/`tkinter`/`readline`
  是实际工程里常见依赖；`pip` 也没有（只有 `ensurepip.version()`），第三方纯 Python 包需手工
  放进 `site-packages`。
- Java 互操作是「够用」而非「完备」：不能继承 Java 类，数组支持是 `java.lang.reflect.Array`
  级别，集合不支持切片。
- 没有 JVM 字节码生成/JIT：解释执行，性能不是当前目标。

### 2.3 为什么不是更低

- 语言面已经过 17 套 CPython 回归逐测试名对拍（15 套零差异），且默认前端**不需要 CPython**；
- `test_importlib` 335 例、`test_json` 200 例、`test_types` 128 例在本机实测 0 失败 0 错误；
- 嵌入 API、`-cp` 加载第三方 jar、Python↔Java 双向调用都有可运行 demo 与 JUnit 门禁。

## 3. 实测证据（2026-11-25，本机）

环境：macOS arm64，JDK 21.0.12.1（另在 JDK 25 下跑过教程示例），默认原生前端，
安装产物 `embedding/build/install/jy3`。

| 项 | 命令 | 实测结果 |
|---|---|---|
| 完整门禁 | `env -u PYTHONPATH ./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` | BUILD SUCCESSFUL；JUnit **1960** 例 0F/0E（runtime 759 / embedding 627 / front-native314 574）；harness 12 套 PASS，`surprises: 0` |
| 297 名普查 | `jy3 census.py`（遍历 `sys.stdlib_module_names`，跳过 `this`/`antigravity`） | **252 OK / 43 ModuleNotFoundError / 2 skip** |
| `test_json` | `jy3 -m unittest test.test_json.*`（16 个子模块 + `test_tool`） | **200 例：199 pass / 1 skip / 0F / 0E** |
| `test_importlib` | `jy3 -m test.test_importlib` | **335 例：297 pass / 38 skip / 0F / 0E** |
| `test_types` | `jy3 --harness test_types` | **128 例：126 pass / 2 skip / 0F / 0E** |
| `test_runpy` | `jy3 --harness test_runpy` | **40 例：28 pass / 12 error**，12 例全部是 `make_legacy_pyc` 需要真实 CPython `.pyc` |
| `test_asyncio.test_futures2` | `jy3 -m unittest test.test_asyncio.test_futures2` | **7 例：5 pass / 2 fail**（`__del__` 确定性终结硬墙） |
| `test_asyncio.test_eager_task_factory` | `jy3 -m unittest ...test_eager_task_factory` | **48 例全绿** |
| 离线启动 | `jy3 -c "print(1+1)"` | `2`，exit 0 |
| 教程示例 | `jy3 tutorial/examples/*.py`、`java EmbedDemo` | 全部按文档输出跑通（见 `tutorial/`） |

已在计划文档登记、本次未重跑的终值（来源：[extension-batches.md](plan/extension-batches.md) §2、
[PLAN.md](../PLAN.md) §4）：

- `test_xml_etree` 233 例 0F/0E/7S；`test_xml_etree_c` 250 例 0F/3E（`SizeofTest` 需
  `sys.getsizeof`）/7S。
- `test_locale` 66 例 0F/0E/1S；`test_cmath` 33 例 0F/0E/1S；`test_bisect` 46、`test_heapq` 69
  全绿；`test_uuid` 120 例 0F/2E/18S；`test_hmac` 146 例 3F/8E/3S。
- `test_asyncio.test_tasks` 1110 例 25F/16E/2S（M6-e 切片 2 解锁 800 例后的余项）。

## 4. 目前可用的功能

按用户视角分组（教程章节给出可运行示例）：

### 4.1 运行 Python

- `jy3 script.py`、`jy3 -c`、`jy3 -m`、REPL、`-i`、管道 stdin、`-S/-E/-I`、`-cp`。
- 离线启动：不依赖系统里的 CPython；标准库随安装产物分发（153 个顶层模块 + 36 个包，
  716 个 `.py`，约 23 MB）。
- 语法：3.14 全量（含 `match`、PEP 695、PEP 750 t-string、`except*`、`async` 家族）。
- 导入：包/命名空间包、zipimport（`.zip`/`.jar` 内源码）、自有 `JY3C` 缓存、`py_compile`。

### 4.2 标准库

- 252/297 可导入。常用面实测可用：`json`、`pathlib`、`re`、`csv`、`hashlib`、`decimal`、
  `fractions`、`datetime`、`collections`、`itertools`、`functools`、`enum`、`abc`、`typing`、
  `dataclasses`、`logging`、`unittest`、`argparse`、`configparser`、`pickle`、`weakref`、
  `zipfile`、`tarfile`、`gzip`、`socket`、`selectors`、`ssl`（JSSE）、`urllib.request`
  （HTTPS 实测 200）、`xml.etree`、`zoneinfo`、`asyncio`、`threading`、`queue`、
  `concurrent.futures`。
- 缺失面按类归在 [tutorial/02](../tutorial/02-python-language.md#22-可导入面297-名普查)。

### 4.3 Java 互操作

- Python → Java：`import java.util`、嵌套类、重载选择、bean 属性、集合协议、Java 异常、
  SAM lambda、`-cp` 第三方目录/jar。
- Java → Python：`PythonInterpreter` 的 `exec`/`eval`/`invoke`/`set`/`get`/`getPyObject`/
  `export(接口)`；异常统一为 `PyRaise`。

### 4.4 工程质量

- 1960 例 JUnit 全绿；harness 双向意外检测（预期失败与意外通过都报）；12 套 smoke 对拍。
- 计划文档体系完整：硬墙、具名偏差、每切片度量都有出处。

## 5. 还需要安排计划的功能

按建议优先级排列。**没有改变实现方向的重大分歧时，按此顺序推进即可**。

### P0 · 收口 M6（扩展兼容）

| 项 | 现状 | 建议做法 |
|---|---|---|
| `test_asyncio.test_tasks` 余项（25F/16E/2S） | M6-e 切片 2 已解锁 800 例；余项五类与 `_PyTask` 基线同种，另 1 例依赖 `PyThreadState_Clear` | 按失败类别逐类归因（任务状态机、取消传播、线程状态清理），能对齐的对齐，JVM 结构性的登记硬墙 |
| `test_graph` 2E、`test_futures2` 2F | `__del__`/终结器时点 | 已登记硬墙；不再尝试造假值 |
| `_pickle` / `PickleBuffer` | 纯 Python `pickle` 可用，C 加速与 `PickleBuffer` 不存在 | 评估 `_pickle` 的收益；`PickleBuffer` 按 PLAN §8 维持不做 |
| `_decimal` | 走 `_pydecimal`，`decimal` 可用 | 若性能成为需求，再考虑 BigDecimal 后端；当前不排期 |
| `_zoneinfo` 原生面 | `ZoneInfo("Asia/Shanghai")` 可用（纯 Python 路径） | 依赖 `_lzma` 与纯 Python `datetime`，成本高，维持 hold |
| `bz2` / `lzma` / `zstd` | 缺失 | 可用 JDK/第三方压缩库补 `_bz2`/`_lzma`；价值中等 |
| `cProfile` / `_lsprof` | 缺失 | 可用 JVMTI/JFR 或采样实现；排 M6 之后 |
| `readline` / `curses` | 缺失 | 面向 REPL 体验，可接 JLine；优先级低 |
| `sqlite3` | 不做 `_sqlite3`，路线是 `zxJDBC` + 用户自带 JDBC 驱动 | 需要补「驱动放进 classpath → `import zxJDBC` → DB-API 2.0」的可用性验证与文档 |

### P1 · 工具链与分发

| 项 | 现状 | 建议 |
|---|---|---|
| `pip` / `ensurepip` | 只有 `ensurepip.version()`，`-m pip` 报 `No module named pip` | 把 pip wheel 装进 `lib/python3.14`（或提供 `jy3 -m ensurepip`），否则第三方纯 Python 包只能手工放入 `site-packages` |
| Maven 发布 | 无 | 定 groupId/artifactId，发布 `runtime`/`javainterop`/`embedding`/`front-native314`，供外部 Java 项目依赖 |
| `.class` 导出 / invokedynamic | D3 明确后置 | 保持后置；先做性能画像再决定 |
| Windows 平台 | `nt`/`msvcrt`/`_winapi` 等未实现 | 当前支持面是 macOS/Linux；若要 Windows，先补 `nt`/`_winapi` 最小面并加 CI |
| 全量 regrtest 台账 | 目前 17 套逐测试名对拍 | 扩到全部可跑套件，形成「预期失败清单」基线，防止回归 |

### P2 · 互操作与运行时深化

| 项 | 现状 | 建议 |
|---|---|---|
| 继承 Java 类 / JavaAdapter | 明确不做（PLAN §8） | 维持不做的决定；文档已写明替代方案（组合） |
| 数组切片、`@Exposed`、`__tojava__` 另一侧 | 残差 | 按需求逐项补，先补数组切片（成本低、收益直接） |
| 泛型签名与注解反射 | 运行时擦除，Python 侧不可见 | 若要支持框架式用法，再评估 `java.lang.reflect` 桥 |
| 性能 | 解释执行 | 先做基准（启动、循环、调用、GC），再决定是否投入 JIT |
| Unicode 版本漂移 | 依赖 JDK 的 Unicode 表 | 固定 ICU4J 版本并加 `str.upper/casefold` 对拍 |

## 6. 硬墙（不计划实现）

12 条硬墙与具名偏差见 [hard-walls-and-deviations.md](plan/hard-walls-and-deviations.md)。其中三条
是 JVM 结构性的，任何实现都无法在不造假值的前提下对齐：

1. `sys.getrefcount` 对普通对象（JVM 无引用计数）——只对长生对象回参考自己的哨兵 `3 << 30`，
   其余明确 `NotImplementedError`；
2. `weakref` 回调时刻与 `__del__` 的确定性终结（回收由 GC 决定）；
3. `sys.getsizeof`（对象布局由 JVM 决定，没有对等的大小）。

这三条会持续影响 `test_memoryview`、`test_generators.FinalizationTest`、`test_asyncio.test_futures2`
等少数用例，属于「已具名余量」，不应当被当作回归。

## 7. 复现本文数字

```bash
export JAVA_HOME=$(jenv javahome)
env -u PYTHONPATH ./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false
./gradlew :embedding:installDist

# 297 名普查：见 tutorial/02 §2.2 的脚本
jy3 -c "import sys; print(len(sys.stdlib_module_names))"

cd lib-python/3.14
jy3 -m test.test_importlib | tail -3
jy3 --harness test_types | tail -3
jy3 --harness test_runpy | tail -3
```

教程中每个示例的命令与预期输出都在
[tutorial/01](../tutorial/01-run-on-jvm.md)–[04](../tutorial/04-embed-python-in-java.md) 内。
