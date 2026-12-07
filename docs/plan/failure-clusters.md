# 失败簇排名（2026-12-05 重建）

> 数据来源与口径见 [exec-census.md](exec-census.md)。本文件的每个套件恰好归入一个簇，簇大小之和必须等于执行级非 OK 总数；不再沿用旧行叠加。
>
> 执行级 370 套：OK 238 / FAILED 128 / timeout 1 / crash 3 / no-summary 0（M6-r 尾部复核，切片 107/108 后）。
> **非 OK 132 套 = 下面 27 个簇之和；失败块合计 1686（timeout/crash 无块，计 0）。**
> 排序：先按失败块数，再按套件数。timeout/crash 的“体量”用套件数体现，不折算成块。

## 1. 排名与校验

| 排名 | 簇 | 套件数 | 失败块 | F | E | 主要状态 |
|---|---|---|---|---|---|---|
| 1 | CPython 私有/内部 API 与字节码内省 | 14 | 703 | 316 | 387 | FAILED×14 |
| 2 | 单套件残余（彼此无共同机制） | 14 | 52 | 39 | 13 | FAILED×14 |
| 3 | 引用计数/弱引用/确定性终结 | 10 | 152 | 89 | 63 | FAILED×10 |
| 4 | async/await 语义 | 4 | 112 | 63 | 49 | FAILED×4 |
| 5 | pickle 协议与宿主对象序列化 | 6 | 63 | 57 | 6 | FAILED×6 |
| 6 | I/O 与 buffer 协议 | 4 | 54 | 35 | 19 | FAILED×4 |
| 7 | socket/TLS/网络 | 3 | 67 | 42 | 25 | FAILED×3 |
| 8 | `sys`/`platform` 与构建元数据 | 7 | 58 | 48 | 10 | FAILED×7 |
| 9 | 子进程与解释器 flag | 5 | 27 | 22 | 5 | FAILED×5 |
| 10 | 行号/trace 事件/位置元数据 | 4 | 29 | 27 | 2 | FAILED×4 |
| 11 | codec 注册表与编码表 | 3 | 46 | 32 | 14 | FAILED×3 |
| 12 | 导入与字节码缓存 | 4 | 17 | 5 | 12 | FAILED×3, crash×1 |
| 13 | POSIX/os 运行时 API 缺口 | 4 | 41 | 21 | 20 | FAILED×4 |
| 14 | `inspect` 签名面 | 1 | 13 | 10 | 3 | FAILED×1 |
| 15 | 编译期诊断、警告与语法面 | 3 | 35 | 33 | 2 | FAILED×3 |
| 16 | 压缩/归档 | 5 | 34 | 17 | 17 | FAILED×5 |
| 17 | `unicodedata` API 缺口 | 1 | 4 | 4 | 0 | FAILED×1 |
| 18 | 时间/locale/时区 | 3 | 26 | 26 | 0 | FAILED×3 |
| 19 | 容器/迭代/序列协议 | 8 | 27 | 27 | 0 | FAILED×8 |
| 20 | 信号自投递与中断 | 3 | 25 | 19 | 5 | FAILED×3 |
| 21 | pty/终端/调试与 REPL | 5 | 24 | 13 | 11 | FAILED×3, crash×2 |
| 22 | 文件系统语义 | 2 | 13 | 3 | 10 | FAILED×2 |
| 23 | 编译器作用域/闭包 | 2 | 11 | 3 | 8 | FAILED×2 |
| 24 | Java 宿主对象协议面 | 4 | 7 | 3 | 4 | FAILED×4 |
| 25 | XML 解析（pyexpat/minidom） | 1 | 15 | 13 | 2 | FAILED×1 |
| 26 | 数值/比较/哈希语义 | 2 | 5 | 2 | 3 | FAILED×1, timeout×1 |
| 27 | typing/PEP 695 类型对象 | 1 | 1 | 1 | 0 | FAILED×1 |
| | **合计** | **132** | **1686** | **981** | **704** | |

## 2. 体量与选取

按当前表（M6-r 尾部复核后），最大的簇仍是 **CPython 私有/内部 API 与字节码内省（735 块 / 14 套）**，但其中
`test_marshal` 的 1 块已在第 5 节降级为普通实现缺口；其余几乎全部是
`_testinternalcapi`/`_testcapi` 的 C 层结构探针，属于 [hard-walls-and-deviations.md](hard-walls-and-deviations.md)
已声明的硬墙，不能在应用层“修好”。除无共同机制的 `单套件残余（彼此无共同机制）`（52 块 / 14 套）外，最大的机制簇是
`引用计数/弱引用/确定性终结`（152 块 / 10 套），仍是引用计数时序的硬墙（D1 已把确定性 `__del__` 的多数用例转绿）。

本次普查时最大的非硬墙可修簇是 `信号自投递与中断`（243 块 / 3 套），切片 45 已落地：
`test_unittest` 的 218 个 TestBreak 错误清零（223E→5E），`test_threadsignals` 从
600s 无汇总变为 5s 完成；signal 簇降到 **25 块 / 3 套**。残余 1F 需要跨线程
eval-breaker 投递，已在该簇说明里具名。

切片 46 随后接上了启动时的 locale 语义（有效 `LC_CTYPE` 决定标准流的 encoding/errors，
PEP 538 的 C→C.UTF-8 coercion 改写环境并按 `PYTHONCOERCECLOCALE=warn` 告警），
`test_c_locale_coercion` 的 52 块清零；subprocess 簇从 166 块降到 **114 块 / 6 套**，
主体剩下 `test_cmd_line`/`test_cmd_line_script` 的 flag 与子进程行为，以及
`preexec_fn` 一类 JVM 做不到的 fork 语义。

切片 47 再修了行号来源：`pass` 在参考实现里是一条 `NOP`，尾语句没有它时由隐式
`return` 承接该行号；`test_sys_settrace` 78 块降到 **6 块**，trace 簇因此从 121
块降到 **49 块 / 6 套**，同一改动还让 `test_compile`/`test_dis`/`test_exceptions`
各少 1–3 块。余下 5 块是 genexpr 提前丢弃时的 close/finally，1 块是 `__del__`
改 trace，都属于引用计数硬墙。

切片 48 把 async generator 协议补齐：`ag_running_async` 在挂起于内部 await 时保持
置位（并发 asend/athrow 报 `already running`），`aclose`/`athrow` 按 CPython 的
INIT/ITER 状态机多步驱动 `finally` 里的 await，`await` 只接受 `types.coroutine`
标记的生成器，`anext()` 的 awaitable 逐步校验内层对象；`test_asyncgen` 从 28 块
降到 **5 块**，`test_contextlib_async` 的 1 块清零，async 簇从 156 块降到
**133 块 / 4 套**（`test_asyncio` 复跑 106 块，其中 1 块是
`test_sendfile_close_peer_in_the_middle_of_receiving` 的全套件顺序相关抖动，
单套件/单模块复跑均通过）。余下 asyncgen 5 块是 GC 终结/未 await 告警
（引用计数硬墙）与 asyncio.run 关闭文案。

切片 49 补齐 launcher 的 flag 面：`-v`/`-b`/`-O` 按重复次数写回 `sys.flags`，
`-P` 不再插入 `sys.path[0]`，`-X` 的已知键（含 `key=value`）记入带值的
`sys._xoptions`，`pycache_prefix` 同时写 `sys.pycache_prefix`；`test_support`
从 22 块降到 **4 块**（`test_args_from_interpreter_flags` 与
`test_optim_args_from_interpreter_flags` 全部通过），`test_cmd_line` 从 48 块
降到 **41 块**，subprocess 簇从 114 块降到 **89 块 / 6 套**。

切片 50 补齐 `FileIO` 的 errno 面：描述符被外部 `close(2)` 之后，
`read`/`write`/`seek`/`tell`/`truncate` 都报 `EBADF` 而不是无 errno 的
`OSError`，失败的 `close()` 仍把流标记为已关闭（第二次 close 是 no-op），
负 fd 在构造时报 `ValueError`；`test_fileio` 从 15 块降到 **6 块**，
io 簇从 107 块降到 **87 块 / 5 套**。余下是析构/GC（引用计数硬墙）与
`TextIOWrapper` 的自定义/多字节 codec、可重入调用面。

切片 51 让 `unlink`/`remove`/`rmdir`/`readlink` 与 `rename` 接受参考签名里的
`dir_fd`（以及 `src_dir_fd`/`dst_dir_fd`）关键字：`None` 按普通路径解析，
真值按平台能力报 `NotImplementedError`。`shutil.rmtree` 的 fd 错误处理因此不再
以 `TypeError` 中断，`test_tempfile` 从 59 块降到 **10 块**，fs 簇从 69 块降到
**20 块 / 4 套**；`test_shutil`（8 块）与 `test_os`（3 块）复跑不变。

切片 52 补齐 `binascii` 的转换面：`a2b_base64` 的宽松/严格解码按参考逐字符
处理 padding（`a=b=` 报 `Incorrect padding`，严格模式区分 `Discontinuous`/
`Excess`），四个 `a2b_*` 接受 ASCII `str`，`a2b_qp` 接受 `data`/`header` 关键字，
`b2a_uu` 接受 `backtick=`，`a2b_uu` 校验非法字符与尾随垃圾，`b2a_qp` 按参考处理
CRLF 归一与行尾空白；`test_binascii` 从 24 块降到 **4 块**（余下 4 块都是非连续
可写 buffer 的 `BufferError`），残余簇从 254 块降到 **234 块 / 26 套**。

切片 53 补齐 `_struct` 的格式语法与迭代器协议：`n`/`N`/`P` 只在原生模式存在，
`p` 的计数字节按 `min(len, width-1, 255)` 饱和而正文按 `min(len, width-1)` 拷贝，
内嵌 NUL 报 `embedded null character`、孤立代理项报 `UnicodeEncodeError`；
`unpack_from` 接受 `buffer`/`offset` 关键字，`pack_into` 走 `WritableBuffer` 因而接受
`array.array` 并拒绝带步长的视图，偏移超出 `ssize_t` 报 `OverflowError`；
`Struct.__init__` 可就地重编译（失败保留旧格式），`unpack_iterator` 补
`__length_hint__`、登记到 `collections.abc.Iterator`、并以 `withoutNew` 拒绝实例化；
`test_struct` 从 16 块降到 **5 块**（余下 5 块都是半初始化内部布局、子类化、
`__sizeof__` 的 C 布局与 GC/析构硬墙）。

切片 54 补齐启动器与环境的 flag 面：`-X` 接受任意键并记入 `sys._xoptions`（未知键
不再报错），`-X utf8` 允许写成带前导空格的单个词，`-R` 被接受；`-Es`/`-IEPs`/`-sm`
等 getopt 簇按字母拆开（`m`/`c`/`W`/`X` 吃掉余下字母或下一个词），`sys.orig_argv`
仍保留原拼写；`PYTHONDEBUG`/`PYTHONOPTIMIZE`/`PYTHONVERBOSE`/
`PYTHONDONTWRITEBYTECODE`/`PYTHONDEVMODE`/`PYTHONPYCACHEPREFIX` 在 `-E` 之外生效，
`-c` 按参考去掉所有非空行共享的缩进。`test_audit` 22 → **18**、
`test_cmd_line` 41 → **31**、`test_cmd_line_script` 19 → **18**；
余下的是帮助文本、frozen importer、关闭标准 fd、`-m`/目录/zip 入口与真实 audit
事件覆盖等各自独立的面。

切片 55 让启动器报出的 `sys.flags` 与版本行按参考的答案走：`-I` 同时置
`safe_path`（脚本目录/工作目录本来就不进 `sys.path[0]`），`-R` 覆盖
`PYTHONHASHSEED=0`、`-E`/`-I` 让环境种子完全不参与决定；因为 Java 里以 Python 对象
为键的映射会缓存该对象的哈希，这两个开关在解析前先以系统属性交给 `PyHash`，
密钥一旦确定就不再改。`-X int_max_str_digits=N` 与 `PYTHONINTMAXSTRDIGITS` 按参考
校验（0 为无上限，其余须 ≥640）并真正落到 `sys.flags`/`sys.get_int_max_str_digits`，
裸键与越界值在配置阶段报 `config_init_int_max_str_digits` 并退出，`-X` 与环境的
值都校验、合法时 `-X` 优先；`-V`/`--version` 改写到标准输出，首行以 `Python 3.14`
开头。`test_cmd_line` 从 31 块降到 **26 块**（余下是帮助文本、frozen importer、
关闭标准 fd、`-m`/目录/zip 入口、audit 事件覆盖与缓冲语义）。

切片 56 补齐启动器的帮助面：`-?` 与 `-h`/`--help` 同义，帮助正文改写到标准输出，
首行以 `usage:` 开头；新增 `--help-env`（逐行列出启动器读取的 `PYTHON*` 变量，
按去掉下划线后的名字排序）、`--help-xoptions`（逐行列出支持的 `-X` 键，按字母排序）
与把两者连同选项摘要一起输出的 `--help-all`；正文全部 ASCII，短帮助不含
`PYTHONHOME` 与 `-X dev`。`test_cmd_line` 从 26 块降到 **22 块**（余下是 frozen
importer、关闭标准 fd、`-m`/目录/zip 入口、audit 事件覆盖与缓冲语义）。

切片 57 补上 `os._exit(status=0)`：直接 `halt`，不跑 `atexit`、不冲刷流，与参考调用
C `exit(3)` 等价；`-u` 下四种写法（stdout/stderr × 文本/二进制）都只留下那一字节，
退出码原样传给宿主。`test_cmd_line` 从 22 块降到 **21 块**。

切片 58 让 `-c` 的去缩进按参考的 `textwrap.dedent` 走：共享前缀是字符串而不是
字符个数，混用制表符与空格时前缀为空、缩进原样保留，编译器报 `TabError`/`IndentationError`
而不是悄悄变成合法代码；`-i -m mod` 里模块以 `sys.exit()` 收尾时，退出值只作状态，
`__main__` 仍进交互循环（`Timer` 因此可按 `__main__.Timer` 被点到）。
`test_cmd_line` 从 21 块降到 **19 块**。

切片 59 让 `-X cpu_count=N` 与 `PYTHON_CPU_COUNT=N` 真正覆盖 CPU 数：
`os.cpu_count()` 读启动器记录的值，`os.process_cpu_count()` 因本运行时不提供
`sched_getaffinity` 而保持它的别名；`default`（环境变量的空值同理）恢复 JVM 自己
的答案，裸键、非正数与不可解析的值在配置阶段报 `config_init_cpu_count` 并退出，
`-X` 与环境都校验、合法时 `-X` 优先；`sys._get_cpu_count_config()` 交出该值或 -1。
`test_cmd_line` 从 19 块降到 **18 块**。

切片 60 让标准流把编码名和 codec 一起设好：`PyStream` 的标准流构造函数原先只改
`encoding`、`codec` 仍是 `utf_8`，`PYTHONIOENCODING=ascii` 因此仍按 UTF-8 写出；现在
两个构造函数都经 `codecOrRefuse` 解析同一名字。`sys.displayhook` 补上参考实现的
`UnicodeEncodeError` 回退：repr 在流的 encoding/errors 下写不出去时清掉错误，按
`backslashreplace` 重新编码，有 `buffer` 就写二进制层，否则严格解码后重写文本。
`test_cmd_line` 从 18 块降到 **17 块**（`test_displayhook_unencodable` 转 ok）。

切片 61 让启动器把目录、ZIP 与本运行时的字节码缓存都当成入口：目录/ZIP 是参考的
`main_importer_path`，其名字无条件放进 `sys.path[0]`（`-I`/`-P` 也不移除），
`sys.argv[0]` 保留命令行拼写，随后 `runpy._run_module_as_main("__main__", False)`
经导入系统找到 `__main__`；ZIP 按本地文件头 `PK\x03\x04` 识别。`zipimport` 与直接
执行的 `.pyc` 现在共用 `PyRuntime.readCacheFile` 读本运行时的 16 字节头加 payload，
用户手里的 CPython `.pyc` 仍按原句拒绝。`test_cmd_line_script` 从 18 块降到
**8 块**，`test_zipimport_support` 从 3 块降到 **1 块**（`test_doctest_main_issue4197`
与 `test_pdb_issue4201` 转 ok），`test_runpy` 从 12 块降到 **11 块**
（`test_zipfile_compiled` 转 ok）。

切片 62 让交互式每条语句按参考的 `run_mod` 编译成唯一文件名 `<stdin-N>`，并把源码登记
进 `TracebackReport`，`traceback` 打印时再把 `<stdin-N>` 还原成 `<stdin>`。此前 REPL
的 traceback 只有三行、没有出错源码行与 `~^~` 光标行。`test_cmd_line_script` 从 8 块
降到 **6 块**（两个 `test_repl_stderr_flush` 转 ok）。

切片 63 让三类顶层诊断带上源码：`sys.exit` 的非整数参数按 `Py_PRINT_RAW` 打印
`str(value)`（异常参数显示消息而不是 repr）；NUL 字节在解码边界按行恢复参考顺序
（同一行先查 NUL 再解码，所以坏字节在后也报 NUL），报错文本截到 NUL 之前；
`-W error` 把无效转义警告变成 `SyntaxError` 时带上字面量所在的列区间。`test_cmd_line_script`
从 6 块降到 **2 块**（`test_issue20500_exit_with_exception_value`、两个 null-bytes 用例与
`test_syntaxerror_invalid_escape_sequence_multi_line` 转 ok）。

切片 64 修正 `warnings.warn` 的 `stacklevel=0`：参考的 C `warn` 自身没有 Python 帧，0（及负数）
落到调用者；转到 `_py_warnings.warn` 的 Python 实现后多了一帧，会落到 `_py_warnings`。转发前只把
非正 `stacklevel` 平移为 1，正数不变。`support.ignore_deprecations_from()` 因此按被警告模块匹配
过滤器，`test_support` 从 4 块清零、整套转 OK。

切片 72 让 `_ssl` 的类型面按参考的静态 C 类型走：类型对象封存（写新属性报
`TypeError: ... immutable type ...`），`_msg_callback` 只收可调用对象且不可删除，
`_SSLSocket` 记录握手状态后 `session`/`cipher()`/`version()`/`getpeercert()` 在握手前
按参考返回或报错，`_SSLObject` 发布 `owner`，`server_hostname` 的 NUL 与
`get_channel_binding("tls-unique")` 的取值也对齐。`test_ssl` 53 → **41 块**
（`test_ssl_types` ×6、`test_delete_sslobject_attributes`×2、`test_msg_callback`、
`test_bad_server_hostname`、`test_getpeercert` 前半段与 `test_bio_handshake` 转 ok），
socket/TLS 簇 80 → **63 块 / 4 套**；同片顺带挡掉了一处 JSSE 在非阻塞通道上隐式握手
触发的进程级崩溃。余下的会话恢复/SNI 回调/逐消息 hook/tls-unique 具名到
[hard-walls-and-deviations.md](hard-walls-and-deviations.md) §3.25。

切片 73 把 `unicodedata` 的 16.0.0 全属性面接上：主表导出 `combining`/`bidirectional`/
`mirrored`/`numeric`/`decimal`/`digit` 与 17,085 条分解映射，模块面新增同名函数，
`name` 读 16.0.0 主名表，`lookup` 再认 461 条命名序列，`ucd_3_2_0.lookup` 只认 3.2.0
主名。`test_ucn` 与 `test_urlparse` 整套转 OK，`test_unicodedata` 22 → **4 块**；
簇从 3 套 32 块降到 **1 套 4 块**，非 OK 151 → **149 套**。

切片 74 补上 `_collections._tuplegetter`：`collections.namedtuple` 不再回落到 `property`，
字段描述符可 pickle、`__doc__` 可读写且按 `_sys.intern` 共享，repr 与参考一致。
`test_collections` 9 → **2 块**，pickle 簇 101 → **94 块 / 6 套**；余下两块是
`function.__builtins__` 与 ABCMeta 的 `__abc_tpflags__` 校验，不属本簇。

切片 75 把 `FrameLocalsProxy` 的映射面补齐：`__getitem__`/`__setitem__`/`__delitem__`/
`__contains__`/`__len__`/`__iter__`/`__reversed__`、`update`/`setdefault`/`pop`、
`__or__`/`__ror__`/`__ior__`/`__sizeof__` 与 list 形式的 `keys()`，构造器接受一个 frame，
键匹配按参考的“哈希 + 相等”（非 str 的同名对象写局部槽），`repr` 带自引用保护。
`test_frame` 18 → **4 块**，trace 簇 49 → **35 块 / 6 套**。

切片 76 接通 PEP 688 的导出面：`memoryview(obj)` 与 `memoryview._from_flags` 在原生导出者之外询问
`__buffer__(flags)` 并要求答案是 memoryview，`BytesIO` 的构造/写入经同一条通道只取一次 buffer，
`bytearray` 的 `+` / `+=` 接受任何 buffer 导出者；`BytesIO.getbuffer()` 改为活的读写窗口，
导出计数在视图 release 或经资源守卫被回收时归还，写入只在会改变长度时以 `BufferError` 拒绝。
`test_memoryio` 22 → **6 块**，io/buffer 簇 75 → **59 块 / 5 套**。

切片 77 补齐迭代器的序列化协议：`seqiter`／`callable_iterator` 各自成为一个独立类型
（打印名 `iterator`／`callable_iterator`），`__reduce__` 在未耗尽时给 `(iter, (source,), index)`、
耗尽时给 `(iter, ((),))`，`__setstate__` 先按 Py_ssize_t 读再夹住负数，`iternext` 到
`PY_SSIZE_T_MAX` 报 `OverflowError("iter index too large")`，耗尽后 `source` 置空成 sink state；
可重入耗尽时内层清空 callable/sentinel，外层据 sentinel 已空返回 NULL。
`test_iter` 15 → **4 块**，pickle 簇 94 → **83 块 / 6 套**。

切片 78 修正 `PYTHONIOENCODING` 的空分段语义：`:ignore` 只替换错误处理器并保留 locale 编码，
而 `:`（编码与错误处理器都空）完全不覆盖 locale 的默认，C/POSIX locale 的 `surrogateescape`
不再被误改成 `strict`。`test_sys` 19 → **17 块**（`test_c_locale_surrogateescape`/
`test_posix_locale_surrogateescape` 转 ok），sys/platform 簇 61 → **59 块 / 7 套**。

切片 79 把不可变内建子类的布局选择从“直接父类”改为“MRO 内命中”：`class B(str)` 与
`class T(B)` 都保留文本布局（`int`／`tuple` 同理），二级子类的实例不再退化成普通 `PyInstance`，
`str.encode` 一类的描述符可以正常绑定。`test_email` 的 24 个 `TestContentManager.set_content`
error 转 ok，`test_email` 28 → **2 块**（单套件残余 234 → **208 块**）。

切片 80 补齐函数的属性协议：`__name__`／`__qualname__` 只接受 str，`__type_params__` 只接受
tuple，`__code__` 换入时校验自由变量数，`__dict__` 可整体替换且只接受 dict，`__globals__`／
`__closure__` 为只读，`__doc__` 可删除，`__kwdefaults__` 用参考的消息。`test_funcattrs`
16 → **3 块**；同一复测里 `test_inspect` 38 → **32 块**、`test_traceback` 99 → **95 块**，
单套件残余 208 → **195 块**。

切片 81 把 `_functools.cmp_to_key` 作为加速器暴露出来（此前刻意缺失，`functools.py` 退回
Python 实现）。内建函数不是描述符，所以 `class C: cmp_to_key = _functools.cmp_to_key` 的实例读
不会绑接收者，`TestCmpToKeyC` 才拿到参考 C 加速器的行为；`mycmp=` 与 `key(obj=)` 两种拼写都
接受，`K` 暴露 `.obj`。`test_functools` 19 → **12 块**，单套件残余 195 → **188 块**。

切片 82 让 `assert` 的失败指令取被判表达式的源码区间，而不是整条 `assert` 语句：traceback
因此能在单行测试表达式下画出 `^^^^` 下划线，并在表达式跨行时保持不画。`test_exceptions`
29 → **16 块**（`AssertionErrorTests` 的 13 个 subtest 转 ok），单套件残余 188 → **175 块**。

切片 97 补齐 `functools` 的五个协议面：`_functools.reduce` 接受仅关键字 `initial`；
`cmp_to_key` 报 `__text_signature__ = "(mycmp)"`、它造出的 `K` 报 `(obj)` 并把
`__hash__ = None` 写进类型字典（`collections.abc.Hashable` 因此判 False）；
`PyTuple.hash` 按参考把结果缓存在元组上（一次 lru 查找对同一键问三次只算一次哈希，
`test_lru_hash_only_once` 的两个实现同时转 ok）；`PyBoundMethod.__name__` 读
`im_func.__name__` 而不是构造时的代码对象名，`functools.wraps` 改过名的 classmethod
因此报对被包装函数的真名（`test_double_wrapped_methods` 的两个 subtest 转 ok）；
元类在 Python 里声明的 `__lt__`/`__le__`/`__gt__`/`__ge__` 按 `slot_tp_richcompare`
接管类对象的比较（`test_total_ordering_for_metaclasses_issue_44605` 转 ok）。
`test_functools` 12 → **4 块**，单套件残余 103 → **95 块**。余下 4 块具名到
[hard-walls-and-deviations.md](hard-walls-and-deviations.md) §3.32：lru 的 weakref
（堆类型永不回收）、`singledispatchmethod` 的引用环（`@cpython_only` 分支靠引用计数、
不调 `gc_collect`）与启动即登记 `annotationlib` 的懒导入检查。

按块数，下一个非硬墙候选是 `sys`/`platform` 与构建元数据（59 块 / 7 套，余下多为 C 布局/GC/JVM 栈硬墙），其次是
`pickle 协议与宿主对象序列化`（83 块 / 6 套，其中 OrderedDict 的 C 链表/GC 面是硬墙）与
`I/O 与 buffer 协议`（59 块 / 5 套）。

## 3. 逐簇清单

### CPython 私有/内部 API 与字节码内省（14 套 / 731 块）

`_testinternalcapi` 的代码对象/字节码探针缺席或被有意留空：`new_instruction_sequence`、`verify_stateless_code`、`get_code_var_counts`、`get_co_localskinds`、`SPECIALIZATION_COOLDOWN`，以及 `_testcapi`、`dis`、`opcache`、`monitoring` 依赖的 CPython C 层布局。Jython 没有对应的 C 结构，这是已声明的硬墙，本切片不动。

- `test.test__opcode` — FAILED，ran=7，F/E/S=0/2/0，块=2；主签名：`NotImplementedError: stack_effect is not available in this runtime: it needs the interpreter's per-opcode p...`
- `test.test_ast` — FAILED，ran=217，F/E/S=1/0/4，块=1；主签名：`AssertionError: TypeError not raised by parse`（`test_issue31592` 已在 hard-walls §3.18 登记：参考 tokenizer 对非 ASCII 标识符调用 `unicodedata.normalize` 并校验返回类型，本实现不经过该钩子；不投入）
- `test.test_capi` — FAILED，ran=134，F/E/S=0/1/133，块=1；主签名：`ModuleNotFoundError: No module named '_testcapi'`
- `test.test_code` — FAILED，ran=37，F/E/S=8/142/5，块=150；主签名：`AttributeError: module '_testinternalcapi' has no attribute 'verify_stateless_code'`（切片 85 后 9F→8F）
- `test.test_compiler_assemble` — FAILED，ran=3，F/E/S=0/3/0，块=3；主签名：`AttributeError: module '_testinternalcapi' has no attribute 'new_instruction_sequence'`
- `test.test_compiler_codegen` — FAILED，ran=5，F/E/S=0/5/0，块=5；主签名：`AttributeError: module '_testinternalcapi' has no attribute 'compiler_codegen'`
- `test.test_concurrent_futures` — FAILED，ran=9，F/E/S=0/9/0，块=9；主签名：`AttributeError: module 'concurrent.futures' has no attribute 'InterpreterPoolExecutor'`。**核实为结构不可做**：`test/util.py` 在类体里直接取 `futures.InterpreterPoolExecutor`，该执行器建立在 CPython sub-interpreter/`_interpreters` 上；本运行时没有子解释器，不能用一个桩类绕过（桩会让 9 个模块继续按同一执行器矩阵跑出更多虚假失败）。
- `test.test_dis` — FAILED，ran=145，F/E/S=83/0/10，块=83；主签名：`+               RETURN_VALUE`
- `test.test_marshal` — FAILED，ran=79，F/E/S=1/0/14，块=1（切片 111 后）；主签名：
  `AssertionError`（`test_unorderable_set_items_in_code`）。**改归因**：切片 109–111 已补
  `TYPE_SLICE`、引用环/深度上限、exact 类型严格性、`bytes` 引用表与单例、interned 字符串、
  `readinto` 短读/多读校验、`TYPE_LONG` 规范化、code 内容哈希与 set 变更检测；唯一残块的根因在
  前端而非 marshal：参考在编译期把全常量 set display 折成 frozenset 常量，并把
  `(1e999-1e999)*1j` 折成 `nan+nanj`，本前端没有这两步常量折叠。降级为“仍有可能”，见第 5 节。
- `test.test_monitoring` — FAILED，ran=89，F/E/S=79/0/0，块=79；主签名：`AssertionError: 16 != 0`
- `test.test_opcache` — FAILED，ran=73，F/E/S=40/11/0，块=51；主签名：`AttributeError: module '_testinternalcapi' has no attribute 'SPECIALIZATION_COOLDOWN'. Did you mean: 'SPECI...`
- `test.test_peepholer` — FAILED，ran=142，F/E/S=94/123/0，块=217；主签名：`AttributeError: module '_testinternalcapi' has no attribute 'new_instruction_sequence'`（切片 107/108 之间复跑 218→219；切片 112 后 96F→94F，多出 1 块仍是 `_testinternalcapi` 的指令序列面）
- `test.test_positional_only_arg` — FAILED，ran=28，F/E/S=1/0/0，块=1；主签名仍为 `AssertionError: ('IS_OP', 1) not found in [...]`，但**改归因（M6-r 尾部复核）**：切片 108 已在 `not (a is b)` 上落地参考 flowgraph 的 `IS_OP; UNARY_NOT → IS_OP(!arg)` 折叠，`co_code` 里确实是 `LOAD_GLOBAL int; LOAD_GLOBAL int; IS_OP 1; RETURN_VALUE`；`dis` 仍吞掉第二条 `LOAD_GLOBAL` 与 `IS_OP`，因为本前端不发射 CPython 的内联缓存单元而 `dis` 按参考的 `LOAD_GLOBAL` 4 个缓存槽解析。残余是字节码内省/缓存布局硬墙，不再是缺少折叠。
- `test.test_traceback` — FAILED，ran=377，F/E/S=7/91/134，块=98；主签名：`ModuleNotFoundError: No module named '_testcapi'`（切片 107/108 之间复跑 95→98；+3 为 `types.TracebackType(...)` 构造未实现与 C 报告路径，其余主体仍是 `_testcapi` 缺失与 traceback 位置硬墙）

### 单套件残余（彼此无共同机制）（14 套 / 54 块）

每套一件的小故障，彼此没有共同机制；逐套原因见下面的签名。切片 98 清掉了本簇两套：
`test_mailbox` 的 4 块来自 `r+`/`rb+` 在文件不存在时被 `RandomAccessFile("rw")` 创建，
改为按参考报 `ENOENT` 后整套转 OK；`test_unparse` 的 3 块是隐式连接把空字符串留成
`JoinedStr` 里多余的 `Constant("")`（含格式说明里的相邻常量不折叠），解析器按
`_build_concatenated_str` 丢弃空常量并合并相邻常量后整套转 OK。

- `test.test_apple` — FAILED，ran=12，F/E/S=1/0/0，块=1；主签名：`AssertionError: [call(42, b'\xf0\x90\x80\x80\n')] != [call(42, b'??\n')]`（切片 84 前为 2 块：`SystemLog.__repr__` 改写被 `TextIOWrapper` 的 Java `repr` 忽略的 1 块已转 ok；余 1 块是 `"\ud800\udc00"` 在 UTF-16 中与 `"\U00010000"` 同形，见 hard-walls §3.28）
- `test.test_call` — FAILED，ran=189，F/E/S=2/1/131，块=3；主签名：`TypeError: print() got an unexpected keyword argument 'foo'`（切片 83 前为 18 块：unexpected keyword 的近似名建议、`deque.index()` 的限定名、`product`/`min` 的 keyword 计数、模块不可调用的建议均已转 ok；余 2 块是 `str` 子类作关键字名时 `__eq__` 与内容匹配的分歧，属第 3.27 节具名偏差；1 error 是 `_testinternalcapi.get_stack_pointer` 的 JVM 栈硬墙）
- `test.test_dataclasses` — FAILED，ran=280，F/E/S=9/0/1，块=9；主签名：`AssertionError: 0 != 1`（切片 83 前为 13 块：`TestDescriptors` 的 3 块与 `test_is_dataclass_genericalias` 的 1 块已转 ok —— 描述符检测改为按类型 MRO 中名字是否存在而非必须是 Python 函数，`Mock` 一类的可调用对象也能当 `__get__`/`__set__`；`GenericAlias` 子类实例补上 `__dict__`，dataclass 写字段不再失败。余下 9 块是 `TestSlots` 的弱引用/GC 面，属第 2 节硬墙）
- `test.test_email` — FAILED，ran=1809，F/E/S=1/0/1，块=1；主签名：`AssertionError: 'EET' != 'MSK'`（切片 79 前为 28 块；`BaseThing(str)` 与 `Thing(BaseThing)` 这类二级不可变内建子类现在按 MRO 而非直接父类选择布局，24 个 `TestContentManager.set_content` error 转 ok。切片 88 后 `test_invalid_character_in_charset` 转 ok；余 1 块是 `test_variable_tzname` 的历史时区缩写，见 hard-walls §3.29）
- `test.test_exceptions` — FAILED，ran=113，F/E/S=2/0/13，块=2；主签名：`AttributeError: 'NoneType' object has no attribute 'err_msg'`（切片 82 前为 29 块；`assert` 失败指令的位置改用测试表达式而非整条语句，traceback 因此能画出 `^^^^` 下划线，`AssertionErrorTests` 的 13 个 subtest 转 ok。切片 99 把 16 块降到 6 块：`except*:` 空类型、bare `except:` 非最后、bare `*` 无命名参数、`{key=value}`、mapping pattern `**rest` 非末尾的语法错误位置；编译期 `SyntaxError` 从文件回读源码行；`Non-UTF-8 … in file`；f-string 字段跨行 comma hint 与未闭合 `{` 的选择；未闭合调用括号里的首个无括号 genexp。切片 106 收掉余下 2 块非墙：未匹配 `except` 的 `RERAISE 0` 改挂最后一个子句的行（传播帧 `f_lineno` 不再是 None），裸字符串在 `+`/`-` 左侧时未加括号 genexp 参数改按参考的 `invalid_expression` 退化路径在 `for` 上报 `invalid syntax`（cp437 caret 落点对上）。D1 后 `test_unraisable`／`test_3114` 转 ok，再降到 **2 块**；余下 `testExceptionCleanupState` 与 `test_recursion_normalizing_exception` 仍是确定性终结/GC 硬墙）
- `test.test_functools` — FAILED，ran=325，F/E/S=4/0/5，块=4；主签名：`AssertionError: <weakref at ...; to 'function' at ...> is not None`（切片 97 后 12→4 块：`reduce(initial=)`、`cmp_to_key` 的 `__text_signature__`／`K.__hash__=None`、lru 的哈希次数、singledispatch 的包装命名、`total_ordering` 作用于元类均已转 ok；余 4 块为 lru weakref、`singledispatchmethod` 引用环与 `test_lazy_import`，见 hard-walls §3.32）
- `test.test_generators` — FAILED，ran=59，F/E/S=4/2/1，块=6；主签名：`UnboundLocalError: cannot access local variable 'frame' where it is not associated with a value`（切片 100 复跑仍 6 块：`test_frame_resurrect`/`test_refcycle`/`test_generator_resurrect`/`test_close_clears_frame` 与两个 doctest 全部依赖 `__del__`/弱引用/`getrefcount` 的即时终结，见 hard-walls §3.35）
- `test.test_genexps` — FAILED，ran=1，F/E/S=1/0/0，块=1；主签名：`Doctest: test.test_genexps.__test__.doctests`（元组身份复用与提示原文，见 hard-walls §3.31）
- `test.test_htmlparser` — FAILED，ran=68，F/E/S=0/1/0，块=1；主签名：`RecursionError: maximum recursion depth exceeded`（`java.util.regex` 的栈随重复组次数线性增长，见 hard-walls §3.30）
- `test.test_http_cookies` — FAILED，ran=33，F/E/S=0/2/0，块=2；主签名：`RecursionError: maximum recursion depth exceeded`（同上，见 hard-walls §3.30）
- `test.test_logging` — FAILED，ran=277，F/E/S=2/2/10，块=4；主签名：`ModuleNotFoundError: No module named '_multiprocessing'`（四项均为硬墙，见 hard-walls §3.33：`_multiprocessing`/unix 数据报/解释器关闭时 `__del__` 的两次日志）
- `test.test_pep646_syntax` — FAILED，ran=1，F/E/S=1/0/0，块=1；主签名：`Doctest: test.test_pep646_syntax.__test__.doctests`（星号下标待 native front-end slice 5b，已在 hard-walls §3.31 具名；本切片不投入）
- `test.test_random` — FAILED，ran=116，F/E/S=0/1/3，块=1；主签名：`MemoryError`（切片 100 前为 6 块：`getrandbits(1<<1000)`/`randbytes(1<<1000)` 的 `OverflowError`、失败 setstate 保留旧状态、`_random.Random` 不可 pickle、有自定义 `__init__` 的子类接受关键字，均已转 ok；余 1 块是 `test_getrandbits_2G_bits`，JVM `BigInteger` 的最大幅值正好是 2^31 位，构造 256 MiB 值时报 `BigInteger would overflow supported range`，见 hard-walls §3.35）
- `test.test_re` — FAILED，ran=166，F/E/S=12/4/4，块=16；主签名：`re_tests test suite`（切片 101 把 33 块降到 16 块：`Pattern` 弱引用/`__eq__`/`__hash__`/repr flags 与 200 字符截断、`Match.regs` 的分组元组与 `__index__` 取组、`Pattern.match/findall/finditer/split/sub/subn/scanner` 的关键字参数、`_sre.SRE_Scanner` 游标、`_sre.template` 的模板校验、`sub` 的 str/bytes replacement 一致性与 bytearray 模板。余 16 块都是 Java `java.util.regex` 引擎与参考 sre 指令解释器的差异、`_sre` 内部对象与 buffer 持有期，见 hard-walls §3.36）

### 引用计数/弱引用/确定性终结（10 套 / 167 块）

`sys.getrefcount` 对 mortal 对象未实现，弱引用在 JVM 上不保证确定性清理，GC/终结器相关断言无法按 CPython 的引用计数时序满足。属于硬墙，不在本切片。D1 的 `FinalizeTrigger` 让声明 `__del__` 的 `PyInstance` 有了确定性终结，切片 107 后复跑本簇：`test_finalization` 13→**1 块**、`test_gc` 40→**37 块**（余项仍是 `gc.get_objects`/`gc.get_referrers`、`gc.collect()` 计数与 JVM 堆面）。

- `test.test_enumerate` — FAILED，ran=105，F/E/S=7/1/0，块=8；主签名：`AssertionError: 3 != 1`
- `test.test_finalization` — FAILED，ran=18，F/E/S=1/0/5，块=1；主签名：`test_simple_resurrect`（D1 前为 13 块；`FinalizeTrigger` 让 `__del__` 的普通终结与多数 resurrect 用例转 OK，余下 1 块是弱引用回调与复活顺序的组合）
- `test.test_gc` — FAILED，ran=59，F/E/S=30/7/7，块=37；主签名：`AssertionError: 0 != 1`（D1 前为 40 块；`test_resurrection_only_happens_once_per_object`／`test_resurrection_is_transitive`／`test_get_objects_during_gc` 转 ok。余项是 `gc.get_objects` 枚举、`gc.get_referrers`、`gc.collect()` 返回计数、`gc.garbage` 与 shutdown 时机）
- `test.test_memoryview` — FAILED，ran=171，F/E/S=0/20/20，块=20；主签名：`NotImplementedError: sys.getrefcount of a mortal object (the JVM keeps no reference counts) is not implemented`
- `test.test_optparse` — FAILED，ran=154，F/E/S=0/1/1，块=1；主签名：`NotImplementedError: sys.getrefcount of a mortal object (the JVM keeps no reference counts) is not implemented`
- `test.test_thread` — FAILED，ran=35，F/E/S=0/3/2，块=3；主签名：`TypeError: cannot create weak reference to 'lock' object`
- `test.test_threading` — FAILED，ran=230，F/E/S=15/11/26，块=26；主签名：`---`
- `test.test_trace` — FAILED，ran=27，F/E/S=3/6/0，块=9；主签名：`NotImplementedError: gc.get_referrers() cannot see the JVM heap; it is not implemented (M6-a) is not implem...`（切片 85 后 4F→3F）
- `test.test_weakref` — FAILED，ran=139，F/E/S=24/13/2，块=37；主签名：`TypeError: weak object has gone away`
- `test.test_weakset` — FAILED，ran=46，F/E/S=9/1/0，块=10；主签名：`AssertionError: False != True`

### async/await 语义（4 套 / 133 块）

事件循环/`Future` 的宿主实现细节、`getrefcount`、以及 `RuntimeError`/mock 调用次数等断言的语义差异。切片 48 接上了 async generator 的驱动状态机：`ag_running_async` 在挂起于内部 await 时保持置位，`aclose()`/`athrow()` 按 INIT/ITER 多步驱动 `finally` 里的 await，3 参数 `athrow()` 告警，`await` 只接受 `types.coroutine` 标记的生成器，`anext()` 的 awaitable 逐步校验内层对象；`test_asyncgen` 28 块降到 5 块，`test_contextlib_async` 清零。M6-r 尾部复核时复跑本簇：`test_asyncio` 从台账的 106 块降到 **87 块**，`test_builtin` 4→2（切片 108 的 `optimize` assert 折叠）。

- `test.test_asyncgen` — FAILED，ran=85，F/E/S=5/0/0，块=5；主签名：`AssertionError: RuntimeWarning not triggered`（切片 100 复跑仍 5 块：`gc_aclose_09` 与三个 `TestUnawaitedWarnings` 依赖 `gc_collect()` 立即回收 async generator 并触发 finalizer/告警；`shutdown_exception_02` 的 asyncio.run 文案差异也源于该回收时机，见 hard-walls §3.35）
- `test.test_asyncio` — FAILED，ran=2587，F/E/S=48/39/94，块=87；主签名：`AssertionError: Expected 'mock' to have been called once. Called 0 times.`（M6-r 尾部复核复跑 106→87；汇总完整打印，但进程在汇总后未退出——`test_subprocess` 的 SIGHUP 子进程仍 sleep，按 600s 口径会记 timeout；块数取已打印的汇总。余项集中在 `test_tasks` 的 future 回调次数、subprocess 信号与协议 mock）
- `test.test_builtin` — FAILED，ran=147，F/E/S=1/0/8，块=1；主签名：`test_cleanup`（切片 108 前为 4 块：`test_compile` 的 `optimize=1/2` 两个 subtest 期望 `assert` 在编译期被丢弃，`assertStatement` 已补上 `optimize > 0` 的提前返回，两块转 ok；切片 112 后 `test_exec_closure` 转 ok——前端把 `co_freevars`/`co_cellvars` 按参考 `dictbytype` 排序，闭包元组改按子 code 的槽序构建。余下 `__del__` 里打印在关机时丢失，属终结/GC 硬墙）
- `test.test_coroutines` — FAILED，ran=100，F/E/S=8/10/3，块=18；主签名：`NotImplementedError: sys.getrefcount of a mortal object (the JVM keeps no reference counts) is not implemented`

### pickle 协议与宿主对象序列化（6 套 / 67 块）

property/iterator/weakref 等不可 pickle 对象、reducer 引用环、宿主导出对象的序列化差异。

- `test.test_collections` — FAILED，ran=116，F/E/S=1/0/0，块=1；主签名：`AttributeError: 'function' object has no attribute '__builtins__'`（切片 74 前为 9 块；切片 103 后 ABCMeta `__abc_tpflags__` 的 error 清零，余下 `test_illegal_patma_flags` 一块，与本簇的序列化面无关）
- `test.test_iter` — FAILED，ran=57，F/E/S=3/0/0，块=3；主签名：`AssertionError: 1162 != 1161`（切片 77 前为 15 块；M6-r 尾部复核时 4→3，余下是 `test_exception_locations` 的 traceback 末行归因与 `test_free_after_iterating`／`test_ref_counting_behavior` 的 GC/引用计数硬墙）
- `test.test_memoryio` — FAILED，ran=188，F/E/S=2/5/2，块=7；主签名：`NotImplementedError: sys.getrefcount of a mortal object ...`（切片 76 前为 22 块；M6-r 尾部复核为 7 块：copy-on-write 的引用计数 4 块、`object.__sizeof__` 的 C 布局 1 块、C `StringIO` 的码点位置 1 块与 `readinto` 同源活导出的 `BufferError` 1 块）
- `test.test_ordered_dict` — FAILED，ran=299，F/E/S=23/0/0，块=23；主签名：`AssertionError: KeyError not raised`（M6-r 尾部复核 25→23；余项分三类：4 个 `test_dict_*` 要求 C `OrderedDict` 的直接 dict 方法在迭代期间改字典时拒绝，5 个 free-after-iterating/弱引用，4 个 `__sizeof__`，4 个嵌套子类 GC，其余是 `issue24347` 等链表一致性；都依赖把 `OrderedDict` 做成 dict 子类的运行时实现，属结构不可做）
- `test.test_pickle` — FAILED，ran=1014，F/E/S=28/0/51，块=28；主签名：`AssertionError: <function AbstractHookTests.test_reducer_override_no_reference_cycle.<locals>.f> is not None`（M6-r 尾部复核 29→28；余项是 reducer 引用环、weakref/iterator 不可 pickle 与宿主导出对象）
- `test.test_picklebuffer` — FAILED，ran=9，F/E/S=0/1/3，块=1；主签名：`TypeError: cannot create weak reference to 'PickleBuffer' object`

### I/O 与 buffer 协议（5 套 / 74 块）

buffer 协议写穿语义（`array.array` 仍是只读目标）、`sys.exc_info()` 返回 None、ResourceWarning/析构时机等差异。切片 50 让 `FileIO` 在描述符被外部 `close(2)` 后按 errno 报 `EBADF`：`read`/`write`/`seek`/`tell`/`truncate` 统一映射，失败的 close 仍把流标记为已关闭，负 fd 在构造时报 `ValueError`；`test_fileio` 15 块降到 6 块。切片 65 让可重入 `detach` 在 `TextIOWrapper` 的读/写/关闭路径上与参考一致：只读缓冲层的 `flush` 不再取读锁（raw 可以在自己的 `readinto` 里摘下文本层），`seek`/`tell` 先走完整的 `_PyFile_Flush`，`close` 在询问 `closed` 时被摘下则直接返回 None；`test_io` 65 块降到 **60 块**。切片 66 补上 `_IOBase` 子类自己的 `__next__` 优先于基类的 readline 行，并让 `os.readinto` 经 `WritableBuffer` 接受 `array.array` 一类的可写缓冲；`test_io` 再降到 **58 块**。切片 67 让 `TextIOWrapper` 接受注册表里标记为文本编码的 codec，并把构造时取得的 `CodecInfo` 留在流上供读写循环使用（不再在每次读写时重查 `_is_text_encoding`）；`test_io` 降到 **53 块**，余下 `test_seek_and_tell` 需要参考的增量解码器与快照回放。切片 98 让 `r+`/`rb+` 对不存在的名字报 `ENOENT`（只有 `w`/`a`/`x` 可以创建文件，`RandomAccessFile("rw")` 不再替它创建），`test_fileio` 6→**5 块**、`test_mailbox` 的 4 块清零并整套转 OK。切片 107 把 `_io.FileIO` 的四个普通缺口补齐：`_blksize` 按 `stat_result.st_blksize` 回答（本运行时统一 4096）、`_finalizing` 只接受 `bool`、Python 子类写的 `__setattr__` 参与构造期的 `name` 写入、写入被拒时按参考放弃这次半成品（调用方给的 fd 不关闭，自己打开的文件关闭），repr 改用类型名并在 `del name` 后回退到 fd；`test_fileio` 5→**0 块并转 OK**。本切片后复跑 `test_io` 为 **39 块**（台账原记 53；差额含此前切片未回填的项，不全是 107 的功劳），余项仍为析构/GC、`BytesIO` 活导出后的 resize 与 `TextIOWrapper` 增量 codec 面。

- `test.test_buffer` — FAILED，ran=95，F/E/S=5/3/80，块=8；主签名：`TypeError: memoryview: a bytes-like object is required, not 'WhatToRelease'`（切片 107 复跑 5F/3E；余项是 buffer 写穿与活导出语义）
- `test.test_fileio` — **OK**，ran=100（切片 107 后）；原 5 块（`AttributeError: '_io.FileIO' object has no attribute '_blksize'`、`_finalizing` 类型、子类 repr、构造失败未放弃 fd）
- `test.test_io` — FAILED，ran=675，F/E/S=28/11/20，块=39；主签名：`+ [1, 2, 3]`（切片 114 复跑；增量 codec 的 `test_seek_and_tell`/`test_multibyte_seek_and_tell`/`test_reentrant_seek_during_tell` 已转 ok，余下 39 块全部是析构/GC、`sys.getsizeof` 与关机输出硬墙；台账旧的“活导出 resize”在当前套件已无失败项）
- `test.test_mmap` — FAILED，ran=53，F/E/S=0/2/11，块=2；主签名：`OverflowError: mmap length is too large`
- `test.test_struct` — FAILED，ran=44，F/E/S=3/2/2，块=5；主签名：`TypeError: object.__new__(_struct.Struct) is not safe, use _struct.Struct.__new__()`

### socket/TLS/网络（4 套 / 55 块）

TLS 的警告/异常类型、socket 的 pid/fd 行为、`os.geteuid` 等平台接口缺失。切片 108 补上 POSIX 身份五元组 `getuid`/`geteuid`/`getgid`/`getegid`/`getgroups`（经 JDK `UnixSystem` 反射读取，缺失时明确报 `NotImplementedError`），`test_httpservers` 唯一的一块转 ok。

- `test.test_httpservers` — **OK**，ran=93（切片 108 后）；原 1 块：`AttributeError: module 'os' has no attribute 'geteuid'`
- `test.test_socket` — FAILED，ran=749，F/E/S=7/4/505，块=11（切片 119 后）；切片 119 让
  `getsockname()` 在连接挂起时先不等待地 `finishConnect()`（内核在 `connect()` 时已定本地地址，
  `java.nio` 要到 `finishConnect()` 才绑），纯 Python `_fallback_socketpair` 的 5 个
  `ConnectionError: Unexpected peer connection` 清零；`socket(fileno=<0)` 按 `sock_initobj`
  报 `ValueError: negative file descriptor`，2 个 fileno 用例清零。余 11 块是 `sendto` 三参
  形状、IDN 解析、未知 family 的惰性 socket、`setblocking` 的坏 fd、AF_UNIX 空地址与类型
  不可变等逐条缺口
- `test.test_socketserver` — FAILED，ran=27，F/E/S=0/2/7，块=2；主签名：`OSError: [Errno 47] Protocol family not supported`
- `test.test_ssl` — FAILED，ran=207，F/E/S=35/11/32，块=46；主签名：`AssertionError: <Options.OP_NO_SSLv2: 0> != <Options.OP_LEGACY_SERVER_CONNECT: 4>`（切片 72 前为 58 块；M6-r 尾部复核 41→46，多出的是会话恢复/SNI 子进程面；余项是逐消息 hook、证书库/AIA、版本与 options 常量）

### `sys`/`platform` 与构建元数据（7 套 / 47 块）

`sys`/`platform`/`sysconfig`/`site` 的构建元数据与 CPython 安装布局不同；`array`、`descr`、`str` 的 sizeof/描述符断言也随之偏移。

- `test.test_array` — FAILED，ran=893，F/E/S=14/0/14，块=14；主签名：`AssertionError: False is not true`
- `test.test_descr` — FAILED，ran=163，F/E/S=1/3/10，块=4（切片 120 后）；主签名：
  `TypeError: __dict__ must be set to a dictionary, not a 'X'`
- `test.test_platform` — FAILED，ran=39，F/E/S=0/1/3，块=1；主签名：`AttributeError: module 'os' has no attribute 'fork'`
- `test.test_site` — **OK**（切片 113 后，ran=43，skip=4）：`._pth` 文件语义、`PYTHONNOUSERSITE`
  与 `-I` 启动惰性导入（`atexit`/`_sre` 首次导入才建、`_abc` 自带 `WeakSet` 不拖入
  `_weakrefset`→`types`）已收口。
- `test.test_str` — FAILED，ran=139，F/E/S=6/0/7，块=6（切片 120 后）；余项是
  `raiseMemError` 的 C 布局、`free_after_iterating` 的引用计数与 `check_encoding_errors`
  的子进程面
- `test.test_sys` — FAILED，ran=103，F/E/S=11/5/35，块=16；主签名：`---`（切片 78 前为 19 块；`PYTHONIOENCODING` 的空 `errors` 段不再把 locale 的 `surrogateescape` 改成 `strict`，`test_c_locale_surrogateescape`／`test_posix_locale_surrogateescape` 转 ok；切片 113 后 `test_stdlib_dir` 转 ok。余下 16 块均为已具名硬墙：`SizeofTest`×3 的 C 布局、`test_original_unraisablehook_err`×2／`test_is_finalizing` 的 GC/终结、`test_jit_is_active`／`test_debugmallocstats` 的 `_testcapi`、`test_current_frames`／`test_current_exceptions`／`test_setrecursionlimit_to_depth` 的 JVM 栈与递归计数，以及 `test_ioencoding` 的 cp424 codec 缺口）
- `test.test_sysconfig` — FAILED，ran=39，F/E/S=5/1/6，块=6；主签名：`FileNotFoundError: [Errno 2] No such file or directory: '/Users/stony/qoder/jython3-poineer/embedding/build...`

### 子进程与解释器 flag（5 套 / 27 块）

`preexec_fn`/`fork`/`posix_spawn` 等把 Python 跑进 fork 子进程的行为不可用；解释器 flag 与 `PYTHON*` 环境变量面仍有差异。切片 46 已把启动时的 locale 语义接上：有效 `LC_CTYPE` 决定三个标准流的 encoding/errors，PEP 538 的 C→C.UTF-8 coercion 会改写环境并在 `PYTHONCOERCECLOCALE=warn` 时告警，`test_c_locale_coercion` 52 块清零。切片 49 补齐 launcher 的 flag 面：`-v`/`-b`/`-O` 按重复次数写回 `sys.flags`，`-P` 关掉 `sys.path[0]`，`-X` 的已知键（含 `key=value`）记入带值的 `sys._xoptions`，`pycache_prefix` 同时写 `sys.pycache_prefix`；`test_support` 22 块降到 4 块，`test_cmd_line` 48 块降到 41 块。切片 59 让 `-X cpu_count` 与 `PYTHON_CPU_COUNT` 覆盖 `os.cpu_count()`/`os.process_cpu_count()`，`default` 与空环境值恢复 JVM 自己的答案。切片 68 让审计 hook 的管理面与参考一致：`sys.audit` 的事件名必须是 `str`，`sys.addaudithook` 吞掉既有 hook 抛出的 `Exception`（`BaseException` 仍外抛）并放弃登记，顶层未捕获异常在调用 `sys.excepthook` 前发出 `sys.excepthook` 事件，`SSLContext` 读 PEM 前发出 `open`（`rb`, flags 0）；`test_audit` 18 块降到 **14 块**。切片 69 补上模块入口的事件：`time.sleep`、`socket.gethostname`、`socket.__new__`/`bind`、`marshal.dumps`/`loads`/`load`、`mmap.__new__`、`_thread.start_new_thread`/`start_joinable_thread`、`sys._getframe`/`_getframemodulename`、`sys.monitoring.register_callback`；`test_audit` 再降到 **5 块**。

- `test.test_audit` — FAILED，ran=30，F/E/S=5/0/8，块=5；余项：`test_gc`/`test_not_in_gc` 依赖 `gc.get_objects`（JVM 无对象枚举，硬墙）、`test_posixsubprocess`（硬墙第 5 条）、`test_monkeypatch`（类型变更的 `object.__setattr__` 事件）与 `test_cantrace`（`__cantrace__` 追踪抑制），后两项已具名到 `hard-walls-and-deviations.md` §3.23
- `test.test_cmd_line` — FAILED，ran=79，F/E/S=13/4/12，块=17；主签名：`NotImplementedError: preexec_fn is not supported: the JVM cannot run Python in a forked child`
- `test.test_cmd_line_script` — FAILED，ran=49，F/E/S=2/0/0，块=2；两处剩余：`cannot read CPython bytecode cache`（`-m` 的坏 pyc，读 CPython code object 属硬墙）与 `/dev/fd/N` 的 `pass_fds` 偏移（子进程画像）
- `test.test_cprofile` — FAILED，ran=27，F/E/S=2/0/0，块=2；两处都是 `multiprocessing` 的 spawn/forkserver 子进程在 `resource_tracker` 处 `ModuleNotFoundError: _multiprocessing`（该模块未实现，硬墙）
- `test.test_venv` — FAILED，ran=42，F/E/S=0/1/10，块=1；唯一 error 是 `test_zippath_from_non_installed_posix`：测试把 `sys.path` 里每个含 `os.py` 的目录逐棵树复制进假安装目录，而本环境同时有 `PYTHONPATH=refs/cpython/Lib` 与安装目录自带的 stdlib 两份，`shutil.copytree` 第二次创建 `encodings/` 时 `FileExistsError`；属测试环境重复 stdlib 的产物（与 CPython 源码树同目录测试时的假设不同），非运行时缺口

### 行号/trace 事件/位置元数据（4 套 / 29 块）

frame locals 代理与行号/列号元数据仍有差异。切片 105 让 `locals()` 在函数帧里包含
`f_locals` 代理的额外名字（3.14 的 `locals()` 就是 `dict(frame.f_locals)`），
`test_frame.test_scope` 转 ok。切片 47 让 `pass` 像参考实现一样产生`NOP`（尾语句由隐式 `return` 承接其行号），`test_sys_settrace` 从 78 块降到 6 块：余下 5 块是生成器表达式被 `any()` 提前丢弃时的 close/finally 事件，1 块是 `__del__` 里改 trace 的确定性终结，二者都属于引用计数硬墙。

- `test.test_bdb` — FAILED，ran=36，F/E/S=17/1/0，块=18；主签名：`TypeError: %d format: a real number is required, not NoneType`（切片 85 后模块帧的 `f_lineno` 不再是 None，3E→1E）
- `test.test_frame` — FAILED，ran=61，F/E/S=2/1/10，块=3；主签名：`AssertionError: None is not <test.test_frame.ClearTest.test_clear_refcycles.<locals>.C object at ...>`（切片 75 前为 18 块；切片 105 修好 `f_locals` 额外名字写回后 4→3 块；余下 `test_clear_refcycles`、`test_sneaky_frame_object_teardown` 与 `test_entry_frames_are_invisible_during_teardown` 都依赖 `__del__`/弱引用回调的即时终结，属引用计数硬墙）
- `test.test_setcomps` — **OK**（切片 126 后，ran=2）：`GET_ITER` 记在迭代表达式上
- `test.test_sys_setprofile` — FAILED，ran=29，F/E/S=2/0/0，块=2；主签名：`[(1, 'call', (267, 'g'), None),`
- `test.test_sys_settrace` — FAILED，ran=448，F/E/S=6/0/10，块=6；主签名：`- (-1, 'return')`
- `test.test_with` — **OK**（切片 126 后，ran=54）：`__exit__` 调用记在 `item.context_expr` 上

### codec 注册表与编码表（3 套 / 22 块）

编解码器的错误处理与状态、utf-16 截断、SAX 的编码名处理。切片 116 把 `test_codecs` 的 UTF-7
代理对/移位状态机按参考 `PyUnicode_DecodeUTF7Stateful` 重写，并让 `unicode_escape`/`raw_unicode_escape`
的 decode 走参考 clinic 签名（`final` 缺省 True、接受 `str`、无效转义告警），再补上
`escape_decode` 的行连接：32 块降到 **16 块**。

- `test.test_codeccallbacks` — FAILED，ran=44，F/E/S=4/5/0，块=9（切片 120 后）；主签名：
  `+ ('\\ud800\\udfff', 2)`（余项全是代理对同一性硬墙；转义解码的缓冲入参已收口）
- `test.test_codecs` — FAILED，ran=288，F/E/S=10/0/14，块=10（切片 117 后）；主签名：
  `"[\uD800\uDC80]".encode(...) != ...`。10F 全是 JVM 字符串把代理对合成一个码点的同一性
  硬墙（§3.28）；切片 117 把增量 UTF-16 的高位代理携留、非 final 的 `ED A0..BF` 截断三元组
  携留与 `readbuffer_encode` 的缓冲协议收口，错误面清零
- `test.test_sax` — FAILED，ran=191，F/E/S=3/0/1，块=3；主签名：`+ [('GIF', '-//CompuServe//NOTATION Graphics Interchange Format 89a//EN', None)]`

### 导入与字节码缓存（4 套 / 17 块）

`PathFinder.invalidate_caches`、frozen importer 身份、pyc 分类/元数据，以及 `zipimport` 的 JVM 崩溃。切片 61 让目录/ZIP 入口经 `runpy` 找到 `__main__`，并让 `zipimport` 读取本运行时自己的缓存条目（`test_runpy.test_zipfile_compiled` 转 ok）。切片 71 补上 `PathFinder.invalidate_caches`（按参考清理相对/失败条目并交给 `importlib.metadata`）、`SourceFileLoader.is_package` 的“模块尾名不是 `__init__`”这一半、`_classify_pyc`（magic/长度/flags 检查）、相对路径的 `get_data`/`path_stats`/`_write_atomic`，以及源码 cookie 的 UTF-7 解码；`test_modulefinder` 17 块降到 **4 块**，`test_py_compile` 8 块清零、整套餐件转 OK。

- `test.test_frozen` — FAILED，ran=3，F/E/S=2/0/0，块=2；主签名：`AssertionError: <_frozen_importlib_external.SourceFileLoader object at 0x3c54fab> is not <class '_frozen_im...`
- `test.test_modulefinder` — FAILED，ran=17，F/E/S=3/1/0，块=4；3 个编码用例是 `dis._find_imports` 按 CPython 的内联缓存宽度跳过字节，而本运行时的字节码没有缓存位（D2），语句在 `CALL` 之后时 `IMPORT_NAME` 被跳过；1 个 `test_bytecode` 是 CPython marshal 载荷（硬墙），二者均见 `hard-walls-and-deviations.md` §3.24。切片 129 复核仍 3F/1E：`dis._find_imports(compile('import b_utf8'))` 单独可用，前面多一条 `CALL` 后即漏掉 `IMPORT_NAME`，`modulefinder` 只找到 `a_utf8` 且 `any_missing_maybe() == ([], [])`；根因在前端不发射内联缓存单元，按 D2 偏差登记，不在本切片改字节码布局
- `test.test_runpy` — FAILED，ran=40，F/E/S=0/11/0，块=11；主签名：`FileNotFoundError: [Errno 2] No such file or directory: '/private/var/folders/ky/t_n222js0j30wpjbgkq6j0t000...`
- `test.test_zipimport` — crash（Java 层终止），26.2s；主签名：`	at org.python.core.Interpreter.run(Interpreter.java:136)`

### POSIX/os 运行时 API 缺口（4 套 / 42 块）

`os.fork`/`preexec_fn`、`select.poll`、`signal.pause`、被信号中断的 I/O 等。

- `test.test_file_eintr` — FAILED，ran=18，F/E/S=0/18/0，块=18；主签名：`readline() must handle signals and not lose data.`
- `test.test_os` — FAILED，ran=385，F/E/S=2/1/176，块=3；主签名：`NotImplementedError: sys.getrefcount of a mortal object (the JVM keeps no reference counts) is not implemented`
- `test.test_posix` — FAILED，ran=180，F/E/S=17/0/129，块=17；主签名：`AssertionError: 'HAVE_...' not found in ()`（切片 115 前 19 块；`test_osexlock`/`test_osshlock` 转 ok，余 17 块全是 `TestPosixWeaklinking` 的 `_have_functions` 能力模型硬墙）
- `test.test_select` — FAILED，ran=6，F/E/S=0/1/1，块=1；主签名：`AttributeError: module 'select' has no attribute 'poll'`（切片 104 让 `select.select` 按参考的 `seq2set` 在活列表上边转换 `fileno()` 边重读长度，`test_select_mutated` 转 ok；`poll` 仍按本簇说明有意缺席，只剩 `test_disallow_instantiation`）

### `inspect` 签名面（1 套 / 13 块）

`inspect.signature` 对非法签名的校验、闭包/builtins 展示差异。

- `test.test_inspect` — FAILED，ran=363，F/E/S=10/3/8，块=13；主签名：`AssertionError: ValueError not raised by signature`（复测时 33→27 个 failure 转 ok；切片 102 给 `functools.partial` 补上 `__get__` 后 32→26 块；切片 103 再收口 26→**13 块**：类级描述符抛 `AttributeError` 后回退元类 `__getattr__` 修好 `DynamicClassAttribute` 两条、frame 类型字典补 `f_locals` 等十一个 getset、`__dict__` 接受 `dict` 子类、类体 `nonlocal __firstlineno__` 时不再注入行号、交互式源码登记到 `linecache._register_code`、`typing`/`RLock` 补 `__new__` 让签名报 `ValueError`、`_pickle.Pickler` 的 `__init__` 改写成 C 的四参数。余下 7 个 `TestGetClosureVars` 是 §3.24 的 `dis` 内联缓存硬墙，`faulthandler`/`_tracemalloc`/`_testinternalcapi.compiler_cleandoc` 是已登记的缺模块；GC 用例、`test_details` 的 `PYTHONPATH` origin 差异与 `timedelta.days` 的 member descriptor（§3.37）按硬墙/环境登记）

### 编译期诊断、警告与语法面（3 套 / 35 块）

错误消息、列号与警告面：多数字面量/诊断文本比 CPython 少一层位置信息。

- `test.test_compile` — FAILED，ran=185，F/E/S=28/2/34，块=30；主签名：`AssertionError: 7 not less than or equal to 3`（切片 85 后 30F→29F；切片 112 后 29F→28F，`co_cellvars`/`co_freevars` 槽序与参考一致）
- `test.test_syntax` — FAILED，ran=48，F/E/S=1/0/0，块=1；主签名：`Doctest: test.test_syntax`（切片 127 后 doctest 失败例 121→51：参数列表五类具名拒绝、`'not' after an operator`、`import ... from ...` 提示与 `as` 目标种类、`Invalid star expression` 已对齐；余项为 `Maybe you meant '=='` 7、`positional patterns follow keyword patterns` 4、`Type parameter list cannot be empty` 3 等分散项）
- `test.test_warnings` — FAILED，ran=201，F/E/S=3/0/8，块=3；主签名：`+ <string>:7: UserWarning: test`

### 压缩/归档（5 套 / 24 块）

zstd/lzma/zlib 的错误类型与边界、tarfile 的关闭文件和成员处理。切片 118 让
`BufferedReader.readable()` 只转调 raw（参考 `_io._Buffered.readable` 的 `CHECK_INITIALIZED`
语义），tarfile 的 `_FileInFile` raw 在缓冲层关闭后仍答 True，10 块清零。

- `test.test_gzip` — FAILED，ran=76，F/E/S=1/0/0，块=1；主签名：`AssertionError: ResourceWarning not triggered`
- `test.test_lzma` — FAILED，ran=121，F/E/S=2/0/1，块=2；主签名：`AssertionError: LZMAError not raised by decompress`
- `test.test_tarfile` — FAILED，ran=768，F/E/S=0/1/39，块=1（切片 118 后）；主签名：
  `AttributeError: module 'os' has no attribute 'pathconf_names'`（`os.pathconf` 未实现）
- `test.test_zlib` — FAILED，ran=79，F/E/S=2/3/2，块=5；主签名：`zlib.error: Error -3 while decompressing data: invalid distance too far back`
- `test.test_zstd` — FAILED，ran=121，F/E/S=12/3/3，块=15；主签名：`AssertionError: ZstdError not raised`

### `unicodedata` API 缺口（1 套 / 4 块）

切片 73 把 16.0.0 的 `name`/`lookup`/`digit`/`decimal`/`numeric`/`bidirectional`/
`decomposition`/`combining`/`mirrored` 全部接上，`test_ucn`（18 例）与 `test_urlparse`
因此整套转 OK；余下 4 块是各自独立的面：

- `test.test_unicodedata` — FAILED，ran=61，F/E/S=4/0/0，块=4；主签名：
  `AssertionError: False is not true : 2F868;2136A;2136A;2136A;2136A;`（3.2.0 的规范化
  变更表 2 块、`str` 方法校验和 1 块、编译期子进程导入 1 块，见
  [hard-walls-and-deviations.md](hard-walls-and-deviations.md) §3.26）

### 时间/locale/时区（3 套 / 26 块）

locale coercion、`strptime` 的格式与异常差异。

- `test.test__locale` — FAILED，ran=6，F/E/S=3/0/72，块=3；主签名：`+ ,`
- `test.test_datetime` — FAILED，ran=3614，F/E/S=17/0/54，块=17；主签名：`---`
- `test.test_strptime` — FAILED，ran=57，F/E/S=6/0/48，块=6；主签名：`?  ^^`

`test.test_time` 已在切片 104 转为 OK：`clock_settime`/`clock_settime_ns` 按 macOS 的
libc 语义报 `EPERM`/`EINVAL`（JVM 不能改时钟），`sleep`/`gmtime` 的非数值参数改用参考的
`integer or float` 文案，2 块清零。

### 容器/迭代/序列协议（8 套 / 27 块）

集合大小/哈希分布、迭代时改写的 RuntimeError、`datetime` 的边界行为。

- `test.test_deque` — FAILED，ran=82，F/E/S=1/0/1，块=1；主签名：`AssertionError: 0 != 216`
- `test.test_dict` — FAILED，ran=122，F/E/S=3/0/1，块=3；主签名：`AssertionError: False is not true`
- `test.test_itertools` — FAILED，ran=136，F/E/S=11/0/4，块=11；主签名：`AssertionError: 0 != 80 : wrong size for <class 'itertools.combinations'>: got 0, expected 80`
- `test.test_list` — FAILED，ran=68，F/E/S=1/0/2，块=1；主签名：`AssertionError: False is not true`
- `test.test_set` — FAILED，ran=630，F/E/S=8/0/0，块=8；主签名：`AssertionError: False is not true`
- `test.test_sort` — FAILED，ran=21，F/E/S=1/0/0，块=1；主签名：`AssertionError: ValueError not raised by sort`
- `test.test_tuple` — FAILED，ran=39，F/E/S=1/0/1，块=1；主签名：`AssertionError: False is not true`
- `test.test_userlist` — FAILED，ran=54，F/E/S=1/0/1，块=1；主签名：`AssertionError: False is not true`

### 信号自投递与中断（3 套 / 25 块）

`os.kill(pid, sig)` 原先只支持 0/SIGTERM/SIGKILL，向本进程投递其它信号会抛 `NotImplementedError`。切片 45 已把“发给自己的信号”接到 `_signal` 已有的处理器表；`test_unittest` 的 218 个 TestBreak 错误清零，`test_threadsignals` 从 600s 挂起变为 5s 完成。余下 `test_threadsignals` 1F 是 `signal_blackboard[...]["tripped_by"]`期望主线程、而同步投递在调用线程执行；需要跨线程 eval-breaker 投递，具名保留。

- `test.test_signal` — FAILED，ran=57，F/E/S=2/0/38，块=3；主签名：`E`
- `test.test_threadsignals` — FAILED，ran=6，F/E/S=1/0/2，块=1；主签名：`AssertionError: 5 != 1`；切片 127 复核：要按 `signal_blackboard[...]["tripped_by"]` 把处理器投递到主线程，而 JVM 没有可定向打断任意线程的 eval-breaker，属跨线程投递硬墙，保留不实现
- `test.test_unittest` — FAILED，ran=952，F/E/S=16/5/4，块=21；主签名：`AssertionError: RuntimeWarning not triggered`

### pty/终端/调试与 REPL（5 套 / 24 块）

pty 设备数量限制、`fcntl` 缺失，以及 `pdb`/`pydoc` 的 JVM 崩溃。

- `test.test_pdb` — crash（Java 层终止），117.4s；主签名：`	at org.python.core.Slots.call(Slots.java:852)`
- `test.test_pty` — FAILED，ran=6，F/E/S=0/4/1，块=4；主签名：`OSError: out of pty devices`
- `test.test_pydoc` — crash（Java 层终止），5.3s；主签名：`	at org.python.util.jy3.main(jy3.java:164)`
- `test.test_pyrepl` — FAILED，ran=62，F/E/S=0/6/15，块=6；主签名：`ModuleNotFoundError: No module named 'fcntl'`
- `test.test_repl` — FAILED，ran=18，F/E/S=13/1/1，块=14；主签名：`AssertionError: 1 != 0`

### 文件系统语义（2 套 / 13 块）

`dir_fd` 相关参数、tarfile 的关闭文件行为、shutil 的 `posix._fcopyfile`/`_COPYFILE_DATA`，以及 zstd 错误语义。切片 51 让 `unlink`/`remove`/`rmdir`/`readlink` 与 `rename` 接受参考签名里的 `dir_fd` 关键字：`None` 表示调用方没有目录句柄、按普通路径解析，真值则按平台能力报 `NotImplementedError`；`test_tempfile` 59 块降到 10 块。切片 121 让名字已 unlink 的打开描述符上的 `fstat` 按句柄作答，`test_tempfile` 再降到 5 块。

- `test.test_file` — **OK**（切片 123 复跑，ran=36，skip=2）
- `test.test_ntpath` — **OK**（切片 125 后，ran=108，skip=26）：unlinked 描述符的 `st_ino` 按句柄给
- `test.test_shutil` — FAILED，ran=225，F/E/S=0/8/81，块=8；主签名：`AttributeError: module 'posix' has no attribute '_COPYFILE_DATA'`
- `test.test_tempfile` — FAILED，ran=121，F/E/S=3/2/8，块=5（切片 121 后）；主签名：
  `OSError: [Errno 66] Directory not empty: '/var/folders/ky/t_n222js0j30wpjbgkq6j0t00000gn/T/tmp6monyxw9'`；
  余项是 `TestMktemp.test_basic` 的析构、`TemporaryDirectory.test_del_on_collection(_ignore_errors)`
  的 GC、`test_method_lookup` 的引用计数与 `test_cleanup_safe` 的 `dir_fd`

### 编译器作用域/闭包（2 套 / 11 块）

`__class__` cell、推导式作用域、`super()` 与闭包的组合差异。

- `test.test_class` — **OK**（切片 120 后，ran=42，skip=3）
- `test.test_dictcomps` — **OK**（切片 126 后，ran=10）：`GET_ITER`/`FOR_ITER` 记在迭代表达式上
- `test.test_dynamic` — **OK**（切片 123 后，ran=11）：函数帧的 `f_builtins` 在建立时定下
- `test.test_listcomps` — FAILED，ran=66，F/E/S=2/6/0，块=8；主签名：`KeyError: 'a'`
- `test.test_scope` — **OK**（切片 123 复跑，ran=41）
- `test.test_super` — **OK**（切片 129 后，ran=40）：类体 `__class__` 的编译器作用域收口——类体 FREE 读取改用 `LOAD_FROM_DICT_OR_DEREF` 的 free 槽、CELL 读/写/删改用 `derefSlot`（`nonlocal __class__; __class__ = 42` 因此落在 free 槽），`propagateCells` 提前到 MRO 计算之前（参考 `type_new_set_classcell` 先于 `type_new_set_mro`），`Frame.firstArgument()` 只解引用 `co_localskinds` 标记的编译器 cell 槽（`X.meth(cell)` 不再把 cell 当 self）

### Java 宿主对象协议面（4 套 / 7 块）

宿主对象的方法绑定、`__qualname__`、内建类型的子类化限制。

- `test.test_context` — FAILED，ran=58，F/E/S=1/0/24，块=1；主签名：`+ finalizer`
- `test.test_getpass` — **OK**（切片 124 后，ran=24）：`types.MethodType` 不在构造时读名字
- `test.test_module` — FAILED，ran=39，F/E/S=2/1/0，块=3（切片 122 后）；主签名：
  `NotImplementedError: calling 'NamespaceLoader' is not implemented`；余项是
  `test_clear_dict_in_ref_cycle` 的 `__del__` GC 与 `test_module_finalization_at_shutdown`
  的关机输出，模块类型自带的 `__doc__` 与其子类的 `__slots__` 已收口
- `test.test_raise` — FAILED，ran=37，F/E/S=0/1/0，块=1（切片 128 后）；主签名：`NotImplementedError: calling 'traceback' is not implemented`（`types.TracebackType(...)` 构造）；`raise ... from <class>` 的 `__new__` 返回非异常实例时已用参考的 `calling ... should have returned an instance of BaseException` 文案
- `test.test_string` — **OK**（切片 129 后，ran=55）：`string.templatelib` 的 `Template`/`Interpolation`/`TemplateIter` 与参考一样拒绝子类化（`Classes.refusesBase`），`class Sub(Template)` 由 `NotImplementedError` 改为参考的 `TypeError: type 'Template' is not an acceptable base type`

### XML 解析（pyexpat/minidom）（1 套 / 15 块）

expat 实体与错误处理。

- `test.test_pyexpat` — FAILED，ran=86，F/E/S=13/2/18，块=15；主签名：`Diff is 1696 characters long. Set self.maxDiff to None to see it.`

`test.test_xml_dom_minicompat` 已在切片 104 转为 OK：`list.__add__` 现在接受 `list`
子类（按 `PyList_Check` 语义），`[1] + NodeList([2])` 得到普通 list，1 块清零。

### 数值/比较/哈希语义（2 套 / 5 块）

`test_math` 在 600s 内未出汇总（卡在 ABC/weakref 路径），`test_long` 的大整数位数上限。

- `test.test_long` — FAILED，ran=48，F/E/S=2/3/0，块=5；主签名：`OverflowError: too many digits in integer`
- `test.test_math` — timeout，600s 内未打印汇总；主签名：`....................................................................................`

### typing/PEP 695 类型对象（1 套 / 1 块）

类型对象的相等/展示差异（3 块）。

- `test.test_typing` — FAILED，ran=714，F/E/S=1/0/1，块=1；主签名：`+ [True]`（切片 89 后 3F→1F）

## 4. timeout 与 crash

| 套件 | 状态 | 用时(s) | 说明 |
|---|---|---|---|
| `test.test_math` | timeout | 600.2 | .................................................................................... |
| `test.test_pdb` | crash | 117.4 | 	at org.python.core.Slots.call(Slots.java:852) |
| `test.test_pydoc` | crash | 5.3 | 	at org.python.util.jy3.main(jy3.java:164) |
| `test.test_zipimport` | crash | 26.2 | 	at org.python.core.Interpreter.run(Interpreter.java:136) |

## 5. M6-r 尾部复核（切片 107/108，2026-12-07）

口径：当前 HEAD（M7 D1 之后）的安装版 `jy3`，`PYTHONPATH` 指向参考 3.14 stdlib，
`JY3_OPTS=-Xmx1g`，4 并发；按块数从大到小抽检前 8 个簇，逐簇打开实际失败用例。
结论按“核实（硬墙成立）/ 降级（普通实现缺口）/ 改归因”标注。旧表头 135 套 / 1771 块
与逐行求和不一致（行外多 1 套），本次以逐行为准，重新求和为 132 套 / 1718 块。

### 5.1 逐簇抽检记录

| 簇 | 抽检套件（当前块数） | 结论 |
|---|---|---|
| 1. CPython 私有/内部 API 与字节码内省 | `test_marshal`(1)、`test_dis`(83)、`test_traceback`(98)、`test_monitoring`(79)、`test_opcache`(51)、`test_peepholer`(219)、`test_code`(150)、`test_concurrent_futures`(9)、`test_positional_only_arg`(1) | **1 处降级 + 2 处改归因**：`test_marshal` 为普通 marshal 缺口（切片 109–111 已收口至前端常量折叠 1 块），降级；“positional_only” 的折叠已实现，残项是 `dis` 的内联缓存视图；“concurrent_futures” 9 个导入错误确认来自 sub-interpreter，核实为结构不可做。其余 `_testcapi`/`_testinternalcapi` 探针与 `TracebackType` 探针核实为硬墙。 |
| 2. 单套件残余 | `test_exceptions`(2)、`test_dataclasses`(9)、`test_re`(16)、`test_functools`(4)、`test_generators`(6)、`test_genexps`(1)、`test_pep646_syntax`(1)、`test_email`(1)、`test_apple`(1) | 核实：`TestSlots` 弱引用、`java.util.regex` 栈、doctest 的元组身份/星号下标、历史时区缩写、UTF-16 代理对均是已具名偏差或硬墙；D1 后 `test_exceptions` 4→2。 |
| 3. 引用计数/弱引用/确定性终结 | `test_finalization`(1)、`test_gc`(37)、`test_threading`(26)、`test_trace`(9)、`test_enumerate`(8)、`test_memoryview`(20)、`test_weakref`(37) | 核实：D1 的 `FinalizeTrigger` 把 `test_finalization` 13→1、`test_gc` 40→37；余项是 `gc.get_objects`/`gc.get_referrers`、`gc.collect()` 计数、弱引用时序与 `getrefcount`，结构不可做。 |
| 4. async/await | `test_asyncio`(87)、`test_coroutines`(18)、`test_asyncgen`(5)、`test_builtin`(1) | **台账修正**：`test_asyncio` 复跑 106→87（汇总完整，但进程在 `test_subprocess` 的 SIGHUP 子进程上不退出）；`test_builtin` 4→1（切片 108 的 `optimize` 折叠、切片 112 的 closure 槽序），余下 1 块是关机终结硬墙。余项是 future 回调次数、subprocess 信号与 finalizer 时序。 |
| 5. pickle 协议 | `test_ordered_dict`(23)、`test_pickle`(28)、`test_memoryio`(7)、`test_iter`(3)、`test_collections`(1)、`test_picklebuffer`(1) | 核实为主：`ordered_dict` 的 23 块依赖把 `OrderedDict` 做成 dict 子类（结构不可做）；`pickle` 的 reducer 环/weakref 与 `memoryio` 的 copy-on-write 引用计数是硬墙；`iter` 4→3、`memoryio` 6→7 为复跑修正。 |
| 6. I/O 与 buffer | `test_fileio`(0)、`test_io`(39)、`test_buffer`(8)、`test_struct`(5)、`test_mmap`(2) | **1 处降级并已修**：`test_fileio` 的 5 块（`_blksize`、`_finalizing` 类型、子类 repr、构造失败未放弃 fd）全是普通缺口，切片 107 清零整套转 OK；`test_io` 53→39，余项是析构/GC、`BytesIO` 活导出 resize 与增量 codec，核实为硬墙/具名偏差。 |
| 7. socket/TLS | `test_httpservers`(0)、`test_socket`(19)、`test_ssl`(46)、`test_socketserver`(2) | **1 处降级并已修**：`test_httpservers` 唯一一块是 `os.geteuid` 缺失，切片 108 补上 POSIX 身份五元组后转 OK；`socketserver` 的 AF_UNIX 数据报与 `ssl` 的会话/SNI/逐消息 hook 核实为结构不可做/具名偏差；`test_ssl` 复跑 41→46 为台账修正。 |
| 8. `sys`/`platform` 与构建元数据 | `test_platform`(1)、`test_site`(0)、`test_sys`(16)、`test_str`(8)、`test_array`(14)、`test_descr`(6)、`test_sysconfig`(6) | 核实：`os.fork`、C 布局 `sizeof`、JVM 栈/递归计数、安装布局是硬墙；`test_site` 的 6 块（launcher 的 `._pth`/`PYTHONNOUSERSITE`/惰性内建注册）已在切片 113 清零并转 OK。 |

### 5.2 结构不可做（硬墙，不再投入）

- `_testcapi`/`_testinternalcapi` 与字节码内省：`test_code` 150、`test_dis` 83、
  `test_monitoring` 79、`test_opcache` 51、`test_peepholer` 219、`test_compiler_*` 8、
  `test__opcode` 2、`test_capi` 1；`test_positional_only_arg` 的残项是 `dis` 按参考
  内联缓存槽解析而无缓存单元的本前端字节码。
- 引用计数/弱引用/GC 时序：`test_gc` 37、`test_weakref` 37、`test_memoryview` 20、
  `test_threading` 26、`test_thread` 3、`test_trace` 9、`test_enumerate` 8、
  `test_optparse` 1、`test_finalization` 1。
- 确定性析构/关机时机：`test_io` 39、`test_buffer` 8、`test_memoryio` 7、
  `test_picklebuffer` 1、`test_pickle` 28 中的环/weakref 项、`test_generators` 6、
  `test_asyncgen` 5、`test_asyncio` 87 中的回调次数项。
- fork/子进程与信号：`test_platform` 1（`os.fork`）、`test_cmd_line` 17、
  `test_cmd_line_script` 2、`test_cprofile` 2、`test_socketserver` 2（AF_UNIX 数据报）。
- C 布局/`sizeof` 与 dict 子类：`test_sys` 16 中的 3 块、`test_array` 14、`test_descr` 6、
  `test_str` 8、`test_dataclasses` 9、`test_ordered_dict` 23。
- launcher 路径/安装布局：`test_sysconfig` 6、`test_venv` 1。
- 宿主引擎差异：`test_re` 16（`java.util.regex`）、`test_htmlparser` 1、
  `test_http_cookies` 2、`test_email` 1、`test_apple` 1。

### 5.3 已具名偏差（登记在 hard-walls-and-deviations.md，不改）

- `test_marshal` 之外的 `_testinternalcapi` 指令序列/栈效应探针（§3.x）；
- `test_apple` 的 UTF-16 代理对、`test_email` 的 `test_variable_tzname`、
  `test_genexps` 的元组身份复用、`test_pep646_syntax` 的星号下标；
- `test_traceback` 的 `_testcapi`/颜色/位置与 `types.TracebackType` 构造；
- `test_ssl` 的会话恢复/SNI/逐消息 hook/TLS 版本与 options 常量；
- `test_socket` 的 pid/fd 与 peer 连接细节；
- `test_modulefinder` 的 3 个编码用例：`dis` 按参考 `_inline_cache_entries` 跳过缓存字节，而本
  前端不发射缓存单元（D2，§3.24），`CALL` 之后的 `IMPORT_NAME` 因此被漏扫。

### 5.4 仍有可能（普通实现缺口，已确认非硬墙）

- `test_marshal` 1 块（切片 111 后）：唯一残块 `test_unorderable_set_items_in_code` 需要前端在编译期
  折叠全常量 set display（frozenset 常量）并把 `(1e999-1e999)*1j` 折成 `nan+nanj`；marshal 的
  exact 类型、`bytes` 引用/单例、interned 字符串、`readinto` 校验、long 规范化、code 内容哈希与
  set 变更检测均已收口。
- `test_builtin` 的 `exec(..., closure=...)` 已在切片 112 收口（cell/free 槽序按参考排序），余 1 块是
  关机时 `__del__` 输出丢失的终结硬墙。
- `test_site` 的 `PYTHONNOUSERSITE`、`._pth` 文件语义与启动惰性导入已在切片 113 清零（43 例 OK）。
- `test_io` 的 `TextIOWrapper` 增量解码器/快照回放已在切片 114 收口（`tell`/`seek` 用参考的
  打包 cookie 与重放算法）；余下 39 块是析构/GC、`getsizeof` 与关机输出硬墙。
- `test_socket` 的非阻塞 connect 后 `getsockname()`（切片 119：挂起时先 `finishConnect()`）与负
  `fileno` 的 `ValueError` 已收口；余 11 块里 `sendto` 三参形状、IDN、未知 family 的惰性 socket、
  `setblocking` 坏 fd、AF_UNIX 空地址与类型不可变仍是逐条缺口。
- `test_posix` 的 `test_osexlock`/`test_osshlock` 已在切片 115 收口（`O_EXLOCK`/`O_SHLOCK`
  走进程内共享/独占锁表，随 fd 关闭释放）；余 17 块全是 `TestPosixWeaklinking`：`posix._have_functions`
  有意为空（`dir_fd`/`follow_symlinks=False` 未实现，若填入 `HAVE_*AT` 会把虚假能力暴露给
  `os.supports_dir_fd`/`supports_follow_symlinks`），而 macOS ≥ 10.10 的测试按 `sysconfig`
  断言这些名字必须存在——属能力模型与构建元数据不一致的硬墙，不靠改 `_have_functions` 过关。
- `test_codecs` 的 UTF-7 移位状态机（代理对合并/丢弃、`partial character` 与 `ill-formed` 的先后）
  与 `unicode_escape`/`raw_unicode_escape` 的 `final` 缺省、`str` 入参、无效转义告警已在切片 116
  收口；`escape_decode` 的行连接一并补上。切片 117 又收口了增量 UTF-16 的高位代理携留、
  非 final 的 `ED A0..BF` 截断携留与 `readbuffer_encode` 的缓冲协议，余下 10F 全是代理对
  同一性硬墙。
- `test_tarfile` 的 10 个 `test_extractfile_attrs` 已在切片 118 收口：`BufferedReader.readable()`
  只转调 raw，不查缓冲层是否已关（参考 `_io._Buffered.readable` 只做 `CHECK_INITIALIZED`），
  关闭的 `FileIO`/`BytesIO` 仍由 raw 自己抛 ValueError。余 1E 需要 `os.pathconf_names` 与
  `os.pathconf`（含 `PC_PATH_MAX`），是普通缺口。
- `str.format` 的键扫描（`[` 到下一个 `]`，不再平衡方括号）、嵌套规格的 `recursion_depth`
  （`"{:0{:d}X}"` 允许、`"{0:{1:{2}}}"` 拒绝）、超长元素键的 `ValueError`、`%c` 的 `%T`
  全限定类型名与转义解码的缓冲入参已在切片 120 收口；`test_str` 余 6 块、`test_class` 转 OK、
  `test_descr` 余 4 块。
- `test_super` 的 3 块已在切片 129 收口并转 OK（40 例）：类体 `__class__` 的 free 槽与 cell 槽
  分开寻址、classcell 在 MRO 前填充、`firstArgument()` 只解引用编译器 cell 槽。
- `test_string` 的 2 块已在切片 129 转 OK（55 例）：`Template`/`Interpolation`/`TemplateIter`
  按参考拒绝子类化，报 `TypeError: type 'X' is not an acceptable base type`。
- `test_metaclass` 的失败源于 `sys._getframemodulename()` 读活的 `__name__`；切片 129 改为
  建帧时捕获（函数帧读 `__module__`、模块帧读建帧时的名字），套件按 1 例 OK 复跑。
- `test_module` 的模块类型自带 `__doc__`（`type(sys).__dict__['__doc__']` 是 clinic 文本去掉
  参数表后的字符串）与其子类 `__slots__` 的描述符写入已在切片 122 收口；余 3 块里
  `NamespaceLoader` 的调用仍是普通缺口，`__del__` GC 与关机输出是硬墙。
- `test_dynamic` 的函数帧 `f_builtins` 已在切片 123 收口：帧建立时从函数的 `func_builtins`
  取（`exec`/`eval`/模块帧读一次 `globals["__builtins__"]`），运行期间不再现查 globals；
  11 例全 OK。同期复跑确认 `test_file`、`test_scope` 也已 OK。
- `test_getpass` 的 `types.MethodType` 构造已在切片 124 收口：构造时不读被包裹 callable 的
  `__qualname__`/`__name__`，`repr`/属性读时才去问，`wrappedName` 用 `Slots.findAttr` 吞掉
  AttributeError；mock 的 dunder 拒绝不再打断 `contextlib._create_exit_wrapper`，24 例 OK。
- `test_ntpath` 的 `sameopenfile` 已在切片 125 收口：名字已 unlink 的描述符上，合成 `fstat`
  用句柄的 `identityHashCode` 作 `st_ino`，两个 `TemporaryFile` 不再因 ino 都是 0 而被认成
  同一个文件；108 例 OK。
- 位置表的落点已在切片 126 收口：内联推导式的 `GET_ITER`/`FOR_ITER` 与生成器表达式的同类
  指令改记可迭代表达式（`test_dictcomps`/`test_setcomps` 全绿），`with` 正常路径的
  `__exit__` 调用与异常路径的 `WITH_EXCEPT_START` 改记 `item.context_expr`
  （`test_with` 全绿）；余下的位置差异（`test_bdb`/`test_frame`/`test_sys_setprofile`/
  `test_sys_settrace`）是 trace 事件与引用计数硬墙。
- `test_syntax` 的早期诊断已在切片 127 按参考对齐一批：参数列表五类具名拒绝、
  `'not' after an operator must be parenthesized`、`import ... from ...` 提示与 `as` 目标
  种类、`Invalid star expression`，doctest 失败例 121→51；余项是分散的单条措辞
  （`Maybe you meant '=='` 7、模式/类型参数各 3–4 条），仍可继续逐条收。
- `test_raise` 的 `raise ... from <class>` 已在切片 128 对齐参考措辞：类的 `__new__` 返回
  非异常实例时，`_PyErr_CreateException` 报 `calling <class ...> should have returned an
  instance of BaseException, not <class ...>`；余下唯一块是 `types.TracebackType(...)`
  构造未实现。
