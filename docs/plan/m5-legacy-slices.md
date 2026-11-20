# M5 历史切片明细（编号 1–80，保留原编号）

> **编号说明**：M5 的目标是原生前端（见 [native-frontend.md](native-frontend.md)）。历史上 M5 的切片
> 1–80（2026-11-12 至 2026-11-17）实际花在 C 扩展、导入机与标准库装配上；按 2026-11-17 的新定义，
> 扩展模块主题归 **M6**，但历史编号**不回改**。原生前端的切片从 **M5.1 切片 1** 起重新编号。
> 本文件从 `PLAN.md` §3 的 M5 行、§3 的切片 39–46 补记、§3.3、§3.4–§3.36 原样迁出，事实未改。
> 逐切片一行一条的表格在 [PLAN-progress.md](../../PLAN-progress.md)；本文件保留长文叙述。

## 1. M5 里程碑行（原文）

| 阶段 | 目标 | 验收判据 | 量级 | 验收结果 |
|---|---|---|---|---|
| **M5** 原生前端（解耦、可推迟） | pegen4j 读 `Grammar/python.gram` 生成 Java + 3.12+ tokenizer 移植 + `symtable` + `NativeCode` 实现 D2 接口 | PATH 上无需 `python3.14`；`exec(str)`/REPL/纯 JVM 部署；与 CPython 语法错误消息对齐测试 | 8–16 周 | ✅ **切片 1 已达成并实测（2026-11-12）**：`_ast` 经既有注入面可用——`front-cpython314` 子进程用参考 `ast.parse` 产树、以构造器文本回传，runtime 用 `ast-bootstrap.py` 的 126 个节点类型重建（`_fields`／`_attributes`／`_field_types`／`__match_args__`／`PyCF_*` 与参考同值），`ast.parse`／`ast.dump`／`ast.literal_eval` 差分语料逐字节同解；`ast.unparse`（`enum`／`contextlib`）与 `ast.get_docstring`（`inspect`→`dis`→`_opcode`）具名留下。**切片 2 已达成并实测（2026-11-13）**：`_opcode` 落地，`import unittest` 完整导入。数值口径分两半：`opmap`／`opname`／`HAVE_ARGUMENT`／`EXTENDED_ARG`／`cmp_op` 不在 runtime 里另存一份，而由参考 stdlib 的 `_opcode_metadata.py`＋`opcode.py` 在运行时自行计算（runtime 只回答 `_opcode` 的谓词，不知道前端如何编码）；七个 `has_*` 谓词与 `get_intrinsic1_descs`／`get_intrinsic2_descs`／`get_special_method_names`／`get_nb_ops` 由 `runtime/tools/gen_opcodes.py` 从参考 3.14.10 解释器读出、生成进 `Opcodes.java`，`:runtime:checkOpcodes` 门禁同步，数值与参考逐位一致。`stack_effect`（需 per-opcode push/pop 计数）与 `get_executor` 仍具名未实现。为让 `import unittest` 走通，另补最小 `_signal`（`SIG_DFL`／`SIG_IGN`／`SIGINT`／`signal`／`getsignal`／`default_int_handler`，handler 表随模块实例、不跨 runtime 泄漏）、`functools.cmp_to_key` 与 `sys.flags.ignore_environment`；`m6a/corpus/09_unittest_minimal.py` 注册进 `Jy3LauncherTest.m6aCorpus()`，jy3 下真跑一个 `TestCase` 输出 `2 0 0 True`，与参考逐字节同解。**切片 3 已达成并实测（2026-11-13）**：七个判据目标在 `jy3 --harness`（`PYTHONPATH` 指向参考 3.14.10 stdlib）下逐个真跑，全部 0 例通过、都死在模块导入期——`test_exceptions`／`test_descr`／`test_fstring`／`test_types` 止于 `subprocess.py:106` 的 `_posixsubprocess`（4/7，fork/exec 属结构面）、`test_class` 止于 `test/support/__init__.py:2766` 的 `resource`（经 `skip_if_huge_c_stack`）、`test_builtin` 止于 `typing.py:32` 的 `_typing`、`test_generators` 止于 `bdb.py:20` 的 `sys.monitoring`。修前七目标共同的导入门槛是 `unicodedata`（`test.support.os_helper` 在 darwin 上必导入，7/7），本片补 `normalize`／`is_normalized`／`unidata_version`（`java.text.Normalizer`，版本 16.0.0）；`test_descr` 的 `_random` 缺口也一并落地（逐位同解 MT19937、可被 Python 子类化、`getrandbits` 多位与 `setstate` 语义按参考）。两处修复只把断点前移，未使任何目标进入用例执行。**切片 4 已达成并实测（2026-11-13）**：三个缺口逐个补上——① `_typing`：新建 `TypingModule`（`TypeAliasType`／`TypeVar`／`ParamSpec`／`ParamSpecArgs`／`ParamSpecKwargs`／`TypeVarTuple`／`Generic`／`Union`／`NoDefault`／`_idfunc`，8 张成员表、8 个构造器入口、值类与其拒绝句逐条对参考），`PyType` 增 8 个类型常量、`Members.VALUE_CLASSES` 增 8 条、`Constructors` 增 8 个分支、`Classes.canDeriveFrom` 放行 `Generic`、`PyRuntime` 注册 `_typing` 并计入 `builtin_module_names`；`typing.py` 第 606 行的 `_SpecialForm.__slots__` 含 `__doc__` 暴露 `Classes.buildClass` 用默认值覆盖成员描述符的缺陷，改 `putDefault` 后 `import typing` 越过 `typing.py:32`，`test_builtin` 停点前移到 `typing.py:2924` 的 `class SupportsAbs[T](Protocol)`（PEP 695 的 `CALL_INTRINSIC_1 7`，属语言特性缺口，留后续）；② `sys.monitoring`：`Monitoring` 只做 bdb 需要的账本半边（六个 tool id、`use_tool_id`／`free_tool_id`／`get_tool`／`clear_tool_id`／`register_callback`／`set_events`／`get_events`／`set_local_events`／`get_local_events`／`restart_events`、`events` 命名空间、`DISABLE`／`MISSING` 哨兵与各自拒绝句），不投递真实事件，`import bdb` 由此成功；③ `resource`：`ResourceModule` 交九个 `RLIMIT_*`、`RLIM_INFINITY`、`RUSAGE_SELF`／`RUSAGE_CHILDREN`、`getrlimit`／`setrlimit`（自有账本，soft>hard 按参考念 `current limit exceeds maximum limit`）、`getrusage`／`getpagesize` 与 `struct_rusage`。修后度量：`test_class` 停点由 `test/support/__init__.py:2766 import resource` 前移到 `test/test_class.py:859 from _testinternalcapi import has_inline_values`，`test_builtin` 由 `typing.py:32` 前移到 `typing.py:2924`，`import bdb` 成功（`bdb.Bdb`）；三份语料 `04_resource_limits.py`／`05_monitoring_api.py`／`06_typing_surface.py` 与参考逐字节同解并注册进 `m5Corpus()`，`./gradlew check` 1382 例 0 失败（+3）。**切片 5 已达成并实测（2026-11-13）**：`_posixsubprocess` 与它撑起的 `subprocess` 落地——JVM 无 fork/exec，`fork_exec` 以 `ProcessBuilder` 拼同样的调用：新建 `Fds` 进程内虚拟描述符表（`pipe`／`devnull`／`dup`／`retain`／`close`，每端 `byte[]` 缓冲，写端关后空读为 EOF、读端关后写为 `BrokenPipeError`，`retain` 使父进程按参考关掉 p2cread／c2pwrite／errwrite 时不拆泵），`PosixSubprocessModule.fork_exec` 按参考 22 参数收参（`close_fds`／`fds_to_keep` 无事可做、`restore_signals` 冗余、`cwd`／`env` 走 `ProcessBuilder`，三流映射 INHERIT／DISCARD／PIPE，`errwrite == c2pwrite` 时 `redirectErrorStream(true)`，三个 daemon 泵线程搬运字节，pid→`Process` 登记供 `waitpid` 收尸，启动失败按 errpipe 写 `Name:hex:message` 并交 255 状态假子进程），`SelectModule` 只导出 `select`／`error`／`PIPE_BUF` 使 `selectors.DefaultSelector` 落到 `SelectSelector`，`os` 补 `pipe`／`close`／`read`／`write`／`dup`／`waitpid`／`waitstatus_to_exitcode`、`open`（只认 `/dev/null`）与 `WNOHANG`／`WIF*` 宏，`io.open(fd)` 经 `Open.descriptorStream` 把 fd 包成二进制 `PyFileIO`（`PyIOStream` 补 identity hash、`octetsToWrite` 认 `memoryview`），`sys.audit` 为 no-op。语料 `m5/corpus/07_subprocess_run.py` 与参考逐字节同解（exit 0），`subprocess.run(..., capture_output=True)` 真跑 `/bin/echo`／`/bin/sh`／`/bin/cat`，拿到输出、stderr、退出码与异常类型；四个受影响目标（`test_exceptions`／`test_descr`／`test_fstring`／`test_types`）的断点由 `subprocess.py:106` 前移到 `py_compile.py:7` 的 `import importlib._bootstrap_external`；`./gradlew check` 1383 例 0 失败（+1）。本切片具名偏差：信号（`signal` 只有 `SIGINT`，其余 `SIG*` 与 `os.kill` 未实现，`Popen.kill()` 的异常清理路径会失败）、进程组／会话（`start_new_session`／`process_group`）、`preexec_fn`、`gid`／`gids`／`uid`／`umask`、仅标准三流可重定向（`pass_fds`／第 4 个 fd 与 `os.open` 的 `/dev/null` 以外都不可用）、`fcntl` 缺失使 `_USE_POSIX_SPAWN` 恒 False、pid 是 Java 进程的 pid。**切片 6 已达成并实测（2026-11-13）**：PEP 695 的 intrinsic 族落地——`CALL_INTRINSIC_1` 的 7／8／9／10／11（`INTRINSIC_TYPEVAR`／`PARAMSPEC`／`TYPEVARTUPLE`／`SUBSCRIPT_GENERIC`／`TYPEALIAS`）与 `CALL_INTRINSIC_2` 的 2／3／4／5（`TYPEVAR_WITH_BOUND`／`WITH_CONSTRAINTS`／`SET_FUNCTION_TYPE_PARAMS`／`SET_TYPEPARAM_DEFAULT`）；编号以参考 3.14.10 的 `dis` 实测为准（既有实现已占用 5／6，故不是任务书括号里的 4–8）。`TypingModule` 增 `Lazy` thunk 包装：bound／constraints／default／alias value 在定义时只存不跑，首次读 `__bound__`／`__constraints__`／`__default__`／`__value__` 才以 `format=1` 调用并缓存，故 `class C[T: Missing]`／`type Y = Missing` 定义成功、读取才抛 `NameError`；`INTRINSIC_SUBSCRIPT_GENERIC` 转 `typing._generic_class_getitem(Generic, params)`，`INTRINSIC_TYPEALIAS` 的三元组第二项为 `None` 时按空参数表处理；PEP 695 参数按参考硬编码 `__module__ == "typing"` 与 `__infer_variance__ == True`（`repr` 因此是 `T` 而非 `~T`），`PyFunction` 增 `__type_params__` 读写。`typing.py:2924` 的 `class SupportsAbs[T](Protocol)` 由此越过，`test_builtin` 断点前移到 `test/support/script_helper.py:36` 的 `importlib._bootstrap_external`。语料 `m5/corpus/08_type_params.py` 与参考逐字节同解（`class C[T]`、`type X = int`、`type Pair[T]`、`T = int` 默认、`T: int`／`T: (int, str)`、`def f[T]`、`**P`／`*Ts`、`Protocol` 子类、三条惰性 `NameError`），`./gradlew check` 1384 例 0 失败（+1）。具名偏差：泛型别名的下标（`Pair[int]` → `types.GenericAlias`）未接，仍按非泛型别名拒绝；thunk 只以 `Format.VALUE` 调用，`FORWARDREF`／`STRING` 两态未接。**切片 7 已达成并实测（2026-11-13）**：`importlib._bootstrap_external` 这道门槛按**路线 2**跨过——Java 侧同名模块的近似实现。理由两条：路线 1 要连带把 `_imp`／`_io`／`_thread`／`_warnings`／`_frozen_importlib` 与冻结模块的启动路径一起搬进本运行时，还得用它替换现有的 Java 导入器，单切片风险不可控；路线 2 是任务书明确许可的近似实现，且只交出 `py_compile`／`importlib.util`／`SourceFileLoader` 真正读的名字。新建 `ImportlibExternal`（`MAGIC_NUMBER`、`path_sep`／`path_separators`、四张后缀表、四个本运行时有类型的 loader 再导出、`_pack_uint32`、`_code_to_timestamp_pyc`、`_code_to_hash_pyc`、`_calc_mode`、`_write_atomic`、`cache_from_source`、`source_from_cache`、`decode_source`、`_get_sourcefile`、`_get_cached`）；`.pyc` 的载荷直接复用 Stage A 的 marshal 流——编译器本就用参考 `marshal.dumps` 产出 code，`Cpython314Code.marshalStream()` 把这串字节存下，`MarshalReader.readCode` 在 offset 0 时挂到顶层 code 上，于是两个头部写入函数只需拼 MAGIC＋flags＋mtime／hash＋payload，不必自写 marshal writer。`importlib.util` 改为接收已构造的 `_bootstrap_external` 并 `getAttr` 再导出 `MAGIC_NUMBER`／`cache_from_source`／`source_from_cache`／`decode_source`（同一对象，`is` 为真），`source_hash` 复用 `_imp.source_hash`（siphash13、magic token 作 key、8 字节小端）。`_imp` 补 `pyc_magic_number_token` 与 `source_hash`；`PyRuntime` 注册模块与 `importlib._bootstrap_external` 属性，补 `sys.implementation.cache_tag`（`cpython-314`）、`sys.pycache_prefix`（None）与 `sys.flags.optimize`（0）；`PySourceFileLoader` 补 `get_data`／`source_to_code`／`path_stats` 三个 `py_compile` 直接调用的方法。度量：语料 `m5/corpus/09_pyc.py` 与参考逐字节同解（缓存路径两态、三处 `is`、`_get_cached`、loader 类型、`get_data`、`path_stats`、时间戳 pyc 的头部与 `os.stat` 相符、哈希 pyc 的 flags=3 与 `source_hash` 相符）；并用参考解释器把 jy3 写出的两份 `.pyc` 逐一 `marshal.loads`，`co_filename` 与 stat／hash 校验均通过。断点：`test_exceptions`／`test_descr`／`test_fstring` 三者的模块导入**完整通过**（原先都止于 `py_compile.py:7`），`test_types` 前移到 `test_types.py:13` 的 `import _datetime`，`test_builtin` 由 `test/support/script_helper.py:36` 前移到 `socket.py:52` 的 `import _socket`（经 `unittest.mock` → `asyncio`）。`./gradlew check` 1385 例 0 失败。本切片具名偏差：无 `_classify_pyc`／`_validate_*_pyc`／`_fix_up_module`／`_bless_my_loader`，无 `FileLoader`／`SourceLoader`／`_LoaderBasics` 类体（只再导出四个本运行时有类型），`debug_override` 不发 DeprecationWarning，`_write_atomic` 按 umask 落权限、忽略 `mode`，`source_to_code` 的 `_optimize` 忽略（单一优化级），`code.replace()`／`code.__new__()` 产出的 code 没有 marshal 流、两个头部写入函数会具名拒绝；本运行时仍不能导入 `.pyc`（无 marshal 模块、`SourcelessFileLoader` 是空壳），故其有效性以参考解释器交叉验证。**切片 8 已达成并实测（2026-11-13）**：`test_exceptions`／`test_descr`／`test_fstring` 三目标在 jy3 下真跑到用例级——`--harness` 会丢弃额外 argv，故改用自写 driver（`unittest.TestLoader` ＋ 覆盖 `addSubTest` 的 Recorder，`unittest` 的 `addSubTest` 直接 append 到 failures/errors，不覆盖会漏计子测试）。修前（把 `PyRuntime` 三处转换临时退回原样）：三目标都在第一批用例里猝死（ok 9／21／1，exit 1／70／1）；修后 ran 112／163／95，ok 72／83／74，fail 17／31／7，err 9／41／14，skip 14／8／0，单目标 7.3s／87.8s／19.2s（超时 120s／240s／120s）。失败与错误里最多的五类：AssertionError 75、AttributeError 33、TypeError 32、FileNotFoundError 18、NotImplementedError 8。最高频且非结构性的一类已修：`compile()` 的语法错误原以 Java `CompilationRefused` 逃逸，`except SyntaxError` 捕不到——新增 `SourceRefused` 携带 `msg`／`filename`／`lineno`／`offset`／`text`／`end_lineno`／`end_offset` 并造出真 `SyntaxError`／`IndentationError`／`TabError`／`ValueError`，Stage A driver 拒编译时先写结构化诊断块（base64 字段）再从 Java 侧解析，`PyRuntime` 的 `compileSource`／`compileExpression`／`parseAst` 转成 Python 异常；另补 `os.terminal_size`（`unittest.main()` → `argparse` → `shutil.get_terminal_size` 要读）并修 `Classes.setNames` 对非字符串键的崩溃（`type('C', (), {1: 2})`）。语料 `m5/corpus/10_compile_syntax_errors.py` 与参考逐字节同解；`./gradlew check` 1386 例 0 失败（+1）。具名排除：`test_exceptions` 的 `test_recursion_in_except_handler` 300s 不返回（递归深度结构性面，单独排除后该目标 15.7s 跑完）；`_datetime`／`_socket` 未动（`test_types`／`test_builtin` 的导入门槛，不属用例失败）。**切片 9 已达成并实测（2026-11-13）**：把三目标里全部 27 例（test 级）`AttributeError` 按「缺什么属性的什么对象」聚簇：`type.__bases__` 不可写 8、`os.chmod` 5、`__slots__`／`__dict__` 3、`super.meth` 2、`sys.getsizeof` 2、`function.__call__` 2、`method.__get__` 1、`_io.BytesIO.getbuffer` 1、`sys.unraisablehook` 1、`decimal.Decimal` 1、无消息自抛 1。最大簇 `type.__bases__` 与第三簇 `__slots__` 具名为结构性跳过（前者要 `tp_basicsize`、重算 MRO 并级联子类，且本运行时不执行 Python 定义的 `__getattribute__`；后者的实例存储与槽描述符语义不同）；可修的两簇已修：`os.chmod`（5）——`PosixModule` 用 `Numbers.asIndex` 收 mode、`Files.setPosixFilePermissions` 落盘、`IOException` 转 `OSError`，5 例的 `AttributeError` 消失但下游仍被 `os.open`／`scandir`／`assert_python_ok` 挡住，test 级 ok 无增益；`function.__call__`（2）——`PyFunction` 交出直接 vectorcall 自身的 method-wrapper。另修 `method.__get__`（1，按 gh-113157 不重绑：`a.m.__get__(b, B)` 仍绑 `a`，只做参数检查与 `__get__(None)` 的拒绝）与 `_io.BytesIO.getbuffer`（1，`PyBytesIO` 交只读 `PyMemoryView` 快照；该例前进到 `LookupError: unknown encoding: raw-unicode-escape`，仍非 ok）。重跑：`test_descr` ok 83→86、err 41→38（`AttributeError` 型 19→16、其它型 22→22）；`test_exceptions` ok 72 不变、err 9 不变（`AttributeError` 型 2→1、其它型 7→8）；`test_fstring` ok 74 不变、err 14 不变（`AttributeError` 型 6→1、其它型 8→13，新增的 4 例是 `temp_cwd` 在同一进程内失败后未清理、后续用例 `FileExistsError`，跨运行前清干净即复现为 4）。语料 `m5/corpus/11_bytesio_buffer_and_chmod.py`（getbuffer 视图、两种 mode 的 chmod、缺失路径的 `FileNotFoundError`）与参考逐字节同解；`./gradlew check` 1387 例 0 失败（+1，4m17s）。**切片 10 已达成并实测（2026-11-13）**：`type.__bases__` 赋值（本轮只做这一项，`__slots__` 留到下一轮）——`Classes.setBases` 逐条转写 `type_set_bases_unlocked`：空 tuple／非 tuple／非类 item／继承环（含 reentrant 的 parent 链检查）／`best_base`（`is not an acceptable base type`、`multiple bases have instance lay-out conflict`）／`compatible_for_assignment`（`deallocator differs` 在前、`object layout differs` 在后，参数顺序新前旧后）／装 bases 与 parent／`mro_hierarchy_for_complete_type` 级联直接子类／失败按逆序 `undo` 并仅在 `__bases__` 仍是本次写入时才 `bail` 回滚；`PyType.parent` 与 `PyClass.bases` 去 `final`（`setParent`／`adoptBases`／`baseTuple`／`bases()` 覆盖），`TypeDict.writesBases` 由抛 `not writable` 改为委派 `setBases`。custom metatype 的 `mro` 路径先装 provisional `linearize` 再调用（`type.mro(self)` 才能读到新 bases），返回值以 `mro_invoke` 校验，reentrance 以 `kind.order` 是否仍是 provisional 判定；自定义 `mro` 抛异常或 `mro_check` 失败时把 provisional 还原成旧 order（CPython 只在 `mro()` 返回后赋 `tp_mro`），实测回滚后 `D`／`E`／`F` 三方 order 与参考一致。度量：`test_descr` 基线 163／86 ok／31 fail／38 err／8 skip → 92／32／31／8，六个 error 转 ok（`test_builtin_bases`、`test_mutable_bases_catch_mro_conflict`、MroTest 的 `test_reent_set_bases_on_base`／`test_reent_set_bases_tp_base_cycle`／`test_tp_subclasses_cycle_error_return_path`／`test_tp_subclasses_cycle_in_update_slots`），`test_mutable_bases_with_failing_mro` 由 error 转 fail（见具名偏差）；语料 `m5/corpus/12_mutable_bases.py`（单／双基替换、`__mro__`／`__base__`／`__bases__`、既有实例的方法解析、`__subclasses__`、十一条拒绝句、失败 mro 的全链回滚）与参考逐字节同解；`./gradlew check` 1388 例 0 失败（+1）。**切片 11 已达成并实测（2026-11-13）**：`__slots__` 的实例布局。`Classes.Declared`（`fields`／`dict`／`weak`／`layout`）按 mangle → identifier 校验（`Character.isISOControl` 一并拒绝，补 Java 把 ISO 控制字符当 identifier-ignorable 的漏口）→ `__dict__`／`__weakref__` 记 storage → 其余排序为 slot 字段；重复、非字符串、不可迭代、非法名按参考句式拒绝。`PyClass` 增 `layout(int, List<String>)`／`instanceSize()`／`slotLayout()`；`PyInstance` 的字典改为 `kind.hasValueDict() ? PyDict.empty() : null`，字段值存 `Map<SlotKey(owner,name),PyObject>`，空槽读 `'%s' object has no attribute '%s'`，无字典时写未声明属性补 `and no __dict__ for setting new attributes`；`reassignedTo` 迁移 `owner == previous` 的槽，`__class__` 赋值走 `compatibleForAssignment`。多继承 storage 按 `type_new_slots_bases`：主基无 dict／weak 时遍历次要基补上（修 `test_slots_special`、`test_slots_multiple_inheritance`）。`__classcell__` 顺序对齐 `type_new_set_classcell`：`propagateCells` 先于 `addSlotDescriptors`（删掉重复的第二次调用，它把 member descriptor 当 cell 报 `__classcell__ must be a nonlocal cell`）。度量 `test_descr`（修前 92 ok／37 fail／54 err／8 skip，191 例）→ 96／37／50／8：`test_set_class` fail→ok，`test_slots_special`／`test_slots_special2`／`test_slots_multiple_inheritance` error→ok，`test_slots` error→fail。语料 `m5/corpus/13_slots.py` 注册进 `Jy3LauncherTest.m5Corpus()`，与 `python3.14` 逐字节同解（29 行输出、diff 零行）：member_descriptor、无 `__dict__`、字段读写、删空槽的读/删两句、未声明属性、继承合并、同名二次声明、`__slots__=()`、`WithDict`／`WithWeak` 与重复声明拒绝、`deallocator differs`、`__bases__`／`__class__` 两条 `object layout differs`、非法名/非字符串/不可迭代/重复项、mangle；`12_mutable_bases.py` docstring 改为指向本片（输出不变）。`./gradlew check` 1389 例 0 失败（+1，4m19s）。本切片具名偏差：① `__basicsize__` 恒为 0；② 非 object 的 builtin 根一律按 16 字节记；③ 不建正偏移 dict/weak，只用「有没有」两位，`same_slots_added` 以 size＋layout 等价；④ metatype 的 slots 不建模；⑤ `test_slots` 停在引用计数泄漏断言（JVM 无确定性析构）；⑥ `test_pickle_slots` 因 `type.__flags__` 恒 0 走 copyreg 错路；⑦ `test_mutable_bases` 因不执行 Python 定义的 `__getattribute__`。**切片 12 已达成并实测（2026-11-13）**：实例属性访问执行 Python 定义的钩子。`PyInstance.getAttr` 先查 `Specials.lookUp(type, "__getattribute__")`，命中就以 `(self, name)` 调用；只有抛 `AttributeError` 才回退 `__getattr__`，其它异常原样上抛（`Fallback`／`Explode`／`Strict` 三条语料钉住）。`object.__getattribute__` 另走新增的 `PyObject.genericGetAttr`（内建默认仍是 `Slots.getAttr`），`PyInstance` 覆盖为不做钩子的泛型读，`TypeDict` 的 `objectGetAttribute` 槽改调它，`object.__getattribute__(self, name)`／`super().__getattribute__(name)` 不再递归。`owned` 拆出 `genericLookup`（可写描述符 → 实例字典 → 类序 → `inherited` → `__class__`），缺名时拒绝句 `'%s' object has no attribute '%s'`。`setAttr`／`delAttr` 从只认 `PyFunction` 改为 `callHook` + `Descriptors.get` 绑定：类（或其 MRO）声明了就完全替换 `GenericAttributes` 的写／删，未声明仍走泛型；内建类型的槽位热路径未动（`PyObject.getAttr` 默认实现与 `Slots` 原样）。度量 `test_descr`（切片 11 基线 96 ok／37 fail／50 err／8 skip，191 例）→ 101／34／48／8：`test_getattr_hooks`、`test_isinst_isclass`、`test_subclass_propagation` fail→ok，`test_mutable_bases`、`test_proxy_super` error→ok（前者正是上一段具名第 ⑦ 条的根因）。语料 `m5/corpus/14_attribute_hooks.py` 注册进 `Jy3LauncherTest.m5Corpus()`，与 `python3.14` 逐字节同解（50 行输出、diff 零行）：`__getattribute__` 的调用次序与 `__getattr__` 回退、显式 `object.__getattribute__` 绕过钩子、`super().__getattribute__` 的 `AttributeError` 转回退、非 `AttributeError` 不上抛第二个钩子、只有钩子／只有 `__getattr__` 的两种拒绝、`__setattr__`／`__delattr__` 的拦截与删除后二次删除、`__slots__` 上的四钩子与空槽、数据描述符先于实例字典、类创建后补挂钩子仍生效。`./gradlew check` 1390 例 0 失败（+1）。本切片具名偏差：① 元类（类的类）的 `__getattribute__`／`__setattr__` 未建模；② 钩子按 `Descriptors.get` 绑定调用，CPython `slot_tp_getattr_hook` 对非函数成员的调用约定未逐字复刻；③ 钩子每次现查 MRO（未缓存「类是否声明钩子」）；④ 切片 11 的布局偏差（`__basicsize__` 恒 0、非 object builtin 根按 16 字节、只记 dict/weak 有无、`test_slots` 引用计数、`test_pickle_slots` 的 `__flags__`）不变。**切片 13 已达成并实测（2026-11-13）**：三个类型字段按真实布局报告。新增 `TypeLayout`：`__flags__` 对 Python 类取父类 flags，去掉 `STATIC_BUILTIN|IMMUTABLETYPE|MANAGED_DICT|MANAGED_WEAKREF|INLINE_VALUES|IS_ABSTRACT`，加 `HEAPTYPE|HAVE_GC`，再按存储家族（object/str/list/dict/bytearray/float/complex/property、int/bytes/tuple、set/frozenset、异常族、type 族）补 dict/weak 位；内建类查 3.14.10 实测表，表外用同一合成规则。`IS_ABSTRACT` 只由 `__abstractmethods__` setter 翻转（类体自带该名不置位）。`__basicsize__` = 父 basicsize + 8×声明 slots（`PyClass.instanceSize()`），`__itemsize__` 继承家族根；`TypeDict` 三个 member 与 `Classes.size` 改走 `TypeLayout`。度量 `test_descr`（切片 12 基线 101 ok／34 fail／48 err／8 skip，191 例）→ 102／32／49／8：`test_copy_setstate` fail→ok，`test_pickle_slots` fail→error（仅剩 proto 0 的 `raw-unicode-escape` codec 缺口，proto 1–5 已往返成功）。语料 `m5/corpus/15_type_layout_fields.py` 与 `python3.14` 逐值同解（48 行输出、diff 零行）：内建根，普通／slots／空 slots／带 dict／带 weak／推导／推导加 slots 七种类，`int`／`str`／`tuple`／`list`／`dict`／异常／`type`／`property` 的内建基类子类，以及抽象三条路径（setter 置位与清除、类体自带 `__abstractmethods__` 不置位、手写 `__abstractmethods__` 赋值）。`./gradlew check` 1391 例 0 失败（+1）。本切片具名偏差：① 表外内建按声明规则合成，个别位（如 `NoneType` 的 `BASETYPE`）可能与参考不同；② basicsize/itemsize 是 64 位 3.14.10 实测表，未建模类型回落 16/0；③ `__dictoffset__`／`__weakrefoffset__` 仍恒 0；④ `bytes`／`bytearray`／`float`／`complex`／`set`／`frozenset` 尚不可被继承（`type 'bytes' is not an acceptable base type` 等），这些家族的子类布局未入语料；⑤ `test_pickle_slots` 实际不经 copyreg，jy3 的 `object.__reduce_ex__` 走原生 `reduceRecipe`，本轮补上协议 <2 的 slots 拒绝句与类自定义 `__getstate__`，`__flags__` 不是该条根因。**切片 14 已达成并实测（2026-11-13）**：`raw-unicode-escape` 编解码两半，两个偏移按布局算。`Encoder` 增第十三个 codec：低于 `0x100` 的字符写一字节，其余写 `\uXXXX`，`0x10000` 以上写 `\UXXXXXXXX`，代理照写，永不拒绝；`Decoder` 读同一条文法——`\u` 四位、`\U` 八位，其余反斜杠连同后一字节原样抄下（行尾单个反斜杠也抄），数字不够时以已读 octet 为范围报 `truncated \uXXXX escape`／`truncated \UXXXXXXXX escape`，`\U` 超过 `0x10ffff` 报 `\Uxxxxxxxx out of range`，代理不配对；`_codecs.lookup` 认得 `raw-unicode-escape`。`TypeLayout` 增 `dictoffset()`／`weakrefoffset()`：管理槽报 `-1`／`-32`，异常族真实字典字段 16，`type` 264／368，`set`／`frozenset` 192，无存储报 0，`ExceptionGroup` 报 `-32`；Python 类按根族判定，内建按族查表；`TypeDict` 的两个 member 改走它们。**度量** `test_descr`（切片 13 基线 191 行：102 ok／32 fail／49 err／8 skip）→ 190 行：**103／32／47／8**——`test_pickle_slots` error→ok，另一条 err 是已 ok 父用例下的子测试错误，消失后不再计独立行，故总行少一。语料 `m5/corpus/16_raw_unicode_escape_offsets.py` 注册进 `Jy3LauncherTest.m5Corpus()`，与参考逐值同解（codec 正常 17 例、拒绝 7×4 例、编码 12 例、offset 24 类）。`./gradlew check` BUILD SUCCESSFUL（4m20s），1392 例 0 失败（+1）：runtime 736、embedding 531、front-cpython314 95、harness 30。本切片具名偏差：① 相邻高低代理在 Java 字符串里合成一个码位，`b"\\ud83d\\ude00"` 解码后再编码得 `\U0001f600`，参考保留两个码位，单代理一致；② offset 的内建表只覆盖 `type`／异常族／`set`／`frozenset`／`ExceptionGroup`，表外内建（`function` 88/96、`module` 16/40 等）仍报 0/0；③ 继承自带正偏移字典字段的内建（`function`／`module`）未建模，因这两族尚不可继承；④ 切片 13 的其余具名项不变（表外 flags 合成、六个家族不可继承、`test_slots` 引用计数、`test_mutable_bases` 的 `__getattribute__`）。**切片 15 已达成并实测（2026-11-13）**：`test_descr` 剩余 fail/err 按 test 名聚类，挑最大两个**非结构性**簇（pickle/reduce 簇 4 例与 operator slot 簇 4 例）修掉，结构性缺口具名跳过。`TypeDict` 新增 `legacyRecipe`（proto<2 的 reduce 配方，移植 `copyreg._reduce_ex`）、`slotNamesDirect`（`copyreg._slotnames`）与 `refuseUnpicklableLayout`（`reduce_newobj` 的布局门槛：object 16 字节 + dict/weak 各 8 + 每 slot 8，`module` basicsize=56 > 40 故 `copy.copy(sys)` 拒）；新建 `Copyreg.java` fallback——只在 `import copyreg` 不可用时构建、不注册进 `sys.modules`、真模块优先；`Slots.binary` 重写为真子类右槽优先（`method_is_overloaded(self, other, "__radd__")`），`Slots.power` 三元版落地，`PyInstance.genericLookup` 兜底 `__class__`（修 issue24097）。**度量** `test_descr`（切片 14 基线 190 行：103 ok／32 fail／47 err／8 skip）→ **190 行：111 ok／23 fail／21 err／8 skip**（ok +8、fail −9、err −26，无回归）。语料 `m5/corpus/17_pickle_recipes_and_slot_dispatch.py` 注册进 `Jy3LauncherTest.m5Corpus()`，独立运行（无 PYTHONPATH）exit=0 且 `diff out.txt ref.txt` → IDENTICAL。`./gradlew check` BUILD SUCCESSFUL（4m26s），1393 例 0 失败（+1）。**具名跳过**：`test_slots` 引用计数泄漏断言、`test_mutable_bases` 的自定义 metatype `__getattribute__`、正偏移 dict/weak 字段不建模继承（两族尚不可继承）。**具名偏差**：`Copyreg` fallback 不进 `sys.modules`、layout gate 的表外 basicsize 合成、int 槽不可被子类字典覆写。**切片 16 已达成并实测（2026-11-13）**：建 `_datetime`，让 `import _datetime` 与 `datetime` 真能用，`test_types` 越过第 13 行的门槛。**做法**：新建 `DatetimeModule.java`（`synchronized` 双检 + `hasSourceCompiler()` 门 + `namespace`／`markBuiltIn`／`runIn(compileSource(...))`／`registerBuiltInModule`，与 `_ast` 同范式）与 vendored 资源 `_datetime.py`（取自参考 `Lib/_pydatetime.py`，`date`／`datetime`／`time`／`timedelta`／`tzinfo`／`timezone` 六类型的构造校验与算术都是原文；唯一改动是 `from operator import index as _index` 换成 `_index = __jy3_index__`，由 `PyNativeFunction.positional("index", ...)` 经 `Numbers.asIndex` 注入，使内置模块不依赖 stdlib）；`PyRuntime` 三处登记（`BUILTIN_MODULE_NAMES`、`importModule` 的 `_datetime` 特例、`sys.builtin_module_names`）。**`datetime` 不做内置**：参考的 `sys.builtin_module_names` 也没有它，`datetime` 走 stdlib 的 13 行 shim（`from _datetime import *`），实测 `datetime.date is _datetime.date`，`strptime`／`fromtimestamp`／`now` 在带 stdlib 时可用。`__all__` 保留——vendored 源顶层 `import sys`，去掉它会让 `from _datetime import *` 泄漏 `sys`，保留反而与参考可见导出面一致；`__name__` 在类构造期间为 `datetime`（故 `_datetime.date.__module__ == "datetime"`），源跑完后由 builder 改回 `_datetime`。**断点前移**：修前 `test_types` 在 `test_types.py:13 import _datetime` 处 `IMPORT-FAILED ModuleNotFoundError: No module named '_datetime'`；修后第 13 行通过，新断点为 `test_types.py:21 from unittest import mock` → `asyncio/__init__.py:8` → `asyncio/base_events.py:23` → `socket.py:52` → `ModuleNotFoundError: No module named '_socket'`；**仍未进入用例执行**，故无 ran／ok／fail／err／skip 可报。**语料** `m5/corpus/18_datetime.py`（156 行源、71 行输出）注册进 `Jy3LauncherTest.m5Corpus()`，覆盖构造校验 20 余条、`timedelta` 全套算术与 `total_seconds`、`date`／`datetime` 加减差与 `toordinal`／`fromordinal`／`replace`／`isoformat`／`fromisoformat`／`combine`、aware 值的 `astimezone`／`strftime`、比较与 hash 不变量、类型关系；与 `python3.14` 逐字节 IDENTICAL（两方 exit 0），与参考 `_pydatetime` 对跑除 `dt.__name__`（我们正确为 `_datetime`）外全部一致。`./gradlew check` BUILD SUCCESSFUL（4m24s），1394 例 0 失败。**具名偏差**：① 无 `datetime_CAPI`（C capsule 不假造，`test_types.test_capsule_type` 将来会 error）；② `strptime` 依赖 stdlib `_strptime`，无 stdlib 时报 `ModuleNotFoundError`；③ C 与 `_pydatetime` 的措辞差异（`not type 'int'` vs `not 'int'`、`fromordinal(0)` 的年份句、`IsoCalendarDate` repr 前缀），语料对这些路径只断言异常类型；④ `date`／`datetime`／`time` 的 hash 基于 `bytes`、随 `PYTHONHASHSEED` 随机化，语料只断言进程内不变量。  **M5 切片 17（`_socket`）**：新建 `_socket` 内建模块，形状照参考——**无 `__all__`**（`socket.py` 用 `from _socket import *` 与 `os._get_exports_list`，参考亦无），辅助名一律下划线开头。实现分两半：`_socket.py`（Python 源，`socket` 为 `__slots__ = ("_fd","_family","_type","_proto","_timeout")` 的类，故 `socket.py` 的 `class socket(_socket.socket)` 能声明 `__slots__`；`SocketType = socket`；模块函数薄壳）+ `SocketModule.install()`（仿 `DatetimeModule`：注入 `_jy3_*` 原生函数，跑完把 `__name__` 改回 `_socket` 并 `registerBuiltInModule`）。落地 JVM `java.nio.channels`：进程内合成 fd（`ConcurrentHashMap` + `AtomicInteger`，`dup` 共享句柄并 refs++）、`bind` 建 `ServerSocketChannel`／`DatagramChannel`（`SO_REUSEADDR` 从选项读、backlog 128）、`listen` 只置位、`accept` 取连接、`connect` 若已 `bind` 则复用本地地址改开 `SocketChannel`、超时模型按调用传参（None 阻塞／0 非阻塞一次／>0 `Selector` 轮询到截止）。**断点前移**：修前 `test_types` 与 `test_builtin` 均停在 `socket.py:52` 的 `ModuleNotFoundError: No module named '_socket'`；修后 `socket.py` 完整导入，两者新断点都是 `asyncio/events.py:706` 的 `class _Local(threading.local)` → `NotImplementedError: subclassing '_local' is not implemented`（要 `_thread._local` 可被 Python 子类化，另属切片）；**仍未进入用例执行**，故无 ran／ok／fail／err／skip 可报。`socket.py` 导入后实测可用：`AddressFamily`／`SocketKind` 两个 IntEnum、`socket`／`bind`／`listen`／`accept`／`connect`／`sendall`／`recv`／`shutdown`／`socketpair`，`makefile("rb", buffering=0)` 能构造出 `SocketIO`；`makefile` 的读路径（`RawIOBase.read`／`readinto`／`fileno` 与 `BufferedReader`）被 `_io` 未实现挡住，属 `_io` 的账。**语料** `m5/corpus/19_socket.py`（190 行源、72 行输出）注册进 `Jy3LauncherTest.m5Corpus()`：常量面、异常族同一性／`__module__`／mro 前三、构造校验三条 errno（47／43／43）、`socketpair` 双向收发与 AF_UNIX 空地址、非阻塞 `BlockingIOError(35)`、超时 `TimeoutError('timed out')`、TCP 回环 `sendall`／`recv`／`shutdown` 半关闭后的 EOF／`getpeername`、`getsockopt` 的 `SO_TYPE`／`SO_ERROR`、`setsockopt` 回显、`inet_*` 与 `htons` 族的正常与拒绝路径、`getaddrinfo` 数值地址与 `AI_NUMERICHOST` 的 `gaierror(8)`、`repr` 形状（不打印 fd）、重复 `close`；与 `python3.14` 逐字节 IDENTICAL（两方 exit 0）。`./gradlew check` BUILD SUCCESSFUL（4m24s），1395 例 0 失败（runtime 736、embedding 534、front-cpython314 95、harness 30；M5 语料 19/19）。**具名限制**：① 合成 fd 不参与 `select`／`os.get_inheritable`／`fromshare`；② 未实现 `SOCK_RAW`／`SOCK_SEQPACKET`、DGRAM 版 `socketpair`、`sendmsg`／`recvmsg`、`gethostbyname_ex`／`gethostbyaddr`／`getnameinfo`／`getservbyname`／`getservbyport`／`getprotobyname`、service 名解析（`"http"`）；③ socket 选项除 `SO_REUSEADDR`（真正影响 `bind`）外不作用于内核，`getsockopt` 对其余项回显 `setsockopt` 存入的值——Darwin 参考对 `SO_REUSEADDR` 返回 4 而我们回显 1，语料只断言非零；④ backlog 固定 128；⑤ IPv4 只接受严格点分四段（`127.1` 不缩写）；⑥ IPv6 flowinfo／scopeid 恒 0；⑦ 无 `PF_*`、无 `MSG_FLUSH`；⑧ `makefile` 受 `_io` 限制；⑨ 超时是每次调用的轮询，不是内核 `SO_RCVTIMEO`。 ✅ **切片 18 已达成并实测（2026-11-13）**：`_thread._local` 可被子类化，`ThreadModule.Local` 改为 `extends PyInstance` + `ThreadLocal<PyDict>`；构造线程预建空字典且不重放（`type_call` 随后调一次 `tp_init`），其他线程首次访问重放保存的 args／kw 并在失败时删该线程字典；`getattr`／`vars()` 读线程字典，`object.__setattr__` 与类级 `__dict__` 描述符仍写对象自身 managed dict；`__dict__` 写删报只读句，缺失属性句与参考同；`GenericAttributes` 显式字典重载让 `__slots__` 子类仍写线程字典；`Classes` 白名单加 LOCAL、`allocate` 在 `excess()` 前分派，裸 `_local(1)` 报 `Initialization arguments are not supported`；`TypeLayout` 的 `_local` flags／size／weakrefoffset 与三种子类布局逐值同参考。`test_types`／`test_builtin` 断点从 `asyncio/events.py:706` 的 `NotImplementedError: subclassing '_local'` 前移到 `asyncio/graph.py:28` 的 `@dataclasses.dataclass(frozen=True, slots=True)` → `AttributeError: module 'sys' has no attribute '_clear_type_descriptors'`，仍未进入用例执行、无 ran／ok／fail／err／skip；语料 `m5/corpus/20_thread_local.py`（170 行源、35 行输出）与 `python3.14` 逐字节 IDENTICAL；`./gradlew check` 1396 例 0 失败（M5 语料 20/20）。具名偏差：① 无法真实跨线程（`start_new_thread` 仍抛 `can't start new thread`），每线程隔离与 `__init__` 重放没有多线程实测；② `_thread` 仍缺 `set_name`／`_excepthook`／`_ExceptHookArgs`（`threading.py` 均有回退）；③ `Thread.start()` 卡在 `sys.flags.thread_inherit_context`；④ `sys._clear_type_descriptors` 与 `cell.cell_contents` 属下一断点。 ✅ **切片 19 已达成并实测（2026-11-13）**：`sys._clear_type_descriptors` 真清——从堆类命名空间删 `__dict__` 与 `__weakref__` 两个 getset 描述符（本运行时属性查找每次走 mro、无版本标签或方法缓存，删除即全部效果，注释具名说明），静态内建类型报 `argument is immutable`，非类型报 `_clear_type_descriptors() argument must be type, not ×`（× 为参数类型的 `__name__`；None 单例按参考打印 `None` 而非 `NoneType`），零参／两参／关键字三句与参考同字；`cell.cell_contents` 落地为 getset：读空 cell 抛 `ValueError: Cell is empty`，写赋值，`del`（setter 收 null）把 cell 置空且对已空 cell 再删不报错，`cell` 类型补 Clinic 文档串，并补 `cell([contents])` 构造（关键字先于计数检查，`cell expected at most 1 argument, got N`／`cell() takes no keyword arguments`）；链上紧随的 `iter(callable, sentinel)` 语义错误一并修正——构造时不再提前调用 callable，`nextOrNull()` 把 callable 抛出的 `StopIteration` 静默收尾（`tokenize()` 的 `iter(readline, b"")` 因此不再把 `StopIteration` 泄进生成器帧）。`test_types`／`test_builtin` 断点从 `asyncio/graph.py:28` 前移到 `inspect._signature_strip_non_python_syntax` → `tokenize.py:586` 的 `_tokenize.TokenizerIter`，报 `TypeError: cannot create '_tokenize.TokenizerIter' instances`，仍未进入用例执行、无 ran／ok／fail／err／skip；语料 `m5/corpus/21_clear_type_descriptors_and_cell.py`（134 行源、49 行输出）与 `python3.14` 逐字节 IDENTICAL；`./gradlew check` 1397 例 0 失败（M5 语料 21/21）。具名偏差：① ~~本运行时没有 Python 词法器，`_tokenize.TokenizerIter` 拒绝构造（`TokenizeModule` 注释已写明这是 `inspect`／`unittest.mock` 的断点，属前端特性，不假支持）~~ **已作废**：由切片 20（20a 段）落地——`_tokenize.TokenizerIter` 现在是本运行时真实现的字符级扫描器，`tokenize.generate_tokens`／`tokenize.tokenize`／`TokenInfo.exact_type` 与 `inspect.signature` 均已实测，见下文切片 20 段；② `cell` 的 `repr` 与 `__flags__`／`__basicsize__` 是本运行时自有布局，语料回避。 ✅ **切片 20 已达成并实测（2026-11-13，20a 段）**：放弃通读 C 词法器，改走移植路线——以 CPython 3.12 `Lib/tokenize.py` 那版纯 Python 扫描器的结构为蓝本，在 runtime 里重写字符级状态机 `Tokenizer.java`（名字／数字／字符串／运算符、缩进栈与 INDENT／DEDENT／NEWLINE／NL、括号深度、续行、CRLF、NUL、编码声明、ENDMARKER，`TokenError`／`IndentationError` 的位置与文案），`_tokenize.TokenizerIter` 由 `PyTokenizerIter` 真实现（clinic 签名 `TokenizerIter(readline, /, *, extra_tokens, encoding='utf-8')` 与五句拒绝逐字同参考；ENDMARKER 交出后下一步 `StopIteration("EOF")`），补 `PyType.TOKENIZER_ITER`、`Constructors` 分派、`TypeDict.tokenizerIterTable`、`sys.flags.utf8_mode`，并修 `PyTupleSubclass.baseIterator()` 与 `TypeDict.tupleTable.__iter__` 的分派（`platform.uname_result.__iter__` 的 `super().__iter__()` 自递归）。实测：`tokenize.generate_tokens`／`tokenize.tokenize`（bytes + `detect_encoding`）／`TokenInfo.exact_type`／`TokenError`／`inspect.signature`（普通 def／类方法／实例方法／`print`）全部经参考自己的 `tokenize.py` 跑在本运行时上，与 `python3.14` 逐字节相同。断点前移：`test_types` 从 `TypeError: cannot create '_tokenize.TokenizerIter' instances` 前移到 `test_types.py:25` 的 `import_fresh_module('types', fresh=['_types'])` → `RecursionError`；`test_builtin` 前移到 `test_builtin.py:1974` 的类体 → `platform._Processor.from_subprocess`（platform.py:922）→ `subprocess.check_output` → `io.TextIOWrapper` 未实现；两套件**仍未进入用例执行**，无 ran／ok／fail／err／skip 可报。语料 `m5/corpus/22_tokenize.py`（九节标记流 + exact types + 四个签名 + 五条拒绝，共 13 个 `==` 分节）与 `python3.14` 逐字节 IDENTICAL。`./gradlew check` BUILD SUCCESSFUL（4m43s），1398 例 0 失败（embedding 537、runtime 736、front-cpython314 95、harness 30；M5 语料 22/22）。20b 待补的具名偏差：~~① f-string／t-string 目前整串发成一个 STRING（参考是 `FSTRING_START`／`FSTRING_MIDDLE`／`FSTRING_END` 与嵌套），`bf'x'` 发成 NAME+STRING（参考 `TokenError("'b' and 'f' prefixes are incompatible", (1, 1))`）；② NUL 字节、非 UTF-8 编码声明与 `E_EOF` 的精确 offset、多行字符串错误的 `text` 起点尚未逐字对齐~~ **已作废**：两项均由切片 20（20b 段）落地，见下一句。 ✅ **切片 20（20b 段）已达成并实测（2026-11-13）**：词法器的字面量半边自此收口——f-string 与 t-string 按参考发 `FSTRING_START`／`FSTRING_MIDDLE`／`FSTRING_END`（t-string 同形为 `TSTRING_*`），含空字段、双写花括号、`=` 调试形式（`f'{x=}'`、`f'{x=:>10}'`）、`!r` 转换、格式说明与其内嵌字段、三层嵌套、f-string 套 f-string、大写 `F`／`T`、raw、`\N{...}` 名字（参考把名字单独切出一段 `FSTRING_MIDDLE`，名字未闭合而先遇引号时按文本收尾）、与 f-string 同引号的字符串、三引号跨行。非法前缀 `bf`／`bu`／`bfr`／`rtb`／`utf`／`urf` 抛 `SyntaxError("[x] and [y] prefixes are incompatible")` 而不再拆成 NAME+STRING；单 `}`、未闭合字段、说明符换行、四层嵌套、未终止的单／三引号 f-string 与 t-string、NUL 字节、非 UTF-8 编码声明与不存在的 codec 全部与参考逐字段同解；`E_EOF` 的 offset 改按逻辑行起点计（`logicalStart` 在每条 depth 0 的 NEWLINE 与空行后复位），多行字符串错误的 `text` 起点随之逐字对齐；同引号字符串不再提前报 `expecting '}'`，改为仅在它本身未终止时以该句报出。语料 `m5/corpus/23_tokenize_fstring.py`（二十节标记流 + 六条前缀冲突 + 二十六条拒绝路径 + 十条 EOF offset + 十三条 tokenize 拒绝 + 六条 bytes 编码，659 行输出）与 `python3.14` 逐字节 IDENTICAL。`./gradlew check` BUILD SUCCESSFUL（4m44s），1399 例 0 失败（embedding 538、runtime 736、front-cpython314 95、harness 30；M5 语料 23/23）。剩余具名偏差：`extra_tokens=False`（编译器模式，仅直连 `_tokenize.TokenizerIter` 可达，编译器前端不走它）仍按 `tokenize.py` 的形状输出——参考在该模式抑制 COMMENT／NL、`NEWLINE.string` 去掉行尾换行、INDENT／DEDENT／ENDMARKER 报 `(row, -1)`；`TokenizeModule` 注释与语料 docstring 已具名，不假支持。 ✅ **切片 21 已达成并实测（2026-11-13）**：按切片 20b 的导入链地图逐个击穿，两套件都进入用例执行并拿到第一组数字——`test_types` **ran 128 / ok 84 / fail 6 / err 37 / skip 2**，`test_builtin` **ran 147 / ok 70 / fail 18 / err 1009 / skip 7**（unittest 把小测试与 doctest 逐条计入 errors，故 err 大于 ran；`test_types` 顶层错误 36 条，`test_builtin` 顶层错误 52 条）。三处主线：① **导入系统小修**——`PyRuntime` 新增独立的 `builtinModules` 表，`startup()` 按 `BUILTIN_MODULE_NAMES` 从 `modules` 复制一份，`builtinModule(name)` 查表（`_ast`／`_datetime`／`_socket` 的懒建分支保留），`BuiltinImporter.create_module` 改读该表而非再走一次 `import`，`del sys.modules['_types']` 后重建不再自递归；与参考的唯一差别是 CPython 的 `create_builtin` 每次新造模块对象、这里交回同一对象，链上没有一处读得到这个差别。② **`function` 的描述符**——`TypeDict` 给 `PyType.FUNCTION` 补 `__code__`（getset，读 + 写；写校验 `__code__ must be set to a code object`，`del` 收同一句话）与 `__globals__`（member），`PyFunction.recode` 换码而不改名字／限定名／文档，`types.py` 的 `fresh=['_types']` 与 `blocked=['_types']` 两条路都取到 `GetSetDescriptorType`／`MemberDescriptorType`。③ **`_io` 的装配面**——`PyStream` 加私有空构造与 `textWrapper(args, kwNames)` 工厂（对应参考 `tp_new` 只分配、`__init__` 干全部活，本运行时由 `reinitialize` 承担），`Constructors` 把 `type == PyStream.TYPE` 分派过去，`_io.TextIOWrapper(buffer)` 可直接构造并读回文本。链上另修五处：Java 正则字符类里的 `[\b]` 译为 `\x08`（`json/encoder.py` 的 `[\x00-\x1f\\"\b...]`，Java 的 `\b` 在类内非法）；PEP 562 模块级 `__getattr__`（`Slots.getAttr` 的 `PyModule` 分支 + `findAttr` 委派，`from typing import Match` 才成）；`PyForwardRef.__forward_code__`（编译表达式并缓存，含 `*Ts` 重写与参考的 SyntaxError 文案）；`StringIO` 可被 Python 类继承（`Classes.canDeriveFrom` 白名单 + `allocate` 走 `PyStringIO.create(kind, …)` ＋ `__init__` 行 ＋ `PyIOStream.getAttr` 的 `PyClass` 分支，`doctest._SpoofOut` 才建得起来）；`PyInstance` 不再把实例字典里存的 `NotImplemented` 当成「没有这个属性」（修前 `unittest` 的 `_SubTest._message` 取不到，`printErrors` 一格式化小测试就崩）。另补 `sys.stdlib_module_names`（`Suggestions` 的同一张表，`frozenset`）与 `sys.float_repr_style = "short"`（本运行时 `repr(float)` 实测 7 组样本与参考逐字同，故可诚实声明，`test_builtin` 的 `load_tests` 据此挂上 `builtins` 的 doctest）。语料 `m5/corpus/24_import_chain_seams.py`（26 行输出）注册进 `Jy3LauncherTest.m5Corpus()`，覆盖三处修复点与五处顺带修复，在无 stdlib（`Jy3Process.run` 不设 PYTHONPATH，脚本自己把参考库插进 `sys.path`）下与 `python3.14` **逐字节 IDENTICAL**（两方 exit 0）。`./gradlew check` BUILD SUCCESSFUL（4m37s），1400 例 0 失败 0 错误 0 跳过（embedding 539、runtime 736、front-cpython314 95、harness 30；M5 语料 24/24）。（切片 22，2026-11-13）按异常类型与共同调用点把 `test_types` 的 37 err／6 fail 聚类后，修掉最大的非结构性簇：`types.SimpleNamespace` **18 err**（15 条 `calling 'SimpleNamespace' is not implemented` + 3 条 `subclassing 'SimpleNamespace' is not implemented`）——让 `PyType.NAMESPACE` 有真实值类型与类型字典（`__new__`／`__init__`（一个位置参数走 `keys()` 映射协议或对序列，参数过多句用实际类短名）／`__reduce__`／`__replace__`）、只读 `__dict__` member 描述符、子类（含 `__slots__ = ()`）继承实例字典、repr／str（`namespace(a=1)`／`Spam(a=1)`，跳过非 str 与空名键，自引用打 `namespace(...)`）、按字典相等的比较与 `unhashable type` 的哈希；修后 **ran 128／ok 102／fail 6／err 19／skip 2**（修前 128／84／6／37／2，**18 例 err→ok，无「只换错误」**），语料 `m5/corpus/25_simple_namespace.py`（185 行源、52 行输出）与 `python3.14` 逐字节 IDENTICAL；`./gradlew check` BUILD SUCCESSFUL（5m1s），1401 例 0 失败 0 错误 0 跳过（embedding 540、runtime 736、front-cpython314 95、harness 30；M5 语料 25/25）。剩余簇具名不修：UnionTests 8 err + 2 fail、MappingProxyTests 4 err + 1 fail、FunctionTests 2 err、单例 5 err、格式／构造 3 fail；`test_capsule_type`（`datetime_CAPI` capsule）与两类崩溃复刻（JVM 不崩）结构性跳过，引用计数／GC 时序／CPython 内部字段偏移一概不碰。**切片 23（2026-11-13）**接着修 UnionTests 那一簇，按 `Objects/unionobject.c` 的判定顺序重写 `PyUnionType`（`None`→`NoneType`、union 展平、`type_check` 走 `typing._type_check`；hashable 成员按 `PySet_Contains` 去重、unhashable 成员按 `PySequence_Contains`（已有成员为左，故元类 `__eq__` 会被触发）；单成员归并；`union_hash` 先逐个重试、全过则报 `union contains N unhashable elements`；`unions_equal` 的双向包含；union 的 `|` 永远 checked 而 `type`／alias 的 `|` unchecked），补 `_Py_make_parameters`／`_Py_subs_parameters`（`__parameters__` 按 identity 去重、`__typing_subst__`／`__typing_prepare_subst__`、嵌套 tuple／list 递归）、`GenericAlias.__reduce__` 与 `TypeVar.__reduce__`（后者返回名字、pickle 走 `save_global`）、`PyType.hash()`／`eq()` 尊重元类、`Classes.allocate` 的 `GenericAlias` 子类构造、`ForwardRef.__or__`／`__ror__` 与两个二元槽；**修前 UnionTests ran 29／ok 18／fail 2／err 8／skip 1，修后 29／28／0／0／1**（8 err→ok、2 fail→ok，全簇清零，无「只换错误」），`test_types` 全量 **128／112／4／11／2**（修前 128／102／6／19／2：ok +10、fail −2、err −8，正好这十例）；逐例 err→ok 为 `test_instantiation`（`int | ForwardRef` 缺 `ForwardRef.__ror__`）、`test_or_type_operator_with_TypeVar`／`test_or_type_operator_with_forward`（union `__getitem__` 缺 `__parameters__` 与替换）、`test_or_type_operator_with_genericalias`（`GenericAlias` 子类构造，以及 `object.__init__` 不该拒绝自带 `tp_new` 的类）、`test_union_copy`／`test_union_pickle`（`__reduce__` 未进类型字典，`object.__reduce_ex__` 看不见，退回 `copyreg` 的 `__newobj__` 配方）、`test_union_parameter_chaining`／`test_union_parameter_substitution`，fail→ok 为 `test_union_of_unhashable`／`test_unhashable_becomes_hashable`（`PyType.hash()` 原先忽略元类 `__hash__`）；语料 `m5/corpus/26_union_type.py` 与 `python3.14` 逐字节 IDENTICAL；`./gradlew check` BUILD SUCCESSFUL（4m50s），1402 例 0 失败 0 错误 0 跳过（embedding 541、runtime 736、front-cpython314 95、harness 30；M5 语料 26/26）。**切片 24 已达成并实测（2026-11-13）**：`mappingproxy` 按 `descrobject.c` 重写为持有交进来的映射本身（纯 `dict` 保留快路径），构造接受 `PyDict.bodyOf` 非空／窗口自身／具有 `__getitem__` 的映射，显式拒绝 `list`／`tuple` 与无下标者（`mappingproxy() argument must be a mapping, not X`），`__len__`／`__getitem__`／`__contains__`／`__iter__`／`keys`／`values`／`items`／`copy`／`get`／`__reversed__` 全转发到底下那个映射，`|` 双向走底层映射的 union、`|=` 报 `'|=' is not supported by mappingproxy; use '|' instead`，两窗按值比较（`p < p` 报 `'>' not supported between instances of 'dict' and 'dict'`）、`hash` 取映射自身；MappingProxyTests 的 4 err（`test_missing`／`test_chainmap`／`test_constructor`／`test_hash`）与 1 fail（`test_customdict`）全清零。三例 `__format__` 判定为两个根因：int 的 `#` 前缀未与零填充同 glue（`format(100,'#012b')` 应 `0b0001100100`）与 int／float 共用的分组＋零填充次序（`format(1234,'010,')` 应 `00,001,234`、`format(1.2,'010,.2f')` 应 `000,001.20`）一并修好，`test_int__format__`／`test_float__format__` 转 ok；`float('5\0')` 是独立的解析根因（应抛 `ValueError` 而未抛），具名不修（`test_float_constructor`）。`test_types` 全量 **128／119／1／7／2**（修前 128／112／4／11／2：ok +7、fail −3、err −4）；语料 `m5/corpus/27_mappingproxy.py` 与 `python3.14` 逐字节 IDENTICAL；`./gradlew check` BUILD SUCCESSFUL（4m56s，23 个可执行任务全绿；M5 语料 27/27）。**切片 25 已达成并实测（2026-11-13）**：`test_builtin` 的 1009 err 先分层再动手，**A 结构性 801**＝`ImmortalTests` 三方法 × 267 `subTest` 全报 `sys.getrefcount` 缺失；**B M6-a 162**＝`compile()` 的 mode／optimize／flags／dont_inherit 门；**C doctest 噪声 14**＝traceback 全落 `doctest.py:1552` 的 `sys.gettrace()`，docstring 一行未执行；**D 真实 32 err + 18 fail**。修掉真实层最大的 PEP 553 `breakpoint` 簇：`builtins.breakpoint` → `sys.breakpointhook`，默认 hook 按 `PYTHONBREAKPOINT` 的五种读法，失钩报 `lost sys.breakpointhook`；同簇暴露 `object.__ne__` 一直按 identity 回答，改为取反值自己的 `__eq__`。度量 `test_builtin` 修前 147／70／18／1009／7 → 修后 147／83／17／997／7（ok +13、fail −1、err −12，无「只换错误」），剔除 801+14 的真实口径 **194 → 182 err**，再扣 M6-a 则 **32 → 20**；语料 `m5/corpus/28_breakpoint.py` 与参考逐字节 IDENTICAL（M5 语料 28/28）；`./gradlew check` BUILD SUCCESSFUL（5m2s，23 个可执行任务全绿，**切片 26 已达成并实测（2026-11-13）**：只看 D 层（剔 A 结构性 801、B M6-a 165、C doctest 14），对余下 17 err + 17 fail 再聚类，最大同根因是 **帧的 builtins 应取自 globals 的 `__builtins__`**（CPython `f_builtins`：模块取其 `__dict__`、其余原样保留）：新建 `Frame.builtins()`，`LOAD_GLOBAL`、`LOAD_BUILD_CLASS` 的 `__build_class__`、`IMPORT_NAME` 的 `__import__`（五参数 `name/globals/locals/fromlist/level` 透传）与 `PyRuntime.builtin` 的 `iter` 一律改问它。一并转 ok：`test_eval_builtins_mapping`、`test_eval_builtins_mapping_reduce`、`test_exec_builtins_mapping_import`、`test_exec_globals`、`test_exec_globals_dict_subclass`；`test_exec_globals_frozen` 只是换错误（推进到第 971 行 read-only globals 的 dict 子类结构墙）。度量 `test_builtin` 修前 147／83／17／997／7 → 修后 147／88／13／996／7（ok +5、fail −4、err −1），真实口径 **34 → 29**（D_err 17→16、D_fail 17→13，无新增失败）；语料 `m5/corpus/29_eval_exec_builtins.py` 14 段与参考逐字节 IDENTICAL（M5 语料 29/29）；`./gradlew check` BUILD SUCCESSFUL（5m5s，23 个可执行任务全绿，1405 例 0 失败 0 错误 0 跳过）。余下具名不修：decimal（`_decimal` 缺失）、`gc.is_tracked`、`os.get_inheritable`、`ord(bytes)`、`min`／`max` 的 `default` 与多位置参数、`type()` 家族、容器 repr 递归、`eval` 局部映射、`exec(closure=...)`、`ShutdownTest.test_cleanup`（环境不可执行）。切片 27 转到 `test_fstring`（修前 ran 95／ok 74／fail 11／err 14）：`Formats.apply` 是封闭家族、从不问 `type(value).__format__`，新增 `Formats.formatValue`（`PyObject_Format`）并接入 `FORMAT_SIMPLE`／`FORMAT_WITH_SPEC`、`format()`、`str.format`，3 err→ok、2 fail→ok、1 err 只换错误（ran 95／ok 79／fail 10／err 10）；语料 `m5/corpus/30_fstring_format.py` 20 段与参考逐字节 IDENTICAL（M5 语料 30/30）；`./gradlew check` BUILD SUCCESSFUL（5m3s，1406 例 0 失败 0 错误 0 跳过）。余下具名不修：`compile(AST)` 2 例、`os.scandir` 未实现导致的 `temp_cwd` 链 5 例、`sys.executable` 非绝对路径 2 例（script_helper 子进程）、`decimal.Decimal`（`_decimal` 缺失）、SyntaxWarning 面 4 例、模块 repr 缺少 "from" 路径、f-string 表达式被当作 docstring。切片 28 转到 `test_exceptions`（排除递归挂死例后 ran 112／ok 74／fail 30／err 18／skip 14，条目计）：14 skip 全为环境探测，无本方缺口；把 7 个「异常状态清理」用例一次修掉——根因不在 `POP_EXCEPT`，而是 `gc.collect()` 从不向 JVM 要回收，`test.support.gc_collect` 连调三次后 weakref 仍见对象；`GcModule.collect` 改为调用 `System.gc()` 后 5 个 `test_generator_*_cleanup_exc_state` 与 `test_recursion_error_cleanup` 转 ok（ran 112／ok 80／fail 24／err 18／skip 14；`testExceptionCleanupState` 余 1 个依赖引用计数即时释放的 subTest，具名不修）；语料 `m5/corpus/31_exception_cleanup.py` 与参考逐字节 IDENTICAL（M5 语料 31/31）；`./gradlew check` BUILD SUCCESSFUL。余下具名不修：`test_recursion_in_except_handler` 因 `sys.setrecursionlimit` 不执行而挂死、`script_helper` 子进程簇 5 例（`sys.executable` 非绝对路径）、NameError 建议 3 例、SyntaxError 偏移 4 例、`__del__` 终化（`test_3114`）、`sys.unraisablehook`、cp437、`marshal`。切片 29 转到 `test_descr`（复跑 ran 163／ok 112／fail 23／err 20／skip 8，条目计；任务给的 190／111／23／21 与实测不符，按复跑记）：按落点聚成五簇——内建类型子类化 9 err（`complex` 2、`module` 5、`bytes` 1、`NoneType` 1）、`sys.getsizeof` 2 err、`script_helper` 子进程 1 err、`__del__` 终化与类卸载 4 fail（`test_delete_hook`／`test_slots`／`test_subtype_resurrection`／`test_remove_subclass`）、余下是属性协议本身的洞。这一片只修最后一簇，把它在 CPython 会跑的五处补齐：`super` 代理自己也是描述符，valueless 的那一个被实例读到时才拿到值、已经带值的原样交回；只有 `__set__` 而没有 `__get__` 的成员不再抢在实例字典前面（CPython 的 `f != NULL && PyDescr_IsData`），实例与类两侧同一条；类字典里留下 `__getitem__` 这个名字就够让 `iter()` 走序列协议，property 也照样被逐个下标调用；`@classmethod` 的 `__new__` 先绑定、类型照样占第一个位置（函数因此见到 cls 两次）；method-wrapper 的 hash 按接收者身份而不是它的 `hash()`；写了 `__slots__` 却没有 `__weakref__` 的类拒绝 weakref。修后 163／118／21／16／8：6 例转 ok＝err→ok 4（`test_funny_new`、`test_metaclass`、`test_method_wrapper`、`test_properties`）＋fail→ok 2（`test_set_and_no_get`、`test_weakrefs`）；`test_supers` 仍 err，因 `class mysuper(super)` 落回内建类型子类化这条既有具名偏差。语料 `m5/corpus/32_descriptor_protocol.py` 覆盖五处并把 `__main__` 下类名的 repr 一并钉住，与参考逐字节 IDENTICAL（M5 语料 32/32）；`./gradlew check` BUILD SUCCESSFUL。余下具名不修：内建类型子类化（`complex`／`module`／`bytes`／`NoneType`，`NotImplementedError`）、`sys.getsizeof`、`script_helper` 子进程（`sys.executable` 非绝对路径）、`__del__` 终化（JVM 回收时机不确定）、类卸载（JVM 类不卸载）、`sys.setrecursionlimit` 不执行导致的递归挂死。切片 30 开内建类型子类化：先按 `class X(T)` 在参考 3.14.10 上逐族实测——可作基的是 `float`／`complex`／`bytes`／`bytearray`／`dict`／`set`／`frozenset`／`list`／`module`／`super`／`enumerate`，参考自己拒绝（`TypeError: type 'T' is not an acceptable base type`）的是 `memoryview`／`range`／`slice`／`NoneType`／`bool`／`function`。按能带动的例数开前两族：`module`（5 例）与 `complex`（2 例）。`module` 照 `moduleobject.c`——`module.__new__` 只建空字典且忽略实参、`module.__init__` 写 `__name__`／`__doc__`／`__package__`／`__loader__`／`__spec__`、`__getattribute__`／`__setattr__`／`__delattr__` 走对象协议（类成员先于字典、`__dict__` 仍只读）、`__dir__` 只列字典键；`PyModule` 因此允许以 Python 类为 type。`complex` 照 `PyIntSubclass` 新写 `PyComplexSubclass`（值在 `__new__` 定死、`__init__` 其后照跑、`__slots__` 经 `PyObject` 新增的按 `(owner, name)` 槽表存、hash 与比较按值、二元／一元槽回落 `Specials.invoke`）。另把 `Classes.refusesBase` 与 `NotImplementedError` 分开：参考自己拒绝的 6 个基报同名 `TypeError`，只把「参考允许、运行时未开」留 `NotImplementedError`。修后 test_descr 163／122／23／10／8（修前 163／118／21／16／8）：err→ok 4＝`test_complexes`、`test_dir`、`test_uninitialized_modules`、`test_unsubclassable_types`；err→fail 2＝`test_rich_comparisons`、`test_module_subclasses`（越过子类化墙后落到真断言）；只换错误 2＝`test_set_dict`、`test_object_class_assignment_between_heaptypes_and_nonheaptypes`。语料 `m5/corpus/33_builtin_subclasses.py` 与参考逐字节 IDENTICAL；未开族具名：`float`（无独立用例、值无 `PyFloatSubclass`）、`bytes`／`bytearray`（`PyBytes` 为 final 且带缓存单例，1 例）、`set`／`frozenset`（`PySet` final、hash 缓存与单例结构未拆，无独立用例）、`super`（`test_supers` 1 例，需 `PySuper` 允许子类）、`enumerate`（无对应用例），`list`／`dict` 的既有基础不在本片复核。切片 31 按判定表开下一批前两族：`float` 与 `bytes`。`float` 照 `PyComplexSubclass` 新写 `PyFloatSubclass`（同一个 double、`__slots__` 走 `(owner, name)` 槽表、hash 与比较按值、二元／一元槽 `Specials.invoke` 后回落），`floatsNew` 与 `Classes.allocate` 分派；同时把「基类型操作在子类上返回精确基值」补上：`Numeric.floatFloat` 与 `Constructors.floating` 对 `float` 子类复制成精确 `float`，于是 `+f`、`float(f)`、`f.__float__()` 与 `float.__new__(F, 2.5)` 的类别都与参考一致。`bytes` 照同一模板新写 `PyBytesSubclass`，`constructorNew` 增 `BYTES` 分支（`str`／`tuple` 旁加一），`Classes.allocate` 分派；切片、拼接、重复、`upper()`／`split()` 仍回落到基类实现，因此答案是普通 `bytes`，`hex()`／`decode()` 与 `__buffer__` 在子类实例上照常作答。语料 `m5/corpus/34_float_bytes_subclasses.py` 与参考逐字节 IDENTICAL。`test_descr` 163／123／23／9／8（修前 163／122／23／10／8）：err→ok 1＝`test_buffer_inheritance`；`test_basic_inheritance` 仍在第 2824 行 `(+a).__class__ is int` 处失败（int 的一元槽尚未复制成精确 `int`，本片未动），因此其后的 `precfloat` 段未被执行。`test_types` 128／119／1／7／2 不变：`test_get_original_bases` 从 `NotImplementedError: subclassing 'float'` 前移到第 1559 行 `typing.NamedTuple` 与 `typing.Generic` 的布局冲突。`bytearray` 不随本片开：它与 `bytes` 不共用机制——值可变、`repr` 带子类名、`+=` 保留子类、`__init__` 往已有值里填，需要独立的子类类。切片 32 开 `bytearray`、`set` 与 `frozenset` 三族。`bytearray` 按切片 31 的判定单独做：`PyByteArray` 去 `final`、构造器接 `kind`，新写 `PyByteArraySubclass`——值可变，`__init__` 走 `fillByteArray` 往同一 run 里填（二次 `__init__` 替换首次写下的内容），`repr`／`str` 为 `X(b'...')`（`str` 不落到类写的 `__repr__`，因为 `bytearray_str` 是自己的槽），切片／拼接／`copy()` 仍回答精确 `bytearray`，`+=`／`*=` 原地改值并保留子类。`set`／`frozenset` 共用一套机制：`PyFrozenSet` 去 `final`、构造器接 `kind`，新写 `PySetSubclass` 与 `PyFrozenSetSubclass`；`\|`、`&`、`-`、`^` 与 `copy()` 均回答精确基类（`emptyLike`／`detached` 本就是基类型），`\|=` 等四个就地运算保留子类，`frozenset` 的 hash 按内容、子类 `copy()` 回精确 `frozenset`，`repr` 为 `X({1, 2})`／`X()`。`Classes.canDeriveFrom` 加三族、`Classes.allocate` 按 `kind.matches` 分派（`frozenset` 在 `__new__` 读入参数，`set`／`bytearray` 留给 `__init__`），`setsNew`／`bytearraysNew`／`frozenSetsNew` 改为按 `kind` 造值，新增 `TypeDict.frozenSetOfType` 共用 `frozenset_new` 口径（计数句用 `type->tp_name`，关键字句只在类无自有 `__init__` 时出现），`makesItsOwnValues` 加 `FROZENSET`。语料 `m5/corpus/35_bytearray_set_subclasses.py` 与参考逐字节 IDENTICAL。`test_descr` 163／123／23／9／8 与切片 31 持平（三族在 `test_descr` 里没有独立用例）；`test_types` 本片未重跑，仍按切片 31 的 128／119／1／7／2 记。切片 33 做整体复扫、重新定位重心，不按切片 32 的结论往下挖。**① 53 个纯 Python 模块导入普查**（切片 125 的同一份真实名单，`/tmp/scan120.py`）：**51/53**（切片 125 为 24/53）。涨的 27 个是原先断在 `_collections_abc.py:94` 的 `async def` 的整批模块——async 家族落地后它们逐个完整导入；`inspect` 也从 `ast.py:23` 的 `_ast` 越过。余下两条断点都换了根因：`_pyio` 断在 `_pyio.py:38` 的 `sys.flags.dev_mode`（本运行时的 `sys.flags` 没有这个名），`pydoc` 断在 `pydoc.py:59` 的 `importlib._bootstrap`（`_ast` 已解，卡在 bootstrap 子模块未登记）。**本节自此以 51/53 为准**，PLAN-progress 里 M4 行的 24/53 是当时的记录，不回改。**② 七个判据目标复跑**（`jy3` 驱动，`PYTHONPATH` 指向参考 3.14.10 stdlib）：`test_class` 0 例（模块体第 859 行 `_testinternalcapi`）、`test_exceptions` 112／80／24／18／14、`test_generators` 59／36／44／13／1、`test_builtin` 147／90／14／993／7、`test_fstring` 95／79／10／10／0、`test_types` 128／119／1／7／2、`test_descr` 163／123／23／9／8。**结构性层单列**：`sys.getrefcount` 801 err（`test_builtin` 的 `ImmortalTests` 三方法各 267 个 subTest）、doctest 的 `sys.gettrace` 23 err（`test_builtin` 14 ＋ `test_generators` 9）、`script_helper` 子进程 18 err ＋ 18 fail（`sys.executable` 是裸名 `jy3`）、`sys.getsizeof` 2 err、`__del__` 终化 4 fail（`test_descr`）＋ `test_3114`。**③ 下一片候选排序**（能带动例数 × 可做性）：(1) `sys.executable` 绝对化——`script_helper` 簇约 36 例，根因是启动脚本没有把自身路径交给 `sys.executable`，子进程按 PATH 找不到 `jy3`，可做性中；(2) M6-a 的 `compile()` 模式／优化级／flags——`test_builtin` 164 err，根因是编译器只实现默认 `exec` 模式，可做性中高但属 M6-a 里程碑；(3) SyntaxWarning 面——`test_fstring` 8 fail，根因是前端不发编译警告，可做性中；(4) `pydoc` 的 `importlib._bootstrap`——1 个模块，根因是导入机没把 bootstrap 子模块登记进 `sys.modules`，可做性中；(5) `_pyio` 的 `sys.flags.dev_mode`——1 个模块，根因是 `sys.flags` 缺名，可做性高但只带 1 模块。本片只交复扫与排序，候选 (1) 未开工，按预算限制具名。 **④ 切片 34：`sys.executable` 绝对化。** Gradle 的 `startScripts` 往 unix 启动脚本的 `set --` 里注入 `"-Djy3.executable=$APP_HOME/bin/jy3"`，`PyRuntime.executable()` 把它规整成绝对路径；`java -cp … org.python.util.jy3` 这类没有启动器的入口仍如实回答裸 `jy3`，不伪造路径。要让子进程真正跑通还差两处：`_signal.SIGKILL`（`Popen.kill` 先取常量再判进程是否已退）与 `-X faulthandler`（JVM 本来就会在崩溃时打印栈）。实测：`subprocess.run([sys.executable, "-c", "print(21*2)"])` 回到 `42`；`script_helper.assert_python_ok("-c", "print(12345)")` 成功，子进程用的就是 `build/install/jy3/bin/jy3`，不是 `python3.14`。新语料 `36_sys_executable.py` 覆盖脚本、`-c`、`-S`、stdin 四路，并让子进程回答同一组性质，与参考逐字节一致。修前修后：`test_exceptions` 112／80／24／18／14 → 112／80／39／3／14；`test_descr` 163／123／23／9／8 → 163／123／24／8／8；`test_fstring` 95／79／10／10／0 → 95／80／10／9／0。净增 ok 只有 1 例：原先 15 个 `FileNotFoundError: "jy3"` 现在真的起得来，但这些用例给子进程还带 `-Wd`／`-X utf8`，jy3 对两者仍按「未实现」退出，err 于是转成 fail——根因已从 `sys.executable` 移到选项面。下一片首选改为 `-W` 与 `-X utf8`（正对 test_exceptions 那 15 例；`-X utf8` 要先判明是如实实现还是继续具名拒绝），其余候选顺延。**M5 切片 35（2026-11-14）· 选项面**：`-W` 接受 `-W arg` 与粘连 `-Warg`，字符串**原样**放进 `sys.warnoptions`（`action[:category[:message[:module[:lineno]]]]` 的语法归 `warnings._processoptions`，`-Wall`／`-Wd` 是它按前缀展开的缩写）；`-W error` 真的把警告变成异常、`-W ignore` 真的静音（语料实测）。`-X` 只接受三键：`utf8`（源码、文件系统与三条流本来就全 UTF-8，`utf8_mode` 恒 1，该键要的正是已然成立的）、`dev`（= `-W default` + faulthandler，`dev_mode=True` 且 `default` 排在用户 `-W` 之前）、`faulthandler`（JVM 崩了本就打栈）；其余**具名拒绝** exit 3——`tracemalloc`（无此模块）、`importtime`（不做逐条 import 计时）、`int_max_str_digits`（int→str 不设上限）、其它键；不把不认识的键收进 `sys._xoptions` 了事（参考会那样做，那等于静默吞掉）。`sys.flags` 补齐十八个成员，每个答「本运行时真的怎么做」：`dont_write_bytecode`／`no_site`／`no_user_site`／`quiet` 随 `-B`／`-S`／`-s`／`-q` 置 1（这些开关的承诺本就成立：从不写 .pyc、从不 import site、从不加用户目录、没有 banner 可静音）；`ignore_environment`／`isolated` 恒 0（`-E`／`-I` 接受但不施加，PYTHONPATH 仍被采纳）；`optimize`／`bytes_warning` 恒 0（`-O`／`-b` 具名拒绝）；`hash_randomization` 恒 0（FNV-1a 无种子）；`utf8_mode` 恒 1；`int_max_str_digits` 为 0（无上限）；`dev_mode`／`safe_path` 为布尔；顺带修好 `_pyio` 在模块作用域读 `sys.flags.dev_mode` 的断点。语料 `37_command_line_options.py` 用 `sys.executable` 起十路子进程（`-Wall`、`-W error -W ignore::DeprecationWarning`、`-Wignore`、`-Wd -X utf8`、`-Xutf8`、`-X dev`、`-X faulthandler`、`-B -S -s -q`、`-W error` 真变异常、`-W ignore` 真静音），只打印两方一致的值，与参考**逐字节一致**。实测 `script_helper.assert_python_ok("-Wd","-X","utf8","-c",…)` 全链路：子进程是 jy3、`warnoptions == ['d']`、stderr 空。修前修后（用 `java -cp … org.python.util.jy3` 复现「无启动器」的旧形取修前）：`test_exceptions` 112／80／24／18／14 → 112／82／27／3／14；`test_descr` 163／123／24／8／8 → 163／123／24／8／8；`test_fstring` 95／80／10／9／0 → 95／80／10／9／0。**哪些 err 真转 ok**：`test_file_source` 与 `test_multiline_not_highlighted` 两个方法整体转 ok（后者两个子测试全过）；`test_assertion_error_location` 的 11 个子测试 err 变成 2 个 fail——子进程真的起来了，9 个子测试转 ok，剩 2 个卡在断言消息的 latin-1／BOM 渲染；`test_non_utf8` **只是换了错误**（err→fail，剩的是措辞 `on line 1` 对 `in file`）；`test_unraisable`／`test_encodings`／`testRaising` 三个 err 与选项面无关，原样留着。`test_descr`／`test_fstring` 数字不动：前者缺的是给 `__bases__` 赋值时的 RuntimeWarning，后者 9 个 err 全因 `os.scandir` 缺失（tempcwd 清理失败连锁）与 `compile()` 不吃 AST。剩余具名缺口：`-E`／`-I` 未施加、`-b` 无 BytesWarning、`-O` 无 `__debug__`、`-X importtime`／`tracemalloc`／`int_max_str_digits` 拒绝。 **切片 36（`test_generators`）**：先把 44 fail + 13 err 按落点聚簇——**36 fail 全在 `test_modify_f_locals` 的 36 个子测试**（唯一大簇，一个方法）、1 fail `test_name`、1 fail `test_except_throw_bad_exception`、1 fail `test_gen_3_arg_deprecation_warning`、1 fail `test_frame_locals_outlive_generator`，余下 4 fail + 6 err 落在终结／引用计数面（`test_generator_resurrect`、`test_close_releases_frame_locals`、`test_exhausted_generator_frame_cycle`、`test_close_clears_frame`、`test_frame_resurrect`、`test_refcycle`、`test_new_gen_from_gi_code`）；另 9 err 是 `__test__` doctest 卡在 `sys.gettrace`。**修法**：给函数帧补上参考 3.13 起才有的 `FrameLocalsProxy`——`frame.f_locals` 不再是快照拷贝，而是窗口：读走本地槽（cell 穿盒），写进槽（cell 写盒，闭包立刻看见），代之名不对的键落进旁挂字典、`len`／`keys`／迭代一并列出，删本地名按参考回 `ValueError: cannot remove local variables from FrameLocalsProxy`，缺名回 `local variable 'x' is not defined`；生成器的 `__name__`／`__qualname__` 改为取**创建时**函数对象上的名字（`_Py_MakeCoro` 的规矩），不再读 `co_name`；`throw()` 的两处：3 参签名发 `DeprecationWarning`（真的从 Java 调进 `warnings.warn`），`__new__` 返回非异常的类**把错误留在飞**再进帧（而不是从 `throw()` 直接抛给调用方），于是 `throw` 的 TypeError 由生成器里的处理器决定、生成器随之完成；`sys.gettrace()` 如实答 `None`、`settrace(None)` 清空（本就无 trace 机制可清）、`settrace(函数)` 具名 `NotImplementedError`。**修前修后** 59 ran：36 ok／44 fail／13 err／1 skip → **41 ok／13 fail／4 err／1 skip**。**真通过**：`test_modify_f_locals` 的 36 个子测试全转 ok（`.0` 改写成迭代器即换源、改写非迭代器则由 `FOR_ITER` 拒为 `TypeError`），`test_name`、`test_except_throw_bad_exception`、`test_gen_3_arg_deprecation_warning`、`test_frame_locals_outlive_generator` 转 ok。**只换错误**：9 个 doctest err→fail，因为它们接着卡在 `compile(..., 'single')`（M6-a），不是本片能解；`test_frame_locals_outlive_generator_with_exec` 仍是 err（`exec` 对传入的 locals 字典没有写回）。**结构性具名**：4 个 fail + 2 个 err 要确定性终结／引用计数（JVM 无引用计数、`__del__` 不在收集时运行），`test_refcycle` 缺 `sys.getrefcount`，`test_new_gen_from_gi_code` 要能调用由 `types.FunctionType` 造出的函数对象。语料 `m5/corpus/38_generator_frame_locals.py` 覆盖上述每一点（含 `sorted(proxy)`、extras 的增删、cell 写穿、键错消息、`throw` 两种拒绝），与参考逐字节 **IDENTICAL**。**切片 37 `_csv` 已落地（2026-11-15）**：`CsvModule` 复刻 `Modules/_csv.c` 的 9 状态机与全部拒绝原文（含 `iterator has already advanced the reader`）；`import csv` 由 `ModuleNotFoundError: No module named '_csv'` 转为可用，`test_csv` 为 ran 134／ok 66／fail 0／err 64／skip 4（64 err 全为 `TemporaryFile("w+")` 的 `io` seek 缺口，与 `_csv` 无关）；语料 `csv_corpus.py` 142 条与参考仅剩 1 条框架级措辞差（只读属性写入文案）。**切片 38 `io` 的 seek 能力已落地（2026-11-15，与 `_ssl` 调序）**：原按 §3.3 顺序下一片是 `_ssl`，但切片 37 的 64 条 `test_csv` err 全部落在 `TextIOWrapper.tell`／`seek` 的 `underlying stream is not seekable` 上，切片 28 也已具名同一断点，故先修 `io`，`_ssl` 顺延为本轮之后的第一片。改动三处：`PyStream.tell` 与 `seek` 由无条件拒绝改为按 `textio.c` 语义走缓冲层（`tell` = 缓冲位置 − 未取走的解码文本所占 octets − 半字符；`seek` 只放行 `(cookie, SEEK_SET)`／`(0, SEEK_CUR)`／`(0, SEEK_END)`，三句拒绝原文照参考）；`open()` 与 stdin 两条构造路径补上对缓冲层 `seekable` 的一次探测（此前只有 `__init__` 路径有）；`Open.fileIo` 对管道 fd 改取 `Fds.inputStream`／`outputStream`，`io.FileIO(pipe_fd)` 不再以空 `InputStream` 触发 NPE。`test_csv` 由 134／66／0／64／4 变为 **134／130／0／0／4**；语料 `io_corpus.py` 除 universal-newline 中间块 cookie 一行外与参考逐字节一致（该行的偏差已在 PLAN-progress 具名）。；*切片 49 `bind`/`listen` 分离与 `close`/FIN 语义已落地（2026-11-15）*：`bind()` 对 SOCK_STREAM 改为用客户端 `SocketChannel` 占住地址（`Handle.reservation`），`listen()` 才关掉预留、以 `ServerSocketChannel`（`SO_REUSEADDR`，Unix 先删名字）重绑并置 `listening`，`accept()` 要求 `listening`；未 listen 端口在 macOS 上与参考同为 `ETIMEDOUT`(60)，`connect_ex` 未监听 60／已监听 0／无进程 61／带 timeout 35，`PosixModule` 的 `read`/`write`/`close` 接入 socket 伪描述符（`SocketModule.owns`），`makefile` 读端在写端关闭后得 `b''`、`close()` 幂等、关序两种都对；`test_ssl` 由「143 例后停住」变为 **207／ok 101／fail 42／err 29／skip 35**（两例既有 SSL 缺口具名 skip），`test_io`／`test_csv`／`test_tarfile` 与切片 48 一致，`test_subprocess` 为 339／ok 151／fail 15／err 25／skip 148（5 例大管道 communicate 与修前同样挂死），`test_socket` 仍因 `method.__call__` 缺口跑不了，`check` 单独跑 BUILD SUCCESSFUL。；*切片 50 `__call__` 属性面与 `test_socket` 解锁已落地（2026-11-15）*：`function`／`method` 两个类型的字典各补一行 WRAPPER 形 `__call__`（`PyFunction` 不再自答），逐类真值表与参考 3.14.10 一致；`test_socket` 由 `done.wait()` 挂死变为 **749／ok 186／fail 8／err 24／skip 531**（81 秒），途中把四处会杀 VM 的未检查 Java 异常改回 Python 异常（负 `recv*` 长度、`sendto` 非元组地址、端口越界、Unix 代理项路径），七套回归逐项与基线一致，`check` 单独跑 BUILD SUCCESSFUL。 |

## 2. 切片 39–46 补记（原文，位于原 §3 里程碑表之后）

**切片 39 阻塞 IO 期间释放 GIL 已落地（2026-11-15，与 `_sqlite3` 调序）**：原按 §3.3 下一片是 `_sqlite3`；本轮按 `test_io` 两个断点先取证再改，`_sqlite3` 顺延。**取证（推翻旧记）**：`/tmp/gil_repro.py`（线程 A `os.read(pipe)` 阻塞，main `time.sleep(0.2)` 后 `os.write`）修前永不返回；`jcmd Thread.print` 见 `python-thread-2` 持 GIL 停在 `Fds.read` → `Pipe.wait()`，`main` 停在 `ThreadModule$Lock.acquire` → `Gil.resume` 等 `ReentrantLock`——是真死锁，不是「线程桩非真并发」（切片 18 已把 Python callable 挂到真 Java 线程）。**集中式修法**：`Gil` 新增 `blockingIO(Wait<T>)`（可抛 `IOException`）／`blocking(Supplier<T>)`／`blockingRun(Runnable)` 三个统一入口，一律 `int holds = suspend(); try { body } finally { resume(holds); }`。**释放点清单（16 处）**：①`Fds.read` stdin（`System.in.read`）；②`Fds.read` 文件（`RandomAccessFile.read`）；③`Fds.read` 管道（`pipe.wait()` 等字节／EOF）；④`Fds.write` 文件（seek＋write）；⑤`PyFileIO.octets`；⑥`PyFileIO.writeOctets`；⑦`SocketModule.acceptOne`；⑧`connectOne`；⑨`readStream`；⑩`writeStream`；⑪`receiveDatagram`；⑫`SocketModule.ready()` 两处 `selector.select`；⑬`PosixSubprocessModule.waitpid`；原有 ⑭`TimeModule.sleep`／⑮`SelectModule.select`／⑯`ThreadModule$Lock.acquire`。**关键约束（写进 `Gil` 注释）**：`resume` 必须在该 Java monitor 释放之后，故 `Fds`／`PyFileIO` 是 `suspend()` 包住整个 `synchronized` 块，而不是在块内调 `blockingIO`——否则另一线程持 GIL 等这个 monitor、本线程持 monitor 等 GIL，反转死锁；异常路径由 `finally` 恢复，`writeOctets` 的 `IOException` 仍转 `writing error`。**`test_io` 断点一**（`CIOTest.test_optional_abilities`）：修前不返回，修后越过（在 671 例之内）；**断点二未越且与 GIL 无关**——`jcmd` 见 main RUNNABLE 在 `Fds.append`（`Fds.java:639`，CPU 101s），根因是进程内模拟管道无界扩容、`os.set_blocking(w, False)` 后写不抛 `BlockingIOError(EAGAIN, …, characters_written)`、空管道 `raw.read()` 返回 `b''` 而非 `None`，具名不修；排除 `test_nonblock_pipe_write_bigbuf`／`test_nonblock_pipe_write_smallbuf` 后全套 **671 ran／350 ok／109 fail／247 err／20 skip**。**`BytesIO.__init__`**：`PyBytesIO` 补 `initRow`（`initial_bytes`，0–1 参），`test_tarfile` 768 例由 393／23／3／349 → **396／23／0／349**（3 条 err 转 ok，超过 394 基线）。**无退复核**：`test_thread` 34／29／0／3／2、`test_asyncio.test_threads` 6／6／0／0／0 与切片 18 逐位相同；`test_threading` 核心五类（Lock／Condition／Event／Semaphore／Barrier）56／52／0／2／2（2 err 是 `lock` 不可弱引用，与 `test_thread` 同源）；全模块仍停在 `test_finalize_with_trace`／`test_join_nondaemon_on_shutdown` 这类 `assert_python_ok` 子进程用例（属切片 18 的 31 名排除集），排除集不同故 193／167 不可直接对齐，如实记。**语料** `/tmp/corpus39.py`（阻塞读＋写唤醒、两个 `sleep(0.3)` 重叠、主线程 sleep 期间计数线程真在跑、三线程管道顺序、写端关闭后读回 `b""`）与参考 3.14.10 **逐字节 IDENTICAL**。**门禁** `./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` 单独跑 BUILD SUCCESSFUL。 |

**切片 40 非阻塞管道／fd 的 `EAGAIN` 语义已落地（2026-11-15）**：断点二 `CMiscIOTest.test_nonblock_pipe_write_bigbuf`／`smallbuf` 的根因是模拟管道无界扩容＋`set_blocking(False)` 语义缺失，不是 GIL。**参考取证**（`/tmp/nb_ref2.py`–`nb_ref6.py`，3.14.10）：`os.write` 写满管道 → 2 参 `BlockingIOError(35,'Resource temporarily unavailable')`（无 `characters_written`）；`FileIO.write` 满 → `None`、有空间 → 部分计数；`BufferedWriter` 满 → `BlockingIOError(35,'write could not complete without blocking',N)`，N 含已写与仍在缓冲的字节，flush 零进展报 0；raw 非阻塞空读 `read`／`readall`／`readinto` 一律 `None`，`BufferedReader` 的 `read`／`read(n)` → `None`、`read1` → `b''`、`readline` → `b''`；EOF 仍 `b''`；`BlockingIOError` 只在 3 参时有 `characters_written`（`test_exception_hierarchy` 断言 0 参／2 参 `AttributeError`）。**修法**：① `Fds.Pipe` 由无界扩容改为定长 64 KiB（`PIPE_CAPACITY`），`append` 改为带 offset／count 的区间写入，新增 `PIPE_BUF`=4096；非阻塞 `write` 取 `room`，`len<=PIPE_BUF && room<len` 时返 0（原子写不可拆），否则写 `min(room,len)` 并返回实写数；阻塞 `write` 循环 `wait()`＋`Gil.suspend()`；`writable()` 满时答不可写。② `Fds.read` 非阻塞空且写端未关返 `null`，`inputStream` 抛 `WouldBlock`，新增 `DescriptorOutput.writeCount(byte[])` 供部分写计数。③ `PyFileIO.octets` 返 `null`，`read`／`readAllValue`／`readline` 据此返 `None`，`write`／`writeOctets` 返实写数（0 → `None`），并补齐原为 `TypeError` 桩的 `readinto(bytearray)`。④ `PyBufferedReader` 重写 `write` 为参考算法（空缓冲且剩余 > `BUFFER_SIZE` 直写；缓冲满且有剩余 → flush；flush 零进展 → `BlockingIOError(35,'write could not complete without blocking',consumed)`），并让 `read`／`readAll`／`restartOfRaw`／`fetch` 的 `None` 穿透、`read1` 重解释成 `b''`。⑤ `PosixModule.os.read`／`os.write` 在 would-block 时抛 2 参 `BlockingIOError(35,'Resource temporarily unavailable')`。**修前修后**：两条断点由挂死（`jstack` 停在 `Fds.append` 自旋）→ **2/2 通过（0.015s）**；整模块 `test_io`（3.14.10 该文件自身 `MiscIOTest` 缺 `open`／`BlockingIOError` 属性，参考实跑同样 `AttributeError`，用 /tmp 驱动只补这几个属性、不动测试体）**675 ran／350 ok／111 fail／249 err／20 skip**。**回归持平**：`test_csv` 134／130／0／0／4、`test_tarfile` 768／396／23／0／349、`test_threading` 五类 56／52／0／2／2、`test_asyncio.test_threads` 6／6／0／0／0。**语料对拍** `/tmp/nb_corpus.py` 覆盖非阻塞小数据全成功、超容量 `BlockingIOError`＋`characters_written`、raw 三种空读返值、`BufferedReader` 重解释、阻塞模式对照、`select` 两模式（非阻塞 0 超时／阻塞等待／满管道不可写／排空后可写／空管道 50ms 超时），与参考 **逐字节 IDENTICAL**，唯一差异是参考进程退出时 GC flush 打出的 `Exception ignored` 噪声（非语义行，不计）。**门禁** `./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` 单独跑 BUILD SUCCESSFUL。**冲突具名与取舍**：① 任务要求 `characters_written`「默认 0」，参考 3.14.10 实测 0 参／2 参**无该属性**且 `test_exception_hierarchy` 显式断言 `AttributeError`，故按参考不设默认 0（`PyOSError` 的 UNSET→AttributeError 保持不变）；② 运行时无 `select.poll`，`selectors` 刻意走 `SelectSelector`，语料只比 `select.select` 两模式；③ `open(buffering=N)` 尺寸未实现（`PyBufferedReader.BUFFER_SIZE` 固定 8192），语料改用 `buffering=8192` 与参考同口径；④ 有界管道对 `subprocess` 无冲突：20 万字节经 `/bin/cat` 的 `run`／`Popen.communicate` 均通过，无死锁。

**切片 41 `test_io` 的余量分簇与 `os` fd 族修复（2026-11-15）**：`test_io` 首次跑得完（675 ran），修前 **350 ok／111 fail／249 err／20 skip**。**分簇（按 traceback 共同落点，驱动逐条记 293 条；另 68 条为 subTest 聚合条目，不逐条外露）**：① **codec 注册表缺失 51 例**——`codecs.getincrementalencoder/decoder` 对所有内建编码抛 `LookupError: unknown encoding: ascii／utf-8／utf-8-sig／latin1`，41 例集中在 `PyTextIOWrapperTest`（`test_encoding` 一族），5 例 `PyIOTest`；根因单一是 `CodecsModule.codecInfo()` 只造 encode／decode，`PyCodecInfo` 的 incremental 两类字段恒为 None——**缺失模块**；② **`os.lseek` 缺席 34 例**——`AttributeError: module 'os' has no attribute 'lseek'`，代表 `PyBufferedRandomTest.test_seek`（`_pyio` 全族走纯 Python 层，必用 `os.lseek`）——**缺失模块**；③ **`_io.BufferedRWPair` 无法实例化 22 例**——`cannot create '_io.BufferedRWPair' instances`——缺失类；④ **析构／引用计数 18 例**——`test_destructor`、断言列表恰好变空一类——**结构性硬墙**（JVM 无确定性终结）；⑤ **`BytesIO.readinto` 未实现 12 例**——`NotImplementedError`（`BufferedReader` 包 `BytesIO` 时）——缺失方法；⑥ 散例：`os.readinto` 2、`os.ftruncate` 1、`sys.getsizeof` 6、ResourceWarning 相关 13、`__text_signature__` 1、weakref 2、`str.format_map` 2、fd 文本模式 2、`object.__new__(_io.*) is not safe` 5、`IncrementalNewlineDecoder` 3、`MockRawIOWithoutRead.seek()` 6、`'NoneType' has no attribute 'exc_type'` 8。**249 err 的大头就是前两处**：codec 51 ＋ `os.lseek` 34 ＝ 85 例。**取舍（具名偏差）**：最大簇是 codec（51），但它是「增量编解码类整张表不存在」的缺失模块面，归独立切片；本片修第二簇 `os.lseek`，并顺带同一文件、同一根因（`posix` 的 fd 族只开了 `read`／`write`）的 `os.readinto` 2 ＋ `os.ftruncate` 1，共 37 例。**参考语义（3.14.10 探针钉死）**：`os.lseek(fd, position, whence, /)` 三参全必需且位置参数专用；错误优先序 EBADF → ESPIPE（管道／控制台，即使 whence 非法）→ EINVAL（whence 不在 0..2，或计算结果为负）；`SEEK_END`／`SEEK_CUR` 的**负偏移只要结果 ≥ 0 就合法**（6 字节文件上 `lseek(fd,-2,SEEK_END)` 得 4）——第一版按「偏移必须非负」实现，语料对拍立刻抓到 3 行不符；`/dev/null` 可 seek 且长度 0（负偏移才 EINVAL）；`2**64` 报 `OverflowError: Python int too large to convert to C long`；`os.readinto(fd, buffer, /)` 只收可写 bytes-like，零长度缓冲先答 0 再看 fd（坏 fd 仍 EBADF），空非阻塞管道报 2 参 `BlockingIOError(35,…)`；`os.ftruncate(fd, length, /)` 的长度检查**先于** fd（`ftruncate(-1,-1)` 得 EINVAL 而非 EBADF），管道 EINVAL，`/dev/null` 无操作。**落地**：`Fds.seek`（devnull 与 `RandomAccessFile` 两路，`Gil.suspend()` 包住 seek，`next < 0` 才 EINVAL）、`Fds.truncate`、`Fds.read` 的零长度短路（`read(2)` 先看 count 再看管道，故阻塞空管道 `read(fd,0)` 立刻得 `b''`）、`invalidArgument()`／`illegalSeek()` 两个错误助手；`PosixModule` 注册 `lseek`／`readinto`／`ftruncate`，新增 `longArgument()` 走 C long 的溢出口径。**修前修后**（同一驱动、同一口径）：675／350／111／249／20 → **675／368–369／119–120／197／20**（+19 ok、+8 fail、−52 err；ok／fail 各差 1 例是析构时序用例抖动）。**逐簇去向**：`os.lseek` 34 → **ok 14、fail 6、仍 err 14**；`os.readinto` 2 → ok 2；`os.ftruncate` 1 → fail；另 2 例 `BlockingIOError: write could not complete` 也转 ok。转 fail 的 6 例已走到真实断言，新断点是 `6388 != 8194`、`694／611／751／738 != 1000`、`0 != 5`、`2147483649 != 2147483650`——即 `open(buffering=N)` 固定 8192 的下游；仍 err 的 14 例换了新断点。codec 51（修后按子测试显形为 65 条记录）、`BufferedRWPair` 22、析构 18、`BytesIO.readinto` 12 均原样。**无 skip 消项**：修前 20 skip，修后 20 skip，没有一例靠 skip 消失。**回归持平**：`test_csv` 134／130／0／0／4、`test_tarfile` 768／396／23／0／349、`test_threading` 五类 56／52／0／2／2、`test_asyncio.test_threads` 6／6／0／0／0。**语料** `/tmp/os_corpus.py` 40+ 行覆盖各 whence／负偏移／越界／坏 fd／管道／关 fd、`readinto` 的 bytearray／memoryview／空／bytes／str、`ftruncate` 各情形与 `read(fd,0)`，与参考 **逐字节 IDENTICAL**。**门禁** `./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` 单独跑 BUILD SUCCESSFUL。**具名偏差**：① 修的不是最大簇（codec 51 > 37），理由如上；② 本仓库 ad-hoc 驱动的子进程继承不到 stdlib 路径，`test_csv.test_lazy_import` 需 `PYTHONPATH` 指向参考 stdlib 才绿（属驱动环境，非运行时缺口；带上即 130／0／0／4）；③ `os.readinto` 只收 bytearray／memoryview，其余按参考的 `TypeError` 拒；④ `open(buffering=N)` 仍未实现，转 fail 的 6 例正是它的下游。

**切片 42 内建编码的增量编解码器（2026-11-15）**：`test_io` 最大的簇是 codec 注册表（51 例，41 例在 `PyTextIOWrapperTest`），修前共同断点是 `codecs.lookup('ascii').incrementaldecoder is None` → `LookupError: ascii`。**接线点**：`CodecsModule.codecInfo()` 只造 encode／decode，`PyCodecInfo.of(...)` 三参、两个 incremental 字段恒为 None；本片把 `of` 改成五参，`codecInfo()` 直接接上新写的 `Incremental.encoder/decoder(canonical)`——仍走 `Encoder.java`／`Decoder.java` 既有那张 17 个编码的表，**没有第二套注册表**。**增量语义（照 `Lib/codecs.py` 的 `BufferedIncrementalDecoder` 与 `encodings/utf_16.py`／`utf_32.py`／`utf_8_sig.py`）**：① 每次把 `pending + input` 合并，取最长完整前缀交给 `Decoder.decode`，余下留到下一块，失败时 pending 不被覆盖（位置相对合并缓冲）；② `final=True` 把余量交给整段走 `Decoder`，`truncated data`／`unexpected end of data`／`Stream does not start with BOM` 的 reason 与位置和参考一致；③ `utf-8-sig` 首块不足 3 字节且是 BOM 前缀则留到下一块（`first` 标志），BOM 只在首块消费；④ `utf-16`／`utf-32` 无 BOM 时**先按 LE 读一遍**——读不通抛 LE 自己的 `UnicodeDecodeError`，读得通才抛 `Stream does not start with BOM`（`b'abcd'.decode('utf-32')` 是前者，`b'A\x00\x00\x00'` 是后者）；`utf-16` 末尾的孤立高代理留到下一块，`final` 时才报 `unexpected end of data`；⑤ `utf-7` 未终止 shift、`unicode-escape`／`raw-unicode-escape` 未满位的 `\u`／`\U`／尾部反斜杠都留到下一块（raw 的孤立反斜杠在 `final` 时是字面量）；⑥ `getstate`／`setstate` 用 `(buffer, flag)`，utf-8-sig 为 1／0，utf-16／utf-32 为 2 未定／0 LE／1 BE，非 tuple 抛 `'int' object is not subscriptable`；⑦ 错误处理器（`strict`／`replace`／`ignore`／`backslashreplace`／`surrogateescape`／`xmlcharrefreplace`）在增量路径下照常；⑧ `_codecs.<enc>_decode`／`utf_16_ex_decode`／`utf_32_ex_decode` 补 `final`（默认 False）与"最长完整前缀"的 consumed。**顺带**：`bytes + memoryview` 按 buffer 协议接收（`_pyio.py:2364` 的 `dec_buffer + input_chunk`），`Incremental` 的参数读取改走 `PyMemoryView.bufferOctets`。**修前修后**：切片 41 收尾 675／368–369／119–120／197／20 → 本片 **675／423／119／141／20**（+55 ok、−56 err；ok／fail 各含 1 例析构时序抖动）。**41 例 codec 簇去向：37 ok／1 fail／3 err**。仍 fail：`PyTextIOWrapperTest.test_destructor`（`+ []`，JVM 无确定性终结）。仍 err：`CIncrementalNewlineDecoderTest.test_translate`（`_io.IncrementalNewlineDecoder` 不可实例化，整个 C 类 4 例同一断点）；`PyTextIOWrapperTest.test_constructor`（`LookupError: unknown encoding: \udcfe`，参考应抛 `UnicodeEncodeError`，属编码名规范化）；`PyTextIOWrapperTest.test_read_byteslike`（断点已前移到 `OSError: read() should return bytes`，即 `BufferedReader` 不接受 raw 返回 memoryview）。宽口径 52 条 codec 记录：37 ok／2 fail／13 err，**新增失败 0**。**语料** `/tmp/inc_corpus.py` 177 行：17 个编码整体编码 vs 逐字节切块（每个切点都比）、UTF-8 切字符、`final` 截断、utf-16／utf-32 半码元与无 BOM、utf-8-sig 的 BOM 逐字节喂入、`getstate`／`setstate` 往返、五个错误处理器，与参考 3.14.10 **逐字节 IDENTICAL**（初版有两处不符，均已按参考改正：`raw-unicode-escape` 尾部反斜杠要留存；`utf-32` 无 BOM 先按 LE 读再判 BOM）。**回归**：`test_csv` 134／130／0／0／4、`test_tarfile` 768／396／23／0／349，均持平。**门禁** `./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` 单独跑 BUILD SUCCESSFUL。**具名偏差**：① 增量类是 Java 工厂返回的 `PyNamespace`（名字 `IncrementalEncoder`／`IncrementalDecoder`），`type(x)` 报 `builtin_function_or_method`，参考报 `type`——`test_io` 不查类身份；② `quopri`／`rot13`／`euc_jp`／`euc_jis_2004`／`hex` 仍 `LookupError`，它们是 `encodings/` 下的模块而 `_codecs` 内建只有这 17 个；③ `_io.IncrementalNewlineDecoder` 未实现；④ `\udcfe` 的 `UnicodeEncodeError` 与 `BufferedReader` 接受 memoryview 未做，留待 `io`／buffer 面。

**切片 43 `open(buffering=N)` 真实现（2026-11-15）**：切片 40 查实的 `buffering` 未实现（`PyBufferedReader.BUFFER_SIZE` 写死 8192）是本片全部改动的来源。**分档（照 `_io_open_impl`）**：`buffering=0` 二进制返 `FileIO` raw、文本抛 `ValueError: can't have unbuffered text I/O`；`buffering=1` 文本为行缓冲（块大小仍 `DEFAULT_BUFFER_SIZE`）、二进制发 `RuntimeWarning: line buffering (buffering=1) isn't supported in binary mode, the default buffer size will be used` 并用默认块；`buffering<0` 走 `io.DEFAULT_BUFFER_SIZE`（131072，与 `Io.DEFAULT_BUFFER_SIZE` 对齐，原 8192 是错的）；`buffering>1` 即块大小。`PyBufferedReader` 的 `BUFFER_SIZE` 改为实例字段 `bufferSize`，`construct` 对三个内建类型转换 `buffer_size`（`Numbers.size`，`<=0` 抛 `buffer size must be strictly positive`；Python 子类的 `tp_new` 收到的是子类自己的参数，故只在 `__init__` 转换，避免 `tarfile.ExFileObject(self, tarinfo)` 被误读）；`read(n)` 的整块直取由位掩码（只对 2 次幂成立）改为 `n - n % buffer_size`。**未初始化对象**：`__init__` 先置 `initialized=false` 再校验尺寸，失败后 `read` 与 `closed` 抛 `ValueError: I/O operation on uninitialized object`（参考 `test_initialization` 的后半段）。**连带**：`PyFileIO.octets` 不再把一次读取切到 64KiB，`readall` 的块改为 131072——`open()` 默认文本层的 `buffer.peek()` 因此与参考同为 131072。`write_through` 无需改动：文本字节本就立即写进 `buffer.write`，与参考「write_through 只冲文本层、不调 buffer.flush」一致。**修前修后**：**675／423／119／141／20 → 675／431／111／141／20**（+8 ok、−8 fail，err 持平）。**buffering 相关 6 例去向（全部 FAIL→PASS，无新增失败）**：`CBufferedReaderTest.test_buffering`（raw 取块序列 `[4,4,1]`）、`CBufferedRandomTest.test_buffering`、`CBufferedWriterTest.test_constructor`、`CBufferedWriterTest.test_initialization`、`CBufferedReaderTest.test_initialization`、`CTextIOWrapperTest.test_bufio_write_through`。**语料** `/tmp/buf_corpus.py`：`readinto` 计数桩在 `buffer_size=None／1024／200` × `read(1／3／1000／5000／20000)` 下打印每次底层请求的字节数、`read1(7)` 的取块、`buffering=0` 三条路径（二进制 `read` 返回 `bytes`、文本 `ValueError`、`read(2)=='he'`）、文本 `-1／1／1024` 的 `line_buffering`／`write_through`／`peek` 长度、二进制 `buffering=1` 的 `RuntimeWarning` 原文，与参考 3.14.10 **逐字节 IDENTICAL**。**回归**：`test_csv` 134／130／0／0／4、`test_tarfile` 768／396／23／0／349、`test_fstring` 95／95，均持平。**门禁** `./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` 单独跑 BUILD SUCCESSFUL。**具名偏差**：① `buffer_size` 超过 int 范围时截到 `Integer.MAX_VALUE-8` 且立即分配（参考惰性、按 `ssize_t` 接受）；② descriptor 分支读写同开的 `FileIO` 仍直接返 raw、忽略 `buffering`（既有）；③ `io.BufferedReader` 包 `CMockRawIO` 的 `read()` 仍 `NotImplementedError`（既有断点，与本片无关）。

**切片 44 `_io.BufferedRWPair` 与 `readinto`／`readinto1` 的缓冲形态（2026-11-15）**：切片 41 分簇表余下的两个中档簇，合计 39 例。**`BufferedRWPair`（22 例，`cannot create '_io.BufferedRWPair' instances`）**：类型整类缺；本片按参考实现为复合对象——`construct` 收 2–3 个位置参数（`BufferedRWPair() takes no keyword arguments`、`expected at least 2 arguments, got N`／`at most 3`），构造时先问 `reader.readable()` 再问 `writer.writable()`（`UnsupportedOperation: File or stream is not readable./writable.`），随后**把 reader 包进一个只读 `PyBufferedReader`**——这正是参考里 `peek`／`read1`／`readinto` 对任意 raw reader 都成立的来源（实测：参考对 `_io.BytesIO` 与自定义 raw reader 的 `peek` 都不是转发 `reader.peek`）。`read`／`read1`／`peek`／`readline`／`readlines`／`readinto`／`readinto1` 走读侧，`write`／`writelines`／`flush` 走写侧；`closed` 就是 `writer.closed`；`close` 先 reader 后 writer、两边都失败时抛 reader 错并让 `__context__` 指 writer 错，且幂等；`seek`／`tell`／`truncate`／`detach` 按参考抛 `UnsupportedOperation("seek"/"truncate"/"detach")`；`seekable()` 恒 False。`tp.__new__(tp)` 走新增的 `__new__` 行返回空壳（参数忽略），直接调用 `io.BufferedRWPair()` 则按 `__init__` 的 2–3 参校验报错——两者在参考里正是 `tp_new` 与 `__init__` 的分工。接线：`PyType.BUFFERED_RW_PAIR` 去掉 `withoutNew`，`Constructors.instantiate`／`Classes.allocate`／`Classes.canDeriveFrom`／`Members.VALUE_CLASSES` 各加一条。**`readinto`／`readinto1`（17 例，`readinto() argument 2 must be …`）**：旧实现只认 `bytearray`。新增包内 `WritableBuffer` 统一三类可写目标（`PyByteArray`／非只读 `PyMemoryView`／`PyArray`，长度按字节算，带 offset 写入），`PyBufferedReader.readIntoRow`、`_BufferedIOBase` 的 mixin、`PyFileIO.readinto` 三处共用；只读视图与不可写对象按参考原文报 `... argument must be read-write bytes-like object, not X`（`BufferedReader`／`_BufferedIOBase` 无 `1`，`FileIO` 为 `argument 1`），`read() returned too much data` 的 `ValueError` 照旧。`readinto1` 的取数照参考实测：先拷 store；剩余大于 0 时，请求宽于 store 就越过 store 直接读一次到调用方余下的跨度（raw 桩实测 `readinto(8)` 一次调用而非 `fill(4)`），请求不宽于 store 且 store 干时 `fill` 一次，store 有货且请求不宽时不再读；would-block 时 `total == 0` 返 `None`、否则返已写数。顺带修 `PyBufferedReader.reset()`：原来只清 `readEnd` 不清 `pos`，`readinto` 之后 `readahead()` 为负、`take` 抛 `IllegalArgumentException`，现两游标一起清。**度量**：`test_io` 修前 `675／431／111／141／20` → 修后 `675／471／113／84／20`；两个簇的 39 例逐条转 ok（`BufferedRWPair` 的 C/Py 两族 42 例、`readinto`／`readinto1` 全 19 例均绿），未新增 fail。**语料对拍**（`/tmp/slice44_corpus.py`，参考 3.14 与本运行时输出逐字相同）：两种构造（独立 reader／writer 与同一对象）、读回内容与 `readable`／`writable`／`close` 幂等、`__new__` 空壳、三类参数错误；`readinto` 四种目标（`bytearray`／可写 `memoryview`／只读 `memoryview` 报错／`array`）的返回值、内容与 `tell`；`readinto1` 用记录 `readinto` 的 raw 桩核单次读次数（4/4、8 直读、would-block 返 `None` 或部分值）。**回归**：`test_csv` 134／130／0／0／4、`test_tarfile` 768／396／23／0／349、`test_fstring` 95／95、`test_generators` 59／52／4／2／1，与切片 43 基线一致；`test_subprocess` 的 `test_call`／`test_check_output`／`test_communicate` 族无新退。**已知偏差**：`BufferedRWPair` 的写侧直接转发给 writer 而未像参考那样包一层 `BufferedWriter`——`write`／`flush`／`closed` 的可观察结果相同（flush 后 raw 内容、`closed` 跟随 writer），差别只在参考会推迟到 flush 才落盘；未另行实现写侧缓冲。

**切片 45 `test_io` 余量分簇与 `_io._RawIOBase.read`／`readall`（2026-11-15）**：切片 44 收口后 `test_io` 停在 `675／471／113／84／20`，本片先把余下 197 条（113 fail + 84 err）按 traceback 末行与断言内容分簇定性，再按「真语言面＋缺失面 ≥ 20 例就修最大一簇」的规则落地最大单根簇。**分簇（例数／性质／根因）**：①析构与确定性终结 44 例（`*_destructor`、`test_override_destructor`、`test_error_through_destructor`、`test_garbage_collection`、`test_warn_on_dealloc` 与 weakref 建不出来）——JVM 无引用计数、无 `__del__` 时点，**硬墙**；②`sys.getsizeof` 6 例——无对象尺寸，**硬墙**；③codecs 子进程脚手架 10 例（4 `No module named 'codecs'`、4 `Process return code`、2 编码错误子进程 traceback），**脚手架**；④非内建编码缺席 10 例（`\udcfe`、`euc_jp`、`euc_jis_2004`、`quopri`、`rot13`、`hex`、`test_decoder`、`reentrant_tell_test`），**缺失面**；⑤`_io.IncrementalNewlineDecoder` 缺席 4 例，**缺失面**；⑥close／flush `error_on_close` 15 例（根与①同源）；⑦`BufferedRandom` 写后读位置与交错 12 例；⑧`MockRawIOWithoutRead.seek() missing 'whence'` 6 例（我方调 `raw.seek` 只传 pos），**真语言面**；⑨`tp.__new__(tp)` 空壳 6 例（BufferedReader／Writer／Random／TextIOWrapper 拒 `object.__new__`），**真语言面**；⑩`TextIOWrapper` BOM／编码 6 例；⑪`TextIOWrapper` 内部缓冲与线程 9 例；⑫misbehaved io／bad readinto 6 例；⑬pickling 子类关键字 3 例；⑭字符设备 seek／tell 4 例；⑮其余单例 18 例（自旋 opener、NUL 文件名、fd 文本 open、`str.format_map`、`_BytesIOBuffer` 子类化等）。真语言面＋缺失面合计约 55 例，≥ 20，故修最大簇——`_RawIOBase.read`／`readall` 的默认实现（13 例 `NotImplementedError`）。**落地（参考 3.14.10 探针钉死）**：`read(size=-1)` 负尺寸走 `readall`；否则分配恰好尺寸 `bytearray` 交 `readinto`，`None` 原样透传，非整数报 `'X' object cannot be interpreted as an integer`，越界报 `readinto returned %d outside buffer size %d`（`size=0` 仍调一次空缓冲）；`readall` 走 `self.read(131072)` 循环（子类覆写的 `read` 因此被尊重），空 `bytes` 收尾，`None` 返已收（无则 `None`），非 `bytes` 报 `read() should return bytes`；关键字句改为 `<类型名>.read() takes no keyword arguments`；已关的 raw 不检查 `closed`（与参考同）。**修前修后**：`675／471／113／84／20 → 675／484／112／72／20`（+13 ok、−12 err、−1 fail；那 1 例 FAIL 是 `PyMiscIOTest.test_check_encoding_errors` 的子进程脚手架偶发转绿，不计入）。**该簇去向**：11 例直接转 ok（`CIOTest.test_RawIOBase_read`／`test_RawIOBase_read_bounds_checking`／`test_RawIOBase_readall`、`CBufferedReaderTest.test_constructor`／`test_read`／`test_read_all`／`test_read_non_blocking`、`CBufferedRandomTest.test_constructor`／`test_read`／`test_read_all`／`test_read_non_blocking`）；`CBufferedRandomTest.test_read_and_write` ERR→ERR（越过 `NotImplementedError`，停在下一处具名缺陷 `seek` 缺 `whence`）；`CTextIOWrapperTest.test_reentrant_detach_during_read` 因读路径修好转 ok。**边界判定**：余量 184 条里硬墙 50 条（①44＋②6，占 27%），⑥15 条与①同源；可修面已无「一簇十几例」的规模——最大是 `BufferedRandom` 位置 12、编码表 10、`seek` whence 6、`__new__` 空壳 6、BOM 6，故 `test_io` 不再作主战场。**下一个方向**：先就近收 `seek` whence＋`tp.__new__` 空壳（各 6 例、两行级改动），再转 `test_textwrap`／`test_configparser` 一类新模块，或 §3.3 里能一次松开整族的 `_ssl`／`_sqlite3`。**回归**：`test_csv` 134／130／0／0／4、`test_tarfile` 768／396／23／0／349、`test_fstring` 95／95，与基线一致。**门禁** `./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` 单独跑 BUILD SUCCESSFUL。

**切片 46 `test_io` 收口：单缓冲模型、`seek(whence)`、`__new__` 空壳与 close 顺序（2026-11-15）**：修前 `675／484／112／72／20`，修后 **`675／525／83／60／20`**（＋41 ok／−29 fail／−12 err）。**⑦ `BufferedRandom` 位置与交错 12 例全绿**（`test_read_and_write`、`test_flush_and_peek`、`test_flush_and_read`、`test_flush_and_readinto`、`test_interleaved_read_write`、`test_interleaved_readline_write`、`test_read1_after_write`、`test_write_after_readahead`、`test_write_rewind_write`、`test_seek_and_tell`、`test_truncate_after_read_or_write`、`CBufferedRandomTest.test_write_non_blocking`；另顺带 3 例：`test_tell_character_device_file`×2 与 `CBufferedWriterTest.test_write_non_blocking`）：把 `PyBufferedReader` 从「读数组＋`outgoing` 旁路」改成 CPython 3.14 `bufferedio.c` 的单数组模型（`store`／`pos`／`read_end`／`raw_pos`／`write_pos`／`write_end`／`abs_pos`，`validRead`／`validWrite`／`rawOffset`／`adjustPosition`／`resetWriteBuf`／`flushUnlocked`／`flushAndRewind`），写路径移植 C 的快路径与回退，读路径进入前先 `flushAndRewind` 丢掉预读，`tell` 永远问 raw（`raw.tell() - RAW_OFFSET`，负值夹 0），`seek`／`truncate` 按 C 的算法重写；7 组 C 探针（写后读、读写交替 `tell`、回写、`flush` 后 `peek`、`truncate`）与 CPython 逐值相同。**⑧ `seek` 缺 `whence` 6 例全绿**（`MockRawIOWithoutRead.seek() missing 1 required positional argument: 'whence'`：`CBufferedWriterTest.test_writes_and_seeks` 与 `CBufferedRandomTest` 的 `writes_and_reads`／`writes_and_peek`／`writes_and_read1s`／`writes_and_readintos`／`writes_and_seeks`）：回退路径改调两参 `raw.seek(target, whence)`，`whence==1` 时先减 `RAW_OFFSET`，快路径边界改 `-pos <= offset <= avail`。**⑨ `tp.__new__(tp)` 空壳 5/6 全绿**：`BufferedReader`／`BufferedWriter`／`BufferedRandom`／`BufferedRWPair`／`TextIOWrapper` 的 `object.__new__` 返回未初始化空壳，空壳各行报 `ValueError: I/O operation on uninitialized object`、`__init__` 后恢复（`test_uninitialized`×4 与 `CTextIOWrapperTest.test_initialization`）；`_io.IncrementalNewlineDecoder` 仍无 Java 实现（`test_uninitialized`、`test_subclassing`、`test_newline_decoder`、`test_newline_bytes` 5 例留缺失面）。**⑥ 复核结论**：切片 45 判为「根同①」的 15 例 `error_on_close`（`close_error_on_close`×4、`flush_error_on_close`×5、`nonnormalized_close_error_on_close`×4、`write_error_on_close`×2）**全部只是顺序问题，不是终结时点，已修好**——`buffered_close` 是「先经自身 `flush` 行 flush（失败存下）→ 仍 `raw.close()` → close 错优先抛出并把 flush 错挂成 `__context__`」，`PyBufferedReader`／`PyStream`／`PyFileIO` 三处同步；修后日志再无 `error_on_close`。**语料对拍**：`BufferedRandom` 写后读、读写交替 `tell` 序列、`seek` 三种 `whence` 与越界、`object.__new__` 对 `_io` 类型的答复逐条比对，剩 4 条具名偏差：`BytesIO.seek(-100, 2)`（参考夹 0，我方 `ValueError: negative seek position`）、`object.__new__(io.FileIO)` 与 `object.__new__(io.StringIO)`（参考允许，我方仍 `is not safe`）、`IncrementalNewlineDecoder`（无实现）；**任务书前提需纠正**：3.14.10 的 `object.__new__` 对上述五种 `_io` 类型并不拒绝，而是返回空壳。**回归**：`test_csv` 134／130／0／0／4、`test_tarfile` 768／396／23／0／349、`test_fstring` 95／95、`test_generators` 59／52／4／2／1，与基线一致。**门禁**：`./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` 单独跑 **BUILD SUCCESSFUL**（harness `PASS=12`）。**`test_io` 收口结论**：余 **143 例**（83 fail＋60 err），已无「一簇十几例」的可修面，全部是硬墙与散例——析构/确定性终结/`ResourceWarning`/weakref 约 30（`*_destructor`、`test_destructor`、`test_override_destructor`、`test_error_through_destructor`、`test_garbage_collection`、`test_warn_on_dealloc*`、`test_buffer_freeing`）、`getsizeof`／`sizeof` 2、线程与关闭竞态 5（`test_threads*`、`test_slow_close_from_thread`、`test_daemon_threads_*`）、pickling 子类 1、编码表缺席约 15（`euc_jp`／`euc_jis_2004`／`quopri`／`rot13`／非文本 codec／`\udcfe`）、`IncrementalNewlineDecoder` 5、`_pyio` 经 `os.lseek`／`os.ftruncate` 的 `truncate` 2、BOM 与 `reconfigure` 编码约 8、其余散例（`bad_opener*`、NUL 文件名、`open_pipe_with_append`、`misbehaved_io*`、`large_file_ops`、`stringio_setstate`、`seek_character_device_file`、`write_newline_replace*` 等）；**`test_io` 不再作为主战场**，下一片转 §3.3 `_ssl`（切片 47）。

**MVP（M0–M4）合计 ≈ 16–29 人·周**（单人专注）；含 M6-a 首批扩展再 +10–14 周。

## 3. 下一批候选切片（§3.3 原文，2026-11-16 快照）

> 快照注：本节列的候选 37–44 已在切片 47–75 全部落地（见 §4），保留为历史记录。

### 3.3 M5 下一批候选切片（只列，不动手）

> 排序依据：按「一次落地能松开多少模块／用例」降序，同档内按成本升序。编号接 M5 自己的序号（M5 已有 1–36），**不是** M6-a 的号。

| 序 | 切片 | 主题 | 为什么排这里 |
|---|---|---|---|
| 1 | **M5 切片 37** | `_csv` | 直接挡死 `csv` 整模块（`import csv` 即断），且解析器语义固定、不碰系统调用——是「缺一个 C 模块丢一整族」里最便宜的一个，故排第一。 |
| 2 | **M5 切片 38** | `_ssl` | 挡 `ssl`／`test_ssl` 整族，连带 `http.client` 与 `urllib.request` 的 https 分支；JVM 侧有 JSSE 可比对，松开的模块数最多，成本高于 `_csv` 故排第二。 |
| 3 | **M5 切片 39** | `_sqlite3` | 挡 `sqlite3`／`test_sqlite3`（体量大、用例多）；JVM 无内置 SQLite，需自带引擎或桥接 JDBC，成本最高，故排在 `_ssl` 之后。 |
| 4 | **M5 切片 40** | `_symtable` | 挡 `symtable`（`test_symtable` 整族）；数据可直接取前端符号表，成本中等，但松开的用例数低于前三。 |
| 5 | **M5 切片 41** | `_elementtree` | 挡 `test_xml_etree_c` 整族（`xml.etree.ElementTree` 纯 Python 版已可导入，只缺加速与 C 侧类型身份）；松开的是「同一套 API 的第二份实现」的用例，故排第五。 |
| 6 | **M5 切片 42** | `_stat` | 只有 `S_IF*` 常量与 `filemode` 一类，缺它挡的是 `stat` 模块的几个入口与 `test_stat` 部分用例；松开面小但成本极低。 |
| 7 | **M5 切片 43** | `_json` | 纯加速：`json` 已有纯 Python 回退，缺它只影响 `test_json` 里少数「必须走 C 加速」的用例与 `c_make_encoder` 差异。 |
| 8 | **M5 切片 44** | `_statistics` | 同样是纯加速（`_statistics._sum` 一类），松开的用例最少，放最后。 |

**仍是缺口的**：`importlib._bootstrap` 的锁与安装面（`_ModuleLock`／`_setup`／`_install` 一族）与 `site`／`ensurepip` 的安装元数据（`sys.prefix` 的空串、`PREFIXES` 首项、`ensurepip.version()` 的资源读取链）——切片 69 已把 `_frozen_importlib`／`_frozen_importlib_external`／`pydoc`／`site`／`ensurepip` 全部转为可导入，余下缺口逐条具名在 §3.25。CJK 编解码器族七个模块已在切片 70 全部可导入（§3.26），余下具名缺口是 8 个无 JDK 等价物的 codec（`shift_jis_2004`／`euc_jis_2004`／`euc_jisx0213`／`shift_jisx0213`／`iso2022_jp_1`／`iso2022_jp_2004`／`iso2022_jp_3`／`iso2022_jp_ext`，`getcodec` 如实念 `LookupError: no such codec is supported.`）、JDK 的 ISO-2022-JP-2 缺 JIS X 0212／G2／SS2、各厂商表与参考的表差（§3.26 第四节逐 codec 实测），以及 `_codecs.lookup` 先查内建十七个的注册表顺序（`test_multibytecodec.test_utf_8`，修它须先做 `charmap` 家族）。

终端行规程三模块已在切片 71 落地（§3.27）：`termios` 的 197 个常量、`error` 类型形态、八个函数的参数解析与非 tty 描述符上的 errno 边界全部按参考实测定值，`tty` 作为纯 Python 模块直接可用；具名缺口是真实终端上的行规程（统一 `NotImplementedError`，JVM 无 termios 结构、无 JNI）、`os.openpty`／`pty.openpty`（JDK 无成对 pty，`pty.openpty()` 如实走参考源码的 `/dev/ptyXY` 回退并念 `OSError: out of pty devices`），以及 `os.get_blocking`／`os.read` 不认 socket 编号（socket 走自己的表，见 §3.27 第五节）。

`_symtable` 与其上的 `symtable` 已在切片 72 落地（§3.28）：编译前端本就是参考 CPython 3.14 的子进程，直接让参考的
`_symtable.symtable` 产出整棵树并跨 seam 回传，故 `symtable.py` 指的八个只读字段全是参考自己的值，不做任何重写或估算。
唯一不可能相同的是 `id`（参考是 C 指针，本运行时是自增计数器，语义保持「正数、树内唯一、不透明」），已在 §3.28 具名。

**列为明确不做、不占切片号的**：`test_os` 余下的 spawn 家族（`fork`／`exec`／`posix_spawn`／`subprocess` 的 spawn 路径），理由见 §3.2.1 第 5 条；`test_os` 里 chmod 特殊位与 `st_*` 字段的用例，理由见第 6、7 条。

## 4. 切片 47–80 明细（§3.4–§3.36 原文）

### 3.4 M5 切片 47：`_ssl` 盘点与最小真实面

本运行时没有 OpenSSL，TLS 由 JDK 的 JSSE（`SSLContext`／`SSLSocket`／`SSLEngine`）提供。切片 47 先按面盘点，再把「能做」的部分按参考语义落地。

| 面 | 判定 | 依据 |
|---|---|---|
| `SSLContext` | 能做 | `PROTOCOL_TLS`／`TLS_CLIENT`／`TLS_SERVER` 映射到 `SSLContext("TLS")` 加角色检查；`load_cert_chain` 支持 PKCS#8 明文与 PBES2 加密私钥、PEM 证书链；`load_verify_locations` 支持 cafile／capath／cadata；`minimum_version`／`maximum_version` 落到 `SSLParameters.setProtocols`；`verify_mode` 与 `check_hostname` 落到 `TrustManager`／`setEndpointIdentificationAlgorithm`；`options`／`verify_flags` 按参考记录数值，JSSE 没有对应开关的部分不假装生效。`set_ciphers` 是 JDK 启用套件上的关键字选择，不是 OpenSSL 密码串语法。 |
| `SSLSocket` | 能做 | 真实 TLS 1.2／1.3 握手、证书链与主机名校验、SNI、ALPN、`cipher()`／`version()`／`shared_ciphers()`、`getpeercert()`（JDK `X509Certificate` 转参考的 dict 形状）。`compression()` 恒 `None`；`tls-unique` 通道绑定不支持（JSSE 不暴露）。 |
| `MemoryBIO` | 能做 | 纯字节缓冲，`pending`／`read`／`write`／`write_eof`／`eof` 按参考语义；它只服务于 `SSLObject` 那条路，不冒充 OpenSSL BIO。 |
| `SSLObject`（`_wrap_bio`） | 做不到 | JSSE 的对应物是 `SSLEngine`，要按 `NEED_WRAP`／`NEED_UNWRAP`／`FINISHED` 状态机把 `do_handshake`／`read`／`write`／`pending` 全部重写成 buffer 驱动；当前 `_wrap_bio` 明确抛 `NotImplementedError`，不伪造一个只有方法的空壳。 |
| 证书与密钥格式 | 部分做 | PEM／DER 用 `CertificateFactory` 加手写 PEM 块扫描（`keycert.pem` 私钥块在前、证书块在后，JDK 的 `generateCertificates` 会提前停止）；`X509` 用 JDK 类型；`_ssl.txt2obj`／`nid2obj` 是有限对象表。SEC1 EC 私钥、旧式 `Proc-Type: 4,ENCRYPTED` PEM 不做。 |
| 模块级常量与函数 | 部分做 | `RAND_bytes` 用 `SecureRandom`；`get_default_verify_paths` 指向 JDK 信任库并保留 `SSL_CERT_FILE`／`SSL_CERT_DIR` 的 OpenSSL 含义；`load_dh_params` 明确 `NotImplementedError`（JSSE 自选 DHE 群，不读参数文件）。版本常量见下。 |
| `ssl.py`／`test_ssl` 的依赖面 | 已扫 | `ssl.py` 依赖 `_SSLContext`／`_SSLSocket`、协议与 `CERT_*`／`OP_*`／`VERIFY_*` 常量、`txt2obj`／`nid2obj`、`RAND_*`、`MemoryBIO` 与七个异常类；`test_ssl` 另碰 `_wrap_bio`、`_test_decode_cert`、`get_ca_certs`、`session_stats`。 |

**常量取值原则（决定与理由）**：`OPENSSL_VERSION = "Jy3 JSSE (not OpenSSL)"`、`OPENSSL_VERSION_NUMBER = 0`、`OPENSSL_VERSION_INFO = _OPENSSL_API_VERSION = (0, 0, 0, 0, 0)`。版本号是程序用来判断「我在跑哪个 OpenSSL」的；印一个抄来的发行号会让 `OPENSSL_VERSION_NUMBER >= 0x10101000` 一类分支得到错误结论，也让「本运行时不是 OpenSSL」这个事实被掩盖。宁可让 `test_openssl_version` 失败，也不伪造。接口形状的常量（协议版本、`CERT_*`、`OP_*`、`VERIFY_*`、`ALERT_DESCRIPTION_*`）保留 Python 文档值，因为它们是 API 取值，不是对 OpenSSL 版本的声明；`_DEFAULT_CIPHERS = "DEFAULT"`，因为 JSSE 没有 OpenSSL 密码串。

**修后**：`import ssl` 成功；最小 TLS 回环用自签证书跑通 TLS 1.3 与 TLS 1.2+ALPN，`getpeercert`、`MemoryBIO`、不可信证书抛 `SSLCertVerificationError` 均对拍。`test_ssl` 207／25／96／32（fail／error／skip），其中 81 个 ERROR 是 `ssl.py` 的 `encode('idna')` 撞上缺失的 `unicodedata.ucd_3_2_0`，属 `_ssl` 之外的模块缺口。

### 3.5 M5 切片 48：`unicodedata.ucd_3_2_0` 独立数据表与 idna 打通

`ucd_3_2_0` 与模块级的 `unicodedata` 是**两份不同的库**，这不是 API 冗余：IDNA／stringprep 的规则冻结在 Unicode 3.2.0，`stringprep` 的每张表都从 `ucd_3_2_0` 派生；而模块级 `unicodedata` 跟随解释器版本（参考 3.14.10 是 16.0.0）。实测两版本的逐码位差异：`category` 60,027、`combining` 607、`bidirectional` 约 220、`decomposition` 770、`numeric` 1,431、`decimal` 1,448、`digit` 1,431、`east_asian_width` 数量级更大、`mirrored` 少量；单码位四种规范化 NFC／NFD／NFKC／NFKD 分别有 116／160／731／775 个不同结果。故不能用当前库冒充——那会在 `stringprep` 的边界字符上直接答错。

**数据来源与体积**：生成器 [gen_unicode_320.py](file:///Users/stony/qoder/jython3-poineer/runtime/tools/gen_unicode_320.py) 在参考 CPython 3.14.10 进程里读取 `unicodedata.ucd_3_2_0`（并校验 `unidata_version == '3.2.0'`、模块级为 `16.0.0`），导出为 ASCII 表 [unicode-320.txt.gz](file:///Users/stony/qoder/jython3-poineer/runtime/src/main/resources/org/python/core/unicode-320.txt.gz)：gzip **109,195 B**，raw 587,339 B，21,797 行；含 **3,772** 条 range（每个码位九个字段）、**16,315** 条分解、**385** 条 named 范围（覆盖 **95,156** 个有名码位）、**1,316** 条组合对。与 `unicode-names.txt.gz` 同量级，不需要额外压缩策略。

**字段级复用与否**（不默默复用整库）：

| 字段 | 来源 | 依据 |
|---|---|---|
| `category`／`combining`／`bidirectional`／`mirrored`／`east_asian_width`／`numeric`／`decimal`／`digit`／`decomposition` | 3.2.0 独立表 | 上列差异全部非零，必须用 3.2 的数据。 |
| `normalize`／`is_normalized` | 3.2.0 独立表 + 自实现 UAX #15 | ccc 与分解都与 16.0 不同，不能交给 JDK `Normalizer`；递归分解、canonical ordering、composition pairs、Hangul 算法全在本模块内完成，组合排除项由参考的 `NFC(NFD(c)) == c` 往返推导，不人工誊抄。 |
| `name` | **两版本一致，复用 `UnicodeNames`** | 3.2.0 的 95,156 个有名码位在 16.0.0 中名字逐字一致（0 差）；本表只记录「3.2 哪些码位有名字」（named 范围），名字文本仍读既有 `unicode-names.txt.gz`。 |
| `lookup` | **复用全局名字表** | 参考的 `ucd_3_2_0.lookup` 实测走的是全局 16.0 名字表（能查到 `GRINNING FACE`、`TURKISH LIRA SIGN`），并不是 3.2 库的方法；bytes 按 UTF-8 + replace 解码，bytearray 拒绝。 |

**运行时接线**：`PyType.UCD`（`withoutNew()`，故 `UCD()` 报 `cannot create 'unicodedata.UCD' instances`）经 [Members.java](file:///Users/stony/qoder/jython3-poineer/runtime/src/main/java/org/python/core/Members.java) 注册到 [UnicodeDataModule.java](file:///Users/stony/qoder/jython3-poineer/runtime/src/main/java/org/python/core/UnicodeDataModule.java) 的 `Ucd`；方法签名语义按参考实测（单字符方法拒绝非 str／长度≠1 的文案、`decimal`／`digit`／`name` 的可选 default 与 arity 文案、`normalize` 两个位置参数且不收关键字、`unidata_version` 为 member_descriptor）。idna 真正可用的另一半在 [Encoder.java](file:///Users/stony/qoder/jython3-poineer/runtime/src/main/java/org/python/core/Encoder.java)／[Decoder.java](file:///Users/stony/qoder/jython3-poineer/runtime/src/main/java/org/python/core/Decoder.java)：`str.encode` 原先只认 17 个内置 codec、从不查 `codecs` 注册表，现在非内置名字回退到 `CodecsModule.lookup` 并调用 Python codec；`CodecsModule.lookup` 首次调用惰性导入 `encodings` 以注册 `search_function`。

**逐项对拍**：2,600 个码位（ASCII 0x00–0xFF、Latin-1、步进网格、22 个区块各 ±0x40、LCG 随机补充、未分配区）× 14 个字段（`category`／`combining`／`bidirectional`／`decomposition`／`numeric`／`east_asian_width`／`mirrored`／`name`／NFD／NFC／NFKC／NFKD／`decimal`／`digit`）＝ **36,400 项，0 不一致**；另 208 个 `lookup`（200 随机有名码位 + 8 定点，含 16.0-only 名字）0 不一致；25 组字符串的四种规范化与 `is_normalized` 0 不一致。

**连带验证**：`'ä'.encode('idna')` → `b'xn--4ca'`，`b'xn--4ca'.decode('idna')` → `'ä'`，`'Ä'.encode('idna')` → `b'xn--4ca'`；`import stringprep` 修前在 `from unicodedata import ucd_3_2_0` 处 ImportError，修后成功导入，`in_table_c11(' ') is True`／`in_table_c11('a') is False`／`in_table_c12('\u00a0') is True`／`in_table_c21('\x00') is True`／`in_table_c22('\x7f') is False`／`in_table_d1('\u05d0') is True`／`in_table_d2('A') is True`／`map_table_b2('a') == 'a'` 全部符合参考。

**`test_ssl` 修前修后**：修前 207／25 fail／96 err／32 skip，其中 81 个 ERROR 均由 `encode('idna')` 触发（`ssl.py` 的 `_encode_hostname`，共 80 个不同方法）。修后这些用例不再以 idna 报错：同一 runner 下 `unknown encoding: idna` 计数 **0**，80 个原 idna 方法中有 60 个已跑到完成，整套在 330 秒内完成 143 例（ok 68／fail 29／err 18／skip 28）后停住。停住的原因不是本切片：这些用例由此**首次真正建连**，暴露出两处既有 socket 缺口——其一 `socket.bind()` 直接开监听（`ServerSocketChannel`），参考里「只绑定不监听」的端口在本运行时接受连接，`test_connect_ex_error` 会在 TLS 握手处永久阻塞；其二 `test_makefile_close` 之后服务端线程等不到 FIN，主线程 join 死锁（后续 `test_nonblocking_send` 同样卡住）。测量时对这两例做了具名 skip，其余原样运行；两处差距留待 socket 切片处理。

**回归**：`test_io` 675／83 fail／60 err／20 skip、`test_csv` 134／OK（skip 4）、`test_tarfile` 768／23 fail／349 skip、`test_fstring` 95／OK——与切片 47 逐项一致。

**门禁**：`./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` 单独跑 **BUILD SUCCESSFUL**（6m59s，26 个任务），`:runtime:checkOpcodes` 正常通过，无失败用例。

### 3.6 M5 切片 49：`bind`/`listen` 状态分离与 `close`/FIN 语义（2026-11-15）

**一、`bind()` 只占地址，`listen()` 才开始接受**。JVM 的 `ServerSocketChannel` 一 `bind` 就进入可接受状态，没有「已绑定、未监听」这一档。修法是把这一档显式做出来：[SocketModule.java](file:///Users/stony/qoder/jython3-poineer/runtime/src/main/java/org/python/core/SocketModule.java) 的 `bindHandle` 对 SOCK_STREAM 不再建服务端通道，改建一个**客户端** `SocketChannel`（非阻塞、沿用 `SO_REUSEADDR`、Unix 记下路径）并绑到目标地址，存进 `Handle.reservation`。地址被内核占住、却没有监听队列——正是参考 bind 后的状态：macOS 上 SYN 被丢弃，`connect` 以 `ETIMEDOUT`(60) 结束，`connect_ex` 答 60；只有端口上根本没有进程时才是 `ECONNREFUSED`(61)。`listen()` 取预留通道的 `getLocalAddress()`、关掉预留，再以 `ServerSocketChannel` 重新绑同一地址（`backlog` 取 `Math.max(1, backlog)`；Unix 先删残留名字），最后置 `listening = true`；重复 `listen` 为 no-op，未 `bind` 的 `listen` 先按通配地址 bind。`accept()` 要求 `listening`，否则 `EINVAL`。已绑定未监听时 `connect`／`getsockname` 也认预留通道，保持参考的隐式 bind 与命名语义。

**二、FIN 没断在 `close`，断在 `os.read`**。先排除了误判：普通 TCP 与 socketpair 的 `close()` → 对端 `recv` 得 `b''` 本来就成立（`probe_tcp_fin.py` 与参考逐行一致），FIN 一直有发。真正断的是 `makefile('rb')` 之后的读：文件对象走 `os.read(fd, n)`，而 socket 的伪描述符在 `HANDLES`（100 起）、不在 `Fds`（3 起），`os.read` 直接 `EBADF`；`test_makefile_close` 在第一次读就失败，服务端线程于是永远等不到那一轮 `recv`，cleanup 的 `join` 才是死锁现场。修法：[PosixModule.java](file:///Users/stony/qoder/jython3-poineer/runtime/src/main/java/org/python/core/PosixModule.java) 的 `read`／`write`／`close` 先问 `SocketModule.owns(fd)`，命中就转 `readFd`／`writeFd`／`closeFd`（同一组流读写与带 refs 计数关闭）。`makefile` 对象与 socket 的关序不用另改：stdlib `socket.py` 的 `_io_refs`／`_closed` 已按参考实现「文件对象 close 只减引用、socket 真关才 FIN」，实测先关对象后关 socket、只关对象两种顺序都对。

**errno 映射**：NIO 的失败连接只抛 `ConnectException`、不带 errno，只能读 JDK 消息分流——`"Connection refused"` → 61、`"Operation timed out"` → 60；`connect_ex` 对 Python 层 `socket.timeout`（errno 为 `None`）答 `EAGAIN`(35)，对带 errno 的 `OSError(60)` 原样答 60（两者都可能被 `PyOSError` 映射成 `TimeoutError` 类型，只能看 errno 是否为 `None` 区分）。

**语料（真连，线程 + 超时）**：8 组与参考 `diff` **IDENTICAL**——未 listen 端口 `connect` → 60；`listen` 后可连并 echo；`connect_ex` 未监听 60、已监听 0、无进程 61、带 timeout 35；`makefile('rb')` 读端在写端关闭后得 `b''`；`close()` 二次调用；`makefile` 先关／socket 后关；对端 `recv` 见 EOF 后 `join` 在超时内返回。AF_UNIX 冒烟与参考一致。

**`test_ssl` 修前修后**：修前（切片 48 记录）整套 330 秒完成 143 例后停在 `test_connect_ex_error`。修后同一 runner 下 `test_connect_ex_error`、`test_makefile_close` 均 **ok**，整套 207 例跑完：**207／ok 101／fail 42／err 29／skip 35**（`test_nonblocking_send`、`test_recv_send` 两例仍是既有 SSL 层缺口——非阻塞 SSL send 不报 `SSLWantWriteError`、`read(-1, buffer)` 返回 0，切片 48 已具名，不在本切片范围）。

**`test_socket`**：仍跑不起来。`ThreadableTest.clientRun` 里 `hasattr(test_func, '__call__')` 为假（我方 `method` 类型缺 `__call__` 属性，但 `callable()` 为真），线程抛 `TypeError` 不置 done，`done.wait()` 永久挂住。既有属性模型缺口，非本切片引入，故无数字。

**回归**：`test_io` 675／ok 512／fail 83／err 60／skip 20、`test_csv` 134／OK（skip 4）、`test_tarfile` 768／23 fail／349 skip——与切片 48 逐项一致。`test_subprocess` 排除切片 24 的 4 例与 5 例大管道/超时 communicate 后跑完 **339／ok 151／fail 15／err 25／skip 148**，fail／err 均低于切片 24 基线（17／30）；被排除的 5 例在本环境修前修后一样挂死（把本切片改动 `git stash` 后重建二进制，最小复现同样被 `alarm 60` 杀掉），不是本切片回归；管道正常尺寸路径由 `subprocess.run(['/bin/cat'], input=100 KB)` 与 `Popen.communicate(b'hello')` 冒烟覆盖。

**冒烟**：切片 17 的 asyncio 回环 echo 与切片 44 的 `BufferedRWPair` 均在改后通过。

**门禁**：`./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` 单独跑 **BUILD SUCCESSFUL**（7m6s，26 个任务），`:runtime:checkOpcodes` 正常通过，无失败用例。

### 3.7 M5 切片 50：`__call__` 的属性面与 `test_socket` 解锁（2026-11-15）

**问题不在 socket**：`ThreadableTest.clientRun` 的 `hasattr(test_func, '__call__')` 为假，线程抛 `TypeError` 不置 done，`done.wait()` 永久挂住。`callable()` 走 `tp_call` 本来就是真，缺的是**属性面**：`__call__` 在参考里不是每个可调用值都自答的成员，而是各类型字典里由 `tp_call` 抄进去的那一行，形状随抄它的描述符而定。

**真值表（参考 3.14.10 逐类实测）**：

| 值 | `hasattr` | `type(x.__call__)` | 绑定 |
|---|---|---|---|
| 函数／`lambda`／类体函数 | True | `method-wrapper` | 绑到函数 |
| 绑定方法、内建函数、内建方法 | True | `method-wrapper` | 绑到那个调用者 |
| `str.join`、`object.__init__`（描述符本身） | True | `method-wrapper` | 绑到描述符自己 |
| 普通类 `C` | True | `method-wrapper` | `type.__call__` 的 wrapper 绑到 `C` |
| `type` 自己 | True | `wrapper_descriptor` | 不绑 |
| 类自带 `__call__` | True | `function` | 不绑 |
| 自定义 metaclass 的 `__call__`、实例的 `__call__` | True | `method` | 绑到类／实例 |
| 普通实例、生成器、协程、async 生成器 | False | — | 没有这一行 |

`f.__call__ is f.__call__` 为假而 `==` 为真；`__qualname__` 是 `类型.__call__`；`__doc__` 是 `Call self as a function.`；`__text_signature__` 是 `($self, /, *args, **kwargs)`；读出的 wrapper 没有 `__get__`。唯一不对的是 `functools.partial.__call__`：jy3 的 `partial` 是 stdlib 纯 Python 类（`_functools` 未实现），故为 `method`，属具名偏差。

**实现**：[TypeDict.java](file:///Users/stony/qoder/jython3-poineer/runtime/src/main/java/org/python/core/TypeDict.java) 的 `functionObjectTable` 补一行 `table.wrapper("__call__", CALL_DOC, …)`，新增 `methodObjectTable` 并在 `fill` 里接 `PyType.METHOD` 分支；两行都生成 `Shape.WRAPPER`，读时经 `Descriptors` 绑接收者。`BUILTIN_FUNCTION`／`METHOD_DESCRIPTOR`／`WRAPPER_DESCRIPTOR`／`METHOD_WRAPPER` 原本已有该行。[PyFunction.java](file:///Users/stony/qoder/jython3-poineer/runtime/src/main/java/org/python/core/PyFunction.java) 删掉 `getAttr` 自答的 `__call__`（它交 `builtin_function_or_method`、没有 `__self__`，还遮蔽类型字典那一行）；`PyBoundMethod` 本来不答，正好落到新行。

**`test_socket` 修前修后**：修前 0 例（`done.wait()` 挂死）；修后 **749／ok 186／fail 8／err 24／skip 531，81 秒**，未触发 10 分钟上限。途中五个断点：`recv*` 负长度（`IllegalArgumentException` → `ValueError: negative buffersize in …`）、`sendto` 非元组地址（`ClassCastException` → `TypeError: sendto(): AF_INET address must be tuple, not NoneType`）、端口越界（→ `OverflowError: bind(): port must be 0-65535.`）、Unix 孤立代理项路径（`InvalidPathException` → `OSError(EINVAL)`，该例仍 error）、`nbytes > len(buffer)`（补 `ValueError: buffer too small for requested bytes`）。余下 8 fail／24 err 是 socket 模块既有面（`getservbyname`／`getnameinfo`／`SOCK_RDM`／`socketpair` 认证／`fileno` 等），与 `__call__` 无关。

**回归（七套逐套照看）**：`test_io` 675／512／83／60／20、`test_ssl` 207／101／42／29／35、`test_csv` 134／130／0／0／4、`test_tarfile` 768／396／23／0／349、`test_fstring` 95／95、`test_class` 42／39／1／0／2、`test_descr` 163／147／4／4／8，全部与基线一致。

**切片 46 数字更正**：`test_io` 原记 `675／525／83／60／20` 不闭合（525+83+60+20=688≠675），实测为 `512／83／60／20`（闭合），当前基线统一为 **ok 512**，已在 PLAN-progress 切片 46 行具名注明。

**门禁**：`./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` 单独跑 **BUILD SUCCESSFUL**（7m8s，26 个任务），`:runtime:checkOpcodes` 正常通过，0 失败。

### 3.8 M5 切片 51：skip 审计与 `os.sendfile`（2026-11-15）

**问题**：`test_socket` 在参考 3.14.10 上只 skip 255 例，本运行时 skip 531 例（按测试 id 去重 519）。多出来的若来自「某个 `hasattr` 为假」，就是把失败藏进了 skip。

**逐 reason 差异（唯一 id）**：

| | 参考 skip | 我们 skip | 双方同 skip | 同 reason | 我们多 skip | 我们少 skip |
|---|---|---|---|---|---|---|
| `test_socket` 修前 | 255 | 519 | 255 | 127 | **264** | 0 |
| `test_socket` 修后 | 255 | 507 | 255 | 127 | **252** | 0 |
| `test_ssl` | 17 | 35 | 14 | 10 | **21** | 3 |

`test_socket` 没有「参考 skip、我们跑了」的反向偏差。`test_ssl` 的 3 例反向偏差见下。

**「我们多 skip」的簇与根因**（修后 252）：

| 簇 | 例数 | 根因 |
|---|---|---|
| `sendmsg`／`recvmsg`／`recvmsg_into`／`CMSG_*`／`send_fds` | **226** | JVM 无 `msghdr`／`cmsg`／`SCM_RIGHTS`，Java NIO 没有辅助数据 API；PLAN §3.2 硬墙总清单（M5 限制②）已具名，不能按参考语义实现 |
| `signal.siginterrupt` | 9 | JVM 无 SA_RESTART 控制，也无真信号打断阻塞调用 |
| `_testcapi` | 5 | C 扩展模块 |
| `socket.if_nameindex`／`if_nametoindex`／`if_indextoname` | 5 | 接口枚举面未实现（`NetworkInterface` 可支撑，留待下一片） |
| `signal.alarm`（含 +`socketpair`） | 3 | JVM 无进程级定时信号 |
| 未实现 `fcntl` | 2 | 模块缺失 |
| `sys.getrefcount` | 2 | JVM 无引用计数 |
| `os.sendfile` | 12 → **0** | 本切片补上，见下 |

剩余 252 例全部落在上述具名硬墙或未实现模块上，没有「条件为假但不是平台限制」的簇。`sendmsg` 族 226 例与参考的 128 条「双方都 skip 但 reason 不同」（参考报 `UDPLITE sockets required`／`SCTP Protocol not supported`／`MSG_DONTWAIT not known`／`VSOCK sockets required`）结局一致：都是 skip，不是藏起来的失败。

**修最大可修簇：`os.sendfile`（12 例）**。[PosixModule.java](file:///Users/stony/qoder/jython3-poineer/runtime/src/main/java/org/python/core/PosixModule.java) 按 `sendfile(2)` 语义实现：`count <= 0` 答 0；给定 `offset` 时用 `FileChannel.read(buffer, position)` 定位读、**不动**文件位置，`offset=None` 时从当前位置读并且只按**实发**字节数推进；单次最多搬 1 MiB；写出改用新加的 `SocketModule.writeFdNonBlocking`（内部 `writeStream(..., 0.0)`），一次非阻塞尝试，装不下就抛 `BlockingIOError`(EAGAIN 35) 交给 `socket.py` 的 selector 等待——这正是 `_sendfile_use_sendfile` 依赖的节奏，超时才由它抛 `TimeoutError`。`fstat` 的 fd 改走新的 `intArgument`：`2**1000` 答 `OverflowError`、`None` 答 `TypeError`（`test__sendfile_use_sendfile` 的两条断言）。

配套补齐 [Fds.java](file:///Users/stony/qoder/jython3-poineer/runtime/src/main/java/org/python/core/Fds.java) 的**只读目录描述符**：`os.open('.', os.O_RDONLY)` 在参考里成功并返回可 `fstat` 的 fd，而 Java 的 `RandomAccessFile` 拒绝打开目录。现在这类 fd 只记路径（`Slot.directory`），`isFile` 为真、`fstat` 走 `statPath`、读写报 `EISDIR`、`close` 只丢号码；关闭后 `fstat` 报 `EBADF`，`socket.sendfile` 由此拿到 `_GiveupOnSendfile`。具名偏差：`os.sendfile` 只收 4 个位置参数，参考的 `headers`／`trailer`／`flags` 未实现（`socket.py` 与测试都只走 4 参路径）。

**`test_socket` 修前修后**：修前 **749／ok 186／fail 8／err 24／skip 531**；修后 **749／ok 198／fail 8／err 24／skip 519**（去重 507）。12 例 sendfile skip 全部转入运行并全部通过；两个中途断点已修：`test__sendfile_use_sendfile` 的 `IsADirectoryError`（目录 fd）与 `SendfileUsingSendfileTest.testWithTimeoutTriggeredSend` 的 `BrokenPipeError`（阻塞写改成非阻塞写）。

**`test_ssl`（未改，同上方法过一遍）**：**207／ok 101／fail 42／err 29／skip 35**，修前修后一致。21 例「我们多 skip」中：14 例 `Test needs TLS 1.3 PHA`（Java `SSLEngine` 不支持 post-handshake auth，硬墙）、2 例 runner 注入的非阻塞 SSL 缺口（切片 48 具名）、2 例 `requires TLS-PSK` + 1 例 `TLS-PSK disabled`、1 例 RFC 5280/OpenSSL 3.0+、1 例 locale 月份名。3 例反向偏差：`test_protocol_tlsv1_2`（我们跑→error）与 `test_preauth_data_to_tls_client/server`（我们跑→fail）。根因是**平台标识不一致**：参考链接 OpenSSL 4.1.0，TLS ≤1.2 全部关闭（`HAS_TLSv1_2` 为 False），JSSE 如实报告 `HAS_TLSv1_2` 为 True；preauth 两例参考判定「在 darwin 上无法复现条件」而我们的 socket 栈能构造出来。这三例是「我们少 skip」，不是藏失败，按参考语义不应伪造 `HAS_TLSv1_2=False`，如实记录。

**回归**：`test_io` 675／512／83／60／20、`test_csv` 134／130／0／0／4、`test_tarfile` 768／396／23／0／349、`test_fstring` 95／95／0／0／0，逐项与基线一致。

**门禁**：`./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` 单独跑 **BUILD SUCCESSFUL**（7m13s，26 个任务），`:runtime:checkOpcodes` 正常通过，0 失败。

### 3.9 M5 切片 52：`_stat`／`stat` 模块面（2026-11-15）

**现状实测（修前）**：`import _stat` → `ModuleNotFoundError`；`import stat` 成功，但走的是纯 Python 回落（`stat.py` 末尾 `try: from _stat import *` 捕到 ImportError）。因此 `stat.S_*` 与参考有 **4 处**偏差：缺 `SF_SUPPORTED`(0x9f0000)、缺 `SF_SYNTHETIC`(0xc0000000)、`SF_SETTABLE` 为 0xffff0000（参考 0x3fff0000）、`S_IFWHT` 为 0（参考 0o160000）。`stat.filemode` 也是 Python 版。`test_stat` 修前 **22／ok 8／fail 0／err 0／skip 14**，其中 **11 例** 是 `need _stat extension`——`import_fresh_module('stat', fresh=['_stat'])` 返回 None，`TestFilemodeCStat` 整类被静默 skip。

参考 `_stat` 导出：**66 个 int 常量**（ST_* 10、S_IF* 10、权限位 19、UF_* 10、SF_* 9）＋ **13 个内建函数**（`S_IMODE`、`S_IFMT`、10 个 `S_IS*`、`filemode`）。`stat.S_IFMT is _stat.S_IFMT`、`stat.filemode is _stat.filemode` 均为真；`SF_RESTRICTED` 不在 `_stat` 里，由 `stat.py` 提供。

**实现**：[StatModule.java](file:///Users/stony/qoder/jython3-poineer/runtime/src/main/java/org/python/core/StatModule.java) 新建 `_stat` 内置模块，常量值按 macOS 参考实测取，并注册进 [PyRuntime.java](file:///Users/stony/qoder/jython3-poineer/runtime/src/main/java/org/python/core/PyRuntime.java)（`BUILTIN_MODULE_NAMES`、`modules.put`）。语义细节：

- `S_IMODE`／`S_IFMT`／`S_IS*`／`filemode` 的 mode 参数按 C 的 **unsigned short** 读：负数 `OverflowError: can't convert negative value to unsigned int`，`>0xFFFF` `OverflowError: mode out of range`，非整数 `TypeError`。
- `S_IS*` 是函数：`(mode & 0o170000) == 类型位`，非类型位（含 0、只有权限位）一律 False。`S_ISDOOR`／`S_ISPORT` 本平台无此类型，恒 False，但仍先校验参数。`S_ISWHT(0o160000)` 为 True。
- `filemode`：类型字符 `l/s/-/b/d/c/p/w`（socket 先于 reg/dir 判定），`?` 兜底；九位权限位处理 `s/S`、`t/T`。

**验证**：

- `test_stat` 修前 **22／8／0／0／14** → 修后 **22／16／0／0／6**；11 个 `need _stat extension` 全部消失。剩余 6 skip：2 个 Win32（参考同样 skip）、2 个 `os.mkfifo not available`、2 个 `Requires functional symlink implementation`——后两者是 `os.mkfifo`／`os.symlink` 未实现（posix 面，不属本切片），不是 stat 语义问题。参考同机同模块为 22／20／0／0／2。
- `stat` 常量表整体比对：`dir(stat)` 里 **77 个 int 常量**与参考逐一同值，**0 条不一致**；12 个函数名（`S_IFMT`／`S_IMODE`／10 个 `S_IS*`）在两侧同为非 int 对象。
- 语料（[corpus.py](file:///tmp/m5_52/corpus.py)）：目录／普通文件／符号链接／FIFO／socket／`/dev/null`（字符设备）／`/dev/disk0`（块设备）的真实 `st_mode` 走全部 `S_IS*`；人工边界值 0、各类型位单独、权限位单独、类型位｜权限位、`s/S`／`t/T` 组合；`filemode` 在 `range(0, 0x10000, 0o777)` 全表；6 类非法参数 × 5 个入口的错误文本。参考与本运行时输出 **199 行逐字节相同**。

**回归**：`test_socket` 749／198／8／24／519、`test_ssl` 207／102／42／29／34（101／35 与 102／34 之间是该套自身已知波动，`final_ssl3`／`final_ssl4` 两份旧输出即分别如此）、`test_io` 675／512／83／60／20、`test_csv` 134／130／0／0／4、`test_tarfile` 768／396／23／0／349，逐项与基线一致。`test_os` 385／154／14／14／203，与任务书给的 385／140／13／19／213 有漂移；把 `_stat` 从 `sys.modules` 屏蔽（`None`）复跑结果完全相同，证明与本切片无关（漂移来自 `os.mkdir` 的 mode 与 `os.stat` 的 fd-PathLike 两处旧账）。

**门禁**：`./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` 单独跑 **BUILD SUCCESSFUL**。

### 3.10 M5 切片 53：posix 面收口——`symlink`／`mkfifo`／`mkdir` mode／`stat` 的 PathLike·fd（2026-11-15）

**修前实测**：`os.symlink`／`os.mkfifo`／`os.umask` 都不存在（`hasattr` 为假）；`mkdir` 忽略 mode，`MakedirTests.test_mode` 报 `493 != 365`（0o755 而不是 0o555）；`stat` 收 PathLike 可以，但 `stat(fd)` 被当成路径名；`PathTConverterTests.test_path_t_converter(name='stat')` 失败。影响面：`test_stat` 有 4 个 skip 卡在 `mkfifo`／`symlink`，`test_tarfile` 有 16 个 skip 由 `can_symlink()`／`hasattr(os,'umask')` 判假造成，`test_os` 的 `MakedirTests`、`PathTConverterTests` 是旧账。

**逐项做法**（全部在 [PosixModule.java](file:///Users/stony/qoder/jython3-poineer/runtime/src/main/java/org/python/core/PosixModule.java)）：

1. **`os.symlink(src, dst, target_is_directory=False, *, dir_fd=None)`**：`Files.createSymbolicLink`，target 按调用方文本原样存进链接（不 resolve 虚拟 cwd），dst 走 `resolve`。`dst` 已存在 → `FileExistsError [Errno 17] File exists: 'src' -> 'dst'`（不覆盖）；悬空 target 允许（实测 `createSymbolicLink` 不校验 target，与参考一致）；`target_is_directory` 在 Unix 上接收后忽略；参数错误文本 `symlink: src should be string, bytes or os.PathLike, not float`（`src`／`dst` 具名，无 "or integer"）；其他失败同样带两个文件名。`readlink` 与新 `symlink` 往返一致（语料逐字节对拍）。
2. **`os.mkfifo(path, mode=0o666, *, dir_fd=None)`**：JDK 没有 FIFO 创建 API，采用外部命令 **`/usr/bin/mkfifo`**，随后 **`/bin/chmod`** 落 `mode & ~umask & 07777`。这是具名的外部命令依赖（不是 JDK 能力），PLAN 在此记明；不用普通文件伪装（否则 `stat` 的类型位就错了）。失败路径：命令非零退出时把 stderr 末尾的 C 库原文映射回 errno，构造**两元素** OSError（参考的 `mkfifo` 失败消息不带文件名，实测 EEXIST／ENOENT／EPERM 均如此）；创建失败会清掉半成品。setuid/setgid 位由 `chmod` 的 EPERM 自然复现（`0o2777` → `PermissionError [Errno 1] Operation not permitted`，与参考同）。
3. **`os.mkdir(path, mode=0o777, *, dir_fd=None)`**：实际权限 = `mode & ~umask & 0o777`，`Files.createDirectory` 建目录后 `setPosixFilePermissions` 精确落位；setuid/setgid/sticky 丢弃（macOS 的 `mkdir` 同样丢弃，实测 `0o2777`→`0o755`、`0o4755`→`0o755`）。配套补 **`os.umask`**：一个必传参数，返回旧值；**参考 3.14.10 的无参调用是 `TypeError: posix.umask() takes exactly one argument (0 given)`**，与任务书「无参查询」的说法不同，按实测口径实现。JVM 没有 `umask(2)`，所以 umask 是**本运行时的字段**：首次使用时用 0o777 临时目录实测进程真实掩码（读回 `unix:mode` 反推），之后 `os.umask` 只改字段；`mkdir`／`mkfifo`／`os.open` 在本运行时内应用它，直达操作系统的路径仍看进程掩码——这是如实记录的分界线。`os.open(..., O_CREAT, mode)` 也改为 `mode & ~umask` 落权限（修前直接 0o666，正是 `test_tarfile` 的 `w|` 路径失败的原因）。
4. **`os.stat(path, *, dir_fd=None, follow_symlinks=True)`**：PathLike 沿用 `fsPath`；整数／bool 当 fd（bool 是 fd 1）；`stat(-1)` 是参考的哨兵，回落路径 `"-1"` 且错误文件名是**整数**（`FileNotFoundError: -1`，无引号）；其余无效 fd → `OSError [Errno 9] Bad file descriptor: -2`；越界 `OverflowError: fd is greater/less than maximum/minimum`；`stat(fd, follow_symlinks=False)` → `ValueError: stat: cannot use fd and follow_symlinks together`；`stat(fd, dir_fd=…)` → `ValueError: stat: can't specify dir_fd without matching path`；`lstat(int)` → `TypeError: lstat: path should be string, bytes or os.PathLike, not int`；`lstat` 只有 `path`／`dir_fd` 两个关键字。

**`dir_fd` 的统一口径**：本运行时的 JVM 没有 dir-relative 调用（`openat` 家族），五个入口（`mkdir`／`mkfifo`／`symlink`／`stat`／`lstat`）接受 `dir_fd` 关键字后抛 `NotImplementedError: dir_fd unavailable on this platform`——这是 CPython 在**平台缺失**时的原文。参考在 macOS 上支持 dir_fd（`dir_fd=0` 报 `NotADirectoryError`），这五条是语料里唯一允许不同的行；`posix._have_functions` 保持空元组，`os.supports_dir_fd` 因此为空，标准库测试会跳过 dir_fd 路径，不会把限制伪装成支持。

**附带的 FIFO 修正**：`mkfifo` 一旦真能建 FIFO，`tarfile.extractall` 就会去给 FIFO 设时间，而 Java 的 `BasicFileAttributeView.setTimes` 会 **open** 路径——打开无写端的 FIFO 会永久阻塞（实测 `test_tarfile` 卡在 `test_extractall_none_gid`）。因此 `utime` 对 FIFO 改走外部 **`/usr/bin/touch -a/-m -d`**（`utimensat` 不打开文件），时间串是带 9 位小数与 `Z` 的 ISO 8601，纳秒级精确；同样是具名外部命令。

**验证**：

- 语料（[corpus53.py](file:///tmp/m5_53/corpus53.py)）在临时目录里真做文件系统操作：创建／重复创建／悬空链接／`readlink` 往返／`follow_symlinks` 两种／`0o027`、`0o077`、`0o022`、`0` 四种 umask 对 `mkdir` 的影响／`os.open` 的 umask／FIFO 的纳秒时间／各类错误文本。参考与本运行时 **53 行里只有 5 条 `dir_fd` 行不同**（见上），其余逐字节相同。
- `test_stat` 修前 **22／16／0／0／6** → 修后 **22／20／0／0／2**：`mkfifo`／`symlink` 的 4 个 skip 全部转运行并**真跑通过**；余下 2 个是 Win32 常量，同参考。
- `test_os` 修前 **385／154／14／14／203** → 修后 **385／169／13／11／192**：11 个 skip 转运行并全部通过，`MakedirTests.test_mode` 与 `PathTConverterTests.test_path_t_converter(name='stat')` 由失败转通过，error 由 14 降到 11，fail 由 14 降到 13，**没有新增失败**。
- `test_scandir`：3.14 stdlib 没有独立的 `test_scandir`，`test_broken_symlink` 在 `test_os.TestScandir` 里；本切片后它由 skip 转运行并通过。
- `test_tarfile` 修前 **768／396／23／0／349** → 修后 **768／411／23／1／333**：16 个 skip 转运行，**15 个真跑通过**，`F` 列表与修前逐条相同（只少了下面两例），没有变成 fail。多出的 1 个 error 是 `test_realpath_limit_attack`：它只因 `skip_unless_symlink` 解锁才运行，实际缺 `os.pathconf_names`（与本切片无关）。另外 `GzipStreamWriteTest.test_file_mode`、`StreamWriteTest.test_file_mode` 两例由失败转通过（它们此前被 `hasattr(os,'umask')` 判假而 skip，解锁后暴露 `os.open` 不套 umask，本次一并修正）。
- 回归：`test_socket` 749／198／8／24／519、`test_ssl` 207／102／41／30／34（与基线 102／42／29／34 差的一例在该套自身的 SNI race 例上于 fail↔error 间摆动，总量不变）、`test_io` 675／512／83／60／20、`test_csv` 134／130／0／0／4，逐项与基线一致。

**门禁**：`./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` 单独跑 **BUILD SUCCESSFUL**。

### 3.11 M5 切片 54：`pyexpat` 实现与 `_elementtree` 盘点（2026-11-15）

**修前实测**：`import pyexpat` → `ModuleNotFoundError: No module named 'pyexpat'`；`import xml.etree.ElementTree` **成功**（走纯 Python 回退），但 `ET.fromstring('<a><b/></a>')` → `ImportError: No module named expat; use SimpleXMLTreeBuilder instead`；`import _elementtree` → `ModuleNotFoundError`。`test_pyexpat`／`test_xml_etree`／`test_xml_etree_c` 三套全部在**导入期**失败（`import pyexpat` 直接炸），0 个用例运行。

**盘点（JVM 有 JAXP／SAX／DOM／StAX，没有 expat，所以按面判）**：

| 面 | 判定 | 依据 |
|---|---|---|
| `ParserCreate`／`xmlparser` 类型 | 能做 | 参考的 22 个 handler 槽、4 个开关、`buffer_size` 约束全部照搬；`__setattr__` 的拒绝文本（`'pyexpat.xmlparser' object has no attribute …`、`buffer_size must be greater than zero`）与参考一致 |
| `Parse`／`ParseFile` 增量 | 能做 | 自写扫描器：完整 token 立即派发，不完整尾部留待下一块；`ParseFile` 循环 `read()`；handler 内再 `Parse` → `cannot call Parse() from within a handler` |
| 22 个 handler | 部分做 | Start／End／CharacterData／Comment／PI／Start·EndCdata／Start·EndNamespace／XmlDecl／Start·EndDoctype／EntityDecl（仅 `<!ENTITY>`）／ExternalEntityRef／Default／DefaultHandlerExpand／SkippedEntity 已派发；ElementDecl／AttlistDecl／NotationDecl／UnparsedEntityDecl／NotStandalone 只有槽位不回调（JAXP 不暴露 DTD 声明） |
| `errors.codes`／`messages`／`XML_ERROR_*` | 能做 | expat 44 条 message 表与 44 个枚举名逐条硬编码；枚举名不按文本推导（`"syntax error"` 是 `XML_ERROR_SYNTAX`，不是 `XML_ERROR_SYNTAX_ERROR`） |
| `ExpatError` 的 `lineno`／`offset`／`code` | 能做 | 位置由自写扫描器给出；`ExceptionTypes.EXPAT_ERROR` 注册为 `pyexpat.ExpatError`（`error` 同物） |
| 命名空间（`separator`／`namespace_prefixes`／Start·EndNamespaceDecl） | 能做 | `uri + sep + local` 展开；未绑定前缀 27、`xml`／`xmlns` 保留前缀 38／39、默认命名空间取消 28 |
| `buffer_text`／`ordered_attributes`／`specified_attributes` | 能做（`specified_attributes` 部分） | `buffer_text` 关 → 文本按 `\n` 切、开 → 跨元素合并到下次 handler／Parse 结束；`ordered_attributes` → list 而非 dict；`specified_attributes` 读取但无 DTD 默认值可区分，等价于恒真 |
| `CurrentLineNumber`／`CurrentColumnNumber`／`CurrentByteIndex`／`Error*` | 能做 | 语料里行号与参考一致（`<a>\n<b/>` 的 StartElement 在 line 2） |
| 编码嗅探与 `unknown encoding` | 部分做 | BOM／`<?xml encoding=…?>`／`Parse(str)` 忽略声明；UTF-8、ISO-8859-1（含 `iso8859`／`l1` 别名）、cp125x、UTF-16／32 可用；`charmap` 家族依赖本运行时缺的 `codecs.charmap_encode` → 报 18 |
| DTD 声明回调（ElementDecl／AttlistDecl／NotationDecl／UnparsedEntityDecl） | 做不到 | JAXP 不暴露 DTD 声明 |
| 外部 DTD／参数实体读取 | 做不到 | 无外部读取器；`SetParamEntityParsing` 返回 1 但不读；`unreadSubset` 下的未解析实体走 SkippedEntity |
| 外部实体内容（`ExternalEntityRefHandler` 返回 1 后读文件） | 部分做 | handler 被调用并收到 `(name, base, systemId, publicId)`；返回值不触发二次解析、内容不入文档；没有 handler 时按 expat 的 `XML_DefaultCurrent` 走 DefaultHandler（`&name;`），于是 `ET.XML` 的 `_default` 能报出与参考同字同位的 `undefined entity &entity;: line 4, column 10` |
| reparse deferral（`Get/SetReparseDeferralEnabled`、`GetInputContext`） | 做不到 | `version_info = (2, 5, 0)`，明确低于 2.6；调用方据此知道没有该行为 |
| Billion Laughs 保护 | 部分做 | setter 的参数校验与错误文本照搬（`invalid argument`／`parser must be a root parser`／`'max_factor' must be at least 1.0`）；不真正计数，阈值永不触发 |
| 逐字节错误措辞 | 部分做 | 表是 expat 原文、位置是本扫描器的；已对齐 `mismatched tag`／`unclosed token`／`not well-formed (invalid token)`／`undefined entity`（含名字与不含名字两种）／`junk after document element`／`unbound prefix`／`no element found`；唯一已知不同见下 |
| `_elementtree`：`Element`／`SubElement`／`Comment`／`ProcessingInstruction`、`tostring`（含 `short_empty_elements`／`method='html'`／`'text'`）、`fromstring`／`XML`／`XMLID`、`XMLParser`／`TreeBuilder`／`iterparse`／`C14NWriterTarget` | 不做（纯 Python 已可用） | 参考的 `_elementtree` 是可选加速层，`ElementTree.py` 的纯 Python 实现完整；验收判据也不含它。`import _elementtree` 仍为 `ModuleNotFoundError`，`test_xml_etree_c` 的 18 个 `requires _elementtree` 用例继续 skip |

**结论**：做 `pyexpat`（承重件，解锁纯 Python `xml.etree.ElementTree` 全链路），不做 `_elementtree`。实现分两层：[pyexpat.py](file:///Users/stony/qoder/jython3-poineer/runtime/src/main/resources/org/python/core/pyexpat.py)（类型、handler 槽、开关、`ParserCreate`、错误表装配）与 [PyexpatModule.java](file:///Users/stony/qoder/jython3-poineer/runtime/src/main/java/org/python/core/PyexpatModule.java)（扫描器、实体表、编码、位置、44 条 message／枚举名）。`xml/parsers/expat.py` 是 `from pyexpat import *` 再把 `model`／`errors` 注册进 `sys.modules`，所以两个子模块必须导出为**模块对象**——`errorsModule()` 与 `modelModule()` 就是为此。

**本切片收尾时修掉的问题**（都在实现层，非盘点结论）：`CurrentLineNumber` 一族把 `self._id` 传给原生层（应传 `self`）；文本／标签内的 C0 控制字符未按 XML 1.0 拒绝（`<a>\x01</a>` 现在报 `not well-formed (invalid token): line 1, column 3`）；第二个根元素未报 9（`<a/><b/>` 现在 `junk after document element: line 1, column 4`）；已声明外部实体被引用时静默丢弃（改为走 DefaultHandler）；`Parse(str)` 仍按 XML 声明切编码（`encoding='utf-16'` 的 str 源现在正确忽略声明）；`features` 从字符串列表改为参考的 `(name, value)` 列表。

**已知的唯一措辞差异**：`Parse(b"\0\r\n")`。参考把输入当 NUL 结尾 C 字符串，报 `unclosed token: line 2, column 0`；这里把 NUL 当非法字符，报 `not well-formed (invalid token): line 1, column 0`。行号列号没有为了对拍去编造。

**验证**：

- `import pyexpat` 修前 `ModuleNotFoundError` → 修后成功；`import xml.etree.ElementTree` 修前可用但 `fromstring` 抛 `ImportError: No module named expat` → 修后 `fromstring`／`tostring`／`iterparse`／`XMLID` 全链路正常。
- `test_pyexpat` 修前 **0（导入期失败）** → 修后 **86 ran／successes 47／fail 14／err 87／skip 17**（fail、err 含 subTest 条目所以大于 ran，判据看 `SUCCESSES`）。剩余失败集中在四类：外部 DTD／参数实体（`test_parse_str`／`test_parse_bytes`／`test_parse_file` 的大 diff、`InterningTest.test_issue9402`）、`codecs.charmap_encode` 缺失（`test_incompatible_encodings` 的多数子例）、`sys.getrefcount`／`weakref` 等既有运行时缺口、以及上面那条 NUL 措辞。
- `test_xml_etree` 修前 **0** → 修后 **228／206／12／14／7**；`test_xml_etree_c` 修前 **0** → 修后 **246／206／12／14／25**（多出的 18 skip 是 `requires _elementtree`）。两套都排除了 5 个会令 JVM 崩掉的 `PyList.replace` 变异用例（`test_ass_subscr_with_mutating_slice` 等），那是既有运行时缺陷、与本切片无关，运行时在报告中如实标注。剩余失败：外部 DTD（`test_expat224_utf8_bug_file`、`test_attlist_default`）、`codecs.charmap_encode`（`test_encoding`）、`sys.getrefcount`（`test_bug_xmltoolkit63`）、`C14NTest`（纯 Python `C14NWriterTarget` 的两处差异）、`IOTest.test_encoding*`（本运行时 `codecs.getwriter('utf-16')` 每次 `write` 都写 BOM，属 codecs 面）、`test_weakref`／`BadElementPath` 的 unhashable／`MyElement` 不可迭代等既有缺口。
- 语料（[corpus.py](file:///tmp/m5_54/corpus.py)）92 行：嵌套元素与属性顺序、命名空间、CDATA、注释、PI、实体引用（内部实体＋`&amp;`／`&lt;`／`&#65;`／`&#x42;`）、XML 声明、`XMLID`、`iterparse` 四类事件、`Element`／`SubElement` 构造、`tostring` 的四种形态（默认／`short_empty_elements=False`／`method='html'`／`method='text'`／`encoding='unicode'`）、9 种错误 XML。**89 行与参考逐字节相同**；不同的 4 行是：`iterparse` 的 comment 事件里函数 repr 带地址 vs 不带（运行时函数 repr 差异，非 ET 行为）、`err.nul`（上条措辞）、`version_info` 与 `EXPAT_VERSION`（有意标 2.5.0）。

**回归**（与本文件切片 53 的基线逐项比）：`test_socket` 749／197／9／24／519（基线 749／198／8／24／519，1 例在 ok↔fail 间摆动）、`test_ssl` 207／102／42／29／34（基线 207／102／41／30／34，fail+err 总量 71 不变）、`test_io` 675／511／84／60／20（基线 675／512／83／60／20，1 例摆动）、`test_csv` 134／129／1／0／4（基线 134／130／0／0／4；`MiscTestCase.test_lazy_import` 在模块内顺序相关，单跑通过，属既有噪声）、`test_tarfile` 768／411／23／1／333（与基线完全一致）、`test_stat` 22／20／0／0／2（与基线完全一致）、`test_os` 385／168／13／12／192（基线 385／169／13／11／192，1 例摆动）。本切片未触碰这些模块的代码，摆动项均为环境相关用例。

**门禁**：`./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` 单独跑 **BUILD SUCCESSFUL in 7m21s**。

### 3.12 M5 切片 55：`PyList` 变异用例崩溃定性与 `mmap`（2026-11-16）

**A. 会崩 JVM 的 `PyList.replace`（先做的小件，提交 `aa837ef`）**

修前：`test_xml_etree`／`test_xml_etree_c` 各排除了 5 个在 `__index__` 里改列表的切片变异用例（`test_subscr_with_clear`、`test_subscr_with_delete`、`test_ass_subscr_with_mutating_slice`、`test_ass_subscr_with_mutating_iterable_value`、`test_find_with_mutating`），运行时报告里只能标注「既有缺陷」。

**定性**：不是 hs_err／SIGSEGV／OutOfMemory／JNI 崩，也不是 `StackOverflowError` 未转 `RecursionError`；是 `java.lang.IndexOutOfBoundsException` 从 Java 边界漏出，启动器把它当进程致命错误打印后终止。**根因**是切片边界解析与长度快照的次序：旧代码先读 `size`，再把三个边界交给 `__index__`，而 `__index__` 可以合法地 `clear()`／`del e[:]` 把列表改小，随后按旧长度读写就越界。

**修法**：`Slices.of(PySlice, IntSupplier)` 先把三个边界全部解析成 int、再读长度（`PyList`／`Sequences` 的切片路径统一走它）；`PyList.remove`／`index`／`count` 每步重读 `size` 与元素，比较先走 identity 快路径再 `Slots.compareTrue`，不再持有长度快照。

**结果**：5 个用例全过、不再排除。`test_xml_etree` 228 ran／206 ok／12 fail／14 err／7 skip → **233／200／12／14／7**；`test_xml_etree_c` 246／206／12／14／25 → **251／200／12／14／25**；`test_pyexpat` 不变（86 ran／47 ok／14 fail／87 err／17 skip，fail、err 含 subTest 条目故大于 ran）。

**B. `mmap`**

**修前实测**：`import mmap` → `ModuleNotFoundError: No module named 'mmap'`；`test.test_mmap` 在导入期失败，0 个用例。

**盘点（JVM 有 `FileChannel.map`／`MappedByteBuffer`，能供上大部分方法面）**：

| 面 | 判定 | 依据 |
|---|---|---|
| `ACCESS_READ`／`WRITE`／`COPY`／`DEFAULT` | 能做 | READ→`MapMode.READ_ONLY`、WRITE→`READ_WRITE`、COPY→`PRIVATE`（fd 只读且要写时退化为堆上副本，关时丢弃）、DEFAULT→按 `flags`／`prot` 取；显式 access 与 flags 并给的拒绝文本与参考同句 |
| 匿名映射（`fileno=-1`） | 能做 | READ 用「零页」表示（不分配，`test_find_does_not_access_beyond_buffer` 才不必真花 2049×67MB），其余用堆 `ByteBuffer.allocate` |
| 构造校验 | 能做 | 空文件 `cannot mmap an empty file`、`mmap length is greater than file size`、`mmap offset is greater than file size`、offset 页对齐 `EINVAL`、只读 fd 要写 → `PermissionError 13`、负 length／offset 的 `OverflowError`，全部与 macOS 参考同字 |
| 方法面 | 能做 | `read`／`read_byte`／`readline`／`write`／`write_byte`／`seek`／`tell`／`size`（答文件大小，long）／`find`／`rfind`（含 start／end）／`move`（memmove 语义）／`flush`（区段校验与 `EINVAL`）／`madvise`（参数校验后 no-op）／`close`／`closed`／`seekable` |
| 切片与序列协议 | 能做 | `m[a:b]`、带 step、负索引、越界、`m[a:b] = b'…'` 的 `IndexError: mmap slice assignment is wrong size`、`len`、`iter`、`del` 无条件 TypeError |
| 上下文管理 | 能做 | `with mmap.mmap(...) as m:` 的 `__enter__`／`__exit__`；关闭后每个操作报 `ValueError: mmap closed or invalid` |
| buffer 导出 | 部分做 | `PyMemoryView.bufferOctets` 认 `PyMmap`，故 `re.search(b'…', m)` 等按 bytes-like 读；完整 `memoryview(m)` 导出未做 |
| `resize` | 与参考同 | macOS 参考本身抛 `SystemError: mmap: resizing not available--no mremap()`，这里同样；负值、只读、COPY、`trackfd=False` 的三句拒绝均照参考 |
| 大于 2GiB 的映射 | 做不到（具名） | `MappedByteBuffer` 是 int 寻址，`length` 或整文件大于 `Integer.MAX_VALUE` 报 `OverflowError: mmap length is too large`；`test_around_2GB`／`test_around_4GB` 属此列（正常 regrtest 下因 `largefile` 资源未启用而 skip） |
| `trackfd=False` | 部分做 | 记录开关并让 `size()` 报 `EBADF`、`resize` 拒（同参考），但不复刻 fd 复制／关闭语义 |
| pickle／`__getstate__`／`__sizeof__`、Windows `tagname` | 不做（具名） | 参考的 pickle 走 `__reduce__` 重建临时文件，本切片不做；`__sizeof__` 只有 Windows 测试用 |

**落地**：[PyMmap.java](file:///Users/stony/qoder/jython3-poineer/runtime/src/main/java/org/python/core/PyMmap.java)（映射、游标、全部方法体、切片与迭代器、repr）、[PyMmapSubclass.java](file:///Users/stony/qoder/jython3-poineer/runtime/src/main/java/org/python/core/PyMmapSubclass.java)（`class M(mmap.mmap)` 的字典委托）、[MmapModule.java](file:///Users/stony/qoder/jython3-poineer/runtime/src/main/java/org/python/core/MmapModule.java)（macOS 的 `ACCESS_*`／`MAP_*`／`PROT_*`／`PAGESIZE=16384`／`MADV_*`、`mmap` 类型与 `error is OSError`）、[MmapDocs.java](file:///Users/stony/qoder/jython3-poineer/runtime/src/main/java/org/python/core/MmapDocs.java)（类型正文照参考原文）；挂接点：`PyType.MMAP`、`TypeDict.mmapTable`、`Constructors`／`Classes` 两条造类路径、`PyRuntime` 的内建模块表、`PyMemoryView.bufferOctets`、`Weakref.isWeakrefable`、`PySrePattern` 的 bytes subject 判定。

**本切片收尾修掉的六个实现问题**：`__enter__`／`__exit__` 原先按 slot wrapper 登记，`with` 调用时被数成「expected 1 argument, got 0」（18 条错），改为普通方法行（`METH_NOARGS` 与变参）；`size()` 原先把 `long` 截成 `int`（`test_large_filesize` 的 `6442450944` 读成 `-2147483648`），改为交 long；`_sre` 的 bytes subject 原先不认 `PyMmap`，补一支；`flush()` 的默认长度原写成「`mapLength - offset`」，而参考是整幅映射（故 `flush(1)` 在任何非空映射上都是 `flush values out of range`），且 READ／COPY 在 `msync` 之前直接答 `None`、不再做页对齐检查；`resize` 的两道拒绝次序按参考改为先 `trackfd=False`（`ValueError`）后只读／COPY（`TypeError`）；`readline` 在 3.14 已不接受任何参数（`mmap.readline() takes no arguments (1 given)`），原实现还收 `size`。

**第七条是参数转换与有效性检查的次序**（`test_mmap_closed_by_int_scenarios` 抓到 `NullPointerException`）：取值的 `__index__` 可以合法地 `close()` 映射，所以每个方法在参数转换之后都要重新 `open()`。参考的精确次序用探针逐条量过：取单项是「有效性 → 键类型 → 转换 → 越界（`IndexError` 优先）→ 有效性」；取切片是「有效性 → 解包（step 0 优先）→ 有效性」；赋单项是「只读 → 键类型 → 值类型 → 两次转换 → 值域 0..255 → 有效性 → 越界」；赋切片是「只读 → bytes-like → 解包（step 0 优先）→ 有效性 → 长度」；`move` 是「转换 → 有效性 → 只读 → 越界」（原实现漏了只读拒绝）。另有一处**具名偏差**：`m.flush(0, X())` 里 `X.__index__` 关闭映射时，参考 3.14 在已 `munmap` 的地址上调用 `msync` 并答 `OSError: [Errno 12] Cannot allocate memory`（参考自身的 use-after-munmap 漏洞，其 gh-103987 测试未覆盖 `flush`）；本实现答 `ValueError: mmap closed or invalid`，不复刻这个未定义行为。

**验证**：

- `import mmap` 修前 `ModuleNotFoundError` → 修后成功（`mmap.mmap`、`PAGESIZE`／`ALLOCATIONGRANULARITY` 均为 16384、`mmap.error is OSError`、类型正文与参考同文）。
- `test_mmap` 修前 **0（导入期失败）** → 修后 **53 ran／40 ok／0 fail／2 err／11 skip**。2 个 err 即上表「大于 2GiB」两条（`test_around_2GB`／`test_around_4GB`），其余全绿。
- 语料（[corpus.py](file:///tmp/m5_55/corpus.py)）：真文件写入、切片读（含 step／负／越界）、`find`／`rfind`、`move`、`flush` 后另一次打开读到、`ACCESS_COPY` 不落盘、关闭后 7 种操作、匿名映射、`resize`、空文件、常量与 repr——**与参考 3.14.10 逐字节相同**。
- 边界探针（[edge.py](file:///tmp/m5_55/edge.py)、[edge2.py](file:///tmp/m5_55/edge2.py)、[edge3.py](file:///tmp/m5_55/edge3.py)）：匿名 `size()` 的 `EBADF`、三种映射的 `flush()` 默认长度与 `flush(None)` 的整数转换拒绝、`flush(0, None)` 的整幅语义、`resize` 在只读／COPY／`trackfd=False`／负值下的四种回答、`read(None)` 与 `find(…, None)` 的默认、`readline` 的零参数签名、各方法的无关键字拒绝、构造器关键字与 7 个位置参数的 `takes at most 6`——**与参考逐字相同**。
- 关闭与序号次序探针（[order.py](file:///tmp/m5_55/order.py)、[order2.py](file:///tmp/m5_55/order2.py)、[order3.py](file:///tmp/m5_55/order3.py)、[order4.py](file:///tmp/m5_55/order4.py)）：四种 access 下「`__index__` 关闭映射」分别作用在键、value、start、stop、step、`find` 的 start／end、`write_byte` 的值、`move` 的 count、`seek`／`flush`／`resize`／`madvise` 的参数上，共 100 余条；除上文具名的 `flush(0, X())` 一条外，**与参考逐字相同**（含只读拒绝的优先级与 `del` 的三句 TypeError）。
- 回归：`test_pyexpat` 86 ran／47 ok／14 fail／87 err／17 skip、`test_xml_etree` 233／200／12／14／7、`test_xml_etree_c` 251／200／12／14／25、`test_socket` 749／198／8／24／519、`test_io` 675／512／83／60／20、`test_csv` 134／130／0／0／4、`test_tarfile` 768／411／23／1／333、`test_ssl` 207／101／42／29／35（与基线 102／41／30／34 的差异是该套已知的 SNI race 例在 ok↔fail↔skip 间摆动，总量 207 不变）。
- **门禁**：`./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` 单独跑 **BUILD SUCCESSFUL in 6m57s**（26 个任务，`:harness:check` 12 例 smoke 全 PASS）。

### 3.13 M5 切片 56：Java 异常不再漏成 `internal error`

**动机**：切片 55 修的 `PyList` 切片／`remove`／`index`·`count` 与 `PyMmap.getItem` 是同一模式——**先取快照或先算下标，再执行用户代码，而用户代码能让快照作废**。这类漏出被启动器打成 `internal error` 后直接退进程，看不出哪一行，`test_list`／`test_sort`／`test_dict`／`test_set` 四个套件因此 0 用例。

**机制**：[Interpreter.java](file:///Users/stony/qoder/jython3-poineer/runtime/src/main/java/org/python/core/Interpreter.java) 的每指令 `catch` 记录最近 16 条 Python 站点（文件／行／函数／Java 异常类，`LEAK_SITES` 线程本地、最新在前），`leakTrace()` 供启动器读取；[jy3.java](file:///Users/stony/qoder/jython3-poineer/embedding/src/main/java/org/python/util/jy3.java) 的内部错误路径改为 `internal error: <Java 类>: <消息>` + 站点 + `printStackTrace()`，退出码仍 70。**无环境变量开关**，默认只有 `internal error` 行后多出站点与栈。

**普查与修**（判定 A＝该报 Python 异常却漏出／漏报，B＝内部不变量，C＝结果偏差无异常；完整 19 行见 [PLAN-progress.md](file:///Users/stony/qoder/jython3-poineer/PLAN-progress.md) §切片 56）：

| 落点 | 文件 | 判定 | 状态 |
| --- | --- | --- | --- |
| `list` 的 `in`／`==`／`<` | `PyList` | A：`__eq__` 清空后 CME（每步重读尺寸） | 已修 |
| `list.count`／`index`／`pop(i)` | `PyList` | C＋A：快照失效；`pop` 空表消息次序 | 已修 |
| `l[i]`／`t[i]`／`b[i]`／`ba[i]`／`dq[i]` | `Slices`＋五容器 | A：先读长度再跑 `__index__`，缩小后越界 | 已修（长度供应器） |
| `list.sort(key=)`／`sorted()` | `PyList`／`Sequences`／`Builtins` | A：TimSort IAE／CME | 已修（`mutations`、`ValueError: list modified during sort`、回滚、稳定归并兜底） |
| `dict.fromkeys`／`repr`／`update`·`\|`·`copy` | `PyDict` | A：NPE／CME／缺 `dict mutated during update` | 已修 |
| `set` 的 `==`／`&`／`-`／`^`／子集／`isdisjoint`／四则赋值 | `PySet` | A：CME／树化桶 NPE | 已修（快照＋私有表整体替换） |
| `set`／`frozenset`／子类 `repr` | `PySet` 等 | A：CME／`RecursionError` | 已修（快照＋`Py_ReprEnter`） |
| `dict` 迭代器删除后重插同键 | `PyDict` | A：缺 `dictionary keys changed during iteration` | 未修（需条目级版本号） |
| `set.copy`／集合运算重算 `__hash__` | `PySet` | C：参考复用已存哈希 | 未修（需并存哈希表） |
| `bytearray` 导出期间 resize／`deque.index`／`heapq` 变异检测／`d[X()] = v` 回调清空 | 库与 `PyDict` | A／C | 未修（登记，见 progress 表 15–18） |

判定 B 的落点本片没有新增；`PySet` 树化桶 NPE 确认由用户 `__hash__`／`__eq__` 在 `removeTreeNode` 里清空表引起，按 A 修。

**验证**：

- 修前四套件全部 `exit 70`（0 用例）→ 修后 `test_list` **68 ran／63 ok／2 fail／2 err／1 skip**、`test_sort` **21／20／1／0／0**、`test_dict` **122／107／9／6／0**、`test_set` **630／616／4／10／0**；`test_deque` 仍因 `subclassing 'deque' is not implemented` 导入期即断。剩余失败均为既有缺口（GC 确定性、`sys.getsizeof`、keys-changed、pickling 等）。
- 语料（[corpus3.py](file:///tmp/m5_56/corpus3.py)，30 组）**25 组与参考 3.14.10 逐字节相同**；5 组为具名偏差（`bytearray` 导出、`deque.index`、`set` 哈希复用、keys-changed、`heapq`）。补充探针 [probe_mutate.py](file:///tmp/m5_56/probe_mutate.py) 9/9、[probe_views.py](file:///tmp/m5_56/probe_views.py) 13/13、[probe_order.py](file:///tmp/m5_56/probe_order.py) 12/12、[probe_iter.py](file:///tmp/m5_56/probe_iter.py) 8/8 逐字节相同。
- 回归：`test_pyexpat` 86／47／14／87／17、`test_xml_etree` 233／200／12／14／7、`test_xml_etree_c` 251／200／12／14／25、`test_socket` 749／198／8／24／519、`test_io` 675／512／83／60／20、`test_csv` 134／129／0／1／4、`test_tarfile` 768／411／23／1／333、`test_ssl` 207／100／42／30／35（基线 101／42／29／35；已知 SNI race 在 ok↔err 间摆动）、`test_mmap` 53／40／0／2／11。
- **门禁**：`./gradlew check --rerun-tasks --no-watch-fs -Dorg.gradle.vfs.watch=false` 单独跑 **BUILD SUCCESSFUL in 7m4s**（26 个任务全部执行，`:harness:check` 12 例 smoke 全 PASS、surprises 0）。

### 3.14 M5 切片 57：`collections.deque` 补成完整体并支持子类化

**动机**：切片 56 的普查把 `test_deque` 停在导入期——`NotImplementedError: subclassing 'deque' is not implemented`——并留下 `deque.index` 缺失一条（同表 16）。本片按参考 3.14.10 把 `deque` 的方法面一次补齐，并走既有的 `SubclassValue` 路径开放继承。

**方法面**（[PyDeque.java](file:///Users/stony/qoder/jython3-poineer/runtime/src/main/java/org/python/core/PyDeque.java)）：`append`／`appendleft`／`extend`／`extendleft`／`pop`／`popleft`／`insert`／`remove`／`clear`／`copy`／`count`／`index`／`reverse`／`rotate`／`maxlen`，以及 `__add__`／`__mul__`／`__rmul__`／`__iadd__`／`__imul__`／`__contains__`／`__getitem__`／`__setitem__`／`__delitem__`／`__iter__`／`__reversed__`／`__len__`／`__eq__` 与比较家族／`__reduce__`。`maxlen` 的负数原文（`maxlen must be non-negative`）、0 与超长裁剪方向逐条实测；`index` 的 `start`／`stop` 与 `None` 边界按 `list.index` 口径（缺省 `stop` 是 `PY_SSIZE_T_MAX`，`None` 被拒），`__eq__` 每步比对 `state` 报 `deque mutated during iteration`。

**子类化**：[PyDequeSubclass.java](file:///Users/stony/qoder/jython3-poineer/runtime/src/main/java/org/python/core/PyDequeSubclass.java) 与 dict／set 同路：值在 `__new__` 定死、`__init__` 其后照跑、继承槽在子类名下作答，`__dict__`／`__class__` 赋值／pickle／`copy`／`deepcopy`／`repr` 形状照参考实测。[Classes.java](file:///Users/stony/qoder/jython3-poineer/runtime/src/main/java/org/python/core/Classes.java) 放行 `DEQUE` 的继承与 `allocate`；`copy`／`+`／`*` 改走 `tp_new`，`__new__` 交回非 deque 时答 `X() must return a deque, not list`；[TypeDict.java](file:///Users/stony/qoder/jython3-poineer/runtime/src/main/java/org/python/core/TypeDict.java) 新增 DEQUE 表，让 `d.__getitem__` 一类 slot wrapper 可见，每个 wrapper 调 `base*` 入口避免子类自环；[SequenceIterators.java](file:///Users/stony/qoder/jython3-poineer/runtime/src/main/java/org/python/core/SequenceIterators.java) 补正向／反向两种游标与二元组 `__reduce__`，`collections` 导出 `_deque_iterator`／`_deque_reverse_iterator`；[Weakref.java](file:///Users/stony/qoder/jython3-poineer/runtime/src/main/java/org/python/core/Weakref.java) 的白名单加入 `PyDeque`。

**验证**：

- `import collections` 修前成功、`test_deque` 修前导入期失败 → 修后 **82 ran／79 ok／2 fail／0 err／1 skip**；两个 fail 均为与本片无关的既有缺口（`test_sizeof` 的 `__sizeof__` 全类型返回 0、`test_repeat` 的 tuple `s*1` 不返回自身），skip 是 `test_free_after_iterating`（GC 确定性）。
- 受影响套件不退：`test_set` 630／616／4／10／0、`test_list` 68／63／2／2／1、`test_dict` 122／107／9／6／0。
- 语料（[gate.py](file:///tmp/m5_57_gate.py)、[dict.py](file:///tmp/m5_57_dict.py)、[corpus.py](file:///tmp/m5_57_corpus.py)）：方法面、`maxlen` 边界、`index` 边界、`repr` 与比较、pickle／copy、子类化（属性、重跑 `__init__`、`__new__`、`super().append`、`__class__` 赋值）——**与参考 3.14.10 逐字节相同**，`deque.index` 对拍通过。
- 回归九套与门禁数字见 [PLAN-progress.md](file:///Users/stony/qoder/jython3-poineer/PLAN-progress.md) §切片 57。

### 3.15 M5 切片 58：收掉 `seq_tests.py` 共享基类里的失败

**动机**：切片 57 剩下的两个 fail 都不属于 deque，而且指向同一份基类——`Lib/test/seq_tests.py` 是 list／tuple／str／bytes／bytearray／deque 共同继承的测试基类，里面一个断言不对，会在多个套件里各记一次。本片先把基类内的失败逐条列出，再只修能如实修的两条。

**一、`seq_tests.py` 失败清单（修前）**：

| 用例 | 断言 | 涉及类型 | 结论 |
|---|---|---|---|
| `CommonTest.test_repeat` | `assertEqual(id(s), id(s * 1))`，`s = tuple(range(m))`；再用 `type2test` 对 n=0,1,-1,2 做等值比对 | 被断言的对象恒为 **tuple**，所以 `test_list`／`test_tuple`／`test_deque` 各记一次 | **修**：精确 tuple／str／bytes 在 n==1 返回自身 |
| `CommonTest.test_contains_fake` | `assertIn(ALWAYS_EQ, (1,))`、`assertNotIn(ALWAYS_EQ, ())` | **tuple**（list 早已走 `PyObject_RichCompareBool`） | **修**：`PyTuple.contains` 补身份快路径与对方 `__eq__` 回退 |
| `CommonTest.test_free_after_iterating` | `support.gc_collect()` 后 `assertTrue(done)`，`done` 由临时子类实例的 `__del__` 置位 | **list、tuple**（deque 的同名用例自己 skip） | **不修**：JVM 没有引用计数，具名偏差 |

同属基类的 `test_mul`（`assertIsNot(r, u3)`：子类 `u3 * 1` 不得是自身）修前修后都过——子类照旧复制成基类型的新对象。

**二、`s * n` 身份语义（参考 3.14.10 逐类型实测）**：

| 类型 | `s*1`／`1*s` 是自身 | n=0 | n=-1 | n=2 | 空值 |
|---|---|---|---|---|---|
| tuple | **是** | 新空 tuple（与 `()` 同一单例） | 同 n=0 | 复制 | `()*n` 恒为 `()` |
| str | **是** | `''` | `''` | 复制 | `''*n` 恒为 `''` |
| bytes | **是** | `b''` | `b''` | 复制 | 同左 |
| list | 否 | 新空 list | 新空 list | 复制 | 不复用 |
| bytearray | 否 | 新空 bytearray | 新空 bytearray | 复制 | 不复用 |
| deque | 否 | 新空 deque | 新空 deque | 复制 | 不复用（切片 57 实测） |

子类一律不复用：`class S(tuple)` 的 `S((1,2)) * 1` 是**精确 tuple** 且 `is not s`（str／bytes 子类同），因此身份复用按精确类型收窄，`PyVersionInfo` 这类 tuple 子类不会被误返回。

**三、`__sizeof__`：不改，登记为具名偏差**。参考实测（n=0,1,2,3,5,8,16,32）：

| 类型 | 参考 3.14.10 | 本运行时 |
|---|---|---|
| list | 40／56／56／72／88／104／168／296（随追加历史变动） | 0 |
| tuple | 32／40／48／56／72／96／160／288（32+8n） | 0 |
| str | 41／42／43／44／46／49／57／73（紧凑 ASCII 41+n，非 ASCII 换 kind） | 0 |
| bytes | 33／34／35／36／38／41／49／65（33+n） | 0 |
| bytearray | 56／58／59／60／62／65／73／89（56+alloc） | **与参考逐项相同**（既有模型） |
| dict | 48／208／208／208／208／336／616／1152 | 0 |
| set | 200／200／200／200／712／712／712／2248 | 0 |
| deque | 744（受 CPython 块布局影响） | 0 |

tuple／str／bytes 的数值可以靠抄 CPython 的 C 结构常数“算”出来，但那是把 JVM 对象的真实占用换成一个看起来像的假数字；list／dict／set／deque 还随分配历史与块布局变化，根本无法从 Python 可见状态复现。按“宁可不做也不编数”的口径，本片不动 `__sizeof__`，`test_deque.TestBasic.test_sizeof` 与 `test_list.test_preallocation`（`sys.getsizeof` 缺失）继续保持具名偏差；`PyByteArray` 既有的 56+alloc 是真实模型，保留。

**四、修前修后**：

| 套件 | 修前 | 修后 |
|---|---|---|
| `test_list` | 68／63／2／2／1 | **68／64／1／2／1** |
| `test_tuple` | 39／30／8／1／0 | **39／32／6／1／0** |
| `test_deque` | 82／79／2／0／1 | **82／80／1／0／1** |
| `test_str` | 全量跑不完（见断点） | `StrTest.test_repeat_id_preserving` 单跑 **OK** |
| `test_bytes` | 模块导入被 `ByteArrayTest` 类体的 `_testlimitedcapi` 挡住 | `BytesTest.test_repeat_id_preserving` 单跑 **OK** |

`test_list` 剩下的 fail 是 `test_free_after_iterating`（上表具名偏差），2 err 是 `test_keywords_in_subclass` 与 `test_preallocation`（list 自身缺口，与基类无关）；`test_tuple` 剩下的 6 fail 全部是 tuple 自有缺口（`test_bug7466`／`test_hash_deeply_nested`／三条 `test_track_*`／`test_free_after_iterating`），1 err 是 `test_keywords_in_subclass`；`test_deque` 剩下的 fail 是 `test_sizeof`。

**五、断点**：`test_str` 全量在第 2 个用例 `StrTest.test_adaptive_find` 卡死（N=1,000,000、haystack 5M 字符的“朴素算法会极慢”用例，本运行时的 `str.find`／`count` 仍是 O(n·m)，与参考的 two-way 算法不同；属既有性能缺口，不是本片改动）。`test_bytes` 无法整模块导入：`class ByteArrayTest` 类体执行 `import_helper.import_module('_testlimitedcapi')` 直接抛 `SkipTest`，导入失败即从 `sys.modules` 回滚；两条身份用例分别用 `/tmp/m5_58/one.py` 与带桩的 `bytes_one.py` 单跑确认。

**六、语料对拍**：[repeat_corpus.py](file:///tmp/m5_58/repeat_corpus.py) 在参考与运行时各跑一遍，`diff` 只有 `__sizeof__` 一段不同（上表），其余 `s*n`／`n*s` 在 n=0／1／-1／2 的 `is`、`==`、结果类型、空值、六种子类——**逐字节相同**。

**七、回归九套**（最终二进制）：`test_pyexpat` 86／47／14／87／17（`SUCCESSES` 47）、`test_xml_etree` 233／200／12／14／7、`test_xml_etree_c` 251／200／12／14／25、`test_socket` 749／198／8／24／519、`test_io` 675／512／83／60／20、`test_csv` 134／129／0／1／4、`test_tarfile` 768／411／23／1／333、`test_ssl` 207／101／42／29／35（与切片 57 记录的同一组抖动：`test_wrong_cert_tls13` 与 `test_sni_callback_race` 两个线程化 TLS 用例在 fail↔err 间摆动，fail+err 总量 71 不变；二次重跑得 42／30／34，另一例 skip 也摆一格）、`test_mmap` 53／40／0／2／11——**无一项越过基线**。

**八、门禁**：`./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` 单独跑 **BUILD SUCCESSFUL in 6m59s**（26 个任务，`:harness:check` 12 例 smoke 全 PASS、surprises 0）。

### 3.16 M5 切片 59：`str`／`bytes`／`bytearray` 查找换用参考的 fastsearch

**动机**：切片 58 的断点——`test_str` 全量卡在第 2 例 `test_adaptive_find`（N 到 1,000,000、haystack 为 4N 字符），根因是 `find`／`count` 走 `String.indexOf` 一族的朴素 O(n·m) 匹配。本片按 3.14.10 的 `Objects/stringlib/fastsearch.h`（830 行）逐函数移植，不自行发明算法。

**一、算法与派发边界**（新建 [FastSearch.java](file:///Users/stony/qoder/jython3-poineer/runtime/src/main/java/org/python/core/FastSearch.java)，照抄参考的判定顺序）：

| 路径 | 触发条件 | 参考函数 |
|---|---|---|
| 单字符 | `m <= 1` | `find_char`／`rfind_char`／`count_char` |
| Bloom + 压缩 Boyer–Moore | `n < 2500 \|\| (m < 100 && n < 30000) \|\| m < 6` | `default_find`（64 位掩码、`TABLE_SIZE=64`、`MAX_SHIFT=255`） |
| 两路（two-way） | `(m >> 2) * 3 < (n >> 2)`，即 needle 相对够短 | `_two_way_find`／`_two_way_count`（Crochemore–Perrin 临界分解，周期／非周期两支扫描） |
| 自适应 | 其余 | `adaptive_find`（先 `default_find`，`hits > m / 4 && w - i > 2000` 时切 two-way） |
| 反向 | `rfind`／`rindex` | `default_rfind`（参考的反向搜索不走 two-way） |

`Prework` 对应 `_preprocess`：`lexSearch` 取较大临界分解、`factorize` 求周期、周期判定与 `gap`、`uint8` shift 表（Java 用 `int[]` 存 0..255，避免符号）；`twoWayCount` 按 `index += result + m` 做非重叠推进；`count` 的 `maxcount` 与 `-1`（不可能）语义照参考。

**二、语义不变**：`str` 仍以 UTF-16 单元为搜索域（与旧 `String.indexOf` 一致），命中位置再按码点回算，因此孤立代理项仍可匹配代理对的一半——与 CPython 的码点搜索不同，属沿用旧语义，已在 `FastSearch` 文件头具名。`start`／`end` 的夹取（`Sequences.searchFrom`／`searchStop`）与空模式规则（`to < from || from > codePoints`）一律不动。

**三、接线**：[PyStr.java](file:///Users/stony/qoder/jython3-poineer/runtime/src/main/java/org/python/core/PyStr.java) 的 `contains`／`occurrences`／`first`／`divide`／`replaced`／`pieces`／`edges` 与 [PyBytes.java](file:///Users/stony/qoder/jython3-poineer/runtime/src/main/java/org/python/core/PyBytes.java) 的 `first`／`occurrences` 全部改走 `FastSearch`；`bytearray` 采用 `PyBytes` 的方法，一并覆盖。`startswith`／`endswith` 由「复制窗口再比较」改为 O(m) 直接比较（`edgeMatches`）。`bytes.replace`／`split` 经 `first` 自动换到新算法。

**四、语料对拍**：[corpus.py](file:///tmp/m5_59/corpus.py) 共 23,540 行输出——8 个 `str` 文本（含 `'a'*10000 + 'b'`）× 14 个 needle（含空、`'a'*5000`、astral、孤立代理项）× 16 组 `start`／`end`（含负值、越界、`start > end`）× `find`／`rfind`／`count`／`startswith`／`endswith`，另加 `index`／`rindex` 文案、`partition`／`rpartition`、`split`／`rsplit`、`replace`、`in`，`bytes`／`bytearray` 同套。替换后与参考 3.14.10 **逐字节相同（0 diff）**；与替换前仅 9 个用例不同——**`str.rpartition` 未命中**旧实现返回 `(value, '', '')`，参考是 `('', '', value)`（`bytes` 本已正确），按参考修正并单独说明。

**五、修前修后**：

| 套件 | 修前 | 修后 |
|---|---|---|
| `test_str` | 卡在第 2 例 `test_adaptive_find`（只跑 1 例） | **139／105／15／12／7**（`SUCCESSES 108`），`test_adaptive_find` 单跑 **0.165 s** |
| `test_bytes` | 整模块导入失败（`ByteArrayTest` 类体的 `_testlimitedcapi`，0 例） | **325／251／36／25／13**（`SUCCESSES 263`，带 `_testlimitedcapi` 桩运行） |

3.14 已无 `test_bytearray` 模块，bytearray 用例在 `test_bytes` 的 `ByteArrayTest` 内。`test_str` 余下的 15 fail／12 err 与查找无关（`replace` 身份、`getnewargs`、`ascii`／`conversion`／`repr`、子类化等既有缺口）；`test_bytes` 的 36 fail／25 err 逐条确认同属既有缺口（`BufferError` 未抛、`memoryview`、子类构造器、`%c` 文案、`replace` 未命中返回自身等）。

**六、计时对照**：最坏形状 `haystack = 'ab'*n`、`needle = 'ab'*(n//2) + 'c'`（仅末字符失配，朴素算法真二次）。旧路径等价（Java `String.indexOf`）n=12,500／25,000／50,000／100,000／200,000 为 **0.0121／0.0486／0.1913／0.7678／3.0735 s**（每翻倍 ×4）；新实现同一组输入 **0.0002–0.0010 s**，n=200,000 时约 7,700×。n=10^5 周期串与 10^6 随机串的 `find`／`count`／`rfind` 全部 ≤0.0050 s。输入未缩小。

**七、回归十二套**（最终二进制）：`test_pyexpat` 86／47／14／87／17（`ok` 为负是 subTest 记账，`SUCCESSES` 47）、`test_xml_etree` 233／200／12／14／7、`test_xml_etree_c` 251／200／12／14／25、`test_socket` 749／198／8／24／519、`test_io` 675／512／83／60／20、`test_csv` 134／129／0／1／4、`test_tarfile` 768／411／23／1／333、`test_ssl` 207／101／42／30／34（同一组线程化 TLS 抖动：连跑三次得 42／30／34、41／29／34、42／30／34，fail+err 在 70–72 间摆，基线记录的 71 是其中一样本）、`test_mmap` 53／40／0／2／11、`test_list` 68／64／1／2／1、`test_tuple` 39／32／6／1／0、`test_deque` 82／80／1／0／1——**无一项越出基线**。

**八、门禁**：`./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` 单独跑 **BUILD SUCCESSFUL in 7m30s**（26 个任务，`:harness:check` 12 例 smoke 全 PASS、surprises 0）。

### 3.17 M5 切片 60：收 `test_str` 与 `test_bytes` 的剩余簇（2026-11-16）

**一、先分簇再动手**（修前 `test_str` 27 = 15 fail＋12 err、`test_bytes` 61 = 36 fail＋25 err，按 traceback 共同落点聚类）：

| `test_str` 簇 | 例数 | 代表用例与原文末行 | 性质 | 去向 |
|---|---|---|---|---|
| 大小写映射 | 5 | `test_casefold`：`+ aισ`；capitalize／lower／swapcase／title 的 `? ^` | 真语义错 | 修（60b） |
| 未改动与身份 | 3 | `test_bug1001011`：`'abcd' is not 'abcd'`；`test_replace_id`；`test_getnewargs`：`unexpectedly identical: 'abc'` | 真语义错 | 修（60b） |
| `__str__`／`__repr__` 交回子类 | 3 | `test_ascii`：`<class 'str'> is not <class 'test.test_str.StrSubclass'>` | 缺方法形态 | 修（60b） |
| `format_map` 未实现 | 1 | `NotImplementedError: str.format_map is not implemented` | 缺方法形态 | 修（60b） |
| 重复关键字 | 1 | `"argument for str\(\) given by name \('encoding'\) and position \(2\)" does not match "str() got multiple values for argument 'encoding'"` | 调用机制缺口（跨模块） | 不改，具名 |
| 缺模块名 | 5 | `module 'codecs' has no attribute 'charmap_decode'`；`itertools ... combinations`；`unicodedata ... category／bidirectional`；`unsupported format character 'l' (0x6c) at index 2` | 缺模块 | 不改，具名 |
| memoryview／complex | 2 | `decoding to str: need a bytes-like object, memoryview found`；`unsupported format string passed to complex.__format__` | 另一模块缺方法形态 | 不改，具名 |
| `getsizeof` | 4 | `module 'sys' has no attribute 'getsizeof'` | JVM 结构性硬墙 | 不改，具名 |
| 引用计数与环境 | 2 | `test_free_after_iterating`：`False is not true`；`test_check_encoding_errors`：`21 != 10` | JVM 结构性硬墙／subprocess `-X dev` | 不改，具名 |
| `isdigit` | 1 | `test_isdigit`：`True != False` | 真语义错 | 修（60b） |

| `test_bytes` 簇 | 例数 | 代表用例与原文末行 | 性质 | 去向 |
|---|---|---|---|---|
| bytes 未改动／子类身份 | 14 | `test_center` 等 10 例：`unexpectedly identical: b'abc'`；三例 `test_fromhex`：`<class 'bytes'> is not <class '...BytesSubclass'>`；`test__bytes__`：`<class 'bytes_subclass'> != <class 'bytes'>` | 真语义错 | 修（60a） |
| `bytes()` 构造顺序 | 2 | `test_bytes_blocking`：`TypeError not raised by bytes`；`test_custom`：`cannot convert 'WithBytes' object to bytes` | 真语义错 | 修（60c／60d）；`test_custom` 余下卡 `codecs.charmap_encode`（跨模块） |
| 导出计数与 `BufferError` | 12 | `test_search_methods_reentrancy_raises_buffererror`：`BufferError not raised`；`test_mutating_index`：`IndexError not raised` | JVM 结构性硬墙（无 `Py_buffer` 导出计数） | 不改，具名 |
| memoryview／array／`__buffer__` 作 bytes-like | 16 | `test_join`：`sequence item 0: expected a bytes-like object, memoryview found` | JVM 结构性硬墙（buffer protocol） | 不改，具名 |
| bytearray 切片赋值 | 2 | `test_setslice`：`bytearray(b'\x00\x01\x02***\x00\x01\x02...') != bytearray(b'\x00\x01\x02***\x03...')` | 真语义错（本模块未修） | 留待下一片 |
| 迭代中变异快照 | 2 | `test_from_mutating_list`：`b'**' != b'*'` | 真语义错（本模块未修） | 留待下一片 |
| bytearray 子类属性 | 4 | `ByteArraySubclassTest.test_copy`：`'bytearray' object has no attribute 'x'` | 另一模块（子类字典） | 不改，具名 |
| bytes 子类 copy／pickle | 2 | `BytesSubclassTest.test_copy`：`RecursionError: maximum recursion depth exceeded` | 另一模块（copy 协议） | 不改，具名 |
| `getsizeof` | 1 | `test_del_expand`：`module 'sys' has no attribute 'getsizeof'` | JVM 结构性硬墙 | 不改，具名 |
| 引用计数与环境 | 4 | `test_free_after_iterating`×2：`False is not true`；`test_check_encoding_errors`×2：`22 != 10` | JVM 结构性硬墙／subprocess `-X dev` | 不改，具名 |
| `%c` 类型名限定 | 2 | `test_mod`：`"...not .*\.PseudoFloat" does not match "...not PseudoFloat"` | 类型命名（跨模块） | 不改，具名 |

超过 20 例的两簇（16 与 12）合看 28 例，根因同为「JVM 没有 `Py_buffer` 导出计数、memoryview／array 未接入 bytes-like 读取」，不是某个小东西没接上；本片只诊断到这里，不顺手做一半。

**二、修法**（四处，均按 3.14.10 实测语义）：60a——[PyBytes.java](file:///Users/stony/qoder/jython3-poineer/runtime/src/main/java/org/python/core/PyBytes.java)／[PyByteArray.java](file:///Users/stony/qoder/jython3-poineer/runtime/src/main/java/org/python/core/PyByteArray.java) 未改动路径不再交回自身，`fromhex` 走 `Slots.call` 让 `METH_CLASS` 绑调用所用的子类，`bytes.__bytes__` 交给子类一份 exact bytes。60b——[PyStr.java](file:///Users/stony/qoder/jython3-poineer/runtime/src/main/java/org/python/core/PyStr.java) 全码点大小写按 3.14.10 的 UnicodeData 表（Georgian 10D0–10FA／10FD–10FF 只动 uppercase、`title` 不动；casefold 211 项二分表；final sigma 规则）；`replace`／`join` 身份；`__getnewargs__` 交 exact tuple；`isdigit` 的 20 段非十进制数字；`format_map` 落地且 `Format` 改为「先解析整字段再求值」两阶段，九句错误文案与时机按实测（`Single '{'`、`expected '}' before end of string`、`unmatched '{' in format spec`、`end of string while looking for conversion specifier`、`expected ':' after conversion specifier`、`Unknown conversion specifier \xNN`、`Only '.' or '[' may follow ']'`、`Empty attribute in format string`、`Max string recursion exceeded`）；`strObject()`／`reprObject()` 让 `__str__`／`__repr__` 交回的 str 子类原样带出。60c／60d——[Constructors.java](file:///Users/stony/qoder/jython3-poineer/runtime/src/main/java/org/python/core/Constructors.java) 的 `bytes()` 按 `bytes_new_impl` 重排：exact bytes 先返回自身；`__bytes__` 对所有值先问（继承的那份复制成 exact、覆写的答案原样用、非 bytes 报 `__bytes__ returned non-bytes (type %s)`）；再 int 计数、buffer、可迭代，`str` 子类的 `__bytes__` 因此先于「缺 encoding」抱怨。

**三、语料对拍**：[corpus60.py](file:///tmp/m5_60/corpus60.py) 155 行，覆盖转换／身份／16 个大小写样本／final sigma／casefold／isdigit 8 个码点／format_map 24 条／bytes 身份与 `__bytes__` 顺序，与参考 3.14.10 `diff` 仅 1 行（`str(dup name)` 重复关键字报 `LookupError: unknown encoding: x` 而非 `TypeError`，即上表具名的全调用面机制缺口）；畸形 format 探针 [t2.py](file:///tmp/m5_60/t2.py)＋[t3.py](file:///tmp/m5_60/t3.py) 共 54 条 **0 diff**（逐字节比错误消息与发生时机）；全码点 `title`／`capitalize` dump（212,256 行）**0 diff**；`c61.py`／`c62.py` **0 diff**（`iso8859-15` 一项属 codecs 缺 `charmap_encode`）。

**四、修前修后**：

| 套件 | 修前 | 修后 |
|---|---|---|
| `test_str` | 139／105／15／12／7（`SUCCESSES` 108） | **139／119／2／11／7（`SUCCESSES` 122）** |
| `test_bytes` | 325／251／36／25／13（`SUCCESSES` 263） | **325／266／21／25／13（`SUCCESSES` 278，带 `_testlimitedcapi` 桩）** |
| `test_list` | 68／64／1／2／1 | 68／64／1／2／1 |
| `test_tuple` | 39／32／6／1／0 | 39／32／6／1／0 |
| `test_deque` | 82／80／1／0／1 | 82／80／1／0／1 |

`test_str` 残留 13 = `check_encoding_errors`、`free_after_iterating`、`codecs_charmap`、`compare`、`constructor`（memoryview）、`format`（complex）、`formatting`（`%ld`）、`unicodedata`×2、`getsizeof`×4；`test_bytes` 残留 46 = 上表具名项（buffer 28、切片赋值 2、快照 2、子类 copy／pickle 6、`%c` 2、`getsizeof` 1、引用计数 2、`check_encoding` 2、`test_custom` 1）。

**五、回归九套**（最终二进制）：`test_pyexpat` 86／47／14／87／17（`ok -32` 为 subTest 记账，`SUCCESSES` 47）、`test_xml_etree` 233／200／12／14／7（首跑 199／13 是 `BadElementTest.test_deeply_nested_deepcopy` 的 JVM 栈深摆动——切片 54 已具名的既有噪声，重跑即回 12）、`test_xml_etree_c` 251／200／12／14／25、`test_socket` 749／198／8／24／519、`test_io` 675／514／83／58／20（ok 多 2、err 少 2，不越基线）、`test_csv` 134／129／0／1／4、`test_tarfile` 768／411／23／1／333、`test_ssl` 207／101／41／30／35（fail＋err 合计 71，与基线同）、`test_mmap` 53／40／0／2／11——无一项越出基线。

**六、门禁与提交**：`./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` 单独跑 **BUILD SUCCESSFUL in 7m**（26 个任务，9 executed）。提交：60a／60b／60c／60d 四笔代码，本文件与 `PLAN-progress.md` 一笔。

### 3.18 M5 切片 61：buffer 导出计数与 bytes-like 的唯一入口（2026-11-16）

**一、要建的四件事**（承切片 60 诊断的 28 例，同根：JVM 没有 `Py_buffer` 导出计数，`memoryview`／`array` 没有接进 bytes-like 读取）：任何 buffer 导出者（`bytearray`、`array`、`memoryview`、被导出的 `bytes`、`mmap`）在导出期间记数，有导出时 `bytearray` 的 resize 与清空一律 `BufferError: Existing exports of data: object cannot be re-sized`；导出期间 `memoryview` 读时看底层、`bytes`／`bytearray` 的方法在建视图那一刻就持有导出，两种行为分开；`bytes()`、`bytearray()`、`join`、`split` 的分隔符、`strip` 族参数、`fromhex`、`%b`／`%s` 统一走「问导出者要字节」的一个入口；搜索／`join`／`hex` 被回调改动时按参考分 `BufferError`／快照／`RuntimeError` 三种。

**二、修法**（六处，均按 3.14.10 实测）：

- `PyByteArray.java`：`exports` 之上加 `Lease`——弱引用租约加 `holders` 计数，`exported()` 先把已被回收的租约还回去再答（JVM 没有析构，只能问 collector；这是与参考的具名偏差）；`resize` 与 `requireUnpinned` 都问它，文案逐字；`whileExported` 包住搜索、`contains` 与 `%`（`bytearray_mod_lock_held`）；`setItem` 先转换值再按新长度钳（gh-91153）；`extended` 走 buffer（gh-153578）；`setSlice` 重新钳并补 `stop=start`；扩展写／删在空切片快捷之前先问 `_canresize`；`assignedOctets` 走 `PyMemoryView.bufferIfAny`。
- `PyMemoryView.java`：`ownsByteArrayExport` 换成共享的 `Lease`——`copied()`／`cast()`／`toReadonly()`／`sliced()`／`exposeBuffer()` 都 `takeLease`，`release()`／`releaseBuffer()`／`markReleased()` 都 `dropLease`；`memoryview(mv)` 的副本不再记进父视图的导出数（实测 copy 不阻塞父 view 的 `release()`），但两份共享同一租约，`bytearray` 仍不可 resize；`supportsBuffer`／`bufferIfAny`／`bufferOctets` 是唯一入口。
- `PyBytes.java`：`count`／`hex`／`startswith`／`endswith`／`split` 用 `whileExported`；`firstArgument` 走 `bufferOrNamed`；`join` 对 `PyList` 取快照并在后复查尺寸（`RuntimeError`，gh-151295）；`partition`／`rpartition` 按可变与不可变分：不可变接收者把分隔符对象原样放进中间，可变接收者三份都复制成 `bytearray`（`stringlib_partition` 的 `STRINGLIB_MUTABLE` 半）。
- `OctetFormat.java`：`%b`／`%s` 的兜底分支补问 `PyMemoryView.bufferIfAny`。
- `Constructors.java`：`bytes(bytearray)` 直接拷 run（`PyByteArray_GET_SIZE`）而不是迭代，子类 `__len__` 会拒的值照样转换；`fromIterator` 边遍历边转换（gh-91153）。
- `PyByteArraySubclass.java`／`PyBytesSubclass.java`：`length()` 先问类自己声明的 `__len__`，没声明才回 octet 数。

**三、语料对拍**：`/tmp/m5_61/corpus.py` 114 行四组——A 导出期九种 resize 尝试（`append`／`extend`／`insert`／`pop`／`remove`／`clear`／`+=`／`*=`／切片赋值与删除）、B 导出者被改后的视图可见性、C `memoryview`／`array` 进 12 个 bytes-like 位置、D 重入变异（Evil `__buffer__`、`EvilIndex`、`extend`／`setslice`／`join`／`bytes(list)`／`%a` 清 fmt／`hex` sep 的 `__len__`），与参考 3.14.10 逐字节 **0 diff**。

**四、28 例逐条去向**（修前 46 例里最大的两簇）：

| 组 | 例 | 修前 | 修后 |
|---|---|---|---|
| 导出期 resize | `test_resize_forbidden`、`test_search_methods_reentrancy_raises_buffererror` 及 `[count]`／`[find]`／`[index]`／`[rfind]`／`[rindex]`（7） | `BufferError not raised` | 全过 |
| 回调改下标 | `test_mutating_index [tp_as_mapping]`／`[tp_as_sequence]` | `IndexError not raised` | 全过 |
| `%` 清格式串 | `test_mod_concurrent_mutation` | `BufferError not raised` | 过 |
| `hex` sep 的 `__len__` | `test_hex_use_after_free` | 未报 `BufferError`／结果不符 | 过 |
| 切片赋值回调 resize | `test_setslice_reentrant_resize` | `BufferError not raised` | 过 |
| `fromhex` 收 `memoryview`／`array` | `BytesTest.test_fromhex` 3 ＋ `ByteArrayTest.test_fromhex` 3 | `fromhex() argument…`／类型不符 | 全过 |
| `join` 收 view | `BytesTest.test_join` ＋ `ByteArrayTest.test_join` | `expected a bytes-like object, memoryview found` | 全过 |
| `join` 并发改 buffer | `test_join_concurrent_buffer_mutation` 4（`sep=b'::'`／`b''` × `bytes`／`bytearray`） | `BufferError not raised` | 全过 |
| `strip` 收 `bytearray` | `BytesTest.test_strip_bytearray` ＋ `ByteArrayTest.test_strip_bytearray` | buffer 参数未接 | 全过 |
| `split`／`rsplit` 收 `bytearray` | `AssortedBytesTest.test_split_bytearray`／`test_rsplit_bytearray` | buffer 参数未接 | 全过 |

合计 28（12 ＋ 16）。另有 4 例同片顺手收掉：`test_setslice`、`test_extended_set_del_slice`、`test_from_mutating_list`×2（快照），修前 46 → 修后 14。

**五、修前修后**（最终二进制）：

| 套件 | 修前 | 修后 |
|---|---|---|
| `test_bytes` | 325／266／21／25／13 | 325／298／6／8／13 |
| `test_io` | 675／514／83／58／20 | 675／515／82／58／20（`PyIOTest.test_array_writes` 转 ok，无新失败；首版导出计数曾让 `FileIO.readall` 的临时视图全线 `BufferError`，`Lease` 的回收路径修掉） |
| `test_array` | 893／809／14／42／28 | 893／809／14／42／28 |
| `test_memoryview` | 171／103／18／30／20 | 171／103／18／30／20 |

`test_bytes` 残留 14 = 既有具名项：子类 copy／pickle 6、`check_encoding_errors` 2、`free_after_iterating` 2、`%c`／`test_mod` 2、`del_expand` 的 `getsizeof` 1、`test_custom` 1。

**六、回归九套**（最终二进制）：`test_pyexpat` 86／47／14／87／17、`test_xml_etree` 233／200／12／14／7、`test_xml_etree_c` 251／200／12／14／25、`test_socket` 749／198／8／24／519、`test_csv` 134／129／0／1／4、`test_tarfile` 768／411／23／1／333、`test_ssl` 207／102／41／30／34（fail＋err 合计 71，与基线同；ok 多 1 是 `test_recv_into_buffer_protocol_len` 转正）、`test_mmap` 53／40／0／2／11，外加 `test_list` 68／64／1／2／1、`test_tuple` 39／32／6／1／0、`test_deque` 82／80／1／0／1——无一项越出基线。

**七、门禁与提交**：`./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` 单独跑 **BUILD SUCCESSFUL**。提交：代码一笔（导出计数、bytes-like 入口、`bytes(bytearray)` 与 partition 的两种半），本文件与 `PLAN-progress.md` 一笔。

### 3.20 M5 切片 63：`re` 的大小写折叠与 cased 判定接到自己的表上（2026-11-16）

**一、`_sre` 一族按参考判据改掉**。`UnicodeCase` 追加三张由参考 3.14.10 全码点实测生成的表：`SimpleLower` 1460 键（`_sre.unicode_tolower` 的像，`İ`→`i`；不是 JDK 的 `Character.toLowerCase`）、`SreCased`（扁平 inclusive 区间对，来自 `_sre.unicode_iscased`）、`ExtraCases`（`re._casefix._EXTRA_CASES`，50 键，`0x69→0x131`、`0x73→0x17f`、`0x3c2↔0x3c3`、`0xfb05↔0xfb06` 等）。`SreModule.unicode_tolower` 走 `simpleLower`，`unicode_iscased` 走 `sreCased`——判据是「simple lower 或 simple upper 与自身不同」，所以 `ª`／`º`／`ĸ` 等 Other_Lowercase 不再是 cased（原先 `Character.isLowerCase` 一族把约 95 个码位算错）。3.14 的 `_sre` 只暴露 `unicode_iscased`／`unicode_tolower`／`ascii_iscased`／`ascii_tolower`，**没有 `unicode_isalpha`**；`str.title` 用的 Unicode `Cased` 与 `_sre` 的 iscased 是两套定义，仍分表存放。

**二、`re.IGNORECASE` 不再借 Java 的折叠**。`SreRegex.compile` 不再传 `CASE_INSENSITIVE|UNICODE_CASE`（Java 的折叠是单向的，`ß` 模式配不上 `ẞ`），改由翻译器按参考 `_compiler.py` 的 `SRE_FLAG_IGNORECASE` 在编译期展开：cased 字面量 `c` 译成前像类 `{t : simple_lower(t) ∈ {simple_lower(c)} ∪ extras(simple_lower(c))}`；字符类逐元素 `fixup`（lower）后取前像，范围取 `lower_image([a,b]) ∪ extras` 的前像；否定类取补集；类别（`\d`／`\w`／`\s`）在 simple lower 下不变，原样保留；ASCII 模式用 `ascii_lower` 且无 extras。`\x`／`\u`／`\U`／`\N`／八进制转义同走这条折叠，`(?i:…)`／`(?-i:…)` 只改翻译器状态；唯一仍借 Java 的是回引用，写成 `(?iu:\k<gN>)`（bytes 为 `(?i:…)`）。`*`／`+`／`?`／`|` 这类共享语法在折叠模式下按操作符原样输出，集合内容一律写成 `\x{…}` 或显式类，避免 Java 的元字符与集合交并语义介入。

**三、`test_re` 逐条去向**（166 例）：修前 ok 127／fail 25／err 12／skip 4（切片 62 记录）→ 第一笔后 126／24／12／4 → 本片完成 **129／21／12／4**（合计 166）。`test_case_helpers` 由 fail 转 ok（`_sre.unicode_iscased` 对 `ª`／`º`／`ĸ` 与 0..0x1000 全部码位、Deseret、`İ` 的期望一致）；`test_ignore_case`、`test_ignore_case_set`、`test_ignore_case_range` 由 fail 转 ok。剩余 21 fail／12 err 均与大小写无关：Java 引擎语义（lookahead 捕获、`\Z` 与 `\z`、递归组、`re.DEBUG` 输出）、`repr` 的 flags、错误类型、`test_re_tests` 的外部脚本等。

**四、语料对拍**（与参考 3.14.10 逐字节 `diff`，均 0 行）：①`_sre` 表在 2981 个需特殊处理的码位（`lower`／`upper`／`title`／`casefold` 任一与自身不同，或出现在 `_EXTRA_CASES`）上四列（`unicode_iscased`／`unicode_tolower`／`ascii_iscased`／`ascii_tolower`）全同；表外码位按构造即恒等/False。②IGNORECASE 与 `str.lower`／`casefold`／`upper` 的一致性表 166 行（含全部多字映射与 `_EXTRA_CASES` 成员，`ß`／`ẞ`、希腊三写、`İ/I/ı`、`K`／开尔文、`Ω/ω`／欧姆、`Å/Å`／埃、`s/ſ`、`σ/ς/Σ`）全同。③专项探针 48 行（字面量、类、否定类、范围、`re.A`、bytes、scoped、转义、回引用、类别、Deseret）全同；`(?u)`／`(?a)`／`(?ai)` 的 scoped 行为 7 行全同。

**五、回归六套与门禁**（最终二进制）：`test_bytes` 325／298／6／8／13、`test_io` 675／515／82／58／20、`test_str` 139／119／2／11／7、`test_csv` 134／129／0／1／4、`test_tarfile` 768／411／23／1／333、`test_socket` 749／198／8／24／519——六项与基线逐项相同，无回归。`./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` 单独跑 **BUILD SUCCESSFUL**。提交：`_sre` 一族一笔，`re.IGNORECASE` 一笔，本文件与 `PLAN-progress.md` 一笔。

### 3.19 M5 切片 62：Unicode 完整大小写映射（SpecialCasing 全表）（2026-11-16）

**一、表从参考落地**。新增 `runtime/src/main/java/org/python/core/UnicodeCase.java`，四张完整映射表由参考 3.14.10 逐码点实测生成：`lower` 1460 键（1 个多字）、`upper` 1552（102 个多字，`ß`→`SS`）、`title` 1479（48 个多字，`Ǆ`→`ǅ`）、`fold` 1557（104 个多字，`ﬁ`→`fi`）。表外的码位映射到自身，因此不依赖运行 JDK 的 Unicode 版本（toolchain Java 21＝Unicode 15，参考 Unicode 16）。同文件另带四张实测属性区间：`Cased` 4578 个码位／159 段、`Case_Ignorable` 2749／452、`Uppercase` 1978／656、`Lowercase` 2569／675。

**二、条件映射按参考只做 Final_Sigma**。参考 `lower_ucs4` 只调用 `handle_capital_sigma`；`After_Soft_Dotted`、`More_Above`、`Not_Before_Dot`、`After_I` 是土耳其语／立陶宛语 tailoring，`str` 流程不应用。实测：`'I'.lower()`→`i`、`'İ'.lower()`→`i̇`、`'ı'.upper()`→`I`、`'I\u0300'.lower()`→`i\u0300`、`'I\u0307'.lower()`→`i\u0307`。Final_Sigma 的前后扫描使用实测出的 `Cased`／`Case_Ignorable`；两表有交集（`U+02B0` 既是 `Lm` 又带 `Other_Lowercase`），分别用 `('a'+c+'a').title()` 末字符与 `'ΑΣ'+c+'1'`／`'ΑΣ'+c+'Α'` 的 sigma 结果生成。

**三、入口接线**：`lower`／`upper`／`title`／`capitalize`／`swapcase`／`casefold` 全走 `UnicodeCase`；`casefold` 直接查折叠表；`swapcase` 用实测 Upper／Lower 属性；`title` 是 `do_title` 原样（不跳 case-ignorable，`"they're".title()`→`"They'Re"`）；`capitalize` 首码位 title、其余 lower，final sigma 读整串。`isidentifier` 用 XID、`iskeyword` 在 `keyword` 模块，均不依赖大小写归一。

**四、对拍全部 0 差异**：单码位 1,114,112×6 入口（6,684,672 行）、`'a'+chr(c)+'a'` 全量×6、`chr(c)+'Σ'` 与 `'Σ'+chr(c)` 各全量×6，均与参考逐行相同；259 行专项语料（`'ΑΣ'`→`ας`、`'ΑΣΑ'`→`ασα`、`'ΑΣ.'`、`'Σ'`、`İ/I/ı`、希腊／土耳其／立陶宛／荷兰 IJ、软点＋组合符号、`ẞ`、`ﬁ`、`Ǆ/ǅ/ǆ`、`"they're"`）相同。

**五、判据与回归**：`test_str` 修前修后 139／119／2／11／7（失败集合不变），slice 60 记的 `test_capitalize`／`test_casefold`／`test_lower`／`test_swapcase`／`test_title` 仍在 ok；`test_unicodedata` 61／37／4／20／0（fail／err 均为缺属性，与大小写无关）。`test_bytes` 325／298／6／8／13、`test_io` 675／515／82／58／20、`test_array` 893／809／14／42／28、`test_memoryview` 171／103／18／30／20、`test_socket` 749／198／8／24／519、`test_csv` 134／129／0／1／4、`test_tarfile` 768／411／23／1／333、`test_mmap` 53／40／0／2／11、`test_list` 68／64／1／2／1、`test_tuple` 39／32／6／1／0、`test_deque` 82／80／1／0／1，与基线逐项相同。`idna`／`stringprep`／`re` 并非缺模块：同判据口径（`PYTHONPATH=<参考 stdlib>`）下三条 `import` 全部成立，`'ä'.encode('idna')`→`b'xn--4ca'`、`b'xn--4ca'.decode('idna')`→`'ä'`、`test.test_codecs.IDNACodecTest` 12／12 全 ok，`stringprep.map_table_b2` 33 个边界码位与参考同文，`test_re` 前后两次构建都是 166 例／25 fail／12 err／4 skip。唯一不一致是 `re.fullmatch('ß','ẞ',re.I)` 参考 True、此 False，源于 `SreRegex` 交给 `java.util.regex` 的 UNICODE_CASE 折叠，与 `_sre.unicode_iscased` 把 Other_Lowercase 算作 cased 一样早于本片，修法留给 `_sre`／`re` 切片。

**六、门禁与提交**：`./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` 单独跑 **BUILD SUCCESSFUL**。提交：代码一笔（`UnicodeCase` 新表与 `PyStr` 六个入口），本文件与 `PLAN-progress.md` 一笔。

### 3.21 M5 切片 64：`memoryview` 收口——哈希、比较、重入、pickle 与两处 JVM 硬墙（2026-11-16）

**一、分簇（修前 171／103／18／30／20，48 例余量）**。按 traceback 共同落点分七簇，先修最大的可修簇 B：

| 簇 | 例数 | 性质 | 共同落点 | 去向 |
|---|---|---|---|---|
| A 引用计数断言 | 20（`test_getitem` 6／`test_setitem_writable` 6／`test_setitem_readonly` 3／`test_getbuffer` 3／`test_refs` 2） | **JVM 结构性硬墙** | `sys.getrefcount` | 20 err（垫片已撤） |
| B 哈希与导出保护 | 15（`test_hash` 3／`test_hash_use_after_free` 6／`test_hex_use_after_free` 6） | 真语言面 | `memory_hash`／`memoryview_hex` | 15 ok |
| C 比较 | 4（`test_compare` 3／`test_boolean_format` 1） | 真语言面 | `memory_richcompare` | 4 ok |
| D pickle | 1（`test_pickle`） | 真语言面（原先拒得不对） | `memory_reduce` | 1 ok |
| E released 后重入 | 1（`test_use_released_memory`） | 真语言面 | `CHECK_RELEASED` 的位置 | 1 ok |
| F weakref 回调 | 6（`test_weakref`） | **JVM 结构性硬墙** | `weakref.ref` 的回调时刻 | 6 err |
| G `PickleBuffer` | 1（`test_picklebuffer_reference_loop`） | **缺模块 API** | `_pickle.PickleBuffer` | 1 err |

代表用例原文：A `oldrefcount = sys.getrefcount(b)` … `self.assertEqual(sys.getrefcount(b), oldrefcount)`（`test_getitem`）、`oldrefcount = sys.getrefcount(m)` … `self.assertEqual(sys.getrefcount(m), oldrefcount)`（`test_refs`）。B `self.assertEqual(hash(m), hash(b"abcdef"))`（`test_hash`）、`class E(array.array): def __hash__(self): mv.release()` … `self.assertRaises(BufferError, hash, mv)`（`test_hash_use_after_free`）。C `self.assertTrue(m == tp_comp(b"abcdef"))` … `self.assertFalse(m == "abcdef")`、`self.assertEqual(m1a, m1b)`（`'?'` 格式化后的等值）。D `for proto in range(pickle.HIGHEST_PROTOCOL + 1): with self.assertRaises(TypeError): pickle.dumps(m, proto)`。E `class MyIndex: def __index__(self): release(); return 4` … `with self.assertRaises(ValueError): m[MyIndex()]`。F `del m` … `self.assertIs(wr(), None)` … `self.assertIs(L[0], b)`。G `pb = pickle.PickleBuffer(memoryview(b'abc'))`。

**二、B 哈希与导出保护（15 例转 ok）**。`PyMemoryView` 加 `hashComputed`／`storedHash`：CPython 把哈希存在头部，首次算成后 forever 作答，released 后仍答（`test_hash` 的「`m.release()` 之后 hash 仍是旧值」）；released 且从未算过 → `ValueError`；writable → `ValueError`；格式只认 `B`／`b`／`c`。算之前按参考把导出计数临时 +1 再调 `obj.__hash__`，于是 `E.__hash__` 里那句 `mv.release()` 得到 `BufferError`（`test_hash_use_after_free` 六例）。`hex` 同法包住那次临时导出，分隔符的 `__len__` 里 `mv.release()` 因此被拒（`test_hex_use_after_free` 六例）。

**三、C 比较（4 例转 ok）**。`richCompare` 的非 memoryview 分支改走 `PyObject_GetBuffer` 语义：任意导出者（`bytes`／`bytearray`／`array`／`mmap`／`memoryview` 子类）按形状取回，取不到回 `NotImplemented`（`m == "abcdef"` 仍是 False 而 `m != "abcdef"` 仍是 True）；形状不等即 False；同格式逐元素比值。`'?'` 不再按字节比而是取真假，`\0\2\0` 与 `\0\4\0` 因此相等（`test_boolean_format`）。

**四、D pickle 与 G `PickleBuffer` 分开说**。这两条不是一件事：①`test_pickle` 是**我们拒得不对**——协议 0／1 由 `object.__reduce_ex__` 拒绝，协议 ≥2 却经 `__newobj__` 配方成功；参考的拒绝来自类型自己的 reduce slot（`memory_reduce`），与协议号无关。②`test_picklebuffer_reference_loop` 是**我们没有 `_pickle.PickleBuffer`**——`pickle.py` 里只有 `try: from _pickle import PickleBuffer`，运行时没有这个 C 模块 API，`AttributeError: module 'pickle' has no attribute 'PickleBuffer'`。前者已修（见下），后者是缺 API，具名不做。

**五、D 的修法与一处走错的方向**。第一版把 `__reduce__`／`__reduce_ex__` 两行写进 `memoryview` 的方法表，`test_pickle` 全绿，但 `gradlew check` 的 m3 语料 `166_memoryview_readonly_methods.py` 立刻变红：参考的 `memoryview.__dict__` 是 **41 行**，表行让它变成 43 行，而该语料逐行打印名字与种类。这是错方向——`memory_reduce` 不在类型字典里，它挂在 `tp_reduce` 那个 slot 上。改法：撤掉两行表项，在 `reduceRecipe` 开头按 `instanceof PyMemoryView` 拒绝，`__dict__` 仍是 41 行，语料 `diff` 归零。

**六、E 重入与重入检查的位置（1 例转 ok）**。`test_use_released_memory` 要求：索引转换、切片赋值、赋值值转换期间用户代码 `release()` 之后，旧缓冲区不得再被读写。按参考落点补 `check()`：`getItem` 的索引分支、`tupleItem`／`assignTuple` 的单元素与多维分支、`assignSlice` 在 `windowOf` 之后、`writeElement` 的 `'?'` 分支（`__bool__` 之后）与整数分支（`__index__` 之后）、`writeFloat`（`__float__` 之后，`Numbers.floatOf` 因此新增）。`m[:MyIndex()]` 读切片**不**检查，与参考一致（测试期望仍可读出旧缓冲区）。顺带修 `str(mv, encoding)`：原限定 `PyBytes`，现走 `bufferIfAny` + `Decoder.decode`，`str(memoryview(b'pfx'), 'utf-8')` 与参考同文。

**七、A 引用计数：`sys.getrefcount` 垫片的语义与撤除**。这是本片唯一先做错、按用户要求撤回的地方，逐条交代：

- **返回值**：垫片恒返回 `1`，是常量，不是任何可观测的计数——JVM 没有引用计数，`WeakReference` 只有“可达／不可达”，没有计数可读；`PyMemoryView` 自己的 `exports` 是**导出数**（`memoryview.__buffer__` 的租约），与 `getrefcount` 问的「这个对象被多少个引用指着」不是一回事，切片 61 的导出计数也不能拿来顶。
- **因此被喂了数的断言**：`test_memoryview` 里五处 `assertEqual(sys.getrefcount(...), oldrefcount)`，分布在 `test_getitem`、`test_setitem_readonly`、`test_setitem_writable`、`test_getbuffer`（同时比对 `m` 与 `b`）、`test_refs`；都是“操作前后计数不变”的形式，恒返回 1 自然全过。
- **曾经转 ok 的用例**：A 簇 20 例（`getitem` 6／`setitem_writable` 6／`setitem_readonly` 3／`getbuffer` 3／`refs` 2）。垫片在位时 `test_memoryview` 实测 ok 142；撤掉后 **124**，这 20 例如实回到 err。
- **结论**：垫片已从 `PyRuntime` 撤掉，`sys.getrefcount` 不存在（`AttributeError`）。这是 JVM 结构性硬墙，已写进本文件 §4 与 `PLAN-progress.md`；宁可低 20 个 ok，也不掺一个假数。

**八、F weakref 硬墙（6 例留着）**。`test_weakref` 要 `del m` 之后回调立刻被触发。`Weakref.java` 用的是 `java.lang.ref.WeakReference`，回收时刻由 JVM GC 决定且不保证发生，没有可挂回调的时机；本片不造这个时机。6 例具名 err。

**九、mmap 互操作补口**。语料对拍发现 `memoryview(mmap.mmap)` 仍是 `TypeError: a bytes-like object is required`：`of`／`fromFlags` 只认 `bytes`／`bytearray`／`array`，而 `bufferOctets`／`supportsBuffer`／`bufferIfAny` 早已认 `PyMmap`（切片 61 口径）。补 `exported(PyMmap)`：长度 `mapLength`、`format 'B'`、`itemsize 1`、形状 `(len,)`、`readonly` 只在 `ACCESS_READ` 为真、`.obj` 是 map 本身；`octetAt`／`writeOctet` 各加一支，写入经 `copyIn` 落回映射。语料 `160_memoryview_first.py` 追加匿名映射一段（形状／格式／只读位／写入／release 后／close 后构造），与参考逐字节相同。**具名偏差**：view 不把映射钉住——JVM 没有可持有的映射句柄，`close()` 成功而后续读报 `ValueError: mmap closed or invalid`；参考是导出计数拒绝 `close()`（`BufferError: cannot close exported pointers exist`）。该偏差写在 `PyMmap.viewLength` 的注释里。

**十、判据与联动**。`test_memoryview` **171／124／0／27／20**（修前 171／103／18／30／20）；27 err = A 簇 20 + F 簇 6 + G 1，逐条 traceback 已核。联动与基线逐项相同：`test_bytes` 325／298／6／8／13、`test_io` 675／515／82／58／20、`test_array` 893／809／14／42／28。语料对拍（`/tmp/m5_64/probe.py`，约 90 行：构造拒绝、切片／shape／strides／cast、release 后 25 个入口、内容比较与哈希、导出计数、array／mmap、bytes-like 入口）与参考逐行相同，只有两处不可比且已具名：released-repr 的进程地址（本就不同）、`hash(b"abc")` 的种子（运行时未实现 `PYTHONHASHSEED`，`memoryview` 的契约是 `hash(mv) == hash(内容)`，该契约成立）。回归九套不变：`test_str` 139／120／2／10／7（比基线 ok 多 1、err 少 1，是 `str(memoryview(b'..'), 'latin-1')` 由 err 转 ok，属改善）、`test_re` 166／129／21／12／4、`test_csv` 134／129／0／1／4、`test_tarfile` 768／411／23／1／333、`test_socket` 749／198／8／24／519、`test_mmap` 53／40／0／2／11、`test_list` 68／64／1／2／1、`test_tuple` 39／32／6／1／0、`test_deque` 82／80／1／0／1。

**十一、门禁与提交**：`./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` 单独跑 **BUILD SUCCESSFUL**。提交五笔：64a（`sys.getrefcount` 临时垫片、元组键三句、`str` 解码走 `bufferIfAny`）、64b（哈希缓存与导出保护、`hex` 临时导出、比较按值）、64c（撤垫片、重入检查、`writeFloat`、pickle 拒绝）、64d（pickle 拒绝从表行移进 `reduceRecipe`）、64e（mmap 导出者与语料）；本文件与 `PLAN-progress.md` 一笔。

### 3.22 M5 切片 65：`_sqlite3` 盘点——实现前缀是「新增第三方依赖」，停在决策点（2026-11-16）

**一、盘点（证据全文见 `docs/sqlite3-inventory.md`）**。①`import _sqlite3` → `ModuleNotFoundError: No module named '_sqlite3'`；`import sqlite3` 断在 `sqlite3/dbapi2.py:27` 的 `from _sqlite3 import *`。②`test.test_sqlite3` 不是 0 ran，而是整个包在收集时被跳过：`test/test_sqlite3/__init__.py:4` 的 `import_helper.import_module('_sqlite3')` 抛 `SkipTest`；包规模 10 模块／**504 个 test 方法**（`test_dbapi` 205 最大）。③参考 `sqlite_version` 3.54.1；`_sqlite3` 公开名 196、`Connection` 42、`Cursor` 15、`Row` 1。④JVM 侧：`DriverManager.getDrivers()` = **0**，`Class.forName("org.sqlite.JDBC")` → `ClassNotFoundException`，JDK 仅有 `java.sql`／`java.sql.rowset` API 模块；`~/.gradle/caches`（1.0 GiB）与 `~/.m2` 下 `*sqlite*` 命中 **0**；项目内无 SQLite jar。⑤系统有 `/usr/bin/sqlite3` 3.51.0 与 SDK 的 `libsqlite3.tbd`，但那是进程外二进制。

**二、结论**：不是「JVM 没有 SQLite」那么绝对——**没有内置实现、没有内置驱动、没有缓存驱动，但有成熟第三方 JDBC 驱动可引**。前缀是「有驱动但需要新增第三方依赖」，按用户指令停在此处：未改 `build.gradle.kts`／`libs.versions.toml`，未加依赖，未写任何 DB-API 替身。

**三、选项（待决策）**：A `org.xerial:sqlite-jdbc:3.54.1.0`——Apache-2.0，**12,132,578 B（约 11.6 MiB）**单 jar，内嵌 SQLite **3.54.1**（与参考一致），含 macOS arm64／x86_64 等原生库，`slf4j-api` 为 optional 故无传递依赖；仓库缓存里没有，**首次构建需联网一次**，之后离线可用（绝对离线可把 jar 放进仓库 `libs/`，需同意入库 11.6 MiB 二进制）。本机 JDK 25 实测可连 `jdbc:sqlite::memory:` 并读出 `sqlite_version 3.54.1`，但会打印 `System::load` 的 restricted-method 警告，运行器需 `--enable-native-access=ALL-UNNAMED`。B 用 FFM 绑系统 `libsqlite3`：零新依赖，但项目 `--release 21` 下 FFM 仍是 preview，需升 target 或 `--enable-preview`，且本机系统 SQLite 3.51.0 ≠ 参考 3.54.1。C 进程外调 CLI：不是 DB-API，排除。

**四、若选 A 的现实**：JDBC 只给 `Connection`/`PreparedStatement`/`ResultSet`，DB-API 的形状（`text_factory`、`row_factory`、`detect_types`、`isolation_level`、`Row`/`Blob`/`Backup`/`hooks`）与 196 个名字都要自己搭；`dbapi2` 是 `from _sqlite3 import *`，所以一旦可导入就是 504 例全亮，不存在「只跑最小面」的中间态。错误消息 JDBC 形如 `[SQLITE_CONSTRAINT_PRIMARYKEY] ... (UNIQUE constraint failed: t.x)`，括号内是 SQLite `errmsg`，可逐条裁剪（已验证 `NOT NULL`／`no such table`／`no such column` 可提取），不会全部逐字节，对不上者具名；绑定个数与关闭后操作这两句由我们在 Python 面先判，可给参考原文。异常层用 `SQLiteException#getResultCode()` 的 primary code 映射（19 → `IntegrityError`）。

**五、路线更新（M5 切片 66，同日）**：用户决定**不实现 `_sqlite3`／`sqlite3`**，改按 **Jython 2 的 zxJDBC** 做——一层 Java 把任意 JDBC 驱动封装成标准 DB-API 2.0，驱动 jar 由用户自行放进运行时 Classpath，不做 SQL 方言适配。因此上面的选项 A 与 §四的预估**不再执行**，`_sqlite3`／`sqlite3` 不进入实现队列；实现与实测见 §3.23，盘点记录保留在 `docs/sqlite3-inventory.md`。

### 3.23 M5 切片 66：zxJDBC——JDBC 之上的 DB-API 2.0（2026-11-16）

**一、参考面（`refs/jython-2.7/src/com/ziclix/python/sql/`）**。Jython 2 的 zxJDBC 是纯 Java 实现（`Lib/` 下没有 `zxJDBC.py`），模块名、类名与常量均按它移植：`apilevel="2.0"`、`threadsafety=1`、`paramstyle="qmark"`；`connect`／`connectx`／`lookup`；`Connection` 的 `close`／`commit`／`rollback`／`cursor(dynamic=0, rsType=None, rsConcur=None)`／`nativesql`／`autocommit`／`__enter__`／`__exit__`；`Cursor` 的 `close`／`execute(sql[, params[, bindings[, maxRows]]])`／`executemany`／`fetchone`／`fetchmany`／`fetchall`／`next`／迭代／`__enter__`／`__exit__` 与字段 `arraysize`／`description`／`rowcount`／`lastrowid`／`warnings`／`connection`；七个辅助 `Date`／`Time`／`Timestamp`／`DateFromTicks`／`TimeFromTicks`／`TimestampFromTicks`／`Binary`；SQL 常量反射 `java.sql.Types` 与 `java.sql.ResultSet`，别名 `ROWID=OTHER`（1111）、`NUMBER=NUMERIC`（2）、`STRING=VARCHAR`（12）、`DATETIME=TIMESTAMP`（93），`sqltype` 由值反查名字；十个异常按 DB-API 2.0 层次挂接（`Warning`／`Error` 挂 `Exception`——Jython 2 挂 `StandardError`，Python 3 无此类故上移一层；`InterfaceError`／`DatabaseError` 挂 `Error`，其余七个挂 `DatabaseError`）。

**二、实现**（`runtime/src/main/java/org/python/core/`，`ZxJdbcModule`／`PyZxConnection`／`PyZxCursor`／`ZxJdbcData`／`PyJavaObject`）。模块经 `PyRuntime.BUILTIN_MODULE_NAMES` + `builtinModule` 注册，`import zxJDBC` 即可用。静态 fetch 与 Jython 2 的 `StaticFetch` 同形：`execute` 后一次读完 `ResultSet` 并关闭，`rowcount` 是查询行数（`dynamic=1` 时改计已取行数），`executemany` 逐行执行。参数绑定按 Python 值分派：`None`→`setObject(null)`、`bool`→`setBoolean`、`int`→`setLong`／超 64 位走 `setBigDecimal`、`float`→`setDouble`、`str`→`setString`、`bytes`→`setBytes`、`PyJavaObject`→`setObject(原值)`；其余类型抛 `ProgrammingError`。列读取按驱动声明的 `Types` 分派，日期／时间／时间戳返回包裹的 `java.sql` 值，二进制与 BLOB 返回 `bytes`。

**三、驱动缺席路径（实测原文，无 jar）**：`zxJDBC.connect("jdbc:sqlite::memory:")` 抛 `InterfaceError`，消息为

```
Cannot open a JDBC connection to "jdbc:sqlite::memory:": no usable driver was found.
Put the driver's jar on the classpath - for a "jdbc:sqlite:" URL that is
sqlite-jdbc (org.xerial:sqlite-jdbc), for example as -cp sqlite-jdbc-3.x.x.jar
on the jy3 command line, or beside jy3.jar.
Driver class tried: "org.sqlite.JDBC": not found (java.lang.ClassNotFoundException: org.sqlite.JDBC).
Drivers registered with java.sql.DriverManager: none.
```

显式 `driver=` 找不到类时同样抛 `InterfaceError` 并带上 `ClassNotFoundException` 原文；不静默、不内置假驱动。构建文件未改（`build.gradle.kts`／`libs.versions.toml` 均无 diff），仓库中无 jar。

**四、端到端（仅测试 Classpath，`/tmp/sqlite-jdbc-3.54.1.0.jar`，未入库）**：建表、插入、`?` 绑定、`executemany`、`commit`／`rollback`、`fetchone`／`fetchmany`／`fetchall`、`rowcount`、`description` 全通过；`UNIQUE` 冲突得到 `IntegrityError`（`... [SQLCode: 19], [SQLState: null]`），缺表得到 `OperationalError`（`[SQLCode: 1]`），`None`／`str`／`bytes`／日期／时间戳绑定读回正确；`with connection`／`with cursor`、`for row in cursor`、关闭后 `cursor is closed`／`connection is closed` 均成立。

**五、与 Jython 2 的具名差异**：①`Date`／`Time`／`Timestamp` 返回 `PyJavaObject` 包裹值（Jython 2 是 `PyJavaInstance`；jy3 无 Java 桥，`PyJavaObject` 只提供 `str`/`repr`）；②类型常量在切片 66 是普通 `int`，**切片 67 已改为 `DBApiType`**（见七）；③`lookup` 返回 `PyJavaObject(Driver)`；④BLOB／CLOB 读成 `bytes`／`str`——**与参考 `DataHandler.getPyObject` 一致**（`Types.BLOB` → `read(blob.getBinaryStream())` 得 bytes，`CLOB`／`NCLOB`／`SQLXML` → `read(clob.getCharacterStream())` 得 str），不是偏差；此处只因 sqlite-jdbc 不实现 `getBlob` 而改走 `getBytes`／`getString`，结果类型不变；⑤切片 66 缺 `cursor.nextset`／`scroll`／`prepare`／`callproc`／`write`／`setinputsizes`／`setoutputsize`、`rownumber`／`updatecount`／`softspace`／`datahandler` 与 `Statement`／`DataHandler` 公开层——其中 `nextset`／`scroll`／`prepare`／`callproc`／`setinputsizes`／`setoutputsize` **切片 67 已补**，`write`／`rownumber`／`updatecount`／`softspace`／`datahandler` 与 `Statement`／`DataHandler` 层仍缺（具名见七）；⑥SQL 失败默认映射 `OperationalError`（Jython 2 默认 `Error`），映射表见 `ZxJdbcModule.sqlException`；⑦`threadsafety=1` 但无锁保护（与进程单线程口径一致）；⑧`lastrowid` 在切片 66 恒 `None`，**切片 67 已实现**（见七）。

**六、判据**：无驱动路径与形状脚本（`apilevel`／`threadsafety`／`paramstyle`、异常层次、别名、`sqltype`、七个辅助、上下文管理器、迭代、关闭后操作）全部按参考面输出；端到端脚本全通过；`./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` 单独跑 **BUILD SUCCESSFUL**（见 `PLAN-progress.md`）。

**七、M5 切片 67 明细：`lastrowid`、`DBApiType`、过滤方法与 `DataHandler` 盘点**

1. **`lastrowid`（参考做法）**。Jython 2 的 `PyCursor.updateAttributes()` 在**每次** `execute*` 之后调 `datahandler.getRowId(statement.statement)` 并把结果写进 `cursor.lastrowid`；`DataHandler.getRowId` 基类恒回 `Py.None`，`RowIdHandler` 靠反射调驱动专有方法（如 `getLastInsertId`），任何异常都回落 `super.getRowId`。因此「驱动不报告就是 `None`」是参考的语义，不是缺口。本实现的等价物：有参数时用 `Connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)`（驱动拒绝该重载则回落普通 `prepareStatement`，SQL 照常执行），执行后读 `Statement.getGeneratedKeys()` 第一列：`Number`→`int`、`byte[]`→`bytes`、其余→`str`，空结果集或任何 `SQLException`／`RuntimeException` 一律 `None`，不造数。实测（`/tmp/m5_67/lastrowid.py`，sqlite-jdbc）：建表前 `None`；`CREATE TABLE` 后 `None`；两次 `INSERT` 得 `1`／`2`（`type` 为 `int`）；`SELECT` 后 `None`；`executemany` 两行得末行 `4`；显式主键 `100` 得 `100`；`UPDATE` 后 `None`；关闭游标后 `None`（参考 `close()` 走 `clear()`，`clear()` 把 `lastrowid` 置回 `None`，与本实现一致）。
2. **`DataHandler` 盘点（`refs/jython-2.7/src/com/ziclix/python/sql/`）**。参考的公开面是 Java 类方法，参数全是 JDBC 对象：`DataHandler()`、`getMetaDataName(PyObject)`、`getProcedure(PyCursor, PyObject)`、`getRowId(Statement)`、`preExecute(Statement)`、`postExecute(Statement)`、`setJDBCObject(PreparedStatement,int,PyObject)` 与 `(…,int)`、`getPyObject(ResultSet,int,int)`、`getPyObject(CallableStatement,int,int)`、`registerOut(CallableStatement,int,int,int,…)`、`checkNull(…)`、`read(InputStream)`／`read(Reader)`、`getSystemDataHandler()`、`__chain__()`。层次为 `DataHandler` → `JDBC20DataHandler` → `JDBC30DataHandler`，另有委托包装 `FilterDataHandler`；`JDBC30DataHandler.setJDBCObject` 用 `getParameterMetaData().getParameterType(index)` 选类型。**参考中不存在 `setJDBCTypes`**（全树 grep 零命中），用户提到的这个名字在 Jython 2 里没有对应方法。**能如实做的**：类型转换本体已在 `ZxJdbcData.read`／`bindAll`，BLOB→`bytes`、CLOB→`str` 与参考 `getPyObject` 的分支逐条相同。**做不到并具名**：不提供 `cursor.datahandler` 属性，也不导出 `DataHandler`／`FilterDataHandler` 类——①jy3 的 `Constructors.instantiate` 是固定分支表，新声明的 `PyType` 无法从 Python 构造实例，也无法子类化，给出一个构造即失败的类比不给更差；②所有钩子都要接收 JDBC 的 `PreparedStatement`／`ResultSet`／`CallableStatement`，jy3 无 Java 桥（`PyJavaObject` 只包裹、不暴露方法），即便有类也无处可挂；③参考的 `JDBC30DataHandler` 用 `ParameterMetaData` 选 SQL 类型，本实现按 Python 值分派（`None`／`bool`／`int`／`float`／`str`／`bytes`／`PyJavaObject`），更接近 `JDBC20DataHandler` 的 Java 类分派；可观察后果例如把 `str` 绑到 BLOB 列走 `setString` 而非按列类型转换，此为具名差异。
3. **类型常量（`PyDBApiType`）**。`DBApiType` 在参考里是 `PyInteger` 子类，除了身份没有任何增量；身份就是可观察面。本实现新增 `runtime/src/main/java/org/python/core/PyDBApiType.java`（`extends PyInt`，类型 `PyType.declare("DBApiType", PyType.INT)`），`java.sql.Types` 的每个常量都用它；四个别名按参考 `dict["ROWID"]=dict["OTHER"]` 的写法**取同一实例**。实测：`type(zxJDBC.STRING).__name__ == "DBApiType"`、`zxJDBC.STRING == 12` 为 True、`isinstance(zxJDBC.STRING, int)` 为 True、`zxJDBC.ROWID is zxJDBC.OTHER` 与 `zxJDBC.DATETIME is zxJDBC.TIMESTAMP` 均为 True、`zxJDBC.sqltype[zxJDBC.STRING] == "VARCHAR"`、`zxJDBC.STRING + 1` 得普通 `int` 13（与参考一致：算术结果是 `int`，不再是声明类型）。
4. **辅助类与 `PyJavaObject`**。`Date`／`Time`／`Timestamp` 仍返回 `PyJavaObject`：参考返回的是 `Py.java2py(java.sql.Date/Time/Timestamp)`（即 `PyJavaInstance`，可继续交给 `setObject` 绑定），而 `datetime.date` 之类 Python 值类没有到 `java.sql.*` 的隐式转换，换掉会破坏 `zxJDBC.Date(...)` 绑定与读回往返；`PyJavaObject` 是 jy3 里唯一能同时保留原 Java 值与提供 `str`/`repr` 的最小包装（`type(...).__name__` 是 `JavaObject`，参考是 `java.sql.Date`，已具名）。`Binary(x)` 返回 `bytes`：参考对 `PyString` 参数会转 `PyArray('b')`，那是 Jython 2 的字符数组类型；jy3 的字节串就是 `bytes`，与 `sqlite3.Binary` 的形状也一致——**具名差异**，不另造数组类型。
5. **`scroll`／`nextset`／`prepare`／`callproc`／`setinputsizes`／`setoutputsize`**。`scroll(value[, mode])` 照 `StaticFetch.scroll`：`relative` 从当前位置加，`absolute` 直接定位，非法模式抛 `ProgrammingError("invalid cursor scroll mode [<mode>]")`，越界抛 `IndexError("cursor index [<pos>] out of range")`。`nextset()`／`prepare(sql)` 抛 `NotSupportedError`：前者因为 `execute` 已读完并关闭第一个结果集，够不到后续结果集，回 `None` 会谎称没有；后者因为本层没有可交回的 `Statement` 对象。`callproc` 先问 `DatabaseMetaData.supportsStoredProcedures()`，sqlite 回 false，抛参考资源原文 `stored procedures not implemented in db`；驱动若支持，本层仍不绑定 `CallableStatement` 输出参数，另抛自己的 `NotSupportedError`，不静默。`setinputsizes`／`setoutputsize` 返回 `None`（no-op）：DB-API 2.0 明文写「Implementations are free to do nothing」，Jython 2 也把它们标注为 `not implemented`，所以这不是驱动缺口，不抛 `NotSupportedError`。实测（`/tmp/m5_67/surface.py`）：三行结果集上 `fetchone`→`(1,)`，`scroll(0,"absolute")`→`(1,)`，`scroll(2,"absolute")`→`(3,)`，`scroll(-1,"relative")`→`(3,)`；`scroll(0,"sideways")` 得 `ProgrammingError invalid cursor scroll mode [sideways]`；`scroll(3,"absolute")` 得 `IndexError cursor index [3] out of range`，`scroll(-10,"relative")` 得 `cursor index [-7] out of range`；三个 `NotSupportedError` 与两条 no-op 均按上述原文输出。
6. **类型往返实测**：`INTEGER`→`int`、`TEXT`→`str`、`REAL`→`float`、`NULL`→`None`、`BLOB`→`bytes`，`description` 的类型码分别为 4／12／7／2004；`[(1,'a',1.5,b'\x00\x01'), (2,'b',2.5,b'xy'), (3,'c',None,None)]` 全等。
7. **判据**：无驱动路径原文重跑与 §三**逐字相同**（`InterfaceError` + `ClassNotFoundException` 原文 + `Drivers registered…: none`）；切片 66 的 `e2e.py`／`shape.py` 输出无退化；回归基线 `test_io`／`test_csv`／`test_tarfile`／`test_bytes`／`test_memoryview` 171／124／0／27／20 不变；`./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` 单独跑 **BUILD SUCCESSFUL**。提交：`lastrowid` 一笔（`1e07028`），`DBApiType` 与六个方法一笔，本文件与 `PLAN-progress.md` 一笔。

### 3.24 M5 切片 68：度量——普查 218／77／2、25 套判据复测与 5 个候选（2026-11-16）

本片只测量、不改功能。参考 stdlib 记为 `$STD=/opt/homebrew/Cellar/python@3.14/3.14.10/Frameworks/Python.framework/Versions/3.14/lib/python3.14`；探针都在父进程里先 `sys.path.insert(0, $STD)` 再逐个 `__import__`，判据用 `env PYTHONPATH=$STD:$PWD jy3 /tmp/m5_58/run_test2.py test.test_xxx`（`PATH` 含 `$PWD/embedding/build/install/jy3/bin`）。`PYTHONPATH` 两段缺一不可：缺 `$STD` 时 `assert_python_ok` 子进程报 `No module named 'warnings'`，`test_fstring`／`test_descr` 会假失败（切片 62 教训的判据侧复现）。

**一、标准库导入普查（297 名，与切片 25 同口径）**

| 口径 | 可导入 | 不可导入 | 跳过 |
|---|---|---|---|
| 切片 25（2026-11-14） | 200 | 95 | 2 |
| 切片 68（2026-11-16） | **218** | **77** | 2 |

净变化 +18 ＝ 新转入 19 − 新退化 1。脚本 `/tmp/s25_imports.py`，输出 `/tmp/m5_68/imports.out`。

**新转入可导入（19）**：`_android_support`、`_apple_support`、`_ast_unparse`、`_csv`、`_operator`、`_ssl`、`_stat`、`csv`、`marshal`、`mmap`、`modulefinder`、`plistlib`、`profile`、`pstats`、`pyexpat`、`ssl`、`statistics`、`stringprep`、`tarfile`。可逐条对应的落地切片：`_csv`／`csv`（38）、`_ssl`／`ssl`（47–50）、`_stat`／`stat`（52）、`pyexpat`（54）、`mmap`（55）、`stringprep`（48，`unicodedata.ucd_3_2_0`）；其余是依赖链连带解开（`_android_support`／`_apple_support`／`_ast_unparse`／`marshal`／`_operator`／`modulefinder`／`plistlib`／`profile`／`pstats`／`statistics`／`tarfile`），断点已在各该片记录。

**新变成不可导入（1，回归）**：`configparser` —— `configparser.py:576 | TypeError: nonempty __slots__ not supported for subtype of 'str'`。证据：同一脚本在 CPython 3.14.10 下接受（`/tmp/m5_68/slot.py` 输出 `cpython-ok x 1`），jy3 拒绝；根因是 `Classes.carriesItems`（`runtime/src/main/java/org/python/core/Classes.java:1127`）把 `PyType.STR` 当成长度随内容变的类型，而参考 `PyUnicode_Type.tp_itemsize` 是 **0**（`refs/cpython/Objects/unicodeobject.c:15837`，3.14 的 compact unicode 用 `tp_alloc` 自算大小），故 `int`／`bytes`／`tuple` 仍拒、`str` 应放行。归因 commit `32854ba`（M6-a 切片 35 为 `test_builtin` 加的拒绝分支）。**真回归，本片不修**，列入第四节候选 5。

**不可导入分簇（77）**：

| 簇 | 计数 | 代表模块 |
|---|---|---|
| 缺底层 C 扩展（含仅作包装的纯 Python 模块） | 56 | `_json`、`_pickle`、`_elementtree`、`_decimal`、`_asyncio`、`_functools`、`_heapq`、`_codecs_*`、`_sqlite3`、`_tkinter`、`_ctypes`；包装层 `bz2`、`lzma`、`sqlite3`、`ctypes`、`curses`、`tkinter`、`turtle`、`cProfile`、`symtable`、`tracemalloc`、`pty`、`tty` |
| 缺模块本身（导入机未登记） | 3 | `_frozen_importlib`、`_frozen_importlib_external`、`pydoc`（`importlib._bootstrap`） |
| 平台专用 | 15 | POSIX／macOS：`fcntl`、`grp`、`pwd`、`readline`、`syslog`、`termios`、`_scproxy`、`_posixshmem`；Windows：`msvcrt`、`nt`、`winreg`、`winsound`、`_winapi`、`_wmi`、`_overlapped` |
| 缺 sys／运行时函数或类能力 | 2 | `site`（`sys.copyright`）、`ensurepip`（`importlib.resources`） |
| 语义回归 | 1 | `configparser` |

簇 56 ＝ 44 个 `_` 前缀 C 模块（`cmath`／`faulthandler` 计在内，`_frozen_importlib*` 不在此簇）＋ 12 个被它们卡住的纯 Python 包装层。

**二、判据复测（25 套，`ok = ran − fail − err − skip` 已逐行校验）**

| 套件 | ran | ok | fail | err | skip | 与 PLAN 记录 |
|---|---|---|---|---|---|---|
| `test_class` | 42 | 39 | 1 | 0 | 2 | 同（§3.2） |
| `test_exceptions` | 112 | 94 | 4 | 1 | 13 | 同（§3.2；排除 `test_recursion_in_except_handler`） |
| `test_builtin` | 147 | −663 | 1 | 801 | 8 | 同（§3.2；subTest 记账） |
| `test_generators` | 59 | 52 | 4 | 2 | 1 | 同（§3.2） |
| `test_fstring` | 95 | 95 | 0 | 0 | 0 | 同（§3.2；`$STD` 必需） |
| `test_types` | 128 | 124 | 0 | 2 | 2 | 同（§3.2） |
| `test_descr` | 163 | 147 | 4 | 4 | 8 | 同（§3.2；`$STD` 必需） |
| `test_re` | 166 | 129 | 21 | 12 | 4 | 同（§3.20） |
| `test_io` | 675 | 515 | 82 | 58 | 20 | 同（§3.21） |
| `test_bytes` | 325 | 298 | 6 | 8 | 13 | 同（§3.21） |
| `test_str` | 139 | 120 | 2 | 10 | 7 | 同（§3.21；切片 64 记 `str(memoryview(...))` err→ok） |
| `test_memoryview` | 171 | 124 | 0 | 27 | 20 | 同（§3.21） |
| `test_array` | 893 | 809 | 14 | 42 | 28 | 同（§3.21） |
| `test_csv` | 134 | 129 | 0 | 1 | 4 | 同（§3.21） |
| `test_tarfile` | 768 | 411 | 23 | 1 | 333 | 同（§3.21） |
| `test_socket` | 749 | 198 | 8 | 24 | 519 | 同（§3.21） |
| `test_ssl` | 207 | 101 | 42 | 30 | 34 | **1 ok→fail**：切片 61 记 207／102／41／30／34；已知 SNI race（fail+err 72 不变，skip 不变） |
| `test_os` | 385 | 169 | 13 | 11 | 192 | 切片 54 记 385／168／13／12／192，**+1 ok／−1 err**；该片自身即记「相对切片 53 基线 169／11 摆动 1 例」，本片复现 169／11，属环境摆动 |
| `test_stat` | 22 | 20 | 0 | 0 | 2 | 同（§3.9） |
| `test_mmap` | 53 | 40 | 0 | 2 | 11 | 同（§3.21） |
| `test_deque` | 82 | 80 | 1 | 0 | 1 | 同（§3.21） |
| `test_list` | 68 | 64 | 1 | 2 | 1 | 同（§3.21） |
| `test_tuple` | 39 | 32 | 6 | 1 | 0 | 同（§3.21） |
| `test_pyexpat` | 86 | −32 | 14 | 87 | 17 | 同（§3.11；subTest 记账） |
| `test_xml_etree` | 233 | 200 | 12 | 14 | 7 | 同（§3.11） |

差异只有两处，都能归到已具名的摆动：`test_ssl` 是 SNI race（同一批用例在 ok 与 fail 之间摆，fail+err 总数与 skip 数都不变），`test_os` 是切片 53／54 之间已记录过的 1 例 ok↔err 摆动。`test_str` 不是本片变化，切片 64 已记账。无真回归。

**三、回归口径确认**：旧 53 名子集仍 **52／53**，与切片 25 的 51／53 → 52／53 之后一致；唯一失败是 `pydoc`（`pydoc.py:59 | No module named 'importlib._bootstrap'`），无新退化。

**四、下一步候选（按一次能松开的模块数／用例数降序；本片不动手）**

| # | 候选 | 松开面 | 理由与成本 |
|---|---|---|---|
| 1 | CJK 多字节编解码器族（`_multibytecodec`＋`_codecs_cn`／`_codecs_hk`／`_codecs_iso2022`／`_codecs_jp`／`_codecs_kr`／`_codecs_tw`） | **7 个模块** | 单簇模块数最多；可借 JDK `Charset`，但要自建 CPython 的增量编码器／解码器接口与错误处理，成本中高（1–2 片）。 |
| 2 | 导入机三名（`_frozen_importlib`、`_frozen_importlib_external`、`importlib._bootstrap`） | **3 个模块**＋旧 53 子集 52→53 | 一名映射同时松开 `pydoc`；只涉及名字登记与 `importlib._bootstrap` 的最小面，成本低（1 片）。 |
| 3 | `termios`／`tty`／`pty` | **3 个模块** | §4 已写「视平台按需」；`termios` 常量与 `tty` 可先做，`pty` 需伪终端、JVM 无对应物，实际可能只落 2 名，成本中高。 |
| 4 | `site`＋`ensurepip` | **2 个模块** | `site` 只差 `sys.copyright`（一个属性），`ensurepip` 只差 `importlib.resources` 的最小面；成本极低（合计 0.5 片）。 |
| 5 | `configparser` 回归修复（`Classes.carriesItems` 去掉 `PyType.STR`） | **1 个模块**，消除唯一回归 | 一行判定＋`test_builtin`／`test_descr` 复核；成本极低，但它是回归，建议在候选 2 之前先做。 |

备选：`cmath`（1 名，`test_cmath` 一族，成本低—中）；`_elementtree` 能开 `test_xml_etree_c` 整族但模块数为 0、成本高，暂不列；纯加速档（`_json`／`_decimal`／`_statistics`／`_uuid`／`_sysconfig`／`_locale`）模块数为 0，只在 `test_json`／`test_decimal` 的 C 路径用例上有收益。

**五、门禁**：`./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` 单独跑 **BUILD SUCCESSFUL**（见 `PLAN-progress.md`）。本片无功能代码改动。

### 3.25 M5 切片 69：清回归与小项——`configparser`、导入机三名、`site`／`ensurepip`（2026-11-16）

三件事按顺序做，每件独立提交；口径与切片 68 相同（`STD=/opt/homebrew/Cellar/python@3.14/3.14.10/Frameworks/Python.framework/Versions/3.14/lib/python3.14`，判据 `env PYTHONPATH=$STD:$PWD jy3 /tmp/m5_58/run_test2.py test.test_xxx`）。

**一、`configparser` 回归（`0ff0779`）**

修前：`configparser TypeError configparser.py:576 | nonempty __slots__ not supported for subtype of 'str'`（`class _Line(str): __slots__ = 'clean', 'has_comments'`）。修后：`import configparser` → `configparser OK`；`test_configparser` jy3 **383／378／0／0／5**，CPython 3.14.10 `run=383 skipped=5 Result: SUCCESS`，两边逐数相同；`/tmp/m5_69/corpus_configparser.py` 的 25 行语料 `cmp` **BYTE-IDENTICAL**。

根因与修法：`Classes.carriesItems` 去掉 `PyType.STR`（参考 `PyUnicode_Type.tp_itemsize == 0`，`unicodeobject.c:15837`），只留 `int`／`bytes`／`tuple`。**同类类型普查**（`type('X',(T,),{'__slots__':'a'})`，参考与 jy3 各跑一遍）：

| 基类 | 参考 `tp_itemsize` | 参考行为 | jy3 修前 | jy3 修后 |
|---|---|---|---|---|
| `str` | 0 | 接受 | 拒（错判） | 接受 |
| `float`／`complex` | 0 | 接受 | 接受 | 同 |
| `bytearray` | 0 | 接受 | 接受 | 同 |
| `list`／`dict`／`set`／`frozenset`／`array.array` | 0 | 接受 | 接受 | 同 |
| `bytes` | `sizeof(char)` | 拒 | 拒 | 同 |
| `tuple` | `sizeof(PyObject *)` | 拒 | 拒 | 同 |
| `int` | `sizeof(digit)` | 拒 | 拒 | 同 |
| `type` | `sizeof(PyMemberDef)`（`typeobject.c:6752`） | 拒 | **接受（第二处错判）** | 拒 |
| `bool` | `sizeof(digit)` | 拒（`not an acceptable base type`） | 同 | 同 |
| `memoryview` | `sizeof(Py_ssize_t)` | 拒（非基类） | 同 | 同 |
| `range`／`slice`／`NoneType` | 0 | 拒（非基类） | 同 | 同 |

第二处错判单独一笔提交：`carriesItems` 补 `PyType.TYPE`，`type('X',(type,),{'__slots__':'a'})` 修前通过、修后与参考同句 `nonempty __slots__ not supported for subtype of 'type'`。`test_builtin` 复测 **147／−663／1／801／8**、`test_descr` **163／147／4／4／8**，与切片 68 逐数不变。

**二、导入机三名（`18b156e`）**

修前：`_frozen_importlib ModuleNotFoundError | No module named '_frozen_importlib'`、`_frozen_importlib_external` 同、`pydoc ModuleNotFoundError pydoc.py:59 | No module named 'importlib._bootstrap'`。修后：三者全 `OK`，旧 53 名子集 `/tmp/scan120.py` = **TOTAL 53 of 53**（切片 68 为 52／53）。

按参考 3.14 的实际形态造，不是空壳：`importlib._bootstrap` 与 `_frozen_importlib` 是**同一对象**（`__name__='importlib._bootstrap'`、`__spec__.name='_frozen_importlib'`、`__package__='importlib'`、loader `FrozenImporter`、origin `'frozen'`），`importlib._bootstrap_external` 与 `_frozen_importlib_external` 同理。新类 `ImportlibBootstrap` 从既有实现取同名对象（`sys`／`_imp`／`_thread`／`_weakref`／`_bootstrap_external`／`BuiltinImporter`／`FrozenImporter`／`ModuleSpec`／`module_from_spec`／`spec_from_loader`）并给 `pydoc` 真正用到的 `_load`，另加 `_load_unlocked`／`_exec`／`_load_backward_compatible`／`_find_spec`／`_find_and_load`／`_find_and_load_unlocked`／`_gcd_import`／`_sanity_check`／`_calc___package__`／`_resolve_name`／`_handle_fromlist`／`_call_with_frames_removed`／`_new_module`，均落到本运行时已有的装载路径。**具名缺口**：`_ModuleLock`／`_get_module_lock`／`_lock_unlock_module`、`_setup`、`_install`／`_install_external_importers`、`_bootstrap_inner`，以及 `_bootstrap_external` 的 C 加速钩子——目前没有对象可交回，未伪造。身份与 23 个属性已与 CPython 输出逐项对齐；唯一行为差异 `pydoc.locate('os.path')` 参考回 `(frozen)`、jy3 回 `posixpath` 源文件（已冻结差异）。

**三、`site` 与 `ensurepip`（`852766a`）**

修前：`site AttributeError site.py:450 | module 'sys' has no attribute 'copyright'`；`ensurepip ImportError __init__.py:7 | cannot import name 'resources' from 'importlib' (unknown location)`。修后两者与 `importlib.resources` 均 `OK`。

1. `sys.copyright`：照参考 3.14.10 的 `repr(sys.copyright)` 实测原文补上（四段版权声明，**无尾随换行**）。
2. `importlib.__path__`：原写死 `['importlib']`，改为扫描 `sys.path` 里真正含 `importlib/__init__.py` 的目录（`PyRuntime.importlibSearchPath()`），`importlib.resources` 等磁盘子模块因此可被 `PathFinder` 找到。连带修正启动顺序：`jy3.runFile` 先 `start(...)` 再 `setArgv(...)`——此前 `setArgv` 提前触发 `startup()`，`importlib.__path__` 用的是默认空搜索路径。
3. `site` 语料 `/tmp/m5_69/site_corpus.py` 与参考对拍，**3 处具名差异**：①`USER_BASE`／`USER_SITE` jy3 为 `~/.local/lib/python3.14/site-packages`，参考为 `~/Library/Python/3.14/lib/python/site-packages`（`sys._framework` 为空，非 framework 构建）；②`PREFIXES` jy3 `['/opt/homebrew', '', '']`、参考三项真实路径，`getsitepackages()` jy3 1 条、参考 2 条（`sys.prefix`／`exec_prefix` 为空串；`PREFIXES[0]` 与用户态 `sys.prefix==''` 不一致，根因未定位，属安装元数据，不影响导入）；③`ensurepip.version()` jy3 `FileNotFoundError: Can't open orphan path`、参考 `'26.2.2'`。
4. `ensurepip.version()` 链条已定位到底：`importlib.resources` → `_adapters.SpecPath` 无 path → `CompatibilityFiles`／`OrphanPath`（我们的 loader 没有 `get_resource_reader`）；参考路径要求 `importlib.readers.FileReader` ← `importlib.abc` ← `_bootstrap_external._LoaderBasics`／`FileLoader`／`SourceLoader`／`PathFinder`，而 `importlib.abc` 实测仍断在 `_bootstrap_external.PathFinder`。**具名不补**。

**四、普查（297 名，口径同切片 68）**：**224 可导入／71 不可／2 跳过**（切片 68：218／77／2）。新增可导入 6：`_frozen_importlib`、`_frozen_importlib_external`、`configparser`、`ensurepip`、`pydoc`、`site`；**无新增失败**。输出 `/tmp/m5_69/imports_final.out`。

**五、14 套复测**（每行 `ok = ran − fail − err − skip` 已校验）：

| 套件 | ran | ok | fail | err | skip | 与切片 68 |
|---|---|---|---|---|---|---|
| `test_io` | 675 | 515 | 82 | 58 | 20 | 同 |
| `test_bytes` | 325 | 292 | 6 | 14 | 13 | 记 298／6／8／13；**口径差**见下 |
| `test_str` | 139 | 120 | 2 | 10 | 7 | 同 |
| `test_memoryview` | 171 | 124 | 0 | 27 | 20 | 同 |
| `test_array` | 893 | 809 | 14 | 42 | 28 | 同 |
| `test_re` | 166 | 129 | 21 | 12 | 4 | 同 |
| `test_csv` | 134 | 129 | 0 | 1 | 4 | 同 |
| `test_tarfile` | 768 | 411 | 23 | 1 | 333 | 同 |
| `test_socket` | 749 | 198 | 8 | 24 | 519 | 同 |
| `test_ssl` | 207 | 100 | 42 | 30 | 35 | 记 101／42／30／34；ok−1／skip+1（已知 SNI race 摆动） |
| `test_os` | 385 | 169 | 13 | 11 | 192 | 同 |
| `test_descr` | 163 | 147 | 4 | 4 | 8 | 同 |
| `test_class` | 42 | 39 | 1 | 0 | 2 | 同 |
| `test_types` | 128 | 124 | 0 | 2 | 2 | 同 |

`test_bytes` 的 6 例差额全是 `_testlimitedcapi` 桩缺 `sequence_getitem`／`sequence_setitem`／`sequence_delitem` 的 subTest（`[tp_as_sequence]`、`[skip_bounds_safety_capi]`）：带桩的 `run_test3.py` 复测得 14 err，与 `/tmp/m5_58/test_bytes.log`（15:00，同一桩）的 `failures=6, errors=14, skipped=13` 逐条相同；切片 68 的 8 err 来自不带这六个 subTest 的另一次测量，属口径差，不是回归。无新增失败集。
**语料**：`configparser` 逐字节相同；`site`／`importlib` 的 3 处差异如上具名。

**六、门禁**：`./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` 单独跑 **BUILD SUCCESSFUL**（见 `PLAN-progress.md`）。提交：`0ff0779`（`str` 槽位）、`type` 槽位一笔、`18b156e`（导入机三名）、`852766a`（`sys.copyright` 与 `importlib` 路径）、PLAN 双文件一笔。

### 3.26 M5 切片 70：CJK 编解码器族——`_multibytecodec` 与六个 `_codecs_*`（2026-11-16）

七个模块：`_multibytecodec`、`_codecs_cn`、`_codecs_hk`、`_codecs_jp`、`_codecs_kr`、`_codecs_tw`、`_codecs_iso2022`。每个 codec 一个模块名，所以口径与切片 68／69 相同（`STD=/opt/homebrew/Cellar/python@3.14/3.14.10/Frameworks/Python.framework/Versions/3.14/lib/python3.14`，判据 `env PYTHONPATH=$STD:$PWD jy3 /tmp/m5_58/run_test2.py test.test_xxx`）。

**一、实现路径**。参考这七个模块是 `Modules/cjkcodecs` 下的 C 表；本运行时没有那些表，但 JDK 自带字符集，于是**映射用 JDK 的、协议自己写**：walk 序列、错误区间、handler 协议、`(result, 消耗数)` 二元组、增量与流四类、`getstate`／`setstate` 的字节布局都照 `multibytecodec.c` 重写。

- 13 个 codec 直接落在 JDK 字符集上：`gb2312`→GB2312、`gbk`→GBK、`gb18030`→GB18030、`big5`／`cp950`→Big5、`big5hkscs`→Big5-HKSCS、`shift_jis`→Shift_JIS、`cp932`→windows-31j、`euc_jp`→EUC-JP、`euc_kr`→EUC-KR、`cp949`→x-windows-949、`johab`→x-Johab、`iso2022_jp_2`→ISO-2022-JP-2。
- 3 个有跨调用状态的写成小手写状态机：`hz`（`~{`／`~}`／`~~`，7-bit 装 8-bit 表，编时减 0x80、解时加 0x80 并拒 0x21..0x7E 之外的尾字节）、`iso2022_jp`（ASCII、JIS X 0201 Roman 与 JIS X 0208 三态，`ESC ( B`／`ESC ( J`／`ESC $ B`／`ESC $ @` 四个转义，Roman 的 `0x5C`／`0x7E` 直接表成 `\u00a5`／`\u203e`）、`iso2022_kr`（`ESC $ ) C` + SO/SI），底层表仍取 JDK 的 GB2312／EUC-JP／EUC-KR。
- `_multibytecodec` 导出 `MultibyteIncrementalEncoder`／`MultibyteIncrementalDecoder`／`MultibyteStreamReader`／`MultibyteStreamWriter` 与 `__create_codec`，与参考一样**不**导出 `MultibyteCodec`；`MultibyteStreamReader`／`Writer` 自己不写 read/write，交给 `codecs.StreamReader`／`Writer`（与参考的 C 实现相反，但 MRO 与字段口径一致，`_empty_charbuffer` 等一并补上）。

**二、表面**。`/tmp/m5_70/surface.py` 对 7 个模块打印 `dir()`、每个名字的类型与 `__module__`／`__qualname__`、`getcodec` 的 25 次回答，两侧 `diff` **只有 16 行**——恰好是 8 个没有 JDK 等价物的 codec 的两行：

| 缺口 codec | 参考 | jy3 |
|---|---|---|
| `shift_jis_2004`／`euc_jis_2004`／`euc_jisx0213`／`shift_jisx0213`／`iso2022_jp_1`／`iso2022_jp_2004`／`iso2022_jp_3`／`iso2022_jp_ext` | 真 codec | `LookupError: no such codec is supported.` |

这不是桩：`getcodec` 念的就是参考在真正不支持时念的那一句（`_codecs_XX.c` 的 `mbcodec_getcodec` 找不到名字时），`import encodings.<缺口名>` 如实失败，没有假表。其余 16 个 `encodings.<codec>` 子模块全部可导入且 `getregentry()` 成功。`iso2022_jp_2` 是唯一具名偏差：它交给 JDK 的 ISO-2022-JP-2，**增量状态不跨调用**（参考的 `IncrementalEncoder` 会把 `ESC $ ( C` 之后的状态留到下一次调用）。

**三、行为对拍**。`/tmp/cjk_behavior.py` 30 行覆盖 `getstate` 字节布局（编码器 = `[pendingLen][pending UTF-8 ≤8][state.c 8 字节]` 的小端整数，解码器 = `(pending, int)`；`iso2022_jp` 的 `ESC $ B` 与 `ESC $ @` 各留各的 `0xC2`／`0xC0`，G1／G2 保持初始的 `0x42`／`0x00`）、`setstate` 五类拒绝（非 int／非 tuple／长度≠2／`pending buffer too large`／`illegal state argument`）、hz 增量与空 flush、gbk astral 的 replace／ignore／backslashreplace 错误区间（按码点计，`'a\U0001f600b'.encode('gbk','replace')` → `b'a?b'`）、iso2022_jp_2 的 CJK 与希腊字母、jp 流的读写与 JIS X 0201 Roman（`'\u00a5\u203e\u3042'.encode('iso2022_jp')` → `b'\x1b(J\\~\x1b$B$"\x1b(B'`）；两侧 `diff` 只剩 **4 行**（2 项 × 两行），都是 `iso2022_jp_2` 的 JDK 表缺口：U+00AD 参考走 JIS X 0212（`ESC $( C 21 29`）、本运行时拒绝；`ESC . A`／`ESC N`（G2／SS2）解码参考接受、本运行时拒绝。
共享的 `ErrorHandlers.replace` 经核对**未改**：参考 ENCODE 分支产生 `slen` 个 `?`（`slen` 是出错切片的**字符**数，`Objects/unicodeobject.c` 的 `PyCodec_ReplaceUnicodeEncodeError`），与既有实现一致，早前的 `a??b` 只是错误区间按 UTF-16 单元计，改的是 `encodeError` 的码点换算。

**四、逐 codec 表差实测**。`/tmp/cmp_detail.sh` 把 BMP 全部 63,488 个码位各编一次、把全部合法双/三/四字节序列解码一次（`gb18030` 因四字节表带 1,112,064 个码位；`euc_jp` 的 `8F` 三字节行使解码基数 57,600），`<` 参考、`>` 本运行时：

| codec | enc 差／总数 | dec 差／总数 | 首个差例（参考 → jy3） |
|---|---|---|---|
| `gb2312` | 0／63488 | 0／33024 | — |
| `hz` | 0／63488 | 0／33024 | — |
| `johab` | 0／63488 | 34／33024 | `84 41`：`'\u3000'` → `'ㄱ'`（0x84 行不同） |
| `shift_jis` | 4／63488 | 2／33024 | `81 5c`：`'―'`(U+2015) → `'—'`(U+2014)；U+2014 参考拒、jy3 编成 `815c` |
| `big5` | 6／63488 | 10／33024 | U+02CD `a1c5` → 拒；`a1 5a`：`'╴'` → `'＿'` |
| `cp950` | 100／63488 | 116／33024 | U+02AF `a1c2` → 拒；`a1 45`：`'‧'` → `'•'` |
| `big5hkscs` | 10114／63488 | 166／33024 | U+02CD `a1c5` → 拒；`87 7a` 参考拒、jy3 认 |
| `gbk` | 4302／63488 | 4464／33024 | U+20AC 参考拒 → `a2e3`；U+2295 `a892` → 拒 |
| `gb18030` | 76／1112064 | 56／109824 | U+1E3F `8135f437` → `a8bc`；`a6 d9`：`'\ue78d'` → `'︐'` |
| `cp932` | 780／63488 | 3688／33024 | `80`：`b'\x80'` → 拒；`a0`：`'\uf8f0'` → 拒 |
| `euc_jp` | 6／63488 | 6／57600 | `a1 bd`：`'―'` → `'—'`；U+2014 参考拒、jy3 编成 `a1bd` |
| `iso2022_jp` | 4／63488 | 0／33024 | U+2014 参考拒、jy3 编成 `ESC $ B 21 3D`；U+2015 反过来（同一个格 21 3D 两方认的 Unicode 不同） |
| `iso2022_jp_2` | 11526／63488 | 516／33024 | U+00AD：`ESC $( C 21 29 ESC ( B` → 拒；`0E` 参考原样交出 `'\x0e'`、JDK 当移位吞掉 |
| `euc_kr` | 17708／63488 | 4／33024 | U+AC02：`a4d4a4a1a4bfa4a2`（参考把一个音节拆成五个）→ 拒；U+327E 参考拒 → `a2e8` |
| `cp949` | 376／63488 | 376／33024 | `e0 00` 私用区参考拒；`c9 a1` 参考拒、jy3 认 |
| `iso2022_kr` | 2／63488 | 0／33024 | U+327E 参考拒 → `ESC $ ) C 0E 22 68 0F` |

差异成因只有两类，**没有一处是拿假值凑出来的**：其一 JDK 与参考的**厂商表不同**（GBK 的欧元、cp932 的 NEC/IBM 扩展行与 `0x80`/`0xA0`/`0xFD..0xFF`、euc_kr 的音节分解、johab 的 `0x84` 行、HKSCS 的组合对，以及 JIS X 0208 的 `21 3D` 一格两边认 `U+2014`／`U+2015` 不同）；其二 JDK 的 ISO-2022-JP-2 不提供 JIS X 0212、G2/SS2，且把孤立的 `0x0E`／`0x0F` 当移位吞掉而参考原样交出。JIS X 0201 Roman 不受这两类影响：它只有 `0x5C`／`0x7E` 两个与 ASCII 不同的字符，按参考的 `CHARSET_JISX0201_R` 手写（`jpDesignate` 的 `ESC ( J`），所以 `'\u00a5\u203e\u3042'.encode('iso2022_jp')` 与参考逐字节相同。差异全部如实留下，不裁语料、不改断言。

**五、判据** `test_multibytecodec`。参考 39／39／0／0／1（唯一 skip 是 `_testcapi`）；jy3 **39／19／0／19／1**。19 err 四类：

1. **16 条 `LookupError: no such codec is supported.`**——`test_decode_unicode`×2、`test_errorcallback_custom_ignore`、`test_getstate_returns_expected_value`、`test_nullcoding`、`test_state_methods_with_buffer_state`、`test_stateful`、`test_stateful_keep_buffer`、`test_str_decode`、`test_nonbmp_pair_modifier`×6，全部落在上表那 8 个缺口 codec。
2. `test_iso2022_jp_g0`（U+00AD 走 JIS X 0212）与 `test_g2`（SS2/G2）——与第三节那 2 行同一根因。
3. `test_nonbmp_pair_modifier(big5hkscs)`：`'\u00ca\u0304'` 的组合对，JDK Big5-HKSCS 无该映射（`big5hkscs` enc 那 10114 行里的一行）。
4. `test_utf_8`：`TypeError: 'NoneType' object is not callable`——`codecs.lookup('utf-8')` 在本运行时先命中内建的 17 个 `CodecInfo`（`streamreader`／`streamwriter` 是 `None`），参考先走 `encodings.search_function`。**具名缺口**：`_codecs.lookup` 的查表顺序。修它必须先把 `_codecs.charmap_encode`／`charmap_decode` 做出来（`encodings.cp1252` 一系依赖它们），否则改顺序会让 `cp1252` 从「能编解码」退回「查不到」，故留到 charmap 切片，本片不动机理。

**六、回归**（口径同切片 69；`test_bytes` 用 `/tmp/m5_59/run_bytes.py` 的 `_testlimitedcapi` 垫片）：

| 套 | ran | ok | fail | err | skip | 对比 |
|---|---|---|---|---|---|---|
| `test_io` | 675 | **516** | 82 | **57** | 20 | ok +1／err −1：`test_multibyte_seek_and_tell`（cp932 文本流）由 err 转 ok，本切片改善 |
| `test_bytes` | 325 | 298 | 6 | 8 | 13 | 同 |
| `test_str` | 139 | 120 | 2 | 10 | 7 | 同 |
| `test_memoryview` | 171 | 124 | 0 | 27 | 20 | 同 |
| `test_array` | 893 | 809 | 14 | 42 | 28 | 同 |
| `test_re` | 166 | 129 | 21 | 12 | 4 | 同 |
| `test_csv` | 134 | 129 | 0 | 1 | 4 | 同 |
| `test_tarfile` | 768 | 411 | 23 | 1 | 333 | 同 |
| `test_socket` | 749 | 198 | 8 | 24 | 519 | 同 |
| `test_ssl` | 207 | 100 | 42 | 30 | 35 | 已知 SNI race：同一套在 101／34 与 100／35 之间摆（切片 68 记 101／34，切片 69 与本次记 100／35） |
| `test_os` | 385 | 169 | 13 | 11 | 192 | 同 |
| `test_descr` | 163 | 147 | 4 | 4 | 8 | 同 |
| `test_class` | 42 | 39 | 1 | 0 | 2 | 同 |
| `test_types` | 128 | 124 | 0 | 2 | 2 | 同 |

**七、导入普查**：297 名 **231／64／2**（切片 69 为 224／71／2），**+7 恰好是本切片这 7 个模块**，无其他名变动、无回归。

**八、门禁**：`./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` 单独跑 **BUILD SUCCESSFUL**（7m10s；详见 `PLAN-progress.md`）。提交：代码 `1f8ce2f` 一笔，本文件与 `PLAN-progress.md` 一笔。

### 3.27 M5 切片 71：`termios`／`tty`／`pty`——行规程的边界与两个纯 Python 模块（2026-11-16）

三个模块：`termios`（本切片新实现的 Java 模块）、`tty`／`pty`（标准库纯 Python，此前因 `termios` 缺失而不可导入，切片 70 的普查里记 `ModuleNotFoundError`）。口径同切片 69／70（`STD=/opt/homebrew/Cellar/python@3.14/3.14.10/Frameworks/Python.framework/Versions/3.14/lib/python3.14`，判据 `env PYTHONPATH=$STD:$PWD jy3 /tmp/m5_58/run_test2.py test.test_xxx`）。

**一、实现路径**（`runtime/src/main/java/org/python/core/TermiosModule.java` 新建；`ExceptionTypes` 增 `TERMIOS_ERROR`；`PyRuntime` 的 `BUILTIN_MODULE_NAMES` 与模块表各加一项）。

- 197 个整型常量逐个按参考实测值写入（`FIOASYNC = 2147772029` 一类超出 Java `int` 的用 `long`）；`_POSIX_VDISABLE` 在其中，`__all__` 没有（参考也没有）。
- `termios.error` 是 `child("error", EXCEPTION)`，即 `Exception` 直接子类、**不是** `OSError`，`args` 保持 `(errno, text)`——`test_termios.TestModule.test_exception` 的两条断言因此成立，`error.__doc__` 为 `None`。
- 八个函数照 `Modules/termios.c` 与生成的 `clinic/termios.c.h` 复刻：
  - 三个 `METH_O`（`tcgetattr`／`tcdrain`／`tcgetwinsize`）→ `termios.tcgetattr() takes exactly one argument (0 given)`（名字带模块前缀与空括号）；
  - 五个 `METH_FASTCALL` → 先拒关键字（`termios.tcsetattr() takes no keyword arguments`），再数参数（`tcsetattr expected 3 arguments, got 0`，**不带**模块前缀）；
  - `PyObject_AsFileDescriptor` 的四种回答照抄：int 直取；负数 → `ValueError('file descriptor cannot be a negative integer (-1)')`；无 `fileno` → `TypeError('argument must be an int, or have a fileno() method.')`；`fileno()` 回非 int → `TypeError('fileno() returned a non-integer')`；`fileno` 属性不可调用则念 `'int' object is not callable`；
  - 结构校验顺序与参考一致：`tcsetattr` 先查 7 元素 list（`tcsetattr, arg 3: must be 7 element list`），再 ioctl，再逐项 `PyLong_AsLong`，最后 cc 的 20 元素（`tcsetattr: attributes[6] must be 20 element list`）；`tcsetwinsize` 先查两元素序列（`tcsetwinsize, arg 2: must be a two-item sequence`），再两项转 long，再 ioctl。
- 非 tty 描述符的 errno 按本机 CPython 3.14.10 实测定值（不是猜的）：closed／`9999`／`2**31-1` 与 socket → `(9, 'Bad file descriptor')`；`/dev/null`（`os.open` 与 `open()` 两条路径都算，后者按句柄路径识别）→ `(19, 'Operation not supported by device')`；管道、普通文件、其余 fd → `(25, 'Inappropriate ioctl for device')`；`2**31`／`2**100` → `OverflowError('Python int too large to convert to C int')`。
- **真实终端是具名缺口**：`fd < 3 && System.console() != null`（与 `os.isatty` 同一判据）时统一 `NotImplementedError: the tty line discipline is not implemented`。JVM 没有 termios 结构、没有 `openpty`，本运行时也无 JNI，所以不返回任何伪造属性；cc 的两句校验文案因此在本运行时不可达（非 tty 上 ioctl 先失败），一并记在这里而不是假装实现。

**二、表面**（`/tmp/m5_71/probe2.py`）：`dir(termios)` 与参考仅差 `__file__`（内建模块的通行差异，`math`／`zlib` 同样没有），`__spec__` 的 origin 为 `built-in`；197 个常量逐个同值；八个函数的 `__text_signature__` 与 `__doc__` 逐字相同；`error.__bases__ == (Exception,)`、`__doc__ is None`。

**三、行为对拍**：`probe3_jy.py`（errno／`fileno` 四种回答／结构文案／`error` 形态／五个函数 doc）两侧 **0 行差**；`probe2.py` 仅差上述 `__file__`／`__spec__` 两行；`probe.py`（常量、非 tty 回答、`tty` 表面、参考真 pty 上的属性）**9 行差全部落在 pty 段**——参考在真 pty 上给出的 `tcgetattr` 属性、`tty.setraw` 结果与 winsize，本运行时无从产生。

**四、`tty` 与 `pty`**：`tty` 是纯 Python，`CC, IFLAG, OFLAG, CFLAG, LFLAG, ISPEED, OSPEED = range(7)` 与 `__all__` 原样；`cfmakeraw`／`cfmakecbreak` 对传入的 7 元素 list 原地改并返回同一对象（`cflag` 变 768，与参考逐值相同）。`setraw`／`setcbreak` 需要真 tty，故落在上面的具名缺口。`pty` 可导入，`openpty()` 因 `os.openpty` 不存在而走参考源码自己的老式 `/dev/ptyXY` 回退，最终如实念 `OSError: out of pty devices`——这是 `Lib/pty.py` 在「平台没有 `os.openpty`」时的真实行为，不是桩。JDK 无 `openpty` 等价物，本运行时无 JNA／JNI（`build.gradle` 无该依赖），故 `os.openpty` 与真实 pty 一并列为缺口。

**五、判据**（参考 → jy3）：

| 套 | 参考 ran／ok／fail／err／skip | jy3 | 差额 |
|---|---|---|---|
| `test_termios` | 21／20／0／0／1 | 21／**3**／0／0／**18** | 18 skip 全是 `need os.openpty()`（参考那 1 skip 是 Linux-only 的 `test_tcflow_suspend_and_resume_output`）；3 ok 是 `TestModule` 的 `test_constants`／`test_ioctl_constants`／`test_exception` |
| `test_tty` | 4／4／0／0／0 | 4／0／0／0／**4** | 4 例全 `need os.openpty()` |
| `test_pty` | 6／6／0／0／0 | 6／**1**／0／**4**／1 | 3 err `out of pty devices`（`test_fork`／`test_master_read`／`test_spawn_doesnt_hang`）；1 err `test__copy_to_each` 是 `os.get_blocking()` 对 socket fd 念 EBADF；1 skip `test_openpty`（PtyTest 自己探测到 pty 不可用） |

`test__copy_to_each` 的根因是**既有的 fd 表分工**，不是本切片引入：socket 的编号在 socket 层自己的表里，`Fds` 只认文件描述符，于是 `os.get_blocking(sock.fileno())` 与 `os.read(sock.fileno(), n)` 都不认它（参考里它们是同一种 fd；`os.read` 在本运行时对 socket fd 是阻塞等待而非报错）。这条缺口具名留在这里：修它要把 socket 编号接进 `Fds`，与本切片的行规程无关，且会推翻「socket fd 在 `Fds.isOpen` 为 false」这条既有对齐，故不动。

**六、回归**（口径同切片 70；`test_bytes` 用 `/tmp/m5_59/run_bytes.py test.test_bytes`）：

| 套 | ran | ok | fail | err | skip | 对比 |
|---|---|---|---|---|---|---|
| `test_io` | 675 | **516** | 82 | **57** | 20 | 同（串行批量那轮记 515／58，单跑两次均为 516／57 且 err 名单逐条相同，属 `test_io` 的偶发一条） |
| `test_bytes` | 325 | 298 | 6 | 8 | 13 | 同 |
| `test_str` | 139 | 120 | 2 | 10 | 7 | 同 |
| `test_memoryview` | 171 | 124 | 0 | 27 | 20 | 同 |
| `test_array` | 893 | 809 | 14 | 42 | 28 | 同 |
| `test_re` | 166 | 129 | 21 | 12 | 4 | 同 |
| `test_csv` | 134 | 129 | 0 | 1 | 4 | 同 |
| `test_tarfile` | 768 | 411 | 23 | 1 | 333 | 同 |
| `test_socket` | 749 | 198 | 8 | 24 | 519 | 同 |
| `test_ssl` | 207 | 101 | 42 | 29 | 35 | 已知 SNI race：切片 70 记 100／30，本次 101／29 |
| `test_os` | 385 | 169 | 13 | 11 | 192 | 同 |
| `test_descr` | 163 | 147 | 4 | 4 | 8 | 同 |
| `test_class` | 42 | 39 | 1 | 0 | 2 | 同 |
| `test_types` | 128 | 124 | 0 | 2 | 2 | 同 |

**七、导入普查**：297 名 **234／61／2**（切片 70 为 231／64／2），**+3 恰好是 `termios`／`tty`／`pty`**，逐名 diff 无其他变动。

**八、门禁**：`./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` 单独跑 **BUILD SUCCESSFUL**（7m15s；详见 `PLAN-progress.md`）。提交：代码 `90d3a8f` 一笔，本文件与 `PLAN-progress.md` 一笔。

### 3.28 M5 切片 72：`_symtable`／`symtable`——把编译器自己的树原样交回来（2026-11-16）

两个模块：`_symtable`（本切片新实现的 Java 模块）与 `symtable`（参考标准库纯 Python，此前因 `_symtable` 缺失而
`ModuleNotFoundError`）。口径同切片 71（`STD=/opt/homebrew/Cellar/python@3.14/3.14.10/Frameworks/Python.framework/Versions/3.14/lib/python3.14`，
判据 `env PYTHONPATH=$STD:$PWD jy3 /tmp/m5_58/run_test2.py test.test_xxx`）。

**一、先测清的问题**：参考 `Modules/symtablemodule.c` 里 `_symtable.symtable(source, filename, startstr, /)` 只是一层
薄壳——`_Py_SourceAsString` 收源码、`PyUnicode_FSDecoder` 收文件名，然后调编译器的 `Py_SymtableStringObjectFlags`
建出 `PySTEntry_Type`（`tp_name = "symtable entry"`）的树；问题（`get_type()`／`lookup()`／`get_symbols()`／
`get_children()` 一族）全在 `Lib/symtable.py` 里。本运行时的前端是 Stage A——子进程跑参考 CPython 3.14 的 driver，
所以这棵树**本来就是参考自己算出来的**：不必在 Java 里重写符号表分析，也不需要估任何标志位。

**二、实现路径**（`runtime/src/main/java/org/python/core/SymtableModule.java` 新建；`SourceCompiler` 增
`symtable`／`symtableBytes` 两个方法与格式 javadoc；`Cpython314Compiler` 的 driver 增 `write_symtable` 与
`symtable-<mode>` 的 codeKind；`PyRuntime` 增 seam 包装 `symtableText`／`symtableBytes`，`BUILTIN_MODULE_NAMES` 与
模块表各加一项）

- 前端把树写成 ASCII 制表符行：`B` 头（`type`／`lineno`／`nested`／base64 名字／三个计数）、`S` 符号（base64 名字
  + flags）、`V` varname（base64 名字），随后按 children 递归；名字用 base64 是为了让含制表符或空格的标识符、
  `'.0'`／`'.format'` 这类编译器生成的名字都不需要转义。序列化保留参考的插入顺序，`get_identifiers()` 暴露的正是
  `symbols` 的 dict 顺序。
- 源码按参考分两条路：str 走新的 payload kind `t`（保持 str，**不**先编码成 UTF-8），bytes／bytearray／memoryview
  走既有的 `b`（base64），让参考的解码器自己读 encoding cookie——两侧语义因此与参考一致（`bytes-cookie` 探针命中
  `Ž` 这个非 ASCII 标识符，与参考同）。
- 运行时把行重建为 `Entry extends PyObject`，类型 `PyType.builtin("symtable entry").withoutNew()`（不可实例化、
  `__module__` 为 `builtins`、不挂进 `builtins`）；八个只读字段用 `Members.of(ENTRY).addField(...)` 按 CPython
  member 表顺序 `id, name, symbols, varnames, children, nested, type, lineno` 声明；`repr()` 照 `ste_repr` 打印
  `<symtable entry top(4), line 0>`。26 个常量按 `Include/internal/pycore_symtable.h` 逐个同值。
- 参数错误全部按实测文案：无关键字（`_symtable.symtable() takes no keyword arguments`）、个数（`symtable expected 3
  arguments, got 0`）、源类型（`symtable() arg 1 must be a string or bytes object`）、文件名三态（`expected str,
  bytes or os.PathLike object, not int/NoneType` 与 `expected X.__fspath__() to return str or bytes, not Y`）、
  startstr（`symtable() argument 3 must be str, not None`，Clinic 对 None 的特判）与三模式（`symtable() arg 3 must
  be 'exec' or 'eval' or 'single'`）。str 源含 NUL 时前端在起子进程前就拒，形态与参考的 `SyntaxError: source code
  string cannot contain null bytes` 相同（args 只有一条消息）。

**三、表面**（`/tmp/m5_72/probe.py`／`probe2.py`）：模块 dict 顺序与参考一致（`__name__, __doc__, __package__,
__loader__, __spec__, symtable`, 常量…），`__doc__ is None`、无 `__all__`；26 个常量逐个同值；`type(top)` 是
`<class 'symtable entry'>`、`__module__ == 'builtins'`、`__doc__ is None`、`dir()` 含八个成员；`copy`／`pickle`
两个方向的报错见下面的具名偏差。

**四、行为对拍**：`probe3.py`（`symtable.py` 的公开面：`get_type`／`get_name`／`get_lineno`／`get_id`／
`get_children`／`lookup`／`get_symbols`／`get_identifiers`／`is_optimized`／`is_nested`／`get_parameters`／
`get_locals`／`get_globals`／`get_frees`／`get_nonlocals`／`get_methods`／`isinstance` 关系／`Symbol` 的 `repr`、
相等与 `hash`、`KeyError` 形态）两侧 **stdout 0 行差**（`DeprecationWarning` 的 stdout／stderr 交错顺序不同，属
缓冲差异，分离流后逐行相同）。`probe.py` 只差 `id` 的数值；`probe2.py` 的差异全部落在下面三条具名偏差里。

**五、具名偏差**（都不影响 `test_symtable`，且不是本切片新造的语义）：

1. `id` 是自增计数器（1、2、3…），不是 C 指针。语义保持「正数、树内唯一、不透明」，`repr` 按参考格式打印；
   参考因对象释放后内存复用会出现两个表同 id，本运行时的编号单调，不假装地址，也不复制那个不可复现的现象。
2. `_symtable.symtable.__module__` 为 `None`（参考为 `_symtable`）——既有全局偏差：内建函数不记所属模块，
   `termios.tcgetattr` 同样。
3. `type(top).__dict__` 不含 `__repr__`，`copy.copy`／`pickle` 的报错文案与参考不同——既有全局偏差：内建类型的
   字典不发布 slot wrapper，扩展类型的 copy／pickle 协议未对齐。本切片不为它加特例。

**六、判据**：`test_symtable` **36 ran／36 ok／0 fail／0 err／0 skip**（参考 36／36）。`test_id` 只断言 `> 0`，
`test_symtable_entry_repr` 用 `get_id()` 的返回值拼期望串，故计数器满足两者。

**七、回归**（口径同切片 71）：14 套与 `test_bytes` 逐项与切片 71 相同（`test_io` 675／516／82／57／20、
`test_array` 893／809／14／42／28、`test_csv` 134／129／0／1／4、`test_socket` 749／198／8／24／519、
`test_os` 385／169／13／11／192、`test_descr` 163／147／4／4／8 等）；`test_ssl` 207／100／42／30／35 落在已知
SNI race 的摆动区间。回归须带 `PYTHONPATH=$STD:$PWD`：不带时 `script_helper` 起子进程会因 `sys.path` 空而让
`test_array.MiscTest.test_does_not_crash_on_broken_imports` 之类的派生用例假失败（实测 808／15）。

**八、普查与门禁**：297 名 **236 可导入／59 不可／2 跳过**（切片 71：234／61／2），**+2 恰好是 `_symtable`／
`symtable`**，逐名 diff 无其他变动。`./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` 单独跑
**BUILD SUCCESSFUL**（7m25s；详见 `PLAN-progress.md`）。提交：代码 `ce01ee2` 一笔，本文件与
`PLAN-progress.md` 一笔。

### 3.29 M5 切片 73：`_json`——五个符号、两个类型，与 `json` 的加速面（2026-11-16）

一个模块：`_json`（本切片新实现的 Java 内建模块），它上面是参考标准库 `json` 的三条可选加速路：
`json.decoder.scanstring`、`json.scanner.make_scanner`、`json.encoder.make_encoder`／
`encode_basestring`／`encode_basestring_ascii`。口径同切片 72（`STD=/opt/homebrew/Cellar/python@3.14/
3.14.10/Frameworks/Python.framework/Versions/3.14/lib/python3.14`，判据
`env PYTHONPATH=$STD:$PWD jy3 /tmp/m5_58/run_test2.py test.test_xxx`）。

**一、实现路径**（`runtime/src/main/java/org/python/core/JsonModule.java` 新建；`PyType` 增
`JSON_SCANNER`／`JSON_ENCODER`，`Members` 两处映射，`Constructors.instantiate` 两条工厂，`PyRuntime`
的 `BUILTIN_MODULE_NAMES` 与模块表各加 `_json`）

- 五个函数逐字照 `refs/cpython/Modules/_json.c`：`scanstring(string, end, strict=True)` 的
  `PyArg_ParseTupleAndKeywords` 旧解析器顺序（先查个数、再按序填参、最后看多余关键字）、
  `encode_basestring`／`encode_basestring_ascii` 的接受面与 `TypeError` 文案、`make_scanner`／
  `make_encoder` 的九参数与 `"OOOOUUppp"` 逐字。
- 两个类型按参考的 `tp_name` 命名：`make_scanner` 返回 `_json.Scanner`（六个只读 member：
  `strict`、`object_hook`、`object_pairs_hook`、`parse_float`、`parse_int`、`parse_constant`）；
  `make_encoder` 返回 `_json.Encoder`（八个：`markers`、`default`、`encoder`、`indent`、
  `key_separator`、`item_separator`、`sort_keys`、`skipkeys`）。参考**不**把两个类型挂成模块属性，
  此处同样不挂——`dir(_json)` 两侧都是五名。
- 扫描器与 `scanstring` 共用一段扫描，`scan_once` 的返回值与索引逐字节照参考；编码器移植
  `encoder_listencode_obj`／`_list`／`_dict`，缩进缓存按参考的奇偶两格布局（`2k` 是换行+缩进、
  `2k-1` 是分隔符+换行），markers 以对象身份作键。
- 第 1–3 轮提交 `4568400`（`scanstring` 与两个字符串转义函数）、`869d3c8`（`make_scanner`／
  `Scanner`）、`beeffb1`（`make_encoder`／`Encoder`）。

**二、收口时按 `test_json` 修正的四处**（`6a306df`）

1. IntEnum 成员按 `PyLong_Type.tp_repr` 写值而不是走类的 `__repr__`——`json.dumps(IntEnum)` 与
   数值键两处，`test_enum` 的 C／Py 两路一起转绿。
2. `TypeDict` 的 `float.__repr__` 改走 `float_repr` 的值格式化，不再回派发到子类的 `__repr__`
   （`json.encoder._floatstr` 的 `float.__repr__(o)` 依赖这一点），float 枚举随之转绿。
3. 编码失败的三处 `_PyErr_FormatNote` 补齐：`when serializing %T object`、`… item %zd`（列表）、
   `… item %R`（字典）；注解按参考逐层追加、最内层在前，`test_default`／`test_fail`／
   `test_recursion` 五例转绿。
4. `encoder_listencode_list` 的长度每轮重读（参考 `PySequence_Fast_GET_SIZE` 在循环里重读，
   gh-142831）：编码期间 `default` 改短列表不再越界（`test_encode_mutated`）。

**三、对拍中暴露、顺手修掉的三处非 `_json` 缺陷**

1. `Itertools` 的 `groupby` 标记对象用无参 `PyObject()`（`type` 为 null），`sameKey` 一比较就
   NPE，`test_tool.test_colors` 因此让整套中断；改为 `new PyObject(PyType.OBJECT)`。
2. `TypeDict` 的 `float.__repr__`（见上）；`float.__repr__("x")` 的文案
   `descriptor '__repr__' requires a 'float' object but received a 'str'` 与参考同。
3. `TypeDict` 的 `dict.__eq__` 一族改走 `dictComparing`：`OrderedDict.__eq__` 以
   `dict.__eq__(self, other)` 开头，原实现回派发到 `OrderedDict.__eq__` 直至递归上限；现在按
   entries 比较，`test_decode`／`test_unicode` 的 `object_pairs_hook` 四例转绿。

**四、表面与判据**

- `_json` 导出面与参考逐字相同（`/tmp/m5_73/exports2.py`，两侧 `diff` 空）：`dir` 五名、
  `type(make_scanner(...))` 为 `_json.Scanner`、`type(make_encoder(...))` 为 `_json.Encoder`、
  五个函数的 doc 与 `__text_signature__`、两个类型的成员表、模块 `__doc__ == 'json speedups\n'`。
- `json` 的五个引用点全部落到 `_json`：`c_scanstring`、`c_make_scanner`、`c_make_encoder`、
  `c_encode_basestring`、`c_encode_basestring_ascii`（`is` 为真）。
- 三份语料与 `python3.14 -S` 逐字节相同：编码器 91 行（缩进 0／1／4／字符串／`''`／`--`、
  separators 三组、sort_keys、skipkeys、allow_nan、NaN／±Infinity、markers 循环、深浅嵌套、
  自定义 default／encoder、dict 子类、编码期增删列表），扫描器 277 行，基础面 93 行。
- `test_json`：参考 **225 ran／224 ok／0 fail／0 err／1 skip**（skip 是
  `TestCEncodeBasestringAscii.test_overflow` 的 `not enough memory: 8589934592.0G`）；jy3
  **225／153／52／19／1**。71 条不绿逐条归因见 `PLAN-progress.md`，全部在 `_json` 之外：
  66 条是 `-m`（runpy 未实现：`test_tool` 两类共 50 fail + 16 err，其中 4 条是输出文件没生成
  导致的清理连带）、2 条是 `subprocess` 不接受 `pathlib.Path`、2 条是 `sys.set_int_max_str_digits`
  未落地（`test_limit_int`）、1 条是 `re` 的 `pos` 未按 `ssize_t` 上限报 `OverflowError`
  （`TestPyScanstring.test_overflow`）。

**五、具名偏差与剩余边界**

1. `-m` 未实现：`jy3 -m json.tool` 退出 3，`test_tool` 因此全灭（66 条）。这是 runpy 这堵墙，
   与 `_json` 无关。
2. `subprocess` 的 `args` 元素不接受 `os.PathLike`（`TypeError: expected str or bytes, not
   PosixPath`），`test_jsonlines_from_file` 两例。
3. `sys.set_int_max_str_digits` 未实现：超长数字串不抛 `ValueError`（`test_limit_int` 两例）。
4. `re` 的 `pos`／`endpos` 未按 `Py_ssize_t` 校验：`sys.maxsize+1` 不报 `OverflowError`，纯 Python
   `scanstring` 因此走到超大索引的 `JSONDecodeError`。
5. 抄自参考的既有口径差：`_json` 不挂 `Scanner`／`Encoder` 属性（参考也不挂）；内建函数的
   `__module__` 沿用本运行时的既有做法。

**六、回归、普查与门禁**：14 套与切片 72 逐项相同，只有 `test_csv` 134／**130**／0／**0**／4
（+1 ok／−1 err，重跑稳定）与 `test_ssl` 101／34（已知 SNI race 区间内）。普查 297 名
**237 可导入／58 不可／2 跳过**，逐名 diff 只 `_json` 一行转 OK。`./gradlew check --no-watch-fs
-Dorg.gradle.vfs.watch=false` **BUILD SUCCESSFUL**（7m15s，26 任务：9 executed／17 up-to-date），
JUnit runtime 749／embedding 577 全绿，`:harness:check` 的 smoke 12/12 PASS、surprises 0。
提交：`4568400`、`869d3c8`、`beeffb1`、`6a306df` 四笔代码，本文件与 `PLAN-progress.md` 一笔。

### 3.30 M5 切片 74：`_statistics`——一个函数，不是 `_sum`（2026-11-16）

§3.3 第 8 行原写「纯加速（`_statistics._sum` 一类）」，核对参考后修正口径：`Modules/_statisticsmodule.c`
只导出 `_normal_dist_inv_cdf` 一个符号；`_sum` 是 `Lib/statistics.py` 里的纯 Python 函数（自带
`start` 参数与整数／`Fraction` 精确累加），从不经过 C 模块。`statistics.py` 的唯一引用点是文件末尾的
`try: from _statistics import _normal_dist_inv_cdf / except ImportError: pass`，`NormalDist.inv_cdf` 与
`quantiles` 一族因此走 C 加速。口径同切片 73。

**一、实现路径**（`runtime/src/main/java/org/python/core/StatisticsModule.java` 新建；`PyRuntime` 的
`BUILTIN_MODULE_NAMES`、模块表与 `belongTo` 各加 `_statistics`）：Wichura AS241 的三段式与三组系数逐字
照参考；表面 `__doc__`、函数 doc 与 `__text_signature__`、关键字与个数拒绝文案、
`PyFloat_AsDouble` 的接受面（`Fraction`／`Decimal` 走 `__float__`、字符串拒绝）、`p<=0 || p>=1` 与
分母为零的 `ValueError: inv_cdf undefined for these parameters` 全部逐字。

**二、数值口径的两处发现**

1. 参考二进制（Homebrew 3.14.10／arm64／clang）开了 FP contraction：`0.180625 - q*q` 编成一条
   `fmsub`，每个多项式级都是 `fmadd`。普通乘加在 p=0.99 等点差 1–2 ulp；改用 `Math.fma`（含末尾
   `x*sigma + mu`）复刻后，3000 组随机＋网格输入上的纯 Python 模型与参考二进制 0 mismatch。
2. libm `log` 边界：Java `Math.log` 与 macOS libm 在约 7%（2569/34999）输入上差 1 ulp，故 215 行
   语料中 p=0.99 的 3 行差 2 ulp；与切片 33 的 `float pow` 同类，属平台 libm 边界而非本模块缺陷。

**三、判据**：`test_statistics` 参考 **400 ran／400 ok／0 fail／0 err／0 skip**，jy3
**400／399／1／0／0**。唯一 fail 是 `TestHarmonicMean.test_types_conserved`：`harmonic_mean` 内部的
`1 / MyFloat(...)` 在 jy3 由 `Numeric.apply` 直接升成 `float`，参考走 `MyFloat.__rtruediv__` 返回
`MyFloat`——是 int 真除法的反射方法优先级缺口，在 `_statistics` 之外，本切片具名不修。

**四、回归、普查与门禁**：14 套与切片 73 逐项相同（含 `test_csv` 134／130／0／0／4 与 `test_ssl`
101／34）；普查 297 名为 **238 可导入／57 不可／2 跳过**（切片 73：237／58／2），逐名 diff 只
`_statistics` 一行由 `ModuleNotFoundError` 转 `OK`；`./gradlew check --no-watch-fs
-Dorg.gradle.vfs.watch=false` **BUILD SUCCESSFUL**（7m21s，26 任务：8 executed／18 up-to-date），
JUnit 汇总 runtime 749／embedding 577（0 失败 0 错误 0 跳过），`:harness:check` 的 smoke 12/12 PASS、
surprises 0。提交：代码 `380e933`，本文件与 `PLAN-progress.md` 一笔。

### 3.31 M5 切片 75：打包四个便宜的小项（2026-11-16）

四个互不相关的缺口，各按参考实现、各带语料、各自提交：

**一、`sys.set_int_max_str_digits`／`get_int_max_str_digits`**：状态只留一处（`Numbers.maxStrDigits`，
默认 4300），int→str 走 `Numbers.decimal`（`PyInt.repr`、`Formats` 的十进制、`_json` 的值与 key），
str→int 走 `Constructors.decodeInteger` 与 `_json` 扫描器；两侧检查都排在字面量校验之后，与
`_PyLong_FromString` 同一位点，二进制基数（2/4/8/16/32）豁免。文案照 `Objects/longobject.c`：to-str
无 `value has N digits`，to-int 有；`set_int_max_str_digits` 非 0 且小于 640 报
`ValueError: maxdigits must be >= 640 or 0 for unlimited`（任务书写的 `threshold must be 0 or >= 640`
与 3.14.10 实测不符，按参考），超出 C `int` 先由 clinic 的参数转换报
`OverflowError: Python int too large to convert to C int`（任务书的 `exceeds the limit of 2147483647
digits` 在 3.14.10 源码中不存在）。`sys.flags.int_max_str_digits` 随 set 就地更新。判据 `test_json`：
`TestPyDecode.test_limit_int` 与 `TestCDecode.test_limit_int` 由此转 ok，`test_decode` 同过。

**二、`re` 的 `pos`／`endpos`**：`PySrePattern` 的 `clamp` 改收 `long`，扫描方法先 `Numbers.size`
（Py_ssize_t 校验，超范围报 `OverflowError: Python int too large to convert to C ssize_t`）再夹到
`[0, len]`；转换排在 `subject()` 之前，与 clinic「参数转换先于函数体」一致。
`TestPyScanstring.test_overflow`／`TestCScanstring.test_overflow` 由 `JSONDecodeError` 转 ok。

**三、`subprocess` 的 PathLike**：`PosixSubprocessModule.text()` 先 `Open.fspath`（即
`PyOS_FSPath`），参数向量与 cwd 因此接受 `pathlib.Path`，非路径对象的文案与 `os.fspath` 同句。
`test_jsonlines_from_file` 两例仍 exit 3：它们走 `-m` 入口，属 CLI 面缺口，本切片具名不修。

**四、数值二元槽的分派顺序**：删除 `Numeric.apply` 的融合升格，每个类型按参考 `binary_op1` 的槽
语义作答——`int`／`bool` 走 `integerSlot`（只接 `PyLong_Check`）、`float` 走 `floatSlot`（int/float，
complex decline）、`complex` 走 `complexSlot`（全部数值）。反射槽以表达式原顺序接收 `(v, w)`，故
`(2.5).__rtruediv__(1)` 是 `1 / 2.5`。`1 / MyFloat(...)` 因此走 `MyFloat.__rtruediv__`，`test_statistics`
由 400／399／1 变为 **400／400／0／0／0**。回归逐数与基线一致：`test_types` 128／124／0／2／2、
`test_descr` 163／147／4／4／8、`test_class` 42／39／1／0／2、`test_builtin` 147／−663／1／801／8。

**语料**：`39_int_max_str_digits.py`、`40_re_ssize_args.py`、`41_subprocess_pathlike.py`、
`42_numeric_slot_order.py` 均已登记 `Jy3LauncherTest.m5Corpus()`，jy3 与 3.14.10 **逐字节相同**。
40／41 初版靠外部 `PYTHONPATH` 才 import 得到 `re`／`pathlib`，门禁（清空 `PYTHONPATH`）抓到后改为
与 36–38 同形：语料自己把参考标准库插进 `sys.path`。

**门禁**：`env -u PYTHONPATH ./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false`
**BUILD SUCCESSFUL**（7m52s，26 任务：5 executed／21 up-to-date），JUnit 汇总 runtime 749／embedding 581
（0 失败 0 错误 0 跳过），`:harness:check` 的 smoke 12/12 PASS、surprises 0。提交：`882a238`（项 1）、
`49f4381`（项 2）、`c59b781`（项 3）、`dc78a6b`（项 4）四笔代码，语料与 `FloatDictionaryTest` 的
槽位写法一笔，本文件与 `PLAN-progress.md` 一笔。

### 3.32 M5 切片 76：`-m` 运行模块入口与 `runpy`（2026-11-16）

**参考怎么走**：`pymain_run_module`（`Modules/main.c`）只做两件事——`PyImport_ImportModuleAttrString`
取 `runpy._run_module_as_main`，再 `call(modname, True)`；找模块、包处理、错误文案全在
`Lib/runpy.py`。`config_update_argv`（`Python/initconfig.c:3273`）在 `-m` 时把 config argv 从模块名
起切片并强制 `argv[0]="-m"`，故 `sys.argv == ["-m", *用户参数]`；`_PyPathConfig_ComputeSysPath0` 让
`-m` 的 `sys.path[0]` 是 getcwd 的绝对路径（不是脚本目录）；`runpy` 写的是启动时就存在的
`sys.modules["__main__"].__dict__`，再把 `argv[0]` 换成 `mod_spec.origin`。

**启动器**（`embedding/.../jy3.java`）：选项表加 `-m`（与参考一样结束选项表，其后全是模块参数），
`-m` 分支先 `start(importPath(workingDirectory()))`（`Path.of("").toRealPath()`，即 getcwd 的
真实绝对路径），`PyRuntime.setArgv("-m", operands)`，`PyRuntime.mainModule()` 建出 `__main__`，再走
`runModule` 调 `runpy._run_module_as_main(name, True)`。缺参数沿用既有 `argumentExpected` 文案。
`runpy` 已在运行时可用，故**没有新增 finder 代码**：普通模块、`-m pkg` → `pkg.__main__`、缺
`pkg.__main__` 的原文、不存在的模块（`<exe>: No module named X`，exit 1）都由 `_get_module_details`
与 `_Error` 给出，与 3.14.10 逐字相同。

**broken pipe 的真实链路**（`json.tool` 的 `test_broken_pipe_error` 两例的根因，分三层）：
1. `PyRuntime.startup()` 原用 `PrintStream` 包 fd 1／2，而 `PrintStream` 吞掉 `IOException`，写失败
   静默成功。改为直接持有 `FileOutputStream(FileDescriptor.out/err)`；`PyStream` 写／刷新失败时按
   `IOException` 的消息建 `PyRaise`：`Broken pipe` → `BrokenPipeError(Errno 32)`，其余落 `OSError`。
2. 关闭集合的收尾：`PyStream.closeAnswer` 只在真有下层 buffer 时 `askBuffer("close")`（`with
   sys.stdout:` 不再报 `ValueError: underlying buffer has been detached`）；`flush()` 对已关闭的流
   直接返回（对应 `flush_std_files` 跳过已关闭文件，退出码不被收尾覆盖）。
3. `subprocess` 的泵线程原来把父端读端关闭后的写失败 `writeQuietly` 掉，于是子进程永远收不到
   EPIPE（参考里子进程拿的就是那根管子）。`Fds` 加 `onReaderClosed(fd, hook)`（读端 close 时在锁外
   运行）；`PosixSubprocessModule.pumpFromChild` 注册「关闭子进程的 stdio 流」，并改用 `Fds.write`
   在 EPIPE 时退出泵——子进程下一次写因此真的失败，`json.tool` 捕获后 `SystemExit(32)`。

**判据**：`test_json` **225 ran／224 ok／0 fail／0 err／1 skip**，与参考基准一致（切片 75 为 50 fail
＋16 err）。回归逐数与基线相同：`test_types` 128／124／0／2／2、`test_descr` 163／147／4／4／8、
`test_class` 42／39／1／0／2、`test_builtin` 147／−663／1／801／8、`test_re` 166／129／21／12／4、
`test_statistics` 400／400／0／0／0。297 名普查 **238 可导入／57 不可／2 跳过**（与切片 74 相同，
无逐名变动）。

**`test_runpy` 基线**（本切片只记录，不追求全绿）：jy3 **40 ran／17 ok／7 fail／16 err**，参考
**40／40／0／0／0**。剩余三簇具名如下，均属已登记的结构性缺口：
- **7 fail 全在 `TestExit`**：未捕获的 `KeyboardInterrupt` 在参考里恢复默认处置后 `raise(SIGINT)`
  自杀（`returncode == -SIGINT`），本运行时把它当普通异常打印并以 130 退出；其中 stdin 一例还叠了
  「无参数、stdin 非 tty 时按脚本执行」的入口缺口（jy3 走交互提示的拒绝文案）。
- **10 err 在 `RunModuleTestCase`／6 err 在 `RunPathTestCase`**：运行时不在 import 时写 `.pyc`，
  test 的 `make_legacy_pyc` 分支因此 `FileNotFoundError`（对象是 `__cached__` 与 legacy pyc）；另含
  zip import 未实现与 `marshal` 读 code object 的两例。
- 顺带补上 `sys.dont_write_bytecode`（可读可写，初值随 `-B`，`sys.flags` 仍是启动快照；切片 78 起
  改为恒 `True`，见 §3.34）；它只补 API，不会凭空造出上面的 `.pyc`——**不写成已支持字节码落盘**。

**语料**：`43_m_run_module.py` 已登记 `Jy3LauncherTest.m5Corpus()`，与 3.14.10 **逐字节相同**。它写
普通模块、带 `__init__`／`__main__` 的包、无 `__main__` 的包与自行 `sys.exit(3)` 的模块，覆盖
`sys.argv` 形状、`argv[0]` 结尾、`__spec__`／`__loader__`／`__package__`、`sys.path[0] == cwd`、
`-m` 与 `-c` 的「先到者结束选项表」、缺模块名、`-m json.tool` 正常输入，以及先关读端后 `json.tool`
的 `returncode == 32`。

**门禁**：`env -u PYTHONPATH ./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false`
**BUILD SUCCESSFUL**（8m5s，26 任务：9 executed／17 up-to-date），JUnit 汇总 runtime 749／embedding 582
（0 失败 0 错误 0 跳过），`:harness:check` 的 smoke 12/12 PASS、surprises 0。

### 3.33 M5 切片 77：`test_runpy` 的 `TestExit` 七条（2026-11-17）

**参考的退出语义**：`Py_RunMain` 末尾读 `_PyRuntime.signals.unhandled_keyboard_interrupt`，非零就
`exit_sigint()`——`signal(SIGINT, SIG_DFL)` 之后 `kill(getpid(), SIGINT)`，进程由信号终止，父进程
`waitpid` 拿到 `-SIGINT`（`subprocess.returncode == -2`），而不是 130。标记由
`_Py_HandleSystemExitAndKeyboardInterrupt` 在打印 traceback **之前**落下；hook 自己抛出的
`KeyboardInterrupt` 经 `_PyErr_PrintEx` 的递归打印也会落下同一标记，hook 把异常吞掉则不影响。
`SystemExit` 与普通异常两条路径不变。

**启动器**（`jy3.java`）：`reportUncaught` 在原本返回 130 的两个位置改走 `interruptedExit`，记下
静态标记 `unhandledKeyboardInterrupt`；`main` 在 `flushStreams()` 之后、`System.exit` 之前调用
`exitBySigint()`：先 `sun.misc.Signal.handle(INT, SIG_DFL)`，再由平台 `kill -INT <pid>` 投递。
`sun.misc.Signal.raise` 在默认处置装好之后会以「Unhandled signal」拒绝发送，而留着 JVM 自己的
handler 只会走关停序列并以 130 退出，所以信号交给 OS 投递——与参考的 `kill(getpid(), SIGINT)`
是同一个动作。任一步不可用时回退 130（参考在无法自杀时同样返回 `128 + SIGINT`）。

**stdin 入口**：参考在无程序名且 `isatty(stdin)` 为假时，`pymain_run_stdin` → `_pymain_run_repl`
→ `_PyRun_AnyFile`，整个流就是程序；`config_update_argv` 没有程序参数，留下
`sys.argv == ['']`，`__file__ == '<stdin>'`、`__spec__ is None`、`sys.path[0] == ''`。显式 `-` 只把
`argv[0]` 换成 `'-'`。启动器把原来的「`-i` 且无操作数」分支与「无操作数」分支合并：无操作数且
`System.console() == null`（本 JDK 上即 stdin 不是终端）时读 stdin 执行，`-i` 之后照旧交互；有终端
时保持交互提示的具名拒绝。

**子进程状态编码（7 条里 6 条真正的拦路者）**：`PosixSubprocessModule.waitpid` 原把 Java
`Process.waitFor()` 的答案直接 `<<8`，而 JVM 对被信号结束的子进程报 `0x80 + signal`，于是
`WIFEXITED` 为真、`subprocess` 得到 130——即使子进程已经按参考以 SIGINT 自杀。新增
`encodeWaitStatus`：129–192 读作信号（低 7 位），其余左移 8 位。JVM 的约定无法区分「信号终止」
与「程序故意 exit 128+signal」，这一边界与取舍写在方法注释里。

**`-m` 参数面**：`-I` 现在真的把第一项（脚本目录／cwd／空串）从 `sys.path` 拿掉
（`importPath(first, isolated)`），并在 `sys.flags` 报 `isolated=1`、`safe_path`；`PYTHONPATH` 仍读
（本运行时标准库唯一来源），`-E` 仍不应用（同一原因）——两条都仍是具名缺口。`-m` 与 `-c`、脚本
参数、`-I`／`-E`／`-B` 的先后、文案与退出码逐项与 3.14.10 相同（`-I -m name` 得到
`<exe>: No module named name`、exit 1）。

**判据**：`test_runpy` **40 ran／24 ok／0 fail／16 err**（原 17／7／16；参考 40／40／0／0／0），
`TestExit` 七条全绿。剩余 16 err 一字未动，仍是 `RunModuleTestCase`（10）与 `RunPathTestCase`（6）
的 `.pyc`／`__cached__`／legacy pyc 簇，外加 zip import 与 `marshal` 读 code object。`test_json`
保持 **225／224／0／0／1**。六套回归逐数不变：`test_types` 128／124／0／2／2、`test_descr`
163／147／4／4／8、`test_class` 42／39／1／0／2、`test_builtin` 147／−663／1／801／8、`test_re`
166／129／21／12／4、`test_statistics` 400／400／0／0／0。297 名普查 **238／57／2**。

**语料**：`44_stdin_and_interrupt.py` 登记进 `m5Corpus()`，与 `python3.14` **逐字节相同**：无参数
stdin、`-`、`- x y` 的 `sys.argv`／`__file__`／`__spec__`／`path0`，stdin 里 `1/0` 的退出码，
`-I -m`（找不到模块的原文与 exit 1）与 `-E -B -m`，未捕获与 hook 抛出的 `KeyboardInterrupt`
（returncode −2），以及 `kill -INT` 一个睡着的子进程后 `waitpid` 读到 −2 而不是 130。

**门禁**：`env -u PYTHONPATH ./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false`
**BUILD SUCCESSFUL**（8m41s，26 任务：9 executed／17 up-to-date），JUnit 汇总 runtime 749／embedding
583（0 失败 0 错误 0 跳过），`:harness:check` 的 smoke 12/12 PASS、surprises 0。

### 3.34 M5 切片 78：导入缓存走 Jython 路线（不落 `.pyc`）与 zipimport 的完整接口（2026-11-17）

**用户决定**：不产生 CPython 兼容的 `.pyc`。目标不是与 CPython 二进制互通，而是在 JVM 上贴近参考
语义。因此本切片只做三件事：`sys.dont_write_bytecode` 如实报告「不写字节码缓存」、把 zipimport 的
finder/loader 接口补齐、核实 marshal 对 code object 的现状（不改）。

**一、`.pyc` 不再产生，`sys.dont_write_bytecode` 恒 `True`**。运行时本来就没有任何写
`__pycache__` 的代码路径（本切片全量 grep 复核）；此前它把 `-B` 的启动值原样报出（默认 `False`），
与实际行为不符，于是参考测试里 `if not sys.dont_write_bytecode:` 的「写 pyc 再跑编译分支」全都撞在
不存在的缓存上（`FileNotFoundError`）。现在 `sys.dont_write_bytecode` 恒为 `True`、可读可写，
`sys.flags.dont_write_bytecode` 的启动快照恒为 `1`——这正是参考 `-B` 的状态，参考自己的
`test_runpy`／`test_importlib`／`test_importlib.util._ignore_bytecode` 都用这个开关跳过「必须能写
pyc」的分支；**不是把缓存伪装成写成功**。`-B` 仍被接受（值相同）。legacy pyc 分支因此有了可解释的
行为：参考测试自己不再要求磁盘上存在 `.pyc`，用户代码里 `dont_write_bytecode == False` 只表示「你
允许写」，本运行时没有可写的 CPython 产物，也不会写。

**内存缓存**：`PySourceFileLoader` 以「路径＋纳秒 mtime＋size」为键缓存编译结果，同一文件二次导入
不再重新前端编译；文件被改写（任一键变化）就重编。**磁盘缓存待办（具名）**：若以后要像 Jython 2 那
样在源码旁落 `$py.class`，产物名必须是 Jython 风格、且读取侧必须拒绝被当 CPython 字节码；本切片
不做，故没有落盘加速。

**二、zipimport**（新增 `PyZipImporter`，`ZipImport` 由空壳改为真模块）：

- `zipimporter(path)`：只收 `str`；`archive` 是原样路径、`prefix` 以 `/` 结尾；路径逐段向上找到存在
  的文件，不存在/是目录 → `ZipImportError("not a Zip file")`，存在但打不开 →
  `"not a Zip file: '<path>'"`；`repr` 为 `<zipimporter object "archive/prefix">`。
- `find_spec`：只看 `fullname` 最后一段（`pkg.mod` 对 `prefix == ""` 的 importer 返回 `None`，子模块
  由父包 `__path__ = ['archive/pkg']` 派生的 prefix importer 找到）；命中顺序 `__init__.py`、`.py`、
  `__init__.pyc`、`.pyc`；源码给 `PyModuleSpec.located`（`origin` 为 archive 内路径、`cached` 按
  `cache_from_source` 给、包则 `submodule_search_locations = ['archive/pkg']`）；归档里有目录但没有
  `__init__.py` 时给 namespace spec（`origin = None`、`has_location = False`）。
- **归档目录表**：`zipimport._zip_directory_cache` 与 `zipimporter._get_files()` 共用一份，键是归档内
  条目名；归档里没有显式目录条目时按文件名的前缀补 `dir/`（参考 `_read_directory` 的行为），所以
  `_is_dir` 与 namespace 包在「只写了文件条目」的 zip 上也成立。
- **拒绝 CPython 字节码**：只有 `.pyc` 时 `find_spec` 仍给 spec（参考亦然），`get_code`／
  `exec_module` 抛 `ZipImportError`：`cannot run CPython bytecode in '<origin>': this runtime reads
  source, not CPython bytecode cache files`——是 `ImportError` 子类，不是崩溃、不是静默失败。
- **只读归档**：读源码用 `ZipFile` 只读打开、在内存里 `decode_source` + `compileSource`，从不回写；
  语料把归档 `chmod 0444` 后导入，前后成员表与目录内容逐字比较。
- **属性面**：`archive`／`prefix`／`find_spec`／`get_code`／`get_data`／`get_filename`／`get_source`／
  `is_package`／`create_module`／`exec_module`／`load_module`／`invalidate_caches`／`_get_files` 全部
  按参考给；`get_data` 缺键 → `OSError(0, '', key)`。探针与 `python3.14` 对拍只有四处具名差异：
  `_files` 缺失时 AttributeError 的类型限定名（参考 `'zipimporter'`，本运行时
  `'zipimport.zipimporter'`）、pyc-only 的 spec 我们把 `origin` 指向 pyc 而不是 `<unknown>`（为了
  拒绝时能点名）、`spec_from_file_location` 里 `SourceFileLoader` 的 repr（既有差异）、pyc-only 的
  拒绝文案（刻意不同）。
- 另外把 `PathFinder`／`FileFinder`／`WindowsRegistryFinder` 补进 `importlib._bootstrap_external`
  的模块面（参考就放在这里）。此前 `importlib.abc` 断在 `PathFinder` 并被具名为「不补」；现在它推进
  到下一道墙 `_LoaderBasics`（见下），`importlib.abc` 的类层级仍是后续切片的事。

**三、legacy `.pyc` 变成可解释的拒绝**：`spec_from_file_location` 对 `.pyc` 返回
`SourcelessFileLoader` 的 spec（`has_location True`、`cached None`，与参考一致），`PyFileFinder` 在
目录里也认 `.pyc`（源码优先、`.pyc` 其次、`.py` 优先于 `.pyc` 的顺序同参考）；真正执行时
`PySourcelessFileLoader.get_code`／`exec_module` 抛 `ImportError`：
`cannot read CPython bytecode cache '<path>' for <name>: this runtime compiles source, not CPython
.pyc files`。于是「`__pycache__` 下的 `.pyc` 读失败」不再以 `FileNotFoundError` 或
`AttributeError: 'NoneType'` 露面，而是一个点名原因的 `ImportError`。

**四、marshal 的 code object：只核实、不改**。用 `python3.14 -S` 与 jy3 双向对拍四种形态（函数、类
体、带闭包、带异常表）：jy3 的 `marshal.dumps(code)` 全部
`ValueError: unmarshallable object`；`marshal.loads(<CPython 3.14 流>)` 全部
`ValueError: cannot unmarshal code objects: this runtime keeps code in its own form`。**双向都不能
互读**。但 jy3 的 `py_compile` 产物本身是 CPython 可执行的 `.pyc`（前端 `Cpython314Code` 保留了原
始 marshal 流），`python3.14 -S` 能直接运行它——所以不能靠 `py_compile` 兜底 `test_runpy`。是否让
code object 与 CPython marshal 互通，等用户决定；本切片未改一行 marshal 代码。

**判据一：`test_runpy` 40 ran／38 ok／0 fail／2 err**（参考 40／40／0／0／0；切片 77 为
40／24／0／16）。16 err 逐条去向：

| 去向 | 条目 | 原因 |
|---|---|---|
| 转绿 3 | `test_zipfile`、`test_zipfile_error`、`test_main_recursion_error` | zipimport 落地 |
| 转绿 10 | `RunModuleTestCase` 的 `test_explicit_relative_import`、`test_main_relative_import`、`test_run_module`、`test_run_module_alter_sys`、`test_run_module_in_namespace_package`、`test_run_namespace_package`、`test_run_namespace_package_in_namespace_package`、`test_run_package`、`test_run_package_alter_sys`、`test_run_package_in_namespace_package` | 参考自己的 `if not sys.dont_write_bytecode:` 跳过 `make_legacy_pyc` 的编译分支，源码分支全过 |
| 转绿 1 | `test_directory_compiled` | 同上，该用例整段由 `sys.dont_write_bytecode` 守卫 |
| 仍具名不补 1 | `test_script_compiled` | `run_path(.pyc)` 走 `marshal.loads`，`ValueError: cannot unmarshal code objects…`；要过必须读 CPython code object |
| 仍具名不补 1 | `test_zipfile_compiled` | 归档里只有 `__main__.pyc`，本运行时在 `loader.get_code` 抛 `ZipImportError`（点名「不读 CPython 字节码」），runpy 的 `_get_main_module_details` 把它包成 `ImportError: can't find '__main__' module in '<zip>'`（参考在坏 magic 时也是同一句包装） |

**判据二：四套导入相关基线**（都是本切片首次记录）：
- `test_importlib` **217 ran／79 ok／26 fail／106 err／6 skip**（按包递归收集，`test.support` 的
  C 模块 `_testmultiphase` 缺席使 29 个子模块只能 `SkipTest`；`test_lazy`／`test_namespace_pkgs`／
  `metadata.test_api`／`metadata.test_main`／`metadata.test_zip` 五个断在
  `_bootstrap_external._LoaderBasics`，即新的 `importlib.abc` 墙，具名不补）。
- `test_zipimport`：**收集阶段失败**——模块体就 `marshal.dumps(test_co)`，与「不产生 CPython 字节码
  缓存」的路线直接冲突，0 用例可跑。这不是新退化，是 marshal 决定的直接后果，等用户决定。
- `test_zipimport_support`：**收集阶段失败**——`import test.test_zipimport_support` 先 `import
  importlib.abc`，断在 `_LoaderBasics`（同上）。
- `test_marshal`：**收集阶段失败**——模块体 `sys.getsizeof` 缺席（已登记的结构性缺口）。

`test_json` 保持 **225／224／0／0／1**。六套回归逐数不变：`test_types` 128／124／0／2／2、
`test_descr` 163／147／4／4／8、`test_class` 42／39／1／0／2、`test_builtin` 147／−663／1／801／8、
`test_re` 166／129／21／12／4、`test_statistics` 400／400／0／0／0。297 名普查 **238／57／2**，无逐名
变动。

**语料**：`45_zipimport.py` 登记进 `m5Corpus()`，与 `python3.14 -S` **逐字节相同**：zip 内 `import
top`／`import pkg.mod`／namespace 包、`__file__`／`__cached__`／`__path__`、`zipimporter` 的
`archive`／`prefix`／`get_filename`／`is_package`／`get_source`／`get_data`／`get_code`／`find_spec`
（含「只看最后一段」）、`sys.path_importer_cache` 里的 importer 类型、`_zip_directory_cache`、只含
`.pyc` 的包/模块只比较异常类型（文案刻意不同）、`chmod 0444` 的只读归档导入且成员表与目录内容不变、
缺模块的 `ModuleNotFoundError`。

**门禁**：`env -u PYTHONPATH ./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` **BUILD
SUCCESSFUL**（8m 32s，26 任务：10 executed／16 up-to-date），JUnit 汇总 runtime 749／embedding 584
（0 失败 0 错误 0 跳过，`Jy3LauncherTest` 418 例含新语料 `45_zipimport.py`）、
`:harness:check` 的 smoke 12/12 PASS、surprises 0。

### 3.35 M5 切片 79：`test_importlib` 的 err/fail 面（2026-11-17）

**参考怎么走**：`importlib` 的语义面由三块拼成——`Lib/importlib/_bootstrap_external.py` 的装载机
（`_LoaderBasics`／`FileLoader`／`SourceLoader`／`FileFinder`／`PathFinder`）、`Lib/importlib/abc.py`
在这些装载机上装的 `importlib.abc` 层级，以及 `Lib/importlib/resources/` 的读取链（
`spec.loader.get_resource_reader(name)` → `FileReader`／`ZipReader`／`NamespaceReader`）。元数据的发现
则只走 `sys.meta_path`：`Distribution._discover_resolvers()` 取每个 finder 的 `find_distributions`，
`PathFinder.find_distributions` 把它转交给 `MetadataPathFinder.find_distributions`。`abc.py` 在 3.14
是冻结模块，优先 `from _abc import ...` 的 C 形状，缺 `_abc` 才回退 `_py_abc`。

**归因普查（切片入口 `217 ran／79 ok／26 fail／106 err／6 skip`，132 个非绿条目）**：

| 类 | 条数 | 代表用例 | 根因 |
|---|---|---|---|
| A | 125 | `resources.test_read.ReadDiskTests.test_read_bytes`、`test_open.Common*Tests`、`test_resource.ResourceZipTests.test_is_file_exists` | `importlib.resources` 读取链：装载机没有 `get_resource_reader`，`_common.from_package` 回退到 `CompatibilityFiles` 后仍无 reader——89 条 `FileNotFoundError: Can't open orphan path`、15 条 `is_resource`／`is_dir`／`is_file` 断言、11 条内容清单断言、6 条 `CompatibilityFiles.SpecPath.joinpath()` 签名、2 条 `Traversable.read_text(errors=)`、1 条 reader 为 `None`、1 条 `str + PurePosixPath` |
| B | 2 | `resources.test_files.ImplicitContextFiles{Disk,Zip}Tests.test_implicit_files_with_compiled_importlib` | `pathString` 没走 `os.fspath`：`TypeError: expected str, bytes or os.PathLike object, not PosixPath` |
| C | 5 | `resources.test_custom.CustomTraversableResourcesTests.test_custom_loader`、`test_files.Open{Disk,Namespace,NamespaceZip,Zip}Tests.test_traversable` | 缺 `_abc` 使 `abc.py` 走 `_py_abc`：`Protocols with non-method members don't support issubclass()` |
| D | 5 个子模块 | `metadata.test_api`／`test_main`／`test_zip`、`test_lazy`、`test_namespace_pkgs` | 导入期断在 `importlib.abc` 需要的 `_bootstrap_external._LoaderBasics`／`FileLoader`／`SourceLoader`／`AppleFrameworkLoader`；`test_lazy` 另需 `_bootstrap._load_module_shim` |
| E | 29 个子模块 | `builtin/*`、`extension/*`、`frozen/*`、`import_/*`、`source/*`、`test_abc` 等 | `SkipTest: No module named '_testmultiphase'`——CPython ABI 扩展装载机，JVM 结构性做不到，具名不补 |
| F | 63 err＋6 fail | `metadata.test_api.APITests.test_entry_points` 等 | D 解锁后新暴露：`PathFinder` 无 `find_distributions`，`_discover_resolvers()` 为空，全部 `PackageNotFoundError`／空断言 |

**修了什么**（都运行时真做，无空壳、无常量骗断言）：

- **A**：`PySourceFileLoader`／`PySourcelessFileLoader`／`PyZipImporter`／`PyNamespaceLoader` 各补
  `get_resource_reader`；`ImportlibExternal.reader(className, ...)` 从 `importlib.readers` 取
  `FileReader`／`ZipReader`／`NamespaceReader` 并按其构造签名传入 loader（与 module 或 path）。
- **B**：`ImportlibExternal.pathString` 先走 `os.fspath`（即 `PyOS_FSPath`），`__fspath__` 与 `Path`
  都接受；`test_implicit_files_with_compiled_importlib` 的两条由此推进到更深一层（见「仍不补」）。
- **C**：新增 `AbcModule`（Java）与 `abc-bootstrap.py`（资源），把 `_abc` 作为内建模块装进运行时，
  `abc.py` 因此走 C 形状。`_abc_init`／`_abc_register`／`_reset_*`／`get_cache_token`／`_get_dump`／
  `_counter` 按参考；`_abc_register` 用 `issubclass`（参考是 `PyObject_IsSubclass`），不能直接调
  `_abc_subclasscheck`。`_abc_instancecheck`／`_abc_subclasscheck` 这两个检查函数**必须是 Java**：
  参考里它们是 C 函数、不产生 Python 帧，`typing._caller(2)` 才看到 `abc` 而放行；写成 Python 函数会
  多出 `_abc` 一帧，Protocol 的 `isinstance` 仍会误拒。
- **D**：`importlib._bootstrap_external` 按参考补 `_LoaderBasics`（`is_package`／`create_module`／
  `exec_module`／`load_module`）、`FileLoader`（`__init__`／`__eq__`／`__hash__`／`get_filename`／
  `get_data`／`get_resource_reader`）、`SourceLoader`（`path_mtime`／`path_stats`／`_cache_bytecode`／
  `set_data`／`get_source`／`source_to_code`／`get_code`）与 `AppleFrameworkLoader`；
  `importlib._bootstrap` 补 `_load_module_shim`（DeprecationWarning → `spec_from_loader` → 已在
  `sys.modules` 则 `exec`，否则 `load`）。三者都以参考的函数体装成堆类型，`importlib.abc` 才能把
  `exec_module`／`load_module` 取进自己的类体。
- **F**：`PathFinder` 补 `find_distributions` 静态方法，转调
  `importlib.metadata.MetadataPathFinder.find_distributions`，关键字参数如实透传。没有它，
  `sys.meta_path` 上没有任何 finder 能回答元数据发现。

**仍具名不补（不造值）**：

- 2 err：`resources.test_files.ImplicitContextFiles{Disk,Zip}Tests.test_implicit_files_with_compiled_importlib`
  ——它们要读 CPython 自己编译的 `c_resources/__init__.pyc`，本运行时在切片 78 已把这条路径定为
  `ImportError: cannot read CPython bytecode cache ...`；要过必须读 CPython code object，属
  「CPython code object 交换」，与用户挂账的 `.pyc` 路线一起等后续决定，本轮不动。
- 29 个子模块：`_testmultiphase`（C 扩展装载机）。JVM 不能加载 CPython ABI `.so`，`test.support` 在
  导入期自行 `SkipTest`；不写桩、不伪造 `_testmultiphase`。
- `SourceLoader.get_code` 仍不读写 `.pyc`（无自有可读缓存格式）；`_classify_pyc`／`_validate_*_pyc`／
  `_fix_up_module`／`_bless_my_loader`／`_get_supported_file_loaders` 仍缺，均属切片 78 已登记项。
- `sys.getsizeof`、C 扩展装载机、CPython code object 交换：JVM 结构性硬墙，按 `## 4. 明确不做`
  具名，不给假值。

**切片 78 挂账保持不动**：`sys.dont_write_bytecode` 恒 `True`、`py_compile` 的 CPython 可执行产物、
code object 自有形式（`marshal` 双向不互读）——本轮一行未改。

**判据一：`test_importlib` 逐项对比**（同一收集器，包递归）：

| 阶段 | ran | ok | fail | err | skip |
|---|---|---|---|---|---|
| 切片入口 | 217 | 79 | 26 | 106 | 6 |
| A 修后 | 217 | 204 | 0 | 7 | 6 |
| B＋C 修后 | 217 | 209 | 0 | 2 | 6 |
| D 解锁后（新暴露 F） | 304 | 228 | 6 | 63 | 7 |
| **F 修后（本切片终值）** | **304** | **295** | **0** | **2** | **7** |

**判据二**：`test_runpy` 保持 **40／38／0／2**；`test_json` **225／224／0／0／1**。六套回归逐数不变：
`test_types` 128／124／0／2／2、`test_descr` 163／147／4／4／8、`test_class` 42／39／1／0／2、
`test_builtin` 147／−663／1／801／8、`test_re` 166／129／21／12／4、`test_statistics` 400／400／0／0／0。
297 名普查由 **238／57／2** 变为 **239／56／2**：唯一变动是 `_abc` 从 `ModuleNotFoundError` 转为
`OK`（本切片把它变成内建模块），无任何名字退化。

**语料**：新增 `46_importlib_metadata.py` 并登记 `m5Corpus()`，与 `python3.14 -S` **逐字节相同**（普通
`python3.14` 亦相同）：`PathFinder` 在 `sys.meta_path` 上且带 `find_distributions`、`.dist-info` 与
legacy `.egg-info` 的 `distribution`／`version`／`metadata`／`metadata.json`／名字规范化／
`read_text`／`files`／`requires`／`entry_points`／`Distribution.at`、`distributions(path=)`、
`MetadataPathFinder._search_paths`、`Context` 直调、`PathFinder.find_distributions(context=...)` 的
关键字透传、`PackageNotFoundError` 与空名的 `ValueError`。语料开头把参考标准库插进 `sys.path`，并
把 `importlib.__path__` 指向它（本运行时在脚本的路径存在前就建好了内建 `importlib`，参考侧该条目本来
就在，故插入只重复一次）。

**门禁**：`env -u PYTHONPATH ./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` **BUILD
SUCCESSFUL**（8m 5s，26 任务：7 executed／19 up-to-date），JUnit 汇总 runtime **749**／embedding
**585**（0 失败 0 错误 0 跳过，新增语料 `46_importlib_metadata.py` 计入 `Jy3LauncherTest`），
`:harness:check` 的 smoke 12/12 PASS、surprises 0。

### 3.36 M5 切片 80：`sys.dont_write_bytecode` 归位与自有字节码缓存格式（2026-11-17）

切片 79 末尾挂了两条账，用户给出决定：`sys.dont_write_bytecode` 改回参考默认值，`py_compile` 的产物
换成自有 code object 形式。两条都落地，切片 78 的「恒 True」与「产物可被 CPython 执行」一起取消。

**参考怎么走**：`sys.dont_write_bytecode` 是 `PyConfig.write_bytecode` 的活值，`-B` 把它置真，默认假，
程序可以改写；`sys.flags.dont_write_bytecode` 是启动时 `PyConfig` 的只读 structseq 快照，**不随后续赋值
变化**（语料 47 与 `python3.14 -S` 逐字节证实）。缓存写出分两条路：导入系统在
`SourceLoader.get_code` 里按 `sys.dont_write_bytecode` 决定是否 `set_data`，`py_compile` 是显式调用、
不受该开关约束。`SourcelessFileLoader.get_code` 读文件、跳过 16 字节头、`marshal.loads` 载荷。

**改了什么**（都运行时真做，无空壳、无常量骗断言）：

- **决策一**：`PyRuntime` 的 `sys.flags.dont_write_bytecode` 改由 `commandLine.dontWriteBytecode()` 决定
  （原来恒 `1`），`sys.dont_write_bytecode` 同样（原来恒 `True`）。默认 `False`／`0`，`-B` 下 `True`／`1`；
  赋值只改 `sys` 属性，`sys.flags` 保持启动快照 —— 与参考一致，不是漏同步。
- **决策二的接缝**：新增运行时接口 `CodeCacheFormat`（`encode`／`decode`），`PyRuntime` 增加
  `setCodeCacheFormat` 与 `cachePayload`／`readCachePayload`，由 `embedding` 在装编译器旁边一起装
  （`jy3` 与 `PythonInterpreter`）。理由与 `SourceCompiler` 相同：code object 的形状属于造它的前端，
  下层既写不出也读不回。
- **写出**：`ImportlibExternal.payloadOf` 从 `PyCode.marshalStream()` 改为 `PyRuntime.cachePayload`；
  16 字节头一字未动（`MAGIC_NUMBER`、flags、mtime／size 或 hash），所以 `importlib.util.MAGIC_NUMBER`
  与 `test_compileall` 的头校验仍然描述我们写的文件；载荷换成自有形式。`PyCode.marshalStream`、
  `Cpython314Code` 的记录字段、`MarshalReader` 的登记一起删除，不留一条会误导的 API。
- **格式**：新增 `front-cpython314.CodeCacheStream`：标记 `JY3C` + 版本 1 + 全部字段（参数计数、
  栈深、flags、首行、文件名／名字／qualname、三张 byte 表、localsplus 名字与 kinds、常量表、名字表），
  常量按标签递归（`None`／`True`／`False`／`Ellipsis`／int（`BigInteger` 保宽度）／float／complex／
  str／bytes／tuple／frozenset／嵌套 code）。长度读写带剩余字节校验，截断报 `IllegalArgumentException`。
  能被 `code.replace` 造出的 body 也写得出来 —— 它持有全部字段，不像 marshal 流那样只有编译器产物才有。
- **读回**：`PySourcelessFileLoader.get_code`／`exec_module`／`load_module` 不再是点名拒绝，而是读文件、
  校验 16 字节头、交给 `PyRuntime.readCachePayload`，成功则 `PyRuntime.exec`。载荷不是自有形式（含
  CPython marshal 流）仍抛原来的点名 `ImportError`；带自有标记但截断／版本不符则抛点名损害原因的
  `ImportError`，两种失败不混成静默。

**决策一的具名偏差（写进本文件，不用默认值掩盖）**：无论 `sys.dont_write_bytecode` 是多少，本运行时的
导入系统都不写任何缓存 —— 参考在 `False` 时会写 `__pycache__`。这是实现选择，不是「顺手恒 True」：值
如实报告、如实接受赋值，只有「写」这一步没做。后果照实承受，见下面的 `test_runpy` 10 条
`FileNotFoundError`。后续若要让导入系统也落自有格式缓存，需补 `set_data`／`SourceLoader.get_code`
的读缓存分支与失效校验，那是另一片，不在本轮用改默认值来遮。

**判据一：逐项对比切片 79**（同一收集器）：

| 套件 | 切片 79 | 切片 80 | 说明 |
|---|---|---|---|
| `test_runpy` | 40／38／0／2 | **40／28／0／12** | 新增 10 条 err：`RunModuleTestCase` 的 `test_run_module`／`test_run_package`／`test_run_namespace_package`／`test_run_module_in_namespace_package`／`test_run_package_in_namespace_package`／`test_run_namespace_package_in_namespace_package`／`test_run_module_alter_sys`／`test_run_package_alter_sys`／`test_explicit_relative_import`／`test_main_relative_import`。它们先 `__import__` 再 `make_legacy_pyc` 搬 `__pycache__` 里的缓存，本运行时导入不写缓存，故 `FileNotFoundError`；参考靠「会写 pyc」变绿，属口径差，不是本切片改坏的既有行为（这些分支在切片 78 被 `-B` 状态挡住） |
| `test_importlib` | 304／295／0／2／7 | **304／297／0／0／7** | 这 2 条正是 `resources.test_files.ImplicitContextFiles{Disk,Zip}Tests.test_implicit_files_with_compiled_importlib`：它们用 `py_compile` 把整个 `importlib` 包编译成无源 `c_resources`，再靠 `SourcelessFileLoader` 导入。切片 79 的产物是 CPython marshal 流、被点名拒绝；现在写出自有形式、读回并真跑通，是决策二要求的往返，不是断言虚涨 |
| `test_json` | 225／224／0／0／1 | **225／224／0／0／1** | 不变 |
| `test_py_compile` | 34／24／4／6 | **34／24／4／6** | 不变；4 fail／6 err 仍是缺 `_classify_pyc`／`_validate_*_pyc` 与路径过滤器，属切片 78 已登记项 |
| `test_compileall` | 无法导入 | **无法导入** | 收集期即断在 `test.support` 需要的 `_testmultiphase`（C 扩展装载机），跑不了数字，按「若存在」如实记 |

`test_runpy` 的另外 2 条 err 是切片 79 就有的 `test_script_compiled`（`pkgutil.read_code` 用
`marshal.loads` 读 `.pyc`，自有载荷不是 marshal 流 —— 这正是决策二要的）与 `test_zipfile_compiled`
（zip 里找不到 `__main__`）。

**判据二：六套回归逐数不变**：`test_types` 128／124／0／2／2、`test_descr` 163／147／4／4／8、
`test_class` 42／39／1／0／2、`test_builtin` 147／−663／1／801／8、`test_re` 166／129／21／12／4、
`test_statistics` 400／400／0／0／0。297 名普查保持 **239／56／2**，无一名字因降级翻绿。

**语料**：新增 `47_bytecode_cache.py` 并登记 `m5Corpus()`，与 `python3.14 -S` **逐字节相同**（普通
`python3.14` 亦相同）：默认 `False`／`0`、置 `True` 后 `True`／`0`（flags 不快照回写）、置回 `False`；
`dont_write_bytecode` 为真时 `py_compile` 仍写；写出文件的头等于 `importlib.util.MAGIC_NUMBER`、flags
字为 `0`、载荷非空；删掉源文件后从 legacy `.pyc` 无源导入，值与 `SourcelessFileLoader` 一致。
「CPython 读我们产物应失败」与「我们读 CPython `.pyc` 应点名 `ImportError`」是跨解释器断言，差分语料
两边各读各的文件、无法对拍，改由 `Jy3LauncherTest.aBytecodeCacheCrossesInterpretersOnlyAsARefusal`
两个方向各跑一次真进程。

**后续切 `.class` 的回顾项（显式记账）**：本轮只换内容格式，文件名与目录布局不动（仍是
`__pycache__/x.cpython-314.pyc`，头仍用参考 magic）。切到 `.class` 输出时必须回头一起看两件事——
`CodeCacheStream` 是否还需要存在（`.class` 本身就是可执行形式），以及文件是否改成 `$py.class` 一类
Jython 风格名字；届时「头声称是 `.pyc`、内容不是」这个暂时的折衷应随之消失。

**门禁**：`env -u PYTHONPATH ./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` **BUILD
SUCCESSFUL**（8m 28s，26 任务：4 executed／22 up-to-date），JUnit runtime **749**／embedding **587**
（0 失败 0 错误 0 跳过；`Jy3LauncherTest` 421 例，含新增语料 `47_bytecode_cache.py` 与跨解释器用例）、
smoke 12/12、surprises 0。语料与两个 `-c` 片段在脚本里把参考标准库插进 `sys.path` 取 `os`／`py_compile`
（纯 Python 模块，本运行时与其余语料同一条路），门禁清空 `PYTHONPATH` 后仍全绿。

### 3.37 口径更新（M5.3 切片 3，2026-11-20）

本节第 1 节的 297 名普查数字停在切片 80 的 **239／56／2**。当前的同口径实测为
**240／55／2**：唯一变动是 `_functools` 由 `ModuleNotFoundError` 转 `OK`（M5.2 切片 1 的
`aaeefe1` 新增加速器 `partial`／`Placeholder`），逐名 diff 无其他变动。默认原生与 Stage A
在同一构建下逐模块零差异。明细见 [native-frontend.md](native-frontend.md) §6 切片 3。
