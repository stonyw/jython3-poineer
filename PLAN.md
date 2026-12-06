# Jython3 — 总体计划（Python 3.14 on JVM, Java 21+）

> 状态（2026-11-20）：M0–M4 已达成；M6-a 已收口（切片 1–39）；**M5.1 切片 1（Java 侧 3.14
> tokenizer）、切片 2（PEG 解析器 + 3.14 grammar + AST）、切片 3（AST/`ast` 接缝 +
> `SourceCompiler` 边界）、切片 4（原生 symtable）与切片 5a（`NativeCode` + 可执行子集）、
> 切片 5b-1（类、`lambda`、推导式、装饰器、f-string）、切片 5b-2（生成器、异常/`with`、
> 异常表）、切片 5b-3a（`import`、`match`、`except*`）、切片 5b-3b（`AnnAssign` 与注解）
> 与切片 5b-3c（PEP 695 类型参数与 `type` 别名）、切片 5b-4a（PEP 750 t-string）、切片 5b-4b
> （async 家族）与切片 5c（`eval`/`single` 编译模式与 `co_consts` 收口）与切片 6（解释器接缝 `PyCode`）
> 与切片 7a（词法/记号层错误形状）、切片 7b（文法消息与位置）、切片 7c（编译期错误与
> `SyntaxWarning`）、切片 7d（`finally` 体内定义复用）、切片 8a（`compile()`/`eval()`/`exec()`
> 编译面与 eval/single 位置归一化）、切片 8b（`compileAst`/`rebuildAst` 树面）、切片 9
> （自有 `JY3C` 缓存）、切片 10（`-m` 与 REPL 收口）、M5.2 切片 1（安装布局与
> `sys.prefix`/`sys.path` 真值、`-E`/`-I` 隔离）、M5.2 切片 2（`site` 启动顺序与
> `ensurepip.version()`，判据 4）、M5.3 切片 1（编译器装配按可用性选择：默认原生，
> 无 `python3.14` 时嵌入与 CLI 均成立）、M5.3 切片 2（`-cp`/`--class-path` 加载第三方
> 目录与 jar）、M5.3 切片 3（M5 总账：17 套 A/B 逐测试名对拍、297 名普查、默认切换暴露的
> 真缺陷就地修完）、M5.3 切片 4（`front-cpython314` 可选化：默认 classpath 去掉它仍可运行）
> 已完成**，M5.2 判据 1–6 全部兑现；**§3.1 七条判据全部实测通过，M5 到此收口**。
> 默认编译前端现在是原生前端（`Native314SourceCompiler`）；`-Djy3.compiler=stage-a` /
> `JY3_COMPILER=stage-a` 仍可显式选用 Stage A，参考解释器只在原生缺失且 Stage A 可运行时
> 才作为回退。
>
> 本文件只保留主线：里程碑与**可执行验收判据**、当前状态与切片计数、硬墙/边界总清单、
> 以及每处细节的指针。逐切片明细在 [PLAN-progress.md](PLAN-progress.md)，专题细节在
> [docs/plan/](docs/plan/)。

## 0. 目标与硬约束

- 语言与运行时兼容目标：**CPython 3.14**（切片 1–55 的参考二进制与 `refs/cpython` 源码树同为 3.14.8；切片 56 起本机参考二进制是 **3.14.10**，源码树仍是 3.14.8+，两处的 `dictobject.c` 只差 `dict_merge` 里的 free-threading 临界区、视图一节仅行号 +2，`typeobject.c` 逐字节相同）。
- 运行环境：**Java 21 LTS 及以上**（CI 矩阵 21 / 25）。
- MVP 验收四条能力：
  1. Python 源码在 JVM 上运行（hello world）；
  2. Python 中可用 Java 内建内省；
  3. Python 中可访问 Java 内建类库与常用类库（绑定/导出翻译）；
  4. Java 侧可调用 Jython 代码片段与 Jython 类/函数（双向互操作）。
- MVP 边界 = **扩展档**：M0–M4（含导入系统、常用纯 Python 标准库、REPL）。

## 1. 架构决策记录

| # | 决策 | 理由 |
|---|---|---|
| D1 | **两段式编译前端**：Stage A 以 CPython 3.14 为编译器，JVM 侧读 `marshal` v5 code object 并解释 CPython **未特化 wordcode**；Stage B（M5）替换为自研 pegen4j 前端 + 自有 code object | Stage A 免费获得 3.14 语法/AST/语义平价，最短路径打通四条 MVP；官方 Jython 3 线独立选择了同一前端，方向已被验证 |
| D2 | **code object 从 M1 起就是接口**（`PyCode` 抽象 + `Cpython314Code` / 未来 `NativeCode` 两个实现）；任何 wordcode / linetable / exception table 细节只允许存在于 Stage A 读取器内 | 修复官方 jython3 把 3.11 格式硬编码进 runtime 的致命伤，使 Stage B 是"替换"而非"重写" |
| D3 | **解释器优先**，MVP 不做 JVM 字节码生成；`invokedynamic` 热路径编译与 `.class` 导出列为后续可选 | 2.7 的 `CodeCompiler` 系 Py2 发射逻辑且必须重写，投入不回报 MVP 四条能力 |
| D4 | 互操作栈**以 2.7 为参考、按 py3 语义原生重写**（不复制代码） | 2.7 有 ~11k LOC 已适配 JDK 21 的成熟设计（`PyJavaType`/`ReflectedArgs`/`PyArray`/`packagecache`/`expose`）；官方 jython3 的 `Exposer` 反而不支持 `import java.util.*` |
| D5 | 标准库策略：**直接分发 CPython 3.14 `Lib/` 的纯 Python 部分**（187/297 模块），配 `CPythonLib.includes` 清单 + "自有 `Lib/` 永远覆盖同名文件" + `*_jy.py` 约定；扩展支撑的 110 模块逐个用 Java 实现或显式裁剪 | 复用 2.7 已验证的装配机制，避免重写百万行 stdlib |
| D6 | 测试方法论：**移植 `regrtest` 的 `_expectations`/`_failures` 双向意外检测**（既报意外失败也报意外通过），平台键 `java`/`java.nt`/`java.posix`，JUnit XML + CI 矩阵 | 没有"可度量的 done"就无法推进跨会话的长期工程 |
| D7 | Java 包名沿用 `org.python.*`（`core`/`util`/`modules`），Maven groupId 用新坐标 | 2.7 互操作栈移植改名成本为零，且嵌入 API 与既有文档习惯兼容 |
| D8 | 线程模型按 **PEP 703/779 无 GIL** 语义描述（JVM 天然无 GIL），差异写入文档 | 3.14 自由线程已官方支持，与 JVM 模型天然对齐 |
| D9 | 本机 JDK 由 **jenv** 管理：仓库根 `.java-version = 21.0.12.1`，构建用 `JAVA_HOME=$(jenv javahome)`；Gradle 侧用 toolchain `languageVersion=21` + `options.release=21` 断言。JDK 27 可运行构建但**不得作为 target** | 单人可复现的版本选择，且 CI 与本地选择同源；`./gradlew doctor` 一键核对 |
| D10 | 压缩编解码引入**三处纯 Java** 第三方依赖：`org.tukaani:xz:1.10`（0BSD，覆盖 XZ/LZMA/ALONE/RAW 与 filter chain）+ `org.apache.commons:commons-compress:1.28.0`（Apache-2.0，传递 `commons-io:2.20.0`／`commons-lang3:3.18.0`／`commons-codec:1.19.0`，仅用其 bzip2 编码器）+ `io.airlift:aircompressor:0.27`（Apache-2.0，Zstandard 帧编解码） | JDK 只有 DEFLATE/GZIP，`_bz2`／`_lzma`／`_zstd` 无原生替代；三库都无 JNI/原生代码，许可为宽松型且可再分发。bzip2 解压仍自写严格解码器（需区分"提前结束"与"损坏"，第三方流式 API 只给一个异常），理由与实测见 `hard-walls-and-deviations.md` §3.8；aircompressor 只有整帧 API，故 `_zstd` 的字典条件编码、训练与 block 粒度 flush 按 §3.12 具名 |

## 2. 实测量级锚点

| 项 | 数值 |
|---|---|
| CPython 3.14 stdlib | 297 模块 = 187 纯 Python（可随发）+ 110 扩展支撑（Java 实现或裁剪，其中约 20 个 Windows/可选） |
| 3.14 指令集 | 237 命名 opcode（含特化），`.pyc` 落盘未特化，**基础集 ≈130** |
| 3.14 语法增量 | t-strings（`BUILD_TEMPLATE`/`BUILD_INTERPOLATION`，`string.templatelib` 为纯 Python）、PEP 758 无括号 except、PEP 765、延迟注解（`SETUP_ANNOTATIONS` + `__annotate__` + `annotationlib`） |
| 若走自研前端（M5 规模参考） | `python.gram` 1,577 行；`Grammar/Tokens` 78 行；tokenizer+pegen ≈ 2.4k C 行；`compile.c`+`ast.c`+`symtable.c`+`codeobject.c` ≈ 9.8k C 行；AST 节点 ≈ 200 |
| 参考体量 | Jython 2.7：371k Java LOC + 491 个 `Lib/*.py`；官方 jython3 `core`：36.6k LOC，约 50/221 opcode，估算完成度 5–8% |


## 3. 里程碑总表

判据列写「什么算完成」，不写「做了哪些模块」。状态列只报进度与切片计数；顺序按依赖排列。
「拦路问题」列的编号对应 §5。

| 编号 | 里程碑 | 目标 | 验收判据（可执行） | 当前状态 / 切片计数 | 拦路问题 | 明细 |
|---|---|---|---|---|---|---|
| M0 | 基建 | Gradle 多模块、regrtest 双向意外检测、CI 矩阵 | `./gradlew check` 在 JDK 21/25 下产出 JUnit XML；harness 对一条已知失败能同时报「预期失败」与「意外通过」 | ✅ 完成（2026-10-18） | — | [m0-m4-history.md](docs/plan/m0-m4-history.md) |
| M1 | 运行时骨架 → MVP① | py3 对象模型、帧、异常、解释循环 | `jy3 hello.py` 成功；算术/字符串/容器语料与参考逐字节一致；`test_types` 子集通过 | ✅ 判据 1–2 达成（2026-10-19，opcode 实测 90）；判据 3 的余量在 M6-a 后为 2 err / 2 skip（C 扩展面） | — | 同上 |
| M2 | 双向互操作 → MVP②③④ | `PyJavaType`/重载/SAM/`@Exposed`/包扫描；`PythonInterpreter`；跨边界异常 | 四条 MVP 各有可运行 demo；`import java.util.*`、`from java.awt import Point`、Java 调 py 取回 `List` | ✅ 四条达成（2026-10-19）；残差 ①数组切片 ②`@Exposed` ③`__tojava__` 另一侧由 M6-j 收口（2026-11-28） | — | [embedding-interop.md](docs/plan/embedding-interop.md) |
| M3 | 语言面完整 | 异常/class/descriptor/生成器/内建/f-string/描述符 | 六套测试达到约定通过率，且余量只落在已具名硬墙 | ✅ 切片 1–106 达成（2026-11-12）；七套终值见 [extension-batches.md](docs/plan/extension-batches.md) §2 | 引用计数、`__del__` 时机、`getsizeof`、`gettrace` | [m0-m4-history.md](docs/plan/m0-m4-history.md) |
| M4 | 导入系统 + 标准库装配 | `import`/包/`__main__`/`-m`/缓存/zipimport；`Lib/` 装配 | `unittest`/`json`/`logging`/`configparser`/`datetime`/`dataclasses` 可导入；`jy3 -m unittest` 可自举；N=40 个纯 Python 模块可用 | ✅ 切片 107–127 达成（2026-11-12）；六模块 2026-11-17 实测可导入；`-m` 由切片 76 补齐；模块普查以 297 名口径记账（切片 80：239 可导入 / 56 不可 / 2 跳过） | — | 同上 + [m5-legacy-slices.md](docs/plan/m5-legacy-slices.md) §4 |
| **M5** | **原生前端（总目标）** | 用原生前端替换 Stage A；Stage A 只作过渡 | 见 §3.1「M5 总判据」 | ✅ **收口 2026-11-20**：默认已切原生（M5.3 切片 1）；§3.1 七条判据全部实测兑现（切片 3 总账、切片 4 可选化）；M5.1 **切片 1–4、5a、5b-1、5b-2、5b-3a、5b-3b、5b-3c、5b-4a、5b-4b、5c、6、7a、7b、7c、7d、8a、8b、9、10 已完成**（tokenizer、PEG 解析器 + AST、AST/`ast` 接缝、symtable、`NativeCode` + 可执行子集、类/推导式/f-string/装饰器、生成器/异常/`with`、`import`/`match`/`except*`、注解/PEP 649、PEP 695、t-string、async 家族、`eval`/`single` 模式、解释器接缝、词法错误形状、文法消息与位置、编译期错误与 `SyntaxWarning`、`finally` 体内定义复用、`compile()` 面、树面 `compileAst`/`rebuildAst`、自有 `JY3C` 缓存、`-m`/REPL 收口）；历史切片 1–80 另行记账 | 已关闭 | [native-frontend.md](docs/plan/native-frontend.md) |
| M5.1 | 原生编译器核心 | tokenizer + pegen4j + AST + symtable + `NativeCode` | §3.1 判据 1–7：离线 `-c`/脚本/REPL/import；语法错误逐字节一致；`compile` 面；自有缓存 | 切片 1 已完成（31 份语料 / 1558 条 JSONL 与 3.14.10 逐字节一致）；切片 2 已完成（28 份解析语料与 3.14.10 `ast.dump` 逐字节一致：ok 11 份 414 行 + err 17 份 28 行）；切片 3 已完成（`AstParser` 接缝 + 构造文本 11/11 逐字节一致 + eval 模式 5 份）；切片 4 已完成（symtable 52 份语料：exec 19 / eval 5 / err 28）；切片 5a 已完成（`NativeCode` + 27 ok / 8 err 语料经运行时真执行逐 probe 比对；前端 JUnit 共 171 例）；切片 5b-1 已完成（类/`lambda`/推导式/装饰器/f-string；ok 47 / err 10，差分 59 例，前端 JUnit 共 193 例）；切片 5b-2 已完成（生成器/异常/`with`/`*bases`；ok 64 / err 16，差分 82 例，前端 JUnit 共 216 例）；切片 5b-3a 已完成（`import`/`match`/`except*`；ok 81 / err 21，差分 102 例，前端 JUnit 共 240 例）；切片 5b-3b 已完成（`AnnAssign` 与模块/函数/类注解、PEP 649 `__annotate__`；ok 90 / err 22，差分 112 例，前端 JUnit 共 250 例）；切片 5b-3c 已完成（PEP 695 类型参数与 `type` 别名；ok 97 / err 23，差分 120 例，前端 JUnit 共 259 例）；切片 5b-4a 已完成（PEP 750 t-string；ok 102 / err 23，差分 125 例，前端 JUnit 共 264 例）；切片 5b-4b 已完成（async 家族；ok 110 / err 25，差分 135 例，前端 JUnit 共 275 例）；切片 5c 已完成（`eval`/`single` 编译模式与 `co_consts` 收口；模式语料 16 份 = eval 6 / single 6 / exec 4，前端 JUnit 共 291 例）；切片 6 已完成（解释器接缝 `PyCode`：151 份语料递归自洽 + `execMain` + 属性协议，`co_stacksize` 计入异常展开；前端 JUnit 共 444 例）；切片 7a 已完成（词法/记号层错误形状：未闭合括号/EOF/未终止字符串/坏数字/行续接等 14 份新 err 语料，错误语料 17 → 31；前端 JUnit 共 458 例）；切片 7b 已完成（文法消息与位置：`expected ':'`、缩进块、import 空名字、try handler、赋值/注解目标、forgot-a-comma、f-string 转换、错误优先级；39 份新 err 语料，错误语料 31 → 70；前端 JUnit 共 497 例）；切片 7c 已完成（编译期错误与 `SyntaxWarning`：`return`/`break`/`continue`/`yield`/`yield from` 作用域错误、async generator 带值 `return`、`finally`/`is` 字面量/括号 `assert` 三类告警；诊断语料 30 份 = err 12 / warn 18；前端 JUnit 共 527 例）；切片 7d 已完成（`finally` 体内 `def`/`class`：符号按 AST 节点绑定、code object 按条目缓存，恢复「嵌套函数内 `return` 不告警」语料；诊断语料 31 份，前端 JUnit 共 530 例）；切片 8a 已完成（`Native314SourceCompiler` 接 `compile`/`eval`/`exec`/`ast.parse`/`_symtable`；eval/single 的 ENDMARKER/隐式换行位置归一化；single 多余语句按结束句的 NEWLINE 定位；compile 语料 ok 6 / err 1，symtable 57 份，前端 JUnit 共 543 例）；切片 8b 已完成（树面 `compileAst`/`rebuildAst`：`TreeSource` 读构造文本、按 `obj2ast_*` 转换并跑 `_PyAST_Validate`，补列表/可选/`ImportFrom.level`/end 默认值，tuple/frozenset 常量；compile 语料 ok 7 / err 11，前端 JUnit 共 554 例）；切片 9 已完成（自有 `JY3C` 缓存：`NativeCodeCache` 编码/解码 `NativeCode` 全字段与常量池，标记 `JY3C` 版本 2 与 Stage A 互斥；缓存往返 5 例，前端 JUnit 共 559 例）；切片 10 已完成（`-m` 与 REPL 收口：`jy3` 全部编译点接到 `PyRuntime` 接缝，`-Djy3.compiler=native` 显式选前端，REPL 支持多行块/错误续跑/EOF 冲刷；顺带修 `parseInteractive` 未闭合三引号 AIOOBE 与推导式 append 深度；`NativeFrontEndLaunchTest` 3 例，compile 语料 ok 9 / err 11，前端 JUnit 共 561 例）；5b-3a 补丁已完成（2026-11-25：`try/except*` 的 `else` 子句——参考实测确认 `ast` 产 `TryStar.orelse`，解析器去掉「`except*` 不得带 `else`」的限制，编译器按与普通 `try` 相同的布局把 `else` 放在体之后、`finally` 守卫范围内；顺带补 `sys.settrace` 的「钩子抛异常即卸载」与行事件进入指令作用域，`test_sys_settrace` 从导入失败变为 448 例 53 ok/321F/64E/10S，余项为 trace 事件保真，另记「前端补丁」节） | ① | [native-frontend.md](docs/plan/native-frontend.md) §4.1–§4.22 |
| M5.2 | 标准库分发与引导 | 187 个纯 Python 模块随发行版装配；`sys.prefix` 真值 | 安装产物自带 `Lib/`；清空 `PYTHONPATH` 后 `import os, json, pathlib, dataclasses, asyncio` 成功；`-S/-E/-I` 语义成立 | 切片 1 已完成（`Lib/` 187 模块/761 文件随安装进 `lib/python3.14`；安装与源码树两种布局的 `prefix`/`path` 与参考对拍；`-E`/`-I` 隔离；离线原生导入打通）；切片 2 已完成（启动顺序改为 `site` 先跑、首项后插；`site-packages`/`.pth` 交还 `site`，`-S` 真正隔离；`ensurepip.version()` 读出自带 wheel；补 `_sysconfigdata_*` 与 PEP 758 无括号 `except`）。判据 1–6 收口 | ② | 同上 §5.1–§5.2 |
| M5.3 | 嵌入与 CLI 收口 | 默认装原生编译器；离线入口、`-cp` | 无 `python3.14` 时 `PythonInterpreter` 与 `jy3` 全部成立；`jy3 -cp` 可加载第三方 jar；`CompilerUnavailable` 只在显式回退时出现 | 切片 1（默认原生、可用性回退、两者皆缺一句话报错，判据 1/2/5；默认切换暴露的 10 处原生差异已修，语料 ok 101/102、err 26）、切片 2（`-cp`/`--class-path`：目录 + jar，判据 4，含无选项的失败对照）、切片 3（M5 总账：17 套 A/B 逐测试名对拍、297 名普查、真缺陷就地修；判据 3/6 兑现）与切片 4（`front-cpython314` 可选化：`runtimeOnly` + 反射装配，默认 classpath 去掉该 jar 仍运行，显式 stage-a 报一句话）已完成；判据 1–6 收口 | ③④⑥ | 同上 §6 |
| M6-a | 扩展兼容 第 1 批 | async/await（纯 Python `asyncio`）、`re`、`posix`/`socket`/`select`、压缩/哈希 | `test_asyncio` 子集；`re` 差异清单成文并有回归用例；subprocess/socket demo；七判据余量只落在已具名硬墙 | ✅ 收口 2026-11-15，切片 1–39 | — | [extension-batches.md](docs/plan/extension-batches.md) |
| M6-b | 扩展兼容 第 2 批 | `_elementtree`、`_queue`、`_datetime` C-API 胶囊 | `test_xml_etree_c` 可导入并通过；`test_types` 的 method_descriptor 与 capsule 两例转 ok | ✅ 切片 1–6 完成（2026-11-22）：切片 1 `_datetime.datetime_CAPI` 胶囊；切片 2 `_queue`；切片 3 `test_xml_etree` 前置缺口；切片 4 codecs；切片 5 expat；切片 6 `_elementtree` 类型身份与加速面。`test_xml_etree` 233 例仅 `getrefcount` 1 error（M6-c 切片 3 已收口，现 0F/0E/7S）；`test_xml_etree_c` 250 例 0 failures、4 个已具名硬墙 error（getrefcount ×1 已在 M6-c 切片 3 收口，余 3 个 `SizeofTest`）、7 个上游平台 skip；切片从 1 起 | ⑤ | 同上 §3 |
| M6-c | 扩展兼容 第 3 批 | asyncgen hooks、`_hashlib` 家族类型身份、`sys.getrefcount` 最终处置 | hooks 被实际调用；`type(_md5.md5())` 与参考同名；`test_bug_xmltoolkit63` 不再是裸 error | ✅ 切片 1–4 完成（2026-11-23）：切片 1 asyncgen hooks 真调用（`test_asyncgen_finalization_by_gc` 两例 fail→ok）；切片 2 `_hashlib` 家族类型身份（16 个算法差分探针仅余 3 处具名差异；`test_hashlib` 90 例 1F/60E/6S，余项均为既有缺陷：kw-only 默认值 52、`_scproxy` 缺失 8、blake2 >4GB 1）；切片 3 `sys.getrefcount` 只为长生对象回 3.14 的 immortality 哨兵 `3 << 30`、其余对象 `NotImplementedError`（`test_xml_etree` 233 例 0F/0E/7S，`test_xml_etree_c` 余 3 个 `SizeofTest` error）；切片 4 类作用域 keyword-only 默认值的 mangle（`Compiler` 的 kwdefaults/注解键统一 mangle、泛型函数沿用类上下文；`test_hashlib` 52 个 kw-only error 清零，余 1F/11E/6S；新语料 113 覆盖纯函数体/方法/方法内嵌/闭包/lambda/泛型方法，逐字节一致） | ⑤ | 同上 §3 |
| M6-d | 扩展兼容 第 4 批 | 297 名普查（242 OK / 53 缺 / 2 skip）后挑纯 Java 可实现面：`_sysconfig`/`_suggestions`、`cmath`、`_bisect`/`_heapq`、`_uuid`/`_hmac`、`_locale`；`_zoneinfo` 视成本后排 | 每片以对应测试套的例数/失败数收口（明细见 `PLAN-progress.md` 的 M6-d 切片 1–7） | 切片 1（普查）、切片 2（`_sysconfig`+`_suggestions`）、切片 3（`cmath`）、切片 4（`_bisect`+`_heapq`）、切片 5（`_uuid`+`_hmac`）、切片 6（`_locale`+`posix.uname`）与切片 7（`method.__reduce__`，`_zoneinfo` 原生面 hold）已完成；M6-d 收口 | ⑤ | 同上 §3 |
| M6-e | 扩展兼容 第 5 批 | `_asyncio` 的 `_CTask`/`_CFuture` 加速面（从 M6-c 摘出，单列一批） | `asyncio.Task`/`Future` 的 C 加速类型与参考同名；纯 Python 回退的可观察语义不变，`test_asyncio` 子集不回归 | 切片 1–3 及补记已完成（`_asyncio` 类型层、模块注册、混用矩阵、内建 `aiter`/`anext`）；追加切片 4 `_pickle` 加速面（2026-11-25：`test_pickle` 1014 例 922 ok/39F/2E/51S，余项具名，见 `PLAN-progress.md`「M6-e 切片 4」）；切片 5 `_decimal` 为 JVM 结构性硬墙（无 libmpdec，`test_decimal` 保持 383 ok/0F/0E/201S，具名于「M6-e 切片 5」）；切片 6 `bz2` 为 JVM 结构性硬墙（JDK 无 bzip2），具名于「M6-e 切片 6」；切片 7 `lzma` 为硬墙（JDK 无 LZMA/XZ），具名于「M6-e 切片 7」；切片 8 `cProfile` 为硬墙（无帧事件源：`settrace` 未实现、`monitoring` 只有登记簿，`test_cprofile` 整模块导入失败、`test_profile` 4 ok/3F），具名于「M6-e 切片 8」；切片 9 zxJDBC 的 `-cp` 缺口已修（`jdbc:sqlite:` 经 `jy3 -cp jar` 端到端 8 行断言通过，无驱动文案不变），`sqlite3`／`_sqlite3` 维持不做，具名于「M6-e 切片 9」；切片 12 推翻切片 6／7 的硬墙：`_bz2`／`_lzma` 由纯 Java 库（xz 1.10 + commons-compress 1.28.0，D10）承载，`test_bz2` 102 例 101 ok/1S/0F/0E、`test_lzma` 121 例 118 ok/1S/2F/0E，两例余项同源于 xz-java 按整 chunk 解码，具名于「M6-e 切片 12」与 §3.8；切片 13 推翻切片 8 的硬墙：解释器分派循环补帧/行事件源（`Tracing` + `Interpreter` + `Monitoring` 补 code 首参），`sys.settrace`／`sys.setprofile` 真实回调，`_lsprof` 按 `_lsprof.c` 同构（认领 `sys.monitoring` 工具 2 `"cProfile"`），`test_profile` 7 例 6 ok/1F、`test_cprofile` 27 例 24 ok/3F、`test_sys_setprofile` 29 例 27 ok/2F，余项具名于「M6-e 切片 13」与 §3.9；切片 13b 补 trace `exception` 事件（`RaisingTraceFuncTestCase` 7/7），切片 13c 补 `frame.f_lineno` 跳转面（`StackModel`/`FrameJump` 按参考 `frame_lineno_set_impl` 的 kind 栈模型与文案；前端行表对齐 `try:` 的 `NOP`、处理器 prologue 无行、`RESUME` 在 `co_firstlineno`、终止语句后无行），`JumpTestCase` 99/99 全绿，全套 `test_sys_settrace` 448 ran/158 ok/280F/0E/10S（报错面清零），余下五类行事件 fail 归第 3 项，具名于「trace 收口②」；切片 13d 行事件改为按 code location 投递（`Tracing.line` 看「上一条已执行指令」、`f_trace_opcodes` 发 `'opcode'`；前端隐式 `return` 按落空路径就地生成、`try`/`try*`/`finally`/类体行归属对齐），全套 `test_sys_settrace` 448 ran/333 ok/105F/0E/10S（上一切片 158 ok/280F），余项按同源具名于「trace 收口③」；切片 13e 前端布局对齐（`except*` 尾返回与无行 dispatch、`with`/`break`/`continue` 清理行、`return` 穿过 `finally` 的末条返回行、删掉行事件抑制里多余的「上一指令也须是行起始」），全套 `test_sys_settrace` 448 ran/383 ok/55F/0E/10S，余项具名于「trace 收口④」；切片 13f 行事件位置与类体/循环尾（回跳目标、RESUME 后继、异常表目标三类可发位置，`with` 处理器行长；类体无注解时按分支复制元数据+隐式返回；装饰器应用行；处理器 reraise 区真正无行；循环作尾语句接 `tail`；大元组显示改 `BUILD_LIST`+`LIST_APPEND`），全套 `test_sys_settrace` 448 ran/422 ok/16F/0E/10S，余项（生成器 `close()` 追踪面、`async for`、`__del__` 硬墙）具名于「trace 收口⑤」；切片 13g 生成器/协程恢复与 SEND（`RESUME 0` 才发首行事件、`JUMP_BACKWARD_NO_INTERRUPT` 不发、SEND 委派结束补 `exception`、注入异常补 `exception`、finally 尾 `RERAISE 0` 带 finally 行），全套 `test_sys_settrace` 448 ran/432 ok/6F/0E/10S，余 6 项均为确定性终结硬墙（`test_13_genexp`×5、`test_reentrancy`），具名于「trace 收口⑥」；切片 13h 补 `marshal` 的 `TYPE_CODE` 读写（`PyCode.localKinds()` + 前端 `CodeMarshalFormat`，每个字段取自 code object 本身），`profile -o out.pstats` 端到端可用、`pstats.Stats` 读回同形，`test_profile` 7/7、`test_cprofile` 25 ok/2F（余项为 multiprocessing 硬墙 §1 第 5 条），同片修 `UNPACK_SEQUENCE` 与 `*args` 各把 `__iter__` 跑两次、带自由变量的生成器创建误报 `call`（`COPY_FREE_VARS` 在 `RETURN_GENERATOR` 之前），具名于「M6-e 切片 13h」与 §3.9；P0 第 3 项复核 `compression.zstd`：仍缺 `_zstd`（`test_zstd` 0 例可收集，`test_tarfile` 有 101 条 `requires zstd` 的 skip），JDK 无 codec、zstd-jni 是 JNI 且违反 D10 的纯 Java 底线，纯 Java 的 aircompressor 0.27 可选但 `_zstd` 的面是独立切片，本轮停手具名于「P0 第 3 项」与 §3.12；P0 第 4 项补 sqlite3 的 zxJDBC 打包与 DB-API 2.0 差异文档（驱动坐标/放置/URL 形式、异常映射、事务默认值、类型差异），并加可运行示例 `tutorial/examples/sqlite_via_zxjdbc.py`（无驱动打提示并以 0 退出，有驱动端到端全过），驱动不默认捆绑（含平台原生库，属另一个依赖决策），具名于「P0 第 4 项」与 §3.10；P1 第 1 项 `pip`／`ensurepip` 收口（2026-11-26）：`jy3 -m ensurepip` 装自带 wheel、`jy3 -m pip` 安装本地 wheel 端到端，`test_ensurepip` 32/32；沿途修 11 处运行时缺口（`chmod` 关键字、`__defaults__` setter、`type[...]`、`os.replace`／`fsync`、真实审计钩子、`FORMAT_FORWARDREF`、`sysconfig` scheme 迁移、`itertools.combinations*`、`sys._base_executable`、`{**mapping}`）；`test_venv` 42 ran／12 ok／4F／16E／10S 与 `from __future__ import annotations` 具名于「P1 第 1 项」与 §3.13；P1 第 2 项 Maven 发布（2026-11-26）：`publishToMavenLocal` 产出 `org.jython3:{runtime,javainterop,embedding,front-native314}:0.1.0-M0`，`mavenLocal` 消费项目跑通 `answer=30`（未配远端仓库）；P1 第 3 项 Windows 按证据停手（只有 POSIX 后端、发行版为 POSIX 布局、无 Windows 主机／CI），具名于「P1 第 3 项」与 §3.14；P1 第 4 项全量 regrtest 台账（2026-11-26）：433 个模块逐个导入，ok 357／err 76（残留缺口逐类具名于 §3.16），沿途修 9 处真缺陷（推导式 `global` 目标、`except*` 内嵌循环的 `break`／`continue`、绑定方法回落 `__func__`、`\N{...}` 别名表、`spec_from_file_location` 收 PathLike、`sys.is_remote_debug_enabled`、`*`／`**` 实参取完整表达式、`case ()`、模式里的复数字面量键），台账见 `docs/plan/regrtest-ledger.md`，具名于「P1 第 4 项」与 §3.15／§3.16；P1 第 5 项内建类型子类化（2026-11-26）：`enumerate`／`functools.partial` 可作基类（`PyEnumSubclass`、`Partial` 走 `SubclassValue`，`Classes`／`TypeDict`／`Weakref`／`Slots` 门点补齐），`test_enumerate` 105 例 97 ok/7F/1E、`test_functools` 325 例 284 ok/22F/18E/1S（此前两模块 import 即失败），余项为引用计数/tuple 复用结构墙与既有 functools 缺口，具名于「P1 第 5 项」与 §3.16；P1 第 6 项 PEP 646 星号下标（2026-11-26）：星号别名／`generic_alias_iterator`／`TypeVarTuple` 迭代与 `Unpack` 替换按参考做实（编译器注解聚合、解析器 bound/constraints 拒绝、`PyGenericAlias` 星号面、`TypeAliasTypeValue` 下标、`AnnotationEval` 前导 `*`），`test_genericalias` 37 例 15 ok/0F/22E、`test_annotationlib` 118 例 8 ok/76F/34E、`test_type_params` 109 例 90 ok/14F/5 crash、`test_typing` 715 例 269 ok/126F/320E（此前四模块 import 即失败），余项（其余 C 类型不可下标、泛型作用域内联推导式 `no slot` 崩溃、两模块既有缺口）具名于「P1 第 6 项」与 §3.16；P1 第 7 项泛型作用域推导式槽位（2026-11-26）：编译边界的代码生成不变式失败改为 Python `SystemError`（不再漏 Java 异常），并按参考补齐 `DEF_FREE_CLASS` 进 `co_freevars`、类型参数块的 `__classdict__` 查找、未内联推导式的独立函数编译（`comprehensionCode`/`findFunctionEntry`），`test_type_params` 109 例 97 ok/12F/0 crash（此前 90 ok/14F/5 crash），余项 12 例具名于「P1 第 7 项」与 §3.16 | ⑤ | 同上 §3 |
| M6-f | 扩展兼容 第 6 批 | 执行级普查（导入 ok 的 363 个 regrtest 套件）后的 crash／OOM／挂起收口 | 执行级普查 363 套给基线数字；切片 2–7 让 `collections`／`ast`／`compile`／`syntax`／`unpack`／`unparse`／`code_module`／`zipimport`／`shutil`／`tarfile`／`longexp` 不再 OOM，`random`／`zlib` 不再挂起，`datetime`／`time`／`struct`／`select`／`itertools` 不再以 Java 异常终止进程 | 切片 1–8 完成（2026-11-27）：普查基线 **OK 102 / FAILED 209 / no-summary 36 / crash 16**，划 8 个切片；切片 8 按同一口径复核重跑并重分类为 **OK 111 / FAILED 228 / no-summary 4 / crash 10 / timeout 10**（crash 只计 Java 层终止），并修 11 处真缺陷（`gethostbyaddr`、UDP 阻塞收包复位、FIFO 打开/seekable、dict 子类 `__missing__`、patma 星号通配、`asend`/`athrow` 的 `__next__`、多字节 codec 错误回调、`except*` 后继子句 CCE、`frozenset` 哈希缓存、删 `__next__` 后的 FOR_ITER 死循环、迭代器 `__reduce__` 的空槽元组），余项逐套具名；切片 2–8 见 [extension-batches.md](docs/plan/extension-batches.md) §5 | ⑤ | 同上 §5 |
| M6-g | 扩展兼容 第 7 批（`test_tokenize` 的 tokenizer 修复） | `_tokenize.TokenizerIter` 按参考 3.14 C tokenizer 对齐：`extra_tokens=False` 形态、数字字面量校验、括号／嵌套／非法字符错误、续行缩进列、字面量前缀、f-string 续行与代理对列、解码面 | 切片 1–7 各自以 `test_tokenize` 对应用例转 ok 收口；整套 0F/0E 或余项具名 | 完成（2026-11-27）；132 ran / 50F / 6E → **132 ran / OK**；切片 1–7 与落点见 [extension-batches.md](docs/plan/extension-batches.md) §6 | ⑤ | 同上 §6 |
| **M7** | **Python 类继承 Java 类 / 实现 Java 接口** | 先补齐集合与代理面，再评估运行期生成 Java 子类 | J1/J2/J4 可执行判据见 §7.1；J3 只立项（需 ASM/ByteBuddy 生成子类并把 Python 方法槽接到 Java 虚分派）；J5 明确不做（泛型推断在运行期擦除，收益不抵成本） | ✅ 完成（2026-12-06）：J1/J2/J4 已实现；J3 只立项不实现，J5 不做 | — | [embedding-interop.md](docs/plan/embedding-interop.md) §6 |

### 3.1 M5 总判据（可执行）

1. `command -v python3.14` 为空且 `JY3_REF_PYTHON` 未设时，`jy3 -c "print(1+1)"` 输出 `2`、exit 0。
2. 同一条件下 `jy3 script.py` 的 stdout/stderr/exit 与参考 3.14 逐字节相同。
3. 同一条件下 REPL 可执行表达式、`def`、`class`、`with`、生成器与多行块；`-i` 可用。
4. 同一条件下 `import` 纯 Python 模块（`os`、`json`、`pathlib`、`dataclasses`、`asyncio`）成功。
5. 语法错误消息与参考逐字节一致（类型、文件名、行号、列号、消息文本）。
6. `compile()`／`eval()`／`exec()`／`-m` 在无 `python3.14` 时成立；默认运行路径不再需要
   `front-cpython314`（它退化为可选回退模块）。
7. 默认发行版不依赖外部 `PYTHONPATH`。

### 3.2 编号说明（M5 与 M6）

- **M5 的目标不变**：从 CPython 前端切换到原生前端。拆分用 **M5.1 / M5.2 / M5.3**，不新开 M7：
  这样编号仍表示「同属 M5」，且不会出现「M7 必须先于 M6 完成」的阅读倒挂。
- `M6-a` 的字母后缀是「M6 的第 a 批」，与 `M5.x` 的「M5 的第 x 个阶段」语义不同，二者不冲突。
- 每个 M5.x / M6.x **切片各自从 1 起**。M5 历史切片 1–80 保留原编号，只作历史引用；
  它们实际做的是 C 扩展、导入机与标准库装配，按新定义归 **M6 主题**，但不回改编号。

## 4. 当前状态与切片计数

- **现在到哪**：Stage A 打通 M0–M4，M6-a 收口；M5.1 切片 1（Java 侧 3.14 tokenizer）、
  切片 2（PEG 解析器 + 3.14 grammar + AST）、切片 3（AST/`ast` 接缝 + `SourceCompiler`
  边界）、切片 4（原生 symtable，`B`/`S`/`V` 文本协议）、切片 5a（`NativeCode` + 可执行子集，
  产物已能被 runtime 解释器真正执行）、切片 5b-1（类、`lambda`、推导式、装饰器、f-string）、
  切片 5b-2（生成器、异常/`with`、异常表）、切片 5b-3a（`import`、`match`、`except*`）、
  切片 5b-3b（`AnnAssign`、模块/函数/类注解与 PEP 649 `__annotate__`）、切片 5b-3c
  （PEP 695 类型参数与 `type` 别名）、切片 5b-4a（PEP 750 t-string）、切片 5b-4b
  （async 家族）、切片 5c（`eval`/`single` 编译模式与 `co_consts` 收口）、切片 6
  （解释器接缝 `PyCode`）、切片 7a（词法/记号层错误形状：未闭合括号、EOF、未终止字符串、坏数字、行续接等 14 份新语料）
  与切片 7b（文法消息与位置：`expected ':'`、缩进块、import 空名字、try handler、赋值/注解目标、
  forgot-a-comma、f-string 转换、错误优先级；39 份新语料）、切片 7c（编译期错误与
  `SyntaxWarning`：作用域错误、async generator 带值 `return`、`finally`/`is` 字面量/括号
  `assert` 三类告警；30 份诊断语料）、切片 7d（`finally` 体内 `def`/`class`：符号按 AST 节点
  绑定、code object 按条目缓存，诊断语料 31 份）、切片 8a（`Native314SourceCompiler` 接
  `compile`/`eval`/`exec`/`ast.parse`/`_symtable`；eval/single 的 ENDMARKER/隐式换行位置归一化；
  single 多余语句按结束句的 NEWLINE 定位；compile 语料 7 份，前端 JUnit 543 例）、切片 8b
  （树面 `compileAst`/`rebuildAst`：`TreeSource` 读构造文本并按 `obj2ast_*` + `_PyAST_Validate`
  转换校验；compile 语料 ok 7 / err 11，前端 JUnit 554 例）、切片 9（自有 `JY3C` 缓存：
  `NativeCodeCache` 以版本 2 编码/解码 `NativeCode` 全字段与常量池，缓存往返 5 例，前端 JUnit
  559 例）、切片 10（`-m` 与 REPL 收口：`jy3` 编译点统一走 `PyRuntime.compileLauncherUnit/Bytes`，
  `-Djy3.compiler=native` 选择原生前端，REPL 多行块/错误续跑/EOF 冲刷；顺带修未闭合三引号 AIOOBE
  与推导式 append 深度；`NativeFrontEndLaunchTest` 3 例，前端 JUnit 561 例）、M5.2 切片 1
  （安装布局与 `sys.prefix`/`sys.path` 真值：`Lib/` 随发行版进 `lib/python3.14`，安装与源码树
  两种布局的 `prefix`/`path` 与参考对拍，`PYTHONHOME` 与 `-S`/`-E`/`-I` 生效；顺带补
  `_functools` 加速器并修 `string.templatelib` 的父子绑定）、M5.2 切片 2（`site` 启动顺序、
  `-S`/`-I` 与 `ensurepip.version()`）、M5.3 切片 1（`FrontEnd` 装配点：默认原生、显式
  `native`/`stage-a`、两者皆缺一句话报错；默认切换后补齐私有名 mangling、`LOAD_SUPER_ATTR`、
  调用位方法形 `LOAD_ATTR`、`DEF_COMP_CELL`/`DEF_FREE_CLASS`、bool 位运算、元组内切片、
  `finally` 内 `return`/`break` 的异常状态与 docstring dedent；语料 ok 101/102、err 26，
  前端 JUnit 570 例、嵌入 JUnit 607 例）、M5.3 切片 2（`-cp`/`--class-path`：目录与 jar 同时
  补包索引和类加载器，无选项时同一程序失败作对照；判据 4）、M5.3 切片 3（M5 总账：17 套
  回归在原生与 Stage A 下按测试名逐例对拍，297 名普查零差异；async-for/推导式栈平衡、
  转义解码错误位置、`single` 块内展示与 `sys.displayhook`、`-i` 接管道 stdin、
  `os.sendfile` 的 `headers`/`trailers`/`flags` 已修；判据 3、6 兑现）、M5.3 切片 4
  （`front-cpython314` 可选化：依赖改 `runtimeOnly`，`FrontEnd`/`jy3` 改反射与运行时异常基类，
  默认 classpath 去掉该 jar 仍运行；判据 6 的打包面兑现）
  已完成；`runtime` 新增窄接口 `AstParser`，默认执行链未切换。
- **下一步**：M5 已收口（§3.1 七条全部兑现）。清单外 1（`BufferedReader` 并发竞态）与清单外 2
  （发布产物移除 Stage A jar）均已修完（2026-11-21）。M6-b 已开始：切片 1（`_datetime` 的
  `datetime_CAPI` 胶囊）、切片 2（`_queue`）、切片 3（`test_xml_etree` 前置缺口）、切片 4
  （codecs 的 `charmap_encode` 与增量编码的单次 BOM）与切片 5（expat）已完成，接着按批次
  定义推进切片 6（`_elementtree`）；M6-b 已收口（2026-11-22），M6-c 切片 1–4 已收口
  （2026-11-23），M6-d 切片 1（普查）、切片 2（`_sysconfig` + `_suggestions`）、切片 3（`cmath`）、
  切片 4（`_bisect` + `_heapq`）、切片 5（`_uuid` + `_hmac`）、切片 6（`_locale` + `posix.uname`）
  与切片 7（`method.__reduce__`；`_zoneinfo` 原生面因 `_lzma` 与纯 Python `datetime` hold）已完成，
  M6-d 收口；M6-e 切片 1–13h 与 P0/P1 各项已收口（明细见 [extension-batches.md](docs/plan/extension-batches.md) §3）。
  M6-f 切片 1–8 已完成：切片 1（执行级普查与划批）、2（OOM 收口）、3（`getrandbits` 线性化）、
  4–5（`datetime`／`time`）、6（`struct`／`select`）、7（`itertools`）、8（复核重跑与残余 crash 收口），
  导入 ok 的 363 个 regrtest 套件在 `jy3` 下逐个执行，基线 **OK 102 / FAILED 209 / no-summary 36 /
  crash 16**，切片 8 复核为 **OK 111 / FAILED 228 / no-summary 4 / crash 10 / timeout 10**
  ([exec-census.md](docs/plan/exec-census.md))；红项归为「Java 异常终止进程」「OOM」「挂起」
  「已具名硬墙」四类，余项逐套具名于 §5。
  M6-g 已于 2026-11-27 收口：按 [extension-batches.md](docs/plan/extension-batches.md) §6 的 7 个切片
  把 `_tokenize.TokenizerIter` 对齐到参考 3.14 C tokenizer，`test_tokenize` 由 **132 ran / 50F / 6E**
  收敛到 **132 ran / OK**；顺带修了 `Formats.align` 的非 BMP 宽度与 `iso8859-15` 编解码。
  M5.1 已收口判据 1–7 的切片面；M5.2 判据 1–6 已由切片 1、2 兑现；M5.3 判据 1–6 已由
  切片 1–4 兑现。
- **M7（2026-12-06 立项）**：Python 类继承 Java 类 / 实现 Java 接口。J1（Map 映射协议、
  Java List 切片、`jarray` 兼容模块）、J2（`JavaInterop.proxy` 支持任意 PyInstance / 类字典与
  多方法接口）与 J4（基于 `PythonInterpreter` 的 JSR-223 `ScriptEngineFactory`）已完成；
  J3（运行期生成 Java 子类，ASM/ByteBuddy）只立项不实现；J5（泛型推断）明确不做。
  切片表与判据见 §7.1，详细调研背景见 [embedding-interop.md](docs/plan/embedding-interop.md) §6。
- **切片计数**：M3 1–106；M4 107–127；M6-a 1–39；M5 历史 1–80；
  M5.1 **4 + 5a + 5b-1 + 5b-2 + 5b-3a + 5b-3b + 5b-3c + 5b-4a + 5b-4b + 5c + 6 + 7a + 7b + 7c + 7d + 8a + 8b + 9 + 10**（切片 5 拆为
  5a/5b-1…5b-4/5c，5b-3 再拆为 5b-3a/5b-3b/5b-3c，5b-4 再拆为 5b-4a/5b-4b，切片 7 拆为 7a/7b/7c/7d）；
  M5.2 **2**；M5.3 **4**；M6-b **6**；M6-c **4**；M6-d **7**；M6-e 切片 1–13h 与 P0 1–4／P1 1–7；M6-f **8**（切片 1–8 完成）；M6-g **7**（切片 1–7）；M6-h **3**（切片 1–3）；M6-i **3**（切片 1–3）；M6-j **3**（切片 1–3）；M6-k **7**（切片 1–7）；M7 **J1/J2/J4**（本轮实现，J3 只立项，J5 不做）。
- **最近实测**（2026-11-21）：
  - 安装目录含 `lib/python3.14`（187 个模块）；清空 `PYTHONPATH` 后 `sys.prefix` 为安装根，
    `sys.path` 为 `['', '<prefix>/lib/python3.14']`，`import os` 成功。
  - `PATH=/usr/bin:/bin`、无 `PYTHONPATH`、原生前端下
    `import os, json, pathlib, dataclasses, asyncio` 成功——无 `python3.14` 的离线导入缺口关闭。
  - 默认编译前端为原生：`PythonInterpreter` 与 `jy3` 共用的装配点按「显式选择 → 原生 →
    可运行的 Stage A」选择；`jython3.refPython` 指向不存在路径时 `exec`/`eval`/`invoke` 与
    `jy3 -c` 仍成立。
  - 离线模块面核实：`Lib/` 的 188 个顶层条目全是纯 Python；`_ssl`/`_socket`/`_json` 由运行时
    提供，`_sqlite3` 未实现，`ctypes`/`lzma`/`bz2`/`curses`/`tkinter`/`readline` 等离线
    `ModuleNotFoundError`——比带 CPython 的标准库面窄（明细见 native-frontend.md §6）。
  - `-E` 不读 `PYTHONPATH`/`PYTHONHOME`，`-I` 另丢弃首项与 `PYTHONPATH`。
  - `site` 在启动期导入（`-S` 除外），首项在 `site` 之后进入 `sys.path`；`site.main()` 连调
    两次路径不变；`-s`/`-I` 下 `ENABLE_USER_SITE` 为 `False` 而 `site` 仍在。
  - `ensurepip.version()` 读出自带 `_bundled` wheel（26.2.2）；此前缺的是生成的
    `_sysconfigdata_*`（不在 `sys.stdlib_module_names`），已随 `Lib/` 复制。
  - 离线原生前端补齐 PEP 758 无括号 `except A, B:`（`site.py` 用到），解析基准 100 份。
  - `jy3 -cp`：测试内编译到测试 class path 之外的 `extras.lab.Answer`，分别以目录、jar、
    `--class-path=<jar>` 与路径分隔列表四种形式导入成功（输出 `42 42`）；不带选项时同一程序
    `ModuleNotFoundError`。运行时不存在「原生编译失败回退 Stage A」的路径（装配只发生一次，
    编译失败只转成 `SyntaxError`）。
  - M5 总账 A/B（同一构建、同日）：17 套回归原生与 Stage A **15 套逐测试名零差异**；两处
    差异均非前端缺陷——`test_io.CBufferedReaderTest.test_threads`（运行时竞态，两编译器各
    5/5 复现 999 != 1000，已在清单外 1 修掉）与 `test_ssl.ContextTests.test_sni_callback_race`
    （原生 ok 是空跑：`deadline` 100ms 在 worker 进入前耗尽，`_wrap_bio` 未接线）。
  - 297 名普查：默认原生与 Stage A 均 **240 OK / 55 ModuleNotFoundError / 2 SKIPPED**，
    逐模块零差异。两条旧记录已更正（`test_runpy` 的 10 例 `.pyc` 边界、`test_importlib`
    的 31 例 C 扩展 skip），明细见 [native-frontend.md](docs/plan/native-frontend.md) §6 切片 3。
  - Stage A 可选化：从启动器 classpath 去掉 `front-cpython314` 后，`jy3 -c "print(1+1)"` 仍输出
    `2`、exit 0；同一 classpath 上显式 `jy3.compiler=stage-a` 报
    `the Stage A front end is not on this classpath: front-cpython314 is missing`、exit 70。
  - `BufferedReader` 并发（清单外 1）：`PyBufferedReader` 补上对象锁（对应 `ENTER_BUFFERED`），
    跨 `Gil.blockingIO` 的整行互斥；`raceprobe.py` 原生与 Stage A 各 25 trial 零丢字节，
    此前两前端各 5/5 复现。
  - 发布产物（清单外 2）：`installDist/lib`、`distZip`、`distTar` 中 `front-cpython314` 出现 0 次；
    只留 `PATH` 运行 `bin/jy3 -c "print(1+1)"` 得 `2`、脚本与 9 个标准库模块导入均成立；
    默认 classpath 上显式 `stage-a` 报一句话 exit 70，手工加
    `front-cpython314/build/libs/front-cpython314-0.1.0-M0.jar` 后同一命令得 `2`。
  - M6-b 切片 1（`_datetime` 胶囊）：`_datetime.datetime_CAPI` 的类型是 `builtins.PyCapsule`，
    `repr` 为 `<capsule object "datetime.datetime_CAPI" at 0x…>`，`gc.is_tracked` 为假；
    `datetime.datetime_CAPI` 与参考同名同值，`test_types.TypesTests.test_capsule_type` 转 ok。
  - M6-b 切片 2（`_queue`）：`_queue.SimpleQueue` 的 `__module__`/`__name__` 与参考一致，类型字典
    恰为九个名字，`Q[int]` 可用，`put` 取出后 `isinstance(..., types.BuiltinMethodType)` 为真；
    `test_types` 的 method_descriptor 两例与 capsule 一例均 ok；`test_queue` 164 例通过
    （10 例 `CSimpleQueueTest` 中 3 例 skip），含 `test_order` 的 1 生产者/1 消费者跨线程交接。
  - 跨线程等待的锁序（切片 2 实现中修掉）：消费者在「已让出解释器锁」的区间内才碰队列锁，
    且先释放队列锁再取回解释器锁；`Condition.awaitNanos` 超时返回的负值不再被当作「无截止时间」。
  - M6-b 切片 3（etree 前置缺口）：`class S(str): __hash__ = str.__hash__` 的 `hash(S("abc"))`
    与 `hash("abc")` 相等，`str.__hash__(S("abc"))` 同值（不再回落到「接收者自己再分派」的递归）；
    `class E: __hash__ = object.__hash__` 的两次 `hash` 相同；`class MyElement(Element, ValueError)`
    的实例可 `m[0]`/`list(m)`/`raise`；`weakref.ref(e, cb)` 在 `del e` + `gc.collect()` 后回调到
    `True`。`sys.getrefcount` 当时仍缺席：JVM 没有引用计数，拒绝提供一个只能返回常数的名字，因此
    `test_bug_xmltoolkit63`（唯一量引用计数的用例）保持具名缺口（M6-c 切片 3 已改为只答长生对象、
    其余明确拒绝，该用例转 ok）。`test_xml_etree` 233 例中余
    11 failures + 2 errors，全部落在切片 4（charmap/BOM）与切片 5（expat 六项）及上述 getrefcount。
  - M6-b 切片 4（codecs）：`_codecs.charmap_encode` 与参考逐字对拍（`charmap_build` 的键为
    code point；缺表走 latin-1 并以 `latin-1`/`ordinal not in range(256)` 报错；有表缺项以
    `character maps to <undefined>` 报错；值为 int/bytes/None，越界与非法类型措辞一致；序列映射的
    `LookupError` 视为缺项；错误处理器返回值经同一张表再映射；返回的消耗量按字符计）。UTF-16/32
    的 BOM 只在 seekable 流的首写出现一次（含空串首写），非 seekable 不写；utf-8-sig 首写必写、
    非 seekable 也写；`reconfigure` 后按 `tell()` 重新定位，不重复写 BOM。19 例 BOM/charmap 探针
    与 3.14.10 输出逐字节相同。`test_xml_etree` 由 11 failures + 2 errors 降到
    **6 failures + 2 errors**：余下 `test_encoding`（expat 编码表）、`test_attlist_default`、
    `test_bug_xmltoolkit62`、`test_error_position`、`test_expat224_utf8_bug_file`、
    `test_xml_c14n2` 两例——全部归切片 5，另 `test_bug_xmltoolkit63` 的 getrefcount 具名缺口。
    门禁 runtime 758 / embedding 610 全绿。
  - M6-b 切片 5（expat 六项）：`_codecs.charmap_decode` 与参考逐字对拍（无表走 latin-1；长度为 256
    的 `str` 表取快路径；映射值可为 `None`/`0xFFFE`/int/str，越界与非法类型措辞一致；缺项按单字节
    区间交给处理器）。属性值归一：字面 `#x9`/`#xA`/`#xD` 变空格，字符引用保留原字符，非 CDATA
    （ID/NMTOKENS 等）再裁首尾并把连续 U+0020 折成一个；`<!ATTLIST>` 的类型与默认值进入 StartElement
    报告（缺省属性排在显式属性之后，`specified_attributes` 为真时全部省略）。错误位置：顶层纯文本
    延迟到下一个 `<`（code 4）或 EOF（code 2，指向首个非空格字符），顶层 `&` 立即 code 4，根元素后
    的文本 code 9；非法 UTF-8 字节按 expat 区分 invalid token 与 partial character，位置指向出错字节。
    编码表：expat 自读六个拼写，其余走 Python codec 的 256 字节模板（长度不是 256 报 `ValueError`，
    未知名报 `LookupError`，`undefined` 报 `UnicodeError`，ASCII 不兼容的 EBCDIC 页报
    `unknown encoding` 于声明名处）。`charmap_decode`/`charmap_encode` 25 例探针与 3.14.10 逐字相同；
    `test_xml_etree` 233 例由 6 failures + 2 errors 变为 **仅 1 error**（`test_bug_xmltoolkit63` 的
    `sys.getrefcount` 具名缺口）；门禁 runtime 758 / embedding 610 全绿。
  - M6-b 切片 6（`_elementtree` 身份层与加速面）：`PyClass` 加 `immutable`（等价
    `Py_TPFLAGS_IMMUTABLETYPE`），`PyRuntime` 登记 `_elementtree` 并新增包内 `moduleTable()`；
    新文件 `ElementTreeModule` 以 Lib 的 Python 类为基类声明 heap 类型，补 `Element`/`SubElement`
    的 C 语义（positional-only tag、`attrib` 关键字绑定与复制）、`__delattr__` 拒绝、不可变、
    `remove`/`__deepcopy__` 在子元素比较期改动 children 时的行为、`_element_iterator` 惰性 DFS
    且拒绝实例化、`XMLParser` 的四个方法在未初始化时统一报 `ValueError` 且 `_parse_whole` 同时接收
    str/bytes。`import_fresh_module` 先导 `_elementtree` 的情形用「占位模块 + 引导导入 ET + 回写
    加速名」处理。`test_xml_etree` 233 例仍 **1 error + 7 skips**（getrefcount 具名缺口）；
    `test_xml_etree_c` 250 例 **0 failures + 4 errors + 7 skips**：此前因 `cET is None` 跳过的 18 例
    加速器用例全部真实执行并通过，4 个 error 均为已登记硬墙（1 个 getrefcount，3 个 `SizeofTest`
    需要 `sys.getsizeof`，§8 明确不做、不造结构体尺寸）；门禁 runtime 758 / embedding 610 全绿。
  - M6-d 切片 2（`_sysconfig` + `_suggestions`）：两个模块已注册进内建名单与模块表。`_sysconfig`
    的 `__doc__`、`config_vars.__doc__`/`__text_signature__`、字典内容与两条参数拒绝消息与 3.14.10
    逐字节相同；`_suggestions` 的 9 组结果与 6 组错误调用（含 749/750 候选上限、UTF-8 字节长度、
    非 ASCII、first-wins）逐字节相同。297 名普查随两模块转 OK（242/53/2 → **244/51/2**）。
    `test_sysconfig` 39 例：1 failure（安装无 `Makefile`）+ 35 error，35 个 error 全部是既有
    `os.uname_result` 缺口（`_set_uname`），与本片无关；参考同套为 39 例 2 failures（homebrew
    路径）+ 4 skips。新增嵌入测试 3 例（`SysconfigModuleTest` 2、`SuggestionsModuleTest` 1），
    用于对拍并在 `sysconfig` 视图间做漂移校验。门禁 runtime 758 / embedding 613 / front 574 全绿。
  - M6-d 切片 3（`cmath`）：新增 `CmathModule.java`（17 个 level-1 函数 + `phase`/`polar`/`rect`/
    `log`/`isclose`/`isfinite`/`isnan`/`isinf`，诊所示范签名与 `__doc__` 与 3.14.10 逐字节相同）
    以及 `Numbers.complexOf`；11 张 7×7 特殊值表由脚本从 `refs/cpython/Modules/cmathmodule.c`
    生成插入，类注释写明来源，`CmathModuleTest` 全 16 函数 × 49 相位对拍作漂移校验。
    对拍发现并修掉 complex 构造器丢虚部负零（`Constructors.complexing`）与 `abs(complex)` 溢出
    不抛 `OverflowError`（`Numeric.complexAbs`）两处实现偏差。`test_cmath` 33 例 0 failure、
    1 error（既有 `os.uname` 缺口，`platform.mac_ver` 所致）、1 skip；参考同套 33 例全绿。
    新增嵌入测试 1 例。门禁 runtime 758 / embedding 614 / front-native314 574 全绿。
  - M6-d 切片 4（`_bisect` + `_heapq`）：新增 `BisectModule.java`（`bisect_left/right`、`insort_left/right`，
    clinic 签名与文档逐字复刻；`get_sq_item` 复刻「可索引/映射不是序列/不支持索引」三种拒绝，
    Python 类只要有 `__getitem__` 即视为序列）与 `HeapqModule.java`（`heappush/pop/replace/pushpop/heapify`
    与 `_max` 五个变体，`siftdown`/`siftup` 及运行中改堆的 `RuntimeError` 校验按 C 源移植）。
    2328 行对拍脚本（随机 lo/hi、key、`insort` 截断、随机堆操作、空堆与类型错误文本）与 3.14.10
    **零差异**；对拍修掉 `insort` 快路径未按 `PyList_Insert` 截断（`lo > len` 时抛 Java 内部异常）
    与慢路径缺 `insert` 时未抛 `AttributeError` 两处。`test_bisect` 46 例、`test_heapq` 69 例
    均全绿（与参考同数）；新增 `BisectModuleTest` 1 例守住上述两处标准套件测不到的边界。
    门禁 runtime 758 / embedding 615 / front-native314 574 全绿。
  - M6-d 切片 5（`_uuid` + `_hmac`）：新增 `UuidModule.java`（本机参考构建的配置面：
    `has_uuid_generate_time_safe=0`、`has_stable_extractable_node=0`、`generate_time_safe()` 返回
    `(16 字节 v1 UUID bytes, None)`；节点从 `NetworkInterface` 取首个 6 字节 MAC，失败则随机 6 字节
    并置多播位）与 `HmacModule.java`（18 行名称表 + 12 个 one-shot `compute_*`、`new`、
    `compute_digest`、`_GIL_MINSIZE=2048`、`UnknownHashError`；`PyType.HMAC_BUILTIN` filed under
    `_hmac.HMAC`，HMAC 对象与 `_hashlib` 共用 `HashlibModule.HashObject`/`HmacEngine`）。
    名称表 `ALGORITHMS` 抄自参考的 `Modules/_hmacmodule.c`（精确匹配 + `toLowerCase(Locale.ROOT)`
    重试，故 `SHA256` 可而 `SHA2_256` 不可），类注释写明来源，`HmacModuleTest` 的
    `theNameTableAndRefusalsMatchTheReference` 用同一脚本在 jy3 与参考下逐字对拍作漂移校验。
    123 行差分探针仅 1 处差异（`object()` 的 repr 地址为十进制，既有运行时缺口）。
    `test_hmac` 146 例 3F/8E/3S（`Builtin*` 全绿；余项为 `_hashlib.hmac_digest` 非字符串
    digestmod 未抛 `UnsupportedDigestmodError` 3F+3E、两处 `_GIL_MINSIZE` 缺失 2E、
    `compare_digest` 未抛 `TypeError` 2F、纯 Python `HMAC` repr 1F 的既有缺口）；`test_uuid`
    120 例 0F/4E/16S（3 个 `os.uname` + 1 个 `codecs.escape_decode` 既有缺口）；`test_hashlib`
    90 例 1F/11E/6S（网络向量与 >4GB 既有缺口）。新增嵌入测试 2 例。门禁 runtime 758 /
    embedding 617 / front-native314 574 全绿。
  - M6-d 切片 6（`_locale` + `posix.uname`）：新增 `LocaleModule.java`（70 个公开名：63 个常量、
    `Error`、6 个函数，签名与文档逐字复刻；`setlocale` 的名称校验按 macOS libc 的实测规则——`locale -a`
    列表大小写不敏感、非 `LC_CTYPE` 类别接受任意 `C.` 前缀、`LC_ALL` 的斜杠分段列表（不足六段重复末段、
    超出六段忽略、整表原子校验）；`getencoding` 按当前 CTYPE 名推导；`nl_langinfo` 的 C 表 0..56 与
    `localeconv` 的 C/en_US 参数表均抄自本机参考构建，类注释写明来源，`strcoll` 在 C 类别下按码点差
    复刻 `wcscoll`（`strcoll('', 'a')` 为 -97）），并补 `PyUnameResult.java` 与 `posix.uname`/
    `posix.uname_result`（读 `/usr/bin/uname -snrvm`，失败回落 `os.name`/主机名/`os.version`/`os.arch`；
    structseq 的 `__match_args__`、`n_fields`、`__reduce__` 与只读属性逐项对齐）。222 行差分探针对拍
    **零差异**（含 dir 面、全部常量、6 函数文档/签名、setlocale 查询/设置/复合名/大小写别名/错误文本、
    getencoding、nl_langinfo 全键、localeconv 两种 locale、strcoll/strxfrm、`os.uname()` 五字段与
    构造器拒绝）。`test_locale` 66 例 **0F/0E/1S**（参考同数），此前 43 例 3F/9E/2S 的 9 个 class-level
    error 全部关闭；`test_cmath` 33 例 0F/0E/1S（`os.uname` 缺口关闭）、`test_uuid` 120 例 0F/2E/18S
    （原 4E，仅剩 `codecs.escape_decode`）、`test_sysconfig` 39 例 5F/2E/5S（原 1F/35E，剩余均为
    安装布局缺口：`Makefile`/`config.h`/scheme 名/`sysconfigdata.json`/`library`）。新增
    `LocaleModuleTest` 2 例：一例用同一脚本在 jy3 与参考下逐字对拍（抄来的常量表漂移校验），一例在
    无参考二进制时守住 `nl_langinfo` 57 槽形状与 `localeconv` 键集。门禁 runtime 758 / embedding 619 /
    front-native314 574 全绿。
  - 整体评估与使用教程（2026-11-26 复核，首版 2026-11-25）：门禁 JUnit **1960** 例 0F/0E
    （runtime 759 / embedding 627 / front-native314 574）+ harness 12 套 PASS；297 名普查
    **259 OK / 36 缺 / 2 skip**（11-25 为 252/43/2）；`test_json` 225 例 0F/0E（1S）、
    `test_importlib` 335 例 0F/0E（38S）、`test_types` 128 例 0F/0E（2S）、`test_decimal`
    584 例 0F/0E（201S）、`test_pickle` 1014 例 39F/2E/51S、`test_bz2` 102 例 0F/0E（1S）、
    `test_lzma` 121 例 2F/1S、`test_sys_settrace` 448 例 6F/10S（余 6 全为确定性终结硬墙）、
    `test_profile` 7 例 1F、`test_cprofile` 27 例 3F、`test_runpy` 40 例 12E（`.pyc` 边界）、
    `test_futures2` 7 例 2F（硬墙）、`test_eager_task_factory` 48 例全绿。分口径完成度
    （A 约 72% / B 约 87% / C 100%）与待办排期见 [assessment.md](docs/assessment.md)，
    面向使用者的教程见 [tutorial/](tutorial/README.md)。
  - 七套测试终值与门禁计数（runtime / embedding）见
    [extension-batches.md](docs/plan/extension-batches.md) §2 与 [PLAN-progress.md](PLAN-progress.md)。

## 5. 拦路问题与归属（四条结构性问题 + C 扩展面）

| # | 拦路问题 | 事实 | 归属 |
|---|---|---|---|
| ① | **无 Java 前端** | 3.14 tokenizer（切片 1）、PEG 解析器与 AST（切片 2）、`ast` 接缝（切片 3）、symtable（切片 4）、`NativeCode` + 可执行子集（切片 5a）、类/`lambda`/推导式/装饰器/f-string（5b-1）、生成器/异常/`with`（5b-2）、`import`/`match`/`except*`（5b-3a）、注解与 PEP 649（5b-3b）、PEP 695（5b-3c）、t-string（5b-4a）、async 家族（5b-4b）、`eval`/`single` 模式（5c）、解释器接缝（6）、词法错误形状（7a）、文法消息与位置（7b）、编译期错误与告警（7c）、`finally` 体内定义（7d）、`compile()` 面（8a）、树面（8b）、自有缓存（9）、`-m`/REPL 收口（10）已就位；`SourceCompiler` 现有 `Cpython314Compiler` 与 `Native314SourceCompiler` 两个实现，默认已选后者（M5.3 切片 1） | 已关闭（M5.1 + M5.3 切片 1） |
| ② | **无标准库分发** | 切片 1 已把 `Lib/` 装进发行版并给对 `sys.prefix`/`sys.path`、`PYTHONHOME`、`-S`/`-E`/`-I`；切片 2 让 `site` 按参考顺序启动、`site-packages`/`.pth` 回到 `site`，`ensurepip.version()` 可用 | 已关闭（M5.2） |
| ③ | **嵌入层无法注入编译器** | `PythonInterpreter` 与 `jy3` 共用 `FrontEnd` 装配点（M5.3 切片 1）：显式 `-Djy3.compiler`/`JY3_COMPILER` 优先，默认原生，原生缺失且 Stage A 可运行才回退；两者都缺时一句话报错。构造后 `PyRuntime.setSourceCompiler` 仍可覆盖 | 已关闭（M5.3 切片 1） |
| ④ | **CLI 无离线/classpath 入口** | `jy3` 的 `-cp`/`--class-path` 已补（M5.3 切片 2：目录与 jar 同时接入包索引与类加载器）；离线 `-m`/REPL 与 `-i` 接管道 stdin 由切片 3 对拍（判据 3） | 已关闭（M5.3 切片 2、3） |

⑤ 是 **C 扩展面**（M6-b 起）：`_elementtree`、`_queue`、`_datetime` 胶囊、asyncgen hooks、
`_hashlib` 类型身份、`_asyncio` 加速面。

## 6. 硬墙与边界总清单

12 条硬墙（全文与影响用例见 [hard-walls-and-deviations.md](docs/plan/hard-walls-and-deviations.md)）：

1. 引用计数与 `sys.getrefcount`／`gettotalrefcount`——最终形态（M6-c 切片 3）：`getrefcount`
   只在本运行时确实活到进程结束的对象上作答（`None`/`True`/`False`/`Ellipsis`/`NotImplemented`、
   `-5..256` 缓存整数、已 intern 的字符串），返回 3.14 对 immortal 对象给出的哨兵 `3 << 30`
   （那不是计数，参考自己也不拿它当计数）；其余对象以 `NotImplementedError` 明确拒绝。
   `gettotalrefcount` 仍缺席
2. `__del__` 的确定性终结——资源侧已由 M6-q 的 `Finalization` guard 兜住（socket/file 在 GC
   时关、缓冲写先 flush 再关、阻塞等待前一次收集）；`__del__` 本身仍不运行
3. `getsizeof`
4. `gettrace`／`settrace`
5. `fork`／`exec`／`posix_spawn` 与 `subprocess` 的 spawn 路径
6. `chmod` 的 SUID／SGID／sticky
7. `st_blksize`／`st_blocks`／`st_gen`
8. `zlib` 的 windowBits
9. `_md5.md5` 等哈希族类型身份——已实现（M6-c 切片 2）；余下具名偏差：类型无 `__doc__`，
   `_sha2.sha512_224/256` 为我方超集
10. asyncgen hooks 真调用——已实现（M6-c 切片 1）；余下具名偏差：finalizer 只在显式
    `gc.collect()` 兑现，交回的是同一 engine 上的新包装对象
11. 没有 `_asyncio` 加速面
12. C 扩展模块面（兜底条；后续变化见该文件 §2：`_ssl`/`_csv`/`_symtable`/`_statistics` 已落地，
    `_sqlite3` 改走 `zxJDBC`，仍空的是 `_elementtree`/`_queue`/`_datetime` 胶囊/子解释器）

**M5 总账定性的边界（不是前端缺陷，不计入判据）**：

1. 导入系统不读写 `.pyc`（`ImportlibExternal.SourceLoader` 注释明示）→ `test_runpy` 12 例
   `FileNotFoundError`（含 10 例 `make_legacy_pyc`）。
2. C 扩展缺失（`_testmultiphase` 等）→ `test_importlib` 38 例 skip。
3. `_wrap_bio` 未接线 → `test_ssl.ContextTests.test_sni_callback_race` 原生 ok 是**空跑**
   （`deadline` 100ms 在 worker 进入前耗尽，实测 worker 晚 0.6–2ms，循环零执行）。
4. `BufferedReader` 并发竞态 → `test_io.CBufferedReaderTest.test_threads` 999 != 1000，
   两编译器各 5/5 复现，**运行时待办**，留待运行时修复。
5. 无效字符串转义（`\400`、`b'\777'`）不发射 `SyntaxWarning`；取值与参考一致。
6. `os.SF_NODISKIO` 缺失 → `test_flags` skip。

**边界（明确不做）**：见 §8。三处 JVM 结构性硬墙是 `sys.getrefcount` 对普通对象（任何需要真实计数的
对象）的拒绝、weakref 回调时刻、引用计数驱动的导出拒绝——不造值、不垫常量；`getrefcount` 对
长生对象所答的 `3 << 30` 是参考自己的 immortality 哨兵，不是计数。

## 7. M6 批次表

M6 整体 = **Python 扩展模块的兼容**。批次按对目标的实际价值排序（松开多少模块/用例），
不按实现成本排序。原 §3.3 的候选 37–44 已在切片 47–75 全部落地，所以 M6-b 及以后的候选只能从
原 §3.2.1 第 12 条仍空的项里取。

| 批次 | 覆盖模块/能力 | 验收判据 | 依赖 | 状态 |
|---|---|---|---|---|
| M6-a | async/await（纯 Python `asyncio`）；`re`（`java.util.regex` + 差异清单）；free-threading 语义文档；`posix`/`_posixsubprocess`/`_socket`/`select`；压缩/哈希 | `test_asyncio` 子集；`re` 差异清单成文并有回归用例；subprocess/socket demo；七判据余量只落在已具名硬墙 | 无（Stage A 可测） | ✅ 收口 2026-11-15，切片 1–39 |
| M6-b | `_elementtree`（C 类型身份 + 加速）；`_queue`；`_datetime` 的 C-API 胶囊 | `test_xml_etree_c` 可导入并通过；`queue` 加速面可用；`test_types` 的 method_descriptor 与 capsule 两例转 ok | Stage A 或 M5.1 编译；`Lib/` 由 M5.2 提供 | ✅ 切片 1–6 完成（2026-11-22）：`test_xml_etree` 233 例仅 `getrefcount` 1 error；`test_xml_etree_c` 250 例 0 failures、4 个具名硬墙 error（getrefcount ×1、`SizeofTest` 需 `sys.getsizeof` ×3）、7 个上游平台 skip；getrefcount ×1 已在 M6-c 切片 3 收口（现 `test_xml_etree` 0F/0E/7S、`test_xml_etree_c` 余 3 个 `SizeofTest`）；门禁 758 / 610 全绿 |
| M6-c | asyncgen hooks 真调用；`_hashlib` 家族类型身份（`_md5.md5` 等）；`sys.getrefcount` 最终处置 | hooks 在 `test_asyncio` 子集被实际调用；`type(_md5.md5())` 与参考同名；`test_bug_xmltoolkit63` 不再是一条裸 error | 依赖 M6-a 的 async 运行时 | ✅ 切片 1–4 完成（2026-11-23）：asyncgen 终结两例 fail→ok；16 算法身份探针对拍 3 处具名差异；`getrefcount` 只答长生对象、其余明确拒绝，`test_xml_etree` 233 例 0F/0E/7S；切片 4 修类作用域 kw-only 默认值的 mangle（`test_hashlib` 52 error 清零、余 1F/11E/6S；语料 113 逐字节一致）；门禁 758 / 610 全绿 |
| M6-d | 297 名普查后的纯 Java 可实现面：`_sysconfig`（+`_suggestions`）、`cmath`、`_bisect`/`_heapq`、`_uuid`/`_hmac`、`_locale`；`_zoneinfo` 视 pickle 成本后排 | `test_sysconfig` 39、`test_cmath` 33、`test_bisect` 46、`test_heapq` 69、`test_uuid` 120（skip ≤16）、`test_hmac` 146（skip ≤3）、`test_locale` 66；各片 0 error（余项按具名） | 依赖 M5.2 的 `Lib/` 口径 | 切片 1 完成（只测量）：242/53/2；切片 2 完成（`_sysconfig`+`_suggestions`）：普查 244/51/2，两模块与参考逐字节对拍，`test_sysconfig` 35 error 全为既有 `os.uname_result` 缺口；切片 3 起待推进 |
| M6-e | `_asyncio` 的 `_CTask`/`_CFuture` 加速面（从 M6-c 摘出，单列一批） | `asyncio.Task`/`Future` 的 C 加速类型与参考同名；纯 Python 回退的可观察语义不变，`test_asyncio` 子集不回归 | 依赖 M6-a 的 async 运行时 | 切片 1 完成（类型层，不注册模块）：`PyType.ASYNC_FUTURE`/`ASYNC_TASK`/`ASYNC_FUTURE_ITER` + `AsyncioModule` 全量 C 语义；主动驱动测试 3 例（真实 `asyncio` 事件循环 + Java Task/Future），`test_asyncio` 六套基线与切片前逐项相同。切片 2 完成（模块注册，2026-11-24）：`_asyncio` 原子注册（`Future`/`Task` + 15 个模块函数），`asyncio.Future/Task is _asyncio.Future/Task`，`run` 走 C 路径；`test_tasks` 1110（25F/16E/2S，由 6F/4E/802S 解锁 800 例），余项五类 × 8 组合与 `_PyTask` 基线同种，另 1 例 `test_task_created_during_thread_state_clear` 依赖 `PyThreadState_Clear` 终结；`test_free_threading` 24 例全绿（补 `_asyncio` 类型 weakref 后 C 变体解锁）、`test_eager_task_factory` 48 例全绿、`test_futures2` 7 例 3F、`test_graph` 28 例 2E；切片 3 完成（混用矩阵，2026-11-24）：`33_asyncio_mixing.py` 与 `AsyncioMixingTest`（4 例）覆盖 C Task await `_PyFuture`、`_PyTask` await `_CFuture`、两实现 `all_tasks` 互不可见、`gather`/`wait`/`TaskGroup` 混入两种 Task、`current_task` 只认原生 Task、取消跨实现传播，跨实现不记 `awaited_by`；语料 33 例逐字节一致，`Lib/` 未改动。切片 3 补记（2026-11-25）：`Future.result()` 改为按 `future_get_result` 一次性移交并清空 `exception_tb`，`test_futures2.CFutureTests.test_future_traceback` 转 ok（该模块 3F→2F）；`test_task_created_during_thread_state_clear` 记入 `hard-walls-and-deviations.md` §3.1；两模块导入正常（`test_futures2` 7 例／`test_eager_task_factory` 48 例），`test_futures2` 余 2F 归因 `__del__` 确定性终结缺失（硬墙 §3.2）；切片 3 补记二（2026-11-25）：补齐内建 `aiter`/`anext`（两参形式为独立 `anext_awaitable`，错误文案与 `StopIteration(default)` 收尾同参考），`test_tasks` 的 8 个 `anext` NameError 转绿，1110 例 25F/8E/2S（余项＝`__del__` 终结 24F／§3.2、`sys.getrefcount` 8E、线程态清理 1F／§3.1）；`frame.f_generator` 对异步生成器改答 wrapper（`engine.ownedBy`），`test_graph` 28 全绿（原 2E）；`test_free_threading` 24 全绿、`test_eager_task_factory` 48 全绿、`test_futures2` 7 例 2F（§3.2）。切片 12 完成（2026-11-25）：`_bz2`／`_lzma` 由纯 Java 库承载（xz 1.10、commons-compress 1.28.0，见 D10），`test_bz2` 101 ok/1S、`test_lzma` 118 ok/1S/2F/0E，两例余项（`test_decompressor_chunks_maxsize`、`test_decompressor_bad_input` 的 raw 子例）同源于 xz-java 按整 chunk 解码，具名于 §3.8 |
| M6-h | P0 收尾三片：hashlib 三处、zoneinfo 实例级 `__reduce__`、`_zstd`（aircompressor） | `test_hashlib` 0F/0E；`test_zoneinfo` 的 36 个 pickle error 清零（余项按 C-`_zoneinfo` 专属具名）；`test_zstd` 可收集 0→121，`test_tarfile` 的 zstd skip 转实跑 | aircompressor 为纯 Java（D10 追加） | 切片 1 完成：`HASHXOF` 改为 `HASH` 子类、去掉 `_hashlib` 的 BLAKE2 构造器、BLAKE2s 计数器高位与 `_sha3` 负长度，`test_hashlib` 90 例 0F/0E/6S；切片 2 完成：`object.__reduce_ex__` 先取实例级 `__reduce__` 再判类是否覆写，模块 `__dir__` 走模块字典的 PEP 562 钩子，`test_zoneinfo` 277 例 4F/1E/32S（余项为 C-only 弱缓存 3 例、non-ASCII tzstr 2 例）；切片 3 完成：`_zstd` 落成，`test_zstd` 121 例 12F/3E/3S（余项为字典/训练、block-flush 粒度、`len(ZstdDict)` 与参数文案），`test_tarfile` 768 例不再有 zstd skip |
| M6-i | P1 残余三项：`venv`（`pyvenv.cfg`／前缀四元组／`-Djy3.prefix`）、`from __future__ import annotations`、审计事件源（`open`／`import`） | `test_venv` 42 例余项只剩非安装布局 1 例；`test_future_stmt/test_future` 23 例 22 ok（余 1 例 REPL future 继承）；`open`／`import` 事件实测且钩子可拒绝 | 无（纯 JVM） | 三片全部落地（2026-11-28）：`test_venv` 由 4F/16E/10S 收敛到 1E/10S；注解文本移植 `ast_unparse.c` 的 `PR_TEST` 面，future 下模块/类体 `SETUP_ANNOTATIONS` + 直接写字符串、函数 `__annotate__` 返回字符串，`compile(flags=CO_FUTURE_ANNOTATIONS)` 同解；`open`／`import` 按参考参数抛事件并支持阻塞钩子。余项（非安装自举、REPL future 继承、`-X utf8` 与 `_ssl` 直读）具名于 extension-batches §8 与 hard-walls §3.13 |
| M6-j | P2 互操作残差三项：Java 数组切片、`@Exposed` 注解面、Python 侧 `__tojava__` | `row[1:4]`／`row[::-1]` 返回同组件类型的新数组且不改原数组，切片写按 Java 数组语义拒绝；`@ExposedType`/`@ExposedMethod`/`@ExposedGet`/`@ExposedSet` 决定类型名与可见成员，未标注的公开成员不可见、包私有标注成员可调用；Python 类声明 `__tojava__` 可满足 Java 引用参数（`str`／`Number`），无效返回在调用点报 `TypeError` | 无（纯 JVM） | 三片落地（2026-11-28）：`PySlice.indices(int)` 公开切片算术，`PyJavaObject` 读切片复制、写切片 `TypeError`；注解只对 `@ExposedType` 类生效（注解声明面取代反射面），`trySetAccessible` 打开包私有标注成员；`JavaConvert` 在普通规则全部拒绝后对非原始引用参数询问 `__tojava__`，钩子返回值再走同一转换表。剩余注释面（`@ExposedNew`/`@ExposedClassMethod`、`__tojava__` 原始参数/链式）具名于 hard-walls §3.17；字段注解与 `@ExposedDelete` 已由 M6-k 切片 7 补齐 |
| M6-k | 标准库失败图谱五套件（`test_ast`／`test_abc`／`test_zipfile`／`test_urllib2`／`_pickle`）与 M6-j 余项 | `test_abc`、`test_urllib2` 全绿；`test_zipfile` 只剩 parser 的 3.14 嵌套 f-string 1 例；`test_ast` 由 400F/314E 收敛到 99F/43E（`__replace__`、字段默认值、可选字段、repr 深度）；`_pickle` 的 Unpickler memo 代理与 C 属性契约 | 无（纯 JVM） | 七片落地（2026-11-28）：①`io.StringIO/BytesIO` 子类分配不再预解析参数，`__init__` 读参数（urllib2 26E→0）②`time.strptime` 委托 `_strptime` ③`Classes.construct` 按 3.14 文案拒绝抽象类（abc 32F→0）④`os.access` 关键字、`_io` repr 与关闭流谓词、`BytesIO.seek` 相对负偏移、`gethostbyname_ex`（zipfile 仅余 1 例）⑤`_pickle.Pickler` 保持 Python 引擎（C-only 契约测试自然跳过），Unpickler memo 代理与键校验 ⑥`ast` 的 `__replace__`/默认 `ctx=Load()`/空列表/可选字段 `None`/三级 repr ⑦`@ExposedGet/@ExposedSet` 字段与 `@ExposedDelete`。余项（ast 折叠与 optimize/feature_version、标识符驻留、非字符串 kwargs、pickle 的 gc/weakref/sizeof/线程、`@ExposedNew`/`@ExposedClassMethod`）具名于 extension-batches §10 与 hard-walls §3.17、§3.18 |
| M6-l | M6-k 具名余项七项：ast 折叠/`optimize`/`feature_version`/标识符驻留/非字符串 kwargs、pickle 的 gc/weakref/`__sizeof__`/线程、parser 嵌套 f-string、`@ExposedNew`/`@ExposedClassMethod`、`__tojava__` 原始参数与链式 | `test_ast` 21F/17E→19F/16E：`__debug__` 常量、docstring 删除、模式值折叠、`feature_version` 语法门禁、identifier 驻留与非字符串 kwargs 转绿；`test_pickle` 28F→27F（重入守卫、`id()` 唯一序列、`functools.reduce`、`**` 文案、framed write 转绿），余下 gc/weakref/`__sizeof__`/线程/`__del__` 确定性为具名硬墙；`test_zipfile` 388 例全绿（嵌套 f-string）；`@ExposedNew` 决定构造、`@ExposedClassMethod` 以 `PyType` 为首参；`__tojava__` 可达原始参数、返回值可链式且步数有界 | 无（纯 JVM） | 七片落地（2026-11-28）：①`AstOptimizer` 预处理（`__debug__`、optimize≥2 docstring、模式常量、`%` 格式化）②`Peg` 的 NFKC identifier 与 `True/False/None` 拒绝、`CodeBuilder` 驻留 ASCII 常量、AST 构造器对 identifier 字段 `sys.intern` ③`_feature_version` 门禁与 AST 非字符串关键字（运行时把映射交给 `_init_from_mapping`/`_replace_from_mapping`）④`_pickle` 重入守卫、`PyObject.identity()`、`_functools.reduce`、`DICT_MERGE` 与 `**` 错误前缀 ⑤嵌套 f-string tokenizer 的格式说明符冒号 ⑥`@ExposedNew`/`@ExposedClassMethod` ⑦`__tojava__` 原始参数、链式钩子与候选重试。余项（ast 的 PEP 758/type comment/func_type/source segment、`unicodedata.east_asian_width` 缺失使 `test_fstring` 的 traceback 渲染中断）具名于 hard-walls §3.18 |
| M6-m | M6-l 具名余项三项：`unicodedata` 主模块、`test_fstring` 渲染中断与 eval tokenizer、`test_ast` 余项（语法面/type comment/`func_type`/`source_segment`/`_field_types`/visitor） | `test_fstring` 不再中断并给出失败图谱；`test_ast` 由 19F/16E 收敛；tokenizer 差分语料不回归 | 无（纯 JVM） | 切片 1 落地（2026-11-28）：`runtime/tools/gen_unicode_main.py` 从参考 16.0.0 导出 `category`/`east_asian_width` 区间表（4,456 段），主模块补两个 reader 与 Clinic 文案；`Tokenizer` 只给 exec 输入补末尾换行、`tokContinuationLine` 保留 EOF 位置，`Loaded.throwLexicalFailure` 直接拒绝空前缀 EOF。`test_fstring` 95 例跑完（106F/5E，余项为 f-string 语义面），`test_ast` 维持 19F/16E，`:front-native314:test` 575 例全绿；切片 2 起处理 ast 余项。切片 2 落地（2026-11-28）：`_ast` 构造器按参考 `_field_types` 补齐必填/可选/列表缺省与 `Field ... is missing from ..._field_types` 警告，`AST._fields` 删除文案、`end_lineno`/`end_col_offset` 的 `None` 缺省、ASDL `__doc__`/`__annotations__` 全表落地；`source_segment` 的 `\r` 行尾与 `x = 1 , ;` 尾逗号修正；`func_type` mode 解析为 `FunctionType`；`PyCF_TYPE_COMMENTS` 收集 `# type: ignore`；`frozenset` 常量、元组常量折叠、`_ast` 重新导入注册与 `itertools.combinations(..., r=)` 关键字收口。`test_ast` 由 19F/16E 收敛到 1F/3E（余 `test_issue31592`、`test_ast_recursion_limit`、`test_stdlib_validates` 两例），`test_fstring` 不回归；切片 3 落地（2026-11-28）：`replacementField` 按 `invalid_fstring_replacement_field` 九条备选重写，`formatSpec`/`lambdef` 补齐 `expecting '}', or format specs` 与 lambda 诊断，`=` 调试文本剥离注释，`f'{*a}'` 与 bytes 拼接报参考文案；`Peg` 增括号栈不匹配文案，`Tokenizer` 的 `verify_identifier` 仅 compile 模式、`\{`/`\}` 与未知转义发 `SyntaxWarning`、前缀冲突统一为 `prefixes are incompatible`；REPL 未完成判据纳入 f-string 且空行在未完成语句内视为内容。`test_fstring` 95 例全绿，`test_ast` 维持 1F/3E，`test_tokenize` 132 例全绿 |
| M6-n | 按失败簇收口（第 14 批）：先三个单点（`%` 整数精度、`array.array` 的 C 序列槽、内置类型签名文本），再按簇推进编译期诊断/警告面 20 套与容器/迭代/序列协议 16 套 | 三个单点各自的参考套件给出收敛数字；两簇逐套最多余量落在已具名硬墙或另簇（时间/locale、字节码反汇编等） | 无（纯 JVM） | 切片 1–20 落地（2026-11-29）：`'%.Nd'` 忽略精度且 `format()` 仍拒绝，`test_peepholer` 6554→221 块；`bisect` 接受 `array.array`，`ZoneInfoTest`+`IranTest` 1452→2 块；`inspect.signature` 不再报 “no signature found”，`test_inspect` 491→101 块；`defaultdict` 两参构造/成员面与递归 repr，`test_defaultdict` 4E→1E、`test_patma` 8E→5E；`single` 模式 future 导入与无效转义警告，`test_string_literals` 5F→全绿、编译期诊断簇 315→301 块；切片 6：`list`/`tuple`/`str` 的 `+` 对异类型先拒绝再反射（`__radd__`），`+=` 先问反射再扩展，子类构造按 clinic 条件放行关键字，tuple 哈希溢出报 `Stack overflow while hashing a tuple`，`test_userlist` 2F/5E→1F、`test_tuple` 6F/1E→5F、`test_list` 2F/1E→1F/1E（余项均为 gc/`sys.getsizeof` 硬墙）；切片 7：字典 `merge` 按来源 `__iter__` 决定是否走快表、`setdefault` 单次哈希、update 序列失败挂 `__notes__`，`PyDict` 增加 `dk_nentries` 式槽位表与身份索引，六个 dict cursor 改按位置扫描（越界停止、活槽超预算抛 `keys changed`），`test_dict` 9F/6E→2F/4E（余 `sys.getsizeof`/C API/gc 硬墙）；切片 8：`RichCompareBool` 恒等快路（`compareTrue`/`Sequences`/`PyTuple`）、长度提示吞 `NotImplemented` 与 `TypeError`、生成器补 `__iter__`、`range` 仅 exact `int` 走算术、字典视图 `repr` 防递归，itertools 的 `count` 保留起始对象并按数字协议前进、`islice` 跳过优先且夹回 stop、`compress`/`accumulate`/`repeat` 语义对齐；`test_range`/`test_dictviews`/`test_shelve`/`test_contains`/`test_iterlen`/`test_userlist` 转 OK，`test_itertools` 10F/46E→8F/39E，余项为 C 类型派生、结果元组复用、引用计数/`__sizeof__` 硬墙；切片 9：`locals()` 隐藏 `.native_*` 快局部、类创建读 `__abc_tpflags__` 映射 `SEQUENCE`/`MAPPING`、`array`/`memoryview` 补序列标志，`~bool` 与 `__index__` 返回 `int` 子类发弃用警告，`test_patma` 58F/5E→46F/0E，`test_bool`/`test_index` 转 OK；切片 10：`PyType.patternBits()` 取 MRO 中第一个带 `SEQUENCE`/`MAPPING` 的类（`class M(dict, Sequence)` 只算 mapping，`class C(Plain, Sequence)` 仍算 sequence），`MATCH_*` 改读它；`_abc_register` 移到 Java，静态类型不改位，heap 类及其子类经 MRO 继承注册位；编译器对 `case {}` 不再发长度检查与 `MATCH_KEYS`，星号最小长度为 0 时不再发 `GET_LEN`，case 级指令与捕获绑定按 pattern 行号定位、失败落点按最后一个 case 的行号定位，`test_patma` 46F→39F（余项全为 `assert_syntax_error` 的编译期诊断），多重继承/迟注册/行跟踪/跳转行号四组转 OK；切片 11：模式匹配的编译期诊断——解析器拒绝 `0+0`/`0j+0` 两种复数字面量与缺逗号的 `case (*x)`，编译器新增 `validateMatch`（不可达的通配/捕获、or 分支名字集不一致、同模式重名、映射键重复、类模式重复属性、`MatchValue` 只认字面量或属性），`MATCH_KEYS` 在运行时对相等的键抛 `ValueError`，case 尾跳转保持 body 末行；`test_patma` 39F→328 例全绿；切片 12：解析器补齐六组专用文案——`(*x)` 与 `del (*x)` 报 `cannot use starred expression here`，调用参数的三种次序错误、未加括号的生成器的整段跨度、非名字实参后的 `=`、`except`/`except*` 混用、`except E as obj.attr`/`case x as obj.attr`、条件表达式两处语句位置；`test_syntax` 36 失败→23；切片 13：编译器按参考的 `CO_MAXBLOCKS=21` 统计静态嵌套块（with/async with/循环/try 的 body 与 handler/内联推导式，生成器与协程入口预置一块），超限报 `too many statically nested blocks`；`finally` 的控制流 `SyntaxWarning` 改为经 `PyRuntime.issueCompileWarning` 当场发出；调用参数在编译期查重报 `keyword argument repeated`；`test_syntax` 23→7；切片 14：`<>` 在分词器里恢复为两个 OP，解析器按相邻 `<` `>` 判菱形（非 Barry 报 `invalid syntax.  Maybe you meant '!=' instead of '<>'?`，Barry 当 `NotEq`），分词器校验括号配对与 `closing parenthesis` 文案，未闭合括号按流末尾/更后行采用分词器错误且逗号提示限同一物理行，`factor()` 深度超 3500 报 `MemoryError: Parser stack overflowed - Python source too complex to compile`，补 `latin` 编码别名；`test_syntax` 7→1（余模块 doctest），`TokenizerDifferentialTest` 的菱形输出与参考一致；切片 15：`exec`/`eval`/`import` 的 bytes 源改走 `compileBytesUnit` 以保留编码声明与 BOM，NUL 措辞按源对象/文件词法器分开，`SourceEncoding` 重写为「先查 cookie 再解码」并补齐 `Non-UTF-8 code starting with ...`、`encoding problem: ... with BOM`、`'<codec>' codec can't decode ...` 的文案与位置，`tokenize` 字节入口保持 `detect_encoding` 语义，词法器补 `verify_end_of_number`；`test_source_encoding` 与 `test_utf8source` 全绿，`test_compile` 62F/2E、`test_eof` 1；切片 16：新增 `PyCF_DONT_IMPLY_DEDENT`（`single` 模式源不以换行结尾且顶层为复合语句时报 `_IncompleteInputError` 或末行行首 `invalid syntax`），分词器给「到达 EOF」的未闭合字符串（含 f-string）打标记并在 `ALLOW_INCOMPLETE_INPUT` 下转为 `_IncompleteInputError`，列表/集合在逗号后遇 `for` 给出推导式目标提示或星号/字典解包文案，`is` 字面量警告改为当场发出、交互累积 future 标志；`test_named_expressions` 与 `test_codeop` 全绿，`test_positional_only_arg` 仅余需内联缓存的 `test_annotations_constant_fold`；切片 17：十进制/虚数字面量补尾字符校验（`9and` 等告警、`012` 报起首零、`1else`/`1j2` 对齐），编译器补 `check_caller`/`check_subscripter`/`check_index` 三组「是否漏了逗号」`SyntaxWarning` 并修正链式 `is` 字面量取侧，`def` 缺括号报 `expected '('`，嵌套 lambda 默认值按位置绑定符号表条目，t-string 与非 t-string 字面量拼接报错，`co_varnames` 过滤 `.native_*` 临时槽；`test_grammar` 与 `test_tstring` 全绿；切片 18：`type_comments=True` 时把 `# type:` 挂到函数/循环/with/赋值/参数并按参考拒绝重复、错位与畸形 ignore 注释，补齐 `feature_version` 门槛（async=5、异步推导式=6、`@`=5、数字下划线=6、参数类型注释=8），修正 `func_type` 星号标记规则；`test_type_comments` 全绿；切片 19：`pass` 不再生成 `NOP`，`Compiler` 按 `optimize` 在 `-OO` 下省略模块/函数/类的文档字符串（不写 `__doc__`、不进常量表）；`test_compile` 56F/2E→48F/2E；切片 20（容器/迭代/序列协议回填）：`int.__hash__` 走原始值哈希（`int` 子类里的未绑定调用不再递归）、`defaultdict` 补 `copy`/`__copy__`/`__or__`/`__ror__` 并按 `type(self)(factory, items)` 保类型、`groupby` 按参考 `groupby_next`/`_grouper_next` 重写（首组不比较、键快照、`step` 先算键、恒等快路）、`itertools` 导出 `_grouper`/`_tee`/`_tee_dataobject` 且 `_tee` 可调用可复制可弱引用、`tee(tee)` 共享缓存，迭代器补恒等哈希；`test_defaultdict` 转 OK，`test_itertools` 8F/39E→7F/36E，`test_set` 的 4 个递归 error 变为 4 个 `hash_count` 断言失败（dict 缓存哈希复用、元组复用、弱引用释放均记为引用计数/存储同源偏差）；切片 21：`repeat`/`zip`/`filter`/`filterfalse`/`chain`/`map`/`starmap`/`islice`/`takewhile`/`dropwhile`/`cycle`/`compress` 十二个游标类型开放派生，`Itertools.Cursor` 补按需字典与 `SubclassValue` 读写、创建函数接 `PyType kind` 并用 `typed`/`reassignedTo` 改写类型，九个 `itertools` 类型补 `__new__` 行（`CursorNew`），`zip`/`map`/`filter` 的 `__new__` 改传子类，位置专用创建函数在子类写 `__init__` 时把关键字交给初始化器，`object.__init__` 对十二个游标不再拒绝已消费参数；`test_itertools` 7F/36E→7F/4E（32 个派生 error 清零，余 4 个 `sys.getsizeof` 与 7 个元组复用/弱引用释放具名偏差）；切片 22：`warn_explicit` 的源行回退只吞 `ImportError`（`get_source_line` 的语义），`bless_my_loader` 补上 `__spec__ is None and __name__ == '__main__'` 的早退与非字典入参的 `None`，脚本/REPL 的 `__main__` 不再为缺失的 `__spec__` 发 `DeprecationWarning`；`test_warnings` 6F→3F（余终结/`tracemalloc` 具名偏差）；切片 23（两处真挂起）：`PyStr` 构造时记下 UTF-16 偏移是否等于码点下标（无代理对），`charIndex`/`between` 走 O(1) 快路，`_parseparam` 的 `str.find`/`count`/切片不再 O(n²)，`test_email` 1809 例 14.5s 跑完（原 >900s 挂起）；`Fds.read` 消费后 `notifyAll`，解除「一次写 >64 KiB 时写者永不被唤醒」的管道死锁，`test_xpickle` 928 例 88s 跑完（原挂起）；新增 `docs/plan/m6-n-summary.md` 记录全批23 片与三个单点的收敛数；**M6-n 收口（2026-11-29，23 片）**：两簇已按 [M6-n 汇总](docs/plan/m6-n-summary.md) 收口，`test_email`/`test_xpickle` 由 timeout 转 FAILED（不再挂起），其剩余失败另立 **M6-o**，本轮不做 |
| M6-o | `test_email` / `test_xpickle` 的执行级余量（M6-n 收口时单独立批） | 两套先按失败类别归簇再切分切片；不改变本轮 M6-n 结论 | 无 | 已立批（2026-11-29），未排期，本轮不做 |
| M6-p | 执行级 timeout 簇（原 12 套）与 crash 簇（原 9 套）：先消解 240s 内不打印汇总的挂起/崩溃，再复核剩余簇的最后用例 | 已消解 7 套（timeout 4、crash 3）；其余按 `failure-clusters.md` §4/§5 给出现状；门禁全绿 | 无（纯 JVM） | 切片 1 完成（2026-11-29，timeout 4 套）：`test_pdb` 215 例 133F/6E/1S（112s，`sys.monitoring` 的 LINE 事件与回调异常上抛、空模块 line 0）；`test_exceptions` 113 例 33F/1E/13S（按帧计数执法 `setrecursionlimit` + 越界时 `RecursionError`，`co_linetable` 的参考紧凑表可解码）；`test_cmd_line_script` 49 例 27F（REPL 写 `>>>`/`... ` 到 stderr 并逐语句 flush）；`test_threading` 230 例 15F/11E/26S（公平 GIL、帧边界让出 + `deliverPending`、`sys._settraceallthreads`）。切片 2 完成（crash 3 套）：`test_code` 37 例 10F/143E/5S（`CodeType` 构造断言改 `ValueError`、紧凑 linetable 不再内部断言）；`test_pydoc` 121 例 23F/11E/8S（zipimporter 对 surrogateescape 路径报 `ZipImportError` 而非 `InvalidPathException`）；`test_symtable` 36 例全绿（`Symtable.build` 的 `ParseError` 转 `SyntaxError`）。台账 timeout 10→6、crash 9→6、FAILED 224→230、OK 120→121；`test_logging`（332s，SMTP 等 `LONG_TIMEOUT`）与 `test_zipfile64`（过 `MoreThan64kFiles`，停在 `testStored`）仍按 240s 口径记 timeout。切片 3 完成（network 簇 1 套）：`test_xmlrpc` 转 **OK**（94 例 27.8s）——`xmlrpc.client.Error` 的 `__str__ = object.__str__` 未被子类识别，`ProtocolError.__str__` 为空导致断言失败后连接不关；`PyBaseException.str()` 按 `object.__str__` 同一性回退 repr。台账改为 **OK 122 / timeout 5**。切片 4 完成（crash 2 套）：`test_resource` crash→**OK**（13 例 3S，`setrlimit`/`getrlimit` 改 `py2rlim_t` 与 `cInteger` 语义）；`test_unittest` crash→FAILED（952 例 19F/224E/4S，`PyProperty` 子类惰性属性表 + `return` 跨 `for`/`with` 的 `emitReturnUnwind` 按共享嵌套序号合并弹栈）；`test_coroutines` 的 `@types.coroutine` 关闭崩溃消解（`NativeCode.newCode` 保留 `.native_*` 隐藏槽），余下停在 `test_nested_comp` 内联 async 推导式。台账 **OK 123 / FAILED 231 / crash 4 / timeout 5**。切片 5 完成（OOM 簇 2 套）：`test_shutil`（225 例 8E/81S）与 `test_tarfile`（768 例 9F/1E/39S）转 FAILED——`LzmaModule` 的 `FORMAT_ALONE` 只校验 properties 字节，`tarfile.is_tarfile()` 把普通 tar 头读成 ~1 GiB 字典后直接分配；按 liblzma 规则校验字典长度（0/2 的幂/`0xFFFFFFFF`/1.5 GiB）后其余报格式错误。台账 **OK 123 / FAILED 233 / crash 2 / timeout 5**（余 `test_zipimport` 的大 ZIP 与 `test_coroutines` 内联 async 推导式） |
| M6-q | 引用计数缺口的资源侧：先普查依赖 refcount 的清理点，再用 phantom guard 兑现 socket/file 的 descriptor 关闭，并在无界等待前给一次收集 | `test_httpservers` 不再 timeout；`socketpair` 丢弃一端后对端读到 EOF；`detach`/`dup` 所有权转移安全；`test_socket`/`test_fileio`/`test_gc` 无回归 | 无（纯 JVM） | 切片 1 落地（2026-12-02）：新增 `Finalization`（phantom + reaper + 同步 drain + cancel），`_socket.socket`/`PyFileIO` 各自注册 guard 并在 `close`/`detach` 取消，`ThreadHandle.await`/`Lock.acquire` 无界等待超 20ms 且仍有 guard 时请求一次 `Finalization.collect()`（100ms 冷却）；`test_httpservers` timeout→FAILED（93 例 1E/4S，1E 为 `os.geteuid` 缺失），`test_socket` 749 例 8F/23E/505S、`test_fileio` 100 例 13F/4E/3S、`test_gc` 59 例 34F/7E/7S 均与本轮前相同；`__del__` 与缓冲写 flush 仍为具名余项（见 [m6-q-resource-release.md](docs/plan/m6-q-resource-release.md)）；切片 2（2026-12-02）：缓冲写状态拆进 `PendingWrite`，`PyBufferedReader` guard 先接管 raw guard、按 `flush_unlocked` 算术 flush、再关描述符（仅 `writable` 且 raw 为 `closefd=True` 的 `PyFileIO`）；二进制/文本/seek 改写/300 KiB/close/append 探针全部保留完整内容；复查 `os.open`（返回 int，非缺口）、`mmap`（无独立 fd）、`select`（Selector 每次调用即关）、`subprocess`（管道已被 `closefd=True` 的 `PyFileIO` guard 覆盖）、`ssl`（随 socket），weakref/asyncgen 仍需 Python 只能留在 `gc.collect()` drain |
| M6-r | 失败簇第二批：按 `failure-clusters.md` 的簇规模从大到小逐簇推进（第一批 M6-n 已收口第 1、2 簇） | 每簇以 `exec-census.md` 的块数收敛记账；只投入可修面，硬墙逐条具名；每片刷新台账 | 无（纯 JVM） | 切片 1 落地（2026-12-02，第 3 簇 codec 注册表与错误回调）：`codecs.lookup` 先问注册搜索函数、再落内置十七个，恢复 Python `CodecInfo` 身份与 `streamreader/streamwriter`；`register` 校验可调用、`unregister` 按同一性；`_codecs.encode/decode` 接关键字并允许任意对象；编码/解码两端真实调用注册 error handler（替换缓冲、位置回退、宽字符宽度校验、`__notes__`）；补 `pyexpat.ParserCreate(intern=...)`/`xmlparser.intern`、`MultibyteStreamReader.read(None)`、`\U` 越界校验。块数：`test_codecs` 317→71、`test_codeccallbacks` 92→39、`test_sax` 89→3、`test_pyexpat` 20→16，codec 其余套件合计 175→127；状态总数不变。切片 2（同簇收尾，2026-12-02）：`_testinternalcapi.EncodeLocaleEx/DecodeLocaleEx` 落地（`LocaleCodecTest` 8/8 绿）；逐 codec `_encode` 长度改为码点数；`str.encode`/`bytes.decode` 文本模型错误文案对齐参考；charmap 表的 U+FFFE 改走 error handler。`test_codecs` 71→37 块。切片 3（第 4 簇内部 API，2026-12-02）：补 `sys.getsizeof`、`sys.monitoring._all_events()` 与 `C_RETURN/C_RAISE` 校验、`_testinternalcapi` 的 `SPECIALIZATION_THRESHOLD`/`SHARED_KEYS_MAX_SIZE`/`reset_rare_event_counters`/`get_c_recursion_remaining`/`set_vectorcall_nop`/`get_object_dict_values`/`get_next_dict_keys_version`；`test_monitoring` 87→79 块、`test_opcache` 71→51 块。余量：C 调用返回插桩、`_testcapi`、`_interpreters`、真正 specialization。切片 4（第 3 簇 CJK 与 ISO-2022 收尾，2026-12-02）：用参考 3.14 生成全部 CJK 码表（`runtime/tools/gen_cjk_tables.py` 产出 `cjk-tables.txt.gz`），运行期以 `CjkTables` 表驱动替换 JDK Charset；补齐 `iso2022_jp_1/jp_2/jp_2004/jp_3/jp_ext` 的转义与 G2、`iso2022_kr` 的 G0/G1 指定与 ESC 扫描/错误跨度、stream reader 按码点切分、euc_kr 的 KS X 1001:1998 合成序列。`test_codecencodings_{iso2022,jp,cn,kr,hk,tw}`、`test_multibytecodec`、`test_codecmaps_{jp,cn,tw}` 全部转 OK（`test_codecmaps_kr/hk` 原已 OK）。余量（第 3 簇）：`test_codecs`/`test_codeccallbacks` 的 UnicodeError 构造接受 bytearray、落单代理项的 UCS-2 表示硬墙、部分 surrogatepass 语义。切片 5（第 5 簇数值/比较/哈希语义，2026-12-02）：复数槽按参考 `_Py_c_prod`/`_Py_c_quot`/`_Py_rc_quot` 与 `COMPLEX_BINOP` 门控重写，补 `complex.__format__`/`__complex__`、int/float/complex 子类转换与弃用告警、`int()` 旧式八进制与前缀下划线、`_Py_HashDouble` 的 NaN 走对象哈希、列表 EQ/NE 长度短路、`RichCompareBool` 同一性快路径、`object.__eq__` decline 与 `PyIntSubclass` 自定义 dunder 返回 NotImplemented 不回退 int 算术；`math` 补 `trunc/ceil/floor` 3.14 语义、`loghelper`、`ldexp` 饱和、`comb/perm/factorial` 的 C long 溢出、`pow/fmod/remainder` 的 NaN 传播；`_io.IncrementalNewlineDecoder` 可构造。`test_complex/operator/float/fractions/compare/numeric_tower/richcmp` 七套转 OK（`test_decimal`/`test_pow` 无回归）。余量具名硬墙：`test_int` 3F 为 `_pylong` mock 实现细节；`test_math` 52F 为 `fma`/`hypot` 精度、`sumprod` 扩展精度、`log2` 精确值、`nextafter(steps=)`、`mtestfile`；`test_hash` 10F/3E 为 siphash13 + `PYTHONHASHSEED` 与 datetime 字节哈希。切片 6（第 2 簇容器/迭代/序列协议，2026-12-02）：`time.strftime` 补 C99/BSD 指令（`%C/%F/%G/%g/%V/%D/%T/%R/%r/%k/%l`）与 `%Y` 四位补零，`time.tzset()` 按 `TZ` 切换 IANA 名称与 POSIX 规则串并同步 `timezone/altzone/daylight/tzname`（`test_datetime` 2311 块→17F，`-k strftime` 58 例全 OK）；另补 `islice` 耗尽释放源迭代器、`set`/`frozenset` 子类 `__slots__` reduce 状态、`_testinternalcapi.dict_getitem_knownhash`、元组 gh-139951 惰性跟踪，`test_shelve/defaultdict/iterlen/dictviews/contains/range/userdict` 转 OK。余量为具名硬墙：JVM tzdata 与系统 ZoneInfo 版本差（12）、`_datetime` 扩展模块卸载/子解释器（5）、`sys.getsizeof`/GC 计数/`__del__` 确定时点与元组分配复用（refcount 边界）。切片 7（第 1 簇编译期诊断/警告面，2026-12-02，检查点）：所有编译入口都跑 AST 预处理（普通 `compile()` 也折叠 `__debug__`/docstring/match 字面量/`%` 格式化），修 `format_spec` 裸 `Constant` 被当 `JoinedStr` 编译导致的宽度丢失；`single` 按 `single_compound_stmt NEWLINE` 收口（仅 EOF 伪造的空 NEWLINE 拒绝，真实换行/DEDENT 通过）；`~bool` 不折叠以保留 `DeprecationWarning`；补链式 yield、import 尾逗号、条件表达式缺 `else`、`for`/`with`/推导式非法目标、参数 `/` 与 vararg 默认值、字符串相邻文案；`optimize` 用 C int 转换；`SyntaxWarning` 去重与 `settrace(None)` 后重装计数。第 1 簇 14 套转 OK（`test_patma`/`test_source_encoding`/`test_grammar`/`test_type_comments`/`test_codeop`/`test_named_expressions`/`test_string_literals`/`test_flufl`/`test_bool`/`test_future_stmt`/`test_index`/`test_keywordonlyarg`/`test_utf8source`/`test_tstring`），余 `test_compile` 69→45、`test_syntax` 26→1、`test_warnings` 6→3、`test_positional_only_arg` 4→1、`test_eof` 3→1、`test_univnewlines` 1；门禁 759/575/632 全绿。切片 8（第 1 簇余量收尾，2026-12-02）：`test_eof` 1→OK、`test_univnewlines` 1→OK。词法侧按参考拆出「字符串 vs 行式」分词器：`compile()` 的字符串走 `tok_underflow_string`（EOF 不动游标），脚本文件走 file、`tokenize` 走 readline（都在 `start==NULL` 时把 `cur=inp=buf`），`tok_continuation_line` 在 EOF 处取 `cur=inp` 而非先前的 `end`；新增 `Tokenizer.lineInput` 并在 `SourceCompiler.compileFileBytes`/`PyRuntime.compileFileBytesUnit` 上把启动器脚本接到 file 语义，字符串 `compile()` 与差分语料不变。`test_eof` 6/6 绿。I/O 侧按参考 `_textiowrapper_tell` 的 snapshot 重写 `PyStream.tell`：记住上一块交给解码器的原始八位组数与该块文本，`tell` 用 `buffer.tell()-len(next_input)` 加「前 N 个字符的原始字节宽度」回放，`\r\n` 按两字节折成一个字符、跨块的 `\r` 宽度记 0；不再用「重新编码未读文本」相减（会每个 CRLF 少算一字节）。`test_univnewlines` 34/34 绿。`test_warnings` 余 3（finalization 与 tracemalloc 子进程 stderr 为空）落到具名硬墙：JVM 无引用计数、解释器退出不按参考时序调用 `__del__`/发未关闭文件 `ResourceWarning`。切片 9（数值面：`test_math`，2026-12-02）：`test_math` 由 52 块转 **OK**。`fma` 补参考的两条拒绝（`ValueError: invalid operation in fma`、`OverflowError: overflow in fma`）；`nextafter` 增加仅关键字 `steps`（无符号原始位逐位走）；`log2` 走精确 2 的幂与次正规分支；`hypot`/`dist` 换成参考 `vector_norm`（fma 的双长乘、双长求和、按 `DBL_MIN` 的次正规递归）；`fsum` 去掉 17 位舍入并补中间溢出；`sumprod` 用三长浮点累加器，且只在纯 float/int/bool 上快进、遇到任一非浮点伙伴即永久关闭浮点路径（参考的 `finalize_flt_path`）；`acosh`/`asinh` 用 `log1p` 稳定式，`atanh` 改 `0.5*(log1p(x)-log1p(-x))`（`2x/(1-x)` 在 x 逼近 -1 时会舍入成 -1 而给出 -inf）；`erf` 保留 `-0.0`，`gamma`/`lgamma` 逐行移植参考的 Lanczos（N=13、g=6.02468004077673、分子分母表、`m_sinpi` 的象限化简与 x<0 反射），`erfc` 沿用展开。`test_testfile`/`test_mtestfile` 全绿，`test_sumprod_stress` 通过；门禁 759/575/632 全绿。切片 10（`_pylong` 委派：`test_int`，2026-12-02）：`test_int` 由 3 块转 **OK**。按参考的 `WITH_PYLONG_MODULE` 三处委派落地：十进制字面量超过 6000 位走 `_pylong.int_from_string`；`long_to_decimal_string_internal` 的 30 位 digit 数超过 1000 走 `_pylong.int_to_decimal_string`（先按原限制检查位数，再校验返回值是 `str`）；`l_divmod` 在除数的 30 位 digit 数 > 300 且商与除数之差 > 150 时走 `_pylong.int_divmod`（校验二元组与两个 `int`，错误消息按参考的 `tuple of length 2 is required from int_divmod()` / `tuple of int is required from int_divmod()`）。三个 `PyLongModuleTests` 的 mock 替换因此都能看见实际调用；余 5 个 skip 是 `_testcapi`/`_decimal` 可选模块缺失，非缺陷。门禁 759/575/632 全绿。切片 11（哈希与随机化：`test_hash`，2026-12-02）：`test_hash` 转 **OK**。`PyHash` 落地参考的 SipHash13 与 24 字节 `_Py_HashSecret`：`PYTHONHASHSEED=0` 密钥全零且 `sys.flags.hash_randomization` 报 0，其余十进制种子走 `lcg_urandom` 的 `x*214013+2531011` 逐字节展开，未设或 `random` 取 24 字节系统随机；`str` 按 UCS-1/2/4 的内部字节哈希（不是 UTF-8），`bytes`/`memoryview` 按原字节，空串哈希为 0、SipHash 的 -1 让到 -2；`sys.hash_info` 改报 `siphash13`、`hash_bits=64`、`seed_bits=128`，`cutoff=0`。`date`/`datetime`/`time` 的哈希因此逐进程变化（`test_datetime_hash` 依赖这点）。已知偏差：非法 `PYTHONHASHSEED` 取值在参考里是启动期致命错误，这里回落为随机；`any`/`object` 的地址哈希仍是 JVM 身份哈希。门禁 759/575/632 全绿 |

### 7.1 M7 切片表（Python 类继承 Java 类 / 实现 Java 接口）

> 立项 2026-12-06。调研结论直接采用，不再重新调研；缺口与实测事实见
> [embedding-interop.md](docs/plan/embedding-interop.md) §6。
> `javainterop` 已支持包导入、类型包装、构造与方法重载、字段、异常映射、数组互操作、第三方
> jar 与 SAM lambda；缺口是 `Classes.java` 的 `canDeriveFrom()` 白名单缺 `PyJavaType`
> （约 304–315 行），因此 `class X(java.awt.Point)` 报
> `NotImplementedError: subclassing ... is not implemented`。

| 切片 | 目标 | 验收判据（可执行） | 状态 |
|---|---|---|---|
| J1（低） | `dict(java.util.Map)` 走映射协议；`ArrayList` 等 Java List 支持切片（对齐现有数组互操作语义）；补 `jarray` 兼容模块 | `dict(HashMap)` 得到与 Java `Map` 同键值的新 `dict`；`ArrayList()[1:4]` / `[::-1]` 读出同序复制且不改原表，写切片按既有数组语义拒绝；`from jarray import array, zeros` 能按类型码或 Java 类造数组并交给 Java 方法 | ✅ 完成（2026-12-06） |
| J2（中） | `JavaInterop.proxy` 从"仅接受 callable"扩展到"任意 PyInstance / 类字典"，支持多方法接口实现 | 一个 Python 实例（或方法字典）作为 Java 多方法接口参数时逐方法分派，缺方法仍报 `AbstractMethodError`；SAM lambda 路径不回归 | ✅ 完成（2026-12-06） |
| J3（高） | Python 类继承 Java 类：运行期生成子类字节码（不引入 ASM/ByteBuddy，直接写 class 文件并经 `MethodHandles.Lookup#defineClass` 定义），把 Python 方法槽接到 Java 虚分派 | ✅ 最小可用版完成（2026-12-07）：非抽象/抽象类与接口、构造器桥接、override/虚分派/重载、Object 契约与身份、字段访问与异常/构造期虚调用、方法级 `super()` 直达 Java 非虚实现、同包包级私有类均覆盖；更远语义边界留待后续 | ✅ J3-1~J3-7 |
| J4（低中） | 基于 `PythonInterpreter` 实现 JSR-223 `ScriptEngineFactory` | `ScriptEngineManager` 能按名字发现引擎；`eval`/`put`/`get`/`createBindings` 与 Python 命名空间互通；`getFactory()` 元数据自洽 | ✅ 完成（2026-12-06） |
| J5（不做） | 泛型推断 | 运行期擦除，收益不抵成本；明确不做 | ⬜ 不做 |

> **运行时补记（2026-11-25）**：M6-e 切片 3 之后收掉四处运行时小缺口——`_socket` datagram
> `recvfrom` 的双次 `receive`（第二次常为 null，`recvFrom` 取地址时 NPE，整条 `test_events` 因此跑不完）、
> macOS `_scproxy`（`urllib.request` 一导入就要它，缺它时 `test_hashlib` 的 8 个上游向量下载全失败）、
> `typing` 的按需导入（`class C[T]` 在 `-S` 下不再要求预先 `import typing`）、类体内私有类型参数名的
> mangle（`def g[__T]` 的 `no slot`）。逐项根因、实测与余项见
> [PLAN-progress.md](PLAN-progress.md)「运行时收尾」一节；`test_events` 整模块与 `test_hashlib` 余项的
> 结构性阻塞记入 [hard-walls-and-deviations.md](docs/plan/hard-walls-and-deviations.md) §3.3／§3.4。

**M6 与 M5 的依赖**：M6 的实现（JVM 侧）**不依赖** M5.1；唯一的实现级依赖是
`compile()`／`_ast`／`_symtable` 面——Stage A 下由 `python3.14` 兑现，纯 JVM 下必须由 M5.1 兑现。
验收分两种口径：Stage A 口径可独立收口；**纯 JVM 口径需要 M5.1 + M5.2**。
所以 M6 可以在 Stage A 下推进并记账，但「真正完成」按纯 JVM 口径计，不能把 Stage A 的绿灯
当成无 CPython 依赖。纯 Python 包装模块（`csv`、`json`、`xml.etree`、`sqlite3`→zxJDBC）
同样需要 M5.2 把 `Lib/` 装进发行版。


## 8. 明确不做

Python 子类化 Java / JavaAdapter、`.class` 导出（D3 后置）；CPython C-API 扩展模块兼容（numpy 等）；
`_ctypes`；`_tkinter`；`nt`/`msvcrt`/`_winapi`/`_overlapped`/`winsound`/`_wmi`；`_interpreters`/
`_interpchannels`/`_remote_debugging`；`readline`/`_curses`/`syslog` 视平台按需（`termios` 已于切片 71 落地，见 [m5-legacy-slices.md](docs/plan/m5-legacy-slices.md)）；
`_pickle.PickleBuffer`（切片 64 具名：缺这个 C 模块 API，`pickle.PickleBuffer` 因此不存在）。

`_sqlite3`／`sqlite3` **不做**：用户已定路线（切片 66）改为 Jython 2 的 `zxJDBC`——JDBC 之上
的 DB-API 2.0，驱动 jar 由用户放进运行时 Classpath，不做 SQL 方言适配。盘点见
`docs/sqlite3-inventory.md`，实现与实测见 [m5-legacy-slices.md](docs/plan/m5-legacy-slices.md)
（切片 65–67）；不写 `_sqlite3`，也不内置任何驱动或假对象。

三处 JVM 结构性硬墙，不造值、不垫常量：**`sys.getrefcount`**（JVM 无引用计数；最终形态见 §6 第 1 条
与 hard-walls 第 1 条——只对长生对象回 3.14 的哨兵 `3 << 30`，其余对象明确拒绝；`test_memoryview`
的 20 例引用计数断言如实留 err，`test_generators.FinalizationTest.test_refcycle` 同理）；
**weakref 回调时刻**（`WeakReference`
的回收时机由 GC 决定，`del` 后回调无法保证触发；`test_memoryview` 6 例留 err）；**引用计数驱动的
导出拒绝**（`memoryview` 的导出数由自己维护，能对齐 `BufferError` 的句子，但没有“多少个引用”可读）。

## 9. 风险登记册（前 5）

| 风险 | 影响 | 缓解 |
|---|---|---|
| 生成器/协程在 JVM 上的帧堆管理（每帧独立栈、`send`/`throw`/挂起恢复） | M3/M6-a 最大不确定项 | 部分解除（M3 切片 10）：帧是堆对象且**不在**解释器栈上，挂起/恢复只靠 `park`/`unpark` 两个指针，`send`/`throw`/`close` 全量对齐 CPython 实测；剩下的是「一步仍是一次 Java 调用」，嵌套生成器深度受 JVM 栈约束（已具名偏差）。协程/异步生成器按 `co_flags` 具名拒绝，属 M6-a |
| `re` 语义差异（3.11 起纯 Python `sre_compile` 回退已删除） | 大量 stdlib/第三方依赖 `re` | 采 D4 式"Java 正则 + 差异清单 + `*_jy.py` 覆盖 `re.py`"；差异用例入回归 |
| `.pyc` 非稳定 ABI，Stage A 锁 3.14.x | 升级 CPython 即破 | D2 接口隔离；读取器内做 `magic`/`marshal` 版本校验并给出明确错误 |
| Java `Character`/`Normalizer` 与 CPython Unicode 版本漂移 | `str.upper/casefold`、`unicodedata` 表差异 | 引入 ICU4J 对齐 Unicode 版本，并固定版本表；差异入 `test_string`/`test_unicode_file_functions` |
| JPMS 强封装下的 Java 内省（`setAccessible`、`Add-Opens`） | 内省与 `@Exposed` 在 21+ 上受限 | 2.7 已有应对（manifest `Add-Opens`、`isAccessibleClass`）；优先 `MethodHandles.Lookup` 私有访问而非 `setAccessible` |
| **参考后端与 vendored 测试树版本漂移**（M0 实证） | `refs/cpython` 的 `3.14` 分支是 3.14.9+ 开发尖，其 `test.support` 调用 3.14.8 二进制不存在的 `_testlimitedcapi` 符号 → harness 报成运行时 CRASH 而非版本错误 | `:harness:syncCpythonTests` 默认从**被测解释器自身**的 `Lib/test` 取样（1661 文件），从根上消除漂移；仅当刻意对齐固定源码树时用 `-Pjython3.cpythonTestDir=` 覆盖 |

## 10. 仓库骨架（M0 建立）

```
jython3/
  settings.gradle            # 下列模块
  runtime/                   # org.python.core — py3 对象模型、槽位、帧、异常（不含任何 CPython 字节码细节）
  front-cpython314/          # Stage A：marshal v5 读取 + CPython wordcode 解释；D2 接口实现
  javainterop/               # PyJavaType / ReflectedArgs / PyArray / packagecache / expose
  embedding/                 # PythonInterpreter、RegistryKey/Options、jy3 CLI、REPL
  stdlib/                    # CPythonLib.includes、*_jy.py 覆盖、装配产物
  tests/java/                # JUnit 5
  tests/harness/             # regrtest 双向意外清单
  lib-python/3.14/           # 从 CPython 3.14 引入的回归测试
  refs/                      # 参考克隆（jython main / jython-2.7 / jython3-py3k / cpython 3.14），不参与构建
  tutorial/                  # 使用者教程（运行、语言面、双向互操作、嵌入）
  docs/assessment.md         # 整体评估：可用面、待办排期、分口径完成度
```

## 11. 推进节奏

每个里程碑结束时：更新本文件里程碑总表的「当前状态 / 切片计数」列 → 记录新的预期失败清单基线
→ 不跨里程碑并行开新面。M1+M2 期间**先立测试再写实现**，因为 MVP 的四条能力都可表达为可执行 demo。

进度怎么记：
- **总表只写进度**：状态标记（✅/🟡）、已完成切片的编号区间、最近一条的日期与主题、指向明细的链接，
  再加「剩余」那一段；逐条的详细描述不放进来。
- **明细写进 [PLAN-progress.md](PLAN-progress.md)**，一行一条，列为
  `里程碑 | 条目 | 主题 | 日期 | 落地与度量 | 已知偏差`；新条目在表尾追加一行，偏差一栏保留
  「（均已在代码或此处具名）：」这类引导句，作废的旧条目在栏内以 **已作废** 起头补一句由哪一片落地。
- **一格长到约 2k 字符（一屏）就拆**：把逐片描述移进明细表，格子只留进度索引，不继续往格子里加，
  也不让同一段文案在两处重复。
- **三处各写各的粒度**：本文件顶部状态行给当前段落，§4 给切片计数与最近实测，总表只报进度；
  推进一个切片就是把这三处各加一笔。长文专题放 `docs/plan/`，逐片日志放 `PLAN-progress.md`。
- 表格是一行一格的长文本：竖线一律写成 `\|`，段内不换行，否则格子会被切开。

## 12. 文档地图（原章节 → 新位置）

| 原 `PLAN.md` 章节 | 新位置 |
|---|---|
| §3 里程碑表的 M0/M1/M3/M4 行 | [docs/plan/m0-m4-history.md](docs/plan/m0-m4-history.md) §1 |
| §3 里程碑表的 M2 行 | [docs/plan/embedding-interop.md](docs/plan/embedding-interop.md) §1 |
| §3 里程碑表的 M5 行 | [docs/plan/m5-legacy-slices.md](docs/plan/m5-legacy-slices.md) §1 |
| §3 里程碑表的 M6-a 行 | [docs/plan/extension-batches.md](docs/plan/extension-batches.md) §1 |
| §3 里程碑表之后的切片 39–46 补记 | [docs/plan/m5-legacy-slices.md](docs/plan/m5-legacy-slices.md) §2 |
| §3.1 里程碑进度明细 | [docs/plan/m0-m4-history.md](docs/plan/m0-m4-history.md) §2 |
| §3.2 M6-a 七判据终值 | [docs/plan/extension-batches.md](docs/plan/extension-batches.md) §2 |
| §3.2.1 硬墙总清单 | [docs/plan/hard-walls-and-deviations.md](docs/plan/hard-walls-and-deviations.md) §1 |
| §3.3 下一批候选切片 | [docs/plan/m5-legacy-slices.md](docs/plan/m5-legacy-slices.md) §3 |
| §3.4–§3.36（切片 47–80 明细） | [docs/plan/m5-legacy-slices.md](docs/plan/m5-legacy-slices.md) §4 |
| §7.1 M7 切片表 | [docs/plan/embedding-interop.md](docs/plan/embedding-interop.md) §6 |
| 原文件顶部状态行（逐片摘要） | [PLAN-progress.md](PLAN-progress.md) 末尾「原 PLAN.md 状态行」 |

## 13. 待办与未来工作（backlog，暂不排期）

本节的条目是实验或研究项，不并入当前里程碑，也不承诺语义；只有实测给出结论后才决定是否立项。

| 编号 | 实验项 | 要点 | 风险 / 不做承诺 |
|---|---|---|---|
| D1 | `__del__` via Jython2-style FinalizeTrigger（实验完成，保留实现） | 已实现 `FinalizeTrigger`：类型声明了 `__del__` 的 `PyInstance` 挂一个触发器（值与触发器互持），JVM `finalize()` 拿回对象本体后调用 `__del__`，异常经 `sys.unraisablehook` 按 `Exception ignored while calling deallocator …` 报告；`gc.collect()` 在 `System.gc()` 后释放解释器锁做 ≤25ms best-effort 等待，从终结线程重入的 `gc.collect()` 只再请求 JVM 收集、不重放 weakref／资源 drain。实测（`jy3 -m test.*`，连跑 3 次稳定）：`test_gc` 33F/7E/7S→30F/7E/7S（3 例转绿），`test_exceptions` 3F/1E/13S→2F/0E/13S（2 例转绿），`test_generators` 4F/2E/1S 与 `test_asyncgen` 5F 不变；无新增 F/E。转不动：generator／async generator 的 finalizer（不是 `PyInstance`）、shutdown 时仍可达对象的 `__del__`、以及依赖 `gc.collect()` 返回值或 `gc.get_objects` 的 `test_gc` 例。`--finalization=disabled` 下 0.7s 返回、不挂起 | JVM finalization 自 JDK 18（JEP 421）起标记待移除，终结时机不受控；值创建后再改类上的 `__del__` 不会给旧值补触发器；仍不承诺 CPython 引用计数级的确定性，也不改变硬墙第 2 条的结论 |
