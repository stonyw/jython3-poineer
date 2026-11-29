# Jython 3 整体评估（2026-11-29，M6-n 收口后）

> 本文只做核实与结论：给出当前可用面、待安排的工作、以及**分口径**的完成度估计。
> 所有数字都来自本机实测；未复测的项标注来源。
> 配套的使用文档见 [tutorial/](../tutorial/README.md)。

## 1. 结论摘要

| 口径 | 含义 | 估计完成度 |
|---|---|---|
| **A. 对标 CPython 3.14 全功能** | 含 CPython C 扩展 ABI 生态（numpy/ctypes/tkinter…） | **约 73%**（±5） |
| **B. Jython 3 自定目标** | py3.14 语言语义 + 纯 Python 标准库 + Java 互操作与嵌入；不含 CPython C-ABI | **约 89%**（±5） |
| **C. MVP 验收判据** | PLAN §0 的四条能力 + M5 §3.1 的七条判据 | **100%**（已全部实测兑现） |

口径 A 被「C 扩展 ABI 兼容」这一整块拖低：它被明确列为不做（PLAN §8），但确实属于
「CPython 完整功能」的一部分，所以给出两个数字而不是一个。若只看「在 JVM 上跑 Python 3.14 代码」
这个项目目标，应读口径 B。

**与 2026-11-26 那次评估相比**：仓库推进到 M6-m 切片 3（`M6-f` 执行级普查、`M6-m` AST 与
f-string 语义面）。可导入模块 **259 → 260**（260/297）；363 套执行级普查 **OK 111 → 120**，
`test_ast` 由 400F/312E 收敛到 1F/3E，`test_tokenize`、`test_fstring`、`test_zipfile` 全绿。
口径 B 由约 87% 升到约 89%。

**与 2026-11-28 那次评估相比（M6-n 收口，23 片）**：可导入模块维持 **260/297**，口径 B 维持
**约 89%**——M6-n 收敛的是诊断与容器两簇的既有套件，没有新增模块面，也没有改变 C-ABI 缺口。
实际变化：`test_patma` 328 例全绿，`test_syntax` 36→1（仅剩模块 doctest），`test_grammar`、
`test_tstring`、`test_type_comments`、`test_source_encoding`、`test_utf8source`、`test_codeop`、
`test_named_expressions` 全绿；`test_compile` 56F/2E→48F/2E；`test_itertools` 8F/39E→7F/4E
（12 个游标类型开放派生）；`test_warnings` 6F→3F；`test_email` 与 `test_xpickle` 不再是挂起
（分别 1809 例 684F/153E/1S、928 例 176E/58S），执行级 timeout 由 12 降到 10。两套的剩余失败
已单独立批 **M6-o**，本轮不做。

## 2. 完成度的构成（权重与打分）

### 2.1 分项打分

| 分项 | 权重（A） | 打分 | 判据 |
|---|---|---|---|
| 语言前端 + 运行时语义 | 35% | 95 | M5 §3.1 七条全部通过；17 套回归逐测试名对拍；`test_json`/`test_importlib`/`test_types` 全绿；`test_ast` 217 例仅余 1F/3E，`test_fstring` 95 与 `test_tokenize` 132 全绿；trace 事件源落地（`test_sys_settrace` 448 例 432 ok，余 6 全是确定性终结硬墙）；余量集中在该文件 §6 的 12 条硬墙 |
| 标准库可用面 | 30% | 87 | 297 名中 **260 可导入**（87.5%）；`bz2`/`lzma`/`cProfile`/`_pickle` 已落地；仍有 `sqlite3`（改走 zxJDBC）、`tkinter`、`readline`、`curses`、`ctypes`、`_dbm`/`_gdbm`、`tracemalloc`、`zstd` 等缺口 |
| C 扩展 / C-API 兼容 | 20% | 8 | 明确不做；已用 Java 重写的部分（`_elementtree`、`_queue`、`_hashlib`、`_bz2`、`_lzma`、`_asyncio` 等）按「Java 实现」计分，不具备 CPython ABI |
| Java 互操作 | 10% | 82 | MVP 四条达成；缺口：Java 类子类化、泛型签名；数组切片、`@Exposed` 声明面（含 `@ExposedNew`/`@ExposedClassMethod`/字段与删除器）、`__tojava__` 另一侧（含原始参数与有界链式）已由 M6-j～M6-l 补齐（余项见 hard-walls §3.17） |
| 工具链 / 分发 / 嵌入 | 5% | 75 | `installDist`/`distZip`、`-cp`、`PythonInterpreter`、Maven 本地发布与 pip 安装本地 wheel 可用；缺：`.class` 导出与 JIT（D3 后置）、Windows 平台后端 |

加权（口径 A）：`0.35×0.95 + 0.30×0.87 + 0.20×0.08 + 0.10×0.82 + 0.05×0.75 = 0.729 ≈ 73%`。

口径 B 剔除「C 扩展 ABI」的 20% 权重后按剩余 80% 归一：
`(0.3325 + 0.261 + 0.082 + 0.0375) / 0.80 ≈ 89.1% ≈ 89%`。

### 2.2 为什么不是更高

- 标准库仍有 35 个模块不可导入：`sqlite3`/`_sqlite3`（改走 zxJDBC）、`tkinter`/`_tkinter`、
  `readline`、`_curses`/`_curses_panel`/`curses`、`_ctypes`/`ctypes`、`_tracemalloc`/`tracemalloc`、
  `faulthandler`、`_multiprocessing`（`multiprocessing` 可导入、上下文对象可用，但真正创建进程时
  报缺 `_multiprocessing`）、子解释器三件套（`_interpreters`/`_interpchannels`/`_interpqueues`）、
  `_dbm`/`_gdbm`、`_decimal`（`decimal` 走纯 Python 回退）、`_zoneinfo`（`zoneinfo` 走纯 Python）、
  `fcntl`/`grp`/`pwd`/`syslog` 等 Unix 专属，以及 Windows 专属一批。
  `dbm` 本身可用（纯 Python `dbm.dumb` 回退），缺的是 `_dbm`/`_gdbm` 加速面。
- `pip` 已可用（`jy3 -m ensurepip`／`-m pip`）；`venv` 与 PEP 563 的 future 注解面仍未做，见 §3.13。
- Java 互操作是「够用」而非「完备」：不能继承 Java 类，数组支持是
  `java.lang.reflect.Array` 级别，集合不支持切片。
- 没有 JVM 字节码生成/JIT：解释执行，性能不是当前目标。
- `__del__`/`weakref` 回调没有确定性时点，`test_sys_settrace` 的最后 6 例、
  `test_futures2` 的 2 例、`test_pickle` 的引用环用例都卡在这条硬墙上。

### 2.3 为什么不是更低

- 语言面经过 17 套 CPython 回归逐测试名对拍，默认前端**不需要 CPython**；
- `test_json` 225 例、`test_importlib` 335 例、`test_types` 128 例、`test_decimal` 584 例
  在本机实测 0 失败 0 错误；
- `test_bz2` 102 例全绿、`test_lzma` 121 例仅 2 例具名失败；`test_sys_settrace` 448 例
  仅余 6 例且全部落在既有硬墙；
- 嵌入 API、`-cp` 加载第三方 jar（含 JDBC 驱动）、Python↔Java 双向调用都有可运行 demo
  与 JUnit 门禁。

## 3. 实测证据（2026-11-28 普查，2026-11-29 M6-n 收口复核）

环境：macOS arm64，JDK 25，默认原生前端，安装产物 `embedding/build/install/jy3`。
基线：M6-n 切片 23 之后的工作树；标注"2026-11-29"的行是本轮复测，其余沿用 2026-11-28 普查。

| 项 | 命令 | 实测结果 |
|---|---|---|
| 完整门禁 | `env -u PYTHONPATH ./gradlew :runtime:test :front-native314:test :embedding:test` | 全绿，JUnit **1966** 例 0F/0E（M6-m 切片 3 提交前实测；M6-n 切片 23 提交前复核全绿） |
| 363 套执行级普查 | 见 [exec-census.md](plan/exec-census.md) | **OK 120 / FAILED 224 / timeout 10 / crash 9**（2026-11-29 仅复核下列两套，其余沿用 11-28） |
| M6-n 收口（23 片） | `PLAN-progress.md`「M6-n」各片 | `test_patma` 328 全绿；`test_syntax` 36→1；`test_compile` 56F/2E→48F/2E；`test_itertools` 8F/39E→7F/4E；`test_warnings` 6F→3F |
| `test_email`（2026-11-29） | `jy3 -m unittest test.test_email` | **1809 例：684F / 153E / 1S**，14.5 s（原挂起：`_parseparam` 的 `str` 索引 O(n²)，PyStr 快路修复后跑完） |
| `test_xpickle`（2026-11-29） | `jy3 -m unittest test.test_xpickle` | **928 例：176E / 58S**，88 s（原挂起：`Fds` 管道写唤醒缺失，修复后跑完） |
| 297 名普查 | 遍历 `sys.stdlib_module_names`，跳过 `this`/`antigravity` | **260 OK / 35 ModuleNotFoundError / 0 skip** |
| `test_fstring` | `jy3 -m test.test_fstring` | **95 例全绿**（0F/0E） |
| `test_tokenize` | `jy3 -m test.test_tokenize` | **132 例全绿**（0F/0E） |
| `test_json` | `jy3 -m test.test_json` | **225 例：224 pass / 1 skip / 0F / 0E**（115 s） |
| `test_importlib` | `jy3 -m test.test_importlib` | **335 例：297 pass / 38 skip / 0F / 0E** |
| `test_types` | `jy3 --harness test_types` | **128 例：126 pass / 2 skip / 0F / 0E** |
| `test_decimal` | `jy3 --harness test_decimal` | **584 例：383 pass / 201 skip / 0F / 0E**（skip 全是 `requires_cdecimal`） |
| `test_pickle` | `jy3 --harness test_pickle` | **1014 例：926 pass / 35 fail / 2 error / 51 skip**（`Unpickler.memo` 代理与 `_MemoProxy` 已补；余 `Pickler` C 布局、`__sizeof__`、并发/引用环终结） |
| `test_abc` | `jy3 -m test.test_abc` | **32 例全绿**（`refuseAbstract` 按 CPython 文案拒绝实例化抽象类） |
| `test_urllib2` | `jy3 -m test.test_urllib2` | **OK（skipped=1）**（`socket.gethostbyname_ex` 落地后消解全部 26 个 error） |
| `test_zipfile` | `jy3 -m test.test_zipfile` | **388 例全绿（3 skip）** |
| `test_ast` | `jy3 -m test.test_ast.test_ast` | **217 例：1F / 3E / 1S**（余 `test_ast_recursion_limit`、`test_stdlib_validates` 两例与 `test_issue31592`，均属 C 内部/环境偏差） |
| `test_hashlib` | `jy3 --harness test_hashlib` | **90 例：78 pass / 1 fail / 5 error / 6 skip**（余项见硬墙文档 §3.4：`_scproxy` 缺失、blake2 >4GB 等） |
| `test_sys_settrace` | `jy3 --harness test_sys_settrace` | **448 例：432 pass / 6 fail / 10 skip**，6 例全为确定性终结（`test_13_genexp`×5、`test_reentrancy`） |
| `test_profile` | `jy3 --harness test_profile` | **7 例：6 pass / 1 fail** |
| `test_cprofile` | `jy3 --harness test_cprofile` | **27 例：24 pass / 3 fail** |
| `test_bz2` | `jy3 --harness test_bz2` | **102 例：101 pass / 1 skip / 0F / 0E** |
| `test_lzma` | `jy3 --harness test_lzma` | **121 例：118 pass / 2 fail / 1 skip**（xz-java 整 chunk 解码，已具名） |
| `test_runpy` | `jy3 --harness test_runpy` | **40 例：28 pass / 12 error**，12 例全部是 `make_legacy_pyc` 需要真实 CPython `.pyc` |
| `test_asyncio.test_futures2` | `jy3 -m unittest test.test_asyncio.test_futures2` | **7 例：5 pass / 2 fail**（`__del__` 确定性终结） |
| `test_asyncio.test_eager_task_factory` | `jy3 -m unittest ...test_eager_task_factory` | **48 例全绿** |
| 压缩往返 | `bz2`/`lzma` 各 500 字节往返 | 均可解回原文 |
| trace 基本面 | `sys.settrace` 行事件、`sys.setprofile` call/return、`sys.monitoring` 的 `PY_START`/`CALL`/`PY_RETURN` 回调、`cProfile` 统计 | 行事件 `[13,14,15]`；profile `['call','return']`；monitoring 收到 `call`/`ret`；cProfile 输出正常 |
| 离线启动 | `jy3 -c "print(1+1)"` | `2`，exit 0 |
| 教程示例 | `jy3 tutorial/examples/*.py`、`java EmbedDemo` | 全部按文档输出跑通（见 `tutorial/`） |

已在计划文档登记、本次未重跑的终值（来源：[PLAN.md](../PLAN.md) §3 的 M6-e 行与
[hard-walls-and-deviations.md](plan/hard-walls-and-deviations.md)）：

- `test_xml_etree` 233 例 0F/0E/7S；`test_xml_etree_c` 250 例 0F/3E（`SizeofTest` 需
  `sys.getsizeof`）/7S。
- `test_asyncio.test_tasks` 1110 例 25F/16E/2S（任务状态机与线程状态清理余项）。
- `test_uuid` 120 例 0F/2E/18S；`test_hmac` 146 例 3F/8E/3S；`test_locale` 66 例 0F/0E/1S；
  `test_cmath` 33 例 0F/0E/1S；`test_bisect` 46、`test_heapq` 69 全绿。

## 4. 目前可用的功能

按用户视角分组（教程章节给出可运行示例）：

### 4.1 运行 Python

- `jy3 script.py`、`jy3 -c`、`jy3 -m`、REPL、`-i`、管道 stdin、`-S/-E/-I`、`-cp`。
- 离线启动：不依赖系统里的 CPython；标准库随安装产物分发（153 个顶层模块 + 36 个包，
  716 个 `.py`，约 23 MB）。
- 语法：3.14 全量（含 `match`、PEP 695、PEP 750 t-string、`except*`、`async` 家族）。
- 导入：包/命名空间包、zipimport（`.zip`/`.jar` 内源码）、自有 `JY3C` 缓存、`py_compile`。
- 调试/剖析：`sys.settrace`（`call`/`line`/`return`/`exception`/`opcode` 事件、`frame.f_lineno`
  跳转）、`sys.setprofile`、`sys.monitoring` 的 `PY_START`/`PY_RETURN`/`CALL` 回调（`LINE`
  事件只经 `settrace` 投递）、`cProfile`/`profile`/`pstats`/`_lsprof`。

### 4.2 标准库

- **260/297 可导入**。常用面实测可用：`json`、`pathlib`、`re`、`csv`、`hashlib`、`decimal`、
  `fractions`、`datetime`、`collections`、`itertools`、`functools`、`enum`、`abc`、`typing`、
  `dataclasses`、`logging`、`unittest`、`argparse`、`configparser`、`pickle`、`weakref`、
  `zipfile`、`tarfile`、`gzip`、`bz2`、`lzma`、`dbm`（`dumb` 后端）、`socket`、`selectors`、
  `ssl`（JSSE）、`urllib.request`（HTTPS 实测 200）、`xml.etree`、`zoneinfo`、`asyncio`、
  `threading`、`queue`、`concurrent.futures`、`cProfile`。
- 缺失面按类归在 [tutorial/02](../tutorial/02-python-language.md#22-可导入面297-名普查)。

### 4.3 Java 互操作

- Python → Java：`import java.util`、嵌套类、重载选择、bean 属性、集合协议、Java 异常、
  SAM lambda、`-cp` 第三方目录/jar（含 JDBC 驱动：计划文档已登记 `jy3 -cp sqlite-jdbc.jar`
  跑 `zxJDBC` 的 `jdbc:sqlite:` 端到端验证）。
- Java → Python：`PythonInterpreter` 的 `exec`/`eval`/`invoke`/`set`/`get`/`getPyObject`/
  `export(接口)`；异常统一为 `PyRaise`。

### 4.4 工程质量

- 1966 例 JUnit 全绿；harness 双向意外检测（预期失败与意外通过都报）；12 套 smoke 对拍。
- 计划文档体系完整：硬墙、具名偏差、每切片度量都有出处。

## 5. 还需要安排计划的功能

按建议优先级排列。**没有改变实现方向的重大分歧时，按此顺序推进即可**。

### P0 · 收口 M6（扩展兼容）

| 项 | 现状 | 建议做法 |
|---|---|---|
| **M6-o**（单独立批）：`test_email` 684F/153E/1S、`test_xpickle` 176E/58S | 两套已不再挂起（M6-n 切片 23 解掉 `str` 索引 O(n²) 与管道写死锁）；余量是 email 构造器/策略/头解析面与 xpickle 的跨版本协议面 | 本轮不做；下一轮先按失败类别归簇，再切分切片 |
| `test_asyncio.test_tasks` 余项（25F/16E/2S） | 任务状态机、取消传播、`PyThreadState_Clear` 相关 | 按失败类别逐类归因；能对齐的对齐，JVM 结构性的登记硬墙 |
| trace 最后 6 例 | `test_13_genexp`×5 依赖临时生成器引用计数归零即时 `close()`；`test_reentrancy` 依赖 `__del__` | 已全部落在硬墙 §1 第 2 条；不再尝试造假值，等 JVM 侧有可用的确定性回收机制再评估 |
| `test_profile` 1F / `test_cprofile` 3F | 同源于 `marshal` 不能写 code object（stats 键含假帧的 cmd 对象）、缺 `_multiprocessing`、`__del__`/生成器 close 的同步终结 | 前两项可按需补；终结时点归硬墙 |
| `test_pickle` 35F/2E | `Pickler` 保持转发纯 Python 引擎（`test_c_pickler_attributes` 仍 3F），没有 C 状态机（`bin`/`fast`、`__sizeof__`、并发竞态、引用环终结）；`Unpickler.memo`/`_MemoProxy` 已补（M6-k 切片 5） | 已具名；C 布局部分维持不做，并发/终结部分归硬墙 |
| `test_hashlib` 1F/5E/6S | `_scproxy` 缺失（macOS 系统代理）、blake2 >4GB 等 | `_scproxy` 可补（读系统代理配置）；其余按具名清单收口（硬墙文档 §3.4） |
| `_decimal` | `_pydecimal` 可用，`test_decimal` 383 ok/201S/0F/0E | 维持硬墙（无 libmpdec，忠实实现等于移植整个 C 库） |
| `zstd` / `Compression` | `_zstd` 缺失，`compression.zstd` 不可导入 | 纯 Java zstd 库（如 aircompressor）只覆盖部分能力；先评估再排期 |
| `_zoneinfo` 原生面 | `ZoneInfo("Asia/Shanghai")` 可用（纯 Python 路径） | 依赖 `_lzma` 与纯 Python `datetime`，成本高，维持 hold |
| `_dbm` / `_gdbm` | `dbm` 走 `dbm.dumb` 可用，缺原生加速 | 价值低；若要补，可用纯 Java B 树/哈希实现，优先级低 |
| `readline` / `curses` | 缺失 | 面向 REPL 与终端 UI，可接 JLine；优先级低 |
| `multiprocessing` 进程面 | 模块可导入、`get_context("spawn")` 可用；`Process(...).start()` 报 `No module named '_multiprocessing'` | 若需要多进程，先用 JVM `ProcessBuilder` 或子进程方式替代；纯 JVM 线程池不满足进程隔离需求时再评估 |
| `sqlite3` | `_sqlite3` 不做；zxJDBC + 自带驱动路线已端到端验证 | 补「驱动打包 + DB-API 2.0 差异」文档与示例；不重开 `_sqlite3` |

### P1 · 工具链与分发

| 项 | 现状 | 建议 |
|---|---|---|
| `pip` / `ensurepip` | 已可用：`jy3 -m ensurepip` 装自带 wheel，`jy3 -m pip` 安装本地 wheel（`test_ensurepip` 32/32） | 余项是 `venv`（启动器＋`pyvenv.cfg`＋`os.symlink`）与 `from __future__ import annotations`，具名于 [hard-walls-and-deviations.md](plan/hard-walls-and-deviations.md) §3.13 |
| Maven 发布 | `org.jython3:{runtime,javainterop,embedding,front-native314}:0.1.0-M0` 可 `publishToMavenLocal`，`mavenLocal` 消费项目实测可用 | 配远端仓库（凭据）后即可发布 |
| `.class` 导出 / invokedynamic | D3 明确后置 | 保持后置；先做性能画像再决定 |
| Windows 平台 | `nt`/`msvcrt`/`_winapi` 等未实现 | 当前支持面是 macOS/Linux；若要 Windows，先补 `nt`/`_winapi` 最小面并加 CI |
| 全量 regrtest 台账 | 目前 17 套逐测试名对拍 + 若干单套终值 | 扩到全部可跑套件，形成「预期失败清单」基线，防止回归 |

### P2 · 互操作与运行时深化

| 项 | 现状 | 建议 |
|---|---|---|
| 继承 Java 类 / JavaAdapter | 明确不做（PLAN §8） | 维持不做的决定；文档已写明替代方案（组合） |
| 数组切片、`@Exposed`、`__tojava__` 另一侧 | 已补（M6-j～M6-l）：数组读切片返回同组件类型新数组、写切片按定长拒绝；`@ExposedType`/`@ExposedMethod`/`@ExposedGet`/`@ExposedSet`/`@ExposedDelete`/`@ExposedNew`/`@ExposedClassMethod` 决定可见面与构造；Python 实例的 `__tojava__` 可满足 Java 引用与原始参数，返回值可链式追问且步数有界 | 余项仅为 §3.17 的边界：模块未 `opens` 时 JVM 仍在调用点拒绝包私有成员；注解面不额外定义构造重载语义 |
| 泛型签名与注解反射 | 运行时擦除，Python 侧不可见 | 若要支持框架式用法，再评估 `java.lang.reflect` 桥 |
| 性能 | 解释执行 | trace/profile 事件源刚落地，正好可做基准（启动、循环、调用、GC），再决定是否投入 JIT |
| Unicode 版本漂移 | 依赖 JDK 的 Unicode 表 | 固定 ICU4J 版本并加 `str.upper/casefold` 对拍 |

## 6. 硬墙（不计划实现）

12 条硬墙与具名偏差见 [hard-walls-and-deviations.md](plan/hard-walls-and-deviations.md)。
本轮的三个变化：

- `bz2`/`lzma` 的原硬墙已拆除（D10 引入 `xz:1.10` + `commons-compress:1.28.0` 两个纯 Java 库）；
- `cProfile`/`_lsprof` 的原硬墙已拆除（解释器分派循环补帧/行事件源，`_lsprof` 按 `_lsprof.c`
  同构认领 `sys.monitoring` 工具 2）；
- `_decimal` 维持硬墙（JVM 无 libmpdec，`java.math.BigDecimal` 不覆盖十进制规范的
  sNaN/flags/traps/`Context` 可观察面）。

其中三条是 JVM 结构性的，任何实现都无法在不造假值的前提下对齐：

1. `sys.getrefcount` 对普通对象（JVM 无引用计数）——只对长生对象回参考自己的哨兵 `3 << 30`，
   其余明确 `NotImplementedError`；
2. `weakref` 回调时刻与 `__del__` 的确定性终结（回收由 GC 决定）；
3. `sys.getsizeof`（对象布局由 JVM 决定，没有对等的大小）。

这三条会持续影响 `test_memoryview`、`test_generators.FinalizationTest`、
`test_asyncio.test_futures2`、`test_sys_settrace` 的 6 例 `test_13_genexp`/`test_reentrancy`，
属于「已具名余量」，不应当被当作回归。

## 7. 复现本文数字

```bash
export JAVA_HOME=$(jenv javahome)
env -u PYTHONPATH ./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false
./gradlew :embedding:installDist

# 297 名普查：见 tutorial/02 §2.2 的脚本
jy3 -c "import sys; print(len(sys.stdlib_module_names))"

cd lib-python/3.14
jy3 -m test.test_json | tail -3
jy3 -m test.test_importlib | tail -3
jy3 --harness test_types | tail -3
jy3 --harness test_decimal | tail -3
jy3 --harness test_sys_settrace | tail -3
jy3 --harness test_bz2 | tail -3
jy3 --harness test_lzma | tail -3
jy3 --harness test_runpy | tail -3
jy3 -m unittest test.test_email | tail -3
jy3 -m unittest test.test_xpickle | tail -3
```

教程中每个示例的命令与预期输出都在
[tutorial/01](../tutorial/01-run-on-jvm.md)–[04](../tutorial/04-embed-python-in-java.md) 内。
