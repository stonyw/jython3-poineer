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

**切片起点**：M5.1 切片 1 = tokenizer 移植（按 3.14 词法规则，已落地，见 §4.1）；切片 2 =
PEG 解析器 + 3.14 grammar + AST（手写转写，见 §4.2）。其后建议顺序：切片 3 AST 与 `ast` 模块接缝；
切片 4 symtable；切片 5 code object / `NativeCode`；切片 6 解释器接缝（`PyCode` 接口）；
切片 7 语法错误消息对齐；切片 8 `compile()`/`eval()`/`exec()`（拆为 8a 编译面 / 8b 树面）；
切片 9 缓存格式；切片 10 `-m`/REPL 收口。
其中切片 5 因工作量拆为 **5a/5b/5c**，拆分点见 §4.5。

### 4.1 切片 1：Java 侧 Python 3.14 tokenizer（2026-11-18，已完成）

**范围**：新模块 `front-native314`（`java-library`，Java 21；不依赖 `:runtime`，也不依赖
`:front-cpython314`），包 `org.python.front.native314`。独立入口
`TokenizerMain <file.py>` 打印 JSON Lines token 流；**不接管默认执行路径**——Stage A 与
`jy3` 默认编译链未改一行，`runtime` 对 `front` 的 D2 约束不变。

**判据**（可执行）：

1. `front-native314` 进入 Gradle 构建，`./gradlew check` 会运行其
   `TokenizerDifferentialTest`（31 个动态用例，按语料文件分组）。2026-11-18 实测：
   `env -u PYTHONPATH ./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` →
   `BUILD SUCCESSFUL`（30 actionable tasks），`TokenizerDifferentialTest` 31/31 通过。
2. 对拍语料 **31 份**（ok 14 / err 17；共 232 行源码、1558 条 JSONL 记录），与 `python3.14`
   3.14.10 的 `tokenize.tokenize` 输出逐字节相同：token 类型名、原文、`start`/`end` 行列、
   `line`；错误批还比异常类型、消息、`row`/`offset`/`text`。
3. 覆盖范围：编码声明与 BOM、CRLF、无尾换行、Tab/form feed 缩进、行连接、全部字符串前缀与
   引号形式、raw、f-string/t-string 的 `FSTRING_START`/`MIDDLE`/`END`（PEP 701 嵌套、同引号
   复用、跨行表达式、表达式内注释、debug `=`、嵌套 format spec）、各进制整数与下划线、
   浮点/虚数、全部运算符（含 `@`、`:=`、`->`、`**=`、`//=`、`@=`、`<>` 拆分）、注释与
   `NL`/`NEWLINE` 区分、软关键字（token 层为 NAME）、`ENCODING` 首行。错误批覆盖：未终止
   单/三引号、缩进不匹配、Tab/空格混用、过深缩进、多行语句 EOF、行连接非法、非可打印字符、
   f-string 单 `}`/缺 `}`/未终止/括号不匹配、未知编码、BOM 与编码冲突、非法 UTF-8、NUL、
   超深括号。

**语料位置**：`front-native314/src/test/resources/corpus/{ok,err}/*.py`；参考输出在
`expected/{ok,err}/*.jsonl`，由 `front-native314/tools/generate_expected.py`（python3.14，
`tokenize.tokenize`；extra_tokens=True、report_warnings=1、type_comments=0）生成，
`--check` 可验证未漂移。

**已具名分歧**（均不在上述语料内，属边界）：

- **字符集名解析**：`SourceEncoding.charsetFor` 是「常见别名表 + `Charset.forName` 兜底」，
  不是 CPython 的完整 `codecs` 注册表。Java 会接受 Python 不认的名字（如 `x-IBM934`，
  只要 JDK 有），也会拒绝 Python 认、JDK 无的名字（如 `cp65001`、`mbcs`）。对拍语料只用了
  utf-8（含 BOM）与 latin-1。
- **解码粒度**：Java 整块缓冲一次解码（`errors=replace`），CPython 的 readline 路径逐行解码；
  对无状态编码等价，对有状态编码（如 utf-16）可能不同。
- **可打印判定**：`isPrintable` 用 JDK 的 `Character.getType`，其 Unicode 版本与 CPython 3.14
  内嵌版本可能不同，极少数码点的判定会分叉。
- **入口差异**：`tokenize(String)`（对应 `generate_tokens`）与 `tokenize(byte[])` 对 NUL 的
  错误类型/位置本就不同，Java 两条入口保留该差异；对拍只覆盖字节入口（`tokenize()` 对应面）。
- **`SyntaxWarning`**：不建模（如无效转义）。它不影响 token 流，参考侧由 `warnings` 发出。

**按参考实际输出对齐的 3.14.10 怪异行为**（已记录，不视为分歧）：

- extra_tokens 模式下非法字符（`$`、`` ` ``、`?`）不报错而是按 OP 输出；`verify_identifier`
  被跳过，非 ASCII 一律按标识符字符处理（`é`、`¾`、emoji 都是 NAME）。
- `<>` 因 `barry_as_bdfl=False` 拆成 `<` 与 `>` 两个 OP。
- plain `SyntaxError` 在 `tokenize()` 里转成 `TokenError`，只保留 `(lineno, offset)`，`text`
  为 None；三引号未终止的消息被 `_transform_msg` **整体**替换为 `EOF in multi-line string`
  （丢掉 `(detected at line N)`）。
- f-string 表达式内与起始 `{` 不匹配的闭括号（`f"{)}"`、`f"{(})"`）在 extra_tokens 下仍报
  `<prefix>-string: unmatched ')'`：`refs` 的源码里该检查带 `!tok_extra_tokens` 守卫，但
  3.14.10 实测会触发，按实测对齐。

**下一片（pegen）接口边界**：

- `Token(type, string, startRow, startCol, endRow, endCol, line)` 是 record；`type` 用
  `Tokens` 的 CPython 编号，`OP` 已归一（7..54 → OP），`FSTRING_*`/`TSTRING_*` 保持独立，
  `SOFT_KEYWORD` 不产出（软关键字仍是 NAME，与 pegen 的 `_PyPegen_soft_keyword_type` 对齐）。
- 字节入口返回含 `ENCODING` 首 token 的完整列表；失败时 `TokenizerException.tokens()` 给出
  已产出的前缀，`kind()`/`row()`/`offset()`/`text()` 保留 Python 侧可见信息。
- pegen 可直接按 `type` 分派、按 `string` 取原文、按位置建 AST，不需要再碰缓冲、缩进或
  f-string 模式栈；`Tokenizer` 无全局状态，可并发调用。

### 4.2 切片 2：PEG 解析器 + 3.14 grammar + AST（2026-11-19，已完成）

**范围**：仍在 `front-native314`，包 `org.python.front.native314`。新增
`Peg`（引擎）/`Parser`（语句与模块）/`ParserExpr`（表达式、字面量、目标、模式、类型参数）/
`Ast`/`Literal`/`ParseError`，独立入口 `ParserMain <file.py>` 输出**单行 JSON**
（成功 `{"dump": ast.dump(tree, include_attributes=True)}`，失败
`{"error": {type, message, lineno, offset, end_lineno, end_offset, text}}`）。
不调用 `python3.14` 子进程；`runtime` 的 `SourceCompiler` 契约一行未改，仍不接管默认执行链。

**grammar 落地方式：手写转写 `Grammar/python.gram`**（选项二选一后定稿）：

- 理由：`python.gram` 的语句/表达式规则里大量 action 是 `_PyPegen_*`/`_PyAST_*` 调用（拼接字符串、
  构造 arguments、断言上下文、错误恢复），写一个生成器必须把这套 C 语义一起翻译；生成出来的
  Java 也不便单步调试。手写后每条规则可保留原名与注释，`grep` 规则名即可定位，回溯点与 memo
  键显式可见。
- 维护代价：CPython 改动 `python.gram` 时需要手工同步；本切片通过「规则名一一对应 + 差分语料齐平」
  控制风险。若后续 3.15 grammar 变动较大，再评估“加载 `.gram` 后编译”的路线，届时现有
  `Peg` 引擎与 AST 层可原样复用。

**引擎语义**（对照 `refs/cpython/Parser/pegen.c` 与生成的 C 解析器）：

- 有序选择 + 完整回溯：失败抛 `Fail` 并复位 `pos`；packrat memo 以 `(ruleId, pos)` 缓存成功值与
  失败。
- 直接左递归：规则入口检测「同规则同位置正在解析」→ 直接失败，外层再以循环改写（`sum`/`term`/
  `shift`/`primary`/`t_primary` 等），与 pegen 生成器的左结合结果一致。
- `furthest` 记录访问过的最大 token 下标，对应 pegen 的 `fill-1`，用于第一遍错误定位。
- `initialize_token` 等价物：硬关键字映射为 `KEYWORD_BASE` 之后的伪类型；软关键字（`match`/
  `case`/`type`/`_`）保持 NAME，由文本匹配。

**AST 对齐 `_ast`（3.14）**：

- 节点与字段均按 `_ast` 定义；`PEP 695` 的 `TypeAlias`/`TypeVar`/`ParamSpec`/`TypeVarTuple`、
  `PEP 634` 的 `Match*` 家族、`PEP 701` 的 `JoinedStr`/`FormattedValue`、3.14 的
  `TemplateStr`/`Interpolation` 全部构造。
- 位置：`lineno`/`col_offset`/`end_lineno`/`end_col_offset`；**`col_offset` 是 UTF-8 字节列**
  （`Ast` 内部统一用 byte 列，语料里用 `é`/`变量` 验证）。
- 复合语句/表达式的结束位置 = 最后一个非 `NEWLINE`/`INDENT`/`DEDENT`/`ENDMARKER` token
  （`_PyPegen_get_last_nonnwhitespace_token`）。
- `ast.dump(show_empty=False)` 语义：None 可选字段与空 list 省略；`Constant.value` 与
  `MatchSingleton.value` 的 `None` 必打印；`match_case`/`arguments`/`withitem`/`comprehension`
  无属性。
- f-string/t-string 专项：
  - `JoinedStr`/`TemplateStr` 取 `FSTRING_START`..`FSTRING_END` 全跨度，`FormattedValue`/
    `Interpolation` 取 `{`..`}`。
  - **middle 常量的结束列取「下一个 token 的起点」**：C lexer 在 `{{`/`}}` 转义后报告的
    `end_col_offset` 是吃掉两个花括号后的位置，而 `tokenize.py`（切片 1 的口径）停在第二个
    符号之前；解析器按 C 语义修正，不改 tokenizer。
  - `strings` 规则对任何含 f/t-string 的序列（即使单段）走拼接：展开嵌套 `JoinedStr`、丢弃空
    常量、**合并相邻常量**（首起末止、`kind` 取首），因此 `f"a{x=}"` 得到
    `Constant('ax=')`。
  - debug `=`：默认 `conversion='r'` 仅在**没有** format spec 时生效；debug 常量跨度为
    `{`+1 至 `!`/`:`/`}` 起始列。
  - t-string 的 `Interpolation.str` 是 `{` 与 `!`/`:`/`}` 之间的原文，debug 形态按
    `_strip_interpolation_debug_expr` 去掉 `=` 及其后的空白（保留 `=` 前的空白）。
  - t-string 的 format spec 内嵌套字段按 grammar 走 `tstring_format_spec_replacement_field`，
    产出 `FormattedValue` 而不是 `Interpolation`。

**错误产出**（第一遍 + tokenizer 映射；第二遍见“具名分歧”）：

- 解析失败时取 `furthest` token：普通情况报 `SyntaxError: invalid syntax`，`offset` 用**字符**
  列（`_PyPegen_byte_offset_to_character_offset`，与 AST 的字节列不同）；`INDENT` →
  `IndentationError: unexpected indent`（`offset` = 缩进宽度，`end_offset=-1`）；`DEDENT` →
  `IndentationError: unexpected unindent`（`offset=0`，`end_offset=-1`）。
- tokenizer 异常先于解析：`INDENTATION_ERROR` → `IndentationError`（保留行/列），
  `TAB_ERROR` → `TabError`（`offset=1`/`end_offset=0`），其余 `TOKEN_ERROR` → `SyntaxError`。
- `text` 统一为出错行 + `\n`（源码无尾换行也一样）；`filename` 固定 `"<unknown>"`
  （`ast.parse` 默认）。

**判据**（可执行）：

1. `env -u PYTHONPATH ./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` →
   `BUILD SUCCESSFUL`；`ParserDifferentialTest` 28/28（ok 11 + err 17）通过。
2. 正向语料 **11 份 414 行**：逐份与 `python3.14` 的
   `ast.dump(ast.parse(src), include_attributes=True)` **逐字节相同**（单行 JSON）。
3. 错误语料 **17 份 28 行**：`type`/`msg`/`lineno`/`offset`/`end_lineno`/`end_offset`/`text`
   七项逐项相同。
4. 参考输出由 `front-native314/tools/generate_parser_expected.py`（python3.14）生成，
   `--check` 可验证未漂移；语料位置
   `front-native314/src/test/resources/parser/corpus/{ok,err}/*.py`，期望在
   `src/test/resources/parser/expected/{ok,err}/*.jsonl`。

**正向覆盖**（每类至少一份语料实际落到 AST）：

- 语句：表达式语句、普通/链式/带星/带注解/增量赋值、`del`（含 tuple/下标/属性）、
  `pass`/`break`/`continue`、`return`、`raise`/`raise from`、`import`/`from ... import`
  （相对层级、`as`、括号、`*`）、`global`/`nonlocal`、`assert`、`type` 别名（含类型参数）、
  `if`/`elif`/`else`、`while`/`else`、`for`/`else`（含星号目标）、`with`（`as`、括号多项、
  逗号多项）、`try`（`except`/`as`/`else`/`finally`/`except*`）、函数定义（装饰器、`/`、
  `*`、`**`、默认值、注解、`*Ts` 星号注解、3.14 类型参数含默认值、`async def`）、类定义
  （基类、关键字参数、`metaclass`、装饰器、类型参数）、`match`（字面量/负数字面量/复数、
  capture、wildcard、序列（含 `*`）、映射（含 `**`）、类模式（位置/关键字/点号）、`as`、
  or、guard）。
- 表达式：布尔/二元/一元/比较链（`not in`/`is not`）、条件表达式、walrus、`lambda`
  （含默认值/`*`/kwonly/`**`）、`await`、`yield`/`yield from`、全部字面量（各进制整数、
  浮点、虚数、bytes、raw、f-string、t-string、`...`、`True`/`False`/`None`）、属性/下标/
  切片（含星号切片）、调用（`*`/`**`/关键字/生成器表达式）、tuple/list/set/dict 显示与
  解包、四种推导式（嵌套、多 `for`+`if`、`async`）。
- 词法接缝：软关键字作标识符、Unicode 标识符（验证字节列）、PEP 701 同引号嵌套、
  三引号 f-string 跨行、字符串隐式/显式拼接、行连接。

**已具名分歧**（不在上述语料内，或已在语料里只对齐第一遍形状）：

- **错误恢复第二遍（`invalid_*` 规则）未实现**：CPython 在通用 `invalid syntax` 之外还有一批
  专属消息与位置，例如 `if x` 缺冒号 → `expected ':'`；`1 = x` → `cannot assign to literal
  here. Maybe you meant '==' instead of '='?`；`del 1` → `cannot delete literal`；
  `f(a=1, 2)` → `positional argument follows keyword argument`；`'a' + b'a'` →
  `cannot mix bytes and nonbytes literals`；“Perhaps you forgot a comma”。当前这些输入统一
  报 `invalid syntax`（`f(a=1, 2)` 已能被**拒绝**，只是消息不专属）。按用户允许的两段交付，
  这一片先保证正向正确与第一遍形状，第二遍单独收敛。
- **期望缩进块**：`def f():\npass`、`if True:\n`、`try:` 后缺块，CPython 报
  `IndentationError: expected an indented block after ...`（`offset`/`end_offset` 各有专用值）；
  当前报 `SyntaxError: invalid syntax` 指向下一行。属第二遍/专用路径。
- **未闭合括号**：`x = [1, 2` 在 `ast.parse` 里报 `'[' was never closed`（带开括号位置）；
  我们的设计是“先整份 tokenize、再 parse”，tokenizer 先抛 `unexpected EOF in multi-line
  statement`，于是该错误覆盖了解析错误。这是架构顺序差异，需要切片 7 在 tokenizer 错误里
  携带开括号信息后再对齐。
- **`type_comment`/`# type:`**：语法层不消费 `TYPE_COMMENT`（切片 1 的 tokenizer 以
  `type_comments=0` 口径运行），故 `ast.parse(..., type_comments=True)` 才可见的字段不产出。
- **`SyntaxWarning` 不建模**：无效转义等只在参考侧由 `warnings` 发出。
- **编译模式**：只实现 `exec`（module）；`eval`/`single` 入口留到切片 8。
- **静态校验类错误**：如重复参数、`return` 出现在模块层、`await` 出现在同步函数，CPython 在
  symtable/编译期报错；本切片只产出语法树，不做这些校验。

**AST 与 `SourceCompiler` 的将来接缝**：

- `Parser.parse(String) -> Ast` 是纯函数；`Ast` 只含 `kind`、有序字段与四个位置，不引用
  `org.python.core`/`:runtime`，因此 `front-native314` 仍可独立测试。
- 切片 3 起，`SourceCompiler.compile(source, filename, mode)` 的实现会是
  `Parser.parse` → symtable → `NativeCode`；`filename` 从参数进入 `ParseError`/AST，
  取代当前的 `"<unknown>"` 常量。
- `ParseError` 字段与 `_ast` 的 `SyntaxError` 同构，接缝处直接映射为 runtime 的
  `SyntaxError`（含 `filename`、`text`），不需要重新解析消息字符串。
- 由于本切片不接管执行链，`front-cpython314` 与 Stage A 的行为完全未变。

### 4.3 切片 3：AST 与 `ast` 模块的接缝、`SourceCompiler` 边界（2026-11-19，已完成）

**范围**：

- `runtime` 新增窄接口 `org.python.core.AstParser`（只有 `parseAst`／`parseAstBytes`）与
  `PyRuntime.setAstParser`；`parseAst` 在它非空时向它要树，仍由已装的 `SourceCompiler`
  把构造文本在 `_ast` 命名空间里求值。`SourceCompiler` 的十个方法**一行未改**。
- `front-native314` 增加 `api(project(":runtime"))`（只为这一条接缝；tokenizer/parser 仍不引用
  `org.python.core`）。新增 `Ast.constructorText()`、`Parser.parse(String, String)`
  （文件名进入 `ParseError`）与 `Parser.parseExpression`（`eval`），以及
  `Native314AstParser implements AstParser`。
- **不接管默认执行链**：`jy3`、`PythonInterpreter`、Stage A 的装配代码未改；只有显式调用
  `setAstParser` 的进程才会走原生解析器。

**接缝形态（定稿）**：

- 树仍以「构造文本」过缝：`Module(body=[...], type_ignores=[])`，
  `Name(id='x', ctx=Load(), lineno=1, col_offset=0, end_lineno=1, end_col_offset=1)`。
  文本携带**每个** `_fields`（含解析器置为 `None` 的可选项）与节点真正拥有的 `_attributes`，
  因为 `ast.dump` 会隐藏 `None`/空表，而重建的节点不能缺字段。位置只在
  `_attributes` 非空的节点上写出（`withitem`/`arguments`/`comprehension`/`match_case`
  等没有属性）。
- 值按参考驱动的 `write()`：`None`/`True`/`False`/`Ellipsis`；字符串与 bytes 用 `repr`；
  浮点无字面量时写算术式（`1e999`、`-1e999`、`(1e999-1e999)`）；复数按 `repr`。
- 失败映射为 `SourceRefused(report, type, msg, filename, lineno, offset, text,
  end_lineno, end_offset)`；`filename` 来自 `ast.parse(filename=...)`，不再是切片 2 的
  `"<unknown>"` 常量。`report` 的 caret 精确定位仍属切片 7。
- 字节入口先按 PEP 263 解码（`SourceEncoding.detect`/`decode`），再把同一份文本交给字符串
  入口；编码错误按 `TokenizerException` 的形状映射。
- 切片 5 的 `NativeCode` 实现 `SourceCompiler` 后，`AstParser` 可退化为
  `SourceCompiler.parseAst` 的单方法实现，届时删除 `setAstParser` 这一个过渡钩子。

**判据**（可执行）：

1. `env -u PYTHONPATH ./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` →
   `BUILD SUCCESSFUL`。`front-native314` 的 82 个动态用例（tokenizer 31、parser 28、
   构造文本 11、modes 5、接缝契约 7）与 `runtime` 的 `AstParserSeamTest` 2 例全部通过。
2. **判据落成 JUnit**：每份语料一个 `DynamicTest`，失败信息给出语料文件名，并指出
   token 记录序号（tokenizer）、AST 字段路径（如 `Module.body[1].value.left.id`）或
   `SyntaxError` 的具体字段名；期望值由脚本生成，测试运行**不依赖** `python3.14`。
3. **构造文本对拍 11/11 逐字节相同**（`parser/expected_ast/ok/*.txt`，由
   `tools/generate_parser_expected.py` 用参考编译器的 `write()` 生成）。
4. **`eval` 模式 5 份**（4 正 + 1 错）与 `ast.parse(..., mode='eval')` 逐项相同；语料在
   `parser/corpus/modes/`，文件名首段即模式。
5. `--check` 复核 44 个参考文件（ok 11×2 + err 17 + modes 5）无漂移。
6. **端到端实测**（本机 python3.14 在场，手工执行一次并记录）：同时装
   `Cpython314Compiler.COMPILER` 与 `Native314AstParser.INSTANCE` 后，
   `PyRuntime.parseAst` 对 6 份源码（赋值、`with`、带 `/`/`*`/`**`/注解的函数、
   `match` 全模式、PEP 695 类型别名、`except*`）全部返回 `_ast` 节点；
   `Cpython314Compiler.compileUnit` 仍返回 `Cpython314Code`，Stage A 未被替换。

**本片修复的对拍差异**：

1. `MatchAs` 的通配符形态只写了位置、没有 `pattern`/`name` 字段，构造文本因此缺
   `pattern=None, name=None`；dump 看不出来，接缝文本暴露后补齐。
2. 构造文本一度按内部 `hasPosition` 写属性，给 `withitem`/`match_case` 这些
   `_attributes` 为空的节点多写了 `lineno` 等；改为与 `dump` 共用
   `includeAttributes()` 判定。

**已具名分歧**（如实挂着，未改语料、未造假值）：

- **`eval` 空输入的报错位置**：`''`、`'\n'`、`'# c\n'` 在参考里是
  `(lineno 0/1, offset 0, end_offset 0)`（`<unknown>` 文件名，`text` 为首行），
  本实现落在 `ENDMARKER` 上，报 `(2, 1, 2, 1)`。这类输入未进入 modes 语料，
  待切片 7 把 EOF 与错误恢复的定位规则一起收敛。
- **`single`/`func_type` 模式**：当时都拒绝（`ValueError`，消息具名），不产出近似的树。
  **`single` 已在切片 5c 实现**（`Parser.parseInteractive`，含「multiple statements found while
  compiling a single statement」，见 §4.13）；`func_type` 仍拒绝。
- **`_feature_version`**：拒绝（`ValueError`），不静默按 3.14 grammar 接受旧版本语法。
- **`PyCF_TYPE_COMMENTS`**：忽略（沿用切片 2 的 `type_comment` 分歧）；无 `# type:` 注释时
  树相同。
- **`optimize > 0`**：忽略，`__debug__` 不折叠；切片 5/8 接管该开关。
- 切片 2 已具名的错误第二遍、期望缩进块、未闭合括号、`SyntaxWarning`、静态校验类错误不变。

**下一片（切片 4：symtable）接口边界**：

- `Native314AstParser` 只覆盖 `ast.parse` 面；`symtable`/`symtableBytes` 仍由
  `SourceCompiler` 回答，本片不碰。
- `Ast` 的字段与位置足以走一遍符号表遍历；`Parser.parse` 已接受文件名，
  `ParseError` 也携带文件名，symtable 阶段不需要再拼接错误文本。
- 切片 4 会把 `SourceCompiler.symtable` 的文本协议（`B`/`S`/`V` 行）实现为
  `Ast → 符号表` 的纯 JVM 过程，仍不切默认执行链。

### 4.4 切片 4：symtable（2026-11-19，已完成）

**范围**：

- `front-native314` 新增 `Symtable`，把 `Python/symtable.c` 的两遍算法完整移植为纯 JVM 过程：
  第一遍 `symtable_visit_*` 建块与记名，第二遍 `analyze_block` 把原始位解算成作用域位。
  输入是切片 2/3 的 `Ast`，输出是 Stage A driver 同款的 `B`/`S`/`V` 文本协议；
  `SourceCompiler.symtable(name, source, mode)` 将来直接以 `Symtable.build(root, filename).text()` 回答。
- 新增 `SymtableMain <exec|eval> <file.py>`（打印协议文本，或 `ParseError` 的七项字段），
  供脚本和人工复核用；JUnit 不依赖它。
- 本片**不切默认执行链**：`Cpython314Compiler`、`jy3`、`PythonInterpreter` 一行未改，
  `SourceCompiler` 仍只有一个实现。

**与参考对齐的关键规则**（全部来自 `_symtable` 实测，不是照注释猜的）：

- 块类型 0–6、`SCOPE_OFFSET=12` / `SCOPE_MASK=0xF`、`DEF_*` 位与 `DEF_BOUND` 的组合逐位一致；
  输出 `flags = raw | (scope << 12)`。
- `varnames` 只收形参（`posonly`/`args`/`vararg`/`kwonly`/`kwarg`）与隐式 `.0`/`.format`，
  顺序即遍历顺序；`nested`、`hasDocstring`、子块顺序按 C 的建块顺序复刻。
- `__annotate__` 的 AnnotationBlock 是**外层作用域**的子节点，排在函数/类 entry 之前。
- PEP 695 的 `TypeParametersBlock`/`TypeVariableBlock`/`TypeAliasBlock`：泛型函数恒有
  `.defaults`（C 传 `defaults != NULL`）、泛型函数 entry 的 `nested=1`、
  `enter_type_param_block` 只对 `ClassDef` 加 `.type_params`/`.generic_base`。
- 类闭包（`__class__`/`__classdict__`/`__conditional_annotations__`）、私有名 mangling、
  `import *` 的模块层限制、`__debug__` 的赋值/删除限制。
- 推导式内联：`inline_comprehension` → `analyze_cells` → `update_symbols` 三段顺序与 C 相同；
  被内联的推导式块不出现在输出里。
- 错误消息与位置（UTF-8 字节列 + 1）、`text=None` 与参考一致；错误在 symtable 阶段抛出，
  直接以 `ParseError` 七字段承载。

**本片修复的对拍差异**（实现偏差，不是参考怪异）：

1. **3.14.10 的 `inline_comprehension` 补丁**：本仓库 `refs/cpython` 是 3.14.8+，与本机
   `python3.14`（3.14.10）在 `symtable.c` 上只有一处差异——当 comp 里的名字是 `FREE` 且带
   `USE`、外层已有该名字但还没有 `USE` 时，把 `USE` 并入外层符号。首个分歧正是
   `def g(): return [y for x in range(3) if (y := x + 1)]` 的 `g.y`（参考 4114，本地 4098）。
   逐行 diff 后按 3.14.10 补上该分支，`inline_comprehension` 里 `scope` 变量的复用顺序
   （类体 `__class__` 先改写为 `GLOBAL_IMPLICIT`）也一并对齐。
2. **walrus 错误位置**：`symtable_handle_namedexpr` 在 C 里把 **target Name 节点**交给
   `symtable_extend_namedexpr_scope`，所以 `offset/end_offset` 是名字本身（如 `y` 的 7..8），
   不是整个 `(y := x)`；Java 侧原先把 NamedExpr 的位置传了下去，四份 err 语料的 `end_offset`
   各差 5，已改为传 target。
3. 其它小修：`DictComp` 的 ASDL 字段是 `key`（不是 `elt`）；参数只加 `DEF_PARAM`
   （注解走独立 `__annotate__` 块）；`visitAnnAssign` 的错误位置用语句而非 target。

**判据**（可执行）：

1. `env -u PYTHONPATH ./gradlew :front-native314:test` → **134** 例全绿，其中 symtable **52** 例
   （exec 19、eval 5、err 28），每份语料一个 `DynamicTest`。
2. 失败信息可定位：语料文件名 + 块路径（如 `top/C/m#1`）+ `header <field>` /
   `symbol[i] '<name>' flags` / `varname[i]` / `error field '<field>'`。
3. 参考值由 `front-native314/tools/generate_symtable_expected.py`（python3.14）生成，
   `--check` 复核 52 份产物未漂移；测试运行**不要求**机器上存在 `python3.14`。
4. 开发期宽语料 11 份（模块/类/嵌套 free/类闭包/mangling/global/nonlocal/import/注解/
   类型参数/推导式/walrus/match/except/with/async/yield/future）逐块一致；此条只作记录，
   不替代入库语料。

**已具名分歧**（如实挂着，未改语料或放宽判据）：

- **纯 FREE 名字的顺序**：`update_symbols` 的第二循环通过 `set` 迭代插入 free 名字，顺序取决于
  `PYTHONHASHSEED`，同一份源码两次运行都可能不同。规则：值恰为 `FREE << 12 = 16384` 的名字
  在测试里按集合比较，其余名字（含 `16384 | USE` 等组合）按顺序精确比较；生成脚本把纯 16384
  的名字排序后写盘，使参考文件自身稳定。这是参考侧不可复现，不是放宽判据。
- **`single` 模式**：`Parser` 只有 `Module`/`Expression` 入口，没有 `Interactive`，因此本片
  不提供 symtable 的 `single`（`SymtableMain` 只收 `exec`/`eval`）。参考行为已实测记录
  （多语句 `x = 1\ny = 2` → `lineno=1, offset=4, end_offset=5`；`if 1:\n pass\ny=2` →
  `invalid syntax` 第 3 行第 1 列；空源码 → `(0,0,0,0,"")`），留到切片 8 与 `compile()` 面一起补。
- **模块层 `yield`**：`_symtable` 接受（只把块标成 generator），`compile()` 才报
  `'yield' outside function`；本实现同样接受，已用 `exec_19_module_yield.py` 固化。
- 切片 2/3 已具名的 `PyCF_TYPE_COMMENTS`、`optimize`、`_feature_version` 维持原状，本片不改变。

**下一片（切片 5：code object / `NativeCode`）接口边界**：

- `Symtable.build(root, filename).text()` 就是 `SourceCompiler.symtable` 的答案；`NativeCode`
  实现该接口时只需 `parse → Symtable.build → text()`，不需要再加中间层。
- 编译产物（字节码指令集、`co_*` 字段）尚未定义；`varnames` 与 scope 位是它的直接输入。
- 执行链仍未切换：`AstParser` 接缝保持，`Cpython314Compiler` 仍是唯一的 `SourceCompiler` 实现。

### 4.5 切片 5a：code object / `NativeCode`（2026-11-19，已完成）

**拆分说明**：切片 5（code object / `NativeCode`）的实际工作量明显超出单片范围，按用户授权拆为
**5a / 5b / 5c**，编号在此登记：

- **5a（已完成）**：code object 模型、指令构建器、行表/位置表、最大栈深，以及「可执行子集」的
  AST → 字节码：表达式、赋值、控制流、普通函数与闭包。产出能被 `runtime` 解释器真正执行的
  `NativeCode`，并以差分测试验收。
- **5b-1（已完成，见 §4.6）**：类定义（含 `__class__` cell / 零参 `super()`）、`lambda`、
  `list`/`set`/`dict` 推导式（PEP 709 内联）、函数与类装饰器、f-string 全形态。
- **5b-2（已完成，见 §4.7）**：生成器（`yield`/`yield from`/`GeneratorExp`）、异常
  （`try`/`except`/`else`/`finally`/`raise`/`with` 与真实 `co_exceptiontable` 编码）、
  `ClassDef` 的 `*bases`/`**kwds`。
- **5b-3**：`import`/`from ... import`、`match`、`AnnAssign` 与注解（3.14 `__annotate__`）、
  PEP 695 类型参数与 `type` 别名。该片两次超量，拆为 **5b-3a（已完成，见 §4.8）**：`import`/
  `from ... import`（含相对导入与 `*`）、`match` 全形态、`except*`；**5b-3b（已完成，见 §4.9）**：
  `AnnAssign` 与模块/函数/类注解；**5b-3c（已完成，见 §4.10）**：PEP 695 类型参数与 `type` 别名。
- **5b-4**：`TemplateStr`（t-string）与 async 家族。两半互不依赖，拆为 **5b-4a（已完成，
  见 §4.11）**：PEP 750 t-string；**5b-4b（已完成，见 §4.12）**：`async def`/`await`/
  `async for`/`async with` 与异步推导式。5c 仍为 `eval`/`single` 编译模式。
- **5c（已完成，见 §4.13）**：`eval`/`single` 编译模式与 `co_consts` 顺序收口。

**范围**（全部在 `front-native314`，`runtime`/`front-cpython314`/`embedding`/`jy3` 未改一行）：

- `CodeBuilder`：常量池（按值去重）与名字池、varnames 槽分配、标签与前向/后向回填、
  自动 `EXTENDED_ARG`、逐指令 `(lineno, col, endLineno, endCol)` 记录、最大栈深跟踪。
- `NativeCode extends PyObject implements PyCode`：完整回答 `PyCode`；`localNames` 按
  「varnames → 未重名的 cellvars → 未重名的 freevars」排列，被闭包捕获的局部变量只占一个槽；
  `newCode(Fields)` 以本前端自己的 `co_code`/`co_linetable`/`co_exceptiontable` 重建。
- `NativeCodeInstructions`：解码自有 wordcode（每指令 2 字节、**无 inline cache**），
  `jumpTargetAt = units[i] + 1 ± arg`，方向由 `Opcodes.jumpsBackward` 判定。
- `Compiler`：`Symtable.build` 的作用域位直接驱动名字解析（模块层 `LOAD_NAME`/`STORE_NAME`；
  函数内 `LOAD_FAST`/`STORE_FAST`、`LOAD_GLOBAL`、`LOAD_DEREF`/`STORE_DEREF`，`MAKE_CELL`、
  `COPY_FREE_VARS`）；函数值经 `MAKE_FUNCTION` + `SET_FUNCTION_ATTRIBUTE`（closure /
  kwdefaults / defaults）构造，`co_qualname` 为 `outer.<locals>.inner` 形式。
- `CompileError`：本前端自己的编译期拒绝类型，不冒充 `SyntaxError`。
- `NativeCodeDifferentialTest`、`tools/generate_code_expected.py`、`code/corpus` 语料集。

**已实现的可执行子集**：

- 语句：`Expr`、`Assign`（Name/Attribute/Subscript 与 tuple/list 解包含 `Starred`）、
  `AugAssign`、`Del`、`Pass`、`If`/`elif`/`else`、`While`/`else`、`For`/`else`
  （`break`/`continue`）、`Return`、`Global`、`Nonlocal`、`Assert`、无注解/无装饰器/无类型
  参数的 `FunctionDef`。
- 表达式：常量（int/float/complex/str/bytes/bool/None/Ellipsis）、`Name`、`BinOp`、`UnaryOp`、
  `BoolOp`、`Compare`（全部运算符与链式）、`IfExp`、`NamedExpr`、`Call`（位置、关键字、
  `*args`、`**kwargs`）、`Attribute`、`Subscript`（下标与完整切片）、
  `List`/`Tuple`/`Set`/`Dict` 显示（含 `*`/`**` 解包）。
- 函数：仅位置 `/`、默认值、`*args`、仅关键字、`**kwargs`、递归、嵌套闭包（cell/free）。

**拒绝**（`CompileError`，消息点名构造与 slice 5b）：`ClassDef`、`Lambda`、各类推导式与生成器
表达式、f-string/`JoinedStr`/`TemplateStr`、`Yield`/`YieldFrom`、`Await`、`With`/`Try`/
`Raise`、`Import`/`ImportFrom`、`Match`、`TypeAlias`、装饰器、参数与返回注解、类型参数、
`AnnAssign`。

**判据**（可执行）：

1. `env -u PYTHONPATH ./gradlew :front-native314:test` → **171** 例全绿
   （tokenizer 31 + parser 28 + ast-text 11 + modes 5 + 接缝 7 + symtable 52 + 原生代码 37）。
2. 原生代码 37 例 = ok 语料 **27** + err 语料 **8** + 拒绝清单 1 + `newCode` 重建 1；每份语料
   一个 `DynamicTest`，经 `PyRuntime.exec` 真执行，按 `# probes:` 逐项比较 `repr`。
3. 失败信息可定位：`code/corpus/ok/03_assign.py: probe 'r2' expected '[2, 1]' but was '[1, 2]'`
   或 `...: error expected NameError: name 'x' is not defined but was ZeroDivisionError: ...`。
4. 参考值由 `front-native314/tools/generate_code_expected.py`（python3.14）生成，`--check`
   复核 35 份产物 **0 stale**；测试运行**不要求**机器上存在 `python3.14`。
5. 执行链未切换：`Cpython314Compiler` 仍是唯一的 `SourceCompiler` 实现，`Compiler` 未被
   任何默认路径调用。

**已具名分歧**（如实挂着，未改语料或放宽判据）：

- **自有字节码格式**：每指令 2 字节、无 inline cache；`co_code` 与 `_co_code_adaptive` 是同一
  份字节（不会像 CPython 的 specializing interpreter 那样增长）。`code.replace()` 只在本前端
  格式内往返，不能与 CPython 的 `co_code` 互换。
- **`co_exceptiontable` 为空、`handlerFor` 恒 `null`**：这是 5a 当时的边界（5a 不编译任何
  异常构造）；真实编码与 handler 已在 5b-2 落地，见 §4.7。
- **行表为自有 16 字节/unit 编码**：`positions()`/`lineRanges()` 由该表解码；`co_linetable`
  与 CPython 的 varint 格式不兼容。
- **`runtime` 无 `RETURN_CONST`**：函数/模块结尾用 `LOAD_CONST None` + `RETURN_VALUE`。
  `LOAD_COMMON_CONSTANT` 自 5b-2 起用于 `assert`（arg 0 = `AssertionError`，与 3.14 一致）；
  一元 `+` 仍用 `CALL_INTRINSIC_1(5)`（`INTRINSIC_UNARY_POSITIVE`）。
- **`CALL_FUNCTION_EX` 无关键字实参时压 `null` 而非 `None`**（解释器按 `null` 判定无 kwargs）。
- **常量按值去重**，`co_consts` 的顺序与 CPython 不保证相同（本前端自洽，语义无差）。
- **只接受 `Module` 输入**（exec 模式）；`eval`/`single` 与 `compile()`/`eval()`/`exec()` 面
  留切片 8。
- 模块 docstring 按 3.14 实测处理：模块 `co_flags` 不含 `CO_HAS_DOCSTRING`，首条字符串作为
  普通表达式 `STORE_NAME "__doc__"`；函数 docstring 进 `co_consts[0]` 并置
  `CO_HAS_DOCSTRING`。

**后续切片接口边界**：`Compiler` 把「语句/表达式分派 + `CompileError` 拒绝」收在一处，
后续切片只需补新的 `case` 与异常表发射；`CodeBuilder` 的位置记录按 unit 保存，异常表编码可在
`build` 阶段追加而不改 `NativeCode` 的属性面。5b-1 已按此边界落地（见 §4.6）。

### 4.6 切片 5b-1：类、`lambda`、推导式、装饰器与 f-string（2026-11-19，已完成）

**新增能力**（均在 5a 的 `Compiler`/`CodeBuilder` 上扩展，未改 `runtime` 与默认执行链）：

- **类定义**：类体编译为独立 code object（类作用域走 `LOAD_NAME`/`STORE_NAME`，
  `LOAD_LOCALS` 收尾）；支持单/多基类、`metaclass=` 等关键字实参（`CALL_KW`）、类变量、
  方法、嵌套类、类 docstring。方法引用 `__class__` 或调用零参 `super()` 时，类体用
  `MAKE_CELL __class__` 建立 cell，并以 `LOAD_FAST/COPY 1/STORE_NAME __classcell__`
  交给构建器；方法经闭包元组取得该 cell；类作用域内的自由名走
  `LOAD_LOCALS` + `LOAD_FROM_DICT_OR_DEREF`。
- **`lambda`**：独立 code object，`co_name = "<lambda>"`，`co_qualname` 为
  `outer.<locals>.<lambda>`；支持默认值、`*args`、仅关键字、`**kwargs` 与自由变量。
- **推导式**：`ListComp`/`SetComp`/`DictComp` 按 3.14 的 PEP 709 **内联**（不再生成独立
  `.0` 函数）：`GET_ITER` 后用 `LOAD_FAST_AND_CLEAR` 备份目标、`SWAP` 排布，结束以
  `STORE_FAST` 还原；类作用域内的非目标名改走 `LOAD_GLOBAL`。支持多 `for`、`if` 过滤、
  嵌套推导式与外层变量捕获。`GeneratorExp` 归 5b-2。
- **装饰器**：函数与类的 `decorator_list` 自下而上应用，`CALL 0` 时被装饰对象占 `self`
  槽（与 3.14 的调用约定一致），支持带参数装饰器。
- **f-string**：`FormattedValue` 的 `!s`/`!r`/`!a` 走 `CONVERT_VALUE`，无格式说明走
  `FORMAT_SIMPLE`、有说明走 `FORMAT_WITH_SPEC`，嵌套 `format_spec` 递归编译，最后
  `BUILD_STRING` 收口。

**判据**：`env -u PYTHONPATH ./gradlew :front-native314:test --rerun-tasks` → **193** 例全绿；
差分用例 **59** 例（ok 47 + err 10 + 拒绝清单 + `newCode` 重建），即本轮新增 ok **20** 份、
err **2** 份；基准共 **57** 份，`generate_code_expected.py --check` → 0 stale；测试仍不依赖
机器上的 `python3.14`。

**仍拒绝**（`CompileError` 点名后续切片）：`yield`/`yield from`/`GeneratorExp`、`try`/
`except`/`finally`/`raise`/`with`、`import`/`from ... import`、`match`、`AnnAssign` 与
各类注解、PEP 695 类型参数与 `type` 别名、`TemplateStr`、`async def`/`await`/
`async for`/`async with`、`ClassDef` 的 `*bases`/`**kwds`。

**具名分歧**：

- 类体未输出 3.14.10 的 `__classdict__` / `__static_attributes__`（运行时可选项，本片语义
  不受影响；待 5b-2/5c 评估是否需要补齐）。
- 推导式按 PEP 709 内联后，`class` 作用域内被推导式引用的名字改走 `LOAD_GLOBAL`，与
  CPython 3.14 一致；但本前端不生成 `.0` 隐藏名，因而 `co_names`/`co_varnames` 的具体
  条目与 CPython 不同（语义一致）。

### 4.7 切片 5b-2：生成器、异常与 `with`（2026-11-19，已完成）

**新增能力**（`Compiler`、`CodeBuilder`、`NativeCode` 三处扩展；`runtime` 未改）：

- **生成器**：`yield`（含表达式值）、`yield from`、`GeneratorExp`、生成器内 `return value`
  （`StopIteration.value`）。生成器函数序言为 `RETURN_GENERATOR; POP_TOP; RESUME`；
  `yield from` 的 `StopIteration` 用 `CALL_INTRINSIC_1(3); RERAISE 1` 包装。
- **异常**：`try`/`except`（多分支、元组、`as` 名）/`else`/`finally`、`raise`（裸、单值、
  `from`）、嵌套 `try`；`except` 结束处清理异常名。
- **`with`**：单/多上下文管理器、`as` 目标、体内 `return`/`break`/`continue`、异常抑制；
  按 3.14 的 `LOAD_SPECIAL`（`__enter__`/`__exit__`）+ `WITH_EXCEPT_START` 序列实现。
- **`ClassDef` 的 `*bases` / `**kwds`**：经 `CALL_FUNCTION_EX` 解除拒绝。
- **`assert`** 改用 `LOAD_COMMON_CONSTANT 0`（`AssertionError`），与 3.14 一致。

**异常表**：`CodeBuilder` 记录 handler 区间（起点、长度、目标、`stackLevel`、`pushLasti`），
`build` 阶段编码为前端自有格式——每行 4 个 big-endian varint，按内层在前逆序写；
`NativeCode.handlerFor(unitIndex)` 解码查表返回 `PyCode.Handler`。该格式与 CPython 的
`co_exceptiontable` 不兼容（具名分歧）。

**判据**：`env -u PYTHONPATH ./gradlew :front-native314:test --rerun-tasks` → **216** 例全绿；
差分 **82** 例（ok **64** + err **16** + 拒绝清单 + `newCode` 重建），本轮新增 ok 17 / err 6；
基准共 **80** 份，`--check` → 0 stale；测试不依赖 `python3.14`。

**仍拒绝**（`CompileError` 点名切片）：`except*`/`import`/`from ... import`/注解/
`AnnAssign`/PEP 695 类型参数与 `type` 别名 → 5b-3；`async def`/`await`/`async for`/
`async with`/`match`/`TemplateStr` → 5b-4。

**具名分歧**：

- **异常状态恢复方式不同**：本 `runtime` 的 `handledException` 是线程全局且在帧退出时不恢复，
  因此编译器在 `finally`/`except`/`with` 的退出路径显式发 `POP_EXCEPT`（并相应调整
  `RERAISE` 前栈形）。语义与 3.14 一致，但指令序列与 CPython 不完全相同。
- **编译期 `SyntaxWarning` 覆盖范围**：切片 7c 已补上 `finally` 中的 `return`/`break`/
  `continue`、`is`/`is not` 与字面量比较、括号化的 `assert` 元组三类；无效转义序列由
  tokenizer 层发出，本轮不建模（见 §4.17）。
- **异常表/行表为前端自有编码**：`code.replace()` 只在前端格式内往返。

### 4.8 切片 5b-3a：`import`、`match` 与 `except*`（2026-11-19，已完成）

**拆分说明**：5b-3 的 `import`/`match`/`except*` 与注解/PEP 695 两半互不依赖，后者含
`__annotate__` 延迟注解的独立设计问题，故拆为 5b-3a（本片）与 5b-3b。本片未改 `runtime`。

**新增能力**（`Compiler`、`CodeBuilder`；`NativeCode` 未改）：

- **`import`/`from ... import`**：`LOAD_CONST level; LOAD_CONST fromlist; IMPORT_NAME module`
  是解释器弹出的栈序；`import a.b` 绑定 `a`（`STORE_NAME` 首段），`import a.b as c` 走
  `IMPORT_FROM b; STORE_NAME c; POP_TOP`；`from m import *` 用
  `CALL_INTRINSIC_1(INTRINSIC_IMPORT_STAR)`；相对导入的 level 与 fromlist 原样入常量池。
- **`match`**：`MatchValue`/`MatchSingleton`/`MatchSequence`（含 `*rest` 与 `_`）/
  `MatchMapping`（`**rest`）/`MatchClass`（位置与关键字模式）/`MatchOr`/`MatchAs`。
  主体只求值一次并留在栈上，每个 case `COPY 1` 后在失败路径只丢副本；结构匹配成功后才把
  捕获从隐藏局部拷到真实名字，guard 在拷贝之后求值（guard 为假仍绑定，与 CPython 一致）。
  `MatchClass` 直接发 `MATCH_CLASS`，由运行时按 `__match_args__` 取属性。
- **`except*`**：`PUSH_EXC_INFO; BUILD_LIST 0; COPY 2` 起手，每子句
  `CHECK_EG_MATCH; COPY 1; POP_JUMP_IF_NONE`，子句体 handler 内 `LIST_APPEND 3`，
  末尾 `CALL_INTRINSIC_2(INTRINSIC_PREP_RERAISE_STAR)`；可与 `finally` 组合。

**判据**：`env -u PYTHONPATH ./gradlew :front-native314:test --rerun-tasks` → **240** 例全绿；
差分 **102** 例（ok **81** + err **21**，另有拒绝清单、导入指令流与 `newCode` 重建单测），
本轮新增 ok 17（`66`–`82`）/ err 5（`17`–`21`）；基准共 **102** 份，`--check` → **0 stale**；
测试不依赖 `python3.14`。

**受限验证面**：`front-native314` 的测试不启动 Stage A，因此导入语料只用 `math`/`sys`
（内建扩展模块）；相对导入没有可相对之包，改为断言编译出的 level/fromlist/绑定指令序列。

**仍拒绝**（`CompileError` 点名切片）：`AnnAssign`/注解/`PEP 695` 类型参数与 `type` 别名 →
5b-3b；`async def`/`await`/`async for`/`async with`/`TemplateStr` → 5b-4。

**具名分歧**：

- **`match` 的隐藏名**：捕获先写 `.native_cap.<name>`、映射/类模式的临时值写
  `.native_match_vals` 等隐藏局部，故 `co_varnames`/`co_nlocals` 与 CPython 不同；语义
  （失败不泄漏、guard 为假仍绑定）已由 `82_match_capture_failure` 等语料对上。
- **`co_consts` 顺序**：import 的 `level`/`fromlist` 常量按编译顺序入池，顺序不保证与
  CPython 相同（与 5a 已登记的按值去重一致）。
- **`except*` 的异常状态恢复**沿用 5b-2 的显式 `POP_EXCEPT` 方式，指令序列与 CPython 不完全相同。

### 4.9 切片 5b-3b：`AnnAssign` 与注解（2026-11-19，已完成）

**拆分说明**：5b-3 的注解一半（PEP 649）与 PEP 695 一半互不依赖，故 5b-3b 只做注解，
PEP 695 顺延为 5b-3c。本片未改 `runtime`。

**新增能力**（`Compiler`、`Symtable`、`Parser`）：

- **函数签名注解**：带注解的参数/返回值的函数生成独立 `__annotate__` code object
  （`varnames=[format]`，序言 `format > 2` → `LOAD_COMMON_CONSTANT 1; RAISE_VARARGS`，
  主体逐项求值后 `BUILD_MAP; RETURN_VALUE`），函数对象创建后以
  `SET_FUNCTION_ATTRIBUTE 16` 挂接；注解在读取 `__annotations__` 时才求值
  （`84_function_annotations_lazy` 用副作用列表证明）。`__annotate__.__qualname__`
  由 runtime 按宿主函数改写（`f.__annotate__`、`outer.<locals>.inner.__annotate__`），
  与 CPython 一致。
- **模块级 `AnnAssign`**：所有简单目标的注解汇总成模块 `__annotate__`；模块起手
  `BUILD_SET 0; STORE_NAME __conditional_annotations__`，每条真正执行到的注解语句
  把自己的序号加入该集合，注解函数只返回集合内的成员——`if False:` 下的注解不出现，
  而 `x: int` 本身不绑定 `x`。带值的形式先存值再打标记，值表达式失败则注解不计入。
- **类体注解**：生成 `__annotate_func__`，经 `__classdictcell__` 接收类命名空间字典，
  注解名按 `LOAD_FROM_DICT_OR_*` 解析；条件分支下的类体注解同理只计入执行到的成员；
  类体总会发射 `__static_attributes__`。
- **函数体内 `AnnAssign`**：不生成 `__annotate__`（`f.__annotate__ is None`），
  `x: int` 不绑定局部名，带值形式等价于普通赋值。
- **非简单目标**（`obj.attr: T`、`seq[i]: T`，含带值）：只求值目标对象本身，注解表达式
  不在此处求值；`Parser.annAssign` 归还前导名字后走通用 target 路径（此前直接报
  `invalid syntax`）。

**判据**：`env -u PYTHONPATH ./gradlew :front-native314:test --rerun-tasks` → **250** 例全绿；
差分 **112** 例（ok **90** + err **22**，另有拒绝清单、导入指令流与 `newCode` 重建单测，
`NativeCodeDifferentialTest` 共 116 条）；本轮新增 ok 9（`83`–`91`）/ err 1（`22`，读取时
才抛 `NameError`）；基准共 **112** 份，`--check` → **0 stale**；测试不依赖 `python3.14`；
`./gradlew check` 全绿。

**仍拒绝**（`CompileError` 点名切片）：PEP 695 的 `type X = int`、`def f[T]`/`class C[T]`
→ 5b-3c；`async def`/`await`/`async for`/`async with`/`TemplateStr` → 5b-4。

**具名分歧**：

- **`__static_attributes__` 恒为 `()`**：CPython 会扫描方法体里的 `self.x = ...` 收集真实
  元组，本前端未做该分析；读取该属性的代码会看到空元组。
- **模块 `__conditional_annotations__` 的存放**：CPython 额外 `MAKE_CELL` 进 `co_cellvars`，
  本前端只用 `LOAD_NAME`/`STORE_NAME`；语义一致，code object 元数据不同。
- **`from __future__ import annotations`**：不按 PEP 563 把注解字符串化（Symtable 已识别该
  future，但编译器未改变注解生成方式），目前无语料覆盖。
- annotate 序言用 `LOAD_FAST` 而非 `LOAD_FAST_BORROW`，且不发射 `NOT_TAKEN`（沿用前端
  无 inline cache、无跳转元数据的既有分歧）。

### 4.10 切片 5b-3c：PEP 695 类型参数与 `type` 别名（2026-11-19，已完成）

**拆分说明**：5b-3 的最后一块。`Parser` 与 `Symtable` 早已按 CPython `symtable.c` 实现
`TYPE_PARAMETERS_BLOCK`/`TYPE_ALIAS_BLOCK`/`TYPE_VARIABLE_BLOCK`，本片只补 `Compiler` 发码；
本片仍未改 `runtime`。

**新增能力**（`Compiler`）：

- **`type X = value`**：构造 `(name, type_params 或 None, 值函数)` 三元组后
  `CALL_INTRINSIC_1(TYPEALIAS)`（id 表见 `Opcodes.INTRINSIC_1`）。值函数带 `.format` 参数与
  格式检查，`X.__value__` 读取时才求值；`X.__name__`/`__type_params__`/`type(X).__name__`
  与参考一致。
- **泛型别名/函数/类**：每个泛型定义生成 `<generic parameters of X>` code object 创建类型
  参数——`TYPEVAR`(7)、`PARAMSPEC`(8)、`TYPEVARTUPLE`(9)、`SUBSCRIPT_GENERIC`(10)、
  `TYPEALIAS`(11)；`CALL_INTRINSIC_2` 的 `TYPEVAR_WITH_BOUND`(2)、
  `TYPEVAR_WITH_CONSTRAINTS`(3)、`SET_FUNCTION_TYPE_PARAMS`(4)、
  `SET_TYPEPARAM_DEFAULT`(5) 覆盖 `T: int`、`T: (int, str)`、`*Ts`、`**P`、3.14 的 `T = int`。
- **自由变量顺序**：注解/别名值/类型参数 bound 的代码对象把类型参数排在 `co_freevars`
  最前（与 CPython 槽位一致）；闭包元组一律按子代码对象实际 `freeVars()` 构建
  （`closureFreeVars`），修掉了类内 `type Y[T]` 时 classdict 与 `T` 互换的错误。
- **泛型函数**：`<generic parameters of f>` 同时为内层函数构建闭包，主函数
  `CALL_INTRINSIC_2(SET_FUNCTION_TYPE_PARAMS)` 挂上 `__type_params__`。
- **泛型类**：基为 `SUBSCRIPT_GENERIC` 的结果；类体把 `.type_params` 存为
  `__type_params__`，类命名空间字典继续走 `__classdict__`。
- **作用域**：模块、类体、函数内与条件分支里的 `type` 别名都能解析（`98_type_alias_nested`
  覆盖）。

**判据**：`env -u PYTHONPATH ./gradlew :front-native314:test --rerun-tasks` → **259** 例全绿
（`NativeCodeDifferentialTest` 125 条：差分 120 = ok 97 + err 23，另加拒绝清单、导入指令流、
泛型类指令形状与 `newCode` 单测）；本轮新增 ok 7（`92`–`98`）/ err 1（`23`，读取
`X.__value__` 时抛 `NameError`）；基准共 **120** 份，`--check` → **0 stale**；`./gradlew check`
全绿；测试不依赖 `python3.14`。

**仍拒绝**（`CompileError` 点名 5b-4）：`async def`/`await`/`async for`/`async with`、
`TemplateStr`。

**受限验证面**：差分 harness 没有标准库，`INTRINSIC_SUBSCRIPT_GENERIC` 需要
`typing.Generic`，因此 `class C[T]` 的**运行期**探针无法放进语料；改用
`genericClassSubscriptsGenericForItsBase` 断言编译出的泛参 code object 含 `TYPEVAR` 与
`SUBSCRIPT_GENERIC`，另以 Stage A 编译器 + `refs/cpython/Lib` 的临时端到端探针核对
`C.__type_params__`/`C[int]`，结果与参考一致（harness 能力限制，不是代码生成差异）。

**具名分歧**：

- 泛参 code object 的 `co_varnames` 中 `.generic_base` 排在类型参数之前（CPython 相反），
  仅影响内省。
- `STORE_FAST_LOAD_FAST` 一律拆成 `STORE_FAST` + `LOAD_FAST`；`LOAD_FAST_BORROW` 仍用
  `LOAD_FAST`；不发射 `NOT_TAKEN`（沿用既有分歧）。
- 类体里同时用 `STORE_NAME` 的名字保留快槽，使 `LOAD_FROM_DICT_OR_DEREF` 的 oparg 比
  CPython 大 1；空类体多一个 `NOP`。语义等价。

### 4.11 切片 5b-4a：PEP 750 t-string（2026-11-19，已完成）

**拆分说明**：t-string 与 async 家族互不依赖，5b-4 拆为 5b-4a（本片）与 5b-4b。本片未改
`runtime`，其 `BUILD_TEMPLATE`/`BUILD_INTERPOLATION` 与 `PyTemplate`/`PyInterpolation`
早已就位。

**新增能力**（`Compiler`、`CodeBuilder`）：

- `TemplateStr` 先把字面量合并成一个常量元组，元素数恒为插值数 + 1（插值前/末尾无字面量时
  补空串），再依次编译各 `Interpolation`，`BUILD_TUPLE n` 后 `BUILD_TEMPLATE`。
- `Interpolation` 压栈顺序为值 → 源码文本（`LOAD_CONST` 表达式原文）→ 可选 format spec
  （`JoinedStr`，可嵌套 `FormattedValue`），参数按 CPython `codegen_interpolation` 编码：
  基数 2，`conversion << 2`，有 spec 时 `| 1`（runtime 从高位取 conversion、忽略 bit 1）。
- `{x=}` 调试形沿用 Parser 的文本常量 + conversion=114；`{x = !s}`、`{x=:>4}` 的
  expression/conversion/format_spec 与参考一致。
- `CodeBuilder` 补两条栈效应：`BUILD_TEMPLATE -1`、`BUILD_INTERPOLATION` 按 bit0 弹 2/3 压 1。

**判据**：`env -u PYTHONPATH ./gradlew :front-native314:test --rerun-tasks` → **264** 例全绿；
差分 **125** 例（ok **102** + err **23**，另加拒绝清单/导入指令流/泛型类形状/`newCode`）；
本轮新增 ok 5（`99`–`103`）；基准共 **125** 份，`--check` → **0 stale**；测试不依赖
`python3.14`；`./gradlew check` 全绿。

**仍拒绝**（`CompileError` 点名 5b-4b）：`async def`/`await`/`async for`/`async with`
与异步推导式。

**具名分歧**：

- 无常量折叠：`{1+2}` 生成 `LOAD_CONST 1; LOAD_CONST 2; BINARY_OP ADD`，CPython 折叠为
  `LOAD_SMALL_INT 3`（既有全局分歧，非 t-string 特有）。
- 字符串常量元组直接以单个 `LOAD_CONST` 发射（CPython 源码逐个 `LOAD_CONST` 后由汇编器
  折叠），最终反汇编序列一致。

### 4.12 切片 5b-4b：async 家族（2026-11-19，已完成）

**新增能力**（`Compiler`、`CodeBuilder` 与测试；`runtime` 未改一行）：

- `AsyncFunctionDef` 复用 `functionDef`：`Symtable.Entry.coroutine` 决定 `CO_COROUTINE`（0x80）
  或 `CO_ASYNC_GENERATOR`（0x200）；协程与生成器一样走 `RETURN_GENERATOR` + `POP_TOP` 序言，
  并整体由 `CALL_INTRINSIC_1 3`（`INTRINSIC_STOPITERATION_ERROR`）guard 包住。
- `await`：`GET_AWAITABLE 0` 后跟统一的 `SEND` 循环（`LOAD_CONST None`、`SEND`、
  `YIELD_VALUE 1`/`RESUME 3`、`JUMP_BACKWARD_NO_INTERRUPT`、`END_SEND`，异常路径
  `CLEANUP_THROW`）。
- `async for`：`GET_AITER`/`GET_ANEXT`，`StopAsyncIteration` 由异常表导向 `END_ASYNC_FOR`；
  `break` 走同一出口，`else` 只在正常耗尽时执行。
- `async with`：先 `LOAD_SPECIAL 3`（`__aexit__`）再 `LOAD_SPECIAL 2`（`__aenter__`），两者都用
  `GET_AWAITABLE` + `SEND` 循环驱动；异常路径 `PUSH_EXC_INFO`/`WITH_EXCEPT_START` 的返回值也要
  await 后再 `TO_BOOL` 判定抑制。
- 异步推导式：3.14 的 list/set/dict 推导式已按 PEP 709 内联，只有异步生成器表达式仍是独立
  code object；内联层级复用同一 `async for` 头部/尾部，`async def` 内的 `yield` 前补
  `CALL_INTRINSIC_1 4`（`ASYNC_GEN_WRAP`）。
- `CodeBuilder` 补 7 条栈效应：`GET_AITER`/`GET_ANEXT` +1、`GET_AWAITABLE`/`END_ASYNC_FOR`
  与 `SEND`/`CLEANUP_THROW` 相关项归零或 -1。
- 测试：`REFUSED` 清单清空（async 不再被拒绝），新增
  `asyncFormsOutsideAsyncFunctionAreRejected` 固化「非法位置的 async 形态」判据。

**判据**：`env -u PYTHONPATH ./gradlew :front-native314:test --rerun-tasks` → **275** 例全绿；
差分 **135** 例（ok **110** + err **25**）；本轮新增 ok 8（`104`–`111`）、err 2
（`24_async_with_unsuppressed`、`25_async_generator_error`）；基准共 **135** 份，
`--check` → **0 stale**；测试不依赖 `python3.14`；`./gradlew check` 全绿。

**具名分歧**：

- 任务书原先假设「3.14 异步推导式仍是独立 code object」有误：实测 list/set/dict 异步推导式
  已 PEP 709 内联，只有异步生成器表达式独立；本片按实测实现。
- 非法位置的 async 形态（普通 `def` 里的 `await`/`async for`/`async with`、同步函数里的
  异步推导式）：CPython 在语法/符号表边界报 `SyntaxError`，本前端在 `Symtable` 阶段抛
  `ParseError`；阶段不同，已用测试固化。
- harness 无 stdlib（无 `asyncio`），语料只能手工驱动：`coro.send(None)`、
  `ag.__anext__().send(None)`、自定义 `__aiter__`/`__anext__`/`__aenter__`/`__aexit__`。
- async 生成器 `yield` 后的 `POP_TOP` 由表达式语句层统一处理，与 CPython 的表达式栈规则一致，
  不是新增特例。

### 4.13 切片 5c：`eval`/`single` 编译模式与 `co_consts` 收口（2026-11-19，已完成）

**新增能力**（`Compiler`、`CodeBuilder`、`Parser`、`Symtable` 与测试；`runtime` 未改一行）：

- `Parser.parseInteractive(source, filename)`：按 `interactive` 规则解析，产出 `Interactive` 根
  节点。空输入按 pegen 的行为失败为 `SyntaxError: invalid syntax`；首条完整语句之后若还有
  第二个语句（换行分隔），抛
  `SyntaxError: multiple statements found while compiling a single statement`，与 CPython
  的 `bad_single_statement` 同源。
- `Symtable.build` 增加 `Interactive` 分支：按语句 `visitStmt`，**不**设 `hasDocstring`——
  single 模式的首字符串是要回显的表达式，不是 docstring（实测 `co_flags` 无
  `CO_HAS_DOCSTRING`）。
- `Compiler.compile` 改为按根节点分派：`Module` → exec、`Expression` → eval、
  `Interactive` → single；其余根节点抛 `IllegalArgumentException`。
- exec：模块体；eval：`RESUME 0` + 表达式 + `RETURN_VALUE`，`co_name` 与 `co_qualname` 均为
  `<module>`；single：同 exec 的语句编译，但 `Expr` 语句在 `POP_TOP` 前插
  `CALL_INTRINSIC_1 1`（`INTRINSIC_PRINT`）回显，且模块 docstring 特例关闭。
- `CodeBuilder.optimizeConstants()`：复刻 CPython 装配期两步收口，使 `co_consts` 的**索引、
  顺序与内容**都一致：
  1. 值为 `0..255` 精确 `int` 的 `LOAD_CONST` 改写为 `LOAD_SMALL_INT`，值进 oparg
     （`flowgraph.c` 的 `maybe_instr_make_load_smallint`）；
  2. 删除无指令引用的常量并重映射，但**永远保留 index 0**（可能是 docstring）
     （`remove_unused_consts`）。
- `AnnotationStore`：模块注解的 `LOAD_CONST <code __annotate__>` 与 `STORE_NAME
  "__annotate__"` 都在开头占位、body 之后回填，因此 `co_consts` 与 `co_names` 中
  `__annotate__` 排最后，与 CPython 的 `_PyCompile_StartAnnotationSetup`/
  `EndAnnotationSetup` 一致。

**判据**（可执行）：

1. `env -u PYTHONPATH ./gradlew :front-native314:test --rerun-tasks` → **291** 例全绿
   （tokenizer 31 + parser 28 + ast-text 11 + 接缝 7 + parser 模式 5 + symtable 52 +
   原生代码 141 + **编译模式 16**）。
2. 编译模式 16 例 = eval **6** + single **6** + exec **4**；逐份语料一个 `DynamicTest`，
   `CodeModesDifferentialTest` 按模式分别解析、编译，再比对
   `name/qualname/flags/argcount/posonlyargcount/kwonlyargcount/firstlineno/names/consts`
   与（eval/single）`cellvars`/`freevars`；eval 另真求值比对 `result`，single 另把
   `sys.stdout` 指向 sink 后真执行、比对回显文本。
3. 失败信息可定位到字段，例如
   `code/modes/exec/03_plain.py: consts expected [1, None] but was [1, 2, None]`。
4. 基准由 `front-native314/tools/generate_mode_expected.py`（python3.14）生成，`--check` →
   16 份 **0 stale**；`generate_code_expected.py --check` → 135 份 **0 stale**；测试运行
   **不要求** `python3.14`。
5. `./gradlew check` 全绿；执行链未切换（`Cpython314Compiler` 仍是唯一
   `SourceCompiler` 实现）。

**已具名分歧**（如实挂着，未改语料或放宽判据）：

- **模块/类的 `co_varnames` 非空**：本前端给模块/类作用域的每个局部符号都分配 fast 槽
  （内联推导式的目标因此可直接 `STORE_FAST`），CPython 那里 `co_varnames` 为空。测试在
  exec/single 模式跳过 `varnames` 比较并在用例 javadoc 具名；eval 仍完整比较（空表）。
- **无值注解的孤立 `0`**：CPython 对 `x: int`（不带值）产生
  `co_consts == (0, <code __annotate__>, None)`，`0` 无人引用，是汇编期残留；本前端给出
  `(<code __annotate__>, None)`。语料全部带值，未用该形态，故不影响判据，但分歧成立。
- **`multiple statements` 错误位置**：CPython 报 `lineno=1, offset=4`、`text='x=1\n'`
  （第一条语句行末）；本前端当前报到第 1 行第 1 列。消息文本已一致，**位置对齐留给切片 7**
  （语法错误消息逐字节一致）。
- 单条语句内的分号（`a = 1; b = 2`）合法并整体回显为空输出，与 CPython 一致，非分歧。

**切片 6 接口**：`Compiler` 只认三种根节点，`NativeCode` 已完整回答 `PyCode`；切片 6
把 `PyRuntime` 的 code 入口与解释器对 `NativeCode` 的用法固化为测试（§4.14），编译侧接口未变，
只修正了 `co_stacksize` 未计入异常展开的缺陷。

### 4.14 切片 6：解释器接缝 `PyCode`（2026-11-19，已完成）

**这一片没有新语法**：它把「`NativeCode` 只靠 `PyCode` 的答案就能被这台 VM 执行」从约定变成
可执行的判据，并顺手修掉一处被该判据照出来的汇编缺陷。

**接缝的三层**（`NativeCodeSeamTest`）：

1. **答案自洽**：对整份语料（ok 110 + err 25 + modes 16，共 151 份）解析、编译，再递归到每个
   嵌套 code 对象，逐条检查 frame 真正依赖的假设：
   - `localCount() == localNames().size()`，槽名不重复，且 ≥ 形参数；
   - 每条 `hasLocal`/`hasFree` 指令的槽号、`hasConst` 的常量号、`hasName` 的名字号都在池内；
   - 每条 `hasJump` 指令的落点都是真实指令；
   - 每个 handler 的 `targetIndex` 是指令号、`stackLevel` 与展开后的 `stackLevel + 1（异常）
     + 1（`pushLasti` 时保存的偏移）` 都不超过 `stackSize()`；
   - 三种「第几条指令」的视图一致：`lastiAt(i) == 2 * unitOffsetAt(i)`，且
     `unitOffsetAt` 严格递增、`co_lines` 覆盖的区间与 `lineAtLasti` 对每个 unit 给出同一行；
     `positions()` 每个 unit 一条。
   一条失败会指名语料与嵌套路径，例如
   `corpus/ok/58_with_multi.py consts[2] (failing): handler at instruction 15 unwinds to 7 of 4 values`。
   逐份语料一个 `DynamicTest`（151 例）。
2. **运行时入口**：`PyRuntime.execMain` 把原生 code 当作 `__main__` 运行，`__name__`、
   `__file__`、`__cached__`、`__spec__` 与启动器一致（stdout 仍是可替换的 sink）。
3. **属性协议**：`co_name`/`co_filename`/`co_consts`/`co_names`/`co_varnames`/`co_nlocals`/
   `co_stacksize` 经 `CodeMembers` 按同一路径作答，`__sizeof__` 与 `replace` 经 `Members` 绑定；
   `replace` 返回新的 `NativeCode` 且不改原对象。

**顺带修掉的缺陷**：`CodeBuilder.stackSize()` 原来只走线性指令流，没算异常展开。嵌套 `with`
的 guard handler 需要 6 个值而 `co_stacksize` 报了 4；frame 的栈按需扩容，所以语料从未因此出错，
但 `co_stacksize` 的承诺（任何可达时刻都装得下）不成立。现在每个 handler 另计入
`stackLevel + 1 + (pushLasti ? 1 : 0)`。

**判据**：`env -u PYTHONPATH ./gradlew :front-native314:test --rerun-tasks` → **444** 例全绿
（tokenizer 31 + parser 28 + ast-text 11 + 接缝 `AstParser` 7 + parser 模式 5 + symtable 52 +
原生代码 141 + 编译模式 16 + **解释器接缝 153 = 151 份语料 + 2 个入口/属性用例**）；
`generate_code_expected.py --check` 135 份 0 stale、`generate_mode_expected.py --check` 16 份
0 stale；`./gradlew check` 全绿；执行链未切换。

**已具名分歧**：

- **`co_stacksize` 的数值与 CPython 不同**：CPython 用 CFG 数据流算出精确值（单个 `with` 模块
  是 7），本前端是「线性走一遍 + 每个 handler 的展开深度」的保守上界，只保证覆盖、不保证相等。
  差分基准不记录 `co_stacksize`，判据不受影响；若将来要与参考逐字节对齐，需要引入同等的
  栈深分析（切片 9 的缓存格式若要存该字段，必须先把这一点定下来）。
- 切片 5c 具名的三项分歧不变（模块/类 `co_varnames`、无值注解的孤立 `0`、`multiple statements`
  的报错位置）。

### 4.15 切片 7a：词法/记号层错误形状（2026-11-19，已完成）

**拆分**：切片 7（语法错误消息逐字节对齐）按错误来源拆成三片，编号顺延：

- **7a 词法/记号层形状**（本片）：tokenizer 自己失败——未闭合括号、多行语句 EOF、未终止
  单/三引号、坏数字字面量、非法行续接、过深括号、不可打印字符、f/t-string 缺 `}`；
- **7b 文法消息**：解析器能继续、但消息/位置与参考不同——`expected ':'`、缩进块、
  forgot-a-comma、`import` 名字列表、`try`/`except`、注解目标、命名表达式目标、f-string
  非法转换字符等；
- **7c symtable/compile 级错误**：`return` outside function、`break` outside loop、`nonlocal`
  未绑定、重复参数等，以及 `SyntaxWarning`。`7 = 7a + 7b + 7c`。

**两种错误面**：同一次词法失败，`tokenize` 与 `compile()` 给出不同答案。`tokenize` 报
`TokenError`（缩进类保留 `IndentationError`/`TabError`），消息可能被 `_transform_msg` 改写
（三引号未终止 → `EOF in multi-line string`），只保留 `(row, offset)`、无 text/end；解析器报
`SyntaxError` 家族，保留原始消息，`text` 与 `end_offset` 另算。若把两者混成一个异常，7a 的
任何一边都会被另一边拖错。

**实现**：`TokenizerException` 新增
`ParseShape(typeName, message, lineno, offset, endLineno, endOffset, text)`，在失败点由扫描器
状态一次算出；`tokenize` 面继续用 `kind/message/row/offset/text`，解析面由
`ParseError.fromTokenizer` 直接取 `parseShape()`。三引号消息的改写只留在 `tokenize` 面。
括号行文本可能落在已被丢弃的缓冲区里，故 `underflow` 另记 `currentLine` 快照。

**按 3.14.10 实测对齐的形状**（都由新语料锁定）：

- 未闭合括号：`'%c' was never closed`，指向最内层括号的 1-based 列，`end_offset = 0`；
  `text` 在括号行就是当前行时带尾换行（缓冲区语义），跨行时取源码该行且**不带**尾换行。
- 多行语句 EOF 且无未闭合括号：`unexpected EOF while parsing`，`offset = cur - line_start`
  （行尾后一列），`end_offset = -1`，`text` 带尾换行。
- 词法 `syntaxError`（坏数字、未终止字符串、过深括号、不可打印字符）：`end_offset ==
  offset`，`text` 是当前物理行且**不带**尾换行；三引号消息含 `(detected at line N)`，
  `lineno`/`offset` 指回起始引号。
- 非法行续接：指向反斜杠后那个字符，`offset = cur - line_start`、`end_offset = 0`，`text`
  带尾换行。
- 缩进类：`IndentationError` 的 `end_offset = -1`；`TabError` 固定 `offset = 1`、
  `end_offset = 0`；`text` 均带尾换行。

**语料**：`src/test/resources/parser/corpus/err/18..31` 新增 14 份（未闭合 `(`/`[`/`{` 含
同行与跨行、EOF、未终止单/三引号、`1_`/`0x`/`0o8`、201 层括号、f/t-string 缺 `}`、行续接、
不可打印字符），错误语料从 17 份增至 **31 份**；基准仍由
`tools/generate_parser_expected.py`（`ast.parse`）生成，`--check` 覆盖 58 份 0 stale。

**判据**：`env -u PYTHONPATH ./gradlew :front-native314:test --rerun-tasks` → **458** 例全绿
（tokenizer 31 + parser **42 = ok 11 + err 31** + ast-text 11 + `AstParser` 7 + parser 模式 5 +
symtable 52 + 原生代码 141 + 编译模式 16 + 解释器接缝 153）；`./gradlew check` 全绿；
`generate_code_expected.py --check` 135 份、`generate_mode_expected.py --check` 16 份 0 stale；
执行链未切换。

**已具名分歧**：

- **错误优先级**：本前端先完整 tokenize 再解析，词法错误总是优先；CPython 先解析，失败后
  重新 tokenize，仅当 tokenizer 错误行更早时才采用它。7a 语料都是纯词法错误，判据不受影响；
  若出现「更早的文法错误 + 更晚的词法错误」，在 7b 定夺。
- 7b/7c 的消息清单（`expected ':'`、缩进块、forgot-a-comma、`SyntaxWarning` 等）尚未对齐，
  本片不碰。
- 5c/6 具名的分歧不变（模块/类 `co_varnames`、无值注解的孤立 `0`、`multiple statements`
  位置、`co_stacksize` 保守上界）。

### 4.16 切片 7b：文法消息与位置（2026-11-20，已完成）

**两遍解析**：CPython 3.14 先跑普通文法；失败后只带 `invalid_*` 规则重跑第二遍，具名消息由
第二条产生。两遍都没给出具名错误时，`_Pypegen_set_syntax_error` 用**第一遍最后一个 token**
（`p->tokens[p->fill-1]`）报 `invalid syntax`，不是「最远 token」语义。本前端把具名消息直接在
规则里抛 `ParseError`（等价于第二遍），泛型错误仍按 `furthest` 取位置——这是本片保留的唯一
位置偏差，见下方具名分歧。

**错误优先级（7a 挂下）**：真 tokenizer 错误（坏字符、未终止字符串、过深括号、缩进/TabError、
f-string 形状）在参考实现里**无条件胜出**，即使解析器已经产生更早的错误；只有「未闭合括号 /
多行语句 EOF」这类 end-of-input 拒绝才依赖解析器读到哪。实现：
`Loaded.throwLexicalFailure()` 在 module/eval 解析前直接抛真词法错误；`choose` 仍按
`current_err_line > error_lineno` 处理 end-of-input 拒绝。提前抛同时避免截断 token 流上的深层
前缀递归（201 层括号）。

**截断流**：`Peg.text()/type()/rawType()` 在 `pos >= toks.length` 时返回 `""`/`ENDMARKER`，
不再是「夹紧到最后一个 token」。否则 `(` 在词法失败后被反复当作操作符消费，`parenAtom`
无限递归；`27_too_many_parens` 与新增的 `65_paren_line_wins` 都由这一条修掉。

**按 3.14.10 实测对齐的消息与位置**（新语料逐份锁定）：

- `expected ':'`：各 header（`if`/`elif`/`else`/`while`/`for`/`def`/`class`/`with`/`try`）
  与 `except`；位置是行尾 NEWLINE token 的 `start/end + 1`（如 `if x\n` → 1:5-6）。
- 缩进块：`expected an indented block after '<...>' statement on line N`，`if` 用
  `'if' statement`、`def` 用 `function definition`、`class` 用 `class definition`，
  位置在第一个 body token；EOF 用 ENDMARKER 末端语义（`errorAtEnd`：最后一行行尾、
  `end_offset = -1`），DEDENT 用前一个 token。
- `try` 无 handler：`expected 'except' or 'finally' block`。EOF 在 ENDMARKER 末端；否则指向
  紧跟 body 的 token（带 `end_offset`，如 `try:\n    pass\nx = 1` → 3:1-2）。
- `import` / `from ... import` 空名字：`Expected one or more names after 'import'`，零宽，
  列为 NEWLINE 起点 + 1（`import\n` → 1:7，`from x import\n` → 1:14）。
- 赋值目标：`cannot assign to <expr name>[ here]. Maybe you meant '==' instead of '='?`。
  `here` 只在左侧**逐个元素**命中 `invalid_named_expression`
  （`a=bitwise_or '=' bitwise_or !('='|':=')`）时出现（`x, 1 = 2` → 指向 `1`）；
  `RAISE_SYNTAX_ERROR_INVALID_TARGET` 取首个非法叶子、无 `here`（`[1] = 2` → `literal`；
  `f() = 2` → `function call`；`lambda: 1 = 2` → `lambda`；genexp → `generator expression`）。
- 注解目标：未加括号的 tuple 取第一个元素、`(x, y)` 取整体报
  `only single target (not tuple) can be annotated`；`[x]` 报 `(not list)`；
  `f(): int` 报 `illegal target for annotation`。
- f-string 转换字符：`f-string: invalid conversion character '<name>': expected 's', 'r',
  or 'a'`（非标识符时省略名字）与 `f-string: missing conversion character`；位置在记号本身。
- forgot-a-comma：`invalid syntax. Perhaps you forgot a comma?` 仅当后一个表达式的最后一个
  token 括号层级 ≠ 0；范围为前者（`disjunction`）起点到后者（`expression`）终点；
  `def` 形参、`NAME STRING` 相邻、软关键字（`match`/`case`/`type`/`_`）除外。

**语料**：`parser/corpus/err/32..70` 新增 39 份，错误语料 31 → **70** 份；ok 11 份不变。
基准仍由 `tools/generate_parser_expected.py`（`ast.parse`）生成。

**判据**：`env -u PYTHONPATH ./gradlew :front-native314:test --rerun-tasks` → **497** 例全绿
（tokenizer 31 + parser **81 = ok 11 + err 70** + ast-text 11 + `AstParser` 7 + parser 模式 5 +
symtable 52 + 原生代码 141 + 编译模式 16 + 解释器接缝 153）；`./gradlew check` 全绿；
`generate_parser_expected.py --check` 97 份（11 + 70 + 16）、`generate_code_expected.py --check`
135 份、`generate_mode_expected.py --check` 16 份 0 stale；执行链未切换。

**已具名分歧**：

- **泛型 `invalid syntax` 的位置**：本前端取 `furthest`，CPython 取第一遍最后填过的 token。
  两者在多数输入相同，但对 `*x: int` 一类「第二遍才具名、第一遍停在更后」的输入会不同。
  本片不对齐，新语料避开该类输入；若将来逐字节对齐，需要模拟 `p->tokens[p->fill-1]`。
- **`single` 模式**：首行之后的真词法错误仍报 `multiple statements found while compiling a
  single statement`（与 CPython 一致，因为它在首行 NEWLINE 处就停止，不再 tokenize）。
- 5c/6 具名的分歧不变（模块/类 `co_varnames`、无值注解的孤立 `0`、`multiple statements`
  位置、`co_stacksize` 保守上界）。

### 4.17 切片 7c：编译期错误与 `SyntaxWarning`（2026-11-20，已完成）

**范围**：`Compiler` 在代码生成阶段的 `SyntaxError` 与 `SyntaxWarning`，不改 `runtime` 执行链。

**编译期 `SyntaxError`**（以 `ParseError` 抛出，`text = null`、列 = AST 的 UTF-8 byte 列 + 1，
与 `Symtable` 一致）：

- `'return' outside function`、`'break' outside loop`、`'continue' not properly in loop`、
  `'yield' outside function`、`'yield from' outside function`、`'yield from' inside async
  function`、`'return' with value in async generator`。
- 「函数式作用域」判定镜像 `_PyST_IsFunctionLike`：`FUNCTION`/`ANNOTATION`/`TYPE_ALIAS`/
  `TYPE_VARIABLE`/`TYPE_PARAMETERS` 块为真；模块与类体为假。因此 `class C: return 1` 照参考
  报 `'return' outside function`，而类体不会把外层函数的 `return` 合法化。
- 顺序对齐：`return` 先判作用域、再判 async generator、最后才轮到 `except*` 的拒绝；`break`/
  `continue` 保持 `except*` 优先（与 `codegen_break` 先 unwind fblock 再查 loop 一致）。
- `'yield from' inside async function` 用 `scope.entry.coroutine` 判定，async generator 也覆盖。

**编译期 `SyntaxWarning`**（`Compiler.compile(Ast, String, List<CompileWarning>)` 收集；
`CompileWarning(type, message, lineno)`；传 `null` 关闭）：

- `'return'/'break'/'continue' in a 'finally' block`：在符号表构建**之前**按
  `ast_preprocess.c` 的上下文栈单独遍历语句发出，因此即使随后编译失败也保留。函数体压
  `FUNCTION`、循环体压 `LOOP`、类体不压；只有栈顶同时满足 `inFinally && !inFunction`（`return`）
  或 `inFinally && !inLoop`（`break`/`continue`）才告警。
- `"is"/"is not" with '<type>' literal. Did you mean "=="/"!="?`：镜像
  `codegen_check_compare`，只在 `Constant` 或「全为常量的 tuple」上触发；`None`/`True`/
  `False`/`...` 与 list/set/dict 显示不告警；对整条比较表达式取行号，每个比较最多一条。
- `assertion is always true, perhaps remove parentheses?`：`assert` 的 test 是非空 `Tuple`。
- 前两类在代码生成时按语句顺序发出；`finally` 一族在预扫描阶段，故列表顺序为「先 finally、
  后其它」，与 CPython 的 preprocess → codegen 两阶段一致。

**语料与对拍**：`code/diagnostics/corpus/{err,warn}` **30** 份（err **12** / warn **18**），
基准 `code/diagnostics/expected/{err,warn}/*.jsonl` 由
`tools/generate_diagnostics_expected.py`（`compile(..., "exec")` +
`warnings.catch_warnings(record=True)`，`simplefilter("always")`）生成；错误记录
`type/message/lineno/offset/end_lineno/end_offset/text`，警告记录 `type/message/lineno`
（`warnings` 不保留列号，除非提升为错误）。新增 `CompileDiagnosticsDifferentialTest`。
`--check` → **30** 份 0 stale。

**判据**：`env -u PYTHONPATH ./gradlew :front-native314:test --rerun-tasks` → **527** 例全绿
（tokenizer 31 + parser 81 + ast-text 11 + `AstParser` 7 + parser 模式 5 + symtable 52 +
原生代码 141 + 编译模式 16 + 解释器接缝 153 + 诊断 **30**）；`./gradlew check` 全绿；
六个 `--check` 生成器全部 0 stale。

**已具名分歧**：

- **无效转义序列**：`"\d"` 一类由 tokenizer 层经 `warnings` 发出（`ast.parse` 即触发），本片
  未在 tokenizer 建模，语料不覆盖。
- **`finally` 体内 `def`/`class` 的符号消费**：`try ... finally` 的 finally 体会生成两份代码
  （正常路径与异常路径），而函数/类符号在第一次生成时已被 `takeFunctionEntry`/
  `takeClassEntry` 消费，第二份报 `IllegalStateException`。这是 5b 以来的既有限制，不是 7c
  引入；因此「嵌套函数内的 `return` 不告警」只能由预扫描逻辑保证，无法用可编译语料锁定
  （warn 语料里删除了这一例，保留循环抑制 `16_finally_nested_loop`）。**切片 7d 已修复**，
  该语料以 `19_finally_nested_function` 恢复，见 §4.18。
- **默认参数与函数体的告警顺序**：本前端先编译函数体、再编译默认参数，两者都告警时顺序与
  CPython（默认参数在函数体之前）相反；消息与行号相同，语料不含该类混合顺序。
- `except*` 内 `return`/`break`/`continue` 仍以既有 `CompileError` 拒绝（消息/列不是
  CPython 的 `SyntaxError` 形状），未纳入本片。

### 4.18 切片 7d：`finally` 体内的定义复用（2026-11-20，已完成）

**缺陷**：finally 体按退出路径生成多份（正常路径、异常路径，以及 `return`/`break`/`continue`
从 try 块离开时的 cleanup 站点），每份都会重新访问同一棵 AST 子树；而 `Scope` 用
`usedFunctions` 把 `takeFunctionEntry`/`takeClassEntry` 取到的条目标记为已消费，第二份再取
就抛 `IllegalStateException`，导致 `finally:` 里直接写 `def`/`class` 无法编译（7c 记录）。

**修法**（只改 `Compiler`，`runtime` 与默认执行链未动）：

- `Scope` 增加按 **AST 节点身份** 的绑定表：`entryByNode`（函数/类/类型参数/类型别名/类型变量
  共用）、`annotationByNode` + `annotationResolved`。同一节点第二次访问直接拿回第一次绑定的
  `Symtable.Entry`；同一作用域里的同名多次定义仍是不同节点，各绑各的条目，重定义语义不变。
- `Compiler` 增加 `codeByEntry` 与 `annotationByEntry`：`functionCode`、`classCode`、
  `annotationCode` 以条目为键缓存产物。CPython 每个 STE 只产出一个 code object，两份 finally
  代码引用同一个 `LOAD_CONST` 槽；不缓存会得到两个相等但不同的 code object（`co_consts` 重复），
  且第二份还要重新消费子条目。
- 默认参数、装饰器、闭包元组仍在两份代码中各自重新发射——与参考一致（3.14 实测：`deco` 与
  `LOAD_DEREF`/defaults 在两份里都出现，`<lambda>`/`g`/`C` 的 code object 只出现一次）。

**语料与判据**：

- 新增 `code/corpus/ok/112_finally_nested_def.py`（probes `r1`–`r4`）：finally 内带注解与默认值的
  `def helper(...)`、`class Box`，以及异常路径上的 `def nested()` + `global`；正常与异常两条
  退出路径都被运行时探针覆盖。基准由 `generate_code_expected.py` 生成。
- 恢复 7c 删掉的「嵌套函数内 `return` 不告警」：`code/diagnostics/corpus/warn/
  19_finally_nested_function.py`（必须编译成功且 warn 列表为空）；诊断语料 30 → **31**。
- `env -u PYTHONPATH ./gradlew :front-native314:test --rerun-tasks` → **530** 例全绿（原生代码
  142 + 解释器接缝 154 + 诊断 **31**）；`./gradlew check` 全绿；六个 `--check` 生成器全部
  0 stale（code **136** 份、diagnostics **31** 份）。

**仍具名分歧**：PEP 695 generic 定义若出现在 finally 体内，其辅助 code 走 `buildAuxCode`
而不是条目缓存，可能产生相等的重复 code object（只能靠自省 `co_consts` 观察）；本片未加语料。

### 4.19 切片 8a：`compile()` 面与 `eval`/`single` 位置归一化（2026-11-20，已完成）

**范围**：新增 `Native314SourceCompiler`（`SourceCompiler` 的原生实现，`INSTANCE` 单例），七个
入口接到已完成的 tokenizer/parser/symtable/generator：`compile`/`compileBytes`/
`compileExpression` 返回 `NativeCode`；`parseAst`/`parseAstBytes`、`symtable`/`symtableBytes`
复用 `Native314AstParser` 与 `Symtable`；`compileAst`/`rebuildAst` 明确拒绝
（`NotImplementedError`），留给 8b——树以构造文本跨接缝，回读需要 CPython 编译器的 ASDL 必填
字段校验表。`func_type` 与 `_feature_version != -1` 仍以 `ValueError` 拒绝；
`PyCF_TYPE_COMMENTS` 与 `optimize > 0` 忽略，与 `Native314AstParser` 同口径。

**错误映射**：`CompileError` 中以 `" is not implemented until slice 5b"` 结尾的是生成器尚未实现
的构造 → `NotImplementedError`；其余（`except*` 内离开）→ `SyntaxError`，位置取
`CompileError` 的字节列。`SourceRefused.python()` 增加 `NotImplementedError` 分支。

**`eval`/`single` 的偏移归一化**：tokenizer 对所有模式都补尾换行（`tokenize` 的表面行为），而
CPython 的 eval/single 不补。`ParseError` 新增 `EndOfInput { NONE, ENDMARKER,
IMPLICIT_NEWLINE }`，`syntaxError()` 按出错 token 打标，`Parser.evalReport` 只在 eval/single
入口归一化：ENDMARKER → `lineno-1`、`offset`/`end_offset` 归 0、`text` 取该物理行；落在隐式
NEWLINE 上同理；exec 不动。与 3.14 实测一致：`""`→`0/0/""`、`"\n"`→`1/0/"\n"`、
`"1 +"`→`1/0/"1 +"`、`"1 +\n"`→`4/5`、single `"if 1:"`→`5/-1`。

**single 的“多余语句”定位**（本轮收口）：CPython `pegen.c` 的 `bad_single_statement` 在解析
成功后回看缓冲区，若还有非空白/注释内容，就以 `tokens[mark-1]`（结束第一句的 NEWLINE）报
`multiple statements found while compiling a single statement`。原实现把位置固定为 `1/1/1/1`。
现在 `Parser.interactive()` 记录第一句后消费的 token，失败时以它定位；NEWLINE 若跨行尾注释，
起点取 `#`（CPython 的 NEWLINE token 覆盖注释），故 `total = 0  # c` 报 `offset 12 /
end_offset 16`。另一方面交互文法是 `single_compound_stmt NEWLINE`，复合语句后的多余 token 在
解析阶段就失败，报普通 `invalid syntax`（`if 1:\n    pass\ntotal = 0` → `3/1/3/6`），不是
multiple-statements 消息；两条路径现在都按参考分流。

**语料与判据**：

- 新增 `compile/corpus/ok/` 6 份（eval/exec、三种模式、bytes、symtable、错误字段）与 `err/`
  1 份；基准由新生成器 `generate_compile_expected.py` 产出。`CompileSurfaceDifferentialTest`
  安装 `Native314SourceCompiler.INSTANCE` 后用 `PyRuntime.exec` 真执行：ok 逐 probe 比 `repr`，
  err 比类型与消息（`PyRaise` 不带行号）。
- `ok/06_syntax_error_fields.py` 以探针比较 eval/single/exec 的 8 个 `SyntaxError` 字段（含
  `"\n\n"` 这种纯空行），把偏移归一化钉在语料上。
- symtable single 语料 3 → 5（新增行尾注释、复合语句后多余语句各一份）；symtable 语料
  55 → 57。
- 门禁：`:front-native314:test --rerun-tasks` **543** 例全绿（7d 收口时为 530）；
  `./gradlew check` 全绿；七个生成器 `--check` 全部 0 stale（code 136、diagnostics 31、
  parser 97、symtable 57、compile 7 等）。

**具名分歧**：

- 纯空白未终止输入：`compile("  ", ..., "eval")`/`"single"` 我们报 `SyntaxError`
  `1/0/1/0`、`text="  "`，CPython 报 `IndentationError`、`offset 2`/`end_offset -1`。根因仍是
  tokenizer 统一补尾换行，eval/single 无法区分“真换行”与“补出来的换行”；收敛需要给 tokenizer
  增加按模式的尾换行开关（会牵动 `tokenize` 表面），本轮不动。
- `compile(ast_object)` / `ast.fix_missing_locations` 的树面留 8b。

### 4.20 切片 8b：树面 `compileAst`/`rebuildAst`（2026-11-20，已完成）

**范围**：`Native314SourceCompiler` 的 `compileAst`/`rebuildAst` 不再是 `NotImplementedError`。
新增 `TreeSource`：把运行时写出的构造文本用本前端自己的 parser 读成值模型，再按 CPython 3.14
生成代码的两段语义走一遍——先逐字段 `obj2ast_*`（缺失、`None`、类型错误的消息与检查顺序照抄），
整棵树转换完后跑 `_PyAST_Validate`（`VALIDATE_POSITIONS`、上下文传播、常量合法性、赋值目标、
match/type_param/comprehension/arguments 等规则）。`compileAst` 把结果交给既有 `Compiler` 生成
`NativeCode`；`rebuildAst` 把规范化后的树写回构造文本（`Ast.constructorText`）：字段按 ASDL 顺序
全写、属性全写、float 用 `1e999`/`(1e999-1e999)`、tuple/frozenset 常量分别带单项逗号与
`frozenset({...})`。`SourceRefused.python()` 增加 `OverflowError`。

**默认值**：`obj2ast_*` 读不到实例属性时落到类属性，而运行时写出的文本只含实例属性，所以读取
端自己补：列表字段 `[]`、可选字段 `None`、`int?`（仅 `ImportFrom.level`）`0`、stmt/expr/
excepthandler/arg/keyword/alias 的 end 缺省取 start；pattern/type_param 的 end 必填。
`Name`/`Attribute`/`Subscript`/`Starred`/`List`/`Tuple` 的 `ctx` 在 CPython 里是构造器补
`Load()`（不是类属性），文本缺 `ctx` 时按 `required field "ctx" missing from Name` 报错。

**语料与判据**：

- 新增 `compile/corpus/ok/07_tree_compile.py`（probes r1–r9）：Module/Expression/Interactive
  三种根往返后执行；end 缺省归一化；可选与列表字段归一化；tuple/`inf`/bytes/complex 常量跨接缝；
  `ImportFrom.level` 缺失归一化为 0、相对导入保持 1；重建后的 Expression 仍可求值。
- 新增 err 10 份（02–11）：根类型不匹配（Module/Expression、stmt/Module）、空 body、空 targets、
  `lineno=None`、identifier 为 `None`、Store ctx 用在 Load、Compare ops 数量不符、行范围非法、
  `id="None"`；类型与消息与 3.14 一致。
- 语料只经 `compile(src, ..., 1024)` 取树再回灌：运行时没有公开的 `ast` 模块，手搓节点不可用。
- 门禁：`:front-native314:test --rerun-tasks` **554** 例全绿（8a 为 543）；`./gradlew check`
  全绿；七个 `--check` 生成器全部 0 stale（compile 基准 18 份 = ok 7 + err 11）。

**仍具名分歧**：

- `func_type` 树（`ast.FunctionType`）仍拒绝，与 parser 不接受 func_type 源文本同口径。
- `_feature_version != -1` 仍 `ValueError`（树面参考实际忽略它）。
- `PyCF_TYPE_COMMENTS`、`optimize > 0` 忽略，与 `Native314AstParser` 同口径。
- 运行时 `_ast` 构造器不补 CPython 3.14 的默认值（最明显的是 `Name` 等六个节点的 `ctx=Load()`），
  所以从 `ast.Name(id="x")` 这类「构造后不再补字段」的对象出发会在本侧报
  `required field "ctx" missing from Name`。建树与写文本都在运行时，属 `_ast` 缺口，不在 8b。

### 4.21 切片 9：自有 `JY3C` 缓存（2026-11-20，已完成）

**范围**：新增 `NativeCodeCache`（`CodeCacheFormat` 实现）。`encode` 只接受 `NativeCode`，其余
`PyCode` 返回 null；`decode` 对非 `JY3C` 前缀返回 null。头部沿用运行时的四字节标记 `JY3C`，
版本为 **2**——native 体存 `co_varnames`/`co_cellvars`/`co_freevars`，Stage A 存 localsplus 的
名字与 kinds，版本号让两种布局互相拒绝而不是误读。

**写入内容**：`argCount`/`posOnlyArgCount`/`kwOnlyArgCount`/`stackSize`/`flags`/`firstLine`、
file/name/qualName、字节码与 line/exception 表、三张名字表、常量池、`names`。常量 tag 覆盖
None/True/False/Ellipsis/int（`BigInteger` 变长）/float/complex/str/bytes/tuple/frozenset/
嵌套 `NativeCode`；字符串 UTF-8 带字节长度，计数拒绝负数，字段长度超过剩余字节报截断，未知 tag
与无法编码的常量类型直接报错。解码重建 `NativeCode`，嵌套体递归。

**判据**：新增 `NativeCodeCacheTest`（5 例）：字段级往返（含嵌套 `inner` 与 `cellvars`/
`freevars`）、全部常量 tag 往返（NaN、-0.0、超长 int、bytes、tuple、frozenset、嵌套 code）、
解码后的代码执行结果与原件一致、外来前缀不读、版本不符与截断的报错文本。门禁：
`:front-native314:test --rerun-tasks` **559** 例全绿；`./gradlew check` 全绿；七个 `--check`
生成器 0 stale。

**不在本片**：缓存格式的安装点仍在 `embedding`，按可用性选择是 M5.3 切片 1；本片不切换默认链。

### 4.22 切片 10：`-m` 与 REPL 收口（2026-11-20，已完成）

**范围**：`jy3` 的六处编译调用（`-c`、stdin 两处、脚本、harness、缓存格式）原先硬编码
`Cpython314Compiler.compileUnit/compileFile`，使 `-m`/REPL 无法在原生前端下验证。本片把启动器
全部编译点接到运行时接缝：`PyRuntime` 新增公共 `compileLauncherUnit(String,String,String,int)` /
`compileLauncherBytes(byte[],String,String,int)`（无 flags/featureVersion，optimize 透传），
`start()` 改用已安装的 `SourceCompiler` 与 `CodeCacheFormat`。

**前端选择**：新增 `-Djy3.compiler=stage-a|native`（环境变量 `JY3_COMPILER` 次之），默认
`stage-a`；`native` 用反射取 `Native314SourceCompiler.INSTANCE` 与 `NativeCodeCache.FORMAT`，
因此 `embedding` 编译期仍不依赖 `front-native314`。未知名字写
`unknown compiler '<name>'; expected stage-a or native`，类不在 classpath 写
`the native front end is not on this classpath...`，两者都退出 2。`embedding` 测试作用域新增
`testImplementation(project(":front-native314"))`（默认装配的 `implementation` 依赖留给 M5.3 切片 1）。

**REPL**：`interact` 不再对终端直接返回，统一读同一输入流：空行结束一个块；已完整但末行缩进且
缓冲中存在以 `:` 结尾的行时继续等待空行（`single` 语义下 `def f():` + 体在空行前已可编译）；
`PyRaise` 的消息命中 `expected an indented block after`、`expected 'except' or 'finally' block`、
`was never closed`、`unexpected EOF while parsing`、`unexpected EOF in multi-line statement`、
`unterminated triple-quoted` 之一时视为待续；EOF 冲刷未完成块；`SystemExit` 照常结束进程，
其余错误打印 traceback 后继续。无参数且有终端时进入同一循环（原先走 `notImplemented`）。

**顺带修掉的两个真缺陷**：
- `Parser.parseInteractive` 漏调 `throwLexicalFailure()`，`compile("'''abc","<triple>","single")`
  在空 token 流上访问 `toks[-1]` 抛 `ArrayIndexOutOfBoundsException`；修复后错误的七个字段与参考
  逐项一致。
- `Compiler.comprehension` 把 `targets.size()+1` 当作 `LIST_APPEND`/`SET_ADD`/`MAP_ADD` 的深度，
  而 `{x for x, y in pairs}` 保存两个名字、只有一个迭代器，导致 append 越到未绑定槽位；
  append 深度改为 `generators.size()+1`，`SWAP` 仍用 `targets.size()+1`。

**判据**：新增 `NativeFrontEndLaunchTest`（3 例，均以 `-Djy3.compiler=native` 起子进程）：
REPL 会话（表达式、类 + `with`、生成器、`1 / 0`、`'still here'`、`try/except`、`match`）与参考
逐字节比 stdout 与退出码；`-m nativemod`（`__name__`/`__spec__.name`/`__file__`/`sys.argv[1:]`）
与 `-m pkg`（包 `__main__`）比 exit/stdout/stderr；未知编译器名退出 2 且 stderr 含提示。
新语料 ok/08（未闭合三引号与 f-string 的 SyntaxError 七元组）、ok/09（tuple target 的 set/list/dict
推导式与双 `for`）。门禁：`:front-native314:test --rerun-tasks` **561** 例全绿；`./gradlew check`
全绿；七个 `--check` 生成器 0 stale。

**具名偏差**：
- 不打印 `>>> `/`... ` 提示符（参考写 stderr 且由行编辑器重绘），REPL 差分只比 stdout 与退出码。
- 未完成输入靠参考自己的句子匹配；`@dec` 单独一行时原生报 `invalid syntax` 而参考等待，本片
  不区分，留作后续。

**不在本片**：默认编译器与缓存的按可用性装配（M5.3 切片 1）；REPL 的行编辑与历史。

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

### 5.1 切片 1：安装布局与 `sys.prefix`/`sys.path` 真值（2026-11-20，已完成）

**范围**：`stdlib` 子项目把参考安装的纯 Python 模块装配成源码树的 `Lib/`；
`embedding` 的发行版把它复制到 `lib/python3.14`；`jy3` 在两种布局下给出与参考相同的
`sys.prefix`／`base_prefix`／`exec_prefix`／`sys.path`，并让 `-S`／`-E`／`-I` 生效。判据 1、3、5
在这一片兑现；判据 2 的离线导入同片实测通过。

**实现**：

- `stdlib/tools/sync_lib.py`：按 `sys.stdlib_module_names` 选有 `<name>.py` 或
  `<name>/__init__.py` 的模块（恰 187 个、761 个文件、约 13.9 MB），排除 `__pycache__`；
  `--check` 用 SHA-256 报缺失/过期/多余。生成物 `Lib/` 进 `.gitignore`，与 `/lib-python/`
  同级对待：它是构建产物，不是提交物。参考解释器默认 `python3.14`，可由
  `-Pjy3.refPython` 或 `JY3_REF_PYTHON` 指定。
- `stdlib/build.gradle.kts`：`syncLib`／`checkLib`；`check` 依赖 `checkLib`（先同步再比对，
  避免并行时读到半成品）。
- `embedding/build.gradle.kts`：`installDist`/`distZip`/`distTar` 先 `:stdlib:syncLib`，
  distribution 把 `Lib/` 放到 `lib/python3.14/`；启动脚本注入 `-Djy3.prefix=$APP_HOME`。
- `jy3`：`Layout(prefix, execPrefix, stdlib)`。安装布局以 `-Djy3.executable=$APP_HOME/bin/jy3`
  的 `bin/..` 为前缀；源码树布局从 cwd 向上找 `Lib/os.py`，遇 `settings.gradle.kts` 停止，
  前缀为仓库根。`PYTHONHOME`（`-E`/`-I` 下不可见）按 `os.pathsep` 覆盖前缀，标准库在
  `<home>/lib/python3.14`。`sys.path` 顺序：首项（`-I` 丢弃）、`PYTHONPATH`（`-E`/`-I`
  不可见）、标准库目录、仅在目录存在且未给 `-S` 时的
  `<exec_prefix>/lib/python3.14/site-packages`。参考的 `python314.zip`、`lib-dynload` 不伪造。
- `PyRuntime.CommandLine` 增加 `ignoreEnvironment`，`sys.flags.ignore_environment` 与
  `isolated` 按 `-E`/`-I` 报告；`exec_prefix`／`base_exec_prefix` 读 `jy3.exec_prefix`。

**顺带修复（标准库可达后暴露的真实缺口）**：

- `string.templatelib` 不再在启动时预注册：参考里它是 Python 文件，预注册的桩会先占
  `sys.modules`，`import string.templatelib` 因而不会把子模块绑到父包上。无标准库的运行仍由
  `rebuild` 兜底。
- 新增 `_functools` 加速器（`partial`、`Placeholder`、`_PlaceholderType`）。参考的
  `functools.py` 在这三个名字可导入时用 C 版 `partial`；此前无标准库走 Java 版 `functools`，
  现在 `functools.py` 是真的，缺 `_functools` 会让 `partial()` 报 Python 函数的缺参消息而不是
  `type 'partial' takes at least one argument`。`reduce`／`cmp_to_key`／`_lru_cache_wrapper`
  故意不提供，让 `functools` 保留自己的 Python 实现。
- `annotationlib` 仍由运行时内建：参考的 `annotationlib.py` 依赖「任意 dict 子类可作函数
  globals」和 `function.__builtins__`，运行时尚未具备。内建版的 `__file__` 改为指向真实的
  标准库目录（`sys.path` 中含 `os.py` 的那一项），使 `del sys.modules['annotationlib']` 后
  重新导入的文件与先前的元数据一致。

**判据（实测）**：

- `installDist` 产物含 `<prefix>/lib/python3.14` 的 187 个模块；`PYTHONPATH`／`PYTHONHOME`
  清空后 `sys.prefix`／`base_prefix`／`exec_prefix` 均为安装根，`sys.path` 为
  `['', '<prefix>/lib/python3.14']`，`os.__file__` 在其中。
- 源码树布局（`-Djy3.prefix=<repo>`）下前缀为仓库根，`sys.path` 为 `['', '<repo>/Lib']`。
- `PATH=/usr/bin:/bin`、无 `PYTHONPATH`、`-Djy3.compiler=native` 时
  `import os, json, pathlib, dataclasses, asyncio` 成功——M5.1 挂账的「无标准库」缺口关闭。
- `-E` 忽略 `PYTHONPATH` 与伪 `PYTHONHOME`，`ignore_environment=1`；`-I` 另有
  `isolated=1`、`safe_path=True` 且丢弃首项与 `PYTHONPATH`；`-S` 不加入 `site-packages`。
- `StdlibDistributionTest`（差分）：安装布局与 `PYTHONHOME=<前缀> python3.14` 对拍
  `prefix`／`path`（按 `python314.zip`／`lib-dynload` 过滤）；源码树布局、离线导入、
  `PYTHONHOME`、`-E`/`-I`/`-S` 各一例。`:embedding:test` 全绿（含 427 例既有启动器语料）。

**具名偏差**：`PYTHONHOME` 指向不含 `lib/python3.14/os.py` 的目录时不报参考的致命错误，而是
按「无标准库」运行（`import os` 得 `ModuleNotFoundError`）。`site`／`ensurepip` 的判据 4 留给
下一片。

**下一片**：M5.2 切片 2（`site` 与 `ensurepip`，判据 4）。

### 5.2 切片 2：`site` 与 `ensurepip`（2026-11-20，已完成）

**范围**：判据 4 —— `site` 在启动期导入、`site.main()` 幂等、`ensurepip.version()` 读出自带
wheel；顺带把判据 6（替换 `Lib/` 不需要重建 jar）变成有测试证据的结论。切片 1 的启动顺序是
「首项、`PYTHONPATH`、标准库、手工加的 `site-packages`」；本片改成参考的顺序：「`site` 先跑，
首项后插」，并把 `site-packages` 交还 `site`。

**实现**：

- `jy3.start` 在 `warnings`（若有 `-W`）之后、插入首项之前导入 `site`；导入只发生在未给
  `-S` 时。`site` 自己的末行 `if not sys.flags.no_site: main()` 因此照常执行 `main()`。
  首项（脚本目录／`-m` 的绝对 cwd／`-c` 与 stdin 的 `''`）在 `main()` 之后再插入，所以
  `removeduppaths()` 看不到它——这正是参考把 `''` 留成 `''` 的原因；若先插入，`site` 会把它
  绝对化，`sys.path[0]` 就会与参考不同。
- `importPath` 只返回 `PYTHONPATH`（`-E`/`-I` 不可见）与标准库；不再手工追加
  `site-packages`。`site.addsitepackages()` 与 `.pth` 文件负责剩余部分，`-S` 因此真正等于
  「没有 `site`，也没有 `site-packages`」。
- `PyRuntime.insertSysPathFirst` 同时更新两处：活的 `sys.path` 列表（保持列表身份，只插入
  一个元素）和运行时用于 importlib 路径与模块来源的静态副本。`PyList.insert` 作为包内接口
  提供给启动路径，不新增 Python 可见的列表操作。`PyRuntime.commandLine()` 让 harness 也能
  读到本次启动的开关（此前 harness 固定按 `CommandLine.NONE` 构造路径，`-S` 在那里不生效）。
- `site` 导入失败只清除 `ImportError`（与参考一致）：`PYTHONHOME` 指向一个没有 `site.py`
  的精简前缀时，启动继续，不打印、不退出。

**顺带修复（同类「纯 Python 模块依赖先有某个模块／语法」的根因）**：

- **`sysconfig` 需要生成的 `_sysconfigdata_*` 模块**。`ensurepip/__init__.py` 顶部就执行
  `sysconfig.get_config_var('WHEEL_PKG_DIR')`，而 `sysconfig` 会 `import
  _sysconfigdata_<platform>_<os>`。这个模块是参考安装的构建系统写进标准库目录的生成物，
  **不在 `sys.stdlib_module_names` 里**，因此 `sync_lib.py` 按名字选模块时漏掉了它，表现为
  `import ensurepip` → `ModuleNotFoundError: No module named
  '_sysconfigdata__darwin_darwin'`。修法：`sync_lib.py` 额外复制标准库根目录下所有
  `_sysconfigdata_*.py`（生成物随参考安装走，与其余纯 Python 文件同源），`--check` 一并复核。
  运行时不为它写 Java 版：这套值描述的是参考构建，差分对拍以参考为准。
- **`site.py` 用了 PEP 758 的无括号 `except` 列表**。3.14 的 `site.py` 里有
  `except FileNotFoundError, PermissionError:`；原生解析器此前只接受带括号的异常元组，
  离线（`-Djy3.compiler=native`、PATH 无 `python3.14`）时在 `site.py:582` 报
  `SyntaxError: multiple exception types must be parenthesized`，连带整个离线启动失败。
  修法：`except`／`except*` 的类型位按逗号列表解析，构造与带括号写法相同的 `Tuple(Load)`；
  无括号形式带 `as` 时按参考报
  `multiple exception types must be parenthesized when using 'as'`，错误跨度从表达式首
  到名字末（参考的 `offset`/`end_offset` 是 8/38，不是 `as` 的列）。新增解析语料
  ok `12_except_no_parens.py`（普通列表、三元素、`except*`、带括号 `as` 对照）与
  err `71_except_no_parens_as.py`，基准重新生成。
- **`_sitebuiltins` 不需要内建**。切片 1 的经验是「纯 Python 模块会先要求某个内建模块
  存在」；这里核实后结论相反：3.14 的 `_sitebuiltins.py` 是纯 Python 且在 `Lib/` 里，
  顶层只导入 `sys`，`os`/`pydoc`/`_pyrepl.pager` 都在方法内延迟导入，所以
  `import _sitebuiltins` 直接读文件即可，加载顺序无需特殊处理。记录在此，避免下一片
  再为它加启动期注册。

**判据（实测）**：

- `StdlibDistributionTest` 九例，新增四例差分：`site` 启动期存在、`site.main()` 连调两次后
  `sys.path` 不变（与参考对拍，过滤 `python314.zip`/`lib-dynload`）；`-s`／`-I` 下
  `ENABLE_USER_SITE` 为 `False` 而 `site` 仍在 `sys.modules`；`ensurepip.version()` 与参考
  相同且形如 `26.2.2`；把整个 `lib/python3.14` 复制到可写前缀并加 `zz.pth` 后，
  `site-packages` 与 `.pth` 目录进入 `sys.path`、探针模块可导入，`-S` 下两者都不出现。
  该例同时是判据 6 的证据：行为由 `lib/python3.14` 的文件决定，jar 里没有 Python 模块。
- 复制前缀的差分例在参考与本运行时两侧都读同一份 `site.py`／`_sysconfigdata`，输出逐字相同。
- `:front-native314:test --rerun-tasks` 564 例全绿；`./gradlew check` 全绿；七个生成器
  `--check` 0 stale（解析基准 100 份）。

**具名偏差**：macOS 上参考是 framework 构建（`sys._framework` 非空），用户级
`site-packages` 落在 `~/Library/Python/3.14/lib/python/site-packages`；本运行时
`sys._framework` 为空，落在 `~/.local/lib/python3.14/site-packages`。两侧该目录都不存在，
`sys.path` 因此不受影响；不伪造 framework 身份。`PYTHONHOME` 指向没有 `site.py` 的前缀时
静默跳过 `site`，与参考清除 `ImportError` 的处理一致。

**下一片**：M5.2 判据 1–6 已全部兑现，切片 2 收口 M5.2；随后进入 M5.3 切片 1（编译器按可用性
装配）。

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

**切片起点**：M5.3 切片 1 = 编译器装配点改为「按可用性选择」；切片 2 = `-cp/--class-path`
（判据 4）。依赖 M5.1 可编译、M5.2 可导入。

### 切片 1：编译器装配按可用性选择

**实现**：新增 `embedding/src/main/java/org/python/util/FrontEnd.java`，作为
`PythonInterpreter` 与 `jy3` 共用的唯一装配点，两边不再各自写死一个编译器。

- 显式选择优先：`-Djy3.compiler`（空值视同未设）或 `JY3_COMPILER`，取值 `native` / `stage-a`。
  `native` 即使 classpath 缺 jar 也按原样报错，不静默回退；`stage-a` 直接交回，探测留给第一次
  编译——那正是 `CompilerUnavailable` 该出现的地方。
- 未指定时默认原生：反射取 `Native314SourceCompiler.INSTANCE` 与
  `NativeCodeCache.FORMAT`（只依赖 `SourceCompiler`/`CodeCacheFormat` 接口，缺 jar 得到一句话，
  而不是 `NoClassDefFoundError`）。
- 原生不在时才考虑 Stage A，且先确认参考解释器「真能跑」：新增
  `Cpython314Compiler.isAvailable()`，用与驱动相同的 `sys.version_info[:2] == (3, 14)` 探测，
  `PATH` 上的 3.13 不会被误认，输出被丢弃。
- 两者都不可用：`FrontEnd.Unavailable`（`IllegalStateException`）用一句话点名
  `front-native314` 缺失与 `python3.14` 不可运行，并给出 `JY3_REF_PYTHON` /
  `-Djython3.refPython` 的修法。它刻意**不是** `CompilerUnavailable`：判据 5 要求后者只属于
  显式 Stage A。
- `PythonInterpreter` 构造函数安装该装配，`exec`/`eval` 改走
  `PyRuntime.compileLauncherUnit`，于是与 `import`、`compile()` 用同一个编译器。源码不再出现
  `Cpython314Compiler`；编译失败以 `PyRaise` 里的 `SyntaxError` 到达调用方（此前是 Stage A 的
  `CompilationRefused`），与「Python 异常以 `PyRaise` 过界」的既有口径一致。构造之后再调用
  `PyRuntime.setSourceCompiler` 仍然覆盖，D2 未变。
- `jy3` 的静态字段不再预置 `Cpython314Compiler.COMPILER`；未知名字退出 2（用法错误），
  无可用装配退出 70（与 `CompilerUnavailable` 的既有状态一致）。
- `embedding` 把 `front-native314` 从 `testImplementation` 提升为 `implementation`：
  `installDist` 与测试子进程都带上它。`front-cpython314` 仍是编译期依赖，它退化为可选回退是
  判据 6，留给后续切片。

**判据 1/2/5 的证据（JUnit）**：

- `PythonInterpreterTest.theDefaultFrontEndIsTheNativeOne`：默认装配就是
  `Native314SourceCompiler.INSTANCE` 与 `NativeCodeCache.FORMAT`。
- `withoutAReferenceInterpreterExecEvalAndInvokeStillWork`：`jython3.refPython` 指向不存在
  路径时，`exec` / `eval` / `invoke` 均成功（判据 2）。
- `aCompilerHandedInAfterConstructionStillOverridesTheDefault`：构造后交入 Stage A、再把参考
  解释器指走，`exec` 抛 `CompilerUnavailable`——hand-in 确实覆盖了构造函数的默认（判据 1）。
- `aSourceThatDoesNotCompileArrivesAsTheSyntaxErrorTheReferenceRaises`：嵌入方的编译错误口径。
- `NativeFrontEndLaunchTest` 三例：无 `-D` 且无参考解释器时 `-c` 正常（判据 1、2 的 CLI 侧）；
  显式 `stage-a` 且解释器缺席时退出 70 并报 `CompilerUnavailable`（判据 5）；class path 去掉
  `front-native314` 且无参考解释器时，默认路径用一行说明两者都不可用。

**默认切换暴露并修掉的原生差异**（语料 101／102 与 err 26 钉住）：

默认从 Stage A 换成原生后，M1–M6a 语料里一些此前由参考编译器「兜住」的路径才第一次用原生
编译。下面每一处都先与 `python3.14` 逐行差分，再补进原生语料：

1. 解析器：`def f(a, b=1, /, c=2, d=3)`。CPython 3.14 允许 slash 之后再来一串带默认参数，
   `ParserExpr.parameters` 的 `slash_with_default` 分支原先只收一个，现在按 `param_with_default*`
   收（`01_ast_nodes_and_parse.py` 因此从「解析失败」变成「只差 `func_type` 模式」）。
2. 私有名 mangling：`Compiler.mangle` 在类体编译期间改写名字、属性、`import ... as` 绑定、
   `IMPORT_FROM` 与注解 key，`__x__` 形式不变；`co_name` 保持原文（13_slots、32_descriptor_protocol）。
   `__kwdefaults__` 的键也按同一规则 mangle（M6-c 切片 4：`class K: def m(self, *, __x=9)` 参考给
   `{'_K__x': 9}`）；泛型函数（PEP 695）不把私有上下文切到函数名，形参与函数体沿用所在类的
   mangle 上下文（`Symtable` 与参考一致；语料 113）。
3. `super()`：新增 `LOAD_SUPER_ATTR`（`name<<2 | twoArg<<1 | methodForm`）。门禁照参考实测：
   模块符号表里出现过 `super`（哪怕只读）就整个模块不用该指令；无参形式要求 `__class__` 是 FREE
   且 `co_varnames` 非空（10_super、11_super_attribute_form、121_super_book）。
4. 调用位的方法形 `LOAD_ATTR (name<<1)|1`：压 `[attribute, NULL]`，`CALL` 的 argc 仍只数显式实参
   （15_exceptions、24_group_names、39_add_note、73_oserror 一类）。
5. 内联推导式被闭包捕获的迭代变量：`DEF_COMP_CELL` 同时进 `co_varnames` 与 `co_cellvars`，
   prologue `MAKE_CELL`，循环体 `STORE_DEREF`（102_property_table）。
6. 类体内联推导式读外层函数的名字：`DEF_FREE_CLASS` 的符号照参考进 `co_freevars` 而不是
   `co_varnames`，闭包元组用 `closureFreeVars(code)` 组装（31_class_body_cells）。
7. `True & True` 是 `True` 而 `True & 1` 是 `1`：`PyBool` 的位运算三件在两侧都是 bool 时保持
   bool（68_bool_dictionary）。
8. 元组下标里的切片：`Keys()[1:3,]` 是 `BUILD_SLICE 2` 加 `BUILD_TUPLE 1`（161_memoryview_slice）。
9. **`finally` 里 `return`／`break` 的异常状态**：异常进入的 finally 副本在 `PUSH_EXC_INFO` 之后
   运行，从它退出必须把异常状态弹干净。新增 `FinallyStateCleanup`，在结构化退出点发
   `POP_TOP; POP_EXCEPT`（值在、状态在其下，和参考的 `POP_TOP; POP_EXCEPT` 同序）。漏掉时
   `try: raise ... finally: return` 结束后 `sys.exc_info()` 还能看到那个异常
   （`aReturnInAFinallyReplacesTheExceptionUnderway`）。
10. **文档字符串 dedent**：新增 `Compiler.cleanDoc`，对齐 `_PyCompile_CleanDoc`：tab 按 8 列展开、
    首行去前导空格、其后各行去掉「非空行里最小缩进」，换行按 `splitlines` 读（`\r\n` 存成 `\n`）。
    与 `inspect.cleandoc` 的关键差别是**不去掉首尾空行**、行尾空格保留；此前 docstring 原样入库，
    类/函数的 `__doc__` 带缩进，`__text_signature__` 也就切不出来（118_constructor_tables）。

**默认切换后仍走 Stage A 的参考编译器面**（`Jy3LauncherTest.REFERENCE_COMPILE_SURFACE`）：

1. M6a 的 `10_compile_modes_and_optimize.py`、`12_compile_ast_inputs.py`、
   `13_async_top_level_await.py` 逐字节比较 `co_code`、`optimize`、`func_type` /
   `_feature_version`、type comments 与顶层 `await`——正是 M5.1 记录的原生前端边界。
2. M3 的 `16_traceback`、`37_code_positions`、`123`–`128` 把代码对象和 PEP 657 位置表读回来：
   原生前端按语句/表达式记位置、异常表是自有四 varint 编码、跨清理的返回值放在隐藏的
   `.native_return` 快变量里，这些都能被 `dis` 式内省看到。`118_constructor_tables` 修好 dedent
   后归队默认原生。
3. `m3/uncaught` 的 `24/25/27`（生成器回溯）与 `43/44/46/47`（match 失败）只差 PEP 657 的
   `~~~^^^` 跨度：帧与行号一致，跨度粒度不同。
4. `m5/corpus/38_generator_frame_locals.py` 打印 `co_varnames`，隐藏的 `.native_return` 在那里
   可见；`m5/corpus/01_ast_nodes_and_parse.py` 要 `ast.parse(mode="func_type")`，原生解析器不提供。

**仍未处理的一处（记录，不阻塞本切片）**：

1. `def f(:` 的错误选择不同：参考报 `SyntaxError: invalid syntax` 指着冒号，原生报
   `'(' was never closed` 指着左括号。原生先把整段源码词法化，恢复过程到达 ENDMARKER 后，
   tokenizer 的括号错误压过了更靠后的语法错误；参考是惰性词法化，解析器在冒号处失败时还没读到
   EOF。这是 M5.1 错误消息面的遗留，对应 parity 用例暂时显式跑 Stage A，另加
   `theDefaultFrontEndReportsASyntaxErrorTheWayTheReferenceDoes` 覆盖默认路径的常见未闭合括号。

### 离线可用的模块面（核实）

用户要求写明的口径，实测与源码如下——**`Lib/` 只是纯 Python 标准库，不等于整套 CPython 标准库**：

- `Lib/` 由 `stdlib/tools/sync_lib.py` 生成：只复制 `sys.stdlib_module_names` 中带 `.py` 或
  `__init__.py` 的名字，另加生成的 `_sysconfigdata_*.py`；当前 188 个顶层条目。
  `_ssl.py`、`_socket.py`、`_json.py`、`_sqlite3.py` 都不存在——扩展模块不是文件。
- 扩展模块由运行时用 Java 实现：`PyRuntime` 的 `BUILTIN_MODULE_NAMES`（含 `_socket`、
  `_json`、`zlib`、`binascii`、`_hashlib`、`_sre`、`array`、`mmap`、`_datetime`、`_random`、
  `_csv`、`_struct`、`_codecs*` 等）加上启动时单独装入的 `_ssl`、`_posixsubprocess`、
  `select`、`pyexpat`。`_socket`、`_json` 来自模块表，`_ssl` 来自单独注册；三者都能在
  离线 `jy3` 上 `import`，`ssl`、`socket`、`json` 因此可用（已实测）。
- 不可用的是「纯 Python 文件在、它要求的扩展不在」的那一层，实测（`PATH=/usr/bin:/bin`、
  `JY3_REF_PYTHON` 指向不存在路径）：
  - `sqlite3` / `_sqlite3`：`Lib/sqlite3/dbapi2.py` 第 27 行 `from _sqlite3 import *` 失败；
    `_sqlite3` 未实现是既定决定（见 `docs/sqlite3-inventory.md`，替代为 `zxJDBC`）。
  - `ctypes`（`_ctypes`）、`lzma`（`_lzma`）、`bz2`（`_bz2`）、`curses`（`_curses`）、
    `tkinter`（`_tkinter`）、`readline`、`tracemalloc`（`_tracemalloc`）、`cProfile`
    （`_lsprof`）均 `ModuleNotFoundError`。
  - 顶层 `import` 成功不等于能力齐全：`dbm`、`multiprocessing`、`queue`、`uuid`、`decimal`
    都能导入，但对应的 `_dbm`/`_gdbm`、`_multiprocessing`、`_queue`、`_uuid`、`_decimal`
    缺席，走到依赖它们的路径才会失败。
- 结论：判据 2/3 的「无 `python3.14` 可运行」只承诺 Java 模块表覆盖到的路径；离线模块面比带
  CPython 时窄，窄在扩展模块。把这条写明，避免把 `sqlite3` 这类既有缺口误记为 M5.3 的回归。

**本切片门禁**：`./gradlew :embedding:test`（607 例）、
`env -u PYTHONPATH ./gradlew :front-native314:test --rerun-tasks`（570 例）、`./gradlew check`、
七个生成器的 `--check`（0 stale）。`-cp/--class-path`、无 `python3.14` 的 `-m`/REPL 与判据 6 的
`front-cpython314` 可选化留给后续切片。

### 切片 2：`-cp`/`--class-path`（判据 4，已完成）

**语义**：CPython 没有 JVM class path，所以这是本启动器自有选项，含义与 `java -cp` 相同，只是
作用于 `jy3` 随后运行的程序：条目可以是 class 目录或 jar，多个条目用 `File.pathSeparator` 分隔；
`-cp p` 与 `--class-path p` 同义，另接受 GNU 形式 `--class-path=p`；选项可重复，按出现顺序累积。
不存在的条目被跳过而不是报错——`java -cp` 就是这样，class path 是「去哪里找」的清单，不是承诺。

**实现**（三处，缺一不可）：

1. `jy3` 的选项循环收集条目，`start(...)` 在 `JavaInterop.install()` 之后、任何程序导入之前交给
   互操作层。`-c`、`-m`、脚本、stdin、REPL 五种程序形式都经过这里，所以不必在每个分支重复。
2. `JavaInterop.addClassPath(List<String>)` 是唯一的公开入口，负责把条目递给索引。
3. `PackageIndex.addClassPath` 同时补两半：把条目扫进包索引（目录用 `Files.walk`、jar 用
   `JarFile`，与 `java.class.path` 的扫描同一套 `readEntry`），并构造一个父加载器为互操作自身
   loader 的 `URLClassLoader`，`load(...)` 改走它。索引若已构建，则立即扫描新条目并清空
   `members` 缓存（星号导入会缓存包名）；条目 URL 累积，供后续调用复用。
   这也把类注释里原先写明的边界——「运行期自建 loader 的类对索引不可见」——变成一个有 API 的
   显式回答。

**判据 4 的证据（JUnit）**：
`Jy3LauncherTest.theClassPathOptionLoadsAClassFromADirectoryAndFromAJar` 用
`javax.tools.ToolProvider` 把 `extras.lab.Answer` 编译到测试 class path **之外**的目录，再打包成
jar；同一段 `from extras.lab import Answer` 程序分别用 `-cp <dir>`、`--class-path <jar>`、
`--class-path=<jar>` 与 `-cp <dir>:<jar>`（一份路径分隔列表）运行，均输出 `42 42`。同一程序不带
选项时退出 1 并报 `No module named 'extras'`——这条对照排除「类其实从测试 class path 漏进来」的假绿。

**运行时不存在「原生编译失败就悄悄回退 Stage A」**（用户要求核实，结论：不存在）：

- 装配只在 `FrontEnd.assembly()` 发生一次，输入是 `-Djy3.compiler` 或 `JY3_COMPILER`。默认反射取
  原生；原生缺失且 `Cpython314Compiler.isAvailable()` 才选 Stage A，否则
  `FrontEnd.Unavailable`。这是**选择**，不是失败后的重试。
- 运行期编译入口只有 `PyRuntime.compileUnit` / `compileBytesUnit` / `compileExpression` /
  `symtableText` 等，全部直接调用已安装的 `sourceCompiler`；失败经 `SourceRefused` 转成 Python
  `SyntaxError`，没有任何 `catch` 分支换编译器重跑。
- `front-native314` 的 `main` 源码中没有对 `org.python.front.cpython314` 的引用（检索为空），
  它既不知道也无法调用 Stage A；全仓 `Cpython314Compiler.COMPILER` 只出现在 `FrontEnd` 的
  Stage A 装配与显式选择 Stage A 的测试里。
- 因此 `REFERENCE_COMPILE_SURFACE` 是**测试侧显式分类**：测试按名单把启动器换成
  `-Djy3.compiler=stage-a`（子进程再加 `JY3_COMPILER=stage-a`），产品默认路径完全不受影响。

**`REFERENCE_COMPILE_SURFACE` 的上界**（防止名单扩张成事实上的默认）：

- 只收「参考编译器自身产物」的可执行断言：`co_code` 字节、code object 字段、PEP 657 跨度、
  `func_type`/`_feature_version`、type comments、顶层 `await`——即 `dis`/`inspect` 能读到的
  编译器形状。
- **不收程序行为差异**。任何「同一程序输出不同」的情况必须修原生实现或登记为已知缺口，不得以
  进名单收场；名单每一项都要在本节写明原因（现有四组即按此登记）。
- 新增一项前只问一个问题：这是不是「参考编译器自己的形状」？不是就不进。名单只允许随上述面
  扩大，不随语料数量增长。

**上一片删除语料的补登记**（不留暗账）：

- 文件：`front-native314/src/test/resources/code/corpus/ok/100_import_dotted_alias.py` 及其
  `expected/ok/100_import_dotted_alias.jsonl`。
- 原断言：`import a.b.c as x` 在 code object 层的解构链——`IMPORT_NAME a.b.c`、逐级
  `IMPORT_FROM`、`SWAP`/`POP_TOP`，以及最终别名绑定到 `x`。
- 为什么在计划内无解：原生语料 harness 是裸的（脚本 + stdin/stdout，无标准库、无可导入的
  `a` 包），脚本第一条 `import a` 必然 `ModuleNotFoundError`，与编译器正确与否无关。为一条
  指令形状去造 fixture 包，会把「编译器语料」变成「导入系统语料」；该行为已由运行期导入路径
  覆盖。
- 现由何处覆盖：`embedding/src/test/resources/m4/corpus/04_from_imports.py` 的
  `import pkg.sibling as sibling_alias`、`from pkg.sibling import ...` 与 `import pkg.sibling`
  三组断言，跑在真实包树上，并逐行对照 `python3.14`。
- 删除后语料计数与七个生成器的 `--check` 一致；清单中不再有该项，避免「消失即无事」。

**本切片门禁**：`./gradlew :embedding:test`（608 例）、
`env -u PYTHONPATH ./gradlew :front-native314:test --rerun-tasks`（570 例）、`./gradlew check`、
七个生成器的 `--check`（0 stale）。判据 3 的「无 `python3.14` 跑 `-m`/REPL」与判据 6 的
`front-cpython314` 可选化留给后续切片。

### 切片 3：M5 总账（2026-11-20，已完成）

**做法**：同一构建（`./gradlew :embedding:installDist`）、同一天，17 套回归分别在原生与
Stage A 下跑 `-m test <suite> -j1`（`env -i PATH=...`，Stage A 的 PATH 额外带
`/opt/homebrew/bin`，环境变量 `JY3_COMPILER=stage-a`），再按每例的 START/结果行重建名单，
**逐测试名**比对两份名单；只有名字与结果都在才算一致，套级计数相同不算。

**17 套逐数（原生，ran/ok/fail/err/skip）**：

| 套 | 原生 | Stage A | 差异 |
|---|---|---|---|
| test_io | 675/513/85/57/20 | 675/514/84/57/20 | `CBufferedReaderTest.test_threads` |
| test_bytes | 325/298/6/8/13 | 同 | — |
| test_str | 139/120/2/10/7 | 同 | — |
| test_memoryview | 171/124/0/27/20 | 同 | — |
| test_array | 893/809/14/42/28 | 同 | — |
| test_re | 166/129/21/12/4 | 同 | — |
| test_csv | 134/130/0/0/4 | 同 | — |
| test_tarfile | 768/426/8/1/333 | 同 | — |
| test_socket | 749/198/8/24/519 | 同 | — |
| test_ssl | 207/102/42/29/34 | 207/101/42/30/34 | `ContextTests.test_sni_callback_race` |
| test_os | 385/171/11/11/192 | 同 | — |
| test_descr | 163/145/4/6/8 | 同 | — |
| test_class | 42/39/1/0/2 | 同 | — |
| test_types | 128/124/0/2/2 | 同 | — |
| test_json | 225/224/0/0/1 | 同 | — |
| test_runpy | 40/28/0/12/0 | 同 | — |
| test_importlib | 335/297/0/0/38 | 同 | — |

15 套零差异；两处差异都已定性为**非前端缺陷**（下两条）。原生重测的数字与旧记录逐数一致。

**差异 1：`test_io.CBufferedReaderTest.test_threads`（运行时竞态，不属 M5 面）**

- 现象：20 个线程共享同一个 `io.BufferedReader(io.FileIO(path,'rb'), 8)`，按 `1`/`19` 交替
  `read`；参考得 1000×256 字节，本运行时偶得 999。
- 复现：把上面的程序单独跑 5 次，**原生与 Stage A 各 5/5 全部丢字节**（原生 999 != 1000）。
  这排除了「前端编错」：两个编译器生成同一程序后行为一致，问题在
  `runtime/.../BufferedReader` 的填充/消费临界区。
- 处置：作为**运行时具名待办**登记，不混入 M5 记账；Stage A 那次 ok 只是线程调度把它躲过去，
  不代表已覆盖。

**差异 2：`test_ssl.ContextTests.test_sni_callback_race`（原生 ok 是空跑）**

- 该测试的 `deadline = time.monotonic() + 0.1` 在 worker 进入前就耗尽：实测
  `run_concurrently` 本身耗约 100ms，而 worker 比 deadline 晚 0.6–2ms，循环体**零执行**，
  于是「没有错误」被记成 ok。
- 原生侧 `_wrap_bio` 还没接线，这条路径走不到实际的 SSL 对象，所以真正的结论是
  **未覆盖**，不是「原生更好」。Stage A 在该测试上报 error 属于接线缺口的暴露。
- 处置：登记为具名边界，文档注明「原生 ok 是空跑」，避免以后被当成已覆盖。

**默认切换暴露并就地修掉的真缺陷**（本切片一起提交）：

1. **async-for/comprehension 栈平衡**（`Compiler.java`）：推导式内的 `stackBase` 按保存值恢复；
   async-for 的 `JUMP_BACKWARD_NO_INTERRUPT` 回跳到 `SEND` 而不是 `GET_ANEXT`；`asyncForStatement`
   拆开异常路径与恢复路径的 handler。修前 `asyncio` 语料在原生下炸栈，修后与参考一致。
2. **字符串转义解码错误**（`Literal.java`/`Peg.java`/`ParserExpr.java`/`Parser.java`）：位置按
   「转义起点 .. 解码器最后消费的字符」的升码点下标计算，源码中非 ASCII 字面字符每字符按
   `\UXXXXXXXX` 拼写计 10（每码点 +9）；消息形如
   `(unicode error) 'unicodeescape' codec can't decode bytes in position S-E: <detail>`，
   bytes 的 `\x` 为 `(value error) invalid \x escape at position N`。21 例对拍全部一致
   （两例只差 `SyntaxWarning`）。
3. **`single` 模式的块内展示与 `sys.displayhook`**：判据是「模块作用域」而非「第一层」——
   `with`/`if`/`for` 块内的表达式语句也展示，函数/类体内不展示；运行时 `INTRINSIC_PRINT`
   改为调用 `sys.displayhook`（`None` 不调用），替换 hook 后生效。`singleprobe.py` 7 例与参考
   `IDENTICAL`。
4. **`-i` 接管道 stdin**（`jy3`）：参考的 `Py_FdIsInteractive` 在 `-i` 下对管道也答 yes，因此
   stdin 直接进交互循环，不再先整程序编译、跑完再续交互。
5. **`os.sendfile` 的 `headers`/`trailers`/`flags`**（`PosixModule`/`SocketModule`）：按
   「头块 → 文件字节 → 尾块」各做一次非阻塞写，短写即返回已写字节数；非零 `flags` 抛
   `NotImplementedError`。`SocketModule.writeFdOrBlocked` 把 EAGAIN 归一为 -1。

**297 名普查**（`-m test` 逐模块名单，默认原生 vs Stage A）：

- 结果 **240 OK / 55 ModuleNotFoundError / 2 SKIPPED**，两编译器逐模块零差异。
- 与切片 80 的 `239/56/2` 相比只多 1 名：`_functools`（M5.2 切片 1 新增的加速器）由
  `ModuleNotFoundError` 转 `OK`，缺的名额同步减一；其余名字与结果不变。
- 55 个缺失全部是 C 扩展支撑模块或平台模块，属既有具名边界；没有「原生能导入、Stage A 不能」
  或反向的模块。

**两条旧记录过期更正**（不留暗账）：

- `test_runpy` 旧记录 `40/38/0/2` → 现 `40/28/0/12`。差的 10 例来自切片 80 起「导入系统不写
  `.pyc`」的具名边界（`make_legacy_pyc` 一族），不是回归。
- `test_importlib` 旧记录 `304/297/0/0/7` → 现 `335/297/0/0/38`。测试数增加来自参考标准库随
  3.14.10 更新；31 例差异全部是 `_testmultiphase` 等 C 扩展缺失导致的 skip。

**判据状态**：§3.1 七条全部实测通过——判据 3（无参考 REPL/`-i`）与判据 6（无参考
`compile/eval/exec/-m`）在本轮补测后由「待做」改为「已兑现」；判据 6 只剩
`front-cpython314` 可选化这一打包面（切片 4）。

**本切片门禁**：`./gradlew :front-native314:test --rerun-tasks`（572 例）、
`./gradlew :embedding:test`（`env -u PYTHONPATH`，608 例）、`./gradlew check`、七个生成器
`--check`（0 stale）。

### 切片 4：Stage A 可选化（2026-11-20，已完成）

**目标**：兑现判据 6 的打包面——默认运行路径不再需要 `front-cpython314`，它退化为
`-Djy3.compiler=stage-a` 才用到的可选回退模块。

**做法**：

- `embedding` 对 `front-cpython314` 的依赖由 `implementation` 改为 `runtimeOnly`，测试源集单独
  保留 `testImplementation`（嵌入测试仍要直接点名 Stage A 的异常类型）。
- `FrontEnd` 不再静态引用 `Cpython314Compiler`/`CodeCacheStream`，与原生前端一样按类名反射查
  找 `COMPILER`/`FORMAT`，并反射调用 `isAvailable()`/`executable()`：
  - 显式 `stage-a` 且 jar 不在 classpath：报
    `the Stage A front end is not on this classpath: front-cpython314 is missing, ...`（70）；
  - 默认装配在原生缺失时仍先问 Stage A 的可运行性，问法和文案不变。
- `jy3` 不再引用 Stage A 的嵌套异常类型：改 catch 运行时已有的 `SourceRefused`（Stage A 的
  `CompilationRefused` 与原生语法错误共用此基类）和新增的 `SourceUnavailable`
  （`CompilerUnavailable` 改为继承它，`advice()` 语义不变）。`abspath` 的两行实现随
  `absolutePath` 迁到 `jy3` 本地。

**证据**：

- 启动器测试新增两例：`theDefaultRunsWithTheStageAJarTakenOut`（从 classpath 去掉
  `front-cpython314`，`-c "print(1+1)"` 得 `2`、exit 0）与
  `stageANamedExplicitlyWithoutItsJarSaysItIsMissing`（同一 classpath 上显式 `stage-a` 得一句话、
  exit 70）。原有「两边都没有」「显式 stage-a 但解释器不可用」两例继续通过。
- 手工复核：`java -cp` 使用 `installDist/lib` 里除 `front-cpython314` 外的全部 jar，`-c` 正常。
- 门禁：`:embedding:test` 610 例（新增 2 例）、`:front-cpython314:test`、
  `:front-native314:test`、`./gradlew check`、七个生成器 `--check`。

**边界**：本切片只做到「默认路径不依赖它」；`front-cpython314` 仍随 `installDist` 发布
（`runtimeOnly`），因此 `-Djy3.compiler=stage-a` 在默认产物上照旧可用。把它从发布产物里彻底
移除是清单外 2（见下），不在本切片。

### 清单外 2：发布产物移除 Stage A jar（2026-11-21，已完成）

**目标**：`installDist`/`distZip`/`distTar` 的运行时 classpath 里不再有 `front-cpython314`，
`jy3` 主路径只用原生前端；Stage A 只保留「单独一个 jar、手工加 classpath」的可选形态。

**做法**：

- `embedding/build.gradle.kts` 删掉 `runtimeOnly(project(":front-cpython314"))`；`FrontEnd` 本来
  就按类名反射查找，主代码没有编译期依赖。`testImplementation` 保留——启动器测试把测试 class
  path 交给子进程，显式 `stage-a` 的用例仍能跑。
- Stage A 的可选形态就是模块自己的 jar：`./gradlew :front-cpython314:jar` 产出
  `front-cpython314/build/libs/front-cpython314-<version>.jar`；它不在任何发布产物的默认
  classpath 上。

**证据**（同一构建，`embedding/build/install/jy3`）：

- 三个产物里 `front-cpython314` 出现 0 次：`installDist/lib` 只剩 `embedding`、`runtime`、
  `front-native314`、`javainterop` 与 `python3.14/`；`unzip -l`/`tar tzf` 对 `jy3-*.zip`/`.tar`
  的匹配数均为 0。
- 不设 `PYTHONPATH`、只留 `PATH=/usr/bin:/bin:/usr/sbin:/sbin`：
  - `bin/jy3 -c "print(1+1)"` → `2`，exit 0；
  - 脚本（`dataclasses`/`csv`/`io`/`json`/`pathlib`/`datetime`/`collections`）输出与 3.14.10
    一致，exit 0；
  - `-c "import json, csv, dataclasses, collections, itertools, decimal, fractions, statistics,
    typing; print('imports ok')"` → `imports ok`，exit 0。
- 同一默认 classpath 上显式 `JY3_COMPILER=stage-a`：一句话
  `jy3: the Stage A front end is not on this classpath: front-cpython314 is missing, ...`，exit 70。
- 手工把 `front-cpython314-0.1.0-M0.jar` 加到 `-cp` 后，同一 `JY3_COMPILER=stage-a` 的
  `-c "print(1+1)"` → `2`，exit 0。
- 门禁：`:embedding:test` 610 例全绿（子进程走测试 class path，Stage A 用例不受影响）。

## 7. 建议顺序

1. **M5.1 先做最小闭环**：tokenizer → grammar → code object → 解释器，门是判据 1、2、4。
2. **M5.2 并行**：分发与 `sys.prefix` 不依赖新编译器，越早做越能暴露「模块在、依赖缺失」的真实缺口。
3. **M5.1 收尾**：判据 5、6、7（错误消息、`compile` 面、缓存）。
4. **M5.3 最后**：切默认编译器、补 `-cp`、移除离线对 `python3.14` 的依赖。
5. M6 各批次可在 Stage A 下继续推进；「纯 JVM 完成」按 M5.1 + M5.2 的口径记账。
