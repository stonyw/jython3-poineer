# 硬墙与具名偏差总清单

> §1 是 `PLAN.md` §3.2.1 的原文（M6-a 汇总，12 条），编号与措辞未改；第 1 条按 M6-c 切片 3 的
> 最终处置改写。
> 每条三问：参考怎么做／我方为什么做不到／影响哪些用例。

## 1. 硬墙 12 条（§3.2.1 原文）

### 3.2.1 硬墙总清单（M6-a 汇总）

> 每条三问：参考怎么做／我方为什么做不到／影响哪些用例。以后问「为什么这个用例不绿」，答案应在这张表里。

1. **引用计数与 `sys.getrefcount`／`gettotalrefcount`**——参考：每个对象头有 `ob_refcnt`，`Py_INCREF`／`DECREF` 在多处 +1／−1，debug build 的 `gettotalrefcount` 再加一层统计；测试据此断言「此刻有几个人持有它」。我方：JVM 托管内存，对象没有计数字段，GC 也不承诺何时回收，对普通对象没有真实计数可答。**最终处置（M6-c 切片 3，2026-11-23）**：`sys.getrefcount` 只在运行时确实活到进程结束的对象上作答——`None`、`True`、`False`、`Ellipsis`、`NotImplemented`、`-5..256` 缓存整数、已 intern 的字符串——返回 3.14 对 immortal 对象给出的哨兵 `3 << 30`（参考自己也不把它当计数；3.12 起这些对象即 immortal，故 `test_bug_xmltoolkit63` 在参考上本来就恒真）；其余对象以 `NotImplementedError` 明确拒绝，消息点明 JVM 没有引用计数，不给任何编造的计数。`gettotalrefcount` 仍缺席。影响：`test_xml_etree`／`test_xml_etree_c` 的 `test_bug_xmltoolkit63` 与 `test_builtin.ImmortalTests`（3 例）已转 ok；仍如实留 err 的是需要真实计数的用例——`test_memoryview` 的引用计数断言、`test_generators.FinalizationTest.test_refcycle`、`test_types.UnionTests.test_or_type_operator_reference_cycle`、`test_pyexpat` 的引用计数检查；`test_sys.test_refcount` 本体（无参 TypeError + `None` 稳定）已可满足，但该模块因其它缺失项无法导入。
2. **`__del__` 的确定性终结**——参考：`ob_refcnt` 归零立即走 `tp_finalize`（GC 收环时也调），因此「对象在这个赋值之后、下一个语句之前消失」是可观察的。我方：没有归零时点，Java 的 `finalize`／`Cleaner` 既不合语义也不承诺时机，不伪造。影响：`test_class` 1 fail、`test_descr` 的 `test_delete_hook`／`test_remove_subclass`／`test_slots`／`test_subtype_resurrection`、`test_generators` 的 4 fail＋2 err、`test_exceptions.test_unraisable`（`__del__` 站点不运行，故 `unraisable` 钩子永远看不到东西）、`test_builtin.ShutdownTest.test_cleanup`；`test_sys_settrace` 的 `test_13_genexp`（5 个 trace 类，临时生成器靠归零立即 `close()`）与 `TestEdgeCases.test_reentrancy`（`__del__` 里跑 `settrace`）；`test_asyncio` 的 `test_futures2.test_task_exc_handler_correct_context`（C／纯 Python 各一）、`test_futures.test_future_exception_never_retrieved`（含 `_debug`）与 `test_tasks.test_log_destroyed_pending_task`（见 §3.2）；`test_context.test_reset_with_reentrant_finalizer`（`reset` 丢掉 token 持有的对象，参考在同语句内归零触发 `__del__` 再 `set`，JVM 不承诺该时点）。
3. **`getsizeof`**——参考：`sys.getsizeof(x)` 返回 `tp_basicsize` 加变长部分与 GC 头，数值由对象头布局决定。我方：`__basicsize__` 是内联常量（切片 31），没有真实对象头，给不出同值；`sys.getsizeof` 因此缺席。影响：`test_descr` 的 `test_special_method_lookup`、`SharedKeyTests.test_subclasses`（2 err）。
4. **`gettrace`／`settrace`**——参考：解释器逐行／逐调用／逐返回触发 Python 层钩子，`f_trace` 与 `f_trace_lines` 控制粒度，`sys.gettrace()` 交出当前钩子。我方：执行体是 Java 指令循环，没有等价钩子面，`sys.gettrace()` 恒 `None`；用 JVM 的 `Monitoring` 造假不可接受（那是另一套事件模型）。影响：`test_builtin` 早期 14 条 doctest 噪声（全部落在 `doctest.py:1552` 的 `sys.gettrace()`）与 `test_generators` 早期 9 条；七判据里这些条目已被其他断点先挡下，故终值表不再单列，但任何用 `settrace` 观察帧生命周期的用例都不可能通过。
5. **`fork`／`exec`／`posix_spawn` 与 `subprocess` 的 spawn 路径**——参考：`fork(2)` 复制地址空间、`exec(2)` 换映像、`posix_spawn(3)` 一步起子进程，`os.fork` 在子侧返回 0。我方：一个 JVM 进程只有一个地址空间，无法复制出第二个；`subprocess` 因此走 `ProcessBuilder` 另起 JVM（`close_fds`／`pass_fds`／信号处置无对应可做之事，`fcntl` 缺失使 `_USE_POSIX_SPAWN` 恒 False，pid 是 Java 进程的 pid）。影响：`test_os` 里 `fork`／`exec`／`posix_spawn`／`spawn*` 与 `subprocess` 的子进程用例、`_posixsubprocess` 的 4／7；这类用例在 M5 里列为明确不做，理由即本条。
6. **`chmod` 的 SUID／SGID／sticky**——参考：`chmod(2)` 能设 `0o4000`／`0o2000`／`0o1000`，`stat` 读回也在。我方：`Files.setPosixFilePermissions` 只有 rwx 九位，三组特殊位无处安放，已在 `permissions(int)` 处丢弃并注释具名。影响：`test_os`／`test_stat` 里 chmod 特殊位与 `S_ISUID` 一类断言。
7. **`st_blksize`／`st_blocks`／`st_gen`**——参考：由 `stat(2)` 填。我方：`BasicFileAttributes` 无对应字段，`os.stat_result` 的 `n_unnamed_fields` 因此 3 vs 0（语料只打印 `n_sequence_fields`）。影响：`test_stat` 与 `test_os` 中读这些字段的用例。（`os.symlink`／`readlink` 已落地，原记「symlink 仍缺」已作废，见 §3.13。）
8. **`zlib` 的 windowBits**——参考：`compressobj(wbits=9..15)` 与 `zlib.decompress(wbits=…)` 由系统 zlib 支持 8–15／−15…／25–31 全套窗口。我方：JVM 的 `java.util.zip.Deflater`／`Inflater` 不暴露 windowBits，只按 15 位窗口压缩，故 `wbits` 9–14／25–30 只保证可解压、压缩字节与参考不同；`Z_RLE`／`Z_FIXED` 抛 `NotImplementedError`。影响：`test_zlib` 的窗口位与策略用例、`test_zipfile`／`test_gzip` 里依赖精确压缩字节的少数断言。
9. **`_md5.md5` 一类的独立 PyType——已实现（M6-c 切片 2，2026-11-22）**——参考：`_md5`／`_sha1`／`_sha2`／`_sha3`／`_blake2` 各自导出本族构造器类型（`_md5.md5`、`_sha2.SHA256Type`、`_sha3.shake_128`…），`repr` 与参数错误前缀各自带类型名。我方：这些类型已逐一带名建立（`filedUnder` 到参考的模块与名字），实例的 `type()`、`__module__`、`repr`、arity 前缀、`_md5.MD5Type`／`_sha1.SHA1Type`／`_sha2.SHA*Type` 别名均与参考一致；`_sha3` 六个类型同时是构造器，并带 `_rate_bits`／`_capacity_bits`／`_suffix`；`_blake2.blake2b/blake2s` 的 `SALT_SIZE`／`PERSON_SIZE`／`MAX_DIGEST_SIZE`／`MAX_KEY_SIZE` 与 `string=` 别名、`leaf_size`／`node_offset` 越界报错也已对齐；`_hashlib._constructors` 为 mappingproxy。16 个算法的差分探针（构造器身份、实例类型、摘要、repr、arity、clinic 报错顺序）在 jy3 与 3.14.10 下仅余 3 处差异，均已具名：① 类型对象的 `__doc__` 不是 str（参考有文档）；② `_sha2.sha512_224/256` 与 `SHA512_224Type`／`SHA512_256Type` 是我方超集（参考 3.14.10 不存在）；③ sha512_224 摘要行随之多出。影响：`test_hashlib` 的类型身份与 clinic 断言已转 ok；`test_hmac` 的 `<hmac.HMAC object at …>` repr 属 HMAC 自身缺口，非本条。
10. **asyncgen hooks 在 `gc.collect()` 安全点兑现**——参考：`firstiter` 在 hooks 首次初始化时调用（`asend`／`athrow`／`aclose` 入口），`finalizer` 在对象被回收时调用，并把活的生成器对象交回。我方：`firstiter` 的调用点、finalizer 的捕获时机（先记 finalizer 再调 `firstiter`）与参考一致；`finalizer` 在 `gc.collect()` 请求的收集之后兑现——`System.gc()` 后扫死亡弱引用，与 weakref 回调同一安全点。JVM 不能把已回收对象交回，故钩子收到的是同一 frame engine 上的**新包装对象**（同一身体、同一帧、不同 identity）；没有 finalizer 的未完成身体在死亡时由运行时直接 close，`finally` 照常执行。影响：`test_asyncio` 的 asyncgen 终结两例（`test_asyncgen_finalization_by_gc` 与线程池变体）由 fail 转 ok；`_asyncgens` 里旧对象的弱引用已死，`discard` 的 identity 不匹配无观察效果；若钩子把收到的对象与外部保存的对象做 `is` 比较会不同。GC 时机仍只在显式 `gc.collect()` 兑现，没有参考那样的自动触发。
11. **没有 `_asyncio` 加速面**——参考：`asyncio` 是纯 Python 主体 + 可选 C 加速（`_CTask`／`_CFuture`）。我方：不实现 `_asyncio` 对象，`asyncio/futures.py` 与 `asyncio/tasks.py` 的 `try: import _asyncio` 落到 `_PyFuture`／`_PyTask` 纯 Python 路径；`test_asyncio` 的 C 层用例因 `hasattr(tasks, '_CTask')` 为假自动 skip。该加速面自 2026-11-22 起从 M6-c 摘出，单列为 **M6-e**。影响：`test_asyncio` 的 C 层用例（skip），以及 `sys.is_finalizing` 一类周边名。**后续处置（M6-e，2026-11-25）**：`_asyncio` 已注册，C 层用例解锁；本条按下述第 3 节收口，仅余一条具名偏差。
12. **C 扩展模块面**（兜底条）——参考以 C 实现、我方尚未实现或只有纯 Python 近似的模块：`_ssl`／`_sqlite3`／`_csv`／`_symtable`／`_statistics`／`_elementtree`／`_queue`／`_datetime` 的 C-API 胶囊、子解释器。它们不是「做不到」，而是「还没做」，故列表见 §3.3；本条只把已被测试直接撞到的两处记在终值表里：`test_types` 的 2 err 与 `test_builtin` 之外的 C 面断言。

## 2. 第 12 条的后续变化（2026-11-17 补记，不改原文）

> 第 1 条原文是 M6-a 收口（2026-11-15）时的快照。之后 M5 历史切片继续推进，下列项已落地，
> 读第 12 条时以本表为准：

| 项 | 结论 | 落地 |
|---|---|---|
| `_csv` | 已实现 | 切片 37 |
| `_ssl` | 已实现（基础面） | 切片 47 |
| `_sqlite3` | **不做**；改走 `zxJDBC`（JDBC 上的 DB-API 2.0） | 切片 65–67，盘点见 `docs/sqlite3-inventory.md`；切片 9 修好 `-cp` 的驱动加载 |
| `_symtable` | 已实现 | 切片 72 |
| `_statistics` | 已实现 | 切片 74 |
| `termios`／`pty` | 已实现（平台相关项） | 切片 71 |
| `_elementtree` | 仍未做 | — |
| `_queue` | 仍未做 | — |
| `_datetime` 的 C-API 胶囊 | 仍未做 | — |
| 子解释器 | 明确不做 | — |

因此 M6-b 只承接仍空的 `_elementtree`、`_queue`、`_datetime` 胶囊三项（见
[extension-batches.md](extension-batches.md) §3）。

## 3. M6-e 之后的具名偏差（2026-11-25）

> `_asyncio` 注册后，C 门控类里与纯 Python 路径不同源的用例逐条记在这里。

### 3.1 `test_asyncio.test_tasks.CTask_CFuture_Tests.test_task_created_during_thread_state_clear`

- **参考怎么做**：用例在一个 `_thread.start_joinable_thread` 线程的线程态里放一个 `contextvars`
  值，该值对象的 `__del__` 会 `loop.create_task(...)`。线程退出时 `PyThreadState_Clear()` 清理线程
  的 context，引用计数归零触发 `__del__`，于是任务被创建；用例随后断言 `task is not None`，并把
  它跑完。
- **我方为什么做不到**：JVM 没有 `PyThreadState_Clear` 这一清理点，线程结束也不保证运行
  `__del__` 一类终结器（硬墙第 2 条），因此 `task` 恒为 `None`，`assertIsNotNone(task)` 失败。
  这不是 `_asyncio` 的组装缺陷，也就不能靠改实现绕开。
- **影响哪些用例**：仅 `CTask_CFuture_Tests.test_task_created_during_thread_state_clear` 一例
  （`test_tasks` 注册后 25F 中的这一条）。该用例只定义在 C Task 组合类上，纯 Python 路径
  （`PyTask_*` 类）不定义它，故不是同类复制，也不构成新种类。

### 3.2 `test_asyncio.test_futures2.{CFutureTests,PyFutureTests}.test_task_exc_handler_correct_context`

- **参考怎么做**：任务体先把 `contextvars` 的值设为 `'bar'` 再 `1/0`，且任务对象不被任何人
  持有。引用计数在事件循环释放调度句柄时归零，`tp_finalize`（`FutureObj_finalize`／
  `TaskObj_finalize`）立即以 `"Task exception was never retrieved"` 调用
  `loop.call_exception_handler`，处理器里 `name.get() == 'bar'`；用例随后
  `await asyncio.sleep(0)` 断言处理器已被调用。
- **我方为什么做不到**：该消息的发出点就是对象销毁，亦即硬墙第 2 条——JVM 没有引用计数归零的
  时点，也没有承诺时机的终结器，`__del__` 站点整体不运行（见 `Unraisable` 的注释）。实测：同一
  脚本在 CPython 下 `await sleep(0)` 后处理器已调用 2 次（C、Py 各一）；在 jy3 下一次都没有，
  再显式 `gc.collect()` 仍为 0。若改成「任务完成时就记日志」会与参考相反——参考在异常稍后被
  `result()`／`exception()` 取走时不记日志。
- **影响哪些用例**：`CFutureTests` 与 `PyFutureTests` 各一条（`test_futures2` 剩余 2F），两条
  同根因、C 与纯 Python 实现同样失败，故不是 `_asyncio` 组装缺陷。同一堵墙还解释了两个模块外的
  红项：`test_futures` 的 `test_future_exception_never_retrieved`（含 `_debug` 变体）与
  `test_tasks` 的 `test_log_destroyed_pending_task`（「Task was destroyed but it is pending!」），
  它们在两种实现上成对失败。
- **后续（2026-12-06）**：`PLAN.md` §13 的 backlog 实验 D1（Jython2-style `FinalizeTrigger`）
  会尝试在 `gc.collect()` 内做一次带超时的 best-effort 等待；它不改变本条结论，转不动的用例
  继续按具名偏差记账。

### 3.3 `test_asyncio.test_events` 整模块跑不完的三处阻断

datagram `recvfrom` 的双次 `receive`（NPE 根因）已在 2026-11-25 修掉，`TestCGetEventLoop` 4 例
（3 ok / 1 skip）现可单独量出。整模块仍会在下列三处停下，均非本项引入：

- **`SelectEventLoopTests.test_ssl_connect_accepted_socket`**——参考让 asyncio 的 SSL 传输走
  `SSLContext.wrap_bio`（memory-BIO 的 `SSLObject`）；本运行时的 `_ssl` 只接了 JSSE 的 socket
  路径，`wrap_bio` 明确抛 `NotImplementedError`。于是该用例快速 error 而不是挂住（修前它在
  UNIX 域通道上还会杀死事件循环线程）。影响：`test_events` 及一切经 `_make_ssl_transport` 的用例。
- **`SelectEventLoopTests.test_subprocess_close_client_stream`**——`jstack` 实测主线程停在
  `SelectModule.waitOnce` ← `SelectModule.select`，子进程 `jy3 …/echo3.py` 存活等待 stdin；
  即 asyncio 子进程的管道没有接进本运行时的 selector，事件循环永远等不到可读事件。根因与硬墙第
  5 条同源（JVM 无 `fork`，子进程经 `ProcessBuilder` 另起 JVM，管道是 JVM 流而非内核 fd）。
  影响：`test_events` 及 `test_asyncio` 里依赖 `loop.subprocess_exec` 管道事件的那批用例。
- **`test_create_datagram_endpoint`／`_ipv6`**——`socket.getnameinfo` 尚未实现，用例在
  `socket.getnameinfo(…)` 处 `AttributeError`。影响：这两例；`getnameinfo` 落地后自然转绿。

以上三条使整模块级 ran/ok/fail/err/skip 无法给出；分项判据按上面的类／单例测量。

### 3.4 `test_hashlib` 余下的 5 error / 1 failure 与多出的 4 个 skip

`_scproxy` 补齐后，8 个上游向量用例的下载失败消失；`test_hashlib` 实测 **90 例 / 78 ok / 1F / 5E /
6S**（参考同机 90 例 / 88 ok / 0F / 0E / 2S）。余项全部具名：

- 2 个向量用例（`test_blake2b_vectors`／`test_blake2s_vectors`）与 2 个
  `test_case_blake2{b,s}_all_parameters`：`openssl_blake2{b,s}() got an unexpected keyword argument
  'key'/'digest_size'`——`_hashlib` 的 blake2 构造器是超集外壳，未接 `key`／`digest_size` 等参数面。
- 1 个 `test_digest_length_overflow`：SHAKE 的 `digest(-10)` 未做宽度检查，Java 侧
  `PyBytes_FromStringAndSize` 收到负数，抛 `SystemError: Negative size passed to
  PyBytes_FromStringAndSize`；参考报 `ValueError`。这是运行时的负长度检查缺口，不是测试口径问题。
- 1 个 failure `test_blake2_update_over_4gb`：4GB 以上输入的摘要与参考不符，属 blake2 后端的长度
  累加缺口。
- 多出的 4 个 skip（`KDFTests.test_scrypt` 与 `TestScrypt` 3 例）：要求 OpenSSL > 1.1。本运行时的
  `_ssl` 如实报告自己不是 OpenSSL（文件头已说明版本常量不给 OpenSSL 放假版本），因此这 4 例按参考
  的版本门 skip。另外 2 个 skip（`test_case_md5_huge`／`_uintmax`）与参考相同，是机器内存不足。

### 3.5 `method.__type_params__` 未回落 `__func__`（观察，已修 2026-11-26）

**参考怎么做**：`method_getattro` 在方法对象自身的属性表里找不到名字时，转去 `__func__` 上找，
因此 `E().m.__type_params__` 能读出被绑函数的类型参数。

**我方为什么做不到（当时）**：`PyBoundMethod.getAttr` 只答 `__self__`／`__name__`／`__doc__`／
`__qualname__` 等少数自有属性，未知属性直接 `AttributeError`，没有走 `__func__` 回落。

**处置**：`PyBoundMethod.getAttr` 的落空分支改为把问题交给被绑函数，与参考同一语义与同一句
`AttributeError`（`'function' object has no attribute ...`）；`__type_params__`、`__code__`、
`__globals__`、`__defaults__`、`__kwdefaults__`、`__dict__` 一并可读。内建方法（`list.append` 一类）
没有函数可回落，行为不变。`test_dis` 的导入因此越过 `Method.__code__` 一行，见 §3.16。

**影响哪些用例**：原探针的最后一行已转正；`test_dis` 的下一处阻断是 `co_linetable`（§3.16）。

### 3.6 `_pickle` 用参考纯 Python 引擎承载，缺 C 状态机的可观察面（2026-11-25）

**参考怎么做**：`_pickle` 是一个 C 状态机，`pickle.py` 在模块底部 `from _pickle import
Pickler, Unpickler, dump, dumps, load, loads` 把纯 Python 引擎整体换掉；`Pickler`/`Unpickler`
是堆类型（heap type），有 `bin`/`fast`/memo proxy 等 C 布局，`__sizeof__` 由 C 结构体大小给出，
且带 `__del__` 引用环清理。

**我方怎么做**：`_pickle` 是内建模块，但 `Pickler`/异常/函数/`Unpickler` 都转发到 `pickle.py`
自己的实现（同一个类对象，不写第二份引擎）。`Unpickler` 用一个小 facade 子类在 `load()` 边界
把纯引擎逃逸的错误重述成 C 的 `UnpicklingError`/`EOFError` 契约（短载荷读＝截断，opcode 边界
的一次字节读返回空＝干净 EOF）。

**结构上做不到的**：JVM 上没有 C 的 `PyObject` 结构体与 C 状态机，因此
`test_c_pickler_attributes`（`bin`/`fast`/memo proxy，3）、`test_c_unpickler_attributes`（1）、
`SizeofTests`（2）、`test_have_gc`/`test_immutable`（4）无法在不伪造 C 布局的前提下变绿；
单线程运行时也没有真正的并发 pickler/unpickler 竞态（`test_concurrent_*`、`test_issue18339`、
`test_unpickle_module_race`、`test_clear_unpickler_memo_reentrant`），引用环的确定性终结受
§3.2 约束（`test_*_reference_cycle` 16）。

**影响哪些用例**：`test_pickle` 余 39F / 2E（另 51S）；逐项计数见 `PLAN-progress.md`「M6-e
切片 4」。这些差额均已在 facade 层尽量收窄，未改断言、未造值。

### 3.7 `_decimal`（C libmpdec）在 JVM 上缺失（2026-11-25）

**参考怎么做**：`decimal.py` 能导入 `_decimal` 就整体用它（C/libmpdec），否则换成 `_pydecimal`。
`_decimal` 是 libmpdec 的绑定：不可变的 C 类型、`Context`/`SignalDict` 的 C 布局、严格的
positional-only 签名、`__sizeof__`，以及十进制规范的 sNaN、每运算 flags/traps 等。

**我方怎么做**：不提供 `_decimal`，`decimal` 走参考自带的 `_pydecimal`。`test_decimal` 为
584 ran / 383 ok / 0F / 0E / 201S，201 个 skip 都是 `requires_cdecimal` 标注的 C 变体类。

**结构上做不到的**：JVM 的 `java.math.BigDecimal` 只是任意精度数值，不覆盖十进制规范的
sNaN/每运算 flags/traps/`Context` 子类可观察面/C 只读类型/`__sizeof__`；忠实实现相当于移植
libmpdec，超出范围。实测把 `_decimal` 做成 `_pydecimal` 的别名后（793 ran / 757 ok / 18F / 10E /
8S），28 个新增红全是 C 特有断言（不可变类型、`__sizeof__`、`Decimal(9,"xyz")` 的 TypeError、
positional-only、`cannot create 'decimal._ContextManager' instances`、`flags.__setitem__` 的
KeyError 等），Python 类无法满足。安装假 `_decimal` 只会把中性 skip 变成红。

**影响哪些用例**：`test_decimal` 的 201 个 C 变体 skip；Py 变体 383 例全绿。详见
`PLAN-progress.md`「M6-e 切片 5」。

### 3.8 `bz2`／`lzma`：JDK 无原生编解码器，改由纯 Java 库承载（2026-11-25，原硬墙在 M6-e 切片 12 拆除）

**参考怎么做**：`bz2.py` 取 C `_bz2`（libbzip2），`lzma.py` 取 C `_lzma`（liblzma/xz）；两者
都是原生库绑定，纯 Python 没有可用替代。

**原先的结论（切片 6／7）**：JDK 的 `java.util.zip` 只有 DEFLATE/GZIP，本运行时零第三方依赖，
自研 bzip2/xz 编解码超出范围，故 `_bz2`／`_lzma` 不存在，`test_bz2`、`test_lzma` 在导入期整
模块 skip。

**本轮怎么做**：引入两处纯 Java 依赖（D10），按参考 3.14 的 C 模块面实现两个内建模块：

- `_bz2`（`Bz2Module`）：压缩走 commons-compress 的 `BZip2CompressorOutputStream`（levels
  1/5/9 的输出与参考逐字节一致，含空流 `BZh9\x17rE8P\x90...`）；解压是文件内自写的严格解码器
  （libbzip2 `decompress.c` 的转写）。选择自写解压的原因是参考要区分两类失败：数据在流中途结束
  是"短读"（`needs_input` 保持 True），位流损坏是 `OSError`；第三方流式解码器只给一个异常。
  `compress` 走流式增量（每次返回新增字节），与参考的"块未满不吐字节"一致。
- `_lzma`（`LzmaModule`）：XZ/ALONE/RAW 三容器走 xz-java（`SingleXZInputStream`、
  `LZMAInputStream`、`XZOutputStream`、`LZMAOutputStream`）；filter chain（DELTA/BCJ/LZMA1/
  LZMA2 组合）与 `_encode_filter_properties`／`_decode_filter_properties` 的字节布局按参考实测
  实现；`FORMAT_RAW` 的 LZMA2 chunk 头先自行校验属性字节（字段序实测为
  `control, usize_hi, usize_lo, csize_hi, csize_lo, props`），因为 xz-java 要到整块解码才报错。

**依赖（版本与许可实测自 POM）**：`org.tukaani:xz:1.10`（0BSD）；`org.apache.commons:commons-compress:1.28.0`
（Apache-2.0，传递 `commons-codec:1.19.0`、`commons-io:2.20.0`、`commons-lang3:3.18.0`，均
Apache-2.0）。两库都是纯 Java，无 JNI。

**实测（改后，参考为 3.14.10 对拍）**：

| 模块 | 参考 | jy3 现状 | 余项 |
|---|---|---|---|
| `test_bz2` | 102 例 OK（skip 1） | **101 ok / 1 skip / 0F / 0E** | 无 |
| `test_lzma` | 121 例 OK（skip 1） | **118 ok / 1 skip / 2F / 0E** | 见下 |

**剩余具名项（2 例，同一结构性原因）**：

1. `test_lzma.CompressorDecompressorTestCase.test_decompressor_chunks_maxsize` —— xz-java 的
   `LZMA2InputStream` 在交出第一个字节前要求整个 LZMA2 chunk 到齐。探针实测（`/tmp/probe/Probe8`）：
   992 字节的 chunk 给 498 字节输入 → 0 字节输出 + `EOFException`；给满 992 字节 → 1921 字节。
   liblzma 按符号增量解码，半个 `COMPRESSED_XZ`（528 字节）即可交出 100 字节，故参考能保持
   `needs_input=False`。这是库的缓冲粒度差异，不是模块表面能补的。
2. `test_lzma.CompressorDecompressorTestCase.test_decompressor_bad_input` 的两个 RAW 子例
   （`FORMAT_RAW` + XZ/ALONE 数据）—— 同一个"整 chunk 才解码"的行为把 liblzma 的
   `LZMA_DATA_ERROR` 藏住：参考在第 20 个输入字节就报 `Corrupt input data`，我方返回 `b''`
   （把半个 chunk 当"还要更多输入"）。该用例另两个子例（AUTO+RAW_1、XZ+ALONE）已按参考文案
   报 `LZMAError("Input format not supported by decoder")`。补齐需要自写 LZMA range decoder，
   超出模块面范围，停手具名。

**顺带修掉的两处 IO 层缺口（非 codec，affects `test_bz2`/`test_lzma` 的文件用例）**：

- `open(fd, 'rb')`／`open(fd, 'wb')` 指向真实文件时，`FileIO` 以前落在管道流分支
  （`seekable()` False、`tell()` 抛 `Illegal seek`）；现在走 `PyFileIO.forDescriptor`
  （`RandomAccessFile`，位置与描述符共享），与参考一致。
- `open(bytes_path, ...)` 的 `name` 以前被 `fsdecode` 成 str；现在保留调用方给的 bytes 对象
  （`PyFileIO.displayName`），文本包装层照旧转出。

两处改动的回归对照：`test_io` 675 例（526 ok/72F/57E/20S）与 `test_fileio` 100 例
（80 ok/13F/4E/3S）在改前改后**逐项相同**（stash 前后各跑一次计数）。

**门禁**：`./gradlew :runtime:test :embedding:test :front-native314:test` → BUILD SUCCESSFUL。

**影响哪些用例**：`test_bz2` 已无余项；`test_lzma` 余 2 例，如上具名。详见 `PLAN-progress.md`
「M6-e 切片 12」。

### 3.9 `cProfile`／`_lsprof` 没有帧事件源（2026-11-25）

**参考怎么做**：`cProfile.Profile` 继承 `_lsprof.Profiler`，只补 `print_stats`/`dump_stats`/
`create_stats`/`snapshot_stats`/`run`/`runctx`/`runcall`；`enable`/`disable`/`getstats` 与
`_pystart_callback`/`_pyreturn_callback`/`_ccall_callback`/`_creturn_callback` 都在 C 的
`_lsprof` 里。3.14 的 `_lsprof.c` 建在 **PEP 669 `sys.monitoring`** 上：`enable()` 以
`sys.monitoring.PROFILER_ID` 占用工具 id，`set_events(PY_START|PY_RETURN|CALL|C_RETURN)`，
回调按码对象累计 `callcount`/`reccallcount`/`inlinetime`/`totaltime`/`calls`，`getstats()` 交出
这些条目，`snapshot_stats()` 再摊成 pstats 的字典。参考实测 `test.test_cprofile` 27 例全绿
（`python3.14 -m unittest test.test_cprofile` → OK，1.8s）。

**我方为什么做不到**：本运行时没有帧事件源，这是 §1 第 4 条已登记的硬墙：`sys.settrace(f)`
直接抛 `NotImplementedError: tracing is not implemented by this runtime`（`PyRuntime.java:2708`）；
`sys.monitoring` 只有登记簿——`use_tool_id`/`get_tool`/`set_events`/`register_callback` 的读写与
拒绝都与参考一致，但**不投递任何事件**（`Monitoring.java` 类注释：frames 是 JVM frames，
instructions 是 Java instructions，没有事件可报）；`sys.setprofile(f)` 接受函数却永不调用
（实测 `max(1,2)` 期间 0 个事件、外部 timer 0 次调用）。执行体是 Java 指令循环，没有 CPython
的 call/return 指令边界可挂回调。

**实测（未提交的实验）**：临时路径放一个只做登记簿的 `_lsprof.py`（`Profiler` 的
`enable`/`disable` 走 `sys.monitoring.use_tool_id`/`free_tool_id`，`getstats()` 返回空列表，
四个 `_p*_callback` 空实现），`test.test_cprofile` 从「整模块导入失败」变为
**27 ran / 10 ok / 10F / 7E**。但 17 个非绿里最要命的是：`pstats.Stats(prof)` 在
`Lib/pstats.py:153-155` 因 `stats` 为空抛 `TypeError`，于是 `cProfile.run()` 与
`Profile.runcall()`＋`print_stats()` 这类最常规用法直接崩——模块可导入但不可用。10 个 ok 全是
登记簿形状（`sys.monitoring.get_tool` 的占用/释放、回调名存在性）。这与 §3.7 `_decimal` 同型：
装一个自称在 profiling 的空壳，比诚实的 `ModuleNotFoundError` 信号更差，故不安装。

**影响哪些用例**：`test_cprofile` 27 例（当前整模块导入失败）；`test_profile` 7 例
4 ok / 3F，三条红（`test_calling_conventions` 报 `profile:0(max([0]))`、`test_cprofile` 的期望
输出、`test_output_file_when_changing_directory`）同源于「`sys.setprofile` 不投递 call/return
事件」——纯 Python 的 `profile.Profile` 同样无从计时，不是 `Lib/profile.py` 的偏差
（与参考 3.14 逐字节一致，且 3.14 已移除 `enable`/`disable`）。

**可达路径（供决策）**：在解释器循环里加帧事件后端（等同于兑现 §1 第 4 条的 `settrace`／PEP 669
面），再照 `_lsprof.c` 写 profiler。这是解释器级工程，不属于「扩展模块补齐」。

**后续（M6-e 切片 13，2026-11-25）：本条硬墙已拆除**。用户授权后在自有分派循环里补上事件源：
`Tracing` 持 trace/profile 钩子与重入闸门，`Interpreter` 在帧进/出、每条指令执行后（行号变化时）
与三类 call 指令处投递；`MONITORING` 的回调补上 code 首参，`_lsprof` 按 `_lsprof.c` 同构认领
`PROFILER_ID=2`（名字 `"cProfile"`）。实测 `test_profile` 7 例 6 ok/1F、`test_cprofile` 27 例
24 ok/3F、`test_sys_setprofile` 29 例 27 ok/2F。剩余可观察差异按名登记（非结构性硬墙）：
`marshal` 不能写 code object（stats 键含假帧的 cmd 对象）、缺 `_multiprocessing`、`__del__` 与
生成器 close 的同步终结（§3.2 同源）；详见 `PLAN-progress.md`「M6-e 切片 13」。

**后续（trace 收口②，2026-11-26）：`f_lineno` 跳转面不再是缺口**。`StackModel`（参考
`mark_stacks` 的三位 kind 栈模型 + `marklines` + 参考实测的逐 opcode 栈效应）与 `FrameJump`
（事件门槛、整数/溢出/边界、地址选择、栈兼容、未绑定名 `RuntimeWarning` + None、弹栈与落点）
让 `frame.f_lineno = n` 与参考同解；`Tracing` 记「回调属于哪个事件」并支持行/`yield` 事件后的
改派。前端行表同时对齐参考：`try:` 的 `NOP`、处理器 `PUSH_EXC_INFO` 无行、`RESUME` 在
`co_firstlineno`、`while True`/`return`/`raise`/`break`/`continue` 之后语句无行。实测
`JumpTestCase` 99/99 全绿。仍非结构性的余项：行事件仍按「行号变化 + 同帧去重」而非 code location
（`f_trace_opcodes` 的 `'opcode'` 事件未投递），以及 `try` 正常路径与处理器尾巴的少量行归属近似，
详见 `PLAN-progress.md`「trace 收口②」。

**后续（trace 收口③，2026-11-26）：行事件改为按 code location 投递**。`Tracing.line` 不再
「行号变化 + 同帧去重」，改看「上一条**已执行**指令」：与参考 `_Py_call_instrumentation_line`
一致——同一行的连续行起始只发一次（`RESUME` 不插桩），回到单行体/`for` 回跳会再发；新增
`Tracing.opcode` 投递 `f_trace_opcodes` 的 `'opcode'`。前端同时把隐式 `return None` 按落空
路径就地生成（`tail`），并对齐 `try`/`try*`/`finally` 与类体末尾的行归属，使实际路径上的
code location 与参考一致。实测 `test_sys_settrace` 448 ran/**333 ok**/105F/0E/10S（上一切片
158 ok/280F），`JumpTestCase` 99/99、profile 三模块不回归。余项仍是**前端代码布局**与参考
不同（非事件规则）：`except*`、`return` 穿过 `finally` 的行、`with`/循环作尾语句、`if False`
常量折叠、`async for` 清理、生成器表达式代码对象、类体 line 面，按名归入
`PLAN-progress.md`「trace 收口③」。

**后续（trace 收口④，2026-11-26）：前端布局对齐**。`return` 穿过 `finally` 的末条返回落到
finally 体最后一行、穿过 `with` 落到 `with` 行；`break`/`continue` 先在本行 `NOP` 再清理，
其后 `POP_TOP`/回跳继承清理行；`try`/`try*` 接 `tail`，`except*` 的无剩余路径就地
`POP_TOP; POP_EXCEPT` 后返回（此前会落进 `reraise` 块，已在 `embedding` 的
`21_except_star.py` 以 `read past the bottom of the value stack` 具名修复），dispatch／
`reraise`／generic cleanup 整段无行；行事件抑制删掉多余的「上一指令也须是行起始」。实测
`test_sys_settrace` 448 ran/**383 ok**/55F/0E/10S（上一切片 333 ok/105F）。**仍非结构性**的
余项已取证：参考还在**回跳目标**上发行事件（多行 `for` 的 `FOR_ITER` 在 `dis` 里
`starts_line=False`，却在 `(7,38)` 发 `'line'`），我方 `startsLine` 只看线性前驱；其余为
循环尾 `return` 行、`if False:` 折叠、`async for` 清理与 `exception` 事件、genexp 代码对象、
类体按分支复制元数据、`except*` 嵌套，按名归入 `PLAN-progress.md`「trace 收口④」。

**再后续（trace 收口⑤，2026-11-26）：行事件位置与类体/循环尾**。`'line'` 可发位置补齐三类：
回跳目标（`FOR_ITER` 在行中段、单行循环落 `JUMP_BACKWARD` 自身）、`RESUME` 之后第一条指令、
异常表目标（`with` 的 `PUSH_EXC_INFO` 带 `with` 行）；类体无注解时按分支复制元数据与隐式返回；
装饰器应用与类体 docstring 各用自身行；处理器 reraise/cleanup 区真正无行；循环作尾语句接
`tail`；`>30` 元素元组显示改 `BUILD_LIST`+`LIST_APPEND`。实测 `test_sys_settrace` 448 ran/
**422 ok**/16F/0E/10S（13e 为 383 ok/55F）。剩余 16 fail 全部具名：生成器 `close()` 的
`exception` 事件与 finally 副本落点（`test_13_genexp`）、`async for` 两项、`__del__`
确定性终结（`TestEdgeCases.test_reentrancy`，即本文件 §1 第 2 条）。

**再后续（trace 收口⑥，2026-11-26）：生成器/协程恢复与 `SEND`**。`RESUME 0` 后的第一条指令
才算行起始、`RESUME n` 只报 `'call'`；`JUMP_BACKWARD_NO_INTERRUPT` 不发行事件；`SEND` 的两种
委派结束与注入到停驻帧的异常各补一次 `'exception'`；finally 尾 `RERAISE 0` 留在 finally 行，
帧经它退出时 `'return'` 事件带 finally 行。实测 `test_sys_settrace` 448 ran/**432 ok**/6F/0E/10S
（13f 为 422/16）。最后 6 项全部落到本文件 §1 第 2 条：`test_13_genexp`×5 靠临时生成器引用计数
归零立即 `close()`（显式 `close()` 的追踪面已与参考逐事件一致），`test_reentrancy` 靠
`__del__`。不改断言、不造值。

**后续（M6-e 切片 13h，2026-11-26）：`marshal` 的 `TYPE_CODE` 与 `profile` 落盘**。
`profile`／`cProfile` 的最后一个可修项不是事件源，而是 `Profile.dump_stats` 的
`marshal.dump`：`Profile.runctx` 拿到的是 code object（`main()` 用 `compile(...)`），
`simulate_call` 把它当 `co_name` 放进 stats 键，`TYPE_CODE` 半边缺失就 `ValueError:
unmarshallable object`。现按参考 `w_object` 的字段序写、由前端 `CodeMarshalFormat` 读：
每个值取自 code object 本身（新增 `PyCode.localKinds()` 答 `co_localspluskinds`），
读回由当前装上的前端建身体（与 `.pyc` 负载同一立场，不混读另一解释器的记录）。
实测 `test_profile` **7/7**、`test_cprofile` **25 ok/2F**（余 2 例为
`test_process_forkserver_pickle`／`test_process_spawn_pickle`，§1 第 5 条）；
`test_sys_setprofile` 27 ok/2F 不变（临时生成器 `close()` 与 `__del__`，§1 第 2 条）。
Stage A 的记录能被参考 `marshal.loads` 读回且各字段相等，字节数差只在 `FLAG_REF`
（参考按引用计数唯一性决定，§1 第 1 条）。同片修两处观测面：`UNPACK_SEQUENCE` 与 `*args`
展开不再把 `__iter__` 跑两次；带自由变量的生成器创建不再误报 `call`（首指令是
`COPY_FREE_VARS`，参考同样如此）。

### 3.10 `sqlite3` 仍不做，zxJDBC 的 `-cp` 路线已兑现（2026-11-25）

**偏差本身不变**：`sqlite3`／`_sqlite3` 是 C 绑定 libsqlite3，本运行时不做（§2 表第 3 行，切片
66 决定），DB-API 需求走 `zxJDBC`。`test_sqlite3` 在收集期整包 skip（`test_sqlite3/__init__.py:4`
的 `_sqlite3` 检查），514 例不可达；参考 3.14 为 514 例 OK（skip 6）。

**本轮补的是替代路线的缺口（不是硬墙）**：`jy3 -cp sqlite-jdbc.jar` 连接 `jdbc:sqlite::memory:`
原先仍报 `no usable driver was found`——`-cp` 只进了 javainterop 的 `PackageIndex.extraLoader`，
`ZxJdbcModule` 用自己的 loader 找驱动；而 `DriverManager.getConnection` 还按调用方 loader 过滤驱动。
现由 `PackageIndex.classLoader()`／`JavaInterop.classLoader()` 暴露该 loader，`jy3.start` 设为线程
context loader，`ZxJdbcModule` 经 context loader 取驱动并直接 `Driver.connect`，失败才落回
`DriverManager`。实测同一脚本 8 行断言全过（改前失败），无驱动时文案不变。细节见
`docs/sqlite3-inventory.md` §7 与 `PLAN-progress.md`「M6-e 切片 9」。

### 3.11 `test_asyncio.test_tasks` 的余项（2026-11-26 复核）

`test_tasks` 实测 **1110 ran / 1076 ok / 25F / 8E / 1S**。25F+8E 只是 5 个不同用例，按 8 个
Task/Future 组合类复制（`test_task_created_during_thread_state_clear` 只定义在 C Task 组合类，
1 例），逐条归到已具名硬墙：

| 用例 | 数量 | 表面 | 根因 |
|---|---|---|---|
| `test_log_destroyed_pending_task` | 8F | `mock_handler` 未被调用 | §3.2（`Task.__del__` 在归零时记日志） |
| `test_error_in_call_soon` | 8F | `assertTrue(m_log.error.called)` → `False is not true` | §3.2（半成品 Task 靠归零报 `Task was destroyed but it is pending`） |
| `test_shield_cancel_outer_exception_never_retrieved` | 8F | `Expected 'mock' to have been called once. Called 0 times.` | §3.2（gh-156321：`Future.__del__` 报 never retrieved） |
| `test_proper_refcounts` | 8E | `NotImplementedError: sys.getrefcount of a mortal object …` | §1 第 1 条 |
| `test_task_created_during_thread_state_clear` | 1F | `task` 恒 `None` | §3.1（`PyThreadState_Clear` 清理点） |

四条 8 组合类用例在 C 与纯 Python 两种实现上成对失败，故不是 `_asyncio` 组装缺陷；`test_proper_refcounts`
的 `sys.getrefcount` 拒绝文案见 §1 第 1 条。五条都不改断言、不造值，除非 JVM 出现归零时点与真实计数。

### 3.12 `compression.zstd` 仍缺 `_zstd`：JDK 无 codec，纯 Java 依赖待决策（2026-11-26 复核）

**参考怎么做**：3.14 的 `compression.zstd` 只是 `Lib/compression/zstd` 的纯 Python 外壳，全部编解码
在 C 模块 `_zstd`（libzstd 1.5.7）。`test_zstd` 与 `test_tarfile`／`test_shutil` 里的 zstd 用例都经
`test.support.import_zstd()` 门控。

**我方现状（实测）**：

- `import _zstd` → `ModuleNotFoundError`；`compression.zstd` 因 `__init__.py` 首行
  `from _zstd import …` 连模块都建不起来，`test_zstd` 在导入期失败、**0 例可收集**（参考 121 例）。
- 受影响的量：`test_tarfile` 768 ran / 624 ok / 8F / 1E / **135S**，其中 **101** 条 skip 的原文是
  `requires zstd`；`test_shutil` 另有 1 条。`compression.zstd` 的探针仍报
  `No module named '_zstd'`。

**为什么本轮没落地**：这不是「结构上做不到」，而是依赖决策，两种路线各有代价：

- JDK 21 的 `java.util.zip` 只有 DEFLATE/GZIP（`javap java.util.zip.ZstdCompressor` →
  `class not found`），没有可用的 zstd codec。
- `commons-compress` 有 zstd 流包装，但把编解码转给 `com.github.luben:zstd-jni`——JNI 依赖，
  jar 内 18 个平台原生库、7.4 MB，与 D10 记的「两库都无 JNI/原生代码」不是同一类依赖。
- 纯 Java 的 `io.airlift:aircompressor:0.27` 有 zstd 帧编解码（255 KB，无原生代码），可以按 D10
  的方式引入；但 `_zstd` 的面（流式 `compress(data, mode)`／`flush(mode)`、`max_length`、
  `eof`／`unused_data`／`needs_input`、`ZstdDict`、`CompressionParameter`／
  `DecompressionParameter`／`Strategy`、`get_frame_info`、`train_dict`／`finalize_dict`）是一个
  独立切片，不是同片可附带的小改动。

**结论（2026-11-28，M6-h 切片 3 已落地）**：按 D10 引入 `io.airlift:aircompressor:0.27`，
`_zstd` 已注册，`compression.zstd` 可导入，`test_zstd` 由 **0 例可收集 → 121 例**（12F/3E/3S），
`test_tarfile` 768 ran，`requires zstd` 的 skip 归零。aircompressor 只提供整帧 API，以下按真实缺陷
具名，不做假：

1. **字典条件编码不存在**：帧头一旦出现非零 dict id，aircompressor 直接抛
   `Custom dictionaries not supported`（实测），所以 `ZstdDict` 只作内容载体，帧的
   `dictionary_id` 恒 0，`test_get_frame_info` 的 dict 断言、字典不匹配、`test_invalid_dict`
   均不成立。
2. **没有 COVER 训练器**：`train_dict`／`finalize_dict` 改为按样本内容选取（内容是合法的
   zstd 字典头 + 数据，但压缩率与参考不同），`test_finalize_dict` 一类要求真实训练结果的用例不成立。
3. **block 粒度 flush 不可达**：`FLUSH_BLOCK` 只能按整帧输出，`test_compress_flushblock`／
   `test_write_empty_block` 等断言不成立；`CONTINUE` 起帧的帧按参考去掉 FCS，`FLUSH_FRAME`
   起帧保留实际大小。
4. **`len(ZstdDict)`**：builtin 类型未接 `__len__` 槽，`len()` 报 `object has no len()`。
5. **多线程参数**：无多线程后端，`nb_workers` 的 bounds 回 `(0,0)`，MT 用例转 skip。

**后续（P0 第 4 项，2026-11-26）：打包说明与 DB-API 2.0 差异**。§3.10 的路线不变
（`_sqlite3` 不做），补的是使用者要用的两份东西：`docs/sqlite3-inventory.md` §8 给出驱动坐标
（`org.xerial:sqlite-jdbc:3.54.1.0`）、两种放置方式（`-cp` 或 `<jy3>/lib/`）、JDBC URL 形式、
JDK 21 首次加载的原生访问提示，以及与 CPython `sqlite3` 的差异表（连接入口、异常映射、
事务默认值、日期时间/二进制类型、游标扩展面）。可运行示例
`tutorial/examples/sqlite_via_zxjdbc.py` 实测两态：无驱动打印「装哪个 jar、放哪、怎么跑」并以 0
退出；有驱动完成 create／executemany／迭代／`fetchall`／update+commit／`IntegrityError`／rollback，
`lastrowid=2`、`columns ['id','name','price']`。驱动**不默认捆绑**：它自带平台原生库，与 D10 的
纯 Java 底线不同，默认捆绑属另一个依赖决策。

### 3.13 `venv`、`from __future__ import annotations` 与审计事件源（2026-11-26 具名，2026-11-28 收口）

`jy3 -m ensurepip`／`jy3 -m pip` 已能引导与安装本地 wheel（`test_ensurepip` 32/32），逐条修复与实测见
`PLAN-progress.md`「P1 第 1 项」。本节三条缺口已由 M6-i 切片 1–3 补齐，余项如下（都不是可顺带补的实现缺口）：

- **`venv`**：启动脚本在 `$0` 目录查 `../pyvenv.cfg`，`executable =`（`home =` 兜底）给出安装根，
  于是 `APP_HOME` 供 `CLASSPATH`、四个前缀分别传 `jy3.prefix`／`jy3.base_prefix`／
  `jy3.executable`／`jy3.base_executable`；标准库按 `base_prefix` 定位，`sysconfig` 走 `venv` scheme。
  `os.symlink` 早已落地（§1 第 7 条曾记缺席，已作废），`--symlinks` 与复制两条路都实测。
  `test_venv` 42 例由 4F/16E/10S 收敛到 **1E/10S**。余项 `test_zippath_from_non_installed_posix`：
  它把 `sys.executable` 复制成一个只有自身与标准库的「非安装布局」解释器；本运行时的可执行体是
  启动脚本 + jar，单文件复制无法自举，按发行形态具名，不在脚本里硬编码构建路径来伪造。
- **`from __future__ import annotations`**：编译器读取 symtable 的 future 标志，注解经 `AnnotationText`
  （`ast_unparse.c` 的表达式面，`PR_TEST` 模式）转成源码文本；模块/类体发 `SETUP_ANNOTATIONS` 并直接
  写入 `__annotations__`，函数仍建 `__annotate__` 但返回字符串；`compile(src, flags=__future__.annotations.compiler_flag)`
  同解，`co_flags` 带 `CO_FUTURE_ANNOTATIONS`。参考 `test_future` 23 例 **22 ok**——余 1 例要求
  REPL 的 future 标志跨行继承（`barry_as_FLUFL`），属 REPL 的 future 状态而非注解面。
- **审计事件源**：`PyRuntime.raiseAuditEvent` 从 `builtins.open`（`rawmode` 按 `_io.open` 归一，
  `'rb'`→`'r'`）、`_io.FileIO`（调用方原文）、`os.open`（`(path, None, flags)`）与 `importModule`
  （`(name, None, sys.path, sys.meta_path, sys.path_hooks)`）抛出；钩子抛异常即拒绝操作。
  仍有两条具名：`test_audit` 的子进程一律带 `-X utf8`（该开关已实现并由启动配置接受，
  余项是各事件源自身的缺口），以及
  `SSLContext.load_dh_params` 由 `SslModule` 直接读文件、不经 Python 文件层，因此不抛 `open`——
  两者分别是 `-X` 与既有 `_ssl` 的缺口，不是事件机制本身。`chmod` 的 `follow_symlinks=False` 仍按
  `NotImplementedError` 明确拒绝（`Files.setPosixFilePermissions` 只能跟随链接）。

### 3.14 Windows 平台：只有一个 POSIX 后端，且未在任何 Windows 主机上实测（2026-11-26）

参考在 Windows 上走 `Modules/posixmodule.c` 的 `MS_WINDOWS` 分支与 `nt`／`msvcrt`／`winreg`，路径分隔
符、`os.name='nt'`、盘符与 `lib` 布局都不同。本运行时只有一份 `PosixModule`，且 `PyRuntime` 无条件把它
装成 `posix`（`PyRuntime.java` 第 405 行），所以 Windows 上 `os.name` 会是 `posix`；发行版目录仍是
`lib/python3.14`＋`bin/jy3`，stdlib 是 macOS 的拷贝（`_sysconfigdata__darwin_darwin`），`Fds` 依赖
POSIX fd 语义。`jy3.bat` 由 Gradle `startScripts` 生成，`sys.platform` 也已有 `win32` 分支，但这两点
只说明缺口不在「一个批处理」，不足以宣称支持。本轮在 macOS 主机制作，无法执行任何 Windows 用例，按
约定停手；要推进需先有 Windows CI 或主机，再补 `nt` 后端、布局与 `sysconfig` 的 Windows scheme。

### 3.15 推导式的 `global`／`nonlocal` 目标名（2026-11-26）

参考给每个内联推导式的目标在自己那个块里当快速局部，于是 `{g: None for g in range(10)}` 不碰外层
`global g`，而 `co_varnames` 里确实多出一个 `g`。

**已修（global／类体／模块）**：符号表把推导式并回外层块时，若外层只把目标当全局，就给该块记一条
`shadowTargets`；`Compiler.collectSymbols` 据此在 `co_varnames` 末尾留一个快速槽位，`loadName` 在
函数作用域也先看 `fastHidden`（原先只有模块/类体看），循环进出用这个槽位保存与恢复，全局原值不变。
`test_dictcomps` 的两个 `test_scope_isolation_from_global`、同一份代码的模块级与类体版本，在 jy3 与
3.14.10 下同解（`{g: None for g in range(3)}` 后 `g` 仍是原值）。

**未修（nonlocal）**：参考此处让同一个名字同时占 `co_varnames` 与 `co_freevars` 两格（localsplus
kinds 分别是 LOCAL 与 FREEVAR）；本运行时的 localsplus 按名字去重
（`NativeCode.buildLocalNames`），一格不能既是快速局部又是自由变量，`nonlocal` 目标因此仍按自由
变量读写。影响：`test_listcomps` 经 `compile()` 跑的 `test_in_class_scope_with_nonlocal` 一类执行级
用例（导入级台账看不到）；修法要把局部表从「按名字」改成「按槽位」，属运行时结构改动。

### 3.16 全量导入台账余下的红项（2026-11-26）

全量 433 个模块的导入结果见 [regrtest-ledger.md](regrtest-ledger.md)。除缺 C 模块与平台专属，
以下红项是本运行时自己的缺口，按性质分三类。

**本轮顺带修掉的 9 处**（导入级可见，明细见「P1 第 4 项」）：

| # | 症状 | 修法 |
|---|---|---|
| 1 | 推导式目标名在外层是 `global` 时 `no slot for 'g'` | 见 §3.15（符号表记 `shadowTargets`，编译器留槽位） |
| 2 | `except*` 处理器里嵌 `for`／`while`／`async for` 的 `break`／`continue` 被误判 SyntaxError | 三个循环编译时暂关 `inExceptStar`，处理器边界仍由内层 `try/except*` 重新置位 |
| 3 | 绑定方法没有 `__code__`／`__globals__` 一类 | `PyBoundMethod.getAttr` 落空转给 `__func__`，见 §3.5 |
| 4 | `'\N{RS}'` 报 unknown Unicode character name | 字面量解码改用运行时的 `UnicodeNames.codePointOf`（含 CPython 的别名表），不再直连 `Character.codePointOf` |
| 5 | `spec_from_file_location(..., pathlib.Path)` 报 `expected str, bytes or os.PathLike` | `Importlib.pathString` 先走 `Open.fspath`（`__fspath__` 与 bytes） |
| 6 | `sys.is_remote_debug_enabled` 缺失，`test_sys`／`test_audit`／`test_remote_pdb` 导入即 AttributeError | 补 `sys.is_remote_debug_enabled()` 恒 False（本运行时没有远端调试钩子，这是诚实的答案） |
| 7 | `f(*[] or [2])` 报 invalid syntax | `starred_expression`／`kwargs`／星号下标取完整 `expression`（赋值目标仍取 `bitwise_or`） |
| 8 | `case ():` 报 invalid syntax | 分组模式失败时回退到零元素序列模式 |
| 9 | `case {-0-0j: ...}` 报 invalid syntax | 映射键按 `literal_expr` 解析复数字面量 |

**结构性（本片不做，具名）**：

- **PEP 646 星号下标（已做实，余项具名）**：`tuple[*Ts]`、`(*tuple[int],)`、`Generic[*Ts]`、星号
  别名的迭代与 pickle 已按参考实现（P1 第 6 项），`test_annotationlib`／`test_typing`／
  `test_type_params`／`test_genericalias` 四个模块均可导入。余项都属既有面而非星号语法：
  `test_genericalias` 的 `test_subscriptable`／`test_weakref` 各 11 例要求 `re.Pattern`、
  `re.Match`、`weakref.ReferenceType`、`_contextvars.ContextVar`／`Token`、`generator`／
  `coroutine`／`async_generator`、`itertools.chain`、`posix.DirEntry` 可下标，这些 C 类型在本运行时
  还没有 `__class_getitem__`；`test_annotationlib` 余 76F／34E 是 `Format`／`ForwardRef`／求值器等
  annotationlib 自身的既有缺口。
- **PEP 695 泛型作用域内联推导式（已修，P1 第 7 项）**：类型参数作用域里写生成器/列表推导式曾让
  编译器找不到类型参数槽位，抛
  `java.lang.IllegalStateException: no slot for 'T' in C.__annotate__` 并终止进程。三处修正：
  带 `DEF_FREE_CLASS` 的名字即使本块按类字典/全局查找也进 `co_freevars`（参考
  `dictbytype(..., FREE, DEF_FREE_CLASS, ...)`）；类型参数块按注解作用域走
  `LOAD_FROM_DICT_OR_GLOBALS`；符号表未内联的推导式（`ste_can_see_class_scope`）编译成独立函数
  而不是内联。`test_type_params` 的五个 crash 全部转为通过。
- **编译器不变式不再漏 Java 异常（P1 第 7 项）**：`Scope.slot` 这类代码生成不变式失败时，
  编译边界把它译成 Python 的 `SystemError`（参考留给内部错误的类），解释器继续运行，程序可以
  `except` 或由 unittest 记为 error；不再以 Java 栈终止进程。
- **嵌套格式说明的二级嵌套字段**：`f'{v:{w:0}.{p:1}}'` 的词法在二级字段的说明段仍发 NUMBER 而非
  `FSTRING_MIDDLE`，解析器据此拒绝。挡住 `test_fstring`。
- **CPython 格式的 `co_linetable` 等 code 字段替换**：本运行时的 `co_code`／`co_linetable` 是原生
  格式（每 unit 16 字节），`code.replace(co_linetable=b'\\xf8')` 这类按 CPython 格式构造的替换无法
  接受。挡住 `test_dis`（第 228 行 `bug42562`）。
- **`sys.getsizeof`**：硬墙第 3 条，挡住 `test_sys_settrace` 的余项。（`test_marshal` 当前 33 块已在
  M6-r 尾部复核中改归因为普通 marshal 实现缺口，见 [failure-clusters.md](failure-clusters.md) §5。）
- **内建类型子类化（已收窄）**：`enumerate` 与 `functools.partial` 已可作基类（P1 第 5 项），
  `test_enumerate`、`test_functools` 因此可导入并分别跑到 105／325 例；`list`／`str` 等其余内建
  仍按 M3 切片 2 的具名偏差拒绝作基类，本项不做。
- **引用计数与 tuple 复用**：`test_enumerate` 的 `test_tuple_reuse`×7 与 `test_bug1229429` 依赖
  CPython 的 `sys.getrefcount` 与「tuple 释放后复用同一对象」的分配器行为；JVM 没有引用计数，
  也无法观测对象复用，属于结构性硬墙，不做。
- **`sys.int_info`**：本运行时的 `int` 是 `BigInteger`，没有「每 digit 30 bit／4 字节」的 C 布局，
  不编一个数字冒充；`default_max_str_digits` 一类真实字段可由 `Numbers.maxStrDigits` 提供，但缺
  structseq 面。挡住 `test_embed`、`test_long`。
- **`sys.thread_info`**：线程是 JVM 线程，不是 `pthread` + `semaphore` 的 C 组合，同样不冒充。
  挡住 `test_threadsignals`。

**环境／平台（非缺陷，不修）**：`test_subprocess`（macOS 上 `launchctl` 权限）、`test_syslog`
（无 syslog）、`test_startfile`（Windows）、`test_eintr` 一类信号时序，以及所有缺 C 扩展的模块
（`_ctypes`、`_tkinter`、`curses`、`_sqlite3`、`_zstd`、`_dbm`、`_gdbm`、`_testlimitedcapi`、
`_testmultiphase`、`_testcapi`、`_testinternalcapi`、`xxlimited`、`faulthandler`、`_tracemalloc`、
`_remote_debugging` 等），以及模块自己的 skip 条件（`test_free_threading` 的 GIL、`test_asdl_parser`
的「非安装版 Python」等）。

### 3.17 M2 互操作残差：切片、`@Exposed`、`__tojava__` 的剩余（2026-11-28）

M6-j 把 M2 的三条残差按「先补能直接观察到的面」收口，每片都留了明确边界：

- **数组切片**已按参考实现：`PySlice.indices(int)` 复用 `Slices` 的三段算术，`PyJavaObject`
  对数组的读切片复制同组件类型的新数组，写切片按 Java 数组定长语义报
  `TypeError: slice assignment is not supported on a Java array`（Jython 2.7 的 `PyArray` 同样
  拒绝切片赋值）。未做的是 `byte[]` 的切片视图：`JavaConvert.toPython(byte[])` 早已把整段
  `byte[]` 读成 `bytes`，切片也返回 `bytes`，因此 `bytes` 的切片语义由运行时自己的类型负责，
  不在这里另开一条。
- **`@Exposed`** 已实现 `@ExposedType(name)`、`@ExposedMethod(names)`、`@ExposedGet(name)`、
  `@ExposedSet(name)`、`@ExposedDelete(name)`、`@ExposedNew` 与 `@ExposedClassMethod(names)` 七件；
  `@ExposedGet/@ExposedSet` 可用于方法或字段（字段含私有时走 `trySetAccessible`），
  `@ExposedDelete` 接 `del obj.attr`。`@ExposedType` 把类切到「只认注解」的声明面：未标注的
  公开方法、静态方法、字段与嵌套类都不可见；标注成员用 `trySetAccessible` 打开包私有访问，
  但模块未 `opens` 时仍由 JVM 在调用点拒绝。`@ExposedNew` 取代公开构造器（`PyJavaType.call`
  优先它，`__new__` 也在继承的同名属性之前应答），`@ExposedClassMethod` 的静态方法以 `PyType`
  为首参，绑定到类上调用。未做：注解面上仍没有「多个 `@ExposedNew` 按 Java 重载规则择一」以外的
  额外构造语义（这与公开构造器的选择共用 `Overloads`，不是缺口）。
- **`__tojava__` 另一侧**对 Python 实例（`PyInstance`）生效，引用参数与**原始参数**都可到达：
  钩子参数是 `PyJavaType` 包裹的目标类，返回值再走同一转换表；返回值若自己也声明 `__tojava__`
  会继续被追问，步数以 `HOOK_STEPS=4` 为限，返回自身立即停止，因此环不会死循环。为避免
  `f(int)` 与 `f(str)` 变成同代价 tie，原始目标在 `distance` 里记 `HOOK_PRIMITIVE`（引用目标
  仍记 0），最近候选转换失败时 `Overloads` 会按代价重试其余候选——这使一个返回 `int` 的钩子在
  `f(str)` 先被选中并失败后仍能落到 `f(int)`。未做：把钩子接到 `PyJavaObject`/内建类型上——
  后者的转换表就是内建答案，无需钩子。

### 3.18 M6-k/M6-l 标准库失败图谱的剩余（2026-11-28）

- **io 子类构造**已按 `tp_new`/`tp_init` 分工修好：`StringIO`/`BytesIO` 的子类分配不再读参数，
  交给 `__init__`；`_io` 的 `readable/writable/seekable` 恢复为常量 False（关闭后也不抛），
  `isatty` 仍然先查 `closed`。
- **`test_zipfile` 已全绿**（388 例、3 skip）：`time.strptime` 委托 `_strptime`、`os.access`
  关键字、`_io` repr/关闭谓词、`BytesIO.seek` 相对负偏移与 `gethostbyname_ex` 之后，最后一例
  `test_write_filtered_python_package` 由 M6-l 切片 5 的嵌套 f-string tokenizer 修复转绿。
- **`test_ast` 余 19F/16E**（M6-m 切片 2 已收敛到 1F/3E）：本批已收掉常量折叠（`__debug__`、
  docstring、模式值、`%` 格式化）、`optimize`、`feature_version`、标识符驻留、非字符串关键字、
  构造器 `_field_types` 缺省/警告、ASDL `__doc__`/`__annotations__`、`source_segment` 的 CR
  行尾、`func_type` mode、`# type: ignore`、`frozenset`/元组常量与 `itertools` 关键字。余 4 例
  均为环境或 C 内部行为，不是解析逻辑缺口：
  - `test_issue31592`：参考 C tokenizer 对非 ASCII 标识符调用 Python 级
    `unicodedata.normalize` 并校验返回类型；本实现用 Java 侧标识符规则，不经过该钩子。
  - `test_ast_recursion_limit`：参考靠 C 递归栈在 50 万层后缀链上报 `RecursionError`；本实现
    后缀链为迭代解析，不触碰 Python 递归栈，因此不会在同样深度失败。
  - `test_stdlib_validates` 两例：用例用 `os.path.dirname(ast.__file__)` 定位 `Lib/test`，安装
    产物不含 `test` 包（只有源码树才有），属测试夹具路径。
- **`test_pickle` 余 27F/0E**：重入守卫（`_Pickler`/`_Unpickler` 的 `_busy`）、`id()` 唯一序列
  （memo 不再碰撞）、`_functools.reduce` 与 `**` 文案已收口；余下是运行时 **gc 追踪**
  （`gc.is_tracked` 恒 False）、**弱引用/`__del__` 终结确定性**（`test_*_reference_cycle` 一族）、
  **`object.__sizeof__` 对 Python 类返回 0**、`_MemoProxy`/`Unpickler` 的 C 堆类型身份
  （`test_immutable`、`test_c_pickler_attributes`）与 `test_unpickle_module_race` 的线程竞态。
  这些需要 C 堆类型或确定性终结器，不是 pickle 逻辑缺口，故保留为硬墙。
- **`test_fstring` 已全绿**（M6-m 切片 1 解除渲染中断、切片 3 收掉语义面）：切片 1 让
  `unicodedata.category`/`east_asian_width` 由参考 16.0.0 区间表在主模块回答，95 例得以跑完；
  切片 3 按 `invalid_fstring_replacement_field` 补齐空表达式/嵌套格式说明/`=` 调试/转换符诊断，
  并实现 compile-only 的括号不匹配、`verify_identifier`、`\{`/`\}` 与未知转义 `SyntaxWarning`、
  字节串拼接与星号表达式文案。剩下的标识符 XID 边角差异归入 `test_issue31592` 的环境偏差。

### 3.19 M6-r 切片 36：`OrderedDict` 余量（2026-12-04）

`_collections.OrderedDict` 落地后，`test_ordered_dict` 余 25F 全部是 C 结构或终结器行为：

- **引用计数/GC**：`test_highly_nested_subclass` 5、`test_reference_loop` 4、
  `test_free_after_iterating` 4——需要确定性终结与 `sys.getrefcount` 语义。
- **精确 `sizeof`**：`test_sizeof`/`test_sizeof_exact` 4——参考按 `od_fast_nodes`、键表与链表节点
  逐项计字节，本实现是 `LinkedHashMap` + slot 列表，布局不同。
- **`od_fast_nodes` 哈希缓存**：`test_issue24347` 2——参考用哈希缓存定位节点，随机哈希碰撞时
  会读错节点并抛 `KeyError`；本实现每次按键查找，不会复现该怪癖。
- **绕过方法直接操作 `dict`**：`test_dict_delitem`/`test_dict_pop`/`test_dict_popitem` 6——参考的
  链表与字典是两套结构，`dict.__delitem__(od, k)` 只删字典留下死链，随后 `repr`/迭代抛
  `KeyError`；本实现单一结构，不会产生这种“半个对象”。

### 3.20 M6-r 切片 37：`StringIO`/`BytesIO` 余量（2026-12-04）

`test_memoryio` 余 22 例仍属 C 缓冲协议与布局：

- **缓冲导出与写时复制**：`getbuffer`/`BufferError` 导出计数、`test_write_with_export`、
  `test_cow_*`、`test_write_mutating_buffer`、并发导出/关闭 18——需要 `Py_buffer` 的
  `bf_releasebuffer` 与 COW 引用计数，本实现每次返回副本。
- **精确 `sizeof`**：`test_sizeof` 1——参考按 `PyBytesIOObject` 头部与缓冲对象逐项计字节。
- **字符宽度**：`test_widechar` 1——参考 `StringIO` 的游标以码点计，Java `String` 以 UTF-16
  单元计；本实现游标仍是单元偏移，`tell` 在增补平面字符上会比 CPython 大。

### 3.21 M6-r 切片 38：`%U`/`%W` 与 locale 周数（2026-12-04）

`test_strptime` 余 6 例全部是 `test_date_locale2`（`run_with_locales` 的 6 个 locale）：

- `_locale.nl_langinfo` 只转录了 C 与 en_US 两张表，其余 locale 回落到 C 值；`time.strftime`
  的 `%x`/`%a`/`%b`/`%c` 也只发 C/英文拼写，`_strptime` 的 `LC_date` 正则因此与输出不一致。
  要让 1900 年经 `%x` 往返成立，需要为每个 locale 装配 D_FMT/D_T_FMT、星期/月份名与 AM/PM，
  并让 `strftime` 按当前 `LC_TIME` 取名。归入“locale 数据表未装配”硬墙。



### 3.22 M6-r 切片 67：`TextIOWrapper` 的注册 codec 只走一次性 `encode`/`decode`（2026-12-05）

`test_io` 中 `TextIOWrapper` 的注册 codec 用例，除 `test_seek_and_tell` 外已全部转 ok：
构造时按 `_is_text_encoding` 接受注册名并留住 `CodecInfo`，读写循环调用该值的
`encode`/`decode`，`tell` 的宽度也由同一编码器逐字作答。

- **参考怎么做**：`_io` 在构造时用 `incrementalencoder`/`incrementaldecoder` 建出增量编解码器，
  逐块喂给它们；`tell` 保存解码器快照（`getstate()`）与本次输入字节，回放快照来定位字符边界，
  因此只提供 `incrementaldecoder`（`decode=None`）的有状态 codec 也能工作。
- **我方为什么做不到**：本运行时的文本层按块调用 `CodecInfo.decode`/`encode`，没有增量对象，
  也不保存解码器状态；`tell` 以逐字符重新编码量宽度，无法表达有状态解码器“一个输出字符消耗
  零个或多个输入字节”的映射。
- **影响哪些用例**：`test_io.CTextIOWrapperTest.test_seek_and_tell`（`test_decoder` 的
  `CodecInfo.decode` 为 `None`，只有 `StatefulIncrementalDecoder`）。纯 Python 的
  `PyTextIOWrapperTest` 走 `_pyio`，不受此限。其余注册 codec 用例（`test_illegal_encoder`/
  `test_illegal_decoder`、`test_multibyte_seek_and_tell`、`test_seek_with_encoder_state`、
  `test_reentrant_seek_during_tell`）已按一次性路径通过。
### 3.23 M6-r 切片 69：审计事件的余项（2026-12-05）

`test_audit` 在切片 68–69 从 18 块降到 5 块后，余项全部具名：

- **`test_gc` / `test_not_in_gc`**——参考的 `gc.get_objects`/`get_referrers`/`get_referents`
  遍历解释器自己管理的对象链表；本运行时没有这张表，`gc.get_objects` 按 M6-a 的约定抛
  `NotImplementedError`（JVM 堆不可枚举）。用例需要它来确认审计 hook 不在 GC 可见集合里。
- **`test_posixsubprocess`**——参考在 `_posixsubprocess.fork_exec` 里发出
  `_posixsubprocess.fork_exec`；本运行时不实现该 C 模块，子进程走 `ProcessBuilder`（硬墙第 5 条）。
- **`test_monkeypatch`**——参考在 `type.__setattr__`（`__name__`/`__bases__`）与
  `object.__setattr__`（`__class__`）里发出 `object.__setattr__` 事件。本运行时的类型属性写入
  尚未接这条事件面，故 hook 看不到任何记录。
- **`test_cantrace`**——参考在调用审计 hook 时按 `hook.__cantrace__` 临时进入/离开 tracing；
  本运行时的审计循环尚未做这层抑制，因此 `sys.settrace` 仍能看到 hook 帧的 `call` 事件。
  参考语义见 `Python/sysmodule.c` 的 `sys_audit_tstate`（`PyThreadState_EnterTracing`）。
### 3.24 M6-r 切片 71：`dis` 的内联缓存宽度与本运行时字节码（2026-12-05）

- **参考怎么做**：CPython 的每条指令按 `_opcode_metadata._cache_format` 预留 0–4 个内联缓存字，
  `dis._unpack_opargs` 依同一张表跳过这些字，再读下一条指令；`CALL`、`LOAD_ATTR` 等都有缓存。
- **我方为什么做不到**：`front-native314` 的字节码按设计（D2）是严格的“每条指令一对
  opcode/oparg”，没有内联缓存位。运行时执行无碍，但用参考 `dis` 去读同一个 `co_code` 时，
  `_unpack_opargs` 仍会按参考宽度跳过字节；一条带缓存的指令之后紧跟的两条短指令（例如
  `LOAD_SMALL_INT 0; LOAD_CONST None`）会被当作缓存吞掉。
- **影响哪些用例**：`test_modulefinder` 的 3 个 `coding_*` 用例——`modulefinder._find_module`
  用 `dis._find_imports` 扫导入，`a_utf8.py` 的 `import b_utf8` 紧跟在 `print(...)` 的 `CALL`
  之后，于是被跳过；纯 Python 的 `modulefinder` 本身工作正常。`test_dis` 的偏移类断言也属于
  同一偏差。修复需要让 `co_code` 视图带缓存位并同步行表/异常表/跳转目标，属于字节码表示层的
  整体工程，不在应用层可修。切片 102 复跑 `test_inspect` 时又具名了一处：`getclosurevars` 用
  `dis.get_instructions` 找 `LOAD_GLOBAL`/`LOAD_ATTR`，被当成缓存吞掉的正是 `CALL`/`LOAD_GLOBAL`
  之后的短指令，`_global_ref` 一类的名字因此读不到（`globals` 为空、名字落进 `unbound`），
  `TestGetClosureVars` 的 7 个用例都停在这里。
- **另一处**：`test_modulefinder.test_bytecode` 的 `marshal.loads(data[16:])` 读的是 CPython
  code object；本运行时的缓存载荷是前端自己的形式（§12 的 CPython `.pyc` 硬墙），故仍失败。
### 3.25 M6-r 切片 72：`_ssl` 静态类型收口后的余项（2026-12-05）

切片 72 把 `_ssl` 的类型对象、成员描述符与握手前状态对齐后，`test_ssl` 的余项按机制具名：

- **会话恢复**——参考的 `SSLSocket.session = SSLSession` 让下一次握手按给定 session 恢复
  （`session_reused` 为真、`session.id` 不变）；JSSE 没有公开的 `setSession` 入口，会话缓存
  只在同一个 `SSLContext` 内部自动复用。`test_session_handling` 已通过类型校验与
  “握手后不可设”两条断言，停在恢复后的 id 比较；跨 context 的
  `Session refers to a different SSLContext.` 也因此到不了。`test_session` 的
  `session_stats` 计数同属这一面（JSSE 不暴露 accept/hits）。
- **SNI 回调的上下文切换与告警映射**——参考在回调里把返回的 `SSLContext` 用于本连接，
  回调抛异常时以 `TLSV1_ALERT_INTERNAL_ERROR`/`TLSV1_ALERT_ACCESS_DENIED` 中止握手；
  JSSE 只有 `SNIMatcher`，能读到名字但换不了连接上下文，握手失败也只会落成
  `CERTIFICATE_VERIFY_FAILED` 一类通用原因。`test_sni_callback*` 8 块全部落在此处。
- **逐消息 `_msg_callback`**——参考在 OpenSSL 的 record 层按每条握手/告警消息回调；
  JSSE 没有等价的逐记录钩子，属性本身（类型、可删除性）已按参考工作，
  `test_msg_callback_tls12` 的“收到 SERVER_KEY_EXCHANGE”仍无法满足。
- **tls-unique**——`get_channel_binding("tls-unique")` 需要首个 Finished 报文；
  JSSE 不暴露该字节串，未握手与已握手统一返回 `None`。`tls-server-end-point` 可用。
- 其余（证书库/AIA、默认 options、`PROTOCOL_TLSv1*` 常量、`OPENSSL_VERSION_NUMBER`）
  是独立的 X.509/常量面，未在本片处理，按块留在 [failure-clusters.md](failure-clusters.md)
  的 socket/TLS 簇里。
### 3.26 M6-r 切片 73：`unicodedata` 16.0.0 收口后的余项（2026-12-05）

切片 73 把 16.0.0 的 `name`/`lookup`/`decimal`/`digit`/`numeric`/`combining`/
`bidirectional`/`mirrored`/`decomposition` 接上并补了命名序列后，`test_unicodedata`
剩 4 块，按机制具名：

- **3.2.0 的规范化变更表**（2 块，`test_normalization`、`test_normalization_3_2_0`）——
  参考的 `ucd_3_2_0.normalize` 并不是“用 3.2.0 的分解表”，而是在当前（16.0.0）规范化
  之外套一张 `normalization_3_2_0` 变更表，只把 3.2.0 之后改过分解的码点映射回旧值。
  本运行时的 `Database320.normalize` 仍按 3.2.0 的分解/组合表算，`2F868` 一类
  “4.0.0 改过映射”的码点因此与参考不同；要做对需要从 `ucd_3_2_0.normalize` 与当前
  `normalize` 的差异生成那张变更表。
- **`str` 方法校验和**（1 块，`test_method_checksum`）——校验和覆盖
  `str.lower`/`upper`/`casefold`/`title`/`is*` 等全部谓词；本运行时这几张表来自平台
  大小写折叠，与 CPython 16.0.0 的逐码点答案不完全相同。
- **编译期子进程导入**（1 块，`test_failed_import_during_compiling`）——测试让子进程在
  编译源码时导入一个会失败的模块并检查返回码；这依赖子进程导入失败如何传播到编译
  阶段，与文档本身的 Unicode 数据无关。

### 3.27 M6-r 切片 83：关键字名的 `str` 子类身份（2026-12-06）

- **参考怎么做**：`_PyArg_UnpackKeywords` 用 `find_keyword`（`_PyUnicode_Equal`，按内容）
  匹配参数，失败后由 `error_unexpected_keyword_arg` 用 `PySequence_Contains(kwtuple, key)`
  （富比较，子类 `__eq__` 优先）决定句子。测试里的 `BadStr` 重写 `__eq__` 恒真，于是
  内容不匹配、比较却匹配，参考落到兜底句 `invalid keyword argument for print()`。
- **我方为什么做不到**：向量调用的关键字名以 `String[]` 携带（`PyBoundMethod.keywordNames`
  把 `PyStr` 拆成 Java 字符串），子类实例与其 `__eq__` 在调用边界前已丢失；`print`/
  `round` 只能看到内容，因此报 `got an unexpected keyword argument`。要复现需把原始
  `PyObject` 键一路传到参数表，牵动所有原生体签名，收益仅两条断言，暂不做。
- **影响哪些用例**：`test_call.CFunctionCallsErrorMessages.test_varargs18_kw` 与
  `test_varargs19_kw`（2 块）。

### 3.28 M6-r 切片 84：`str` 里相邻代理项与辅助平面字符同形（2026-12-06）

- **参考怎么做**：CPython 的 `str` 以 UCS-2/UCS-4 保存码点，`"\ud800\udc00"` 是两个
  独立的高/低代理项，彼此不合并；UTF-8 编码器逐个码点处理，`errors="replace"` 因此把
  两个代理项各换成一个 `?`，得到 `b"??\n"`。`"\U00010000"` 则是一个码点，编码为
  `b"\xf0\x90\x80\x80\n"`。
- **我方为什么做不到**：Java `String` 是 UTF-16，`"\ud800\udc00"` 与 `"\U00010000"`
  落到同一个 `char` 序列 `0xD800 0xDC00`，运行期没有“这是两个代理项”的标记；编码器
  按合法代理对把它读成一个码点，于是 `test_non_ascii` 的最后一段写出
  `\xf0\x90\x80\x80` 而不是 `??`。要区分二者需给每个 `str` 携带来源标记，牵动整个
  文本表示，收益仅一条断言，暂不做。
- **影响哪些用例**：`test_apple.TestAppleSystemLogOutput.test_non_ascii` 的最后一段
  （1 块）。

### 3.29 M6-r 切片 88：JVM 不提供历史时区缩写（2026-12-06）

- **参考怎么做**：`time.localtime()` 的 `tm_zone` 取自 libc 在**该时间点**生效的
  时区缩写。`Europe/Kyiv` 在 1984-01-01 是莫斯科时间，缩写 `MSK`；1994-01-01 才是
  `EET`。
- **我方为什么做不到**：Java 公开 API 只能给出时间点对应的**偏移**
  （`ZoneRules.getOffset` 在 1984 给出 +03:00，正确），但缩写来自 CLDR /
  `TimeZone.getDisplayName`，与时间点无关，任何年份都返回 `EET`。
  `java.time.format` 的 `z`/`zzz` 同样走 CLDR，`sun.util.calendar.ZoneInfo`
  被模块系统封住。要拿到历史缩写需自带一份 tzdata 缩写表，代价远超这条断言。
  偏移与 `tm_isdst` 已按 `ZoneRules` 正确，只有名字不同。
- **影响哪些用例**：`test_email.test_utils.LocaltimeTests.test_variable_tzname`
  的 1984 段（1 块）。

### 3.30 M6-r 切片 92：`java.util.regex` 的栈深度随输入线性增长（2026-12-06）

- **参考怎么做**：CPython 3.14 的 `_sre` 对重复组（`(?:...)*`）用显式栈（堆）回溯，
  匹配 1M 量级的输入也只占常量级的栈；`html.parser` 的 `locatetagend`、
  `http.cookies._CookiePattern` 因此对超长输入也不会递归。`test_htmlparser` 的
  `test_eof_no_quadratic_complexity`（`"<a " * 120000`）与 `test_http_cookies` 的
  `test_unquote_large`（`encoded * 10**6`）正是量这个。
- **我方为什么做不到**：本运行时的 `_sre` 把模式翻译成 `java.util.regex`。JDK 的
  `Pattern`/`Matcher` 在带嵌套组的 `*` 上对每次重复递归一层，所需 Java 栈与输入长度
  成正比：默认 `-Xss` 下约 1000 次重复就溢出，`-Xss256m` 也只到约 12 万次，而这两条
  用例的输入分别是 24 万/200 万字符。`StackOverflowError` 被
  `Interpreter.interpret` 统一翻成 `RecursionError`。要真正复现参考的常量栈行为需要
  一个显式栈的正则引擎（或换用非递归引擎），不是一条翻译规则能修的面。放大
  `-Xss` 只能把阈值往后推，且与输入长度仍成线性，不是修复。
- **影响哪些用例**：`test_htmlparser.HTMLParserTestCase.test_eof_no_quadratic_complexity`
  （1 块）与 `test_http_cookies.CookieTests.test_unquote_large` 的两个 subtest（2 块）。

### 3.31 M6-r 切片 94：`test_genexps` 依赖对象地址复用与解析器提示原文（2026-12-06）

- **参考怎么做**：`test_genexps` 的 `tupleids = list(map(id, ((i,i) for i in range(10))))`
  期望 `max(tupleids) - min(tupleids) == 0`。CPython 的 `BUILD_TUPLE` 每轮新建元组，
  但上一轮的元组在 `id()` 之后立刻不可达，分配器的 free-list 把同一块地址交回给下一轮，
  于是十次 `id()` 相同。同一 doctest 里还有 `dict(a = i for i in ...)` 期望的
  `SyntaxError: invalid syntax. Maybe you meant '==' or ':=' instead of '='?`。
- **我方为什么做不到**：Jython 的对象由 JVM 堆/GC 管理，`id()` 是对象的身份散列，既不
  承诺回收后复用地址，也观察不到 `PyTuple` 已死的时机；十轮必然得到十个不同身份。这条
  断言量的是 CPython 分配器的实现细节，不是语言语义。解析器提示原文属于另一处可选
  诊断措辞（`Grammar/python.gram:1202`），即使补齐，整个 `__test__.doctests` 仍因元组
  身份一条而失败，改变不了套件状态，故与硬墙并列登记、不单独追。
- **影响哪些用例**：`test_genexps` 的 `__test__.doctests`（1 块，聚合整段 doctest）。
  `test_pep646_syntax` 的星号下标由 native front-end 的 slice 5b 承接（见
  [native-frontend.md](native-frontend.md)），不在此重复。

### 3.32 M6-r 切片 97：`test_functools` 收口后的三个回收/启动面（2026-12-06）

- **参考怎么做**：`test_lru_cache_weakrefable` 在 `del A` 之后 `gc.collect()`，期望
  `A` 的类字典里的 lru wrapper 随之消失；`test_method_no_reference_loops` 在
  `del a` 之后期望 `singledispatchmethod` 的临时包装不再持有实例。两者都以
  `support.check_impl_detail(cpython=True)` 分叉：CPython 靠引用计数即时回收，其他
  实现才显式 `gc.collect()`。
- **我方为什么做不到**：`PyType.MADE`（`PyType.java` 的 `MADE` 静态表）是堆类型的强
  引用登记表，类对象本身永不进入 JVM 的可回收状态，挂在类字典上的函数（含 lru wrapper
  与 `staticmethod` 里的 wrapper）因此也不会消失；这是“类型对象不朽”的设计选择，不是
  一次 GC 时序问题。`singledispatchmethod` 那条在被测分支里因为我们报告
  `sys.implementation.name == 'cpython'` 而**不调用** `gc_collect()`，只靠 JVM 的
  引用计数时机，`del a` 本身不会触发回收；把 `check_impl_detail` 改成非 CPython 会
  翻转大量 `@cpython_only` 用例，代价远大于这一块。`test_lazy_import` 量的是启动时
  `sys.modules` 里不得有 `annotationlib`：本运行时在启动期就登记内置的 `annotationlib`
  （参考文件依赖 dict 子类 `globals` 与 `function.__builtins__`，这两点本运行时尚未
  完整具备），所以带 `-S` 启动也能看到它；`test_typing` 的同名检查同源。
- **影响哪些用例**：`test_functools` 的 `TestLRU.test_lru_cache_weakrefable`（两个
  subtest）、`TestSingleDispatch.test_method_no_reference_loops` 与
  `test_lazy_import`（合计 4 块），以及 `test_typing.test_lazy_import`（1 块，已计入
  typing/PEP 695 簇的 1 块）。

### 3.33 M6-r 切片 98：`test_logging` 收口后的四个宿主面（2026-12-06）

- **参考怎么做**：`ConfigDictTest.test_multiprocessing_queues` 用
  `multiprocessing.Queue()` 与 `Manager().Queue()` 造不可 pickle 的队列；前者在
  `multiprocessing/synchronize.py` 里 `import _multiprocessing` 取 `SemLock`，后者要
  起一个 manager 子进程。`UnixSysLogHandlerTest.test_udp_reconnection` 继承
  `SysLogHandlerTest`，但 `server_class = TestUnixDatagramServer`，即在
  `AF_UNIX` + `SOCK_DGRAM` 上 bind 一个套接字、再让 `SysLogHandler` 发数据报。
  `test_logging_at_shutdown` 与 `test_logging_at_shutdown_open` 都跑子进程：模块全局的
  `a = A()` 在解释器关闭、`__main__` 字典被清空时引用计数归零，`A.__del__` 因此执行并
  调用 `logging.exception`/`logging.error`；后者还先把 `builtins.open` 删掉，要求
  `FileHandler` 用它早先存下的 `open` 重新打开已关闭的文件。
- **我方为什么做不到**：JVM 没有 `fork(2)`，`multiprocessing` 的 SemLock/Manager 这套
  C 层与进程模型都无从提供，`_multiprocessing` 没有对应实现。Java 的
  `DatagramChannel` 只支持 INET/INET6；UNIX domain 只有 stream 的
  `SocketChannel`/`ServerSocketChannel`（JDK 16+），`SOCK_DGRAM` 在 JDK 上没有 API，
  所以 `socket.socket(AF_UNIX, SOCK_DGRAM).bind()` 只能按 `EAFNOSUPPORT` 报错（见
  `SocketModule.openDatagram` 的 `UnsupportedOperationException` 映射）。`test_udp_reconnection`
  之所以是 error 而不是像 `test_output` 那样 skip，是因为参考测试只在 `test_output`
  里检查 `server_exception`；只要 unix 数据报不可用，这一条就必然 AttributeError。
  JVM 没有引用计数，解释器退出时既不保证对仍挂在模块字典里的对象执行 `__del__`，
  也观察不到“只剩字典一个引用”的时机；`logging.shutdown()` 的 handler 关闭顺序与
  `builtins.open` 删除后的重开都属于 CPython 的引用计数终结顺序。
- **影响哪些用例**：`test_logging` 的
  `ConfigDictTest.test_multiprocessing_queues`、
  `UnixSysLogHandlerTest.test_udp_reconnection`、
  `ModuleLevelMiscTest.test_logging_at_shutdown` 与
  `test_logging_at_shutdown_open`（合计 4 块）。

### 3.34 M6-r 切片 99：`test_exceptions` 收口后的四个终结/回收面（2026-12-06）

- **参考怎么做**：`test_unraisable` 用 `support.catch_unraisable_exception()` 包住
  `del obj`（或 `gc.collect()`），期望 `__del__` 在同一语句内执行、其异常进入
  `sys.unraisablehook`，测试随后读 `exc.err_msg`。`testExceptionCleanupState` 用
  `weakref.ref(obj)` 观察 `obj = None` 之后（非 CPython 还会先 `gc_collect()`）引用
  立即失效。`test_3114` 在 `gc_collect()` 后要求 `__del__` 已运行，且它在析构时看到的
  `sys.exception()` 为 `None`。`test_recursion_normalizing_exception` 让递归生成器在
  递归上限处被丢弃，未关闭的 `open()` 在回收时发 `ResourceWarning`。
- **我方为什么做不到**：JVM 没有引用计数，`del`/赋 `None` 没有归零时点；`gc.collect()`
  只是建议 GC，既不承诺立即回收某个具体对象，也不承诺回收时同步执行终结器。弱引用
  因此不能在赋值后立即失效，`__del__` 里的异常无法按语句时机出现在
  `sys.unraisablehook`，生成器被回收时也不会同步 `close()` 其中的 `open()` 来发
  `ResourceWarning`。这些都是 [§1 第 1、2 条](#1-硬墙-12-条321-原文)的引用计数/确定性
  终结硬墙，在应用层无法伪造。
- **影响哪些用例**：`test_exceptions` 的 `ExceptionTests.test_unraisable`、
  `ExceptionTests.testExceptionCleanupState`、`ExceptionTests.test_3114`、
  `ExceptionTests.test_recursion_normalizing_exception`（合计 4 块）。

### 3.35 M6-r 切片 100：`generators`/`asyncgen` 的回收时机与 `BigInteger` 的幅值上限（2026-12-06）

- **参考怎么做**：`test_generators` 的 `test_frame_resurrect`、`test_generator_resurrect`
  与 `test_close_clears_frame` 都在 `del`/`close()` 之后立刻观察 `__del__`、frame 里的
  局部变量或弱引用；`test_refcycle` 直接断言 `sys.getrefcount(g) >= 2`；两个 doctest
  用 `del g; gc_collect()` 要求生成器的 `finally` 立即打印 `exiting`、或让
  `support.catch_unraisable_exception()` 收到 deallocator 的异常。`test_asyncgen` 的
  `gc_aclose_09` 与三个 `TestUnawaitedWarnings` 同样在 `gc_collect()` 后要求 async
  generator 的 finalizer 立刻调度 `aclose()`/发 `RuntimeWarning`；
  `shutdown_exception_02` 的文案也取决于这个回收是否发生在 `asyncio.run` 的
  `_cancel_all_tasks` 之前。`test_getrandbits_2G_bits` 要求 `getrandbits(2**31)`
  返回一个 2^31 位的 int（CPython 的 int 只受 `malloc` 限制）。
- **我方为什么做不到**：前 11 块仍落在 [§1 第 1、2 条](#1-硬墙-12-条321-原文)：JVM
  没有引用计数，`del`/`close()` 没有归零时点，`gc.collect()` 也不承诺回收具体对象或
  同步执行终结器，因此弱引用不会立即失效、`__del__`/async generator finalizer 的时机
  不可观察、`ResourceWarning`/`RuntimeWarning` 无法在 `gc_collect()` 后出现。
  最后一块是 `java.math.BigInteger` 自身的上限：`MAX_MAG_LENGTH = 2^31/32`，
  2^31 位恰好等于该上限，`new BigInteger(1, 256MiB_run)` 会报
  `ArithmeticException: BigInteger would overflow supported range`；这是表示层的上限，
  与内存无关，应用层无法绕开。
- **影响哪些用例**：`test_generators` 的 `FinalizationTest.test_frame_resurrect`、
  `FinalizationTest.test_refcycle`、`FinalizationTest.test_generator_resurrect`、
  `GeneratorTest.test_close_clears_frame` 与 doctest `coroutine`、`refleaks`；
  `test_asyncgen` 的 `AsyncGenAsyncioTest.test_async_gen_asyncio_gc_aclose_09`、
  `AsyncGenAsyncioTest.test_async_gen_asyncio_shutdown_exception_02`、
  `TestUnawaitedWarnings.test_aclose`/`test_asend`/`test_athrow`；
  `test_random` 的 `MersenneTwister_TestBasicOps.test_getrandbits_2G_bits`
  （合计 12 块）。

### 3.36 M6-r 切片 101：`re` 的引擎差异、`_sre` 内部对象与 buffer 持有期（2026-12-06）

- **参考怎么做**：参考的 `_sre` 是一个指令解释器，逐条执行
  `INIT`/`LITERAL`/`MARK`/`REPEAT`/`ASSERT` 等 32 位码；因此零宽断言里的捕获组
  （`^([ab]*?)(?=(b)?)c`）、长度不定的 lookbehind 反向引用（`(?<=\1)`）、
  `REPEAT_ONE`/`MIN_REPEAT_ONE` 对回溯边界的选择、`zerowidth` 与若干 mark 语义都由
  这些指令精确定义；`re.Scanner` 把 `_parser.SubPattern` 直接交给 `_sre.compile`
  （`pattern` 参数为 `None`，只靠 `code` 执行）；`test_dealloc`/
  `test_repeat_minmax_overflow_maxrepeat` 直接构造 `_sre.compile(..., code, ...)`
  或探 `MAXREPEAT` 的边界；`finditer` 在迭代器存活期间持有源 buffer 的导出，
  `bytearray` 因此不能在此时 resize。
- **我方为什么做不到**：`PySrePattern` 把源码直接交给 `java.util.regex`，没有
  `code` 指令数组可执行：零宽断言内是否保留捕获组、长度不定的 lookbehind、
  `REPEAT_ONE` 的贪婪/回溯选择都是 Java 引擎自己的规则，与参考逐条指令的答案不同；
  长串上的 `(a|b)*?c` 会让 Java 递归回溯到栈溢出（被转成 `RecursionError`），
  而参考的迭代式指令循环不会。`_sre.compile` 因此只接受文本 pattern；`Scanner` 的
  `SubPattern`（`pattern=None`）没有可交回 `java.util.regex` 的源码，无法编译。
  `code` 数组与 `MAXREPEAT` 是参考解释器的内部表示，同样无从照搬。
  `finditer` 立即把源转成 `String`，不留 buffer 导出，`bytearray` 的
  `BufferError` 也就不会出现（回收后解除导出的后半个用例同样依赖确定性回收）。
- **影响哪些用例**：`test_re` 的 `ExternalTests.test_re_tests`（3 个零宽断言
  捕获组）、`ReTests.test_bug_418626`、`ReTests.test_lookbehind`、
  `ReTests.test_REPEAT_ONE_mark_bug`、`ReTests.test_MIN_REPEAT_ONE_mark_bug`、
  `ReTests.test_bug_29444`、`ReTests.test_bug_34294`、`ReTests.test_bug_527371`、
  `ReTests.test_bug_725149`、`ReTests.test_zerowidth`、
  `ImplementationTest.test_dealloc`、`ImplementationTest.test_repeat_minmax_overflow_maxrepeat`、
  `ReTests.test_scanner`、`ReTests.test_keep_buffer`（合计 16 块）。

### 3.37 M6-r 切片 103：`_datetime` 走纯 Python `_pydatetime` 时 `timedelta.days` 不是 member descriptor（2026-12-06）

- **参考怎么做**：C 的 `_datetime` 把 `timedelta` 的 `days`／`seconds`／`microseconds`
  定义成 `PyMemberDef`，所以 `type(datetime.timedelta.days)` 是 `member_descriptor`，
  `inspect.ismemberdescriptor` 为真。
- **我方为什么做不到**：`DatetimeModule` 让 `_datetime` 直接执行 `_pydatetime.py`，
  这三个字段是 Python 的 `property`，不是 C member。要让它们成为 member descriptor，
  得有 Java/C 层的 `_datetime` 实现，而 [§3.3](#33-m6-b-仍空的-c-模块面2026-11-25) 的
  C-API 胶囊仍未做；属性值本身与参考相同，只是类型/分类不同，故不在纯 Python 层强改。
- **影响哪些用例**：`test_inspect` 的 `TestPredicates.test_excluding_predicates` 1 块
  （该用例里 `frame.f_locals` 的 getset 判定已在切片 103 修好，只剩这一条）。

