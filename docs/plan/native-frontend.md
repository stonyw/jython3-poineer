# 原生前端（M5 总目标）与 M5.1–M5.3

> 新增于 2026-11-17。**M5 的目标不变：从 CPython 前端切换到原生前端**；Stage A（`python3.14` 子进程
> 编译 + JVM 解释）只是过渡态，不是终点。
> M5 历史切片 1–80 的长文原文在 [m5-legacy-slices.md](m5-legacy-slices.md)，编号不回改。

## 1. 现状（2026-11-17 核实，只读）

- 编译前端唯一实现是 Stage A：`front-cpython314/Cpython314Compiler` 每次 `compile`／`parse`／
  `symtable` 都 `ProcessBuilder("python3.14", "-I", "-S", "-c", DRIVER, ...)`，子进程 `marshal.dumps`
  写 stdout，Java 侧 `MarshalReader` 解码。
- `runtime` 不依赖 `front`（D2）：`SourceCompiler` 是接口，由 embedding 层注入
  （`PyRuntime.setSourceCompiler` / `setCodeCacheFormat`）。
- 离线实测：PATH 上没有 `python3.14` 且未设 `JY3_REF_PYTHON` 时，`jy3 -V` 正常，
  `jy3 -c "print(1+1)"` 失败、exit 70，消息为
  `jy3: cannot run 'python3.14' as the Stage A compiler: ...`。
- 安装目录 `embedding/build/install/jy3/` 只有 `bin/` 与 `lib/` 下 4 个 jar，**不带标准库**；
  即使有 `python3.14`，清空 `PYTHONPATH` 后 `import os` 仍是
  `ModuleNotFoundError: No module named 'os'`（`posix` 是 JVM 内建，不受影响）。
- 预编译的自有 `JY3C` 缓存可以离线导入（`PySourcelessFileLoader` + `readCachePayload`），但发行版
  不附带缓存，`py_compile` 本身又要 Stage A，且 CLI 没有「只导入缓存」的入口。

## 2. 四条拦路问题与归属

| # | 拦路问题 | 事实 | 归属 |
|---|---|---|---|
| 1 | **无 Java 前端** | 没有 pegen4j、没有 3.12+ tokenizer 移植、没有 `NativeCode`；`SourceCompiler` 只有 `Cpython314Compiler` 一个实现 | M5.1 |
| 2 | **无标准库分发** | 安装产物只有 4 个 jar；纯 Python 标准库靠外部 `PYTHONPATH` | M5.2 |
| 3 | **嵌入层无法注入编译器** | `PythonInterpreter` 构造函数硬编码 `PyRuntime.setSourceCompiler(Cpython314Compiler.COMPILER)`；`jy3` 同样。D2 的注入点存在，但默认不可换 | M5.3 |
| 4 | **CLI 无离线／classpath 入口** | `jy3` 没有 `-cp`／classpath 解析；第三方 jar 只能靠 JVM 侧 classpath；离线运行没有「只读缓存」的启动路径 | M5.3 |

## 3. 拆分与编号

采用 **M5.1 / M5.2 / M5.3** 三个十进制子里程碑，**不新开 M7**。

- 理由一：M5 的目标不变，子编号直接表达「同属 M5」，不制造新的顶层里程碑。
- 理由二：`M6-a` 的字母后缀语义是「M6 的第 a 批」，与 `M5.x` 的「M5 的第 x 个阶段」不冲突；
  两者都只在各自父里程碑内解释。
- 理由三：若改用 M7/M8/M9，阅读顺序会变成 M5 → M6 → M7，而 M7 又必须先于 M6 的「纯 JVM 完成」，
  编号与依赖倒挂。
- 切片编号：每个子里程碑**各自从 1 起**，写作「M5.1 切片 N」。M5 历史切片 1–80 保留原编号，
  只作为历史引用。

## 4. M5.1 原生编译器核心

**目标**：tokenizer + pegen4j + AST + symtable + 自有 code object（`NativeCode`），让 JVM 自己把
源码编译成 `PyCode`，不再启动 `python3.14`。

**验收判据（可执行）**：

1. **离线算术**：`command -v python3.14` 为空、`JY3_REF_PYTHON` 未设时，
   `jy3 -c "print(1+1)"` 输出 `2`、exit 0。
2. **离线脚本**：同一条件下 `jy3 script.py` 的 stdout／stderr／exit 与参考 3.14 逐字节相同
   （`m1/corpus` 10 个 + `m5/corpus` 现有全部语料）。
3. **离线 REPL**：同一条件下无参数启动，能执行表达式、`def`、`class`、`with`、生成器与多行块；
   `-i` 在脚本结束后进入。
4. **离线 import**：同一条件下 `import os, json, pathlib, dataclasses, asyncio` 成功，且模块顶层的
   class、decorator、推导式、生成器都能执行。
5. **语法错误一致**：至少 20 条固定语料，异常类型、文件名、行号、列号（caret 位置）、消息文本与
   参考逐字节一致；覆盖缩进错、未闭合括号、无效语法、`SyntaxWarning` 四类。
6. **`compile` 面**：`compile()`／`eval()`／`exec()`／`-m` 在无 `python3.14` 时同样成立。
7. **缓存**：自有 `JY3C` 格式由 M5.1 自己产出并可读回；运行时不保留任何 `marshal` 读取路径。

**切片起点**：M5.1 切片 1 = tokenizer 移植（3.12+）。其后建议顺序：
切片 2 pegen 生成器读 `Grammar/python.gram` 产出 Java 解析器；切片 3 AST 与 `ast` 模块接缝；
切片 4 symtable；切片 5 code object / `NativeCode`；切片 6 解释器接缝（`PyCode` 接口）；
切片 7 语法错误消息对齐；切片 8 `compile()`/`eval()`/`exec()`；切片 9 缓存格式；切片 10 `-m`/REPL 收口。

## 5. M5.2 标准库分发与引导

**目标**：把 CPython 3.14 `Lib/` 的纯 Python 部分（187/297）随发行版装配，按 D5 的
`CPythonLib.includes` + 「自有 `Lib/` 永远覆盖同名文件」+ `*_jy.py` 约定分发。

**验收判据（可执行）**：

1. 安装产物包含 `Lib/`（或等价 `lib/python3.14/`），含 187 个纯 Python 模块；不依赖外部 `PYTHONPATH`。
2. 清空 `PYTHONPATH`、PATH 无 `python3.14` 时，`jy3 -c "import os, json, pathlib, dataclasses, asyncio"`
   成功。
3. `sys.prefix`／`sys.base_prefix`／`sys.path`／`PYTHONHOME` 在「安装布局」与「源码树布局」两种情形
   下与参考一致。
4. `site` 可导入且 `site.main()` 幂等；`ensurepip.version()` 能从自带资源读出。
5. `-S`／`-E`／`-I` 的隔离语义成立。
6. 替换/升级 `Lib/` 不需要重建 jar。

**切片起点**：M5.2 切片 1 = 安装布局与 `sys.prefix`/`sys.path` 真值。M5.2 可与 M5.1 并行，
因为分发本身不依赖新编译器。

## 6. M5.3 嵌入与 CLI 收口

**目标**：默认装配原生编译器，补齐离线入口与 classpath 入口，让 Stage A 退回为显式调试开关。

**验收判据（可执行）**：

1. `PythonInterpreter` 与 `jy3` 默认装配原生编译器，不再硬编码 `Cpython314Compiler`；
   `PyRuntime.setSourceCompiler` 仍可覆盖（D2 不变）。
2. 无 `python3.14` 时 `PythonInterpreter().exec(...)`、`eval(...)`、`invoke(...)` 成功。
3. 无 `python3.14` 时 `jy3` 能直接导入 `.py` 源码（不要求预编译）、能跑 `-m`、能跑 REPL。
4. `jy3` 提供 `-cp/--class-path`（或等价环境变量）并能加载第三方 jar 中的类。
5. `CompilerUnavailable` 只在显式选择 Stage A 且解释器缺席时出现；默认路径不再可能抛出。
6. 默认运行路径不再需要 `front-cpython314`（它退化为可选回退模块）。

**切片起点**：M5.3 切片 1 = 编译器装配点改为「按可用性选择」。依赖 M5.1 可编译、M5.2 可导入。

## 7. 建议顺序

1. **M5.1 先做最小闭环**：tokenizer → grammar → code object → 解释器，门是判据 1、2、4。
2. **M5.2 并行**：分发与 `sys.prefix` 不依赖新编译器，越早做越能暴露「模块在、依赖缺失」的真实缺口。
3. **M5.1 收尾**：判据 5、6、7（错误消息、`compile` 面、缓存）。
4. **M5.3 最后**：切默认编译器、补 `-cp`、移除离线对 `python3.14` 的依赖。
5. M6 各批次可在 Stage A 下继续推进；「纯 JVM 完成」按 M5.1 + M5.2 的口径记账。
