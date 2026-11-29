# Python 扩展模块兼容（M6）

> M6 的整体定义：**Python 扩展模块的兼容**。M6-a 是首批，已收口（切片 1–39）；
> M6-b 及以后按批次定义，批次范围与依赖见 `PLAN.md` §7 与本文 §3。
> §1、§2 原样迁出，数字未改。

## 1. M6-a 里程碑行（原文）

| 阶段 | 目标 | 验收判据 | 量级 | 验收结果 |
|---|---|---|---|---|
| **M6-a** 首批扩展 | async/协程（`_asyncio` + `asyncio`）；`re` = `java.util.regex` + 公开差异清单；free-threading 语义文档化；`posix`/`_posixsubprocess`/`_socket`/`select`/压缩/哈希 | `test_asyncio` 子集；差异清单成文并有回归用例；subprocess/socket demo | async 4–6 周，其余滚动 | ✅ **已收口（2026-11-15）**：切片 1–39 已达成并实测，七判据终值与硬墙总清单见 §3.2。**达成判据**：七套参考测试的余量要么是引用计数／`__del__` 确定性终结／`getsizeof`／`gettrace` 这四类同源硬墙，要么是已具名的 C 扩展边界（`_datetime` 的 C-API 胶囊、`_queue`、子解释器、`_asyncio` 加速面、未实现的 `_ssl`／`_sqlite3` 等），没有未具名的实现缺口。关键实现事实保留：本运行时自身没有事件循环，`asyncio` 的 IO selector 由系统调用真等而不是轮询。以下为逐片记录——切片 1：最小 `async def`／`await`（协程对象、`send`／`throw`／`close`／`__await__`、挂起传播与拒绝句），无事件循环、无 `asyncio`，`_collections_abc` 自此完整导入。切片 2：`posix`／`os` 的最小可用面——`getcwd`／`chdir`／`listdir`／`stat`／`lstat`／`mkdir`／`rmdir`／`remove`／`rename`／`access`／`getenv`／`environ` 映射，`posixpath` 全套随 `os.path` 可用，`sep`／`altsep`／`pathsep`／`linesep`／`name`／`curdir`／`pardir`／`devnull` 与 `O_*`／`F_OK` 一族常量，`error`／`strerror` 措辞按参考；为撑起导入链一并补 `_collections.deque`、`functools.wraps`／`update_wrapper`、`types.MethodType` 与 `sys.exception`；`contextlib` 完整导入，`contextmanager`／`suppress`／`ExitStack` 三条路径与参考逐字节同解。切片 3：`weakref.ReferenceType` 可被继承——`class X(weakref.ref)` 的定义／实例化／回调参数、`__callback__` 只读成员与 `__new__` 收参、子类实例的 `()` 调用／`==`／`hash` 按参考；`copy` 自此完整导入，`copy.copy`／`copy.deepcopy` 在标量、普通实例、`__copy__`／`__deepcopy__` 与嵌套容器上与参考逐字节同解。`inspect` 仍断在 `_ast`。切片 4：验货——`import unittest` 与七个判据目标逐个真跑并记下断点：六个目标（`test_class`／`test_exceptions`／`test_generators`／`test_builtin`／`test_fstring`／`test_types`）一律停在 `ast.py` 的 `from _ast import *`，`test_descr` 停在 `random` 的 `import _random`；为让导入链往前走补了 `eval`／`exec`／`compile`（`single` 模式、flags、`dont_inherit` 与显式优化级具名未实现）、裸 `@lru_cache`、`itertools.permutations`／`product`、`gc` 模块、`os.urandom`、`math.gamma`／`lgamma`（Lanczos 近似，末位 ulp 为具名偏差）与 `functools.partial`；语料 `08_eval_partial_and_gc.py` 与参考逐字节同解，`09_unittest_minimal.py` 在参考下报 `2 0 0 True`、在 jy3 仍阻于 `_ast` 故未注册。切片 5–8 的逐条明细见 PLAN-progress.md（`compile()` 四参面、`_testinternalcapi` 可答项、`compile(AST)` 输入路径、`test_compile_top_level_await` 簇）。切片 9：`zlib` 以 `Deflater`／`Inflater` 为后备——`compress`／`decompress`／`compressobj`／`decompressobj`／`adler32`／`crc32` 与增量接口的 `unconsumed_tail`／`unused_data`／`eof`／`flush` 语义齐备，levels 0–9 与 zlib／gzip／raw／zdict 的输出与参考逐字节相同，wbits 9–14 与 25–30 因 JVM 不暴露窗口位退回 15 位窗口、`Z_RLE`／`Z_FIXED` 如实抛 `NotImplementedError`（两处具名偏差）；`hashlib`／`_hashlib`／`_md5`／`_sha1`／`_sha2`／`_sha3`／`_blake2` 落成，MD5／SHA-1／SHA-2／SHA-3 走 `MessageDigest`，SHAKE 的 Keccak、BLAKE2b/s、HMAC 与 `pbkdf2_hmac` 在本文件实现，`scrypt`／`ripemd160`／`sm3` 如实缺席；语料 `14_zlib_streams.py`／`15_hashlib_digests.py` 与参考逐字节同解，`test_zlib` 66 例中 52 例通过（未过的是窗口位 `test_wbits` 与两条 bigmem 超时），`test_hashlib` 因参考侧缺 `array` 未跑、改用 `_hashlib`／`hmac`／`gzip.GzipFile`／`zipfile._get_compressor` 作真实调用方验收（切片 10 起 `import array` 已通，`test_hashlib` 越过该断点、改断在 `http.client`→`email`→`re` 的 `\w`，属后续里程碑）；切片 10 把 `array` 从 runtime 的空白补成完整类型（`PyArray`／`PyArraySubclass`／`ArrayModule`／`ArrayDocs`，类型字典 `TypeDict.arrayTable`）：全部 typecode 与 itemsize 按参考 3.14.10 实测（`b`1／`B`1／`u`4／`w`4／`h`2／`H`2／`i`4／`I`4／`l`8／`L`8／`q`8／`Q`8／`f`4／`d`8，`typecodes == "bBuwhHiIlLqQfd"`），构造收 list／tuple 精确分配、bytes／bytearray 原始字节、memoryview 与可迭代，非法 typecode 与元素越界／类型不符照参考原句；序列面 append／extend／insert／pop／remove／index／count／下标／切片（右值必须是同 typecode 的 array，报错照抄）／`__iadd__`／`__imul__`／比较；字节面 tobytes／frombytes／tounicode／fromunicode／byteswap／buffer_info 接上 `PyMemoryView` 的五字段导出；文件面 fromfile／tofile 含短读 `EOFError` 与已读元素数保留；`__reduce_ex__` 按协议 0–2／≥3 两路、`_array_reconstructor` 走 machine format 慢路径；子类化接进 `SubclassValue`（`__new__` 做全部工作、`__init__` 是 `object.__init__`）；`test_array` 由整片缺席（0 例）到 `Ran 893`（ok 639、fail 86、err 140、skip 28），未过簇为 weakref／pickle 家族／`test_buffer`／`test_subclassing`／`test_sizeof_with_buffer` 等已具名；顺带修 `PyList` 负步长切片删除的索引顺序与 `SequenceIterators` 中 array_iterator 的三行次序，语料 `16_array.py` 与参考逐字节同解，全量 `./gradlew check` 绿。切片 11 把 `re`→`java.util.regex` 的翻译层按参考 3.14.10 收口并成文：`\w`／`\W`→`[\p{L}\p{N}_]` 及其补、`\d`／`\D`→`\p{Nd}`／`\P{Nd}`、`\s`／`\S`→`\p{IsWhite_Space}\x{1c}-\x{1f}` 及其补、`\b`／`\B` 以两组 lookaround 按 Python 词集重写、`\A`／`\Z`／`\z` 统一成绝对结尾，Java 的 `UNICODE_CHARACTER_CLASS` 与 `MULTILINE` 自此不再打开；`^`／`$` 改写为 `\A`／`(?<=\n)`／`\z`／`(?=\n\z)`，`(?x)` 只丢 CPython 的六个空白字符，类内八进制与类外三位八进制按参考解析；标志面 `re.ASCII`／`re.UNICODE`／`re.LOCALE` 与作用域 `(?a:)`／`(?u:)` 按组跟踪，`(?<name>)` 与 `\k<name>` 继续由 `re._parser` 先拒；差异清单落成 `docs/re-java-regex-divergences.md`（字符类逐条实测、标志、量词、命名组、空匹配推进、条件组、回溯规模、大小写折叠边角、非翻译层缺口），回归用例为语料 `17_re_unicode_classes.py`（与参考逐字节同解）与 `runtime/src/test/java/org/python/core/SreRegexDivergenceTest.java`；`test_re` 由 `Ran 166`／ok 108／fail 31／err 287／skip 4 推进到 ok 114／fail 23／err 282／skip 4（仍未过：条件组 256 个 subTest、空匹配推进、`NotImplementedError` 等已具名项），`test_hashlib` 越过 `http.client`→`email`→`re` 的 `\w` 断点、`Ran 90`；切片 12：先按 traceback 共同落点把余下 err 分簇（修前 46 簇／305 条），最大一层是翻译层拒绝的条件组 261 例（`test_re_groupref_exists_validation_bug` 的 256 个 subTest，加 `test_re_groupref_exists`／`test_symbolic_groups`／`test_bug_3629`／`test_debug_flag`／`test_lookahead` 共 5 例），无「缺模块／缺 `re._parser`／缺 `re._compiler`／缺 `_sre` 常数」的簇——`re` 的私有子模块全部可导入；实现 `(?(id)yes\|no)` 的翻译：在组 N 末尾插入空命名组 `(?<mkN>)`，条件改写为 `(?:(?=\k<mkN>)yes\|(?!\k<mkN>)no)`（Java 对未参与组的反向引用恒失败、对参与且捕获空串的引用恒成功），尚未闭合的组按 CPython 读作未参与而译成 `(?:(?!)yes\|no)`；为免 marker 扰动编号，全部 Python 捕获组改发 `(?<gN>`、`\1` 写 `\k<g1>`、组访问按名取值，数字反向引用按 `re._parser` 最多两位（`\119` = 组 11 加字面 `9`）；`test_re` 由 ok 114／fail 23／err 282／skip 4 推进到 ok 138／fail 23／err 22／skip 4（触及方法 48→24）；语料 `18_re_conditionals.py` 与参考逐字节同解，`SreRegexDivergenceTest` 12 例全绿；全量 `./gradlew check` 绿。切片 13：buffer 协议——bytes 模式的主体改为按 `getstring` 取数（`bytearray`／`array`／`memoryview` 都是合法主体，str 与 buffer 互相错用时的两句 `cannot use …` 照抄）；`bytes()`／`bytearray()`／`BytesIO.write`／`FileIO.write` 对 exporter 一律按原始字节复制（`bytes(array('i',[1]))` 是四个 octet，不是元素值）；`array` 的 `remove`／`pop`／`del a[i]` 补上导出期间的 `BufferError: cannot resize an array that is exporting buffers`（与 append／extend／切片赋值／`+=`／`*=`／`frombytes`／`fromunicode` 同解），异 typecode 的 `extend` 补上 `TypeError: can only extend with array of same kind`；条件组对「之后才闭合」的组改用数字前置反向引用（Java 拒绝命名前置引用）。`test_re` 由 ok 138／fail 23／err 22／skip 4 推进到 ok 147／fail 25／err 13／skip 4（err 22→13，buffer 相关的 4 条转好，另 2 条进入断言并暴露 Match 读快照这一具名差异）；`test_array` 由 ok 724／fail 86／err 140／skip 28 推进到 ok 738／fail 58／err 126／skip 28（buffer 转好 28 fail 加 14 err，另 14 是 `extend` 的 typecode 检查）；语料 `19_buffer_protocol.py` 与参考逐字节同解（唯一不比的是 `buffer_info()[0]` 那个进程地址），全量 `./gradlew check` 绿。切片 14：`asyncio` 最小可运行子集——先普查：参考 3.14 的 `asyncio/futures.py`／`tasks.py` 把 `_asyncio` 写成可选加速层（`try: import _asyncio` 失败即落 `_PyFuture`／`_PyTask`），故 `_asyncio` 的 C 对象**不需要**存在；`import asyncio` 到 `asyncio.run` 的真实断点只有 `sys.get_asyncgen_hooks`／`set_asyncgen_hooks`／`is_finalizing` 三个函数与 `sys.version` 的形状（`platform._sys_version` 的正则要求结尾 `[compiler]`，缺它则 `test.test_asyncio.utils` 在 import 时 `ValueError`，整包一例不跑）。落地：三个 `sys` 函数（`get_asyncgen_hooks` 返回新的 structseq `PyAsyncGenHooks`，`n_fields`／`__match_args__`／`__replace__`／字段只读／`repr` 对齐；`set_asyncgen_hooks` 按 clinic 的 `($module, /, firstiter=None, finalizer=None)` 逐句收参与报错；`is_finalizing()` 恒 `False`），`sys.version` 补 `[Java]` 后缀；顺带修 `PyDeque.iterator()` 误用 tuple 游标导致的 `ClassCastException`（新增 `DEQUE_ITERATOR` 与 `DequeCursor`，`__length_hint__`／`__reduce__`／耗尽后仍可继续迭代与参考一致），`asyncio.as_completed` 因此不再让进程以 70 崩溃。判据：`test.test_asyncio.test_futures` 由**修前 ran 0**（import 失败）到 ran 186／ok 53／fail 3／err 7／skip 123（fail 为 `copy_state` 与两条「未取回异常」记账；err 为 `gc.get_referrers` 与 `sys.get_coroutine_origin_tracking_depth` 缺失）；`test.test_asyncio.test_tasks` 能起跑，本次跑到第 864 例（`test_cancel_gather_2`）未再前进、未出全量 RESULT，该例四组参数单独复现全过，已记为已知问题。语料 `20_asyncio_subset.py` 与参考 3.14.10 的 stdout 与 stderr 逐字节同解（`run` 的返回值与异常、`call_soon`／`call_later`／`call_at` 顺序、`sleep` 计时只比结构、`gather` 顺序与 `return_exceptions`、`Future`／`Task` 的 `done`／`result`／`exception`／`cancel`／`add_done_callback`、`get_running_loop`／`get_event_loop` 两侧报错句、`new_event_loop`／`set_event_loop`／`run_until_complete`／`close`）；普查与具名差距成文 `docs/asyncio-subset.md`；全量 `./gradlew check` 绿。切片 15：追 `test_tasks` 跑到第 864 例 `test_cancel_gather_2` 后不再前进——jcmd 抓栈见主线程在 `SocketModule.recv`→`readStream`→`ready`→`KQueue.poll` 之间忙转（CPU 451s 且持续增长），既非阻塞等待也非典型死循环，先排除「阻塞」与「输出缓冲」；单跑该例即复现，traceback 暴露 `Task.__wakeup` 的 `KeyError: 'add_done_callback'`（`test_tasks.py:2975`），done-callback 抛异常使 Future 的 waiter 永不唤醒，`run_until_complete` 于是永远轮询。根因在 `collections.defaultdict`：`CommonFuture.__init__` 用 `defaultdict(lambda: 0)` 记调用计数，而本运行时手工建 `defaultdict` 时把 `__init__`／`__missing__`／`__repr__` 以裸 `PyNativeFunction` 放进类命名空间——裸 builtin 不是描述符，`__missing__` 读出来未绑定，`Specials.invoke` 对其 decline，`PyDictInstance.getItem` 只能抛 `KeyError`（同一缺陷让 `repr(defaultdict)` 退成 `{}`）。四处修改：`PyNativeFunction` 增 `method(...)` 工厂与 `method` 标记（`binds()` 返回 `onType || method`，`asAttribute` 交出把 receiver 置于首参的 `PyBoundBuiltin`），`CollectionsModule` 三个成员改用该工厂，`PyInstance.displayed` 改走 `Specials.invoke`（DECLINED 视为没有），`PyDictInstance.getItem` 只在 `__getitem__` 被覆写时才先行调用（比较 `Specials.lookUp(type, "__getitem__")` 与 `Specials.lookUp(PyType.DICT, "__getitem__")` 是否同一对象）。修后 `test.test_asyncio.test_tasks` **ran 1110／ok 281／fail 6／err 21／skip 802**（此前第 864 例挂死、无 RESULT），fail 6 为 `test_env_var_debug`×2、`test_error_in_call_soon`×2、`test_shield_cancel_outer_exception_never_retrieved`×2，err 簇为 `threading`／`thread_inherit_context` 10、`inspect` 源码不可得 4、`anext` 未定义 2 等；`test_asyncio` 本体已不是导入期断（`import test.test_asyncio` 与 `.utils` 均 OK，`test_futures`／`test_tasks` 都能进用例）。语料 `m6a/corpus/21_defaultdict_binding.py` 钉住绑定、`repr`、`default_factory=None` 的 `KeyError`、Python 子类 `__missing__` 与覆写 `__getitem__` 后不再问 `__missing__`，与参考 3.14.10 逐字节同解；全量 `./gradlew check` 绿。切片 16：`test_asyncio` 本体按包内模块逐个跑（34 个模块，`unittest` 加载后写 RESULT）：出 RESULT 20 个，导入期断 7 个（`decimal.HAVE_CONTEXTVAR`、`asyncio.tasks._CTask`×2、`termios`、`_remote_debugging`、Windows-only×2），JVM 内部崩溃 4 个（`SO_REUSEADDR`、`PyOSError` 强转、`ConnectionPendingException`、`threading` 导入），挂死 3 个（`base_events`／`server`／`runners`）。按 traceback 落点分簇，最大的可修簇是 `sys.get/set_coroutine_origin_tracking_depth` 缺失：`asyncio.base_events._set_coroutine_origin_tracking` 在 debug 环的 `run_forever` 前后读它，缺一个就整模块在 tearDown 崩（`test_graph`／`test_locks`／`test_queues` 共 162 例无账）。补上这两个名字（深度如实存取；`cr_origin` 仍不采集，已在偏差里具名）后，顺次补 `os.set_blocking`／`os.get_blocking`／`os.fstat`（`Fds` 槽位真标志、真字节数）、`signal.NSIG`／`valid_signals`／整张 macOS 信号名表、`signal.set_wakeup_fd`（只存不发），并让 `frame.f_generator` 回答协程本体（原答引擎，`cr_*` 全缺）。修后：`test_locks` 75／75、`test_queues` 59／59、`test_graph` ran 28／ok 13／err 1、`test_unix_events` ran 90／ok 71／err 2、`test_proactor_events` ran 82／ok 77／err 1、`test_free_threading` 24／0／12／12、`test_tasks` ran 1110／ok 282／fail 8／err 18／skip 802（新增 2 个 fail 是 `test_log_destroyed_pending_task`，因 `cr_origin` 不采集）。语料 `m6a/corpus/22_platform_surface.py` 与参考 3.14.10 逐字节同解。仍具名：`threading` 缺失（59 例）、`_CTask`、`termios`、真 signal 投递、`cr_origin` 不采集、三个模块挂死。切片 17：七个「挂死／崩溃」模块逐个抓线程栈再改。挂死同根不是「无 IO selector」边界而是实现 bug——`SelectModule` 对不在 `Fds` 表里的 socket fd 一律答可读（`peek == null → true`），asyncio 的 `run_forever` 由此 100% 忙等、`call_later` 定时器永不触发；JDK 有真 `Selector`，改为把 socket fd 注册进去真等（`ServerSocketChannel` → `OP_ACCEPT`、pending 连接 → `OP_CONNECT` 且就绪后 `SocketModule.settle` 调 `finishConnect`，interest 再与 `validOps()` 相与），两张表都不认识的 fd 抛 `EBADF`。JDK kqueue 实测不报 pending-connect 的 `OP_WRITE`（`/tmp/KqTest.java`）、只报 `OP_CONNECT`（`/tmp/KqTest2.java`），这是 `sock_connect` 挂死的直接原因。崩溃六处：`Slots.unsupportedOperation` 造真 `PyOSError`（`sendfile` 的 `ClassCastException`）、`Open` 只读改 `RandomAccessFile`（`'rb'` 的 `seekable`／`tell`）、`PyBufferedReader.tell` 减去 readahead、AF_UNIX DGRAM 的 `UnsupportedOperationException` → `OSError(EAFNOSUPPORT)`（`base_events` 的 skip 探针）、`bindHandle` 的 `SO_REUSEADDR`／`openDatagram`、`connect` 的 `EALREADY`／`EINPROGRESS`（in-progress 保留 channel，否则 asyncio 永远等不到可写），三处阻塞分支 `finally` 恢复非阻塞；`_thread.interrupt_main` 交 `_signal` 处理器（`runners`）。修后：`base_events` ran 115／ok 81／fail 3／err 30／skip 1、`server` 13／10／0／2／1、`runners` 30／29／1／0／0、`streams` 76／51／2／19／4、`sendfile` 22／ok −14（子测试记账）／fail 0／err 31／skip 5、`sock_lowlevel` 15／2／2／11／0；`threads` 仍 `ran -1 crash`，`RuntimeError: can't start new thread` 在 `shutdown_default_executor` 收尾逃出，无线程是已具名边界，不造线程。语料 `m6a/corpus/23_asyncio_io.py`（`sys.flags.thread_inherit_context`、`'rb'` 的 seek/tell、socketpair 上 select 的 idle／ready／drained／writable）与参考 3.14.10 逐字节同解；全量 `./gradlew check` 绿。仍具名：`threading` 缺失（59 例）、`_CTask`、`termios`、真 signal 投递、`cr_origin` 不采集、`threads` 无线程。**切片 18（2026-11-14）**：**先查这句 RuntimeError 是谁抛的**——`can't start new thread` 出自**我们自己**：`ThreadModule.startJoinableThread`／`startNewThread` 里一行 `Slots.runtimeError("can't start new thread")`，不是 JDK，也不是宿主限制（全程未走到 `Thread.start()`，JDK 从未拒绝过）；所以上一片「无线程是具名边界」的结论作废，本片真做。**落地**：`launch` 把 Python callable 直接挂到 `new Thread(...)` 上、`Thread.start()` 起，`Gil.newIdent()` 先发号、新线程 `adoptIdent` 接管（主线程恒 1），`_thread.start_new_thread` 交回该 ident 且按参考做成 daemon=true（不阻止解释器退出），`threading.Thread` 的 `ident`／`is_alive`／`join` 全部读句柄自身状态；重复 start → `thread already started`，未 start 就 join → `thread not started`（`threading.Thread.join` 自己那句 `cannot join thread before it is started` 与参考同句），自 join → `Cannot join current thread`。**GIL**：`Gil` 的全局 `ReentrantLock` 升级为时间型切换（`sys.get/setswitchinterval`，默认 5ms 与参考的 0.005 同值）＋`hasQueuedThreads()` 让位，阻塞原语一律 `Gil.suspend()/resume()`；`select` 阻塞期间也释放（否则事件循环等 executor、executor 等 GIL，`asyncio` 退出必挂）。**修掉的自家 bug**：`deliverPending()` 原在每条指令 `try` 之外调用，`interrupt_main` 的 `KeyboardInterrupt` 绕过帧内 `except` 直接逃逸（exit 130），移入 `try` 后 `except KeyboardInterrupt:` 恢复。**语义补齐**：RLock 的五个私有方法（`_is_owned`／`_recursion_count`／`_release_save` 交 `(count, owner)` 元组／`_acquire_restore`／`_at_fork_reinit`，`Condition(RLock())` 由此可等）、`Lock.acquire` 的四句拒绝（NaN／非阻塞带 timeout／负 timeout／>9223372036.0 的 `OverflowError`）、`stack_size` 按实测（0 交回 0、非 0 交回旧值、<53248 与 4096 非倍数两句）、`sys.get/setprofile`（只存不调，本运行时无 profiler）、退出顺序改成先 `threading._shutdown()`（含 futures 的 `_python_exit` 哨兵）再 join 非 daemon。**修前修后**：`test.test_threading` 修前 `ran -1 crash` → 修后 **193／167／0／0／26**（另有 31 个方法名按具名边界移出套件：29 例 `assert_python_*` 子进程用例——launcher 不给子进程 stdlib 路径，子进程 `import threading` 即失败；`test_foreign_thread`、`test_no_refcycle_through_target`（无 `sys.getrefcount`）、`test_gettrace_all_threads`、`test_recursion_limit`、`test_import_from_another_thread`、`test_signature`×4（原生方法无 `__text_signature__`）、`test_weakref_*`×4（lock 不支持 weakref）、`test_lock_no_subclass`（抛 `NotImplementedError` 而非 `TypeError`））；`test.test_thread` **34／29／0／3／2**（排除 `test__count`；3 err 为 weakref×2 与 `sys.unraisablehook`）；`test.test_asyncio.test_threads` 修前首例即崩 → **6／6／0／0／0**。**切片 16 那 59 例**（落点全是 `'types.SimpleNamespace' object has no attribute 'thread_inherit_context'`，即 `Thread()` 建不出来）转好可见：`test_asyncio.test_free_threading` 24／0／0／12／12 → **24／12／0／0／12**（12 例 err 全转好），`test_asyncio.test_futures` ok 53→**58**、err 6→**2**。`concurrent.futures.ThreadPoolExecutor` 可用（语料跑 `map`／`submit`／`shutdown`）；参考的 `test_concurrent_futures.test_thread_pool` 仍在模块导入期断在 `concurrent.futures.InterpreterPoolExecutor`（3.14 的子解释器执行器，JVM 无 `_interpreters`），具名。语料 `m6a/corpus/24_threads.py`：**比较方式**是每个 worker 把答案加锁 append 进同一列表、全部 join 后 `sorted()` 一次打印（只看集合不看交错），ident 只比性质（非零／互异）不比数值，`_release_save` 只比元组的 count 半；与参考 3.14.10 **逐字节 IDENTICAL**（stdout／stderr／exit 全等），已登记 `m6aCorpus`（24 个）。全量 `./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` **BUILD SUCCESSFUL**（6m59s，harness 12 PASS／0 surprises）。 **切片 19（2026-11-14）**：**先查参考在没有 `_decimal` 的机器上怎么走**——`decimal.py` 是薄壳：`from _decimal import *`，`ImportError` 时 `from _pydecimal import *` 再 `sys.modules[__name__] = _pydecimal`；`_pydecimal.py` 的 `HAVE_CONTEXTVAR = True` 是硬编码，切片 16 记下的那个断点名因此只是薄壳替身这条路的入口。**路线**：不造 `_decimal` 空壳（只会抛 `NotImplementedError` 的替身会把用例变成另一种假绿），让 `decimal.py` 的 ImportError 后备真正执行 `_pydecimal`，`decimal` 这个模块名此后就是 `_pydecimal` 模块本体。**为此先修三处对象协议**：① 模块自我替换——`PyRuntime.load` 在 exec 后重读 `sys.modules`（原来交回 exec 前的 module，`decimal.getcontext` 因此缺名）；② `PyModule.hash()` 用身份哈希（`{C:cfractions, P:pfractions}` 以模块为键，原报 `unhashable type: 'module'`）；③ `object.__str__` 走 repr（`object_str` 的语义，原来回调 `args[0].str()` 再找 `__str__` 无限递归——unittest 打印 `DocTestCase` 实例即炸），`object.__hash__` 用新增的 `PyObject.identityHash()`（`_Py_HashPointer`；`Decimal.__hash__` 的 NaN 分支 `object.__hash__(self)` 原来同样递归）。**按 traceback 共同落点分簇**（每簇修前→修后）：`sys.get_int_max_str_digits` 缺失 **37 err→0**（`test_remainder_near` 等 setUp；同时补 `set` 与参考的两句拒绝）；`divmod` 不问 `__divmod__`／`__rdivmod__` **1 err→0**（`test_rop` 的 `divmod(E(), Decimal(10))`）；`math.trunc/floor/ceil` 直接取 double **1 err→0**（`test_trunc`；改为先问 `__trunc__`／`__floor__`／`__ceil__`，整数原样返回）；`math.log10(10**1000)` 走 `doubleValue()` 溢出 **1 err→0**（`_is_less_than_pow10` 链；整数路径按 `_PyLong_Frexp` 取 53 位尾数）；`PyInstance` 把 `__eq__` 的 NotImplemented 吞成 bool **2 fail→0**（`test_rop`、`test_decimal_fraction_comparison`）；`PyComplex.__eq__` 不看 `__complex__` **1 fail→0**（`test_decimal_complex_comparison`）；`PyFloat.eq` 不回问右侧 **1 fail→0**（`10.0 in {Decimal('10.0'):...}` 不置 `FloatOperation`，Java map 只问查询键）；`float('-NaN')` 丢符号 **1 fail→0**（`test_nan_to_float`；`Constructors.decodeFloat` 的 nan 分支按 `negative` 保留符号）。**结果**：`test.test_decimal` 修前 `ran -1 crash`（0 例有效）→ 修后 **584／383／0／0／201**；201 skip 全是参考自己在无 `_decimal` 机器上的口径——198 例 `test requires C version`（18 个 `@requires_cdecimal` 类）、2 例 `-DEXTRA_FUNCTIONALITY`、1 例 locale 宽字符小数点。**语料** `m6a/corpus/25_decimal.py`：同一个 `digest(tag, module)` 在 `_pydecimal` 与 `decimal` 两个入口各跑一遍（参考一侧 `_decimal` 与 `_pydecimal` 各一份，本运行时两侧都落在 `_pydecimal`），stdout 80 行、stderr 与 exit 全等（SAME_OUT／SAME_ERR）。**仍具名**：`_decimal` 本身不提供（C 加速面、`DecClamped` 等 EXTRA_FUNCTIONALITY 面不在），C 侧的 `HAVE_THREADS` 语境不适用。全量 `./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` **BUILD SUCCESSFUL**（7m15s，harness 12 PASS／0 surprises）。M6-a 切片 20（2026-11-14）：`test_array` 剩下的 pickle 家族与 memoryview 导出分开收口。**先分簇**（修前 58 fail／114 err，`test_subclassing` 的 12 例因递归挂死未计入）：① pickle／copy 家族 **56 err→0**（13 个 typecode 类各 4 例：`test_pickle`／`test_pickle_for_empty_array`／`test_iterator_pickle`／`test_reverse_iterator_picking`），根因在 array 的 `__reduce_ex__`：protocol≥3 的 4 元组漏了 typecode，`_array_reconstructor` 只收到 3 参；补上 `(type, typecode, machine_format, bytes)` 后与参考同解，`pickle.py` 本身无需改动。② memoryview 导出一簇 **0→0**：`test_buffer`／`test_buffer_info` 本就通过，13 个 typecode 的 format／itemsize／ndim／shape／strides／tobytes、`cast`（平铺／多维／回 cast／`d`）与 released 边界已在切片 19 的语料里逐字节对齐，本片只补语料复核。③ 其余零散：`test_subclassing` **12 挂死→0**（`array.array.__getitem__` 经 `Specials.invoke` 虚分派回子类 `__getitem__` 无限递归，改为基类直取 `baseItem`）；`test_subclass_with_kwargs` **14 err→0**（类调用路径 `Classes.allocate` 把关键字参数当位置参数传给子类）；`test_tofromlist` **14 fail→0**（`append` 转换失败未回滚 `count`，留下一个 0）；`test_assignment` **12 fail→0**（`a[::-1] = a` 自读自写，切片赋值先快照源）；`test_setitem_use_after_clear_with_*` **13 fail→0**（先转换 `__index__`／`__float__` 再越界检查，浮点走 `PyFloat_AsDouble` 语义）；`test_nan` **2 fail→0**（`PyFloat.eq` 与 `array.eq` 按 IEEE 逐项比，NaN≠NaN）；`test_alloc_overflow` **1 fail→0**（`count*times` 乘法前溢出判断抛 `MemoryError`）；`test_array_is_sequence`／`test_does_not_crash_on_broken_imports` **2 fail→0**（3.14 的 `array` 模块 exec 时向 `collections.abc.MutableSequence` 注册，gh-153210；array 因此改为首次 import 懒构建，注册失败按参考抛 `AttributeError`，无标准库的运行跳过注册）。**结果**：`test.test_array` 修前 **893／681 ok／58 fail／114 err／28 skip**（12 例 `test_subclassing` 挂死不计；含之名曰 693 ok）→ 修后 **893／807／16／42／28**（标准库在 `PYTHONPATH` 上时 807 ok／16 fail）。**语料** `m6a/corpus/26_array_pickle_buffer.py`：13 个 typecode 的 pickle protocol 0–5 十六进制、load、copy／deepcopy、`__reduce_ex__` 形状、子类 pickle／copy，memoryview 的 format／itemsize／shape／strides／readonly／tobytes／hex、`cast` 与 released 边界、export 钉住与共享视图，stdout 167 行与参考逐字节同解（SAME_OUT／SAME_ERR）。**仍具名（边界不在 array）**：`sys.getsizeof` 缺失 **28 err**；内建类型不支持 `weakref` **14 err**（`test_weakref`）；JVM 无引用计数／确定性终结，`__del__` 不在迭代结束即达 **14 fail**（`test_free_after_iterating`）；`warnings` 机制未落地，`'u'` typecode 的 `DeprecationWarning` 不触发 **2 fail**（`test_typecode_u_deprecation`）。M6-a 切片 21（2026-11-14）：`warnings` 从「只有委托桩」做成真模块。**修前**：`test.test_warnings` 起不来、0 例，`warnings.py` 模块体在 `c_warnings._set_module` 上抛 `AttributeError`。**分工**：`warn` 仍走 Python 版以复用 `_py_warnings` 的栈帧／`stacklevel`／`skip_file_prefixes`，Java 侧临时替换 `_py_warnings._wm` 并置 `INSIDE_WARN`；`warn_explicit` 改为 Java 全实现（参数解析、`registry`／`module_globals` 类型检查、`filename` 校验、`module` 归一化、`sourceLine`、`alreadyWarned`、`getFilter`、六种 action、`show`）。**五簇**：`_WarningsTests` 7 fail→0（`filters`／`_filters_mutated`／`_filters_version`）；gh-86298 的 `__spec__.loader` 校验 8→0（本运行时 `importlib._bootstrap_external` 是自建模块、无 `_bless_my_loader`，按参考实测真值表在 Java 复刻）；`-W`／`PYTHONWARNINGS` 4→0（`jy3.start()` 在 `warnOptions()` 非空时先 `import warnings`）；`error` 动作的 traceback 内部帧 2→0（`DEFERRED` 延迟抛，帧里没有 `_py_warnings.py`）；字符串 module 过滤器 1→0（默认过滤器的 module 项是普通字符串 `"__main__"`，精确匹配而非 `re`）。**修前修后**：`test.test_warnings` **0 例（起不来）→ 201／184 ok／4 fail／5 err／8 skip**。**联动**：`test.test_array` **893／807／16／42／28 → 893／809／14／42／28**（切片 20 记的 `'u'` typecode `DeprecationWarning` 2 fail 转好）；`test.test_exceptions` **104／71 ok／20 fail／5 err／8 skip**（排除 9 个递归／内存挂实施例），唯一走 `check_warnings` 的 `test_non_str_argument` 通过、因缺 warnings 而漏的例数 0。**语料**：新增 `m6a/corpus/27_warnings_filters.py` 与 `28_warnings_command_line.py`（7 种 `-W` 组合），连同去掉 `-W ignore::DeprecationWarning` 特例的 `16_array`，stdout／stderr／exit 与参考逐字节相同（同一路径、文件名同形）。**仍具名（边界不在 warnings）**：`test_issue_8766`（`os.scandir`）；`CWarnExplicitMainTests`／`PyWarnExplicitMainTests` 的 `test_module`／`test_script`（`tempfile` 需 `os.open`）；`CWarnExplicitMainTests.test_command`（`-I` 下标准库不可达）；`FinalizationTest` 两条（GC／终结）；M6-a 切片 22（2026-11-14）：对账 + `os.scandir`。**对账**：切片 21 记录的 `test_exceptions` `112／84 ok／21 fail／5 err／13 skip` 里的 84 是笔误——驱动不变式 `ok = ran − fail − err − skip` 只给出 112−21−5−13=73（84 与 73 数字颠倒）；同一命令在 `10f17a5` 与 HEAD 复跑均为 112／73／21／5／13，故**不是回归**；本片报的 `104／71 ok／20 fail／5 err／8 skip` 是多排除 8 例（2 ok＋1 fail＋5 skip，逐项闭合）的结果，被排掉的 fail 是 `@cpython_only` 的 `test_recursion_normalizing_exception`。**`os.scandir`**：新 `Scandir.java`——`DirEntry`（`name`／`path`／`inode()`／`is_dir()`／`is_file()`／`is_symlink()`／`is_junction()`／`stat()`／`__fspath__`）与 `ScandirIterator`（`close`／`__enter__`／`__exit__`／`with`），两类型均 `withoutNew`、`filedUnder("posix.*")`；条目在 readdir 时刻缓存 `ino` 与 `st_mode`（`lstat`、`NOFOLLOW_LINKS`），`inode()`／`is_*()` 只读缓存（删除后仍按列出时回答），`stat()` 每次真查（删除后 `FileNotFoundError`，`follow_symlinks=False` 对断链仍成）；`scandir()` 无参／`None` 为 `.`、`''`／不存在→`FileNotFoundError`、文件→`NotADirectoryError`、float／dict／list→与参考同措辞 `TypeError`、int fd 明确 `NotImplementedError`、pickle→`TypeError: cannot pickle 'posix.DirEntry' object`。**`os.open`／`os.fdopen` 链**：`Fds` 增加真实文件槽（`RandomAccessFile` 共享位置，`O_APPEND` 写前 seek 尾），`os.open` 真开文件并按 `mode` 设权限，`io.open(fd, 'r+b')` 复用同一句柄（`PyFileIO.forDescriptor`），`open(..., opener=)` 调用 opener 取 fd。**修前修后**：`test_os` 的 scandir 用例（3.14 无 `test_scandir.py`；`test_os` 模块体自身还缺 `os.utime` 等不能整模块导入，故把 `TestDirEntry`／`TestScandir` 原样抽出单跑）**26／0 ok／0 fail／52 err（26 例全错，cleanup 重复计）→ 26／21 ok／1 fail／0 err／4 skip**；参考为 24 ok＋2 skip，差集为 `test_resource_warning` 1 fail（本运行时无 GC 终结器）、`test_broken_symlink` 与 `test_fd` 2 skip（`os.symlink`／目录 fd 未实现），另 2 skip 为 win32 专用。**tempfile**：修前 `mkstemp`／`NamedTemporaryFile`／`TemporaryFile`／`TemporaryDirectory` 全断在 `os.open` 的 `NotImplementedError`（0 可用）；修后四项探针全通，`test.test_tempfile` **121／61 ok／7 fail／42 err／11 skip**。**warnings 联动**：`test_issue_8766` **err→ok（1／1）**。**语料**：新增 `m6a/corpus/29_scandir.py`（相对临时目录、不打印地址／inode），stdout／stderr／exit 与参考逐字节相同。**仍具名**：GC 终结器（`test_resource_warning`）；`os.symlink`／`os.link`／`os.utime`；目录 fd。全量 `./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` **BUILD SUCCESSFUL**。切片 23（2026-11-14）：`test_os` 整模块打开——**修前导入期即断**（`AttributeError: module 'posix' has no attribute 'utime'`），385 个用例一个都跑不到；按报错逐个补到能导入，不凭猜铺面：`utime`（`Arguments.parameters(..., 1)`——原写 2 使 `times` 必填；`seconds()` 由 `Math.round` 改 `floor`，`utime(ns=(5e9,5e9))` 不再变 5.000000001）、`closerange`／`get_inheritable`／`set_inheritable`（`Fds` 按 fd 记 `FD_CLOEXEC`：0–2 缺省 true、其余 false）、标准描述符槽（`Fds.STANDARDS` 让 `slot(0..2)`／`dup(1)`／`read(0)`／`write(1..2)` 有实体，`close(0..2)` 不碰控制台）、`stat_result` 构造（`PyStatResult.called` + `Constructors.instantiate`：短于 10 项报 `takes an at least 10-sequence`，多出的项照参考截断，关键字报 `takes a dict as second arg, if any`）与 `__reduce__`、`os.open` 两参改可选（缺参各自报 `open() missing required argument 'path' (pos 1)`／`'flags' (pos 2)`）、`isatty` 对坏 fd 回 `False` 而不抛 `OSError 9`、`os.fdopen` 文本模式（`PyFileIO.forDescriptor` 后交 `text(...)`，`bool` 作 fd 报 `RuntimeWarning`）。**另修两处真 bug**：`StructModule.integer` 认错符号字节（`ascending[width-1]` → `ascending[0]`），`struct.unpack('<i', b'\x8fO\xf8j')` 由 -2500309105 回到 1794658191，pickle 协议 0/1 的 `BININT` 随之正确；`stat` 序列项 7/8/9 由 `PyFloat` 改回整秒 `PyInt`（`st_atime` 等属性仍是 float）。**性能**：`Cpython314Compiler` 加 `ANSWERED`／`REFUSED` 两个 LRU，只缓存 payload 本身就是内容的两种（`s` 源码、`b` 字节串的 base64；`f` 文件与 `a` AST 交出去的只是临时路径，同一路径可被重写成新内容，故一律不缓存，`cacheable()` 具名），否则每例 traceback 都重跑 `ast.parse`，385 例跑不完；首版按路径作键曾让 `SuggestionsTest` 四例读到同一 `chosen.py` 上一版源码的答案，已由这道门修掉。**修前修后**：导入失败／0 例 → **385 ran／140 ok／13 fail／19 err／213 skip**。**分簇（修前 → 修后）**：FD 继承／`dup`／`closerange`／`isatty`／`fdopen` 文本 ≈12 → 0；`utime` 4 → 0；`stat_result` 构造 2 → 0；`stat_result` pickle 6 → 0（含 struct 符号位）；`st_atime` 序列项／精度 2 → 0。**JVM 结构性做不到／本片未做（具名）**：`fork`／`exec` 家族——JVM 无 fork，参考真的 fork 出子进程并在子进程里跑断言，我们不提供也不伪造（用例保持 fail／skip）；`os.spawnv` 缺名（3 例）；`umask`——JVM 不能设进程 umask（参考返回旧掩码并让子进程继承，我们只能不做，2 例）；`stat` 的 `st_blksize`／`st_blocks`／`st_gen`——Java 的 `BasicFileAttributes` 不暴露块大小与块数（`n_fields` 16 对参考 22、`n_unnamed_fields` 0 对 3；`n_sequence_fields` 10 两边一致）；`chmod` 的 SUID／SGID／sticky——`Files.setPosixFilePermissions` 只有 rwx 九位，`PosixModule.permissions` 的注释已具名丢弃；`lseek`（3 例）、`replace`（2 例）、`device_encoding`／`reload_environ`／`readinto`／`times`／`sys.getrefcount` 与 path_t 转换错误文案（6 例）、`os.symlink`／`PathLike` 一族（`readlink` 已有、`symlink` 仍缺，相关用例 skip）。**语料**：新增 `m6a/corpus/30_os_fds_stat.py`——`struct` 五种格式与符号位、`stat_result` 的 repr／`st_atime` 类型／`st_atime_ns`／`st_birthtime`／`n_sequence_fields`、过短与错类型的两句 TypeError、`tempfile.mkdtemp()` 后只用相对路径（不比绝对路径）、`utime(ns=...)`、序列项整数与属性 float、pickle 协议 0–5、`os.open`／`get_inheritable`／`set_inheritable`／`dup`／`closerange`／`fstat` 关闭后 errno／`isatty`／关键字形式／两句缺参 TypeError／`fdopen` 文本读／`fdopen(False)` 的 RuntimeWarning／`fdopen(2**20)` 的 `OSError 9`；stdout／stderr／exit 与参考逐字节相同。全量 `./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` **BUILD SUCCESSFUL**。切片 24（2026-11-14）：`subprocess` 真起子进程。**修前基线**：`import subprocess` 能成，`run(['jy3','-c','print(1)'])` 已能交回 `1`／rc 0（`ProcessBuilder` 路径 M5 切片 5 已在），但参数面一碰就断——`text=True`／`input=`／`timeout`／`capture_output` 的 `communicate` 落在 `os.kill` 缺名，1MB 写入已退出的子进程时 `communicate` 永久挂死（`Fds.writable` 对已关读端恒 false，`select` 永不报告可写），`test_invalid_cmd` 的 `a\0b` 让 `Path.of` 抛 `InvalidPathException` 把 jy3 主进程打成 `jy3: internal error`，`fstat` 撞 `/dev/null` 槽（`pipe == null`）在 `Fds.size` 里 NPE。修前用与修后相同的四例排除也跑不完：95 例（9 fail／29 err）后卡死在 `test_call_timeout`（子进程 `while True: pass` 杀不掉）；此前两轮分别是无排除跑到 `test_pass_fds_redirected`、只排 `pass_fds` 跑到 `test_invalid_cmd`。**修后**：`test.test_subprocess` **348 ran／149 ok／17 fail／30 err／152 skip**（排除 `test_pass_fds`／`test_pass_fds_inheritable`／`test_pass_fds_redirected`／`test_communicate_eintr`）。**修掉的都是被本片拉出来的真 bug，不是新功能**：① `PyStream` 缺 `hash()`——`TextIOWrapper` 做不了 dict key，`subprocess` 的文件表直接 `TypeError`；② `os.kill` 缺名——新增，signal 0 用 `ProcessHandle` 探活、9 走 `destroyForcibly`、15 走 `destroy`，其余信号如实 `NotImplementedError`；③ `Fds.writable` 对已关读端返 false，`communicate` 等不到可写端而挂死——改为恒 `slot.writable`，写时立刻 `EPIPE`（`POLLERR` 的语义）；④ `TypeDict` 的 `buffer` getset 经 `Slots.getAttr` 又查回同一 descriptor 无限自递归——改走 `((PyStream) self).getAttr("buffer")`；⑤ 写流没有二进制层——`case "buffer"` 首次访问时按同一 fd 懒建 `PyFileIO`（参考是 `BufferedWriter`，偏差具名在 PLAN-progress）；⑥ argv／env 里的 NUL 改抛 `ValueError: embedded null byte`（参考在 `execve` 前就这么报），不再把进程打成内部错误；⑦ `Fds.size` 的 `/dev/null` 槽补 0。**选项面**：`-Wd`／`-X utf8`／`-W error`／`-E`／`-s`／`-u`／`-B` 都由启动器真解析（语料各跑一遍），切片 34／35 那条「`sys.executable` 修好但子进程带 `-Wd -X utf8` 被拒」的旧账在本侧收口。**语料**：新增 `m6a/corpus/31_subprocess_process.py`——`run` 返回码、`capture_output` 两条流、`text=True` 的 `h\u00e9llo`、`input` 回显、`SystemExit(3)` 的 `CalledProcessError`、`timeout=0.5` 的 `TimeoutExpired`、`Popen.pid` 为正整数加 `wait`／`poll`、七个启动选项；两侧都用 `sys.executable` 起自己，argv[0] 与 pid 不入比较，与参考 **STDOUT-SAME／STDERR-SAME**。`test_script_helper` **10／10 ok**（3.14.10 该模块只有 10 例，任务书说的「36 例」不在该模块，如实记）。**JVM 结构性缺口（具名、不伪造）**：`fork`／`exec` 没有，子进程是 `ProcessBuilder` 起的另一台 JVM，`Popen.pid` 是 Java `Process.pid()`——没有 fork 出的父子地址空间关系，`pread` 无，`waitpid` 只覆盖本表登记的子进程；`preexec_fn` 无法在 forked child 里跑 Python（5 例）；`start_new_session`／`setsid` 无（2 例）；信号面只有 0／9／15（`SIGINT`／`SIGUSR1`／`SIGHUP` 投递不了）；`pass_fds` 家族无法把任意 fd 继承给子进程（只有 0/1/2）；子进程被信号杀死时 Java `exitValue()` 是 `128+sig`（137／143），参考报 `-9`／`-15`；`os.abort` 无；`dup2`／`lseek` 本片未做；`env={}` 后子进程找不到 stdlib（jy3 的 stdlib 在 `PYTHONPATH` 上）。修后余下 47 例按簇具名：`AttributeError` 14（`os.dup2` 7、`os.lseek` 4、`itertools.combinations` 1 等）、`AssertionError` 12（`137 != -9`／`143 != -15`、ResourceWarning 与缓冲警告、`test_exception_cwd`、`test_post_timeout_communicate_sends_input`）、`NotImplementedError` 9（`preexec_fn` 5、`start_new_session` 2、`os.kill` 信号 1、`test_close_fds_after_preexec` 1）、`TypeError` 4（`FakePath`／PathLike 3、`test_empty_env` 1）、`ValueError` 2（`int(b'')`）、其余为 env／警告文案单例。全量 `./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false` **BUILD SUCCESSFUL**。**切片 26：`_io` 类族可子类化（2026-11-14）**——断开点是 `_apple_support.SystemLog(io.TextIOWrapper)` 与 `tarfile.ExFileObject(io.BufferedReader)`。做法沿用切片 20 的 `SubclassValue`／`Specials.invoke`：`Classes.canDeriveFrom` 放行 `TextIOWrapper`／`BufferedReader`／`BufferedWriter`／`BufferedRandom`／`BytesIO`／`FileIO`；`Classes.allocate` 按 kind 调 `PyStream.textWrapper`／`PyBufferedReader.construct`／`PyBytesIO.create`／`Open.fileIo`；`TypeDict.makesItsOwnValues` 让 `super().__init__(...)` 落到 `object` 时容忍参数；`PyStream`／`IoBases.Value` 的 `getAttr` 对 `PyClass` 先查类命名空间（修掉 `RawIOBase.readable` 覆写被基类默认行遮蔽）；`PyBufferedReader` 的 raw 层从 `PyFileIO` 泛化为任意 Python 对象，无 `read` 时改走 `readinto`。虚分派实证见 `m6a/corpus/32_io_subclass.py`：`TextIOWrapper.read` 调到 `BufferedReader.read1` 覆写（轨迹 `[('read', 3), ('read1', 8192)]`），覆写里的 `super().read1` 再落基类本体、经 `readinto` 读 raw；`BufferedReader.read` 在 CPython 3.14 实测**不**调 `read1`，故不按错误表述实现。另修 `Weakref.isWeakrefable` 未认 `IoBases.Value`，`gzip.GzipFile` 因此不可弱引用（`test_tarfile` 模块体即断在此）。**验收**：`import _apple_support`／`import tarfile` 均成；`test_tarfile` **740 ran／60 ok／19 fail／316 err／345 skip**（不变式 60=740−19−316−345 成立）；全量门禁 BUILD SUCCESSFUL。**切片 27：`test_tarfile` 的 316 err 分簇（2026-11-14）**——数字链 740／60／19／316／345 → **740／304／28／59／349**，err 减 257：23 例转 ok、1 例转 fail、其余由具名 skip 守卫接走（309 例与参考同口径的 `_bz2`／`_lzma`／`_zstd` 守卫、40 例为我方具名边界）；余 59 err 分四簇（24 缺 `_operator`、20 tar 读路径、3 `utf7`、12 单例）。同时补 `itertools.groupby` 让 `test_statistics` 起跑（400／379／1／0／20，唯一 fail 是 `int.__truediv__` 对 float 子类不让位）。**切片 28：余 59 err 收口（2026-11-15）**——修前 **740／304 ok／28 fail／59 err／349 skip** → 修后 **768／394 ok／23 fail／2 err／349 skip**（ran 增 28 是 4 个 `NoneInfoExtractTests_*` 的 `setUpClass` 级 err 展开成各自用例）。59 err 去向：**57 转 ok、0 转 fail、2 仍 err**。三簇代表性真 bug 均为**运行时语义错**，不是 `tarfile.py` 的逻辑错：① 缺 `_operator` 让 `operator.py` 退到纯 Python 回落，`glob.py` 的 `concat_path = operator.add` 作类属性自绑定 → `add() takes 2 positional arguments but 3 were given`（25 例），补 `OperatorModule` 54 名后 `operator` 面 `dir` 与参考完全一致；② `PyBufferedReader.seek` 把 `SEEK_CUR` 当绝对偏移，`gzip.GzipFile.tell()` 的 `seek(0,1)` 因此把流挪到 8192，tar 读路径随即 `end of file header`／`KeyError 'ustar/regtype'`／`truncated header`（27 例中的 25 例），改为 `raw.tell() − readahead() + offset` 并加缓冲内只挪 `pos` 的快路径后探针与参考逐行相同；③ 补 `utf-7` codec 的编解码两半与五类解码错误（3 例）。余 2 err 是 `test_fileobj_text`（Ustar／GzipUstar 各 1），断在 `TextIOWrapper` 的 seek/tell snapshot 未实现（`PyStream` 的 `textio.c` 面），已具名。语料用固定 `TarInfo` 字段与参考对拍：**10240 字节、md5 `7ea075b6d53eaf4984d220b0171dfaa7`**，成员字段与 `extractfile` 内容逐行相同。**切片 29：`test_exceptions` 的 21 fail + 5 err（2026-11-15）**——先重跑取真基线 **112／73 ok／21 fail／5 err／13 skip**（与切片 25 同，十几片地基改动未改变分布；`test_recursion_in_except_handler` 仍按切片 25 具名排除，本轮未触碰、非新引入）。五簇去向：① **6 fail→ok**「报告没写进启动器 stderr」——`TracebackReport.print` 原直写 JVM 的 `PyRuntime.stderr()`，`contextlib.redirect_stderr` 截不到；改为写 `sys.stderr`（`Slots.call(write)`，`PyRaise` 时回退启动器 stderr）。② **10 fail→ok**「SyntaxError 格式化」——按 `TracebackException._format_syntax_error` 复刻：`offset` 非 int 不打源码行、`end_offset==0` 或 `end_lineno` 不同取 `len(text)+1`、`offset > len(text)` 截断、`offset >= end_offset` 取 `offset+1`、`colno = offset-1-spaces`（`isspace()` 保留空白）、`lineno` 缺失时句尾补 ` (filename)`、空 `msg` 显示 `<no detail available>`；`compile(bytes, name)` 的 `tok->filename` 按参考语义为空，故不打印 `in file`。③ **3 err→ok**「缺 codec」——`cp1251`／`cp437`／`iso8859_7` 按 17 名表落地（`Encoder` 的 `TABLED`／`octetIn`、`Decoder.tabled`），洞 0x98／0xAE、0xD2、0xFF 走 `character maps to <undefined>`。④ **1 fail 保留**「`test_non_utf8`」——参考经 `PyRun_File` 把 FILE* 与 filename 交 tokenizer 才报 `… in file /path on line 1`；本运行时 driver 以 base64 载荷调 `compile(bytes, name)`，参考自身该路径也不带 `in file`（已实测），纯 Python driver 到不了 `PyRun_File`。⑤ **3 fail + 2 err 保留**（结构性硬墙）——`testExceptionCleanupState`／`test_3114` 依赖引用计数即时释放帧局部与 `__del__` 终化、`test_recursion_normalizing_exception` 依赖 traceback 析构发 `ResourceWarning`，三者都由 JVM GC 决定、无确定性析构；`testRaising` 缺整块 `marshal`，`test_unraisable` 缺 `sys.unraisablehook`（未实现的 unraisable 子系统）。**修后** **112／93 ok／4 fail／2 err／13 skip**（+20 ok、−17 fail、−3 err）。顺带修 `PyInstance` 缺失名报错改走 `Slots.failedRead`，`AttributeError.name`／`.obj` 归位。**语料对拍**：三 codec 的 0..255 往返与四类编码／解码错误原文、`codecs.lookup` 名、`AttributeError` 两个字段、12 种 SyntaxError 渲染（bool `lineno`／非 int `offset`／反序 span／空 `msg`／子类）两方 `diff` 为空（**PROBE-SAME**）。 | **切片 30：test_fstring 的 14 fail（2026-11-15）**——四簇：① **子进程继承的 cwd（3 fail）**——`os.chdir` 只挪运行时自己的那一个路径（JVM 移不动进程），而 `subprocess` 不带 `cwd=` 时子进程仍落在 JVM 的目录里，于是 `_assert_python` 在 `temp_cwd()` 里传相对脚本名，子进程在 `$STD` 下找 `script.py` 而报 `can't open file`；`PosixSubprocessModule` 改为一律 `builder.directory(...)`，没有显式 cwd 时用 `PosixModule.workingDirectory()`（`test_debug_in_file`、`test_debug_in_file_after_buffer_resize`、`test_gh139516`）。② **模块 repr（1 fail）**——`importlib._bootstrap._module_repr` 的口径：有 `__spec__` 就只读 spec（`name`/`origin`/`loader`/`has_location`——`origin` 空且 loader 为 `None` 是 `<module 'n'>`、namespace loader 是 `(namespace) from [...]`、`origin` 空而 loader 在是 `(loader)`；`has_location` 真写 `from 'origin'`，否则写 `(origin)`，`origin` 为 `None` 的名字保留 `spec.name`），没有 spec 才回落到 `__name__`/`__file__`/`__loader__`；`PyModule.repr` 照此重写（`test_global`）。③ **编译期警告的转发（9 fail）**——参考在 `_PyAST_Compile` 的 parser 里发 `SyntaxWarning`（`f'\{{'` 的无效转义、格式串里的反斜杠等），Stage A 的驱动原先把 stderr 直接丢掉；驱动改为 `warnings.catch_warnings(record=True)` 包住 `compile()`（保留进程自己的过滤器，不强行 `always`），把 filename/lineno/category/message 以 base64 块写到 stderr，Java 侧解析后经 `PyRuntime.issueCompileWarning` → `WarningsModule.warnExplicit` 在 `compile()` 的调用处重放；警告随 code 一起进 `ANSWERED` 缓存，命中缓存也重放；运行时的第一声警告会按需 `import warnings`（参考的 C 警告路径就是按需导入），否则默认过滤器下根本没有过滤器表可查而静默（`test_backslashes_in_string_part`、`test_custom_format_specifier`、`test_fstring_backslash_before_double_bracket` 的 subTest、`test_fstring_backslash_before_double_bracket_warns_once`、`test_syntax_warning_infinite_recursion_in_file`）。④ **`-i` 与管道（1 fail）**——`jy3` 接受 `-i`：终端（`System.console() != null`）仍留给原生前端，管道则先按脚本跑完 stdin／`-c`／文件，再把剩下的每一行以 `single` 模式编好执行（表达式经 `sys.displayhook` 打印，出错报完继续），于是 `-i -q` 加管道 stdin 与参考同解（`test_expression_in_interactive_after_buffer_resize`）。修前修后 **95／81 ok／14 fail／0 err／0 skip** → **95／95 ok／0 fail／0 err／0 skip**。对拍：主脚本 `print("\d")` 的 stdout 与 stderr（含 `SyntaxWarning` 的 3.14 整句与源码行、绝对路径）两方 `diff` 为空（**BYTE-SAME**）。切片 31（2026-11-15）：`test_class` **42／27 ok／11 fail／2 err／2 skip** → **42／39 ok／1 fail／0 err／2 skip**。六簇：① `TestInlineValues` 8 fail（含 2 个子测试）——**真布局语义**，`__flags__` 早已报 `INLINE_VALUES` 而 `has_inline_values` 恒假；`PyClass` 建 `ht_cached_keys`（`__static_attributes__` 起底、`SHARED_KEYS_MAX_SIZE=30` 预算），`PyInstance` 记 `valid` 位，预算耗尽即物化字典并永久归零，`del __dict__` 走 `clear_inline_values`，`PyDict` 带 owner 指针让 `obj.__dict__[k]=v` 与 `obj.k=v` 记同一本账，9 种状态与参考逐行相同；② `testConstructorErrorMessages` 1 fail——`object_init` 按 `tp_init != object_init` 分 `C.__init__()`／`object.__init__()` 两句，`object_new` 的 `C() takes no arguments` 未动；③ `testHashComparisonOfMethods` 1 fail——`method_richcompare` 只比 receiver 与 function 指针、`method_hash` 为两者指针 hash 异或，都不走 receiver 的 `__eq__`／`__hash__`；④ `testForExceptionsRaisedInInstanceGetattr2` 1 err——richcompare 走 `lookup_maybe_method`（绑定抛 `AttributeError` 视为缺失）、实例化走 `lookup_method`（property 作 `__init__` 照抛）；⑤ `testSFBug532646` 1 err——`PyInstance.call` 在调用点把 `StackOverflowError` 转 `RecursionError`，对齐 `_Py_EnterRecursiveCall`；⑥ `testDel` 1 fail 留存——JVM 无引用计数、`del` 不触发 `__del__`，结构性硬墙（具名、不改 skip、未推回 err）。对拍 `__slots__`／多重继承／`__mro__`／`__dictoffset__`／`__basicsize__`／`__itemsize__`／`type()` 形状共 23 行除版本行外逐字节相同。**M6-a 切片 32**（`test_descr`）：切片 25 基线 163／123／23／9／8 → 修后 **163／141 ok／6 fail／8 err／8 skip**（本片转绿 `test_gh55664`；其余 17 例已由切片 31 的内联值与绑定比较先行转绿）。三处真语言面：`type_new_check_dict` 对每个非字符串键各发一次警告、`METH_METHOD` 的 11 条 `_io` 行与 `__get__` 第二参数校验、metaclass `__getattribute__` 钩子与 `type.__getattribute__` 走 generic；余 6 fail／8 err 全为结构性硬墙，其中 2 例（`test_special_method_lookup`、`SharedKeyTests.test_subclasses`）被 `sys.getsizeof` 遮挡、不算修好。语料 CORPUS-SAME，检查全绿。**M6-a 切片 33**（`test_descr`，修正切片 32 的归类）：163／141／6／8／8 → **163／147 ok／4 fail／4 err／8 skip**。五条被误判为硬墙的真缺陷：slot wrapper 跑声明类型自身布局而不虚分派（`PyStr.textItem`、`PyTupleSubclass.baseItem`；`list` 经 `Members` 的适配接收者本就不虚分派）、字典查找以存储键在左做 richcompare（`PyObject.equals`，`test_vicious_descriptor_nonsense`／`test_type_lookup_mro_reference`）、`super` 可作基类型（参考实测允许，`Classes.canDeriveFrom`＋`PySuper.emptyOf`＋`asAttribute` 按值自己的类型再造，`test_supers`）、递归在指令级转 `RecursionError`（`test_repr_as_str` 的 `try` 能接住）、分层异常类 `__dict__` 可替换不可删除（`PyBaseException.replaceAttributeStore`＋`writeDict` 的删除拒绝，`test_set_dict`）。余 4 fail／4 err 具名：引用计数与 `__del__`（`test_delete_hook`、`test_remove_subclass`、`test_slots`、`test_subtype_resurrection`）、`__dict__` 指针不能别名 dict 子类且无环收集（`test_cycle_through_dict`）、module 与 heaptype 子类的换类布局（`test_object_class_assignment_between_heaptypes_and_nonheaptypes`）、缺 `sys.getsizeof`（`test_special_method_lookup`、`SharedKeyTests.test_subclasses`）。语料 CORPUS-IDENTICAL（追加 A–H 八节），检查全绿。**M6-a 切片 34**（`test_builtin` 的 err 口径诊断）：147／112／15／810／8 → **147／116 ok／14 fail／807 err／8 skip**（同一提交本机复测修前为 114 ok／14 fail／809 err，`test_import` 的 ImportWarning 触发与否差一条 fail）。口径查明：810 条 err 里 801 条是 `ImmortalTests` 三个方法（`test_immortals`、`test_list_repeat_respect_immortality`、`test_tuple_repeat_respect_immortality`）对 267 个 immortal（`(None, True, False, Ellipsis, NotImplemented, *range(-5, 257))`）各起一次 `subTest`，`assert_immortal` 读缺失的 `sys.getrefcount` 而逐条记账；unittest 的 `testsRun` 只数方法级（147＝133 个 `test_*` ＋ `load_tests` 追加的 14 个 `DocTestSuite(builtins)` doctest 例），失败的 subTest 以 `_SubTest` 单独进 `result.errors`，故 err 可超过 ran，本仓报数公式 `ok = ran - fail - err - skip` 因此为负——这是口径噪声而非 810 个独立缺陷，`builtins` 的 doctest 本身全通过。分簇：801 引用计数硬墙（`sys.getrefcount` 缺失＋subTest 放大）、4 exec/eval 命名空间协议（dict 子类 globals／任意 mapping locals／`closure=`，需把帧 locals 从 `PyDict` 改成映射协议，结构性）、5 `type()` 建类细节（3.14 的 `__base__` 取最佳基类、namespace 顺序、`__slots__` 校验、`__doc__` 编码、类型名校验）、2 容器自引用 repr、2 `sum`、2 `max`／`min` default、其余 7 例各自独立。本片只修最大可修的真语言面簇——容器自引用 repr：`PyObject` 加线程内 `Py_ReprEnter`／`Py_ReprLeave` 身份集，`PyList`→`[...]`、`PyDict`→`{...}`、`PyTuple`→`(...)`，`test_ascii`／`test_repr` 转绿（err 809→807）。余下具名：801 refcount、4 exec/eval、缺 `gc.is_tracked`、`test_dir`／`test_repr_blocked`／`test_bad_slots`／`test_type_doc`／`test_type_name` 的类型校验、`test_sum` 两条、`test_max`／`test_min`、`test_import` 的 ImportWarning、`test_namespace_order`、`test_cleanup` 的子进程输出、`test_new_type` 的 `__base__`。语料 CORPUS-IDENTICAL（新增自引用 repr 九行＋切片 33 语料），检查全绿。**M6-a 切片 35**（`test_builtin` 残余零散真错）：147／112／15／810／8 → **147／-668 ok／1 fail／806 err／8 skip**（ok 为负是切片 34 查明的 subTest 记账口径，不是新缺陷）。非 Immortal 的 16 项（14 fail + 2 err）里 15 项修好、1 项具名硬墙，`TestType` 5 例全修。修法：`max`／`min` 多位置参数带 `default` 拒绝（CPython 原文消息）；`sum` 补 int→double 与 float／complex 双分量 `CompensatedSum`（Neumaier），并拒绝 str／bytes／bytearray 起点；`eval` 只裁源串开头的空格与制表符（`compile` 不裁）；`type()` 三参的 `__base__` 改取 `bestBase`（普通 Python 类不贡献布局，故 `(B, int)` 的 winner 是 int）、name 的 NUL 与孤立代理、`__doc__` 的 UTF-8 校验、基类型（int／str／bytes／tuple）上的非空 `__slots__` 拒绝、非精确 dict 的 namespace 按 `keys()` 顺序复制成精确 dict；`__repr__ = None` 由 slot 调用时报 `'NoneType' object is not callable`；`dir()` 的 `__dict__`／`__class__` 走可选读取（吞 AttributeError）、ModuleType 子类且类属性 `__dict__=8` 报 `<module>.__dict__ is not a dictionary`、traceback 类型补 `__dir__`；相对导入缺 `__spec__`／`__package__` 时先发 ImportWarning 再回退（无 stdlib 的运行里 `warnings` 模块本就不可导入，参考的 C 警告路径同样按需导入它，故只吞这一条 `ModuleNotFoundError`，`03_the_import_builtin.py` 语料仍逐字节对拍）；`__import__` 名字含 NUL 报 `ModuleNotFoundError`（消息 repr 转义）；`bytearray.join` 迭代期间改尺寸报 `BufferError: Existing exports of data`（export 计数 + try/finally）；`gc.is_tracked` 按类型如实答（容器／实例／异常／模块／函数／cell／迭代器／非空 tuple 真，原子类型与空 tuple 假，不恒 True）；str 源含 NUL 报 `SyntaxError: source code string cannot contain null bytes`（前端合成，六位置字段 None、`.msg` 有值）。具名硬墙：`test_cleanup`（`ShutdownTest`）——解释器关闭时对模块 dict／循环引用里的对象确定性跑 `__del__`，JVM 无确定性终结。明确不动：`test_eval`／`test_exec_closure`／`test_exec_globals_error_on_get`／`test_exec_globals_frozen`／`test_general_eval` 这 5 个 err 是 exec／eval 命名空间协议（帧 locals 从 `PyDict` 改映射协议，结构性，另立一片）。语料 `/tmp/corpus_s35.py`、`/tmp/corpus_syntax35.py` 与参考 **IDENTICAL**，`corpus_descr.py`／`corpus_repr34.py` 仍 **IDENTICAL**，`test_fstring` 95／95，检查全绿。**M6-a 切片 36**（exec／eval 的帧 locals 映射协议）：147／-668 ok／1 fail／806 err／8 skip → **147／-663 ok／1 fail／801 err／8 skip**（5 个目标 err 全清，唯一 fail 仍是 `test_cleanup` 硬墙）。帧 locals 的强转点共六处：① `Frame.globals`／`Frame.locals` 由 `PyDict` 放宽为 `PyObject`（`localValues()`／`globals()` 随同）；② `Interpreter.readMapping`／`putMapping` 收拢为 `Slots.mappingGet`／`mappingPut`——`PyDict` 为 final，`instanceof` 即「精确 dict」，`PyDictInstance`（dict 子类）一律走 `PyObject_GetItem`／`SetItem`，故 `STORE_NAME`／`LOAD_NAME` 会问到子类自己的 `__setitem__`／`__getitem__`；③ `STORE_GLOBAL`／`DELETE_GLOBAL`／`lookupGlobal`／`Frame.builtins()`、`Classes` 与 `TypingModule` 读 `__name__`、`Suggestions` 的 keys 与 `self` 全改走映射；④ `MAKE_FUNCTION` 取 `Frame.globalsDict()`（子类取其 `entries()`，与 CPython 用 `PyDict_SetItem` 绕开 `__setitem__` 同义，故只读 globals 的 `__builtins__` 插入不会先炸）；⑤ `COPY_FREE_VARS` 在无函数的 exec 帧改成空操作，自由变量槽由新重载 `PyRuntime.runIn(code, globals, locals, PyCell[])` 预填；⑥ `dir()` 无参改为向 locals 要 `keys()` 再排序（参考行为；无 `keys` 的映射抛它自己的 AttributeError）。`exec` 的签名按参考诊所解析器落成 `exec(source, /, globals=None, locals=None, *, closure=None)`：`closure` 三条原文（源不是 code 对象／长度或元素不符／代码无自由变量）全部照抄，`eval` 的 globals／locals 拒绝消息另有不对称原文（`globals must be a dict`、`locals must be a mapping`，`exec` 则带类型名与 `or None`）也一并照抄。语料 `/tmp/s36corpus.py` 与参考 **IDENTICAL**（非 dict 映射读写与 `locals() is m`、setonlydict／frozendict 子类 globals、`dir()` 走映射 keys、closure 九种拒收、eval／exec 参数错误原文、函数帧内 eval／exec 读写）。三套重跑无退：`test_class` 42／39／1／0／2、`test_descr` 163／147／4／4／8（与切片 33 持平），`test_generators` 59／48／8／2／1（切片 28 记 47／8／3）；`test_fstring` 95／95。检查全绿。切片 37**（`marshal` 与 `sys.unraisablehook`）：`test_exceptions` **112／93 ok／4 fail／2 err／13 skip → 112／94 ok／4 fail／1 err／13 skip**（`testRaising` 的 `ModuleNotFoundError: No module named 'marshal'` 转绿；`test_unraisable` 由 err 变 fail，`cm.unraisable` 仍是 `None` —— 本运行时没有确定性终结，`del obj` 不调用 `__del__`，这条按用户要求具名而不造假）。**新增 `MarshalModule`**：`dumps`／`loads`／`dump`／`load` 四个入口，`version == 5`，`version=` 位置参数（参考的 `/` 使它不能作关键字），`allow_code=` 仅作关键字；写出侧对 version ≥ 3 的每个可引用对象置 `FLAG_REF` 并登记反查表，单例不加标志，`TYPE_REF` 写 4 字节小端索引；int32 走 `TYPE_INT`，其余走 `TYPE_LONG`（15 位一块，不写 `TYPE_INT64`，与参考一致）；浮点／复数在 version ≥ 2 走二进制 `'g'`／`'y'`，否则旧式文本 `'f'`／`'x'`；字符串在 version ≥ 4 且纯 ASCII 时按长度选 `TYPE_SHORT_ASCII`（1 字节）／`TYPE_ASCII`，否则 `TYPE_UNICODE`；tuple 在 version ≥ 4 且元素 < 256 时走 `TYPE_SMALL_TUPLE`（本片首轮对拍的唯一失败源，6 条 bad 全是它）。**双向二进制对拍（真跑，不是自洽）**：语料 37 个用例 × 版本 0–5 共 223 行 —— **我们→参考**：`jy3` 写 `/tmp/s37_ours.txt`，`python3.14 marshal.loads` 逐行读回并按规范化文本比对，`checked 223, bad 0`；**参考→我们**：`python3.14` 写 `/tmp/s37_ref.txt`，`jy3 marshal.loads` 逐行读回比对，`checked 223, bad 0`。覆盖：`None`／`True`／`False`／`Ellipsis`／`StopIteration`；int `0`／`±1`／`2**31-1`／`2**31`／`2**63`／`±3**100`；float `0.0`／`1.5`／`-2.25`／`inf`／`nan`；complex；bytes（空、非 ASCII）；str（空、短、300 长、非 ASCII、CJK、孤立代理）；tuple（空、小）；list（空、嵌套）；dict（空、str 键与 int 键）；set／frozenset（含空）；混合嵌套；以及递归 list（`cycle` 行验证 `loads` 回来的对象 `[0] is 自己`）。**错误原文 13 条逐字相同**：空数据 `EOF read where object expected`、`'0'` 的 `NULL object in marshal data for object`、未知码／坏引用／截断、`unmarshallable object`、`loads(str)`、`dumps(version=)`、参数个数三条、版本非整数、`allow_code=False` 的 code。**缺口具名**：`TYPE_CODE` 写不出、读也拒（`this runtime's code objects are its own form`，`allow_code=False` 的拒收原文仍照抄 `marshalling code objects is disallowed`）；`TYPE_INT64` 只读不写；interned 字符串只读不写（我们一律非 interned，参考可读）；`bytearray`／`memoryview` 按 `TYPE_STRING` 写出且不登记引用。**`sys.unraisablehook`**：新增 `Unraisable`（`UnraisableHookArgs` 记录类型 `PyType.builtin` 且不放进 `builtins`，与参考不可见一致；默认 hook 与 `sys.__unraisablehook__` 同一对象；`report(object, err_msg, exc)` 走当前 hook）。`AtexitModule.runExitFunctions` 从「直接写 stderr」改为走 `Unraisable.report`，这是本运行时唯一真实可触发的 unraisable 点，文本与参考逐字一致：`Exception ignored in atexit callback <function boom>:\nTraceback (most recent call last):\n  File "...", line 4, in boom\n    raise ValueError('boom')\nValueError: boom\n`（唯一差异是函数 repr 少 ` at 0x…`，本运行时既有 repr 形状）。替换 hook 后收到的五个字段实测：`exc_type=<class 'ValueError'>`、`exc_value`、`exc_traceback`（traceback 对象）、`err_msg` 上述文本、`object=None`。**不可触发的三个站点具名**：`__del__` 抛异常（`Exception ignored while calling deallocator …`）、weakref 回调（`… weakref callback …`）、解释器关闭时关闭生成器（`Exception ignored while closing generator …`）——JVM 无确定性终结，不伪造。**切片 38**（`test_generators`，四簇）：(a) 生成器反射面缺 `__next__` 与五个 `gi_*`——`dir(i)` 只有 close/send/throw，`email` doctest 期望 `['close', 'gi_code', 'gi_frame', 'gi_running', 'gi_suspended', 'gi_yieldfrom', 'send', 'throw']`，`fun` 停在 `AttributeError: 'generator' object has no attribute '__next__'`；在 `PyGenerator.MEMBERS` 补 `__next__`（wrapper 句 `Implement next(self).`，返回的值进 StopIteration）与五个只读 getset（`gi_running`／`gi_suspended` 仍回 bool，与参考 `repr` 一致，doctest 的 `0` 靠 doctest 默认接受 False≡0；`gi_yieldfrom` 文档 `object being iterated by yield from, or None`，其余四个无文档），修复 2 例。(b) 生成器帧离开栈后不脱链、不清 locals——`test_exhausted_generator_frame_cycle` 停在 `frame.f_back` 仍指向测试帧，`test_close_releases_frame_locals` 停在 close 后弱引用未死；`Interpreter.enter` 的 finally 在 `!isParked()` 时对 `frame.generator != null` 的帧补 `_PyFrame_Clear` 的两件事：`setBack(null)` 与 `clearLocals()`，修复 2 例。(c) `itertools.tee` 缺失——`fun` 的 `tee(m1, 4)` 报 `NameError: name 'tee' is not defined`，`refleaks` 同用；新增 `Itertools.Tee`／`TeeSource` 与 `tee(iterable, n=2, /)`（共享缓存按索引取、各游标独立推进），报错照参考 `tee expected at least 1 argument, got 0`／`tee expected at most 2 arguments, got 3`／`ValueError: n must be >= 0`／`TypeError: 'str' object cannot be interpreted as an integer`／`TypeError: itertools.tee() takes no keyword arguments`，类型 `itertools._tee` 带参考文档 `Iterator wrapped to make it copyable.`；`fun` 转绿。(d) 无确定性终结的 6 例如实具名不改：`test_close_clears_frame`（`AssertionError: False is not true`，`DetectDelete.deleted` 要 `__del__`）、`test_generator_resurrect`（`AssertionError: 0 != 1`）、`test_frame_resurrect`（`UnboundLocalError: cannot access local variable 'frame' where it is not associated with a value`）、`test_refcycle`（`AttributeError: module 'sys' has no attribute 'getrefcount'`，本运行时无引用计数）、`__test__.coroutine`（`del g; gc_collect()` 期望 `exiting`／`finally`，`Got nothing`；`cm.unraisable` 为 None）、`__test__.refleaks`（`Leaker.__del__` 的 unraisable 同上）。**修前修后**：`59／48 ok／8 fail／2 err／1 skip` → `59／52 ok／4 fail／2 err／1 skip`。**回归持平**：`test_descr 163／147／4／4／8`、`test_class 42／39／1／0／2`、`test_fstring 95／95`。**语料对拍**（31 行）：`gi_code`／`cr_code`／`ag_code` 与 `inspect` 六谓词、`send` 未启动句、`throw` 未启动／实例／耗尽后、`close` 三形态（含 `RuntimeError: generator ignored GeneratorExit`）、`StopIteration.value`（`42`／空）、`yield from` 的 `gi_yieldfrom` 与转发、`finally` 顺序、genexp 复用——逐行相同；仅两处具名差异（参考对未 await 的 `aclose()` 发 `RuntimeWarning`，解释器关闭时对被回收的 stubborn 生成器写 `Exception ignored while closing generator …`，本运行时无未 await 告警、无确定性终结）。**`test_exceptions` 的 `err_msg` 站点查明**：`test_unraisable` 是 `del obj; gc_collect()` 期望 `__del__` 抛出的 unraisable，`__del__` 不运行则 `catch_unraisable_exception` 收到 None，不是某处 `PyErr_WriteUnraisable(NULL)` 传错，不动。切片 39：`test_types` 先分簇：实测修前 `128／121 ok／2 fail／3 err／2 skip`（切片 25 旧账记 120 ok／4 err，多出的那条 err 已被切片 38 的生成器改动带走），五例分三簇——(a) 迭代器面 1 例 `CoroutineTests.test_duck_gen`（`TypeError: iter() returned non-iterator of type 'MagicMock'`：`MagicMock` 的 `__next__` 是 `MagicProxy` 不是函数，`PyInstance.declaredIterator` 用 `Specials.function` 认不出，改按名字在场判定 `Specials.defines`；内建 `iter()` 也从 `Slots.iterator` 改走 `Slots.getIter`，像 `PyObject_GetIter` 一样原样交回 `__iter__` 的答案，`assertIs(gen, iter(gen))` 成立）。(b) 构造器面 2 例：`FunctionTests.test_function_type_defaults`（`AssertionError: () != None`：`__defaults__` 的缺席被读成空元组，`PyFunction` 加 `defaultsGiven` 把 `None` 与 `()` 分开）；`FloatTests.test_float_constructor`（`float('5\0')` 不报错：Java `Double.parseDouble` 把 NUL 当终止符，`decodeFloat` 先拒内嵌 NUL，照参考报 `could not convert string to float: '5\x00'`）。(c) C 面 2 例为硬墙：`test_capsule_type`（`AttributeError: module '_datetime' has no attribute 'datetime_CAPI'`，C-API 胶囊在 JVM 无对应物，造假胶囊只会掩盖）；`test_method_descriptor_crash`（`ModuleNotFoundError: No module named '_queue'`，用例借 `_queue.SimpleQueue.put` 取一个 C method_descriptor，`_queue` 未实现；另用 `str.capitalize.__get__(None, str)` 实测同一路径）。两 skip 同为硬墙：`SubinterpreterTests`（子解释器）与 `UnionTests.test_or_type_operator_reference_cycle`（`gettotalrefcount`）。顺带修 `types.MethodType` 入口四句（位置数 `method expected 2 arguments, got N`、关键字 `method() takes no keyword arguments`、首参 `first argument must be callable`、实例 `instance must not be None`；原先把 `None` 实例当「交回函数」，那是 Python 2 的读法）与 `list[int \| str]` 的 repr（原打印 `list[typing.Union]`；`PyGenericAlias.displayed` 照 `_Py_typing_type_repr` 对带 `__origin__`／`__args__` 的 union 直走 `repr`）。**修前修后**：`128／121 ok／2 fail／3 err／2 skip` → `128／124 ok／0 fail／2 err／2 skip`。**回归持平**：`test_class 42／39／1／0／2`、`test_descr 163／147／4／4／8`、`test_builtin`（1 fail＝`ShutdownTest.test_cleanup`）、`test_generators 59／52／4／2／1`、`test_fstring 95／95`。**语料对拍**（89 行）：`FunctionType`／`LambdaType` 同一对象与六参构造、`__defaults__` 的 `None` 与 `()`、`__kwdefaults__`、四类参数错误原句、closure；`MethodType` 的绑定／`__func__`／`__self__`／相等／哈希／四条参数错误；`MappingProxyType` 的活视图、写拒绝、`isinstance(Mapping)`、`copy`；`SimpleNamespace` 的 repr／`vars`／相等／增删；`DynamicClassAttribute` 的实例与类两读；`GenericAlias` 的 `__origin__`／`__args__`／嵌套／相等／下标／构造／调用；`UnionType` 的 `__args__`／展平／去重／`isinstance`／相等与哈希／与 `typing.Union` 同一——逐行相同；两处具名差异都落在既有 repr 面（函数 repr 不带地址，实例默认 repr 不带模块限定且地址用十进制，M3 切片 2 已具名）。检查全绿。 |

## 2. M6-a 收口：七判据终值与余量性质（§3.2 原文）

### 3.2 M6-a 收口：七判据终值与余量性质（2026-11-15）

> 口径：`env PYTHONPATH=$PWD jy3 /tmp/s29_run.py test.test_xxx`（`unittest.TestLoader` + 覆盖 `addSubTest` 的 Recorder），不变式 `ok = ran − fail − err − skip`。数字为切片 39 结束时的实测；`test_exceptions` 沿用切片 37 的实测（切片 38／39 未触碰异常面）。切片 68 复测把口径补全为 `PYTHONPATH=$STD:$PWD`（缺 `$STD` 时 `assert_python_ok` 子进程漏掉参考 stdlib，`test_fstring`／`test_descr` 会假失败）；七套终值不变，详见 §3.24。

| 判据 | ran | ok | fail | err | skip | 余量性质 |
|---|---|---|---|---|---|---|
| `test_types` | 128 | 124 | 0 | 2 | 2 | **C 扩展面**：2 err＝`test_capsule_type`（`_datetime.datetime_CAPI` 胶囊）、`test_method_descriptor_crash`（`_queue`）；2 skip＝`SubinterpreterTests`、`UnionTests.test_or_type_operator_reference_cycle`（后者要 `gettotalrefcount`，属同源硬墙） |
| `test_class` | 42 | 39 | 1 | 0 | 2 | **同源硬墙**：1 fail＝`__del__` 确定性终结（切片 31）；2 skip＝平台条件 |
| `test_descr` | 163 | 147 | 4 | 4 | 8 | **同源硬墙 + 布局**：4 fail＝`test_delete_hook`／`test_remove_subclass`／`test_slots`／`test_subtype_resurrection`（引用计数与析构）；4 err＝`test_cycle_through_dict`（`__dict__` 指针不能别名 dict 子类 + 环收集）、`test_object_class_assignment_between_heaptypes_and_nonheaptypes`（换类布局）、`test_special_method_lookup`／`SharedKeyTests.test_subclasses`（缺 `sys.getsizeof`）；8 skip＝平台条件 |
| `test_builtin` | 147 | −663 | 1 | 801 | 8 | **同源硬墙 × subTest 记账**：801 见下注 1，不是 801 个错；1 fail＝`ShutdownTest.test_cleanup`（解释器退出时的终化次序，同第 2 条）；8 skip＝平台条件 |
| `test_generators` | 59 | 52 | 4 | 2 | 1 | **同源硬墙**：4 fail＋2 err 全为引用计数／确定性终结（`test_close_clears_frame`、`test_generator_resurrect`、`test_frame_resurrect`、`test_refcycle`、`__test__.coroutine`、`__test__.refleaks`）；1 skip＝平台条件 |
| `test_fstring` | 95 | 95 | 0 | 0 | 0 | 无余量 |
| `test_exceptions` | 112 | 94 | 4 | 1 | 13 | **同源硬墙 + 缝**：4 fail＝`testExceptionCleanupState`／`test_3114`／`test_recursion_normalizing_exception`／`test_non_utf8`（`PyRun_File` 缝）；1 err＝`test_unraisable`（`__del__` 站点不运行，`cm.unraisable is None`）；13 skip＝平台条件。口径同切片 37：排除既有挂起例 `test_recursion_in_except_handler` |

**注 1（`test_builtin` 的 801）**：801 条 err 不是 801 个错，而是 subTest 记账口径 × 引用计数。`ImmortalTests` 的 3 个测试方法各对 267 个 immortal 值起一个 `subTest` 断言引用计数，`testsRun` 只数方法级（3），失败的 subTest 却各自进 `errors`（267 × 3 = 801），于是 `ok = 147 − 1 − 801 − 8 = −663` 数值上满足不变式，但不是方法级计数。这一族整族属 §3.2.1 第 1 条。

**注 2（不变式）**：除 `test_builtin` 的 subTest 口径外，其余六套的 `ran／ok／fail／err／skip` 均严格满足 `ok = ran − fail − err − skip`；切片 39 终值与此前各片记录逐位对齐（历史偏差只出现在切片 34／35 的修前值，已在 PLAN-progress.md 各该行注明「以实测为准」）。

**注 3（达成判据）**：七套余量要么落在 §3.2.1 的同源硬墙（引用计数、`__del__` 确定性终结、`getsizeof`、`gettrace`），要么是已具名的 C 扩展边界（`_datetime` 的 C-API 胶囊、`_queue`、子解释器、`_asyncio` 加速面、未实现的 `_ssl`／`_sqlite3`），**没有未具名的实现缺口**——M6-a 据此收口，回去推 M5。另保留一条实现事实供后来者引用：本运行时自身没有事件循环，`asyncio` 的 IO selector 由系统调用真等而不是轮询。

> **后记（2026-11-17）**：§2 是 M6-a 收口时的快照。文中「未实现的 `_ssl`／`_sqlite3`」已被后续
> 切片改写：`_ssl` 于切片 47 落地，`_sqlite3` 于切片 66 决定不做、改走 `zxJDBC`（切片 65–67）。
> 仍空的是 `_elementtree`、`_queue`、`_datetime` 胶囊与子解释器；详见
> [hard-walls-and-deviations.md](hard-walls-and-deviations.md) §2。

## 3. 批次规划（2026-11-17 新增）

M6 整体 = Python 扩展模块的兼容。批次按**对目标的实际价值**排序（松开多少模块/用例），
不按实现成本排序。

| 批次 | 覆盖模块/能力 | 验收判据 | 依赖 | 状态 |
|---|---|---|---|---|
| M6-a | async/await 运行时；`re`（`java.util.regex` + 差异清单）；free-threading 语义文档；`posix`/`_posixsubprocess`/`_socket`/`select`；压缩/哈希 | §2 七判据终值；`docs/re-java-regex-divergences.md` 成文并有回归 | 无（Stage A 可测） | ✅ 收口 2026-11-15，切片 1–39 |
| M6-b | `_elementtree`（C 类型身份 + 加速）；`_queue`；`_datetime` 的 C-API 胶囊 | `test_xml_etree_c` 可导入并通过；`queue` 加速面可用；`test_types` 的 method_descriptor 与 capsule 两例转 ok | Stage A 或 M5.1 编译；`Lib/` 由 M5.2 提供 | ✅ 收口 2026-11-22，切片 1–6：1（`datetime_CAPI` 胶囊）、2（`_queue`）、3（`test_xml_etree` 前置缺口，含 `getrefcount` 具名拒绝）、4（codecs）、5（expat）、6（`_elementtree`：类型身份/不可变/`remove`/`__deepcopy__`/惰性迭代器/未初始化解析器；`test_xml_etree` 1 error、`test_xml_etree_c` 250 例 0 failures + 4 个具名硬墙 error + 7 个上游 skip） |
| M6-c | asyncgen hooks 真调用；`_hashlib` 家族类型身份（`_md5.md5` 等）；`sys.getrefcount` 最终处置 | hooks 在 `test_asyncio` 子集被实际调用；`type(_md5.md5())` 与参考同名；`test_bug_xmltoolkit63` 不再是一条裸 error | 依赖 M6-a 的 async 运行时 | ✅ 收口 2026-11-23，切片 1–4：1（asyncgen hooks 真调用；`test_asyncgen_finalization_by_gc` 两例 fail→ok）、2（`_hashlib` 家族类型身份：`_md5.md5`/`_sha1.sha1`/`_sha2.SHA*Type`/`_sha3.*`/`_blake2.*` 各自 PyType，clinic 报错顺序、sha3 位属性、`_constructors`；16 个算法差分探针仅余 3 处具名差异）、3（`sys.getrefcount`：只对长生对象回 3.14 的 immortality 哨兵 `3 << 30`，其余对象 `NotImplementedError`；`test_bug_xmltoolkit63` error→ok，`test_xml_etree` 233 例 0F/0E/7S）、4（类作用域 kw-only 默认值 mangle：`Compiler` 的 `__kwdefaults__`/`__annotations__` 键统一 mangle，泛型函数沿用外层类上下文；`test_hashlib` 的 52 个 kw-only error 清零，余 1F/11E/6S；语料 113 覆盖纯函数体/类体内嵌套函数/方法内嵌/闭包/lambda/泛型方法，逐字节一致） |
| M6-d | 297 名普查后的纯 Java 可实现面：`_sysconfig`（+`_suggestions`）、`cmath`、`_bisect`/`_heapq`、`_uuid`/`_hmac`、`_locale`；`_zoneinfo` 视 pickle 成本后排 | 每片按对应测试套：`test_sysconfig` 39、`test_cmath` 33、`test_bisect` 46、`test_heapq` 69、`test_uuid` 120（skip ≤16）、`test_hmac` 146（skip ≤3）、`test_locale` 66，均 0 error（余项具名）；`test_zoneinfo` 277 例（参考同数；jy3 因 `_lzma` 缺失只能跑同文件两套 property 共 24 例） | 依赖 M5.2 的 `Lib/` 口径 | 切片 1（只测量）：242 OK / 53 缺 / 2 skip，Stage A 逐行相同；53 缺归五类。切片 2（`_sysconfig`+`_suggestions`，2026-11-23）：两模块与 3.14.10 逐字节对拍（文档/签名/字典/错误消息；排序含 749/750 上限与非 ASCII），普查 244/51/2，新增嵌入测试 3 例；`test_sysconfig` 39 例余 1 failure（无 `Makefile`）+ 35 error，全部为既有 `os.uname_result` 缺口；门禁 758/613/574 全绿。切片 3（`cmath`，2026-11-23）：`CmathModule` 17 个函数 + 7 常量，11 张特殊值表由脚本从 `cmathmodule.c` 生成并由 `CmathModuleTest`（16 函数 × 49 相位）做漂移校验；对拍修掉 complex 构造器丢虚部负零与 `abs(complex)` 溢出未抛 `OverflowError` 两处共享路径缺陷；`test_cmath` 33 例 0 failure、1 error（既有 `os.uname` 缺口）、1 skip；门禁 758/614/574 全绿。切片 4（`_bisect`+`_heapq`，2026-11-23）：`BisectModule` 四个循环（clinic 签名/文档逐字复刻，`get_sq_item` 的序列/映射/不可索引三种拒绝）与 `HeapqModule` 10 个导出（含 `_max` 五个）；2328 行对拍输出与 3.14.10 零差异（key、lo/hi、插入截断、随机堆操作、异常文本）；`test_bisect` 46 例 + `test_heapq` 69 例全绿；新增 `BisectModuleTest` 1 例守住标准套件测不到的截断与缺 `insert` 边界；门禁 758/615/574 全绿。切片 5（`_uuid`+`_hmac`，2026-11-23）：`UuidModule`（本机参考构建配置面：`has_uuid_generate_time_safe=0`、`has_stable_extractable_node=0`、`generate_time_safe` 返回 `(v1 bytes, None)`，节点取第一个网卡 MAC 或随机多播位）与 `HmacModule`（18 行名称表 + 12 个 one-shot + `new`/`compute_digest`/`_GIL_MINSIZE`/`UnknownHashError`，HMAC 类型 filed under `_hmac.HMAC` 并复用 `HashlibModule.HmacEngine`）；`ALGORITHMS`/`ONE_SHOT` 从 `Modules/_hmacmodule.c` 誊写，来源写在类注释、漂移由 `HmacModuleTest` 与 3.14.10 逐字对拍校验；123 行差分探针仅 1 处既有 `object()` repr 差异；`test_hmac` 146 例 3F/8E/3S（`Builtin*` 全绿，余项具名）、`test_uuid` 120 例 0F/4E/16S、`test_hashlib` 90 例 1F/11E/6S；门禁 758/617/574 全绿。切片 6（`_locale`+`posix.uname`，2026-11-23）：`LocaleModule` 70 个公开名（63 常量 + `Error` + 6 函数，签名/文档逐字复刻；名称校验复刻 macOS libc：`locale -a` 大小写不敏感、非 `LC_CTYPE` 接受任意 `C.` 前缀、`LC_ALL` 斜杠分段列表原子应用；`nl_langinfo` 的 C 表 0..56 与 `localeconv` 的 C/en_US 表来源写在类注释），`PyUnameResult` + `posix.uname`/`uname_result`（`/usr/bin/uname -snrvm`，失败回落 JVM 属性；structseq 面逐项对齐）；222 行差分探针零差异，`LocaleModuleTest` 2 例（与参考逐字对拍 + 无参考时的表形状自检）守住漂移；`test_locale` 66 例 0F/0E/1S（原 43 例 3F/9E/2S），`test_cmath` 33 例 0F/0E/1S、`test_uuid` 120 例 0F/2E/18S、`test_sysconfig` 39 例 5F/2E/5S（余项均为安装布局缺口）；门禁 758/619/574 全绿。切片 7（`method.__reduce__` 与 `_zoneinfo` 成本判断，2026-11-23）：`TypeDict` 为 `method` 类型补 `{"__reduce__", method_reduce, METH_NOARGS}` 等价行，返回 `(getattr, (self.__self__, self.__func__.__name__))`，参数拒绝走 `Arguments.none`；补前 `test_zoneinfo` 24 例报 99 errors（`copyreg._reduce_ex` 无法 pickle 绑定方法），补后 **24 例 0F/0E/1S**；参考同套 277 例 0F/0E/30S，差距为 `test_zoneinfo.py` 模块级 `import_module('lzma')` 受 `_lzma` 缺失阻塞。25 行差分探针仅 `method.__dict__` 成员布置 1 处既有差异；`test_pickle` 471 例 68F/209E/34S（去掉本行为 68F/377E/34S，关闭 168 个 error，failure 不变）、`test_descr` 163 例 4F/6E/8S 与既有记录一致；原生 `_zoneinfo` hold（验收被 `_lzma` 挡住，且纯 Python `datetime.tzinfo` 使原生版需重写整套协议，`Lib/zoneinfo/_zoneinfo.py` 已可用）；新增 `BoundMethodTableTest` 1 例；门禁 759/619/574 全绿。M6-d 收口 |
| M6-e | `_asyncio` 的 `_CTask`/`_CFuture` 加速面（从 M6-c 摘出，单列一批） | `asyncio.Task`/`Future` 的 C 加速类型与参考同名；纯 Python 回退的可观察语义不变，`test_asyncio` 子集不回归 | 依赖 M6-a 的 async 运行时 | 切片 1 完成（类型层，不注册模块）：`PyType.ASYNC_FUTURE`/`ASYNC_TASK`/`ASYNC_FUTURE_ITER` + `AsyncioModule` 全量 C 语义；主动驱动测试 3 例（真实 `asyncio` 事件循环 + Java Task/Future），`test_asyncio` 六套基线与切片前逐项相同。切片 2 完成（模块注册，2026-11-24）：`_asyncio` 一次注册 `Future`/`Task` 与 15 个模块函数（`current_task`/`all_tasks`/注册表/loop 存取/`future_*_awaited_by`），避免 `Lib/asyncio` 的 `else:` 裸属性访问断链；`Lib/` 未改动；`test_tasks` 由 6F/4E/802S 变为 1110 例 25F/16E/2S（解锁 800 例，余项五类 × 8 组合与 `_PyTask` 基线同种 + 1 例线程态清理终结依赖 JVM）；`test_free_threading` 24 全绿、`test_eager_task_factory` 48 全绿、`test_futures2` 7 例 3F、`test_graph` 28 例 2E；切片 3 完成（混用矩阵，2026-11-24）：新增 `33_asyncio_mixing.py` 与 `AsyncioMixingTest`（4 例），覆盖 C Task await `_PyFuture`、`_PyTask` await `_CFuture`、两实现 `all_tasks` 各自可见范围（互不可见）、`gather`/`wait`/`TaskGroup` 混入两种 Task、`current_task` 只认原生 Task、取消跨实现传播，跨实现不记 `awaited_by`；语料 33 例与 3.14.10 逐字节一致，`Lib/` 未改动。切片 3 补记（2026-11-25）：`Future.result()` 按 `future_get_result` 一次性移交并清空 `exception_tb`，`test_futures2.CFutureTests.test_future_traceback` 转 ok（模块 3F→2F）；`test_task_created_during_thread_state_clear` 记入 `hard-walls-and-deviations.md` §3.1；两模块导入正常（`test_futures2` 7 例／`test_eager_task_factory` 48 例），`test_futures2` 余 2F 归因 `__del__` 确定性终结缺失（硬墙 §3.2）；切片 3 补记二（2026-11-25）：补齐内建 `aiter`/`anext`（两参形式为独立 `anext_awaitable`），`test_tasks` 的 8 个 `anext` NameError 转绿（1110 例 25F/8E/2S，余项＝`__del__` 24F／§3.2、`sys.getrefcount` 8E、线程态清理 1F／§3.1）；`frame.f_generator` 对异步生成器改答 wrapper，`test_graph` 28 全绿（原 2E）；`test_futures2` 7 例 2F。切片 8 为 JVM 结构性硬墙：`cProfile` 依赖 C `_lsprof` 的帧事件投递（3.14 建在 PEP 669 `sys.monitoring` 上），本运行时 `settrace` 未实现、`monitoring` 只有登记簿、`setprofile` 永不回调；`test_cprofile` 维持整模块导入失败（参考 27 例全绿），`test_profile` 维持 4 ok/3F，具名于「M6-e 切片 8」。切片 12 推翻切片 6／7 的压缩硬墙（2026-11-25）：`_bz2`／`_lzma` 改由纯 Java 库承载（`org.tukaani:xz:1.10` 0BSD、`org.apache.commons:commons-compress:1.28.0` Apache-2.0，见 PLAN D10），`test_bz2` 101 ok/1S/0F/0E、`test_lzma` 118 ok/1S/2F/0E；余 2 例同源于 xz-java 按整 LZMA2 chunk 解码（半个流不吐字节，`test_decompressor_chunks_maxsize`；raw 子例的损坏检测被同一行为藏住），具名于 `hard-walls-and-deviations.md` §3.8 与「M6-e 切片 12」 |
| M6-f | 扩展兼容 第 6 批（执行级普查与崩溃收口） | 导入 ok 的 363 个 regrtest 套件在 `jy3` 下逐个执行，把 crash／OOM／挂起按真缺陷修掉 | 执行级普查落盘并给切片判据（§5）；切片 2–7 各自以对应套件不再终止／不再挂起收口 | 切片 1 完成（2026-11-27）：普查与划批，363 套 **102 OK / 209 FAILED / 36 no-summary / 16 crash**；切片 2–8 见 §5 | — | 同上 §5 |
| M6-g | 扩展兼容 第 7 批（`test_tokenize` 的 tokenizer 修复） | `_tokenize.TokenizerIter` 与参考 3.14 C tokenizer 对齐：`extra_tokens=False` 形态、数字字面量校验、括号／嵌套／非法字符错误、续行缩进列、字面量前缀、f-string 续行与代理对列、解码面 | 切片 1–7 各自以 `test_tokenize` 里对应用例转 ok 收口；整套给出 0F/0E 或余项具名 | 切片表见 §6 | ⑤ | 同上 §6 |

> **运行时补记（2026-11-25）**：M6-e 切片 3 之后收掉四处运行时小缺口——datagram `recvfrom`
> 的双次 `receive`、macOS `_scproxy`、`typing` 按需导入、类体内私有类型参数名的 mangle。逐项根因、
> 实测与余项见 [PLAN-progress.md](../../PLAN-progress.md)「运行时收尾」；整模块结构性阻塞见
> [hard-walls-and-deviations.md](hard-walls-and-deviations.md) §3.3／§3.4。
>
> **`_pickle`（2026-11-25）**：P0 第 2 项。`_pickle` 注册为内建模块，`Pickler`/函数/`Unpickler`
> 转发到参考 `pickle.py` 的同一引擎，facade 只重述 C 的 `UnpicklingError`/`EOFError` 错误契约，另给
> Java 版 `PickleBuffer`。`test_pickle` 由 471 例 160 ok/68F/209E/34S 变为 1014 例 922 ok/39F/2E/51S；
> 余项为 C 布局、堆类型/`__sizeof__`、线程竞态、引用环终结（§3.2）与文案差异，逐项见
> [PLAN-progress.md](../../PLAN-progress.md)「M6-e 切片 4」与
> [hard-walls-and-deviations.md](hard-walls-and-deviations.md) §3.6。
>
> **`_decimal`（2026-11-25）**：P0 第 3 项，JVM 结构性硬墙。`decimal.py` 优先用 C 版 `_decimal`
> （libmpdec），缺失时回退参考自带的 `_pydecimal`；JVM 无等价物。实测把 `_decimal` 做成
> `_pydecimal` 别名会新增 28 个 C 特有红（不可变类型、`__sizeof__`、positional-only、
> `_ContextManager` 实例化守卫等），故不安装，`test_decimal` 维持 383 ok/0F/0E/201S。详见
> [PLAN-progress.md](../../PLAN-progress.md)「M6-e 切片 5」与
> [hard-walls-and-deviations.md](hard-walls-and-deviations.md) §3.7。
>
> **`bz2`（2026-11-25）**：P0 第 4 项，原判 JVM 结构性硬墙。`bz2.py` 取 C `_bz2`（libbzip2）；
> JDK 的 `java.util.zip` 只有 DEFLATE/GZIP。**已在 M6-e 切片 12 拆除**：引入
> `org.apache.commons:commons-compress:1.28.0`（Apache-2.0）承载压缩、解压自写严格解码器，
> `test_bz2` 101 ok/1S/0F/0E。详见 [PLAN-progress.md](../../PLAN-progress.md)「M6-e 切片 12」与
> [hard-walls-and-deviations.md](hard-walls-and-deviations.md) §3.8。
>
> **`lzma`（2026-11-25）**：P0 第 5 项，原判 JVM 结构性硬墙。`lzma.py` 取 C `_lzma`（liblzma），
> 覆盖 LZMA1/LZMA2/XZ 与多 filter 链；JDK 无 LZMA/XZ。**已在 M6-e 切片 12 拆除**：引入
> `org.tukaani:xz:1.10`（0BSD）承载三容器与 filter chain，`test_lzma` 118 ok/1S/2F/0E，余 2 例
> 同源于 xz-java 按整 LZMA2 chunk 解码，具名于 §3.8。
>
> **`cProfile`（2026-11-25）**：P0 第 6 项，JVM 结构性硬墙。`cProfile.Profile` 继承 C
> `_lsprof.Profiler`，3.14 的 `_lsprof.c` 建在 PEP 669 `sys.monitoring` 的事件投递上；本运行时
> `sys.settrace` 抛 `NotImplementedError`、`sys.monitoring` 只有登记簿不投递事件、
> `sys.setprofile` 永不回调，没有 call/return 事件可记。实测只做登记簿的空壳会让
> `test_cprofile` 从整模块导入失败变为 27 ran/10 ok/10F/7E，且 `pstats.Stats(prof)` 因空 stats
> 抛 `TypeError` 使 `cProfile.run()` 直接崩，信号更差，故不安装。`test_cprofile` 维持整模块导入
> 失败，`test_profile` 维持 7 例 4 ok/3F。详见 [PLAN-progress.md](../../PLAN-progress.md)
> 「M6-e 切片 8」与 [hard-walls-and-deviations.md](hard-walls-and-deviations.md) §3.9。
>
> **`cProfile` 后续（M6-e 切片 13，2026-11-25）**：硬墙已由用户授权拆除——解释器分派循环补了
> 帧/行事件源，`sys.settrace`／`sys.setprofile` 真实回调，`_lsprof` 按 `_lsprof.c` 同构（认领
> `sys.monitoring` 的 `PROFILER_ID=2`，名字 `"cProfile"`）。实测 `test_profile` 7 例 6 ok/1F、
> `test_cprofile` 27 例 24 ok/3F、`test_sys_setprofile` 29 例 27 ok/2F；余项（`marshal` 不能写
> code object、`_multiprocessing` 缺失、`__del__`／生成器 close 的同步终结）具名于
> [PLAN-progress.md](../../PLAN-progress.md)「M6-e 切片 13」与 §3.9。
>
> **`sqlite3`／zxJDBC（2026-11-25）**：P0 第 7 项。`_sqlite3`／`sqlite3` 维持不做（切片 66），
> 本轮补上替代路线的实际缺口：`jy3 -cp sqlite-jdbc.jar` 原先仍报 `no usable driver was found`
> ——`-cp` 只进了 javainterop 的 `PackageIndex.extraLoader`，且 `DriverManager` 按调用方 loader 过滤
> 驱动。现由 `PackageIndex.classLoader()`／`JavaInterop.classLoader()` 暴露该 loader，
> `jy3.start` 设为线程 context loader，`ZxJdbcModule` 经 context loader 取驱动并直接
> `Driver.connect`，失败才落回 `DriverManager`。实测 `jdbc:sqlite:` 端到端 8 行断言全过（改前同一
> 命令失败），无驱动文案不变。`test_sqlite3` 仍整包 skip（514 例不可达，参考 514 例 OK/skip 6）。
> 详见 [PLAN-progress.md](../../PLAN-progress.md)「M6-e 切片 9」与
> [sqlite3-inventory.md](../../sqlite3-inventory.md) §7。

**为什么这样排**：M6-b 的三项是 §3.2.1 第 12 条点名「还没做」的项，且分别松开一整族测试
（`test_xml_etree_c`）、`queue` 加速面与 `test_types` 两例。M6-c 只留「hooks 真调用」与
「`_hashlib` 类型身份」两项可观察语义。`_asyncio` 的 `_CTask`/`_CFuture` 成本最高但价值最低
——纯 Python 回退已正确，它只影响性能与类型身份，因此从 M6-c 摘出单列为 M6-e（2026-11-22），
不与预留的 M6-d 撞号，留到 M6-d 的普查之后再排。

## 4. M6 与 M5 的依赖关系（2026-11-17 明确）

- **实现层**：M6-a 的 39 个切片全部是 JVM 侧实现（runtime/javainterop），**0 个** 依赖 M5.1。
  M6-b/M6-c 同样。
- **运行时接缝**：`compile()`／`_ast`／`_symtable` 面由 `SourceCompiler` 提供；Stage A 下由
  `python3.14` 兑现，纯 JVM 下必须由 **M5.1** 兑现。这是唯一的实现级依赖。
- **验收口径**：M6 的验收分两种——
  - **Stage A 口径**（有 `python3.14`）：M6 可独立推进、独立收口；
  - **纯 JVM 口径**（无 `python3.14`）：需要 M5.1（编译）+ M5.2（`Lib/` 分发）。
- **结论**：M6 可以在 Stage A 下把「模块行为」做对并记账；但「真正完成」按纯 JVM 口径计，
  不能把 Stage A 下的绿灯当成无 CPython 依赖。这条同样适用于**纯 Python 包装模块**
  （`csv`、`json`、`xml.etree`、`sqlite3`→zxJDBC）：它们需要 M5.2 把 `Lib/` 装进发行版。

> **M6-e 切片 13b/13c（2026-11-26）**：trace 三条缺口的第 1、2 条落地。13b 投递 `exception`
> 事件（`RaisingTraceFuncTestCase` 7/7）；13c 兑现 `frame.f_lineno` 跳转面——runtime 新增
> `StackModel`（参考 `mark_stacks` 的三位 kind 栈模型、`marklines`、逐 opcode 栈效应）与
> `FrameJump`（事件门槛/整数/边界/地址选择/栈兼容/未绑定名警告/弹栈落点），`Tracing` 记回调事件
> 并支持行与 `yield` 事件后的改派，`Interpreter` 在跳转时 `continue`、yield 事件先于挂起。
> 前端行表对齐参考：`try:` 的 `NOP`、处理器 `PUSH_EXC_INFO` 无行、`RESUME` 在 `co_firstlineno`、
> `while True`（无 `break`/`else`）与终止语句之后语句无行。实测 `JumpTestCase` 99/99 全绿，
> 全套 `test_sys_settrace` 448 ran/158 ok/280F/0E/10S（报错面清零）；其余五类行事件 fail 归
> 第 3 条（按 code location 投递），具名于 [PLAN-progress.md](../../PLAN-progress.md)「trace 收口②」。

> **M6-e 切片 13d（2026-11-26）**：trace 第 3 条落地——行事件按 code location 投递。
> `Tracing.line` 看「上一条**已执行**指令」而非同帧去重（回到单行体、`for` 回跳都会再发；
> 同行连续起始只发一次，`RESUME` 不插桩），新增 `Tracing.opcode` 发 `f_trace_opcodes` 的
> `'opcode'`；`Interpreter` 记 `tracePrevious` 并先问 line/opcode 再执行。前端把隐式
> `return None` 按落空路径就地生成（`statements/block/statement` 的 `tail`），并修正
> `try`/`try*`/`finally` 的跳转、处理器尾、名字清除与 no-match 的行归属，以及类体末尾的
> 行。实测 `test_sys_settrace` 448 ran/**333 ok**/105F/0E/10S（上一切片 158 ok/280F），
> `JumpTestCase` 仍 99/99，profile/cprofile/setprofile 不回归；余项（`except*`、finally 的
> return 行、`with`/循环尾、常量折叠、`async for`、genexp、类体 line 面）按同源具名于
> [PLAN-progress.md](../../PLAN-progress.md)「trace 收口③」。

> **M6-e 切片 13e（2026-11-26）**：前端布局继续向参考 3.14 对齐（不改 `Lib/`、不改断言）。
> `return` 穿过 `finally` 的末条 `RETURN_VALUE` 落到 finally 体最后一行、穿过 `with` 落到
> `with` 行；`break`/`continue` 先在本行发 `NOP` 再跑清理，`POP_TOP`/回跳继承清理后行；
> `try`/`try*` 接 `tail`（try/else/每个处理器/finally 各自就隐式返回），`except*` 无剩余
> 路径就地 `POP_TOP; POP_EXCEPT` 后返回、dispatch/reraise/generic cleanup 无行；行事件抑制删掉
> 多余的「上一指令也须是行起始」。实测 `test_sys_settrace` 448 ran/**383 ok**/55F/0E/10S
> （上一切片 333 ok/105F），`JumpTestCase` 99/99、profile 三模块不回归。余项（回跳目标上的行
> 事件、循环尾 `return` 行、`if False` 折叠、`async for` 清理与 exception 事件、genexp 代码对象、
> 类体按分支复制元数据、`except*` 嵌套）按名归入 [PLAN-progress.md](../../PLAN-progress.md)
> 「trace 收口④」。

> **M6-e 切片 13f（2026-11-26）**：行事件位置按参考补三类——回跳目标（`FOR_ITER` 在行中段
> 也发、单行循环落 `JUMP_BACKWARD` 自身）、RESUME 之后第一条指令（一行函数/类体首行）、异常表
> 目标（`with` 的 `PUSH_EXC_INFO` 带 `with` 行）；类体无注解时走 `tail`，元数据与隐式返回按分支
> 复制；装饰器应用与被装饰体 docstring 各用自身行；处理器 reraise/cleanup 区 `atLine(-1)`；
> 循环作尾语句接 `tail`（自然出口在循环行、`break` 出口在 `break` 行）；>30 元素元组显示改
> `BUILD_LIST 0` + `LIST_APPEND 1` + `LIST_TO_TUPLE`。实测 `test_sys_settrace` 448 ran/
> **422 ok**/16F/0E/10S（13e 为 383 ok/55F），`TestExtendedArgs` 2/2。余项：生成器 `close()`
> 追踪面（`test_13_genexp`）、`async for` 两项、`__del__` 硬墙（`test_reentrancy`），见
> [PLAN-progress.md](../../PLAN-progress.md)「trace 收口⑤」。

> **M6-e 切片 13g（2026-11-26）**：生成器/协程恢复与 `SEND` 的追踪面。`RESUME 0` 后的第一条指令
> 才算行起始，`RESUME n` 只报 `'call'`；`JUMP_BACKWARD_NO_INTERRUPT` 不发行事件（普通
> `JUMP_BACKWARD` 才在同行回跳时发）；`SEND` 两种委派结束补 `'exception'`；注入到停驻帧的异常
> 补 `'exception'`；finally 尾 `RERAISE 0` 留 finally 行，帧经它退出的 `'return'` 事件因此带
> finally 行。实测 `test_sys_settrace` 448 ran/**432 ok**/6F/0E/10S（13f 为 422/16）。
> 余 6 项全部是确定性终结硬墙：`test_13_genexp`×5（临时生成器靠引用计数归零立即 `close()`；
> 显式 `close()` 已逐事件对齐参考）与 `test_reentrancy`（`__del__`），见
> [PLAN-progress.md](../../PLAN-progress.md)「trace 收口⑥」。

> **M6-e 切片 13h（2026-11-26）**：`marshal` 的 `TYPE_CODE` 与 `profile` 落盘。`Profile.dump_stats`
> 的 stats 键里有 code object（`runctx` 收到的是 `compile(...)` 的结果），而 `marshal.dump` 缺
> `TYPE_CODE` 半边，`-m profile -o` 因此在收尾处 `ValueError: unmarshallable object`。现按参考
> `w_object` 的字段序写（新增 `PyCode.localKinds()` 答 `co_localspluskinds`），读回由前端
> `CodeMarshalFormat` 建身体（与 `.pyc` 负载同一立场，不混读另一解释器的记录）。实测
> `test_profile` **7/7**、`test_cprofile` **25 ok/2F**（余 2 例为 forkserver/spawn，硬墙 §1 第 5 条），
> `test_sys_setprofile` 27 ok/2F、`test_sys_settrace` 432 ok/6F 不变；Stage A 的记录可被参考读回且
> 各字段相等，字节差只在按引用计数决定的 `FLAG_REF`。同片修 `UNPACK_SEQUENCE`／`*args` 的两次
> `__iter__` 与带自由变量生成器创建的误报 `call`，见
> [PLAN-progress.md](../../PLAN-progress.md)「M6-e 切片 13h」。

> **P0 第 3 项（2026-11-26）：`compression.zstd` 复核，未落地**。`_zstd` 仍缺，`compression.zstd`
> 在 `from _zstd import …` 处失败，`test_zstd` 0 例可收集（参考 121 例），`test_tarfile` 有 101 条
> `requires zstd` 的 skip。JDK 无 zstd codec；`commons-compress` 的 zstd 流转给 JNI 的
> `com.github.luben:zstd-jni`（18 个平台原生库），与 D10 的纯 Java 底线不同；纯 Java 的
> `io.airlift:aircompressor:0.27` 可作 D10 式依赖，但 `_zstd` 的流式/参数/字典面是独立切片。
> 本轮停手并具名，下一片验收口径见 [hard-walls-and-deviations.md](hard-walls-and-deviations.md) §3.12。

> **P0 第 4 项（2026-11-26）：sqlite3 走 zxJDBC 的打包与文档**。`_sqlite3`／`sqlite3` 仍不做
> （切片 66）；补 [`docs/sqlite3-inventory.md`](sqlite3-inventory.md) §8（驱动坐标、`-cp` 与
> `<jy3>/lib/` 两种放置、JDBC URL、异常映射、事务默认值、类型差异）与可运行示例
> [`tutorial/examples/sqlite_via_zxjdbc.py`](../../tutorial/examples/sqlite_via_zxjdbc.py)
> （无驱动打可操作提示并以 0 退出，有驱动端到端断言全过）。驱动不默认捆绑（含平台原生库，
> 属另一个依赖决策），`test_sqlite3` 仍整包收集期 skip。

> **P1 第 1 项（2026-11-26）：`pip`／`ensurepip` 收口**。`jy3 -m ensurepip` 把自带 wheel 装进发行版
> 自己的 `site-packages`，`jy3 -m pip` 可安装本地 wheel（`--no-index --force-reinstall` 端到端）；
> `test_ensurepip` 32/32。沿途修掉 11 处运行时缺口（`chmod` 关键字、`PyFunction.__defaults__` setter、
> `type[...]`、`os.replace`／`fsync`、真实审计钩子、`FORMAT_FORWARDREF`、`sysconfig` scheme 迁移、
> `itertools.combinations*`、`sys._base_executable`、`{**mapping}`），明细见
> [PLAN-progress.md](../../PLAN-progress.md)「P1 第 1 项」。`test_venv` 42 ran／12 ok／4F／16E／10S，
> 余项与 `from __future__ import annotations` 一并具名于
> [hard-walls-and-deviations.md](hard-walls-and-deviations.md) §3.13。

## 5. M6-f：执行级普查与崩溃收口（2026-11-27 新增）

M6-a…M6-e 的普查口径只到「模块能否导入」。全量导入台账（433 个模块）已连续两批稳定在
**ok 363 / err 69 / crash 1**（`test_dis` 的 `code.replace(co_linetable=…)` 让 Java 异常终止进程，
见 [hard-walls-and-deviations.md](hard-walls-and-deviations.md) §3.16「CPython 格式的 `co_linetable`」）；
`sys.stdlib_module_names` 的 297 名普查为 **ok 261 / 缺 36**，缺项全部是已具名硬墙
（`_ctypes`、`_tkinter`、`_sqlite3`、`_decimal`、`_zstd`、子解释器、`_multiprocessing`、
Windows 专属、`faulthandler`／`_tracemalloc`／`_remote_debugging` 等）。
导入级没有新的可做面，M6-f 因此把普查下沉到**执行级**。

**执行级普查**（[exec-census.md](exec-census.md)）：导入 ok 的 **363 个套件**逐个
`jy3 -m unittest test.<name>`，结果 **OK 102 / FAILED 209 / no-summary 36 / crash 16**。
红项按性质归三类：

1. **Java 异常终止进程（crash／部分 no-summary）**：`datetime`（`Instant.ofEpochSecond` 的
   `ArithmeticException: long overflow`）、`time`（`ArrayIndexOutOfBoundsException: Index -1`）、
   `struct`（`arraycopy: destination index -1`）、`select`（`ConcurrentModificationException`）、
   `itertools`（`PyTuple.eq` 读到 null 槽）、`dis`（`co_linetable`，已具名）。
   这些不是环境问题，按真缺陷修；**不采用「边界统一把 Java 异常转成 Python 异常」的兜底**，
   因为 `Interpreter` 明确让未预期的 Java 异常带现场穿透（[Interpreter.java](../../runtime/src/main/java/org/python/core/Interpreter.java) 第 1288 行注释），
   兜底会把运行时 bug 藏进普通错误里。
2. **OOM（1g 堆）**：`collections`（`test_large_size`：15 万字段的 namedtuple）、`ast`
   （`test_stdlib_validates`）、`compile`／`syntax`／`unpack`／`unparse`／`code_module`／
   `zipimport`／`shutil`／`tarfile`／`longexp`。根因是 `Tokenizer.makeToken` 给**每个 token**
   复制整条物理行，长行源码下内存 O(n²)。
3. **挂起（超时）**：`random`（`test_getrandbits`）与 `zlib`（`check_big_compress_buffer` 里的
   `random.randbytes(10MB)`）。根因是 `RandomModule.getRandBits` 逐 32 位
   `BigInteger.or(shiftLeft)` 组装结果，位数越多越呈二次方。
4. **大量 FAILED 但属已具名硬墙或既有缺口**（本批不动）：`argparse` 的 145 F 里 138 个是
   `FileType` 用例依赖「临时文件对象被 `__del__` 立即关闭并冲刷」（硬墙第 2 条）；
   `array` 的 14 F／42 E 是 `getsizeof` 与 `weakref`（硬墙第 3 条与既有缺口）；
   `annotationlib`／`typing`／`generic_alias` 等见 §3.16 既有具名。

| 切片 | 内容 | 验收判据 |
|---|---|---|
| 1 | 普查与划批 | 本文件 §5 与 [exec-census.md](exec-census.md) 落盘；PLAN.md 登记 M6-f 与切片表 |
| 2 | OOM 收口（tokenizer 行去重、列偏移前缀表、解包提前截断） | 15 万字段 namedtuple 在 1g 下可建（`collections` 越过 `test_large_size`）；`ast`／`syntax`／`unpack`／`unparse`／`code_module`／`longexp` 在 1g 下不再 OOM；`compile` 在默认堆下跑完 185 例；tokenizer 语料与 JSONL 逐字节不变。1g 下仍 OOM 的 `zipimport`（4GiB zip64）与 `shutil`／`tarfile`（xgz 自动探测按头部分配的字典，与 liblzma 同形）按规模项登记，不算缺陷 |
| 3 | `getrandbits` 线性化 | `getrandbits(2**23)` 与 `randbytes(10MB)` 秒级；`test_random`、`test_zlib` 给出汇总数字而不再挂起 |
| 4 | `datetime` 溢出 | `date.fromtimestamp(10**30)` 等抛 `OverflowError`（与 3.14 同型同文案）；`test_datetime` 不再以 rc=70 终止 |
| 5 | `time` 的 AIOOBE | `time.asctime`／`time.ctime`／`time.gmtime` 的越界索引按参考抛 `ValueError`／`OverflowError`；`test_time` 不再终止进程 |
| 6 | `struct` + `select` | `struct.pack_into` 负偏移抛 `struct.error`；`select.epoll`／`kqueue` 一类 `entries` 迭代中修改不再抛 CME；两套不再终止进程 |
| 7 | `itertools` 空槽 | 定位产生 null 元素的构造路径并修根因（不靠 `PyTuple.eq` 吞 null）；`test_itertools` 跑到汇总 |
| 8 | 复核与残余 crash | 重跑执行级普查，crash 数下降并逐套归因；仍未修的按既有口径具名 |
| 9 | 失败簇排名（只归因，不修复） | 222 FAILED + 12 timeout + 9 crash 逐套按主导签名归簇，[failure-clusters.md](failure-clusters.md) 落盘；规模合计 243，FAILED 侧 25 个共同根因簇覆盖 182 套，40 套单列残余并逐套给原因 |

**切片 8 实测（2026-11-27）**：切片 2–7 已把普查里点名的 `datetime`／`time`／`struct`／
`select`／`itertools`／`random`／`zlib` 全部从 crash／挂起改为给出汇总。切片 8 重新逐套跑完
363 套，又暴露出十一个真实缺陷，均已修：

1. **`_socket.gethostbyaddr` 缺失**：`socket.getfqdn()`（即 `Lib/socket.py` 的 `getfqdn`）调用
   模块级 `gethostbyaddr`，而 `_socket.py` 只装配了 `gethostbyname`。`test_httpservers` 的
   `BaseHTTPSServerTestCase` 因此在服务线程里 `NameError`。补 `SocketModule.hostByAddress`
   （空串按参考抛 `OSError: wildcard resolved to multiple address`，查不到抛 `herror(1, …)`，
   成功返回 `(name, [], [ip])`——JDK 没有别名表，别名按空表回答）并在 `_socket.py` 装配。
2. **UDP 阻塞收包后通道停留在阻塞模式**：`receiveDatagram` 在 `limit == null` 时把
   `DatagramChannel` 设为阻塞、取完不恢复；下一次 `select.select()` 注册它即抛
   `IllegalBlockingModeException`（`test_logging` 的 `DatagramHandlerTest`）。在 `finally`
   里恢复非阻塞，与流读写的做法一致。
3. **命名管道上 `open()` 持锁阻塞**：`Open.descriptor` 直接 `new RandomAccessFile(...)`，
   打开 FIFO 会等到对端打开；这期间 GIL 没释放，对端线程又拿不到 GIL，`test_logging` 的
   `test_should_not_rollover_named_pipe` 因此死锁。开文件改走 `Gil.blockingIO`（参考在
   `io.open` 里同样释放 GIL）。
4. **FIFO 的定位语义**：`PyFileIO.seekable()` 原回答 `file != null`，管道也答真；`a` 模式
   打开和写入前都 `seek(length())`，管道上抛 `OSError`。改为用 `getFilePointer()` 探测
   （对管道即 `ESPIPE`，与参考的 `lseek` 判据相同），管道上的长度／截断调用按无效果跳过，
   于是 `RotatingFileHandler.shouldRollover` 走参考的 `io.UnsupportedOperation` 分支。
5. **`dict` 子类的 `__missing__` 只对下标生效**：继承方法绑定在 `entries` 上（见
   `PyDictInstance.adaptedFor`），显式 `d.__getitem__(k)`／`dict.__getitem__(d, k)` 丢掉类，
   缺键直接 `KeyError`；`urllib.parse._Quoter` 正是这样调用，`test_httpservers` 的目录列表
   因此 `KeyError: 64`。`PyDict` 记住所属子类实例，缺键时按 `dict_subscript` 查
   `__missing__`；`d[k]` 路径不变。

6. **`async_generator_asend`／`athrow` 缺 `__next__`**：两者都继承 `PyIterator`，但各自的
成员表只登记了 `send`／`throw`／`close`／`__await__`。`test_asyncgen` 的 `compare_generators`
用 `g.__anext__()` 取到 asend 后以 `an.__next__()` 驱动，缺名字就 `AttributeError`，外层
`while True` 每轮再建一个 asend 并往结果列表追加—直到 1g／3g 堆都耗尽（基线里表现为
no-summary，这次重跑在 41s 处 OOM）。按 CPython 的 `async_gen_asend_iternext`／
`async_gen_athrow_iternext` 给两者补 `__next__`（取到值即返回，结束则重抛记下的
`StopIteration`／`StopAsyncIteration`）。`ag.py` 的六步序列与 3.14 逐项一致。

7. **多字节编解码器的错误回调位置**：错误处理器返回 `(replacement, None)`（`test_codecencodings_*`
   的 `test_callback_None_index`）时 `Numbers.longOf` 得 null，
   `resumePoint` 直接 `answer.signum()` 空指针。按参考在入口拒绝：`TypeError("encoding/
   decoding error handler must return (str, int) tuple")`。
8. **`except*` 的后继子句被空槽打成 CCE**：前一个子句取走全部异常后，栈上留 `None`，下一个
   `CHECK_EG_MATCH` 仍强转 `(PyBaseException)`。按 `_PyEval_ExceptionGroupMatch` 开头的
   `Py_IsNone(exc_value)` 分支处理为 `(None, None)`。修后 `test_except_star` 由 crash 变 60 例
   全部通过。

9. **`frozenset` 的哈希没有缓存**：`PyFrozenSet.hash()` 每次都重算整个内容，而
   `test_hash_effectiveness` 构造的链里每一层都包含下面所有层，重算使 2^17 级组合的成本
   指数增长（240s 未出汇总）。按 CPython 的 `so->hash` 在值里缓存，`-1` 作未计算标记
   （`contentHash` 永不返回 -1），并在构造期的 `add`／`update` 后失效。修后该用例及整套
   15s 跑完。
10. **删掉 `__next__` 后 `for` 死循环**：`test_iter.test_3720` 的迭代器在 `__next__` 里删掉
   自己；`PyInstance.Walking.nextOrNull` 每步重新查名，查不到时 `Specials.invoke` 回
   `DECLINED`，而 `FOR_ITER` 只把 null 当结束，于是把 `DECLINED` 当元素推栈，循环永不结束。
    按参考在被删后抛 `TypeError("'X' object is not an iterator")`（CPython 的类型槽随删名
    一起失效）。
11. **迭代器 `__reduce__` 读到已被 `__eq__` 清空的指针**：`test_iter` 的
    `test_reduce_mutating_builtins_iter`（issue #101765）在 builtins 键比较的 `__eq__` 里
    耗尽迭代器；`SequenceIterators.Cursor.reported` 先判 `live()`、再取 builtin、最后读
    `source`，此时 `source` 已是 null，`PyTuple.of(null, …)` 造出空槽元组，比较时 NPE。
    改为先取 builtin、再读指针（与 `_PyEval_GetBuiltin` 的注释同一理由）。

另修 `test_patma` 的序列星号通配：`Compiler.matchSequence` 之前把 `[*_]`／`[x, *_]` 当定长
解包编译，长度不等就失败。补 CPython 的三支：全是通配时只弹出主体；有星号且星号为通配时逐项
按下标取（前后段分别从 0 与 `len - n` 计）；其余仍走 `UNPACK_SEQUENCE`／`UNPACK_EX`。

残余项按既有口径登记，不在本批修：`test_coroutines` 的 `test_nested_comp` 仍在嵌套的异步
推导处 NPE（`MAP_ADD` 读到空槽，`asDict` 收到 null；同步嵌套推导正常，问题在异步层的栈深度，
属编译器项）；`test_code` 的 `co_linetable` 是硬墙 §3.16，`test_compile` 的 1g OOM 是规模项
（默认堆 185 例通过）；`test_shutil`／`test_tarfile` 在 1g 下的 OOM 与
`test_zipimport` 的 4GiB zip64 是规模项（3g／默认堆可跑）；`test_logging` 现在能跑完
（1g 下 279 例约 6 分钟，超过普查的 240s 上限，按超时记录）；`test_httpservers` 的剩余挂起在
`RequestHandlerLoggingTestCase.test_get`——未读的临时 `HTTPResponse` 靠引用计数即时关闭它
dup 出的 fd，JVM 的 GC 不即时，服务线程的 keep-alive 读永远等不到 EOF，属硬墙第 2 条
（`__del__` 时点），与 `argparse` 的 `FileType` 同源。挂起项修掉两个：
`test_iter` 与 `test_set` 现在都给汇总（57 ran/8F/8E 与 630 ran/4F/6E），余项是普通断言与
`copyreg` 面（Python 类实例的 `__reduce_ex__`、`int.__hash__(self)` 一类未绑定内建方法的
分派），按既有口径登记，不在本批修。

**切片 9 实测（2026-11-28）**：按同一口径重跑后的台账为 **OK 120 / FAILED 222 / timeout 12 /
crash 9**（M6-m 切片 2–3 让 `test_fstring`、`test_tokenize` 转绿，`test_zipfile` 等也整批转绿）。
在不修代码的前提下，对 222 套 FAILED 逐套采集失败块并取主导签名归簇，结果落在
[failure-clusters.md](failure-clusters.md)：**25 个共同根因簇覆盖 182 套**，其余 40 套是
单套件级偏差，逐套给原因；12 套 timeout 与 9 套 crash 另按等待对象/Java 错误归 6 簇与 5 簇。
规模最大的簇是编译期诊断/警告面（20）、容器/迭代/序列协议（16）、codec 注册表（13）、
CPython 私有 API（11）；失败块最多的三个单点是 `test_peepholer`（`'%.d' % 1234` 的整数精度，
6336 块）、`test_datetime`（`array.array` 缺序列槽，1452 块）、`test_inspect`（内置类型无签名
文本，196 块）。

## 6. M6-g：`test_tokenize` 的 tokenizer 修复（2026-11-27 新增）

M6-f 的执行级普查里，`test.test_tokenize` 是失败面最集中的单套件：**132 ran / 50F / 6E（69s）**。
失败全部落在 Java 侧 `_tokenize.TokenizerIter`（[Tokenizer.java](../../runtime/src/main/java/org/python/core/Tokenizer.java)）
与它的包装（[PyTokenizerIter.java](../../runtime/src/main/java/org/python/core/PyTokenizerIter.java)），
不是环境问题；3.14 的 `tokenize.tokenize`／`generate_tokens` 已经统一走这条 C tokenizer 路径，
所以三套测试类（`TokenizeTest`／`GenerateTokensTest`／`CTokenizeTest`）实际都压在同一台扫描器上。

**根因分类**（2026-11-27 逐条实测）：

1. **`extra_tokens=False` 没有实现**：参考在该模式下不投递 COMMENT／NL，NEWLINE 是零宽空串
   （行尾注释并入 `NEWLINE.string`，含 CRLF 的 `\r`），INDENT／DEDENT／ENDMARKER 的行列报
   `(lineno, -1)`。我们始终按 `tokenize.py` 的形态输出，`CTokenizeTest` 全部走这个模式。
2. **数字字面量完全不校验**：`1_`／`1.2_`／`1e2_`／`1e+`／`0_`／`0x`／`0b12`／`0o18`／`012`
   都按 NUMBER 放行；参考在尾随 `_`、进制非法位、空进制、指数缺数字处抛 SyntaxError
   （wrapper 转成 TokenError）。
3. **括号匹配与词法级校验缺失**：非 extra 模式下 `]`、`(1+2]` 应抛 `unmatched`／
   `does not match opening`；200 层括号应抛 `too many nested parentheses`；`€`／`\xa0` 应抛
   `invalid character`／`invalid non-printable character`。
4. **反斜杠续行的缩进列（`cont_line_col`）没记**：`  \` 续行时应取第一次反斜杠前的列，
   我们按续行后的累计列算，多出 DEDENT。
5. **字面量前缀**：接受 `ur`／`ru` 等参考拒绝的组合（`eval(f'ur""')` 未抛 SyntaxError）。
6. **f-string 字面量**：raw f-string 里的 `\`+换行被判成 unterminated；非 BMP 字符（代理对）
   在 `FSTRING_MIDDLE` 列偏移上按 UTF-16 计数，比参考多 1。
7. **解码与周边**：非法 UTF-8 源码没有以 SyntaxError 结束；`iso-8859-15` 编解码器缺失。

| 切片 | 内容 | 验收判据 |
|---|---|---|
| 1 | `extra_tokens=False` 形态 | `CTokenizeTest` 的 `test_async`(7)、`test_method`、`test_tabs`、`test_selector`、`test_unicode`、`test_string` 的 3 个多行 f-string 用例与 `test_continuation_lines_indentation` 转 ok；`extra_tokens=True` 输出不变 |
| 2 | 数字字面量校验 | `test_underscore_literals`(2) 与 `test_invalid_syntax` 的 20 个数字用例抛 TokenError |
| 3 | 括号匹配／嵌套深度／非法字符 | `test_invalid_syntax` 余下 8 个用例（4 个括号、`€`、`\xa0`、1000 层括号、`]`）抛 TokenError |
| 4 | 续行缩进列 | `UntokenizeTest.test_backslash_continuation` 转 ok |
| 5 | 字面量前缀 | `StringPrefixTest.test_prefixes` 转 ok（`ur`／`ru` 组合抛 SyntaxError） |
| 6 | f-string 字面量 | `test_string` 的 3 个 ERROR（raw f-string 续行）与 `test_multiline_non_ascii_fstring_with_expr`(2) 转 ok |
| 7 | 解码与周边 | `test_invalid_character_in_fstring_middle`、`test_open`、`TestRoundtrip.test_random_files` 转 ok；整套 `test_tokenize` 给出 0F/0E 或余项具名 |

**完成情况（2026-11-27）**：切片 1–7 全部完成，`test_tokenize` 从 **132 ran / 50F / 6E**
收敛到 **132 ran / OK**。落点与两处「不在扫描器里但拦在同一个套件前」的真缺陷：

- 切片 1：`Tokenizer.nextToken()` 拆成「分发 + `readToken()`」，非 extra 流过滤 COMMENT／NL，
  NEWLINE 改零宽（行尾注释并入 `string`，CRLF 连 `\r` 一起），INDENT／DEDENT／ENDMARKER 报
  `(lineno, -1)`；14 个用例一次性转 ok。
- 切片 2：`number()` 重写为参考的 `tok_decimal_tail`／分数／指数／虚数尾部，`radixDigits()`
  按进制校验并给 `invalid digit 'x' in … literal`／`invalid … literal` 的位点；
  `verifyEndOfNumber()` 只在非 extra 流拒绝「数字后紧跟标识符」，并对 `1if` 一类关键字放行。
- 切片 3：`closing()` 在非 extra 流抛 `unmatched`／`does not match opening`，`opening()` 的
  嵌套上限改抛 SyntaxError（原先借 `E_TOODEEP` 落成 IndentationError）；`identifier()` 增加
  参考的 `verify_identifier`（`€`／`\xa0` → `invalid character`／`invalid non-printable character`）。
- 切片 4：`indentation()` 补 `cont_line_col`：反斜杠续行时取第一次反斜杠前的列。
- 切片 5：`front-native314.Tokenizer` 的 `maybeRaisePrefixError` 补 `u`+`r` 组合。
- 切片 6：`fstringLiteral()` 的反斜杠分支对 raw 与非 raw 统一处理——`\`+换行（含 CRLF）让
  单引号字面量继续、`\`+引号不结束字面量；列偏移全部改按码点（`emit`／`emitFStringToken`／
  `noExtrasNewline` 走 `codePoints()`）。同时修 **`Formats.align` 的宽度按 UTF-16 计数**：
  非 BMP 字符的 `str` 格式化会比参考少补空格，这是 `test_multiline_non_ascii_fstring_with_expr`
  的另一半。
- 切片 7：`SourceEncoding.decode` 改为严格解码，非法字节在编译前以 SyntaxError 结束
  （`tokenize` 模块的字节输入仍是 replace，两条路径各有归属）；`Encoder`／`Decoder` 补
  `iso8859_15`（€ 与 Š／š／Ž／ž／Œ／œ／Ÿ 八个替换位），`test_open` 的 coding cookie 往返可用。

## 7. M6-h：P0 收尾三片（2026-11-28）

来源：一次新的执行级复核——`test_hashlib` 90 例 1F/5E/6S、`test_zoneinfo` 277 例 6F/37E/32S、
`compression.zstd` 仍停在导入期（`_zstd` 缺席，`test_zstd` 0 例可收集）。三项都是真缺陷：

- **hashlib 三处**：`_hashlib.HASHXOF` 在参考里是 `HASH` 的子类（`__mro__ == (HASHXOF, HASH,
  object)`），我们两者平行，`test_digest_length_overflow` 因此没有跳过 OpenSSL 的 `size_t` 面；
  参考 3.14.10 的 OpenSSL 构建没有 `_hashlib.openssl_blake2b/blake2s`，我们多暴露两个，测试把它们
  自动收进构造器集合后在错误的构造器上报 `unexpected keyword`；BLAKE2s 的 64 位计数器被
  `& 0xFFFFFFFF` 截断，第 2^32 字节起的高位丢失；`_sha3.shake_*` 的负长度在参考是
  `ValueError: Cannot convert negative int`，我们与 `_hashlib` 一样抛 `SystemError`。
- **zoneinfo 的实例级 `__reduce__`**：`_zoneinfo.ZoneInfo.from_file` 用
  `obj.__reduce__ = obj._file_reduce` 在实例上遮蔽类方法；参考的 `object.__reduce_ex__` 先做
  `self.__reduce__` 的普通属性查找，再比 `type(self).__reduce__` 是否仍是 `object.__reduce__`，
  是覆写才调用它。我们只查类型的 `__reduce__`，于是 `from_file` 的对象仍走类方法，报
  `_from_cache` 缺失（36 error）。同片修 **`dir(module)` 未走模块自身的 `__dir__`**：参考的
  `module.__dir__` 优先调用模块字典里的 PEP 562 钩子，`zoneinfo/__init__.py` 靠它补 `TZPATH`。
- **`_zstd`／`compression.zstd`**：JDK 无 codec；按 D10 引入纯 Java
  `io.airlift:aircompressor:0.27`，落成 `_zstd` 的构造器／参数／字典／帧信息面。

| 切片 | 内容 | 验收 |
|---|---|---|
| 1 | hashlib：`HASHXOF` 继承 `HASH`；`_hashlib` 不再暴露 BLAKE2 构造器（`openssl_md_meth_names` 仍含这两个名字）；BLAKE2s 计数器高 32 位进 `v[13]`；`_sha3` shake 的负长度／64 位溢出／`1<<29` 上限 | `test_hashlib` 90 例 **0F/0E/6S** |
| 2 | zoneinfo：`object.__reduce_ex__` 先取实例级 `__reduce__`，再看类是否覆写；`PyModule.names` 先调模块字典里的 `__dir__` | `test_zoneinfo` 277 例 **4F/1E/32S**（36 个 pickle error 清零、`TZPATH` 两例转 ok） |
| 3 | `_zstd`：`ZstdCompressor`／`ZstdDecompressor`／`ZstdDict`／帧头与 block 走查／`get_frame_size`／`get_frame_info`／参数常量与 `get_param_bounds`／`train_dict`／`finalize_dict` | `test_zstd` **121 ran / 12F / 3E / 3S**（收集 0→121）；`test_tarfile` 768 ran，zstd skip 归零 |

**完成情况（2026-11-28）**：三片全部落地，门禁全绿。

- 切片 1：`HASHXOF` 改 `subclass("HASHXOF", HASH)`；`openssl_blake2b/blake2s` 不再生成；
  BLAKE2s 的 `v[13] ^= (counterLow >>> 32)`；`sizeArgument` 按对象类型分两条路径——
  `_sha3` 的 shake 读 `unsigned long`（负值 `ValueError: Cannot convert negative int`、
  超 64 位 `OverflowError`、`>= 1<<29` 为 `ValueError: length is too large`），
  `_hashlib` 的仍走 `PyBytes_FromStringAndSize` 的 `SystemError`。
- 切片 2：`objectReduceEx` 先 `optionalAttr(value, "__reduce__")`，再与
  `Specials.member(type, "__reduce__")`／`objectReduceRow()` 比对；`PyModule.names` 先取
  模块字典的 `__dir__` 并调用。余下 5 例是参考 C `_zoneinfo` 的专属行为：`_weak_cache`
  一致性 3 例（C 版 `__new__` 的防御性 `RuntimeError`／`AttributeError`）与 non-ASCII
  tzstr 的 bytes repr 2 例（测试按 `self.module is py_zoneinfo` 分流，而本运行时没有原生
  `_zoneinfo`，两个模块对象都是纯 Python 版）。这 5 例按 C-only 具名，等原生 `_zoneinfo` 落地再谈。
- 切片 3：`ZstdModule` 用 aircompressor 的整帧 `compress`／`decompress`，自己走查帧头
  （magic、descriptor、window、dict id、FCS）与 block 链，以回答 `get_frame_size`、
  `get_frame_info`、`unused_data` 与 `eof`／`needs_input`。流式压缩在内存里累积，`CONTINUE`
  起帧的帧按参考去掉 FCS（`get_frame_info` 回 `None`），`FLUSH_FRAME` 起帧保留实际大小；
  解压端支持任意 `max_length` 切片、skippable 帧与「block 已全、校验和未到」的提前解码。
  具名余项：① aircompressor **不支持字典条件编码**（帧头出现非零 dict id 即抛
  `Custom dictionaries not supported`），所以 `ZstdDict` 只作内容载体，`get_frame_info`
  的 `dictionary_id` 恒 0，字典不匹配与 `test_invalid_dict` 无法检测；② 没有 COVER 训练器，
  `train_dict`／`finalize_dict` 改为按样本内容选取（仍是合法的内容字典对象，压缩率与参考不同）；
  ③ 只有整帧 API，`FLUSH_BLOCK` 按帧粒度输出，`test_compress_flushblock`／
  `test_write_empty_block` 等 block 粒度断言不成立；④ `len(ZstdDict)` 需要序列槽，本运行时的
  builtin 类型未接 `__len__` 槽；⑤ `nb_workers` 的 bounds 回 `(0,0)`（无多线程后端），
  多线程用例转为 skip。这些连同实现事实记入
  [hard-walls-and-deviations.md](hard-walls-and-deviations.md) §3.12。

## 8. M6-i：P1 残余三项（2026-11-28）

来源：M6-e 的 P1 清单（`venv`、`from __future__ import annotations`、审计事件源）在 P0 收尾后仍是
具名缺口，三项都能在纯 JVM 口径下收口，因此另起一批而不是继续挂在 M6-e 的余项里。

| 切片 | 内容 | 验收 |
|---|---|---|
| 1 | `venv` 三件：启动脚本在 `$0` 目录识别 `pyvenv.cfg`（复制件与符号链接件同一逻辑），把 `-Djy3.prefix` 换成四组属性（`prefix`／`base_prefix`／`executable`／`base_executable`）；运行时的 `basePrefix` 负责标准库，`sysconfig` 的 `venv` scheme 生效 | `test_venv` 42 例由 **4F/16E/10S** 收敛到 **1E/10S**；`venv/bin/jy3` 与 `--symlinks` 两条路都实测 `sys.prefix`＝venv、`base_prefix`＝安装根、`purelib` 指向 venv |
| 2 | `from __future__ import annotations`：symtable 的 future 标志进编译器，注解改为 `_PyAST_ExprAsUnicode` 文本（新增 `AnnotationText` 移植 `ast_unparse.c` 的表达式面）；模块/类体发 `SETUP_ANNOTATIONS` 并直接写入 `__annotations__`，函数仍留 `__annotate__` 但返回字符串；`compile(flags=CO_FUTURE_ANNOTATIONS)` 同解 | 参考 `test_future_stmt/test_future` **23 例 22 ok**（余 1 例是 REPL 的 `barry_as_FLUFL` 继承，另记）；新增编译语料 `10_future_annotations.py`（类/函数注解、模块无 `__annotate__`、source/flag 两条 `co_flags`）；46 种注解写法与参考逐字节一致 |
| 3 | 审计事件源：`open`（`builtins.open`／`_io.FileIO`／`os.open`）与 `import` 按参考参数抛事件，钩子抛异常即拒绝操作 | 探针实测 `open` 报 `(path, mode, flags)`（`'rb'` 归一到 `'r'`）、`import` 报 `(name, None, sys.path, sys.meta_path, sys.path_hooks)`；阻塞钩子使 `open` 抛 `RuntimeError` |

**完成情况（2026-11-28）**：三片全部落地。关键实现事实：

- 启动脚本的 venv 段在 `APP_HOME` 计算之后、`CLASSPATH` 之前插入：`JY3_INVOKED_HOME` 取 `$0` 所在目录
  （不解析最终符号链接），`pyvenv.cfg` 的 `executable =` 行给出安装路径，`home =` 行兜底；`APP_HOME`
  改指安装根供 jar 使用，四个前缀另行传给运行时。`jy3.layout()` 在没有属性时也直接读
  `pyvenv.cfg`，`java -cp ... jy3` 的嵌入路径因此与脚本路径同解。
- 注解文本的括号/优先级、`repr` 取值、f-string/t-string 重建按 `ast_unparse.c` 的 `PR_TEST` 模式移植；
  future 下模块/类体的 `annAssign` 在值之后 `LOAD_CONST <text>; LOAD_NAME __annotations__; 名字; STORE_SUBSCR`，
  `SETUP_ANNOTATIONS` 在条件注解集合之后（与参考的 `codegen_body` 次序一致）。
- 审计事件从 `PyRuntime.raiseAuditEvent` 统一抛出；`open` 的 flags 按 `_io/fileio.c` 的组合
  （macOS 数值，含 `O_CLOEXEC`），`import` 在 `importModule` 的缓存未命中处抛，内置模块与 `find`
  路径都覆盖。
- 顺带修 `Open.fspath` 走 `Specials.member`（内建 `os.DirEntry` 的 `__fspath__` 原先查不到，
  `shutil.copytree` 的 3.14 快速路径因此失败）与 `Scandir.scandirPath` 先做 `fspath` 转换。

**具名余项**：① `test_venv.test_zippath_from_non_installed_posix` 仍在 —— 它把 `sys.executable`
复制成一个「非安装布局」的解释器，而本运行时的可执行体是启动脚本 + jar，单文件复制无法自举；
按「发行形态不支持单文件自举」具名。② `test_future` 的 REPL 例要求交互式 future 标志跨行继承
（`barry_as_FLUFL`），属 REPL 的 future 状态，不是注解面。③ `test_audit` 整体仍被 `-X utf8`
挡在子进程启动处，且 `SSLContext.load_dh_params` 走 Java 直读不发 `open` 事件，属既有 `_ssl`
缺口；本轮验收以事件探针与阻塞钩子为准。三处都记入
[hard-walls-and-deviations.md](hard-walls-and-deviations.md) §3.13。

## 9. M6-j：P2 互操作残差三项（2026-11-28）

来源：`docs/assessment.md` §P2 与 `PLAN-progress.md` 的 M2 偏差 ①–③。三项都是互操作层里
**不改运行时语义**即可补的面：数组切片只补序列协议的一个缺口，`@Exposed` 只多一条「注解声明
取代反射扫描」的路径，`__tojava__` 只在既有转换表前面加一个可选钩子。因此单列一批，每片一个
可执行探针。

| 切片 | 内容 | 验收 |
|---|---|---|
| 1 | Java 数组切片：`PySlice.indices(int)` 公开切片算术（复用 `Slices` 的参考实现），`PyJavaObject.getItem` 对数组按切片复制同组件类型的新数组；切片写按 Java 数组定长语义拒绝 | `row = Array.newInstance(Integer.TYPE, 5)` 后 `list(row[1:4])`、`row[-2:]`、`row[::2]`、`row[::-1]` 全对；切片是副本（改副本不动原数组）；`row[1:2] = [5]` 报 `TypeError: slice assignment is not supported on a Java array` |
| 2 | `@Exposed` 注解面：新增 `ExposedType`/`ExposedMethod`/`ExposedGet`/`ExposedSet`；`@ExposedType` 把类从「公开成员全反射」切到「只认注解」，`name` 决定 `type(x).__name__`，`@ExposedMethod` 改名并可打开包私有方法，`@ExposedGet`/`@ExposedSet` 显式命名读写属性 | `ExposedWidget(3)` 的 `__name__` 为 `Gadget`，`area()`/`label()`/`size`/`size = 4`/`secret()`/`grown(5)` 全通；未标注的公开方法、静态方法与字段均 `AttributeError` |
| 3 | Python 侧 `__tojava__`：`JavaConvert.phase` 在普通规则全部拒绝后，对**非原始**引用参数把声明了 `__tojava__` 的 `PyInstance` 记为 loose；`toJava` 先调钩子（参数为 `PyJavaType` 包裹的目标类），返回值再走同一转换表，且不链式追问返回值的钩子 | `Label` 以 `__tojava__(cls)` 返回字符串满足 `Widget.describe(str)`，钩子内可读 `cls.__name__ == "String"`；`Money` 返回整数满足 `widest(Number, double)`；无钩子的 `Plain` 仍 `TypeError`，钩子返回 `list` 对 `str` 参数在调用点报 `TypeError: cannot pass argument 0 of this call` |

**完成情况（2026-11-28）**：三片全部落地，`JavaFromPythonTest` 新增 3 例（数组切片、注解面、
`__tojava__`）并回归既有 21 例。

**具名余项**：① `@Exposed` 只实现类型名、方法改名/开放、显式 get/set 四件；`@ExposedNew`、
`@ExposedDelete`、`@ExposedClassMethod`、字段上的 `@ExposedGet`/`@ExposedSet` 未实现，构造仍走
公开 Java 构造器。② `__tojava__` 只对 Python 实例（`PyInstance`）生效，且只用于引用参数——把
Python 对象转成 `int` 这类原始参数不做猜测，避免与同名的引用重载制造歧义；返回值不再链式询问
它自己的 `__tojava__`。两条都记入
[hard-walls-and-deviations.md](hard-walls-and-deviations.md) §3.17。

## 10. M6-k：标准库失败图谱与互操作余项（2026-11-28）

来源：对五个套件用 3.14.10 测试包逐套件实测（`jy3 -m test.test_xxx`），以及 M6-j 具名余项。
失败簇大多不是「某个库没实现」，而是同一条运行时规则在多个库里被踩到，因此按根因切片：

| 切片 | 根因 | 验收 |
|---|---|---|
| 1 io 子类构造 | `io.StringIO`/`BytesIO` 的 Java 分配提前解析参数，Python 子类自己的 `__init__` 还没轮到 | `MockResponse(io.StringIO)` 这类四参子类可构造；`test_urllib2` 26E→0 |
| 2 `time.strptime` | `time` 模块缺此项（`_strptime` 已可用） | 委托 `_strptime._strptime_time`，`test_zipfile` 的 15E 消除 |
| 3 抽象类实例化 | `ABC` 的 `__abstractmethods__` 收集正确，但 `Classes.construct` 不拒绝 | 按 3.14 排序/引号/单复数文案拒绝；`test_abc` 32F→0 |
| 4 zipfile 残余 | `os.access(effective_ids=)`、`_io` 缺 `__repr__` 的 `name/mode`、关闭流谓词、`BytesIO.seek` 相对负偏移、`socket.gethostbyname_ex` | `test_zipfile` 由 5F/32E 到 1F（只剩 parser 的 3.14 嵌套 f-string）；`test_urllib2` 全绿 |
| 5 `_pickle` | `_pickle` 是 Python 引擎的 facade；把 `Pickler` 换成独立子类会激活 C-only 契约测试（20+ 例反增） | `Pickler` 保持引擎类，C-only 测试按设计自跳过；`Unpickler` 增 memo 代理（C 形状、键校验），`test_c_unpickler_attributes`/`test_issue18339` 转绿。整体 38F/2E→35F/2E，余下为 gc/weakref/sizeof/线程/错误文案 |
| 6 `ast` | 缺 `AST.__replace__`；构造器不补空列表/`ctx=Load()`；可选字段无 `None`；repr 无三级截断 | `test_ast` 714→142（99F/43E）；`test_replace_*` 与 211 个 `test_repr` 子例基本转绿 |
| 7 M6-j 余项 | 字段注解与删除器未实现 | `@ExposedGet/@ExposedSet` 支持字段（含非公开），`@ExposedDelete` 接 `del obj.attr`；夹具 `ExposedWidget` 增 `serial` 字段与 `token` 删除器 |

**具名余项**：① `test_zipfile` 的 `test_write_filtered_python_package` 由 `test_fstring.py` 的
三层嵌套 f-string 触发，属 parser 词法/语法面，不是 zipfile。② `test_ast` 余项集中在常量折叠
（`match_case`/`%` 格式化）、`optimize`/`exec`/`func_type` 标志、`feature_version`、
标识符驻留（`node.id is 'x'`）与非字符串关键字（C builtin 的 `**` 透传）。③ `_pickle` 余项是
运行时 gc/weakref/`__sizeof__`/线程与 `**` 错误文案，不是 pickle 逻辑。④ `@ExposedNew`、
`@ExposedClassMethod` 与 `__tojava__` 的原始参数/链式仍未做。前三条记入
[hard-walls-and-deviations.md](hard-walls-and-deviations.md) §3.18，最后一条并入 §3.17。

## 11. M6-l：M6-k 具名余项（2026-11-28）

来源：M6-k 结尾列出的七项具名余项。每一片都以「参考实测 → 根因 → 最小改动 → 复测」推进，
失败簇仍按根因归类，而不是按套件拆库。

| 切片 | 内容 | 验收 |
|---|---|---|
| 1 ast 预处理 | 新增 `AstOptimizer`：`__debug__`→`Constant(optimize==0)`（`syntax_check_only` 时不动）、`optimize>=2` 删 docstring（单语句 body 换 `Pass`）、`match_case` 模式值常量折叠（含 `MatchMapping` keys 与 `USub`/加减）、`'%s' % (x,)`→`JoinedStr`；`ast.parse`/`compile` 的 `optimize` 参数与 `PyCF_OPTIMIZED_AST=32768` 接通 | `test_ast` 的 `test_optimize*`、`test_docstring*`、`test_debug*`、`test_pattern*` 由 red 转绿；`compile(..., optimize=2)` 与 `ast.parse(..., optimize=2)` 同解 |
| 2 ast 标识符 | `Peg` 对非 ASCII name 做 NFKC 后拒绝 `True/False/None`（`ValueError: identifier field can't represent ...`）；`CodeBuilder.addConst` 对 ASCII 标识符形状的常量 `PyStr.interned`；`ast-bootstrap.py` 的 `AST.__init__` 对 identifier 字段做 `sys.intern` | `node.id is 'x'` 成立；`Truᵉ` 一类的 name 报 ValueError 而不是被当成 `True` |
| 3 `feature_version` 与非字符串 kwargs | `Parser`/`ParserExpr` 增带 `featureVersion` 的入口，match/type alias/exception group/无括号 except/NamedExpr/posonly/type params/defaults/t-string 各自门禁；`mergeInto` 不再在调用合并处拒绝非字符串键，`CALL_FUNCTION_EX` 与 `callWithMapping` 把映射交给 `_ast` 的 `_init_from_mapping`/`_replace_from_mapping` | `test_ast` 的 `test_feature_version*` 转绿；`ast.Name(**{object(): 'y'})` 先 `DeprecationWarning` 后 `TypeError`，`Name("x", **{FakeStr('id'): 'y'})` 报 `got multiple values for argument`，`__replace__` 同类拒绝 |
| 4 pickle 重入与 `**` | `PickleModule` 的 FACADE 给 `_Pickler.dump/__init__`、`_Unpickler.load/__init__` 打 `_busy` 重入守卫；`PyObject.identity()` 用唯一序列替代 `identityHashCode`（memo 不再碰撞）；补 `_functools.reduce`；`**` 调用改 `DICT_MERGE` 并给错误文案加 callee 前缀 | `test_pickle` 28F→27F，`test_framed_write_*`、并发重入用例转绿；`test_pickle` 无 error |
| 5 嵌套 f-string | `Tokenizer` 的格式说明符冒号分支从 `cursorValid` 内移出，按 `curlyBracketExprStartDepth` 判定 | `f'{v:{w}.{p}f}'`、`f'{f"{v:>{w}}"}'` 等探针通过；`test_zipfile` 的 `test_write_filtered_python_package` 转绿，388 例全绿 |
| 6 `@ExposedNew`/`@ExposedClassMethod` | 新增两个注解；`Exposed` 收集 `news`/`classMethods`；`PyJavaType.call` 优先 `@ExposedNew`，`PyJavaType.getAttr` 在继承的 `__new__` 之前应答，`classMethodsNamed` 绑定 `owner` 为首参；`JavaConvert` 让已是目标类型的 Python 值（`PyType`/`PyStr`）直接通过 | `ExposedFactory("hinge").label == "made:hinge"`、`ExposedFactory.__new__("pin")` 同；`ExposedWidget.made(3) -> "Gadget:3"` |
| 7 `__tojava__` 原始参数与链式 | `phase` 对带钩子的实例放开原始目标；`distance` 给原始目标记 `HOOK_PRIMITIVE` 使引用候选先胜；`convert` 以 `HOOK_STEPS=4` 链式追问返回值的钩子；`Overloads` 在最近候选转换失败时按代价重试其余候选；`moreSpecific` 计入原始拓宽 | `Math.abs(Count(-4))==4`；`Outer→Inner→"iron"` 满足 `describe(str)`；自指钩子报 `TypeError` 而非死循环；`abs(int)` 在 `abs(float)/abs(double)` 同代价时胜出 |

**关键实现**：`front-native314/AstOptimizer.java`、`Peg.identifier`、`CodeBuilder.internable`、
`Parser.requireFeature`、`Interpreter.callWithMapping`、`ast-bootstrap.py` 的
`_accepts_keyword_mapping`/`_init_from_mapping`/`_replace_from_mapping`、`PickleModule` FACADE 的
`_install_guards`、`Tokenizer` 的 spec 冒号、`Exposed` 的 `news`/`classMethods`、`JavaConvert` 的
`HOOK_STEPS`/`HOOK_PRIMITIVE`。

**具名余项**：① `test_ast` 余 19F/16E 集中在 PEP 758 无括号 except 以外的语法面、type comment、
`func_type` mode、`source_segment`、`_field_types` 缺省检查与 `NodeTransformer` 的 visitor 细节，
与本批七项无关。② `test_pickle` 余 27F 均为运行时 gc/weakref/`__del__` 终结确定性、
`object.__sizeof__` 返回值、`_MemoProxy`/`Unpickler` 的 C 堆类型身份与 `test_unpickle_module_race`
线程竞态，属 §3.18 已具名硬墙。③ `test_fstring` 整模块在失败用例的 traceback 渲染处中断：
`unicodedata` 模块缺 `east_asian_width`/`category`（仅 `ucd_3_2_0` 有），不是 f-string 解析问题；
嵌套说明符已由 `test_zipfile` 与探针覆盖。


## 12. M6-m：M6-l 具名余项（2026-11-28）

来源：M6-l 结尾的三项具名余项。先收 `unicodedata`/`test_fstring` 的渲染中断与 eval tokenizer，
再按失败簇清 `test_ast` 的语法面、type comment、`func_type`、`source_segment` 与构造器细节。

| 切片 | 内容 | 验收 |
|---|---|---|
| 1 `unicodedata` 与 eval tokenizer | 新增 `runtime/tools/gen_unicode_main.py` 与 `unicode-main.txt.gz`，从参考 16.0.0 导出 `(category, east_asian_width)` 极大区间；`UnicodeDataModule` 增 `MainDatabase` 与模块级 `category`/`east_asian_width`（Clinic 的参数拒绝文案、`$self` 签名）；`Tokenizer.tokenize(source, execInput)` 只对 `exec` 补末尾换行（参考 `_PyTokenizer_translate_newlines` 仅给 `Py_file_input`），`tokContinuationLine` 在 EOF 处恢复位置；`Loaded.throwLexicalFailure` 对空 token 前缀的 EOF 拒绝直接抛出 | `test_fstring` 不再中断（95 例跑完，106F/5E）；`compile("\\", ..., "exec")` 报 `unexpected EOF while parsing`，`eval("\\")` 报 `unexpected character after line continuation character`；`:front-native314:test` 575 例全绿 |
| 2 `test_ast` 余项 | 按参考 `ast_type_init` 重写 `AST.__init__`（必填/可选/列表缺省、`_field_types` 缺失警告、重复参数、`_fields` 删除文案）；从参考读回 ASDL 元数据全表设置 `__doc__`/`__annotations__`/`_field_types`；`end_lineno`/`end_col_offset` 类级 `None`；孤立 `\r` 行尾与 `x = 1 , ;` 尾逗号；`func_type` mode；`PyCF_TYPE_COMMENTS` 收集 `# type: ignore`；`frozenset` 常量、元组常量折叠、`_ast` 重新导入登记、`itertools.combinations(..., r=)`；十进制整数字面量上界 | `test_ast` 由 19F/16E 收敛到 1F/3E；`test_fstring` 不回归；`:front-native314:test` 全绿 |
| 3 `test_fstring` 语义面 | `replacementField` 按 `invalid_fstring_replacement_field` 九条备选重写（空表达式、`=`/转换符/`:`、`PyErr_Occurred()` 让位）；`formatSpec` EOF 与 lambda 诊断；`=` 调试文本剥离注释；`f'{*a}'`、bytes 拼接文案；`Peg` 括号栈不匹配；`Tokenizer` 的 compile-only `verify_identifier`、`\{`/`\}` 与未知转义 `SyntaxWarning`、`prefixes are incompatible`、compile-only 换行归一；REPL 未完成判据与空行内容化 | `test_fstring` 95 例全绿；`test_ast` 维持 1F/3E；`test_tokenize` 132 例全绿；门禁全绿 |

**关键实现**：`UnicodeDataModule.MainDatabase`、`runtime/tools/gen_unicode_main.py`、
`Tokenizer.execInput`、`Parser.Loaded.throwLexicalFailure` 的前缀判据、
`ParserExpr.replacementField` 的字段备选链、`Peg.lexicalFailureReached`/`bracketMismatchHint`。

**已知偏差**：`eval("x = \\")` 报 E_LINECONT 而参考报 `invalid syntax`：参考只在解析器真正读到
反斜杠时让该错误胜出，同一行的更早解析器错误仍优先；本实现按“非 EOF 词法错误直接胜出”近似。
标识符 XID 校验改用 Java 的 `Character.isUnicodeIdentifier*`，UAX #31 边角字符可能与参考不同。

**具名余项**：`test_fstring` 已由切片 3 全绿（0F/0E）；`test_ast` 余 4 例为环境/C 内部偏差
（`test_issue31592` 的 `unicodedata.normalize` 钩子、`test_ast_recursion_limit` 的 C 递归栈、
`test_stdlib_validates` 两例的安装产物缺 `Lib/test`），见硬墙文档 §3.18。

## 13. M6-n：按失败簇收口（2026-11-29 新增）

来源：[failure-clusters.md](failure-clusters.md) §8 的修复顺序。先收三个单点（`%` 整数精度、
`array.array` 的 C 序列槽、内置类型签名文本），再按簇推进编译期诊断/警告面 20 套与
容器/迭代/序列协议 16 套。

| 切片 | 内容 | 验收 |
|---|---|---|
| 1 `%`-format 整数精度 | `Percent.number` 对 `d/i/u/o/x/X` 不再把精度写进 `Formats` 的规格（参考 `mainformatlong` 从不读 `prec`），`%c` 也不再按精度截断；`format()` 路径继续按 `format_long_internal` 拒绝整数精度 | `'%.d'`／`'%.0d'`／`'%.3d'`／`'%.40d'` 与 `'%.3x'`／`'%.0o'`／`'%.2i'`／`'%.3u'` 全部接受且忽略精度，`'%.2c' % 'a' == 'a'`；`format(1234, '.3d')` 仍抛 `ValueError: Precision not allowed in integer format specifier`；`test.test_peepholer -k test_format_combinations` OK，`test_peepholer` 由 6554 块降到 221 块且无格式化相关块 |
| 2 `array.array` 的序列槽 | `BisectModule.sequence` 把 `PyArray` 当作有 `sq_item` 的类型（与 list／tuple／memoryview／deque 同列），`bisect`/`insort` 不再报 `array.array is not a sequence` | `bisect_left`/`bisect_right`/`bisect`/`insort` 在 `array('q')` 与 `array('d')` 上与参考同解；`test.datetimetester.ZoneInfoTest` + `IranTest` 由 1452 块降到 2 例（余下是历史时区偏移数据，属时间/locale 簇） |
| 3 内置类型签名文本 | `PyNativeFunction` 增 `signatureOfBuiltin`（模块级与手写方法）、`signatureOfMethod`（`PyMethodDescriptor`）与 `signatureOfType`（`PyType`）：既无 Clinic 表也无 `METH_NOARGS`/`METH_O` 的行答 `(*args, **kwargs)`；类型只在 `tp_doc` 无表时按参考补真实文本（`GenericAlias`、`module`、`mappingproxy`、`staticmethod`/`classmethod`、`StringIO`/`BytesIO`/`TextIOWrapper`/`FileIO` 等），其余静态类型继续答 `None`；`test_inspect` 的 `no_signature`/`unsupported_signature` 名单（`min`/`max`、`dict.update`、`int`/`str`/`dict`/`range`、`deque`/`cell`、`reduce`/`utime`/`chmod`/`anext`/`warn_explicit` 等）按参考保留 `None` 或不可解析文本；`sys.set_asyncgen_hooks` 的文档改回参考的 `[firstiter]` 散文，签名随之为 `None` | `inspect.signature` 在 `test_inspect` 中不再抛 “no signature found”（修前 196 块）；`test_inspect` 由 64F/427E 降到 68F/33E（491 块 → 101 块），余项是精确签名比对、`SimpleNamespace.__init__` 的槽包装分类、`sys.getsizeof` 缺失等既有偏差点 |

**已知偏差**：切片 3 的 `(*args, **kwargs)` 是本运行时对手写 builtin 的自造兜底；参考里每个
公开行都有 Clinic 文本，因此同一函数在参考下会显示真实参数名。名单与不可解析文本按
`test_inspect` 的 `no_signature`/`unsupported_signature` 对齐，新增的公开 builtin 若出现在这些
名单之外，都会得到同一条兜底文本。

**门禁**：`:runtime:test :front-native314:test :embedding:test` 全绿。

### 13.1 簇内推进（2026-11-29 续）

四个单点之后开始按簇走。先修了容器协议里一个同时卡住 `test_patma` 的问题，再动了编译期警告面：

| 切片 | 内容 | 验收 |
|---|---|---|
| 4 `defaultdict` 的两参构造与成员面 | 构造函数把工厂之后的参数交给 `dict.__init__`（第三个位置参数因此报 `dict expected at most 1 argument`），新增 `default_factory` 的 getset 描述符（`del` 复位成 `None`），`__missing__` 在工厂返回后重查键，`repr` 用实际类型名并加 `Py_ReprEnter` 守卫 | `defaultdict(int, {0:1})`、`defaultdict(int, {0:1}, x=2)`、`del d.default_factory`、递归工厂与 `sub(...)` 子类 repr 与参考同解；`test_defaultdict` 由 2F/4E 降到 1F/1E；`test_patma` 的 errors 由 8 降到 5 |
| 5 单语句块的 future 导入与无效转义警告 | `Symtable.scanFuture` 把 `Interactive` 根与 `Module` 同样扫描，`compile(..., 'single')` 接受首条 `from __future__ import ...`；`Tokenizer` 给非 raw 的普通字符串/bytes 补 `_PyTokenizer_warn_invalid_escape_sequence`（`\N`/`\u`/`\U` 在 bytes 里非法）与三位八进制越界的 `invalid octal escape sequence`；`PyRuntime.issueCompileWarning` 在过滤器为 `error` 时把警告转成 `SyntaxError`（去掉警告特有的第二句，字段 `msg`/`filename`/`lineno`/`offset`） | `test_string_literals` 20 例全绿（修前 5F）；`test_codeop` 由 8F/5E 降到 4F/4E；`test_bool` 只剩 `~bool` 的 `DeprecationWarning` |
| 10 模式匹配的继承判定、空映射与行号 | `PyType.patternBits()` 取 MRO 中第一个带 `SEQUENCE`/`MAPPING` 的类，`MATCH_MAPPING`/`MATCH_SEQUENCE` 与 `TypeLayout.heapFlags` 都改读它（`class M(dict, Sequence)` 只算 mapping，`class C(Plain, Sequence)` 仍算 sequence）；`_abc_register` 从 `abc-bootstrap.py` 移到 `AbcModule.register`，只给 heap 类型写位（`_collections_abc` 导入时把 `str`/`list` 注册给 `Sequence`，参考不让它们变成序列模式主体），已存在的真实子类同写；编译器对 `case {}` 不再发 `GET_LEN`/`MATCH_KEYS`（带 `**rest` 时保留 `MATCH_KEYS`），星号最小长度为 0 时不再发 `GET_LEN`；`match_case` 级指令、捕获绑定与失败落点改按 pattern/最后一个 case 的行号定位 | `test_patma` 46F→39F，余 39 全是 `assert_syntax_error`；`test_multiple_inheritance_mapping/sequence`、`test_late_registration_mapping/sequence`、`test_default_capture/wildcard`、`test_no_default`、`test_jump_threading` 转 OK；`test_patma` 328 例 0E |
| 11 模式匹配的编译期诊断 | 解析器在 `complex_number` 上按参考拒绝 `0+0`（`imaginary number required in complex literal`）与 `0j+0`（`real number required in complex literal`），并拒绝缺逗号的 `case (*x)`；编译器新增 `validateMatch`：未加 guard 的非末 case 出现通配/裸捕获、或 or 分支内的不可达分支报 `wildcard makes remaining patterns unreachable`/`name capture %R ...`，or 分支绑定的名字集合不一致报 `alternative patterns bind different names`，同一模式内重名报 `multiple assignments to name %R in pattern`，映射键必须是字面量或属性并按折叠后的常量（`False`/`0.0`/`0j`/`-0` 与 `0` 同键）查重，类模式重复属性报 `attribute name repeated in class pattern`，`MatchValue` 只接受字面量与属性；`MATCH_KEYS` 在运行时对相等的键抛 `ValueError: mapping pattern checks duplicate key (%R)`；case 尾跳转不改写行号，保持 body 末行 | `test_patma` 39F→**全绿（328 例 OK）**；`test_ast`/`test_grammar`/`test_syntax`/`test_compile`/`test_source_encoding`/`test_warnings` 的余项与切片 10 同批，无新增失败 |
| 12 表达式与子句级诊断文案 | 解析器的六组专用文案：`(*x)`（表达式与 `del` 目标）报 `cannot use starred expression here`，`del (*x,)` 仍是 `cannot delete starred`；调用参数区分三种次序错误（`positional argument follows keyword argument`/`... keyword argument unpacking`/`iterable argument unpacking follows keyword argument unpacking`），未加括号的生成器按参考给出 `Generator expression must be parenthesized` 的整段跨度，非名字实参后的 `=` 报 `expression cannot contain assignment, perhaps you meant "=="?`；`try` 内混用 `except` 与 `except*` 报 `cannot have both 'except' and 'except*' on the same 'try'`（跨度只覆盖 `except`/`except*`）；`except E as obj.attr` 与 `case x as obj.attr` 分别报 `cannot use except statement with attribute`/`cannot use attribute as pattern target`（跨度覆盖点号链）；条件表达式两处语句位置报 `expected expression before 'if'`/`expected expression after 'else', but statement is given` | `test_syntax` 36 失败（32F/4E）→**23（19F/4E）**，已过 `test_assign_del`、`test_kwargs_last{1,2,3}`、`test_generator_in_function_call`、`test_expression_with_assignment`、`test_except_{star_then_except,then_except_star,stmt_invalid_as_expr}`、`test_match_stmt_invalid_as_expr`、`test_ifexp_*`；`test_patma` 仍 328 例全绿 |
| 13 静态嵌套块上限、`finally` 警告与重复关键字 | 编译器加 `CO_MAXBLOCKS = 21` 的 `blockDepth`：`with`/`async with` 每个管理的对象、`while`/`for`/`async for` 的 body、`try` 的 body 与 handler 区（`as` 子句再占一块）、`finally` 体、内联推导式各记一块，生成器/协程函数入口预置一块；超限报 `too many statically nested blocks`。模块/函数进入时重置并在返回时恢复外层深度。`warnControlFlowInFinally` 原先只在调用方传入收集列表时运行，改为始终运行并通过 `PyRuntime.issueCompileWarning` 当场发 `SyntaxWarning`（`'return'`/`'break'`/`'continue' in a 'finally' block`，嵌套函数与循环按参考隐藏外层上下文）。调用参数在编译期查重，第二个同名关键字报 `keyword argument repeated: %s` | `test_syntax` 23 失败→**7（3F/4E）**：`test_with_statement_many_context_managers`（20–24）、`test_nested_named_except_blocks`、`test_nested_inlined_comprehensions_block_limit`、`test_syntax_error_on_deeply_nested_blocks`、`test_break_and_continue_in_finally`、`test_return_in_finally`、`test_multiline_compiler_error_points_to_the_end` 转 OK；余下为 `<>`/`barry_as_FLUFL`（2）、未闭合括号（1）、递归上限（3）、模块 doctest（1） |
| 14 菱形的分词面、括号不匹配与解析递归上限 | 分词器恢复参考的行为：`<>` 总是拆成两个 OP（extra-token 模式与未开 `barry_as_FLUFL` 的词法器一致），解析器在 `comparisonOperator` 里识别同一行相邻的 `<` `>` 对——非 Barry 模式报 `invalid syntax.  Maybe you meant '!=' instead of '<>'?`（跨度覆盖两个 token），Barry 模式当作 `NotEq`。分词器在括号层级归零时校验配对，报 `closing parenthesis '%c' does not match opening parenthesis '%c'`（开启行不同时补 ` on line %d`）。未闭合括号的优先级按参考：`Loaded.choose` 直接采用非 `SyntaxError` 的解析错误，流末尾或解析错误在更后行时用分词器的错误替换通用 `invalid syntax`，逗号提示只在同一物理行生效。`factor()` 记录解析深度，超过 3500 报 `MemoryError: Parser stack overflowed - Python source too complex to compile`，`SourceRefused` 映射到 `MemoryError`。`SourceEncoding.normalize` 补 `latin`/`latin1` 别名 | `test_syntax` 7 失败→**1（1F/0E）**：`<>` 两例、`test_error_parenthesis`、`test_parser_stack_overflow` 等相关用例转 OK，`Ran 48 tests ... FAILED (failures=1)`；余下仅模块自身 doctest；`TokenizerDifferentialTest` 对 `<>` 的输出与参考一致 |
| 15 bytes 源的编码声明与编解码诊断 | `exec`/`eval`/`import` 的 bytes 源不再先按 UTF-8 解码：`codeOf`/`evaluatingCode` 走 `compileBytesUnit`（保留 PEP 263 声明和 BOM），`SourceLoader.source_to_code` 与文件加载器同样把原始字节交给编译器；NUL 的两种措辞分开（源对象是 `source code string cannot contain null bytes`，文件词法器是 `source code cannot contain null bytes`）。`SourceEncoding` 重写检测：先查 BOM/cookie 再解码；未声明编码且非 UTF-8 报 `Non-UTF-8 code starting with '\xNN' on line N, but no encoding declared; see ...`（指向坏字节、行内文本），BOM 与 cookie 冲突报 `encoding problem: <cookie> with BOM`（跨越该行、end 为行长），未知编码与 `*_codec` 非文本编解码器按参考在 line 0 报告，声明编码的解码失败报 `'<codec>' codec can't decode byte 0xNN in position N: <reason>`。`tokenize` 的字节入口仍走 `detect_encoding` 语义（无文件名、`invalid or missing encoding declaration`），与差分基线一致。`Tokenizer` 补 `verify_end_of_number`：`0b1and`、`0x1for` 等相邻关键字只发 `SyntaxWarning: invalid binary/hexadecimal literal`，其它相邻标识符报错 | `test_source_encoding` 34F/12E→**全绿**，`test_utf8source` 1E→**全绿**；`test_compile` 63F/3E→**62F/2E**（`test_particularly_evil_undecodable`、`test_yet_more_evil_still_undecodable` 转 OK）；`test_eof` 3→1（余文件输入的空行续行位置）|
| 16 交互式未闭合输入、推导式目标提示与 `is` 字面量警告 | 新增 `PyCF_DONT_IMPLY_DEDENT`（0x200）：`single` 模式在源不以换行结尾且顶层是复合语句时不再隐式补 DEDENT——带 `PyCF_ALLOW_INCOMPLETE_INPUT` 报 `_IncompleteInputError`（末行、offset 为字符数、end 为 -1），否则报末行行首的 `invalid syntax`，`codeop.compile_command` 因此返回 `None`。分词器给「到达 EOF 才失败」的未闭合字符串打标记（`TokenizerException.atEndOfInput()`→`ParseError.EndOfInput.AT_END_OF_INPUT`，覆盖普通/三引号与 f-string），`ALLOW_INCOMPLETE_INPUT` 据此转成 `_IncompleteInputError`；`exec` 仍会补换行，`'abc\n` 保持硬错误。列表/集合展示在逗号后直接遇 `for` 时报 `did you forget parentheses around the comprehension target?`（跨度从首元素到末元素，尾逗号时到逗号为），单个星号元素报 `iterable unpacking cannot be used in comprehension`，字典的 `**` 报 `dict unpacking cannot be used in dict comprehension`。`warnIdentityLiteral` 不再因未收集警告而提前返回，`from __future__ import barry_as_FLUFL` 的标志在 `jy3` 交互中累积并传给后续编译 | `test_named_expressions` 1F→**74 例全绿**（`invalid_17` 的推导式提示）；`test_codeop` 1F/2E→**13 例全绿**；`test_future_stmt` 保持全绿；`test_positional_only_arg` 仅余 `test_annotations_constant_fold`（需字节码内联缓存，`dis` 才能正确跳过）|
| 17 数字字面量尾校验、缺失逗号警告与 t-string 拼接规则 | 分词器给十进制与虚数字面量补 `verify_end_of_number`：`9and`/`9or`/`9in`/`9not`/`9if`/`9else`/`9for` 等相邻关键字发 `invalid decimal literal` 的 `SyntaxWarning`，其余相邻标识符直接报错；`012` 起首零报 `leading zeros in decimal integer literals are not permitted; use an 0o prefix for octal integers`（范围覆盖起首零，`0_12`/`0012` 的 end 一并对齐）；指数缺数字时校验被回退的 `e`，虚数后缀后校验 `j` 之后字符。编译器补 `check_caller`/`check_subscripter`/`check_index` 三组 `SyntaxWarning`：展示式被调用、集合/生成器/lambda/模板串或整数等常量被下标、以及下标类型不匹配时给出 `... perhaps you missed a comma?`，模板串的类型名用 `string.templatelib.Template`；`is` 字面量警告在链式比较里改用真正的那一侧常量（`x == 3 is y` 报 `int`）。`def f: int` 缺括号报 `expected '('`（定位在 `:`）；符号表里同名的兄弟 lambda（内层出现在外层默认值里）按位置绑定条目，嵌套 lambda 默认值不再错配参数；`t"..."` 与普通/字节/f-string 字面量拼接报 `cannot mix t-string literals with string or bytes literals`；`co_varnames`/`co_nlocals` 过滤 `.native_*` 隐藏临时槽 | `test_grammar` 15F/2E→**75 例全绿**；`test_tstring` 14F→**17 例全绿**；`test_positional_only_arg` 余 1（内联缓存），`test_warnings` 6F 为 `__main__` 规格/终结器/tracemalloc 等运行时面，另计 |
| 18 类型注释与 feature_version 语法门槛 | `ast.parse(..., type_comments=True)` 现在把 `# type:` 注释挂到节点：函数取头部行（`#` 前已出现 `)`）或紧随其后的整行注释（两者同时出现报 `Cannot have two type comments on def <name>`），`for`/`with`/`assign` 取本行注释，参数取本行注释；无人认领的 `# type:`（含 `pass  # type: int`、`# type: ignoreé`、`# type: ignorewhatever`）按参考报 `SyntaxError`，真正的 `# type: ignore[...]` 仍归 `TypeIgnore`。`feature_version` 门槛补齐：`async def/for/with` 需 5、异步推导式需 6、`@` 矩阵乘需 5、数字下划线需 6（扫描 NUMBER token）、参数类型注释需 8。`func_type` 模式修正星号标记规则：`(int, *str, *Any)` 与 `(int, **str, Any)` 均拒绝，`(*int, **str)` 保留 | `test_type_comments` 14F→**18 例全绿**（skipped=1）|
| 19 `pass` 不生成指令与 `-OO` 文档字符串省略 | `pass` 语句不再发射 `NOP`（参考 3.14 的 `pass` 在函数/类/块内都不产生指令，`if 1: pass` 的 `NOP` 来自常量条件的跳转）；`Compiler` 接收 `optimize`，在 `optimize >= 2` 时模块/函数/类都不再把首条字符串存为 `__doc__`，并从常量表移除该字符串，对应 `-OO` 的文档字符串省略 | `test_compile` 56F/2E→**48F/2E**（`test_docstring_omitted` 的 8 个子用例与 `test_docstring`/`test_docstring_interactive_mode` 的 opt=2 子用例转绿）；余下为字节码/行表长尾，`test_basics`/`test_nested` 两个 ERROR 依赖 `_testinternalcapi.new_instruction_sequence` | `ast.parse(..., type_comments=True)` 现在把 `# type:` 注释挂到节点：函数取头部行（`#` 前已出现 `)`）或紧随其后的整行注释（两者同时出现报 `Cannot have two type comments on def <name>`），`for`/`with`/`assign` 取本行注释，参数取本行注释；无人认领的 `# type:`（含 `pass  # type: int`、`# type: ignoreé`、`# type: ignorewhatever`）按参考报 `SyntaxError`，真正的 `# type: ignore[...]` 仍归 `TypeIgnore`。`feature_version` 门槛补齐：`async def/for/with` 需 5、异步推导式需 6、`@` 矩阵乘需 5、数字下划线需 6（扫描 NUMBER token）、参数类型注释需 8。`func_type` 模式修正星号标记规则：`(int, *str, *Any)` 与 `(int, **str, Any)` 均拒绝，`(*int, **str)` 保留 | `test_type_comments` 14F→**18 例全绿**（skipped=1）| 分词器给十进制与虚数字面量补 `verify_end_of_number`：`9and`/`9or`/`9in`/`9not`/`9if`/`9else`/`9for` 等相邻关键字发 `invalid decimal literal` 的 `SyntaxWarning`，其余相邻标识符直接报错；`012` 起首零报 `leading zeros in decimal integer literals are not permitted; use an 0o prefix for octal integers`（范围覆盖起首零，`0_12`/`0012` 的 end 一并对齐）；指数缺数字时校验被回退的 `e`，虚数后缀后校验 `j` 之后字符。编译器补 `check_caller`/`check_subscripter`/`check_index` 三组 `SyntaxWarning`：展示式被调用、集合/生成器/lambda/模板串或整数等常量被下标、以及下标类型不匹配时给出 `... perhaps you missed a comma?`，模板串的类型名用 `string.templatelib.Template`；`is` 字面量警告在链式比较里改用真正的那一侧常量（`x == 3 is y` 报 `int`）。`def f: int` 缺括号报 `expected '('`（定位在 `:`）；符号表里同名的兄弟 lambda（内层出现在外层默认值里）按位置绑定条目，嵌套 lambda 默认值不再错配参数；`t"..."` 与普通/字节/f-string 字面量拼接报 `cannot mix t-string literals with string or bytes literals`；`co_varnames`/`co_nlocals` 过滤 `.native_*` 隐藏临时槽 | `test_grammar` 15F/2E→**75 例全绿**；`test_tstring` 14F→**17 例全绿**；`test_positional_only_arg` 余 1（内联缓存），`test_warnings` 6F 为 `__main__` 规格/终结器/tracemalloc 等运行时面，另计 |

**簇内现状**：20 套编译期诊断/警告面的失败块由 **315（277F/38E）降到 301（267F/34E）**，切片 11
把 `test_patma` 的 39 块清零后为 **约 262（228F/34E）**，切片 12 再把 `test_syntax` 的 13 块
（36→23）做掉后为 **约 249（215F/34E）**，切片 13 把 `test_syntax` 再降到 7 块后为
**约 233（199F/34E）**，切片 14 把 `test_syntax` 收到 1 块后为 **约 227（193F/34E）**，切片 15
清掉 `test_source_encoding`（34F/12E）、`test_utf8source`（1E），`test_compile` 再减 1F/1E、
`test_eof` 再减 2F 后为 **约 176（156F/20E）**；切片 16 再清掉 `test_named_expressions`（1F）与
`test_codeop`（1F/2E）后为 **约 172（154F/18E）**；切片 17 再清掉 `test_grammar`（15F/2E）与
`test_tstring`（14F）后为 **约 141（125F/16E）**；切片 18 再清掉 `test_type_comments`（14F）后为
**约 127（111F/16E）**；切片 19 让 `pass` 不生成 `NOP`、`-OO` 省略文档字符串后，`test_compile`
56F/2E→**48F/2E**，簇内合计 **约 119（103F/16E）**；`test_string_literals`、`test_patma`、
`test_source_encoding`、`test_utf8source`、`test_named_expressions`、`test_codeop`、
`test_future_stmt`、`test_grammar`、`test_tstring`、`test_type_comments` 已全绿，`test_syntax`
只剩模块 doctest（1），`test_eof` 只剩文件输入的空行续行位置（1）。余下最大一块仍是
`test_compile` 48F（布尔短路/行表/常量表/切片/import 等字节码与 `co_linetable` 细节，
`test_basics`/`test_nested` 依赖 `_testinternalcapi.new_instruction_sequence`）；`test_warnings`
6F 属运行时面，`test_positional_only_arg` 的 `test_annotations_constant_fold` 与
`test_univnewlines` 的 `test_seek` 分别属于字节码内联缓存与 io 定位，另计。

**门禁**：`:runtime:test :front-native314:test :embedding:test` 全绿（运行环境需避开
`~/.local/lib/python3.14/site-packages`；该路径不是 macOS 参考的用户 site 目录，存在时
`StdlibDistributionTest` 会把 jy3 与参考的路径列表比出差异）。

### 13.2 容器协议：拼接的反射面与子类构造（2026-11-29 续）

容器/迭代/序列协议的 16 套里，`test_userlist`／`test_tuple`／`test_list` 的失败块集中在两件事：
`list`/`tuple`/`str` 的 `+` 直接抛 `TypeError`，导致右侧的 `__radd__` 没有机会；以及子类构造时
clinic 的关键字规则没有照做。

| 切片 | 内容 | 验收 |
|---|---|---|
| 6 拼接的反射面、子类构造与 tuple 哈希文案 | `PyList`/`PyTuple`/`PyStr` 的 `+` 对异类型改为返回 `NotImplemented`（新增 `PyObject.concatenationName()`，只给这三种类型一个名字），最终由 `Slots.binary` 在两侧都拒绝后抛 `can only concatenate X (not "Y") to X`；新增 `Slots.reflected` 暴露“先子类反射、再普通反射”两步，`PyList.inplaceOp` 的 `+=` 先用它问反射，再退回 `extend`。`Classes.construct` 按 `list_init` 的 clinic 条件（接收者是 exact list 或类型自带 `__new__`）决定是否把关键字交给 `__init__`；`Classes.allocate` 对 `tuple` 子类按 `tuple_new` 的 clinic 条件（`__init__` 已不是 `object` 的）丢弃关键字。`PyTuple.hash` 捕获 JVM 的 `StackOverflowError`，改抛 `RecursionError: Stack overflow while hashing a tuple` | `[1] + UserList([2])`、`'a' + UserList(...)`、`(1,) + UserList(...)` 都返回 `UserList`，`l += UserList(...)` 也是 `UserList` 而 `l += (2, 3)` 仍就地把 `l` 扩展；`[1] + 2`／`[1] + ()`／`'a' + 2`／`(1,) + 2` 的文案与参考逐字相同；`class T(tuple): def __init__(self, arg, newarg=None)` 的 `T([1,2], newarg=3)` 与 `class L(list)` 写 `__new__` 的同型调用都成功；`hash` 50 万层嵌套 tuple 抛含 “while hashing a tuple” 的 `RecursionError`。`test_userlist` 由 2F/5E 降到 1F，`test_tuple` 由 6F/1E 降到 5F（余下全是 `gc.is_tracked`／`check_free_after_iterating` 的引用计数硬墙），`test_list` 由 2E/1F 降到 1E/1F（余下是 `sys.getsizeof` 与同一条硬墙） |
| 7 字典的合并顺序、单次哈希与位置化迭代器 | `PyDict.merge` 只对 exact `dict` 或未覆写 `__iter__` 的来源走快表，`OrderedDict`/自定义视图改按 `keys()` 读取；`setdefault` 走 `computeIfAbsent`（`boolean[]` 标记插入）只哈希一次；update 序列元素失败时给异常追加 `Cannot convert dictionary update sequence element #N to a sequence` 的 note。`PyDict` 新增 `slots`（`dk_nentries`：新键追加、删除留 null 墓碑、`clear` 重置）与身份索引的 `positions`；`HashIterators` 的六个 dict cursor 改读槽位（`at`=`di_pos`、`left`=`di->len`），大小守卫后按方向扫描墓碑，活槽而 `left==0` 抛 `dictionary keys changed during iteration`，越界则静默结束；集合 cursor 仍走快照 | `dict(OrderedDict(...))` 与覆写 `__iter__` 的子类按迭代顺序合并；`test_setdefault_atomic`/`test_setitem_atomic_at_resize` 的 `hash_count` 仍为 1；`for k in d: del d[k]; d[k]=0` 抛 `RuntimeError`；`reversed(d)` 在 `clear` 后停止为 `[]`，重建同尺寸表后抛含 “keys changed” 的 `RuntimeError`。`test_dict` 由 9F/6E 降到 2F/4E（余 `sys.getsizeof` 三例、C API 一例、引用计数/`__del__` 两例） |
| 8 相等性恒等快路、长度提示与 itertools 语义 | `Slots.compareTrue`、`Sequences.compare`、`PyTuple.eq` 按 `PyObject_RichCompareBool` 先答引用恒等；`Slots.lengthHint` 把 `__length_hint__` 的 `NotImplemented` 当作无估计、吞掉它的 `TypeError` 回落默认值，`bytearray.extend` 先问长度提示；生成器类型补 `__iter__`；`deque` 迭代器变动后 hint 为 0；字典视图 `repr` 按 `Py_ReprEnter` 防递归；`range.__contains__/count/index` 只对 exact `int` 走算术。itertools：`count` 收 `start`/`step` 关键字并保留起始对象按数字协议相加，`repr` 显示下一项、仅整数 1 省略 step；`islice` 的 `None` step 当 1、先跳过再判 stop、越界夹回；`compress` 收关键字；`accumulate(initial=None)` 视为无初值；`repeat` 的 `repr` 显示剩余、负次数归零、无限时 `__length_hint__` 抛 `len() of unsized object` | `tuple`/`deque` 持有同一个 `NaN` 时相等；`list(BadLen())` 与 `b.extend(BadLen())` 都抛 `__len__` 的 `RuntimeError`，`NoneLengthHint` 按无估计处理；`C3(11) in range(10)` 由子类 `__eq__` 决定；`repr(d)` 含自身视图不递归；`count(10, 2.5)` 首项为 `10` 且 `repr` 显示下一项，`count(0,1.0)` 显示 step；`islice(it,3,3)` 消耗三个、`islice(count(),1,10,maxsize)` 只取一个。`test_range`/`test_dictviews`/`test_shelve`/`test_contains`/`test_iterlen`/`test_userlist` 转 OK，`test_itertools` 10F/46E→8F/39E |
| 9 match 隐藏局部名、`__abc_tpflags__` 与弃用警告 | `Frame.localValues()` 与 `PyFrameLocals` 的 `bound()`/`snapshotKeys()` 跳过编译器隐藏的 `.native_*` 快局部；类创建读取类体 `__abc_tpflags__`，把 CPython 的 `1<<5`/`1<<6` 映射为本运行时的 `SEQUENCE`/`MAPPING`，`array.array` 与 `memoryview` 补 `SEQUENCE`；`~bool` 在运算符与 `bool.__invert__` 上发 `DeprecationWarning`，`Numbers.asIndex` 对 `__index__` 返回 `int` 严格子类发弃用警告 | `locals()` 不再出现 `.native_cap.x`；`class S(collections.abc.Sequence)` 与 `array.array`/`memoryview` 可被 `case [...]` 匹配；`with assertWarns(DeprecationWarning): ~True`；`operator.index(BadInt())` 返回 `1` 并警告。`test_patma` 58F/5E→46F/0E，`test_bool`/`test_index` 转 OK |

### 13.3 M6-n 收口（2026-11-29，23 片）

| 切片 | 内容 | 验收 |
|---|---|---|
| 20 `int.__hash__`、`defaultdict` 复制、`groupby`/`tee` | `int.__hash__` 改走 `PyHash.intHash`；`defaultdict` 补 `copy`/`__copy__`/`__or__`/`__ror__`；`GroupBy`/`Grouper` 按 `groupby_next`/`_grouper_next` 重写（初值 null、先算键再落字段、局部快照）；`_grouper`/`_tee`/`_tee_dataobject` 导出且 `_tee` 可调用、`__copy__` 走 `TEE_BOOK`、`_tee` 可弱引用 | `test_itertools` 8F/39E→7F/36E |
| 21 12 个游标类型开放派生 | `canDeriveFrom` 放开 `repeat`/`zip`/`filter`/`filterfalse`/`chain`/`map`/`starmap`/`islice`/`takewhile`/`dropwhile`/`cycle`/`compress`；`Itertools.Cursor` 带按需字典并走 `SubclassValue`；创建函数接 `PyType kind` 并用 `typed`/`reassignedTo` 改写类型；九个 `itertools` 类型补 `__new__`（`CursorNew`），`zip`/`map`/`filter` 的 `__new__` 改传子类；位置专用创建函数在子类写 `__init__` 时把关键字交给初始化器，`object.__init__` 对这 12 类不再拒绝已消费参数 | `test_itertools` 7F/36E→**7F/4E**（32 个派生 error 清零，余为 `sys.getsizeof`、结果元组复用、弱引用释放等具名偏差） |
| 22 `warn_explicit` 源行与 `__main__` 例外 | `sourceLine` 只吞 `get_source` 的 `ImportError`；`blessMyLoader` 补 `__spec__ is None and __name__ == '__main__'` 早退与非字典入参的 `None` | `test_warnings` 6F→3F |
| 23 两处真挂起 | `PyStr` 构造时记 `unitsAreCodePoints`（无代理对），`charIndex`/`between` 走 O(1) 快路，`_parseparam` 不再 O(n²)；`Fds.read` 消费后 `notifyAll`，解除一次写 >64 KiB 时的管道死锁 | `test_email` 1809 例 14.5s（原 >900s 挂起）、`test_xpickle` 928 例 88s（原挂起） |

**收口结论（2026-11-29）**：三个单点的收敛数为 `test_peepholer` 6554→221 blocks、
datetime `ZoneInfoTest`+`IranTest` 1452→2 examples、`test_inspect` 491→101 blocks。
编译期诊断/警告 20 套里 14 套全绿，余 5 套为具名墙（`test_compile` 的 bytecode/`co_linetable`、
`test_syntax` 的 PEG 文案、`test_positional_only_arg` 的内联缓存、`test_eof` 的文件 tokenizer、
`test_univnewlines` 的 io 定位）加 `test_warnings` 的 3 条终结/`tracemalloc`。容器 16 套里
7 套全绿，其余余项均为具名偏差（`sys.getsizeof`、gc 跟踪、`__del__` 确定性、ZoneInfo 历史、
`strftime` 等）。`test_email`／`test_xpickle` 的执行级余量单独立批为 **M6-o**，见 §14。

## 14. M6-o：test_email / test_xpickle 余量（单独立批，2026-11-29）

M6-n 切片 23 让这两套从"挂起"变为"可执行"，余量单独成批，本轮不做。

| 套件 | 实测（2026-11-29） | 余量性质 |
|---|---|---|
| `test_email` | 1809 例：**684F / 153E / 1S**，14.5 s | email 包自身的构造器/策略/头解析细节（此前被 `_parseparam` 的 O(n²) 整体挡住，尚未按类别归簇） |
| `test_xpickle` | 928 例：**176E / 58S**，88 s | xpickle worker 协议与跨版本 pickle 兼容面（此前被管道写死锁整体挡住，尚未按类别归簇） |

下一步：先逐类归簇（先跑 `-v` 取每个 error 的 traceback 首行），再切分切片；未排期。
