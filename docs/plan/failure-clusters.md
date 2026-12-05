# 失败簇排名（363 套执行级普查，2026-11-28）

> 数据来源：[exec-census.md](exec-census.md) 的 363 套执行结果。对其中 **222 套 FAILED** 逐套
> 重跑并解析 unittest 汇总里的每个 `FAIL:`/`ERROR:` 块，取主导异常；**12 套 timeout** 与
> **9 套 crash** 按重跑时最后启动的用例与 Java 层错误单独归簇。
>
> **归簇规则**：一套件只归一个簇，按该套件失败块中占比最高的签名归类；同一套件若还有
> 次要原因（例如 `test_peepholer` 另有 120 个 `_testinternalcapi` 失败），不重复计数。
> 无法归入任何共同机制的 **40 套**单列为「残余」，逐套给出原因，不强行并簇。
>
> 规模合计：**222 + 12 + 9 = 243**，与台账的 `FAILED + timeout + crash` 对齐。
>
> 2026-11-29 M6-p 注：本文是 2026-11-28 的归簇快照。本轮已让 timeout 5 套与 crash 3 套在
> 240s 内打印汇总（§4.1、§5），台账随之变为 **OK 122 / FAILED 230 / crash 6 / timeout 5**；
> 下文各簇的规模数字保留归簇时的口径，未逐簇重算。

## 1. 总览

- 222 套 FAILED 中，**182 套（82%）** 归入 **25 个共同根因簇**；其余 **40 套（18%）**
  是单套件级实现偏差。
- 前 6 大簇（编译期诊断/警告面、容器/迭代/序列协议、codec 注册表与编码表、CPython 私有/内部 API 不可见、数值/比较/哈希语义、POSIX/os 运行时 API 缺口）合计 **74 套**，占 FAILED 的 37%。
- 按性质分：**纯 Python/数据面可修** 6 簇（codecs 13、`sys` 内省 9、时间/locale 5、
  XML 5、unicodedata 3、格式化 2）合计 37 套；**结构性/硬墙** 4 簇（引用计数 9、
  C 内部 API 9、typing 对象模型 7、Java 宿主对象 6）合计 31 套；其余 15 簇 117 套
  是需要逐项对齐的实现面。可修项的具体落点见 §8。

## 2. FAILED 失败簇排名（212 套；M6-r 切片 4 后有 10 个 CJK/ISO-2022 套件转 OK，其余行的占比仍按原 222 套基准，仅第 3 簇按 3/212 修正）

排名按**套件数**；括号内是该套件的失败块数，两者口径不同（一个套件可贡献上千块）。

| 排名 | 簇 | 规模 | 占 FAILED | 代表套件（失败块数） | 根因 |
|---|---|---|---|---|---|
| 1 | 编译期诊断/警告面（切片 7 已扫） | 20 | 9% | `test_compile`（38）、`test_syntax`（1）、`test_warnings`（3） | 切片 7 让所有编译入口跑 AST 预处理（`__debug__`/docstring/match 字面量/`%` 格式化），修 `format_spec` 裸 `Constant` 丢宽度、`single` 模式 `single_compound_stmt NEWLINE` 规则、`~bool` 折叠吞 `DeprecationWarning`，补链式 yield/import 尾逗号/条件表达式缺 else 文案、`for`/`with`/推导式非法目标与参数 `/`、vararg 默认值文案，与 `optimize` 的 C int 转换；14 套转 OK。切片 29 补裸 `Starred` 赋值目标/表达式与 star-unpacking 上限文案（`test_unpack_ex` 转 OK）；切片 30 让类体收集 `self.X = ...` 生成 `__static_attributes__`（`TestStaticAttributes` 与排序用例转 OK）。余量为 `co_consts` 清理/常量折叠、`dis` 操作码编号、位置元数据（`co_code`、peephole、`co_linetable`）、`_testinternalcapi` 与终结时序 |
| 2 | 容器/迭代/序列协议（切片 6 已扫） | 16 | 7% | `test_datetime`（17）、`test_itertools`（11）、`test_set`（8） | `test_datetime` 从 2311 块降到 17：`strftime` 补 `%C/%F/%G/%g/%V/%D/%T/%R/%r/%k/%l` 与 `%Y` 四位补零，`time.tzset()` 按 `TZ` 切换 IANA 与 POSIX 规则字符串；余 12 块为 JVM 自带 tzdata 与系统 ZoneInfo 的版本差（Inuvik 2026 永久 DST、Dublin 负 DST、Tehran/Bogota/Winnipeg 历史换时）+ 5 块 `_datetime` 扩展模块卸载/子解释器内部。`test_itertools` 余 `sys.getsizeof` 布局与元组分配复用（引用计数伪影），`test_set`/`test_dict`/`test_list`/`test_tuple` 余 `__del__` 确定时点与内存布局。已转 OK：`test_shelve`、`test_defaultdict`、`test_iterlen`、`test_dictviews`、`test_contains`、`test_range`、`test_userdict` |
| 3 | codec 注册表与编码表 | 3 | 1% | `test_codecs`（32）、`test_codeccallbacks`（11）、`test_sax`（3） | 注册表/错误回调（M6-r 切片 1/2）、ISO-2022 全变体与 CJK 码表（切片 4）均已落地，10 个 CJK/ISO-2022/codecmaps 套件转 OK。切片 43 让 `UnicodeDecodeError` 按参考接受任意 buffer（bytearray 等复制成 bytes），并让 `surrogatepass` 按 `get_standard_encoding_impl` 只认标准 utf 名、非代理字符即重抛原异常；`test_codeccallbacks` 38 → 11 块。余量为落单代理项 UCS-2 表示硬墙（`test_codecs` 18 个 `test_lone_surrogates` 与 codeccallbacks 的代理对往返）、`unicode_escape` 解码错误/告警、`unicodedata.name` 缺失 |
| 4 | CPython 私有/内部 API 不可见 | 9 | 4% | `test_traceback`（99）、`test_monitoring`（79）、`test_opcache`（51） | `_testcapi`/`_testbuffer` 未提供，`_opcode.stack_effect`、C 调用返回插桩、子解释器 `_interpreters` 无对应实现；切片 3 补 `sys.getsizeof`、`_all_events` 与 `_testinternalcapi` 的若干表/计数探针；切片 14 补 `normalize_path`（复用 `_Py_normpath`）与五个 rare event 计数器，`test_fileutils`、`test_optimizer` 转 OK，`test_capi` 46→134 例（133S）仅余 `_testcapi` 导入错误；切片 27 补 `SyntaxError._metadata` 与顶层打印的关键字拼写建议，`test_traceback` 143→**99**（两个关键词建议用例 44 条清零）。余下为具名硬墙：`test_traceback`（`_testcapi`）、`test_monitoring`（C 调用返回插桩）、`test_opcache`/`test__opcode`（specialization 与逐 opcode 栈效应）、`test_compiler_codegen`/`test_compiler_assemble`（CPython 指令序列/汇编器）、`test_concurrent_futures`（`_interpreters`）、`test_ast`（安装树缺 `test/` 与非 ASCII 标识符 NFKC） |
| 5 | 数值/比较/哈希语义（切片 5 已收口 7/10 套） | 10 | 5% | `test_hash`（13）、`test_int`（3）、`test_math`（52） | 余量为具名硬墙：siphash13 + `PYTHONHASHSEED` 随机化与 datetime 字节哈希（`test_hash`）、`_pylong` mock 实现细节（`test_int`）、`fma`/`hypot` 精度与 `sumprod` 扩展精度/`log2` 精确值/`nextafter(steps=)`/`mtestfile`（`test_math`） |
| 6 | POSIX/os 运行时 API 缺口 | 7 | 3% | `test_posix`（19）、`test_os`（3）、`test_file_eintr`（18） | 切片 13 补 `fchmod`/`chmod(fd)`/`truncate`/`dup2`/`times`/`device_encoding`/`reload_environ`/`spawnv`/`spawnve`/`system`/`_create_environ`/`_path_splitroot_ex`/`_path_normpath`、NUL 路径校验与子进程环境传播，`test__osx_support`、`test_selectors` 转 OK；切片 18 补 `str` 路径的代理项校验（UTF-8 + `surrogateescape`，仅 `U+DC80..U+DCFF` 放行），`test_posixpath` 转 **OK**，并修 `select` 的 `fileno`/超时类型错误（3→2 块）。余量为 17 个 weak-linking 断言（JVM 无弱链接）、`O_EXLOCK`/`O_SHLOCK`、`test_file_eintr` 的 `os.kill` 投递信号、`select.poll`、`os.times_result` 的 structseq 构造/复制细节、`getrefcount` 与 bytes 路径文件名保真 |
| 7 | 引用计数/弱引用/确定性终结 | 9 | 4% | `test_gc`（41）、`test_weakref`（40）、`test_memoryview`（20） | JVM 无引用计数：`sys.getrefcount` 未实现、弱引用/代理提前失效、`__del__`/生成器 `close()` 无确定时点、CPython 的 tuple/对象复用不可观察 |
| 8 | 子进程与解释器 flag | 6 | 3% | `test_c_locale_coercion`（52）、`test_cmd_line`（48）、`test_support`（23） | `Process return code` 与参考不符、`preexec_fn` 不支持、`sys.executable` 身份、venv/ensurepip 子进程链路；切片 15 已落 PEP 540 UTF-8 模式与 `PYTHONIOENCODING`、`PYTHONEXECUTABLE`、`atexit` 重导入/unregister 语义，并把参考安装的 `test/` 包收进 `Lib/`（子进程 `-E` 下可导入 `test.support`），`test_utf8_mode`/`test_osx_env`/`test_atexit` 转 OK |
| 9 | `sys`/`platform` 与构建元数据（切片 12、16 已扫） | 9 | 4% | `test_array`（28）、`test_sys`（18）、`test_platform`（1） | `sys.flags`/`hash_info`/`float_info` 改 structseq、补 `int_info`/`thread_info`、`sys.getsizeof` 逐类型表与 `__sizeof__` 路线、`_stdlib_dir`/`orig_argv`/`_git`/`_is_interned`/`_is_immortal`/`_is_gil_enabled`/`_clear_type_cache`/`_getframemodulename`、`intern` 拒子类已落地；`test_platform` 33E→1E、`test_array` 42E→14E、`test_sys` 23E→5E。切片 16 补 `build-details.json` 安装产物（`test_build_details` 转 **OK**）、`_elementtree.Element.__sizeof__`（`test_xml_etree_c` 转 **OK**）与 `array.array` 的弱引用支持（`test_array` 的 14 个 `test_weakref` 转绿，余 14F 是 `test_free_after_iterating` 的 `__del__` 确定时点硬墙）。余量：`getsizeof` 逐类型精确值、trace/frame、locale、`__del__` 时序与分配上限 |
| 10 | socket/TLS/网络（切片 17 已扫） | 7 | 3% | `test_socket`（31）、`test_ftplib`（9）、`test_imaplib`（6） | 切片 17：`bytes + buffer` 走 `bufferIfAny`、`_socket.socket.timeout` 只读属性、JSSE 主机名不匹配归为 `SSLCertVerificationError`、`fatal alert: certificate_unknown/bad_certificate` 映成 `SSLV3_ALERT_*`、`SSL_shutdown` 读循环容忍已 shutdown 的输入、服务端 `sni_callback` 经 `SNIMatcher` 触发；`test_ftplib`/`test_httplib`/`test_imaplib`/`test_poplib`/`test_urllib2_localnet` 转 **OK**。余量：切片 21 补 `getservbyname`/`getservbyport`/`getnameinfo`、RFC 3542 常量与 socket 的 `get_inheritable`，`test_socket` 降至 7F/12E；余未知 family/fd 校验与 3 条引用计数硬墙（`testRefCountGetNameInfo`/`test_dealloc_warn`/`testMakefileCloseSocketDestroy`）。`test_socketserver` 的 AF_UNIX 数据报是 JDK `DatagramChannel.open(UNIX)` 硬墙（2E） |
| 11 | typing/PEP 695 类型对象 | 7 | 3% | `test_typing`（3F，2 硬墙）、`test_annotationlib`/`test_type_aliases`/`test_type_params`/`test_type_annotations`/`test_genericclass`/`test_genericalias` 全 OK | 切片 22–24 落地 `ForwardRef` 对象模型、`FORWARDREF`/`STRING` 求值与 `is_class`/cell 映射、`type_repr` 模板回退与命名空间 `__repr__` 槽；切片 28 落地下标别名 `__parameters__` 的 `Unpack` 包装、`TypeAliasType` 迭代、默认类型参数顺序校验与 `GenericAlias` 任意 origin 反序列化；切片 29 收口 `test_type_aliases`（函数 globals 保留 dict 子类，`__missing__` 可解析名字）、`test_type_params`（裸 `Starred` 赋值目标报错）、`test_unpack_ex` 与 `test_typing` 的 `ForwardRef.__origin__` 递归。仅余 `test_typing` 的 lazy import 预载与 ParamSpec 弱引用回调两项硬墙 |
| 12 | Java 宿主对象协议面 | 6 | 3% | `test_context`（1）、`test_module`（7）、`test_getpass`（5） | 不可子类化/不可调用、缺 `__qualname__`、不支持上下文管理器协议、`__dict__`/`__init_subclass__` 语义。M6-r 切片 40 收口 `test_context`：`contextvars.py` 改为按参考导入 `_contextvars` 并注册 `Mapping`（不再手写同名包装模块），`Context` 补映射视图名与 `__iter__`/`__len__`/`__contains__`/`__getitem__`、按变量表比较的 `__eq__`/`__ne__`，`Token` 补 `__enter__`/`__exit__`，三个 `_contextvars` 类型拒绝子类化；13 块 → 1，余 `test_reset_with_reentrant_finalizer` 属 `__del__` 确定性终结硬墙 |
| 13 | pickle 协议与宿主对象序列化 | 6 | 3% | `test_ordered_dict`（81）、`test_memoryio`（62）、`test_pickle`（28） | Java 对象与 generator 不可 pickle、`__reduce__`/`__sizeof__`/C 布局缺失、`_io.StringIO` 等 `object.__new__` 限制 |
| 14 | 编译器作用域/闭包 | 6 | 3% | `test_listcomps`（8）、`test_scope`（1）、`test_super`（3）、`test_dynamic`（2）、`test_class`（1）、`test_dictcomps`（2） | 切片 29 修 `exec`/`eval` 命名空间（函数 globals 保留映射、自由变量 code 的 `TypeError`）、`MAKE_CELL` 新建 cell、模块/类体 `global` 声明与类体 `nonlocal` 赋值、内联推导式目标的隐藏 fast local/外层作用域；余 `f_locals` 暴露（4）、类体私有名改写（1）、`__class__` cell（3）、`nested_free` 硬墙、异常位置元数据（2）、内置字典缓存（2） |
| 15 | 行号/trace 事件/位置元数据 | 6 | 3% | `test_bdb`（20）、`test_frame`（18）、`test_sys_settrace`（6） | 断点行号、`settrace`/`setprofile` 事件序列、`co_firstlineno`/异常 `lineno/colno`、frame 属性面 |
| 16 | 导入与字节码缓存 | 5 | 2% | `test_modulefinder`（17）、`test_runpy`（12）、`test_py_compile`（10） | frozen 模块（`__phello__`）、`importlib._classify_pyc`、legacy `.pyc`、zipimport/source loader 行为 |
| 17 | I/O 与 buffer 协议 | 5 | 2% | `test_io`（123）、`test_fileio`（16）、`test_struct`（16）、`test_buffer`（9）、`test_mmap`（2） | `_io` 原始类型/文件描述符语义（NUL 路径、reader 类）、`memoryview`/`struct`/`mmap` 的 bytes-like 转换；切片 30 补 `StringIO.__setstate__`（`test_stringio_setstate` 转 OK）。余量为析构/弱引用/子类化（`CIncrementalNewlineDecoder`、`TextIOWrapper` 重入与编码告警） |
| 18 | 文件系统语义 | 5 | 2% | `test_tempfile`（沙箱下不可测）、`test_genericpath`（OK）、`test_ntpath`（2）、`test_file`（2） | `os.unlink(dir_fd=...)` 等 dir_fd 参数、非 ASCII 路径 rename/copy（`Errno 22`）、目录删除非空、fd/路径校验；切片 18 重测 `test_genericpath` 已 **OK**；切片 31 修 `sendfile` 的 `ENOTSOCK` 回退、`_path_splitroot_ex` 的代理项路径、`utime(None)` 纳秒精度与新建文件 umask，`test_pathlib` 转 **OK** |
| 19 | 时间/locale/时区 | 4 | 2% | `test_strptime`（108）、`test__locale`（3） | `strptime` 格式匹配、`%U`/`%G` 计算、`time.clock_settime`、locale 查询 |
| 20 | XML 解析（pyexpat/minidom） | 5 | 2% | `test_minidom`（OK）、`test_pyexpat`（15）、`test_pulldom`（OK）、`test_xml_dom_minicompat`（1） | 切片 26 收口 `test_minidom`：`ParserCreate()` 默认建新 `intern` 字典（显式 `intern=None` 才关闭）、`StartDoctypeDeclHandler` 先于内部子集声明、新增 `<!ELEMENT>` 的 `ElementDeclHandler` 内容模型元组；`test_pyexpat` 余量为 buffer_text 分块、放大上限、外部 DTD 与声明种类（ATTLIST/NOTATION/未解析实体）顺序 |
| 21 | pty/终端/REPL | 4 | 2% | `test_repl`（16）、`test_pyrepl`（6）、`test_pty`（4） | `openpty` 不可用、`fcntl`/termios 缺失，`pyrepl`/`rlcompleter` 行为偏差 |
| 22 | async/await 语义 | 3 | 1% | `test_builtin`（6）、`test_asyncgen`（28）、`test_contextlib_async`（1） | 切片 25 落地 `PyCF_ALLOW_TOP_LEVEL_AWAIT`：模块/`single` 体在允许顶层 await 时成为 coroutine（`RETURN_GENERATOR`/`POP_TOP` 前缀 + `CO_COROUTINE`），`test_builtin` 168→6（`test_compile_top_level_await` 的 160 条 ERROR 全清）。余量：async generator `asend/athrow` 状态机、`aclosing`；`test_builtin` 余 6 条属 exec/cleanup 其他簇 |
| 23 | `unicodedata` API 缺口 | 3 | 1% | `test_unicodedata`（22）、`test_ucn`（9）、`test_urlparse`（1） | `bidirectional`/`combining`/`decimal`/`digit`/`name`/`lookup`/`decomposition` 未实现（UCD 表未装配） |
| 24 | 字符串格式化 | 2 | 1% | `test_peepholer`（6554）、`test_format`（6） | `%`-format 拒绝整数精度（`'%.d' % 1234` 抛 `ValueError`），complex `__format__` 的精度/宽度未支持 |
| 25 | `inspect` 签名面 | 1 | 0% | `test_inspect`（37） | `inspect.signature` 依赖的 `__text_signature__` 未装配：Java 内置类型的 method/类型无签名文本。M6-r 切片 41 补齐 `itertools`/`io.BytesIO` 系与 `marshal` 行的签名文本，`__init__` 读作 `wrapper_descriptor`，`UNCONVERTED`/`OPAQUE` 方法行按参考收口；488 块 → 42。切片 42 按 `lookup_maybe_method`/`slot_tp_new` 处理已绑定的 `__init__`/`__new__`（`A().call`、`partial`、`partialmethod`），5 个构造 ERROR 块转绿 → **37**；余 32F 为 frame/closure/getsource 与 `typing`/`_thread`/builtins 签名文本，5E 为 `_testinternalcapi`/`faulthandler`/`_tracemalloc` 缺模块与 `__dict__`/`f_locals` 宿主对象面 |
| — | 残余（非共同根因） | 29 | 13% | `argparse`、`re`、`dataclasses`、`doctest` | 各库 repr/参数面/错误文案/协议细节不同，彼此无共同机制；逐套原因见 §3 |

## 3. 残余：单套件级偏差（原 40 套，2026-11-30 M6-p 切片 10 后余 29 套）

> **口径订正（2026-11-30 切片 10）**：此前写的「切片 8 后残余 38→37、切片 9 后 37→34」算术有误。
> 切片 6 的 `test_hmac`、`test_secrets` 已使残余 40→38；切片 8 消解 3 套应为 38→35（原文误写
> 38→37）；切片 9 消解 3 套应为 35→32（原文误写 37→34）。因此切片 9 收尾时残余是 **32 套**，
> 与下表行数一致。切片 10 再消解 `test_plistlib`、`test_bigmem`、`test_quopri`、`test_linecache`
> 四套，并把 34s 内跑完的 `test_logging` 从 timeout 并入，余 **29 套**。
>
> 另有 **13 套**由 timeout/crash 转为 FAILED（切片 1–7：`test_pdb`、`test_exceptions`、
> `test_cmd_line_script`、`test_threading`、`test_code`、`test_pydoc`、`test_email`、`test_xpickle`、
> `test_shutil`、`test_tarfile`、`test_unittest`、`test_coroutines`；切片 12：`test_ssl`），
> 尚未按共同根因重新归簇，也不在下表；它们计入 `FAILED` 总数，但不计入「25 簇 + 残余」的分解。

| 套件 | 失败块 | 原因 |
|---|---|---|
| `test_argparse` | 145 | `argparse.FileType` 返回 Jython `RFile`，与 `_io.TextIOWrapper` 身份/repr 不一致 |
| `test_dataclasses` | 36 | `slots=True` 与 generic alias/`__weakref__` 交互（`origin` 属性缺失） |
| `test_functools` | 36 | `cmp_to_key` 的关键字参数/arity |
| `test_re` | 33 | `re.sub` 非 callable repl、关键字参数、`Match.__getitem__` |
| `test_binascii` | 24 | `a2b_qp`/`b2a_uu` 的参数个数与错误文案 |
| `test_funcattrs` | 16 | 函数对象 `__dict__`/`__qualname__` 等属性面 |
| `test_isinstance` | 14 | `isinstance/issubclass` 对 union/特殊形式的参数校验 |
| `test_enum` | 10 | `StrEnum` 混入与 `in`/迭代协议 |
| `test_call` | 9 | 调用/`**kwargs` 顺序与错误文案不一致 |
| `test_doctest` | 9 | doctest 输出与回溯措辞差异 |
| `test_property` | 7 | `property` 属性错误与 `__set_name__` |
| `test_generators` | 6 | 生成器 doctest 与 `close()` 文案 |
| `test_pprint` | 5 | 递归对象/`defaultdict` 打印 |
| `test_random` | 6 | 大区间/子类参数导致 `MemoryError` |
| `test_unparse` | 6 | `ast.unparse` 输出与名字解析 |
| `test_reprlib` | 1 | `annotationlib` 的 FORWARDREF 注解求值未实现 |
| `test_zlib` | 5 | `zlib` 往返与错误文案 |
| `test_apple` | 4 | `sys._apple_support` 平台钩子未实现，回调期望值不符 |
| `test_mailbox` | 4 | `KeyError` 未按预期抛出 |
| `test_gzip` | 1 | GC 时 `ResourceWarning` 未触发（确定性终结硬墙） |
| `test_lzma` | 2 | `LZMAError` 未按预期抛出（xz-java 整块解码） |
| `test_threading_local` | 2 | `threading.local` 属性名/清理 |
| `test_logging` | 7 | 多进程队列、cyrillic 编码、syslog 重连、退出钩子、本地时区滚动 |
| `test_genexps` | 1 | 生成器表达式 doctest 输出 |
| `test_htmlparser` | 1 | 深度嵌套输入触发 `RecursionError`（Java 正则递归） |
| `test_pep646_syntax` | 1 | `*` 解包 doctest 输出 |
| `test_unpack_ex` | 1 | `*` 解包 doctest 输出 |
| `test_yield_from` | 1 | `yield from` 的异常传播（`ZeroDivisionError`） |
| `test_http_cookies` | 未解析 | 大 cookie 解析触发正则递归 |

> 切片 8 消解：`test_metaclass`（类关键字重复的 `SyntaxError`）、`test_extcall`（`*`/`**`
> 实参错误文案与重复关键字检测）、`test_userstring`（`%((foo))s` 括号配对的映射键）。
> 同时 `test_quopri` 6→2、`test_dict` 15→6（`b2a_qp` 大写转义与 header 模式、`**` 合并）。
>
> 切片 9 消解：`test_smtplib`（str 子类的 `str()` 改走 `str.__str__` 而非 `__repr__`，头折叠
> 恢复正常）、`test_ipaddress`（序列比较的元素相等改用 `PyObject_RichCompareBool`，右端子类
> 的 `__eq__` 优先）、`test_code_module`（`compile()` 对含孤立代理项的 str 源码抛
> `UnicodeEncodeError`）。另补：多重星号赋值与非法增强赋值的 `SyntaxError` 文案。
>
> 切片 10 消解：`test_plistlib`（pyexpat 补 `EntityDeclHandler`，plistlib 据此拒绝 XML 实体
> 声明）、`test_bigmem`（`str.lstrip`/`rstrip` 未删字符时返回原对象）、`test_quopri`（CLI 接受
> `-mquopri`/`-cprint(1)` 的粘连写法）、`test_linecache`（`decode_source` 读 PEP 263 编码 cookie，
> zipimporter 用运行时 cwd 解析相对归档、`__file__` 仍为相对）。`test_source_encoding` 因同一
> cookie 修复转 OK（不属残余簇）。`test_reprlib` 3F→1F、`test_gzip` 2F→1F。


## 4. timeout 失败簇（原 12 套，2026-11-30 切片 12 后余 2 套）

> 2026-11-29 M6-p 逐套重跑并修复：`test_pdb`、`test_exceptions`、`test_cmd_line_script`、
> `test_threading` 四套已在 240s 内打印汇总（转 FAILED，见 §4.1），`test_xmlrpc` 转 OK（切片 3）；
> `test_email`、`test_xpickle` 在 M6-n 切片 23 已消解。
> 2026-11-30 切片 10 复核：`test_logging` 在 email 折叠修复后 34s 跑完（279 例 4F/3E/10S），
> 转 FAILED 并计入残余；`test_zipfile64` 278s 内 **OK**（4 例），仍超 240s 口径，继续记 timeout。
> 2026-11-30 切片 12：`test_ssl` 33.7s 跑完（207 例 41F/27E/33S）转 FAILED；`test_zipfile64`
> 在 `zlib.crc32` 改为 slicing-by-8 后 **193.0s OK**（4 例），转 OK。余 2 套如下。

| 簇 | 规模 | 套件（当前最后用例） | 现象 |
|---|---|---|---|
| 网络/服务器阻塞 | 2 | `test_asyncio`、`test_httpservers` | `test_asyncio` 越过全部 subprocess 用例与命名 FIFO 用例后停在 `test_locks.ConditionTests.test_cancelled_error_re_aquire`（取消发生在条件变量重拿锁时，`raise err` 的异常表落回内层 finally，重跑 finally 后锁不再释放；见 §4.2）；`test_httpservers` 停在 `RequestHandlerLoggingTestCase.test_get`（丢弃的 `HTTPResponse` 无引用计数，keep-alive 连接不关，`shutdown()` 等不到 EOF——§2 排名 7 的硬墙；`test_err` 已过） |


> 2026-11-30 M6-p 切片 11：三套网络/服务器 timeout 联合定位，修掉四处运行时缺陷，阻塞点均
> 后移但仍在 240s 内未打印汇总。
> - `test_ssl` 原先卡在 `test_nonblocking_send`：非阻塞 `SSLSocket.send` 把 channel 切到阻塞后
>   直接写 JSSE，发送缓冲满时无限等待，`SSLWantWriteError` 永远不出现。`sslWrite` 在写前用临时
>   `Selector` 询问 `OP_WRITE`，不可写即抛 `SSLWantWriteError(3)`，与 `SSL_write` 的
>   `SSL_ERROR_WANT_WRITE` 同义。
> - `test_asyncio` 原先卡在 `test_subprocess_close_client_stream`：子进程写已关闭的 fd1 时，
>   `Fds.write` 走 `PrintStream`，`IOException` 被吞，子进程永远收不到 EPIPE。标准 fd 写入后改查
>   `checkError()`，出错抛 `BrokenPipeError`。随后卡在 `test_subprocess_kill`：子进程退出后 stdin
>   的泵仍持有子端 fd，父端永远看不到 EOF；asyncio 的写管道 transport 因此不断开，而
>   `_try_finish` 要求所有管道断开才触发 `connection_lost`。`waitpid` 回收子进程时对 stdin 的
>   保留端调用 `Fds.peerClosed`，可写 fd 在 `readerClosed` 时报告可读（POLLHUP），匿名管道的
>   `fstat` 的 `st_nlink` 改为 0（darwin 上 nlink>0 的 FIFO 不注册 reader trick）。
> - `test_httpservers` 停在 `test_get`，仍是 §2 排名 7 的引用计数硬墙：丢弃的 `HTTPResponse`
>   无法确定时机关闭，keep-alive 连接不关，`shutdown()` 等不到 EOF。
> 台账不变（OK 136 / FAILED 222 / crash 1 / timeout 4），仅记录阻塞点后移。

> 2026-11-30 M6-p 切片 12：命名 FIFO 与 SSL 读边界两处修掉后，`test_ssl` 与 `test_zipfile64`
> 已能收口，asyncio 的阻塞点转到纯事件循环语义。
> - `test_ssl`：`_ssl.c` 里带 buffer 的 `read` 把任何 `len <= 0` 当作缓冲区长度（`read(-1)`
>   无缓冲才报 `ValueError`）；`sslReadInto` 原先对 `length <= 0` 直接回 0，`test_recv_send`
>   的第一个 `read(-1, buffer)` 得空串，断言失败后 `with server` 退出时 handler 仍在等数据，
>   join 挂起。按 `_ssl.c` 分支修正后 207 例 33.7s，41F/27E/33S。
> - `test_zipfile64`：性能根因是 `zlib.crc32` 的逐字节 Java 循环（约 2 ns/octet）：归档写入
>   按整块、读取按 4 KiB 块都要过一次 CRC，6 GiB 规模的写+读因此多出 25s 以上。改为
>   slicing-by-8（八张表、每步八字节）后，6 GiB 写+读从 31.6s 降到 13.7s，四例 193.0s 全绿。
> - `test_asyncio`：命名 FIFO 改为进程内两端共享一个 `Pipe`（`Fds.openFifo`），`os.open` 不再
>   用 `RandomAccessFile` 阻塞在 `O_NONBLOCK` 上；随后停在
>   `test_locks.ConditionTests.test_cancelled_error_re_aquire`。最小复现（`build/scratch` 的
>   `wait_repro.py`）显示 `return` 路径展开外层 finally 时，副本被编进内层 try 的异常表范围：
>   `raise err` 先跳回内层 finally、再被外层 finally 的副本接走，重拿锁后永不放。根因在编译期
>   ——`emitCleanups`/`emitReturnUnwind` 发出的 finally 副本未从当前 try 的 `finallyRange`
>   排除（CPython 是先弹块再发副本，异常归外层）。修复需给 `CodeBuilder.Handler` 加分段范围，
>   列为下一片。
> 台账：OK 136→137、FAILED 222→223、timeout 4→2。

### 4.1 已消解的四套（M6-p）

| 套件 | 根因 | 修复后实测 |
|---|---|---|
| `test_pdb` | `bdb` 走 `sys.monitoring` 后端，运行时的 LINE/回调异常未上报，pdb 从不停止且无限重启程序；空模块也不报 line 0 | 215 例 133F/6E/1S，112s |
| `test_exceptions` | `setrecursionlimit` 只存不执法；`recurse_in_body_and_except` 每层展开又立即下潜，永不返回。`co_linetable` 被 `replace` 成参考紧凑表时内部断言崩溃 | 113 例 33F/1E/13S，13s |
| `test_cmd_line_script` | 交互式 REPL 不写 `>>>`/`... ` 提示符（参考写 stderr），`interactive_python` 等提示符；语句后也不 flush | 49 例 27F，38s |
| `test_threading` | ① GIL 用非公平锁，`gc.collect()` 自旋的守护线程让主线程饿死，退出挂起；② 帧太短（<64 指令）永不触发切换，`interrupt_main` 送不到；③ 缺 `sys._settraceallthreads`，`test_gettrace_all_threads` 留下阻塞线程 | 230 例 15F/11E/26S，47s |
| `test_xmlrpc` | `xmlrpc.client.Error` 写 `__str__ = object.__str__`；`displayed()` 只认 Python 函数，漏掉该重绑定，`ProtocolError` 的 `str` 成空串，`assertRaisesRegex(r"\b400\b")` 失败后连接未关、tearDown 挂起 | 94 例全绿，27.8s |

> 口径同台账：240s 内未打印 unittest 汇总；§4 主表的分组依据是重跑后最后启动的用例名，
> 未做 JVM 栈采样，因此「阻塞」与「超线性耗时」按用例语义区分。

## 5. crash 失败簇（原 9 套，2026-11-30 M6-p 切片 7 后余 1 套）

> M6-p 修复后 `test_code`（`co_linetable`/`CodeType` 断言转 ValueError）、`test_pydoc`
> （zipimporter 对 surrogateescape 路径不再抛 `InvalidPathException`）、`test_symtable`
> （`Symtable.build` 的 `ParseError` 转 `SyntaxError`）三套已能打印汇总；切片 4 又修掉
> `test_resource`（`setrlimit/getrlimit` 改按 `py2rlim_t`/`cInteger` 语义，转 OK）与
> `test_unittest`（`property` 子类实例 `__dict__` 的空值、`return` 从 `for` 套 `with`
> 离开时未先弹迭代器；转 952 例 19F/224E/4S 的 FAILED）。切片 5 修掉 OOM 簇两套：
> `test_shutil`（225 例 8E/81S）、`test_tarfile`（768 例 9F/1E/39S）——`FORMAT_ALONE` 只校验
> properties 字节，普通 tar 头的文件名被当成 ~1 GiB 字典并直接分配。切片 7 消解
> `test_coroutines`。余 1 套：
| 簇 | 规模 | 套件 | Java 层错误 |
|---|---|---|---|
| 大输入/流式压缩 | 1 | `test_zipimport` | `testZip64LargeFile` 在 1g 堆上造 >4 GiB ZIP，`ZlibModule.Compress` 全量缓冲后 `OutOfMemoryError` |

> 切片 7 消解：`test_coroutines` 的 `MAP_ADD` NPE 根因在编译期深度记账——dict 推导式先求
> key 再求 value，key 留在栈上；value 为内联推导式时 `entryDepth` 少计这一层，内层
> `async for` 的异常表深度随之少一，`StopAsyncIteration` 触发 `END_ASYNC_FOR` 后留下 null
> 槽，外层 `MAP_ADD` 读 null 即 NPE。修后 100 例 8F/16E/3S，4s，转 FAILED。

## 6. 每簇完整套件清单

按上表顺序；括号内为该套件的失败块数（unittest 汇总的 `FAIL:` + `ERROR:` 条数，与台账的 F/E 列口径不同：同一方法的多条 `subTest` 会分别计数）。

1. **编译期诊断/警告面（20）**：`test_compile`(38)、`test_patma`(66)、`test_source_encoding`(46)、`test_syntax`(1/26)、`test_grammar`(19)、`test_type_comments`(14)、`test_codeop`(13)、`test_named_expressions`(8)、`test_warnings`(3/6)、`test_string_literals`(5)、`test_flufl`(4)、`test_positional_only_arg`(1/4)、`test_eof`(6)、`test_bool`(1)、`test_future_stmt`(1)、`test_index`(1)、`test_keywordonlyarg`(1)、`test_univnewlines`(1)、`test_utf8source`(1)、`test_tstring`(OK，此前 `tempcwd` 残留导致误报)
2. **容器/迭代/序列协议（16，切片 6 后余 7 套）**：`test_datetime`(17)、`test_itertools`(11)、`test_set`(8)、`test_dict`(3)、`test_tuple`(1)、`test_list`(1)、`test_deque`(1)、`test_sort`(1)、`test_userlist`(1)；`test_shelve`、`test_defaultdict`、`test_iterlen`、`test_dictviews`、`test_contains`、`test_range`、`test_userdict` 已转 OK
3. **codec 注册表与编码表（3）**：`test_codecs`(32)、`test_codeccallbacks`(11)、`test_sax`(3)（M6-r 切片 4 后；`test_codecencodings_{iso2022,jp,cn,kr,hk,tw}`、`test_multibytecodec`、`test_codecmaps_{jp,cn,tw}` 已转 OK）。切片 43 后 `test_codeccallbacks` 余 5F/6E：代理对往返与 `UnicodeError` 字段校验是 UCS-2/宿主对象硬墙，`unicodedata.name` 属第 23 簇
4. **CPython 私有/内部 API 不可见（11，切片 14 后余 9）**：`test_traceback`(99)、`test_monitoring`(79)、`test_opcache`(51)、`test_concurrent_futures`(9)、`test_compiler_codegen`(5)、`test_compiler_assemble`(3)、`test__opcode`(2)、`test_ast`(3)、`test_capi`(1)；`test_fileutils`、`test_optimizer` 已转 OK（切片 14：`normalize_path` + rare event 计数器）；切片 27 关键字建议使 `test_traceback` 143→99
5. **数值/比较/哈希语义（10，切片 5 后余 3）**：`test_hash`(13)、`test_int`(3)、`test_math`(52)；`test_complex`、`test_operator`、`test_float`、`test_fractions`、`test_compare`、`test_numeric_tower`、`test_richcmp` 已转 OK
6. **POSIX/os 运行时 API 缺口（6，切片 19 后余 5）**：`test_posix`(19)、`test_file_eintr`(18)、`test_signal`(12)、`test_os`(3)、`test_select`(2)；`test__osx_support`、`test_selectors`、`test_posixpath`、`test_structseq` 已转 **OK**。第 13 片补齐 `fchmod`/`chmod(fd)`/`truncate`/`dup2`/`times`/`device_encoding`/`reload_environ`/`spawnv`/`spawnve`/`system`/`_create_environ`/`_path_splitroot_ex`/`_path_normpath`、NUL 路径校验与子进程环境传播；第 18 片补 `str` 路径的代理项校验并修 `select` 的 `fileno`/超时类型错误；第 19 片按参考重写 structseq 构造器与未命名字段表。余下为 weak-linking（17 个断言，JVM 无弱链接）、`O_EXLOCK`/`O_SHLOCK`、`test_file_eintr`/`test_signal` 的跨进程信号投递、`select.poll` 与列表在 `fileno` 中缩短的行为、`getrefcount` 与 bytes 路径文件名保真
7. **引用计数/弱引用/确定性终结（9）**：`test_gc`(41)、`test_weakref`(40)、`test_memoryview`(20)、`test_finalization`(13)、`test_weakset`(10)、`test_trace`(9)、`test_enumerate`(8)、`test_thread`(3)、`test_optparse`(1)
8. **子进程与解释器 flag（9，切片 15 后余 6）**：`test_c_locale_coercion`(52)、`test_cmd_line`(48)、`test_support`(23)、`test_audit`(22)、`test_cprofile`(2)、`test_venv`(1)；`test_utf8_mode`、`test_osx_env`、`test_atexit` 已转 OK（切片 15：PEP 540/PYTHONIOENCODING/PYTHONEXECUTABLE/atexit + `Lib/test`）
9. **`sys`/`platform` 与构建元数据（9，切片 16 后余 7）**：`test_array`(14)、`test_sys`(18)、`test_platform`(1)、`test_site`(7)、`test_sysconfig`(6)、`test_descr`(8)、`test_str`(9)；`test_build_details`、`test_xml_etree_c` 已转 **OK**（切片 16：安装产物 `build-details.json`、`Element.__sizeof__`；`array.array` 补弱引用使 `test_array` 的 14 个 weakref 转绿）。余下均为硬墙或环境基线：`test_array` 的 `test_free_after_iterating` 与 `test_descr` 的 `__del__`/子类回收、`test_str` 的 `test_free_after_iterating`/`getsizeof` 结构尺寸、`test_sys` 的 `getsizeof`/frame/trace、`test_platform` 的 `os.fork`；`test_sysconfig` 与该环境的参考安装自身也失败 2 项（`test_get_scheme_names`、`test_sysconfigdata_json`），`test_site` 参考亦失败 3 项，故以匹配参考为准，不计入可 OK 面。
10. **socket/TLS/网络（7，切片 21 后余 2）**：`test_socket`(19)、`test_socketserver`(2)；`test_ftplib`、`test_httplib`、`test_imaplib`、`test_poplib`、`test_urllib2_localnet` 已转 **OK**（切片 17：bytes 接 buffer、`socket.timeout`、证书校验错误分类与 OpenSSL alert 原因串、`SSL_shutdown` 容忍已关闭输入、服务端 SNI 回调）。切片 21 补齐服务查询、`getnameinfo`、RFC 3542 常量与 socket 的 `get_inheritable`。余下：`test_socket` 的未知 family/`fd` 校验与 3 条引用计数硬墙（`testRefCountGetNameInfo`/`test_dealloc_warn`/`testMakefileCloseSocketDestroy`）；`test_socketserver` 的 AF_UNIX 数据报（JDK 不支持 `DatagramChannel.open(UNIX)`）。
11. **typing/PEP 695 类型对象（7）**：`test_annotationlib`/`test_type_aliases`/`test_type_params`/`test_type_annotations`/`test_genericclass`/`test_genericalias` 已 OK；`test_typing`(3F) 只剩 lazy import 预载与 `test_args_kwargs_weakrefs` 两个确定性弱引用硬墙（切片 29 收口 `test_type_aliases` 的 `__missing__` globals 与 `ForwardRef.__origin__` 递归）
12. **Java 宿主对象协议面（6，切片 40 后 `test_context` 余 1 块）**：`test_context`(1)、`test_module`(7)、`test_getpass`(5)、`test_raise`(3)、`test_string`(2)、`test_subclassinit`(2)；切片 40 让 `contextvars.py` 按参考导入 `_contextvars` 并注册 `Mapping`，补齐 `Context` 的映射视图/比较槽、`Token` 的上下文管理器协议与三个 `_contextvars` 类型的不可子类化，余 `test_reset_with_reentrant_finalizer` 属确定性终结硬墙
13. **pickle 协议与宿主对象序列化（6）**：`test_ordered_dict`(81)、`test_memoryio`(62)、`test_pickle`(28)、`test_iter`(14)、`test_collections`(9)、`test_picklebuffer`(1)
14. **编译器作用域/闭包（6）**：`test_listcomps`(8)、`test_scope`(1)、`test_super`(3)、`test_dynamic`(2)、`test_class`(1)、`test_dictcomps`(2)；切片 29 已修 `exec`/`eval` 命名空间、`MAKE_CELL` 与 `global`/`nonlocal` 代码生成、内联推导式目标的隐藏 fast local
15. **行号/trace 事件/位置元数据（6）**：`test_bdb`(20)、`test_frame`(18)、`test_sys_settrace`(6)、`test_sys_setprofile`(2)、`test_setcomps`(未解析)、`test_with`(未解析)
16. **导入与字节码缓存（5）**：`test_modulefinder`(17)、`test_runpy`(12)、`test_py_compile`(10)、`test_frozen`(3)、`test_zipimport_support`(3)
17. **I/O 与 buffer 协议（5）**：`test_io`(123)、`test_fileio`(16)、`test_struct`(16)、`test_buffer`(9)、`test_mmap`(2)；切片 30 起 `StringIO.__setstate__` 已补
18. **文件系统语义（5）**：`test_pathlib` 切片 31 转 **OK**（412 skipped）；`test_genericpath` OK；`test_tempfile` 在沙箱里因删除被回收不可测；余 `test_ntpath`(2)、`test_file`(2)
19. **时间/locale/时区（4）**：`test_strptime`(108)、`test__locale`(3)、`test_time`(3)、`test_strftime`(1)；`test_zoneinfo` 已在切片 20 转 **OK**（内置 `_zoneinfo` 身份 + 非 ASCII TZ 串字节形式报错 + C 缓存布局）
20. **XML 解析（pyexpat/minidom）（5）**：`test_pyexpat`(15)、`test_xml_dom_minicompat`(1)；`test_minidom`、`test_pulldom`、`test_xml_dom_xmlbuilder` 已转 **OK**（分别 133/11/4 例）
21. **pty/终端/REPL（4）**：`test_repl`(16)、`test_pyrepl`(6)、`test_pty`(4)、`test_rlcompleter`(1)
22. **async/await 语义（3）**：`test_builtin`(168)、`test_asyncgen`(28)、`test_contextlib_async`(1)
23. **`unicodedata` API 缺口（3）**：`test_unicodedata`(22)、`test_ucn`(9)、`test_urlparse`(1)
24. **字符串格式化（2）**：`test_peepholer`(6554)、`test_format`(6)
25. **`inspect` 签名面（1）**：`test_inspect`(37)；切片 41 让 `__init__` 以 `wrapper_descriptor` 读出、补 `itertools`/`io`/`marshal` 的文本、按参考区分无签名与不可读行；切片 42 补 `lookup_maybe_method`/`slot_tp_new` 的已绑定 `__init__`/`__new__` 调用语义，5 个构造 ERROR 块转绿；余 32F 为 frame/closure/getsource 与签名文本，5E 为 `_testinternalcapi`/`faulthandler`/`_tracemalloc` 缺模块与 `__dict__`/`f_locals` 宿主对象面

26. **残余（29）**：`test_argparse`(145)、`test_dataclasses`(36)、`test_functools`(36)、`test_re`(33)、`test_binascii`(24)、`test_funcattrs`(16)、`test_isinstance`(14)、`test_enum`(10)、`test_call`(9)、`test_doctest`(9)、`test_property`(7)、`test_generators`(6)、`test_random`(6)、`test_pprint`(5)、`test_unparse`(6)、`test_reprlib`(1)、`test_zlib`(5)、`test_apple`(4)、`test_mailbox`(4)、`test_logging`(7)、`test_gzip`(1)、`test_lzma`(2)、`test_threading_local`(2)、`test_genexps`(1)、`test_htmlparser`(1)、`test_pep646_syntax`(1)、`test_unpack_ex`(1)、`test_yield_from`(1)、`test_http_cookies`(未解析)

> 此外 13 套由 timeout/crash 转来的 FAILED 尚未归簇（清单见 §3 开头，切片 12 加入 `test_ssl`），
> 合计 171 个簇内套件 + 29 残余 + 13 未归簇 = 213 FAILED（M6-r 切片 4 后）。


## 7. 采集与复核说明

- FAILED 的第二遍采集：`jy3 -m unittest test.<name>`，`PYTHONPATH=/tmp/jy3ref`、
  `JY3_OPTS=-Xmx1g`、cwd 为独立临时目录、单套件 300s；逐行解析 `FAIL:`/`ERROR:` 块，
  取块内最后一条未缩进的异常行作为签名。
- 6 套没有可解析签名（`test_fileutils`、`test_genericalias`、`test_http_cookies`、
  `test_setcomps`、`test_tstring`、`test_with`），按单套重跑的直接回溯归类。
- 台账里的两处覆盖沿用：[exec-census.md](exec-census.md) 已把 `test_compile` 按 FAILED 记
  （测试线程内 OOM 但汇总已打印）、`test_unparse` 串行复核后改记 FAILED；本表与台账一致。
- timeout/crash 的套件清单与台账逐一对应；crash 的 Java 错误取自重跑时的 stderr 首行。

## 8. 建议的优先修复顺序（按簇规模 × 可修性）

1. **codecs（3）**：M6-r 切片 1/2 落地注册表/错误回调（`test_codecs` 317→37、
   `test_codeccallbacks` 92→39、`test_sax` 89→3）；切片 4 用参考生成的 CJK 码表补齐
   ISO-2022 全变体，10 个编码/码表套件全部转 OK；余量为 UnicodeError 构造与代理项表示硬墙。
2. **`sys` 内省面（9）**：切片 12 已落地 `sys.getsizeof`、五个 structseq、`int_info`、
   `orig_argv`、`_git`、`_stdlib_dir` 与 `intern`/`_is_interned` 等探针；`test_platform`
   33E→1E、`test_array` 42E→14E、`test_sys` 23E→5E。余量为 `getsizeof` 逐类型精确值、
   trace/frame 事件、locale 与 `__del__` 时序。
3. **`%`-format 整数精度（2 套、6336 条）**：`'%.d' % 1234` 的精度为空/零时按参考输出，
   单点修复即可让 `test_peepholer` 的绝大多数失败消失。
4. **`array.array` 序列槽（container-iter 内 1452 条）**：补 `sq_length`/`mp_subscript` 后
   `bisect` 与 `test_datetime` 的 `IranTest_*` 一并收敛。
5. **`strptime`/`%U`/`%G`（5）** 与 **`pyexpat intern`（5，已由 M6-r 切片 1 落地）**：都是
   参数/表驱动的小面。
6. 结构性项（refcount 9、hostobj 6、internals 11、typing 7）按既有硬墙/政策处理，
   不在本簇表内承诺修复。
7. **数值/比较/哈希语义（切片 5 已收口 7/10）**：复数槽与 `__format__`、int/float/complex 子类
   转换与弃用告警、`int()` 旧式八进制、rich compare 同一性/decline、列表长度短路、`math` 的
   `trunc/ceil/floor`、`loghelper`、`ldexp`、`comb/perm/factorial`、`pow/fmod/remainder` NaN 传播
   已落地。余下三面按独立特性切片推进：siphash13 + `PYTHONHASHSEED` 随机化与 datetime 字节哈希
   （`test_hash`，切片 11 已收口，见第 12 条）、`_pylong` mock 内部委派
   （`test_int`，切片 10 已收口，见第 11 条）、
   `fma`/`hypot`/`sumprod`/`log2` 精确值/`nextafter(steps=)`/`mtestfile`（`test_math`，切片 9
   已收口，见第 10 条）。
8. **容器/迭代/序列协议（切片 6 已扫）**：`strftime` 的 C99/BSD 指令（`%C/%F/%G/%g/%V/%D/%T/%R/%r/%k/%l`）
   与 `%Y` 四位补零、`time.tzset()` 按 `TZ` 切换 IANA 与 POSIX 规则串（含 `Mm.w.d`/`Jn`/`n`
   与 `/time`）已落地，`test_datetime` 2311→17；另补 `islice` 耗尽释放源迭代器、`set`/`frozenset`
   子类 `__slots__` 的 reduce 状态、`_testinternalcapi.dict_getitem_knownhash`、元组的
   gh-139951 惰性跟踪（`gc.is_tracked`）。余量全部为具名硬墙：JVM tzdata 与系统 ZoneInfo 的版本差
   （12）、`_datetime` 扩展模块卸载/子解释器（5）、`sys.getsizeof`/GC 计数与 `__del__` 确定时点
   （refcount 边界）、迭代器结果元组按引用计数复用（分配伪影）。
9. **第 1 簇余量（M6-r 切片 8）**：`test_eof` 与 `test_univnewlines` 已转 OK。
   - `test_eof`：参考的字符串分词器与 file/readline 分词器在 EOF 处不同（前者不动游标，后者先
     `cur = inp = buf`），`tok_continuation_line` 取失败读取后的 `inp`。新增 `lineInput` 分流，
     启动器脚本走 `compileFileBytes`；`exec('\\')` 等字符串面保持原列号。
   - `test_univnewlines`：`PyStream.tell` 改为参考 snapshot 回放（原始八位组 + 字符宽度），
     修正通用换行下每个 CRLF 少算一字节。`test_io`/`test_fileio` 的 tell/seek 面未新增失败。
   - `test_warnings` 余 3 为具名硬墙：子进程 stderr 的终结期 `__del__` 与未关闭文件
     `ResourceWarning` 依赖引用计数时序，JVM 无法在解释器退出时复现。
10. **数值面（M6-r 切片 9，`test_math` 已 OK）**：参考的 `math` 不是 libm 的薄包装，它自带
    Lanczos 的 `m_tgamma`/`m_lgamma`、`vector_norm`、`tl_fma` 三长累加与 `m_sinpi`。照抄这些
    实现后，`test_testfile`/`test_mtestfile` 的数据行（`erf(-0.0)`、次正规 `lgamma`、`gamma`
    溢出边界、`hypot`/`log2`/`atanh`）与 `test_sumprod_stress` 一并转绿。要点：`atanh` 用
    `log1p(x)-log1p(-x)` 取代会舍入成 -1 的商式；`sumprod` 的浮点快路径遇到任一非精确数就
    永久关闭（`finalize_flt_path`）；`gamma`/`lgamma` 的 `absx>200` 与 `140` 分支决定符号零
    和边缘溢出；`fma`/`nextafter(steps=)`/`log2` 各自的拒绝消息与精确分支按参考补齐。
    `test_math` 整体 OK。
11. **`_pylong` 委派（M6-r 切片 10，`test_int` 已 OK）**：`PyLongModuleTests` 用 mock 替换
    `_pylong.int_from_string`/`int_to_decimal_string`/`int_divmod`，断言参考确实经过模块函数。
    三处阈值照抄：十进制字面量 > 6000 位读、30 位 digit 数 > 1000 的十进制写法、除数
    `sizeW > 300 && sizeV - sizeW > 150` 的除法。委派发生在字面量校验与位数上限检查之后，
    模块返回值按参考做类型边界检查（`str`、`int`、长度 2 的二元组），错误消息逐字照抄。
    `test_int` 余 5 skip 是可选 C 模块缺失，非缺陷。
12. **哈希与随机化（M6-r 切片 11，`test_hash` 已 OK）**：`pyhash.c` 的 SipHash13 与 24 字节
    `_Py_HashSecret` 照抄——`PYTHONHASHSEED=0` 全零并关随机化、数字种子走 `lcg_urandom`、
    未设/`random` 走系统随机；`str` 用 UCS-1/2/4 内部字节（非 UTF-8），`bytes`/`memoryview`
    用原字节，空串 0、-1 变 -2；`sys.hash_info` 报 `siphash13`/64/128，`test_datetime_hash`
    因此看到 date/datetime/time 的哈希逐进程变化。余下是参考设计上不可复现的部分：非法种子
    （参考启动期致命，此处回落随机）与地址哈希。
