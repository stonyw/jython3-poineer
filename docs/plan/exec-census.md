# regrtest 执行级普查（M6-f 切片 1）

> 2026-11-27 实测（基线），2026-11-27 切片 8 复核，2026-11-28 固化进度时按同一口径重跑
> （含 M6-m 切片 2–3）；2026-11-29 M6-n 切片 23 复核 `test_email`、`test_xpickle` 两套。
> 口径：上表 [regrtest-ledger.md](regrtest-ledger.md) 里 433 个模块中
> **导入 ok 的 363 个**，逐个在 `jy3` 下以 `-m unittest test.<name>` 执行（`JY3_OPTS=-Xmx1g`，
> cwd 为独立临时目录，单个套件超时 240s）。`FAILED` 记 unittest 汇总的 failures/errors；
> `no-summary` 表示进程在打印汇总前结束；`crash` 只计 Java 层终止（`jy3: internal error`、
> `Exception in thread ...: java.*`/`org.python.*`、`OutOfMemoryError`）——测试线程自己的 Python
> traceback（`Exception in thread Thread-N:`）不算；`timeout` 记 240s 内未打印汇总的进程。
>
> **363 套：OK 137 / FAILED 224 / no-summary 0 / crash 1 / timeout 0。**
>
> 较切片 8 复核：OK +9。`test_ast` 400F/312E → 1F/3E，`test_tokenize` 50F/6E → 全绿，
> `test_zipfile`、`test_urllib*`、`test_abc`、`test_collections`（24F→2F）等转绿或大幅收敛；
> `test_tstring` 由 crash 转为 17 ran/14F。超时套件已串行复核：`test_unparse` 系并行采样引起，
> 201s 内跑完（3F/3E）改记 FAILED；`test_email`、`test_xpickle` 则是真挂起，经 M6-n 切片 23
> 修复后跑完（`test_email` 1809 例 684F/153E/1S、`test_xpickle` 928 例 176E/58S，均 240s 内），
> 两套由 timeout 改记 FAILED（timeout 12→10、FAILED 222→224）。`test_compile` 的
> `OutOfMemoryError` 发生在测试线程内且汇总仍打印（66F/3E/33S），本表按 FAILED 记。
>
> 本表只登记执行结果，不判断余项性质；逐类归因与切片划分见
> [extension-batches.md](extension-batches.md) §5。非 OK 的 243 套已按共同根因归簇，
> 见 [failure-clusters.md](failure-clusters.md)（224 FAILED → 25 簇 + 40 套残余；
> 10 timeout、9 crash 各成一表）。
>
> 2026-11-29 复核注（M6-n 收口）：重跑 `test_email`、`test_xpickle` 两套真挂起，先把
> 它们由 timeout 改记 FAILED；两套的剩余失败已单独立批为 **M6-o**。
>
> 2026-11-29 M6-p 复核注：timeout 6 套、crash 3 套按 [failure-clusters.md](failure-clusters.md)
> §4/§5 逐套重跑并修复后转 FAILED/OK —— `test_pdb`（215 例 133F/6E/1S，112s）、
> `test_exceptions`（113 例 33F/1E/13S，13s）、`test_cmd_line_script`（49 例 27F，38s）、
> `test_threading`（230 例 15F/11E/26S，47s）四套 timeout→FAILED；`test_code`（37 例
> 10F/143E/5S）、`test_pydoc`（121 例 23F/11E/8S）两套 crash→FAILED；`test_symtable`
> crash→OK（36 例全绿）。故 timeout 10→6、crash 9→6、FAILED 224→230、OK 120→121。
> `test_logging` 的 332s 来自 `SMTPHandlerTest` 在 email 折叠缺陷上等 `LONG_TIMEOUT`；切片 9
> 修好折叠后，切片 10 复跑 34s 完成（279 例 4F/3E/10S），已改记 FAILED，余项见 failure-clusters
> §2/§3。`test_zipfile64` 现 278s 内 **OK**（4 例），但仍超 240s 口径，继续记 timeout。
>
> M6-p 切片 3：`test_xmlrpc` 由 timeout 转 **OK**（94 例 27.8s）。根因是 `ProtocolError` 的
> `__str__`：类里写 `__str__ = object.__str__` 时，参考的 `tp_str` 改为 object 的（读 repr 槽），
> 本运行时 `displayed()` 只认 Python 函数而漏掉该赋值，`str(e)` 成了空串，`assertRaisesRegex` 失败
> 后连接未关、tearDown 等 keep-alive 连接而挂起。`PyBaseException.str()` 按 `object.__str__` 的
> 同一性识别该重绑定。故 OK 121→122、timeout 6→5。
>
> 2026-11-30 M6-p 切片 4：crash 簇 3 套逐套定位并修掉两处运行时根因。
> `test_resource` crash→**OK**（13 例，3 skip）：`setrlimit` 用 `longValueExact()` 直接抛
> `ArithmeticException`，`getrlimit(2**1000)` 也被 `asIndex().intValue()` 截断；改为 CPython
> `py2rlim_t`/`cInteger` 语义（负数 ValueError、超 64 位 OverflowError、按无符号比较）。
> `test_unittest` crash→FAILED（952 例 19F/224E/4S，18.6s）：NPE 来自 `property` 子类实例的
> `__dict__` 返回 null，`PyProperty` 补上按 `hasValueDict()` 惰性创建的属性存储；越过这一点后
> 又暴露 `return` 位于 `for` 套 `with` 时未先弹出循环迭代器、`__exit__` 取到错位的调用目标
> （`with C(): for x in [1]: return x` 直接 NPE）——`emitReturnUnwind` 按共享嵌套序号把
> 循环弹栈与 `with`/`finally` 清理按内层优先合并（对齐 CPython `codegen_unwind_fblock_stack`）。
> `test_coroutines` 仍记 crash，但已从 `@types.coroutine` 关闭时崩溃推进到
> `test_nested_comp`：`NativeCode.newCode` 走 `code.replace()` 时用可见 `co_varnames` 重建而丢掉
> `.native_*` 隐藏槽（`LOAD_DEREF` 越界）；已在该处保留原始槽表。余下停在内联 async 推导式的
> `MAP_ADD` 取到空栈值，待下一片。故 OK 122→123、FAILED 230→231、crash 6→4。
>
> 2026-11-30 M6-p 切片 5：OOM 簇 3 套中的 `test_shutil`、`test_tarfile` 转 FAILED
> （225 例 8E/81S；768 例 9F/1E/39S，108s）。根因是 `LzmaModule.Filters.aloneHeaderProblem`
> 只校验 properties 字节：`tarfile.is_tarfile()` 把普通 tar 头当作 FORMAT_ALONE，文件名
> `"././@PaxHeader"` 的第 1–4 字节被读成 ~1 GiB 字典，`LZMAInputStream` 直接分配后堆爆。
> 现按 liblzma 的规则校验字典长度（0/2 的幂/`0xFFFFFFFF` 哨兵/1.5 GiB 上限），其余报
> "Input format not supported by decoder"。`test_zipimport` 仍 crash：`testZip64LargeFile`
> 在 1g 堆上造 >4 GiB ZIP，属大输入/流式压缩硬墙。故 FAILED 231→233、crash 4→2。
>
> 2026-11-30 M6-p 切片 6：残余套件 `test_hmac`（146 例，3S）与 `test_secrets`（11 例）转 **OK**。
> 三处语义：① `_hashlib.compare_digest` 不校验 str/bytes 混用（`_operator._compare_digest`
> 早已校验），补同一条 TypeError；② `_hashlib.hmac_new` 对非字符串 digestmod 直接调用，参考只认
> 自己的 `openssl_*` 构造器、其余抛 `UnsupportedDigestmodError`（`hmac` 据此回退纯 Python 路径）；
> ③ `_md5/_sha1/_sha2/_sha3/_blake2/_hashlib` 补 `_GIL_MINSIZE = 2048`。同时默认
> `object.__repr__` 补上 3.14 的 `module.QualName` 与 `0x` 地址（内建类型仍省略模块），
> `test_reprlib` 5F→3F、`test_pprint` 4E→3E；`test_pickle` 28F→29F（余项仍为引用计数/`sizeof`
> 硬墙）。故 OK 123→125、FAILED 233→231。
>
> 2026-11-30 M6-p 切片 7：`test_coroutines` crash→FAILED（100 例 8F/16E/3S，4s）。根因是
> dict 推导式先求 key 再求 value 时，`exprDepth` 未计入仍留在栈上的 key；value 为内联推导式时
> 其 `entryDepth` 少一，内层 `async for` 的异常表深度随之少一，`END_ASYNC_FOR` 弹栈后留下
> null 槽，外层 `MAP_ADD` 读到 null 即 NPE。`comprehensionLoop` 的 dict 分支在 key/value
> 之间补记这一层深度。故 crash 2→1、FAILED 231→232。
>
> 2026-11-30 M6-p 切片 8：`test_metaclass`（类关键字重复改为编译期 `SyntaxError`）、
> `test_extcall`（单个 `*operand` 直接交给 `CALL_FUNCTION_EX`，`__build_class__` 与调用都
> 由 `DICT_MERGE` 检出重复关键字；文案改为指名被调对象）、`test_userstring`
> （`%(...)s` 的映射键按括号配对）、`test_quopri` 6→2（`b2a_qp` 大写转义与 header 模式、
> `a2b_qp` 的 `==`/软换行）、`test_dict` 15→6（同一 `**` 合并修复）。
> 故 OK 125→128、FAILED 232→229。
>
> 2026-11-30 M6-p 切片 9：`test_smtplib`（`str` 子类的 `str()` 走 `str.__str__` 而非
> `__repr__`，email 头折叠复原）、`test_ipaddress`（序列比较的元素相等改用
> `PyObject_RichCompareBool`，右端子类的 `__eq__` 优先）、`test_code_module`（`compile()`
> 对含孤立代理项的 str 源码抛 `UnicodeEncodeError`）三套转 OK。另补多重星号赋值与非法
> 增强赋值的 `SyntaxError` 文案。发现 `class C(B)`（`B` 已是 Python 写的 `str` 子类）的实例
> 仍是 `PyInstance`、没有 str 布局，`PyStr.text` 改为抛 `TypeError` 而非 JVM
> `ClassCastException`（`test_email` 从无汇总崩溃回到 FAILED，`test_contentmanager` 仍是
> FAIL）。台账：OK 128→131、FAILED 229→226。
>
> 2026-11-30 M6-p 切片 10：`test_plistlib`（pyexpat 补 `EntityDeclHandler`）、`test_bigmem`
> （`str.lstrip`/`rstrip` 未删字符时返回原对象）、`test_quopri`（CLI 接受 `-mquopri`、
> `-cprint(1)` 粘连写法）、`test_linecache`（`decode_source` 按 PEP 263 读编码 cookie；
> zipimporter 用运行时 cwd 解析相对归档且 `__file__` 保持相对）、`test_source_encoding`
> （同一 cookie 修复，94 例转 OK）五套转 OK。`test_reprlib` 3F→1F、`test_gzip` 2F→1F。
> timeout 复核：`test_logging`
> 34s 跑完转 FAILED，`test_zipfile64` 278s 内 OK 但仍超 240s，`test_asyncio`/`test_httpservers`/
> `test_ssl` 仍 timeout。另修 `sys._framework`：macOS 上报 `"Python"` 而非空串，`site`/`sysconfig`
> 的用户包目录随之与参考一致（`~/Library/Python/3.14` 而非 `.local`），`test_sys` 少 1 个
> failure；`test_site`/`test_sysconfig` 计数不变。台账：OK 131→136、FAILED 226→222、timeout 5→4。
>
> 2026-11-30 M6-p 切片 11：三套网络/服务器 timeout 联合定位，修掉四处运行时缺陷：
> ① 非阻塞 `SSLSocket.send` 在写前用临时 `Selector` 询问 `OP_WRITE`，不可写抛
> `SSLWantWriteError`，不再把 channel 切到阻塞后无限等 JSSE；② 标准 fd 的 `Fds.write` 写后查
> `PrintStream.checkError()`，子进程写已关闭的 fd 得到 `BrokenPipeError`；③ `waitpid` 回收子进程时
> 对 stdin 的保留端调用 `Fds.peerClosed`，可写 fd 在 `readerClosed` 时报告可读（POLLHUP）；
> ④ 匿名管道 `fstat` 的 `st_nlink` 改为 0，darwin 上 asyncio 才会注册写管道的 reader trick。
> `test_asyncio` 的子进程用例全部转绿，但三套仍在 240s 内未打印汇总：asyncio 卡在
> `test_write_named_fifo_unread_data`（`os.open` 用 `RandomAccessFile` 打开命名 FIFO，darwin 上
> 阻塞）、ssl 卡在 `test_recv_send` 收尾、httpservers 卡在 `test_get`（引用计数硬墙）。台账不变：
> OK 136 / FAILED 222 / crash 1 / timeout 4。`test_zipimport`（`testZip64LargeFile` 在 1g 堆上造
> >4GiB ZIP）与 `test_zipfile64` 的大归档写（278s）本轮不再投入，分别记为硬墙与性能遗留。
>
> 2026-11-30 M6-p 切片 12：`test_ssl` 由 timeout 转 FAILED（207 例 41F/27E/33S，33.7s）——
> `SSLSocket.read(-1, buffer)` 按 `_ssl.c` 把 `len <= 0` 当作缓冲区长度（无缓冲的 `read(-1)`
> 才报 `ValueError`），`sslReadInto` 原先直接回 0，`test_recv_send` 第一个读断言失败后
> `with server` 的 join 挂起。`test_zipfile64` 由 timeout 转 **OK**（4 例，193.0s）——`zlib.crc32`
> 的逐字节 Java 循环改为 slicing-by-8，6 GiB 写+读从 31.6s 降到 13.7s。asyncio 的命名 FIFO 改为
> 进程内共享 `Pipe`（`Fds.openFifo`），越过 `test_write_named_fifo_unread_data` 后停在
> `test_locks.ConditionTests.test_cancelled_error_re_aquire`：`return` 路径展开外层 finally 时
> 副本落在内层 try 的异常表范围，属编译期缺陷（见 failure-clusters §4.2），仍记 timeout；
> httpservers 仍在 `test_get` 的引用计数硬墙。台账：OK 136→137、FAILED 222→223、timeout 4→2。
>
> 2026-12-02 M6-p 切片 13：编译期把复制 `finally` 体的异常表范围分段
> （`CodeBuilder.Handler` 的 `suspend`/`resume`，`Compiler.emitCleanups`/`emitReturnUnwind`
> 在副本前挂起外层 `finallyRange`）；`select` 对未绑定数据报报可写
> （`SocketModule.unboundDatagram`）；`SSL_shutdown` 只关写半并读完 `close_notify`，
> `session`/`version` 未握手时回 `None`，close_notify 之后的 `read` 回 EOF；`_ssl._wrap_bio`
> 以私有回环对承载 JSSE 引擎（`_SSLObject`）。门禁全绿（759/575/632 例）。
> `test_asyncio` 现可在 240s 内打印汇总：2587 例 **227.7s**，72F/49E/94S，由 timeout 转 FAILED。
> 三处收口：①泵按 TLS 记录头的长度等到记录整条落到回环对（`_note_pair_bytes`），
> `wrap_bio` 300×N 不再出现 `got=16367 want=16384`；②非阻塞 `send` 对空切片回 0（asyncio 的
> 假慢 socket 把最后一字节截成空切片，原先被当成 EAGAIN，丢块后 `_write_send` 空转 90s）；
> ③重复 `connect` 先 `finishConnect()`，把内核在第二次 connect 时给的拒绝/完成如实报出。
> 另把 `_SSLObject._WRITE_UNIT` 提到 64 KiB（回环对 256 KiB 可容纳四条满记录），
> SSL 相关用例省约 9s。
>
> 2026-12-02 M6-q 切片 1：资源释放改用 phantom guard（socket/file 在 GC 时关，做法与余项见
> [m6-q-resource-release.md](m6-q-resource-release.md)）。`test_httpservers` 由 timeout 转
> **FAILED**：93 例 0F/1E/4S（1E 为无关的 `os.geteuid` 缺失），旧挂起来自临时 `HTTPResponse`
> 丢弃后其 socket 永不关闭、keep-alive handler 线程等不到 EOF。该行改记实测值。
>
> 2026-12-02 M6-r 切片 1（第二批第 3 簇：codec 注册表与错误回调）：`codecs.lookup` 改为先问
> 注册的搜索函数再落到内置十七个，恢复 `CodecInfo.streamreader/streamwriter` 与 Python
> `CodecInfo` 身份；`register` 拒绝非可调用、`unregister` 按同一性删除；`_codecs.encode/decode`
> 接受关键字并允许任意输入对象；编码/解码两端的注册 error handler 真实调用（含替换缓冲、
> 位置回退、宽度校验、错误备注）；补 `pyexpat.ParserCreate(intern=...)`/`xmlparser.intern`
> 与 `MultibyteStreamReader.read(None)`。逐套块数：`test_codecs` 317→71、`test_codeccallbacks`
> 92→39、`test_sax` 89→3、`test_pyexpat` 20→16；`test_codecencodings_*`/`test_codecmaps_*`
> 分别由 166/9 收敛到 112/7 块，剩余集中在 ISO-2022 变体与 CJK 表缺口。状态总数不变。
>
> 2026-12-02 M6-r 切片 3（第二批第 4 簇：CPython 内部 API 部分可修面）：
> `sys.getsizeof(object[, default])`、`sys.monitoring._all_events()`（事件名→工具位集）、
> `C_RETURN`/`C_RAISE` 不得单独开启并在带 `CALL` 时剥离（`Python/instrumentation.c:2331`）、
> `_testinternalcapi` 的 `SPECIALIZATION_THRESHOLD`/`SHARED_KEYS_MAX_SIZE`、
> `reset_rare_event_counters`、`get_c_recursion_remaining`（返回 -1 让栈耗尽型用例走 skip）、
> `set_vectorcall_nop`、`get_object_dict_values`、`get_next_dict_keys_version`。
> 块数：`test_monitoring` 87→79（19 个 `_all_events` 缺失错误转为 C_RETURN 计数失败，
> 根因是 JVM 未插桩 C 调用返回）、`test_opcache` 71→51；`test_optimizer`/`test_ast`/
> `test__opcode` 仍为 5/4/2 块；`test_sys` 35 块不变。`test_monitoring` 仍 FAILED。
>
> 2026-12-02 M6-r 切片 2（同簇收尾）：`_testinternalcapi.EncodeLocaleEx/DecodeLocaleEx` 落地，
> `LocaleCodecTest` 8/8 转绿；逐 codec 的 `_encode` 返回长度改为码点数（`escape_encode` 的
> astral 用例）；`str.encode`/`bytes.decode` 文本模型错误改为参考的
> `'<name>' encoder returned '<type>' instead of 'bytes'; use codecs.encode() ...`；charmap
> 解码表的 U+FFFE 不再原样输出，改走注册 error handler（`surrogateescape` 在 iso-8859-3 等
> 表上生效）。`test_codecs` 71→37 块（24F/13E），余量为 18 个落单代理项（UTF-16/32 的 UCS-2
> 表示硬墙）、ISO-2022 变体与少量转义告警。
>
> 2026-12-02 M6-r 切片 4（第二批第 3 簇：CJK 码表与 ISO-2022 收尾）：新增
> `runtime/tools/gen_cjk_tables.py`，用参考 3.14 现场生成 `cjk-tables.txt.gz`，运行期以
> `CjkTables` 表驱动替换 JDK charset（cp932 的 0x5C/0x7E、JIS X 0213 2000/2004、Big5-HKSCS
> 增补均按参考）；补 `iso2022_jp_1/2/2004/3/ext` 的转义集与 G2，`iso2022_kr` 重写为 G0/G1
> 指定状态机与参考的 ESC 扫描/错误跨度；stream reader/incremental decoder 按码点切分（非 BMP
> 不再裂成孤立代理项），euc_kr 补 KS X 1001:1998 合成音节解码。11 个套件全部转 OK：
> `test_codecencodings_iso2022` 95、`jp` 133、`kr` 57、`cn` 76（2S）、`hk` 19、`tw` 19、
> `test_multibytecodec` 39（1S）、`test_codecmaps_jp` 15、`cn` 9、`tw` 6（`kr/hk` 原 OK）。
> `test_codecs`/`test_codeccallbacks`/`test_sax` 未动。
>
> 2026-12-02 M6-r 切片 5（第二批第 5 簇：数值/比较/哈希语义）：复数槽改为参考的
> `_Py_c_prod`/`_Py_c_quot`/`_Py_rc_quot` 与 `COMPLEX_BINOP` 门控，`complex.__format__`、
> `complex.__complex__`、`int/float/complex` 子类转换与弃用告警、`int()` 旧式八进制/前缀下划线、
> `_Py_HashDouble` 的 NaN 走对象哈希、列表 EQ/NE 长度短路、`PyObject_RichCompareBool` 同一性快路径、
> `object.__eq__` 的 decline 语义与 `PyIntSubclass` 自定义 dunder 返回 NotImplemented 时不再回退
> int 算术。另修 `math` 的 `trunc/ceil/floor`（仅 exact float 走 double，3.14 的 `trunc` 只认
> `__trunc__`）、`log/log2/log10` 的 `loghelper`（巨大整数与大整数消息）、`ldexp` 指数饱和、
> `comb/perm/factorial` 的 C long 溢出、`pow`/`fmod`/`remainder` 的 NaN 传播，以及
> `_io.IncrementalNewlineDecoder` 可构造。7 套转 OK：`test_complex` 38（1S）、`test_operator` 112、
> `test_float` 54（2S）、`test_fractions` 50、`test_compare` 16、`test_numeric_tower` 9、
> `test_richcmp` 11；`test_decimal` 584（201S）与 `test_pow` 7 无回归。余量：`test_int` 3F 全为
> `_pylong` mock 实现细节硬墙；`test_math` 89 例 52F 为 `fma`/`hypot` 精度/`sumprod` 扩展精度/
> `log2` 精确值/`nextafter(steps=)`/`mtestfile` 的算法硬墙；`test_hash` 10F/3E 为 siphash13 +
> `PYTHONHASHSEED` 随机化与 datetime 字节哈希缺口的硬墙。
>
> 2026-12-02 M6-r 切片 6（第二批第 2 簇：容器/迭代/序列协议）：`time.strftime` 补齐 C99/BSD
> 指令（`%C/%F/%G/%g/%V/%D/%T/%R/%r/%k/%l`、`%Y` 四位补零与负数 `-001`，未知指令按 macOS
> 去掉 `%`）；`time.tzset()` 实装：按 `TZ` 切换 IANA 名称与 POSIX `std offset [dst [offset]
> [,start[/time],end[/time]]]` 规则串（`Mm.w.d`/`Jn`/`n` 日期、可选过渡时刻），并同步
> `time.timezone/altzone/daylight/tzname`，`localtime`/`mktime`/`strftime` 改用该时区。
> `test_datetime` 2311 块 → 17F（`-k strftime` 58 例全 OK、`test_system_transitions` 748→12）。
> 另修：`islice` 耗尽后释放源迭代器、`set`/`frozenset` 子类 `__slots__` 的 reduce 状态、
> `_testinternalcapi.dict_getitem_knownhash`、元组 gh-139951 惰性跟踪（`gc.is_tracked`）。
> 余量全部为具名硬墙：JVM 自带 tzdata 与系统 ZoneInfo 版本差（Inuvik 2026 永久 DST、Dublin
> 负 DST、Tehran/Bogota/Winnipeg 历史换时，12）、`_datetime` 扩展模块卸载/子解释器（5）、
> `sys.getsizeof`/GC 计数/`__del__` 确定时点（refcount 边界，含 `free_after_iterating`、
> `sort` 键析构、dict 迭代中变更）、迭代器结果元组按引用计数复用（分配伪影，6）。
>
> 2026-12-02 M6-r 切片 12（第二批第 9 簇：`sys`/`platform` 与构建元数据）：`sys.flags`/
> `float_info`/`hash_info` 改为 structseq 并补 `int_info`/`thread_info`（`PyStructSeq`）；
> `sys.getsizeof` 改走逐类型表 + 对象 `__sizeof__` + `SIZEOF_PYGC_HEAD`；`sys._stdlib_dir`
> （启动器 `jy3.stdlib`，缺失时按 `sys.path` 上的 `os.py` 回落）、`sys.orig_argv`、
> `sys._git`、`sys._is_interned`/`_is_immortal`/`_is_gil_enabled`/`_clear_type_cache`/
> `_getframemodulename`；`sys.intern` 拒绝 `str` 子类；`unpack` 只对精确 `tuple`/`list`
> 读存储；`code()` 的奇数 `co_code` 报 `ValueError: code: co_code is malformed`。
> 逐套：`test_platform` 33E→1E；`test_array` 42E→14E（共 28 块）；`test_sys` 23E→5E（共 18 块）；
> `test_str` 3F/6E→7F/2E；`test_build_details`/`test_structseq`/`test_sysconfig`/`test_site`
> 不变。状态总数不变（均仍为 FAILED）。
>
> 2026-12-02 M6-r 切片 13（第二批第 6 簇：POSIX/os 运行时 API 缺口）：补
> `os.fchmod`、`os.chmod(fd)`、`os.truncate(path|fd)`、`os.dup2`（文件表与 socket 表各一份，
> 新号可继承）、`os.times`/`posix.times_result`（`PyStructSeq` 五 float，含 `__replace__`）、
> `os.device_encoding`、`posix._create_environ`（`os.reload_environ` 由此建立）、
> `os.spawnv/spawnve`（`os.spawnl*` 经 os.py 转发）、`os.system`、`posix.RTLD_*`/`P_*`、
> `posix._path_splitroot_ex` 与 `_path_normpath`。`putenv`/`unsetenv` 不再空转：改动进
> `PROCESS_ENVIRONMENT`，`subprocess` 与 `system`/spawn 的 `env=None` 用它而不是 JVM 不可写的
> 自身环境表；`os.environ['K']=v` 子进程可见。路径转换在进文件系统前拒 NUL
> （`f: embedded null character in path`），非路径对象的文案按 posix 转换器
> （`path should be string, bytes or os.PathLike, not X`）；`open()` 的 `__fspath__=None` 改报
> `TypeError`；`rename`/`replace` 失败带两个文件名；fd 参数传 `bool` 发
> `RuntimeWarning: bool is used as a file descriptor`；`sendfile` 四个主参数支持关键字。
> 逐套：`test__osx_support` 3E→**OK**（16 例）；`test_selectors` 2E→**OK**（121 例，89S）；
> `test_os` 12F/10E→2F/1E（385 例，176S）；`test_posixpath` 2F/1E→1F（94 例，7S）；
> `test_posix` 21F/4E→19F（180 例，130S）。故 OK +2、FAILED −2。余量：
> `test_posix` 17 个 weak-linking 断言（JVM 无弱链接，`_have_functions` 保持空）与
> `O_EXLOCK`/`O_SHLOCK`；`test_os` 的 `sys.getrefcount`（`test_rename`、`test_resource_warning`）
> 与非法 UTF-8 文件名回显；`test_posixpath` 的落单代理项 `UnicodeEncodeError`。
>
> 2026-12-03 M6-r 切片 14（第二批第 4 簇续：CPython 私有/内部 API 的可修面）：
> `_testinternalcapi.normalize_path` 复用 `posix._path_normpath` 的 `_Py_normpath` 语义，
> `test_fileutils` 的 35 个子用例全绿、该套件转 **OK**。`_testinternalcapi` 补
> `get_rare_event_counters`/`set_eval_frame_record`/`set_eval_frame_default` 与
> `TIER2_THRESHOLD`（4096），并在真实变更点累计五个 rare event 计数器：
> `ClassAttribute.write`（`set_class`）、`TypeDict.writesBases`（`set_bases`）、
> `PyFunction.setAttr` 的 `__code__`/`__defaults__`/`__kwdefaults__`（`func_modification`）、
> `PyDict` 的 builtins 命名空间写入/删除（`builtin_dict`）、两个 eval-frame 探针
> （`set_eval_frame_func`）。`test_optimizer` 6 例 **OK**（1 skip）；`test_capi` 因
> `TIER2_THRESHOLD` 可导入 `test_opt`，46→134 例（133 skip），仅余 `_testcapi` 缺失 1 个
> 导入错误。故 OK +2、FAILED −2。余量（本簇具名硬墙）：`test_traceback` 需 `_testcapi`、
> `test_monitoring` 需 C 调用返回插桩、`test_opcache`/`test__opcode` 需字节码 specialization
> 与逐 opcode 栈效应表、`test_compiler_codegen`/`test_compiler_assemble` 需 CPython 指令序列
> 与汇编器（本运行时直接产 JVM 字节码）、`test_concurrent_futures` 需 `_interpreters`
> 子解释器、`test_ast` 的 2 个错误来自安装树未带 `test/` 目录（环境项）与 1 个非 ASCII
> 标识符 NFKC 归一化未走 `unicodedata.normalize`。
>
> 2026-12-03 M6-r 切片 15（第二批第 8 簇：子进程与解释器 flag）：
> PEP 540 UTF-8 模式按 `-X utf8[=0|1]` → `PYTHONUTF8`（`-E` 忽略，非法值 fatal）→ POSIX locale
> 的顺序解析，`sys.flags.utf8_mode` 如实报告；`PYTHONIOENCODING` 决定三条流的编码，
> 显式 `:errors` 覆盖 stdin/stdout，stderr 保持 `backslashreplace`；UTF-8 模式下
> stdin/stdout 用 `surrogateescape`，否则 `strict`。`test_utf8_mode` 12 例（1S）**OK**。
> `PYTHONEXECUTABLE` 在 macOS 上按原样成为 `sys.executable`，`test_osx_env` **OK**。
> `atexit` 改为每次被逐出后重新 import 都新建模块对象（回调仍在解释器级共享表），
> `unregister` 改为自尾向前删除**全部**相等项并在 `__eq__` 重入后按身份重找，
> `test_atexit` 8 例（5S）**OK**。`stdlib/tools/sync_lib.py` 额外收入参考安装里的 `test/`
> 包：`assert_python_ok` 的子进程走 `-E`，只从安装树的标准库找 `test.support`；这一项同时
> 消掉 `test_ast` 的 2 个环境错误与 `test_atexit` 的脚本失败。度量：`test_support` 41F→23F，
> `test_cmd_line` 1 例（1E）→79 例（43F/5E/11S），`test_c_locale_coercion` 54F→52F，
> `test_audit` 22F、`test_cprofile` 2F、`test_venv` 1E 不变。故 OK +3、FAILED −3。余量：
> `test_c_locale_coercion` 的 locale 强制转换还需真实的 `setlocale`/`_bootlocale` 语义，
> `test_cmd_line`/`test_support`/`test_audit` 留给后续。
>
> 2026-12-03 M6-r 切片 16（第二批第 9 簇：`sys`/`platform` 与构建元数据，续）：
> 安装树补 `lib/python3.14/build-details.json`（CPython 的安装器由
> `Tools/build/generate-build-details.py` 写这份描述；Gradle 组装的 jy3 没有对应步骤，改由
> `installDist` 之后运行已安装的启动器执行 `embedding/tools/build_details.py` 生成，值取自
> 运行中的 `sys.version_info`/`sys.implementation`/`sysconfig.get_platform()`，因此与实际安装
> 一致），`test_build_details` 17 例 **OK**（10S）。`_elementtree.Element` 补
> `__sizeof__`：`56` 基础 + `ElementObjectExtra` 的 `64` + 超过四个孩子后按
> `element_resize` 的增长策略计入孩子数组分配，`test_xml_etree_c` 250 例 **OK**（8S）。
> `array.array` 加入 `Weakref.isWeakrefable`（参考的 `tp_weaklistoffset` 非零），
> `test_array` 的 14 个 `test_weakref` 全部转绿，余 14F 均为
> `test_free_after_iterating`（迭代耗尽后 `__del__` 的确定时点，引用计数硬墙）。
> 故 OK +2、FAILED −2（`test_array` 记 14F/0E）。
>
> 2026-12-03 M6-r 切片 17（第 10 簇：socket/TLS/网络）：
> `bytes + <buffer>` 改走 `PyMemoryView.bufferIfAny`（`bytes_concat` 接受任意 buffer，
> `array.array('b')` 因此可拼接，`test_httplib` 的 `test_send` 转绿）；`_socket.socket` 补只读
> `timeout` 属性（`imaplib` 比较 `sock.timeout`）；`SslModule.translate` 把 JSSE 的
> `No subject alternative …` / `No name matching …` 归为 `SSLCertVerificationError`
> （`ssl.CertificateError` 的一半），并把 `Received fatal alert: certificate_unknown` /
> `bad_certificate` 映成 OpenSSL 的 `SSLV3_ALERT_*` 原因串（poplib 服务端据此关闭连接）；
> `SSL_shutdown` 读循环把 `getInputStream()` 的 "input already shutdown" 当作对端已走
> （ftplib 的 `unwrap()`）；服务端 `sni_callback` 经 `SSLParameters.setSNIMatchers` 在握手时
> 调用（`initial_context` 传 None），`urllib2_localnet` 的 SNI 用例转绿。
> 结果：`test_ftplib`、`test_httplib`、`test_imaplib`、`test_poplib`、`test_urllib2_localnet`
> 五套 **OK**；`test_socket` 仍 8F/23E（缺 `getservbyname`/`getnameinfo`/若干常量、
> `get_inheritable`、未知 family 保留、fd 校验与引用计数硬墙），`test_socketserver` 仍 2E
> （JDK 的 `DatagramChannel.open(UNIX)` 直接 `UnsupportedOperationException`，AF_UNIX 数据报是硬墙）。
> 故 OK +5、FAILED −5。
>
> 2026-12-03 M6-r 切片 18（第 6 簇收尾 + 台账校正）：
> `PosixModule.fsPath` 的 `str` 路径补代理项校验：参考用 UTF-8 + `surrogateescape` 编码
> 文件系统路径，只有 `U+DC80..U+DCFF` 能通过，其余代理项在到达内核前抛
> `UnicodeEncodeError`；`posixpath.realpath('/\udfff')` 因此与参考一致，`test_posixpath`
> 94 例 **OK**。`select.select` 把缺失的 `fileno()` 从 `AttributeError` 转为参考的
> `TypeError`，并把非数字/负超时分别转为 `TypeError`/`ValueError`（`_PyTime_FromSecondsObject`
> 语义），`test_select` 3→2 块（余 `select.poll` 与列表在 `fileno()` 中缩短的行为）。
> `test_genericpath` 重测已 **OK**（25 例，2S），更正台账。故 OK +2、FAILED −2。
>
> 2026-12-03 M6-r 切片 19（structseq 构造与未命名字段）：
> 构造器按参考 `structseq_new` 重写：序列项原样保存（不再转成 `int`），长度为
> `n_sequence_fields..n_fields` 时多出的字段填入隐藏槽，`dict` 只补序列未覆盖的名字，剩余键报
> `got duplicate or unexpected field name(s)`；`time.struct_time` 支持 `sequence`/`dict` 关键字并
> 保留显式 `dict=None` 的错误。`os.stat_result` 改为参考 macOS 的 22 字段表：可见 10 项中后三项
> 未命名（`n_unnamed_fields=3`）、`__match_args__` 只含前七个、`st_atime` 等十二个名字指向隐藏槽，
> 并补 `st_blksize`/`st_blocks`/`st_flags`/`st_gen`/`st_birthtime`。`__reduce__` 带上隐藏字典，
> `__replace__` 对含未命名字段的类型拒绝；structseq 类型按参考标为堆类型，允许在类上写属性
> （`gh-122527` 的引用环用例）。`test_structseq` 13 块 → **OK**（25 例）。故 OK +1、FAILED −1。
>
> 2026-12-03 M6-r 切片 20（zoneinfo 的加速器身份与非 ASCII TZ 字符串）：
> `_zoneinfo` 此前不存在，`import zoneinfo` 只能走包内的纯 Python 副本；`test_zoneinfo` 的
> `CTZStrTest` 因此拿到的是纯 Python 模块，非 ASCII 缩写/夏令时日期两条用例按 C 模块的字节
> 形式比对失败。新增内置模块 `_zoneinfo`（`ZoneinfoModule`）把同一份实现按 C 的身份交出：
> 解析器在非 ASCII 的 POSIX TZ 串上按参考字节形式报
> `b'...' is not a valid TZ string`，纯 Python 身份仍报解码后的文本；同时按 `_zoneinfo.c`
> 复刻缓存布局——基类的弱缓存放在模块全局（`hasattr(type, '_weak_cache')` 为假），子类由
> `__init_subclass__` 拿到自己的 `_weak_cache`，缓存里类型不符报
> `Unexpected instance of ... weak cache for key ...`，删掉 `_weak_cache` 后 `__new__`/`clear_cache`
> 抛 `AttributeError`。`test_zoneinfo` 277 例 **OK**（30S，原 4F/1E）。故 OK +1、FAILED −1。
>
> 同时更正 `test_zoneinfo` 原台账的 32S：其中两条 `ExtensionBuiltTest` 因无 `_zoneinfo`
> 而跳过，现在会执行，故 S 记为 30。
>
> 2026-12-03 M6-r 切片 21（socket 的 API 面补齐）：
> `_socket` 补 `getservbyname`/`getservbyport`（读 `/etc/services`，含别名与主名，越界端口按参考
> 抛 `OverflowError`）与 `getnameinfo`（只收数字地址，2/3/4 元组，`flowinfo` 超 20 位抛
> `OverflowError`，非数字主机名报 `gaierror(8)`）；`getaddrinfo` 的 service 字段也走服务表，
> `AI_NUMERICSERV` 拒绝非数字，非 ASCII service 报 `UnicodeEncodeError`。常量补
> `SOCK_RDM`、`SOL_TCP`/`SOL_UDP`/`SOL_IP`、RFC 3542 的 `IPV6_*`、`NI_*` 与 macOS 的
> `TCP_KEEPALIVE`/`TCP_KEEPINTVL`/`TCP_KEEPCNT`。`os.get_inheritable`/`set_inheritable`
> 认识 socket 的独立描述符表，新建 socket 默认不可继承，`dup` 的新号码同样不可继承。
> 结果：`test_socket` 8F/23E → 7F/12E（749 例，505S）；`testCrucialConstants`、`testGetServBy`、
> `test_getnameinfo`、`testGetaddrinfo`、`test_flowinfo`、`testInterpreterCrash`、`InheritanceTest`
> 的 4 条、`test3542SocketOptions`、`test_tcp_keepalive` 转绿。余 3 条引用计数硬墙登记在案：
> `testRefCountGetNameInfo`、`test_dealloc_warn`、`testMakefileCloseSocketDestroy`
> （JVM 无引用计数）。故 FAILED 数不变（仍 FAILED），块数 31 → 19。

| # | 套件 | 状态 | ran | F | E | S |
|---|---|---|---|---|---|---|
| 1 | `test.test___all__` | OK | 1 | 0 | 0 | 0 |
| 2 | `test.test__colorize` | OK | 7 | 0 | 0 | 1 |
| 3 | `test.test__locale` | FAILED | 6 | 3 | 0 | 72 |
| 4 | `test.test__opcode` | FAILED | 7 | 0 | 2 | 0 |
| 5 | `test.test__osx_support` | OK | 16 | 0 | 0 | 0 |
| 6 | `test.test_abc` | OK | 76 | 0 | 0 | 0 |
| 7 | `test.test_abstract_numbers` | OK | 7 | 0 | 0 | 0 |
| 8 | `test.test_annotationlib` | FAILED | 118 | 38 | 34 | 0 |
| 9 | `test.test_apple` | FAILED | 12 | 4 | 0 | 0 |
| 10 | `test.test_argparse` | FAILED | 1654 | 145 | 0 | 1 |
| 11 | `test.test_array` | FAILED | 893 | 14 | 0 | 14 |
| 12 | `test.test_ast` | FAILED | 217 | 1 | 0 | 4 |
| 13 | `test.test_asyncgen` | FAILED | 85 | 13 | 15 | 0 |
| 14 | `test.test_asyncio` | FAILED | 2587 | 72 | 49 | 94 |
| 15 | `test.test_atexit` | OK | 8 | 0 | 0 | 5 |
| 16 | `test.test_audit` | FAILED | 30 | 22 | 0 | 8 |
| 17 | `test.test_augassign` | OK | 7 | 0 | 0 | 0 |
| 18 | `test.test_base64` | OK | 41 | 0 | 0 | 0 |
| 19 | `test.test_baseexception` | OK | 11 | 0 | 0 | 0 |
| 20 | `test.test_bdb` | FAILED | 37 | 17 | 3 | 0 |
| 21 | `test.test_bigaddrspace` | OK | 6 | 0 | 0 | 6 |
| 22 | `test.test_bigmem` | OK | 166 | 0 | 0 | 1 |
| 23 | `test.test_binascii` | FAILED | 93 | 16 | 8 | 17 |
| 24 | `test.test_binop` | OK | 12 | 0 | 0 | 0 |
| 25 | `test.test_bisect` | OK | 46 | 0 | 0 | 0 |
| 26 | `test.test_bool` | FAILED | 31 | 1 | 0 | 0 |
| 27 | `test.test_buffer` | FAILED | 95 | 3 | 6 | 80 |
| 28 | `test.test_bufio` | OK | 4 | 0 | 0 | 0 |
| 29 | `test.test_build_details` | OK | 17 | 0 | 0 | 10 |
| 30 | `test.test_builtin` | FAILED | 147 | 7 | 161 | 8 |
| 31 | `test.test_bz2` | OK | 102 | 0 | 0 | 1 |
| 32 | `test.test_c_locale_coercion` | FAILED | 8 | 52 | 0 | 0 |
| 33 | `test.test_calendar` | OK | 79 | 0 | 0 | 0 |
| 34 | `test.test_call` | FAILED | 189 | 17 | 2 | 131 |
| 35 | `test.test_capi` | FAILED | 134 | 0 | 1 | 133 |
| 36 | `test.test_cext` | OK | 0 | 0 | 0 | 1 |
| 37 | `test.test_charmapcodec` | OK | 4 | 0 | 0 | 0 |
| 38 | `test.test_class` | FAILED | 42 | 1 | 0 | 2 |
| 39 | `test.test_cmath` | OK | 33 | 0 | 0 | 1 |
| 40 | `test.test_cmd` | OK | 5 | 0 | 0 | 1 |
| 41 | `test.test_cmd_line` | FAILED | 79 | 43 | 5 | 11 |
| 42 | `test.test_cmd_line_script` | FAILED | 49 | 27 | 0 | 0 |
| 43 | `test.test_code` | FAILED | 37 | 10 | 143 | 5 |
| 44 | `test.test_code_module` | OK | 18 | 0 | 0 | 0 |
| 45 | `test.test_codeccallbacks` | FAILED | 44 | 16 | 23 | 0 |
| 46 | `test.test_codecencodings_cn` | OK | 76 | 0 | 0 | 2 |
| 47 | `test.test_codecencodings_hk` | OK | 19 | 0 | 0 | 0 |
| 48 | `test.test_codecencodings_iso2022` | OK | 95 | 0 | 0 | 1 |
| 49 | `test.test_codecencodings_jp` | OK | 133 | 0 | 0 | 0 |
| 50 | `test.test_codecencodings_kr` | OK | 57 | 0 | 0 | 0 |
| 51 | `test.test_codecencodings_tw` | OK | 19 | 0 | 0 | 0 |
| 52 | `test.test_codecmaps_cn` | OK | 9 | 0 | 0 | 0 |
| 53 | `test.test_codecmaps_hk` | OK | 3 | 0 | 0 | 0 |
| 54 | `test.test_codecmaps_jp` | OK | 15 | 0 | 0 | 0 |
| 55 | `test.test_codecmaps_kr` | OK | 9 | 0 | 0 | 0 |
| 56 | `test.test_codecmaps_tw` | OK | 6 | 0 | 0 | 0 |
| 57 | `test.test_codecs` | FAILED | 288 | 24 | 13 | 14 |
| 58 | `test.test_codeop` | FAILED | 13 | 8 | 5 | 0 |
| 59 | `test.test_collections` | FAILED | 116 | 2 | 7 | 0 |
| 60 | `test.test_colorsys` | OK | 8 | 0 | 0 | 0 |
| 61 | `test.test_compare` | OK | 16 | 0 | 0 | 0 |
| 62 | `test.test_compile` | FAILED | 185 | 66 | 3 | 33 |
| 63 | `test.test_compiler_assemble` | FAILED | 3 | 0 | 3 | 0 |
| 64 | `test.test_compiler_codegen` | FAILED | 5 | 0 | 5 | 0 |
| 65 | `test.test_complex` | OK | 38 | 0 | 0 | 1 |
| 66 | `test.test_concurrent_futures` | FAILED | 9 | 0 | 9 | 0 |
| 67 | `test.test_configparser` | OK | 383 | 0 | 0 | 5 |
| 68 | `test.test_contains` | FAILED | 4 | 1 | 0 | 0 |
| 69 | `test.test_context` | FAILED | 58 | 4 | 9 | 24 |
| 70 | `test.test_contextlib` | OK | 91 | 0 | 0 | 0 |
| 71 | `test.test_contextlib_async` | FAILED | 58 | 1 | 0 | 0 |
| 72 | `test.test_copy` | OK | 81 | 0 | 0 | 0 |
| 73 | `test.test_copyreg` | OK | 6 | 0 | 0 | 0 |
| 74 | `test.test_coroutines` | FAILED | 100 | 8 | 16 | 3 |
| 75 | `test.test_cprofile` | FAILED | 27 | 2 | 0 | 0 |
| 76 | `test.test_csv` | OK | 134 | 0 | 0 | 4 |
| 77 | `test.test_dataclasses` | FAILED | 280 | 30 | 3 | 1 |
| 78 | `test.test_datetime` | FAILED | 3614 | 17 | 0 | 54 |
| 79 | `test.test_dbm` | OK | 18 | 0 | 0 | 3 |
| 80 | `test.test_dbm_dumb` | OK | 27 | 0 | 0 | 0 |
| 81 | `test.test_decimal` | OK | 584 | 0 | 0 | 201 |
| 82 | `test.test_decorators` | OK | 16 | 0 | 0 | 0 |
| 83 | `test.test_defaultdict` | FAILED | 13 | 3 | 7 | 0 |
| 84 | `test.test_deque` | FAILED | 82 | 1 | 0 | 1 |
| 85 | `test.test_descr` | FAILED | 163 | 4 | 4 | 8 |
| 86 | `test.test_descrtut` | OK | 8 | 0 | 0 | 0 |
| 87 | `test.test_dict` | FAILED | 122 | 2 | 4 | 0 |
| 88 | `test.test_dictcomps` | FAILED | 10 | 3 | 0 | 0 |
| 89 | `test.test_dictviews` | FAILED | 16 | 0 | 2 | 0 |
| 90 | `test.test_difflib` | OK | 59 | 0 | 0 | 0 |
| 91 | `test.test_doctest` | FAILED | 73 | 9 | 0 | 0 |
| 92 | `test.test_docxmlrpc` | OK | 9 | 0 | 0 | 0 |
| 93 | `test.test_dtrace` | OK | 0 | 0 | 0 | 5 |
| 94 | `test.test_dynamic` | FAILED | 11 | 1 | 2 | 0 |
| 95 | `test.test_dynamicclassattribute` | OK | 12 | 0 | 0 | 1 |
| 96 | `test.test_eintr` | OK | 1 | 0 | 0 | 1 |
| 97 | `test.test_email` | FAILED | 1809 | 684 | 153 | 1 |
| 98 | `test.test_ensurepip` | OK | 32 | 0 | 0 | 0 |
| 99 | `test.test_enum` | FAILED | 1081 | 6 | 4 | 4 |
| 100 | `test.test_enumerate` | FAILED | 105 | 7 | 1 | 0 |
| 101 | `test.test_eof` | FAILED | 6 | 3 | 0 | 0 |
| 102 | `test.test_errno` | OK | 3 | 0 | 0 | 0 |
| 103 | `test.test_except_star` | OK | 60 | 0 | 0 | 0 |
| 104 | `test.test_exception_group` | OK | 53 | 0 | 0 | 0 |
| 105 | `test.test_exception_hierarchy` | OK | 16 | 0 | 0 | 1 |
| 106 | `test.test_exception_variations` | OK | 30 | 0 | 0 | 0 |
| 107 | `test.test_exceptions` | FAILED | 113 | 33 | 1 | 13 |
| 108 | `test.test_extcall` | OK | 1 | 0 | 0 | 0 |
| 109 | `test.test_file` | FAILED | 36 | 1 | 1 | 2 |
| 110 | `test.test_file_eintr` | FAILED | 18 | 3 | 15 | 0 |
| 111 | `test.test_filecmp` | OK | 16 | 0 | 0 | 0 |
| 112 | `test.test_fileinput` | OK | 57 | 0 | 0 | 0 |
| 113 | `test.test_fileio` | FAILED | 100 | 13 | 4 | 3 |
| 114 | `test.test_fileutils` | OK | 1 | 0 | 0 | 0 |
| 115 | `test.test_finalization` | FAILED | 18 | 13 | 0 | 5 |
| 116 | `test.test_float` | OK | 54 | 0 | 0 | 2 |
| 117 | `test.test_flufl` | FAILED | 4 | 2 | 2 | 0 |
| 118 | `test.test_fnmatch` | OK | 24 | 0 | 0 | 0 |
| 119 | `test.test_format` | FAILED | 19 | 1 | 5 | 2 |
| 120 | `test.test_fractions` | OK | 50 | 0 | 0 | 0 |
| 121 | `test.test_frame` | FAILED | 61 | 6 | 12 | 9 |
| 122 | `test.test_frozen` | FAILED | 3 | 0 | 3 | 0 |
| 123 | `test.test_ftplib` | OK | 96 | 0 | 0 | 1 |
| 124 | `test.test_funcattrs` | FAILED | 38 | 9 | 7 | 0 |
| 125 | `test.test_functools` | FAILED | 325 | 21 | 15 | 1 |
| 126 | `test.test_future_stmt` | FAILED | 31 | 1 | 0 | 0 |
| 127 | `test.test_gc` | FAILED | 59 | 34 | 7 | 7 |
| 128 | `test.test_generator_stop` | OK | 2 | 0 | 0 | 0 |
| 129 | `test.test_generators` | FAILED | 59 | 4 | 2 | 1 |
| 130 | `test.test_genericalias` | FAILED | 37 | 0 | 22 | 0 |
| 131 | `test.test_genericclass` | FAILED | 22 | 1 | 0 | 1 |
| 132 | `test.test_genericpath` | OK | 25 | 0 | 0 | 2 |
| 133 | `test.test_genexps` | FAILED | 1 | 1 | 0 | 0 |
| 134 | `test.test_getopt` | OK | 10 | 0 | 0 | 1 |
| 135 | `test.test_getpass` | FAILED | 24 | 0 | 5 | 0 |
| 136 | `test.test_gettext` | OK | 74 | 0 | 0 | 0 |
| 137 | `test.test_glob` | OK | 24 | 0 | 0 | 2 |
| 138 | `test.test_global` | OK | 20 | 0 | 0 | 0 |
| 139 | `test.test_grammar` | FAILED | 75 | 17 | 2 | 0 |
| 140 | `test.test_graphlib` | OK | 17 | 0 | 0 | 0 |
| 141 | `test.test_gzip` | FAILED | 76 | 1 | 0 | 0 |
| 142 | `test.test_hash` | FAILED | 30 | 10 | 3 | 10 |
| 143 | `test.test_hashlib` | OK | 90 | 0 | 0 | 6 |
| 144 | `test.test_heapq` | OK | 69 | 0 | 0 | 0 |
| 145 | `test.test_hmac` | OK | 146 | 0 | 0 | 3 |
| 146 | `test.test_html` | OK | 2 | 0 | 0 | 0 |
| 147 | `test.test_htmlparser` | FAILED | 68 | 0 | 1 | 0 |
| 148 | `test.test_http_cookiejar` | OK | 81 | 0 | 0 | 0 |
| 149 | `test.test_http_cookies` | FAILED | 33 | 0 | 2 | 0 |
| 150 | `test.test_httplib` | OK | 148 | 0 | 0 | 1 |
| 151 | `test.test_httpservers` | FAILED | 93 | 0 | 1 | 4 |
| 152 | `test.test_imaplib` | OK | 234 | 0 | 0 | 0 |
| 153 | `test.test_importlib` | OK | 335 | 0 | 0 | 38 |
| 154 | `test.test_index` | FAILED | 55 | 1 | 0 | 0 |
| 155 | `test.test_inspect` | FAILED | 363 | 64 | 427 | 8 |
| 156 | `test.test_int` | FAILED | 52 | 3 | 0 | 5 |
| 157 | `test.test_int_literal` | OK | 6 | 0 | 0 | 0 |
| 158 | `test.test_interpreters` | OK | 5 | 0 | 0 | 5 |
| 159 | `test.test_io` | FAILED | 675 | 72 | 57 | 20 |
| 160 | `test.test_ipaddress` | OK | 211 | 0 | 0 | 0 |
| 161 | `test.test_isinstance` | FAILED | 23 | 0 | 14 | 0 |
| 162 | `test.test_iter` | FAILED | 57 | 8 | 8 | 0 |
| 163 | `test.test_iterlen` | FAILED | 22 | 4 | 1 | 0 |
| 164 | `test.test_itertools` | FAILED | 136 | 7 | 4 | 4 |
| 165 | `test.test_json` | OK | 225 | 0 | 0 | 1 |
| 166 | `test.test_keyword` | OK | 11 | 0 | 0 | 0 |
| 167 | `test.test_keywordonlyarg` | FAILED | 11 | 1 | 0 | 0 |
| 168 | `test.test_largefile` | OK | 16 | 0 | 0 | 6 |
| 169 | `test.test_linecache` | OK | 36 | 0 | 0 | 0 |
| 170 | `test.test_list` | FAILED | 68 | 1 | 2 | 1 |
| 171 | `test.test_listcomps` | FAILED | 66 | 3 | 7 | 0 |
| 172 | `test.test_lltrace` | OK | 3 | 0 | 0 | 3 |
| 173 | `test.test_locale` | OK | 66 | 0 | 0 | 1 |
| 174 | `test.test_logging` | FAILED | 279 | 4 | 3 | 10 |
| 175 | `test.test_longexp` | OK | 1 | 0 | 0 | 0 |
| 176 | `test.test_lzma` | FAILED | 121 | 2 | 0 | 1 |
| 177 | `test.test_mailbox` | FAILED | 378 | 4 | 0 | 5 |
| 178 | `test.test_math` | FAILED | 89 | 52 | 0 | 0 |
| 179 | `test.test_math_property` | OK | 2 | 0 | 0 | 2 |
| 180 | `test.test_memoryio` | FAILED | 188 | 18 | 44 | 2 |
| 181 | `test.test_memoryview` | FAILED | 171 | 0 | 20 | 20 |
| 182 | `test.test_metaclass` | OK | 1 | 0 | 0 | 0 |
| 183 | `test.test_mimetypes` | OK | 46 | 0 | 0 | 3 |
| 184 | `test.test_minidom` | FAILED | 133 | 0 | 98 | 0 |
| 185 | `test.test_mmap` | FAILED | 53 | 0 | 2 | 11 |
| 186 | `test.test_module` | FAILED | 39 | 5 | 2 | 0 |
| 187 | `test.test_modulefinder` | FAILED | 17 | 0 | 17 | 0 |
| 188 | `test.test_monitoring` | FAILED | 89 | 79 | 0 | 0 |
| 189 | `test.test_multibytecodec` | OK | 39 | 0 | 0 | 1 |
| 190 | `test.test_multiprocessing_forkserver` | OK | 4 | 0 | 0 | 4 |
| 191 | `test.test_multiprocessing_spawn` | OK | 4 | 0 | 0 | 4 |
| 192 | `test.test_named_expressions` | FAILED | 74 | 8 | 0 | 0 |
| 193 | `test.test_netrc` | OK | 24 | 0 | 0 | 2 |
| 194 | `test.test_ntpath` | FAILED | 108 | 1 | 1 | 26 |
| 195 | `test.test_nturl2path` | OK | 6 | 0 | 0 | 0 |
| 196 | `test.test_numeric_tower` | OK | 9 | 0 | 0 | 0 |
| 197 | `test.test_opcache` | FAILED | 73 | 40 | 11 | 0 |
| 198 | `test.test_opcodes` | OK | 8 | 0 | 0 | 0 |
| 199 | `test.test_operator` | OK | 112 | 0 | 0 | 0 |
| 200 | `test.test_optimizer` | OK | 6 | 0 | 0 | 1 |
| 201 | `test.test_optparse` | FAILED | 154 | 0 | 1 | 1 |
| 202 | `test.test_ordered_dict` | FAILED | 299 | 27 | 54 | 0 |
| 203 | `test.test_os` | FAILED | 385 | 2 | 1 | 176 |
| 204 | `test.test_osx_env` | OK | 1 | 0 | 0 | 0 |
| 205 | `test.test_pathlib` | FAILED | 1369 | 5 | 22 | 412 |
| 206 | `test.test_patma` | FAILED | 328 | 58 | 8 | 0 |
| 207 | `test.test_pdb` | FAILED | 215 | 133 | 6 | 1 |
| 208 | `test.test_peepholer` | FAILED | 142 | 97 | 6460 | 0 |
| 209 | `test.test_peg_generator` | OK | 4 | 0 | 0 | 4 |
| 210 | `test.test_pep646_syntax` | FAILED | 1 | 1 | 0 | 0 |
| 211 | `test.test_pickle` | FAILED | 1014 | 29 | 0 | 51 |
| 212 | `test.test_picklebuffer` | FAILED | 9 | 0 | 1 | 3 |
| 213 | `test.test_pickletools` | OK | 190 | 0 | 0 | 13 |
| 214 | `test.test_pkg` | OK | 8 | 0 | 0 | 0 |
| 215 | `test.test_platform` | FAILED | 39 | 0 | 1 | 3 |
| 216 | `test.test_plistlib` | OK | 71 | 0 | 0 | 0 |
| 217 | `test.test_popen` | OK | 5 | 0 | 0 | 0 |
| 218 | `test.test_poplib` | OK | 71 | 0 | 0 | 0 |
| 219 | `test.test_positional_only_arg` | FAILED | 28 | 4 | 0 | 0 |
| 220 | `test.test_posix` | FAILED | 180 | 19 | 0 | 130 |
| 221 | `test.test_posixpath` | OK | 94 | 0 | 0 | 7 |
| 222 | `test.test_pow` | OK | 7 | 0 | 0 | 0 |
| 223 | `test.test_pprint` | FAILED | 45 | 2 | 3 | 0 |
| 224 | `test.test_print` | OK | 9 | 0 | 0 | 0 |
| 225 | `test.test_profile` | OK | 7 | 0 | 0 | 0 |
| 226 | `test.test_property` | FAILED | 31 | 5 | 2 | 2 |
| 227 | `test.test_pstats` | OK | 13 | 0 | 0 | 0 |
| 228 | `test.test_pty` | FAILED | 6 | 0 | 4 | 1 |
| 229 | `test.test_pulldom` | FAILED | 11 | 3 | 4 | 0 |
| 230 | `test.test_py_compile` | FAILED | 34 | 4 | 6 | 0 |
| 231 | `test.test_pydoc` | FAILED | 121 | 23 | 11 | 8 |
| 232 | `test.test_pyexpat` | FAILED | 86 | 14 | 2 | 17 |
| 233 | `test.test_pyrepl` | FAILED | 62 | 0 | 6 | 15 |
| 234 | `test.test_queue` | OK | 164 | 0 | 0 | 6 |
| 235 | `test.test_quopri` | OK | 11 | 0 | 0 | 0 |
| 236 | `test.test_raise` | FAILED | 37 | 1 | 2 | 0 |
| 237 | `test.test_random` | FAILED | 116 | 2 | 4 | 3 |
| 238 | `test.test_range` | FAILED | 29 | 1 | 0 | 0 |
| 239 | `test.test_re` | FAILED | 166 | 21 | 12 | 4 |
| 240 | `test.test_repl` | FAILED | 18 | 15 | 1 | 1 |
| 241 | `test.test_reprlib` | FAILED | 33 | 1 | 0 | 2 |
| 242 | `test.test_resource` | OK | 13 | 0 | 0 | 3 |
| 243 | `test.test_richcmp` | OK | 11 | 0 | 0 | 0 |
| 244 | `test.test_rlcompleter` | FAILED | 11 | 0 | 1 | 0 |
| 245 | `test.test_robotparser` | OK | 110 | 0 | 0 | 0 |
| 246 | `test.test_runpy` | FAILED | 40 | 0 | 12 | 0 |
| 247 | `test.test_sax` | FAILED | 191 | 3 | 0 | 1 |
| 248 | `test.test_sched` | OK | 11 | 0 | 0 | 0 |
| 249 | `test.test_scope` | FAILED | 41 | 3 | 3 | 0 |
| 250 | `test.test_script_helper` | OK | 10 | 0 | 0 | 0 |
| 251 | `test.test_secrets` | OK | 11 | 0 | 0 | 0 |
| 252 | `test.test_select` | FAILED | 6 | 1 | 1 | 1 |
| 253 | `test.test_selectors` | OK | 121 | 0 | 0 | 89 |
| 254 | `test.test_set` | FAILED | 630 | 4 | 6 | 0 |
| 255 | `test.test_setcomps` | FAILED | 2 | 2 | 0 | 0 |
| 256 | `test.test_shelve` | FAILED | 182 | 12 | 0 | 0 |
| 257 | `test.test_shlex` | OK | 45 | 0 | 0 | 0 |
| 258 | `test.test_shutil` | FAILED | 225 | 0 | 8 | 81 |
| 259 | `test.test_signal` | FAILED | 57 | 9 | 3 | 38 |
| 260 | `test.test_site` | FAILED | 43 | 7 | 0 | 4 |
| 261 | `test.test_slice` | OK | 11 | 0 | 0 | 0 |
| 262 | `test.test_smtplib` | OK | 85 | 0 | 0 | 0 |
| 263 | `test.test_smtpnet` | OK | 8 | 0 | 0 | 0 |
| 264 | `test.test_socket` | FAILED | 749 | 7 | 12 | 505 |
| 265 | `test.test_socketserver` | FAILED | 27 | 0 | 2 | 7 |
| 266 | `test.test_sort` | FAILED | 21 | 1 | 0 | 0 |
| 267 | `test.test_source_encoding` | OK | 94 | 0 | 0 | 1 |
| 268 | `test.test_ssl` | FAILED | 207 | 41 | 27 | 33 |
| 269 | `test.test_stat` | OK | 22 | 0 | 0 | 2 |
| 270 | `test.test_statistics` | OK | 400 | 0 | 0 | 0 |
| 271 | `test.test_str` | FAILED | 139 | 7 | 2 | 7 |
| 272 | `test.test_strftime` | FAILED | 4 | 1 | 0 | 0 |
| 273 | `test.test_string` | FAILED | 55 | 0 | 2 | 0 |
| 274 | `test.test_string_literals` | FAILED | 20 | 5 | 0 | 0 |
| 275 | `test.test_stringprep` | OK | 1 | 0 | 0 | 0 |
| 276 | `test.test_strptime` | FAILED | 57 | 28 | 80 | 48 |
| 277 | `test.test_strtod` | OK | 9 | 0 | 0 | 1 |
| 278 | `test.test_struct` | FAILED | 44 | 9 | 7 | 2 |
| 279 | `test.test_structseq` | OK | 25 | 0 | 0 | 0 |
| 280 | `test.test_subclassinit` | FAILED | 17 | 0 | 2 | 0 |
| 281 | `test.test_sundry` | OK | 1 | 0 | 0 | 0 |
| 282 | `test.test_super` | FAILED | 40 | 1 | 5 | 0 |
| 283 | `test.test_support` | FAILED | 72 | 23 | 0 | 4 |
| 284 | `test.test_symtable` | OK | 36 | 0 | 0 | 0 |
| 285 | `test.test_syntax` | FAILED | 48 | 32 | 4 | 0 |
| 286 | `test.test_sys` | FAILED | 103 | 13 | 5 | 35 |
| 287 | `test.test_sys_setprofile` | FAILED | 29 | 2 | 0 | 0 |
| 288 | `test.test_sys_settrace` | FAILED | 448 | 6 | 0 | 10 |
| 289 | `test.test_sysconfig` | FAILED | 39 | 5 | 1 | 5 |
| 290 | `test.test_tabnanny` | OK | 20 | 0 | 0 | 0 |
| 291 | `test.test_tarfile` | FAILED | 768 | 9 | 1 | 39 |
| 292 | `test.test_tempfile` | FAILED | 121 | 4 | 55 | 9 |
| 293 | `test.test_termios` | OK | 21 | 0 | 0 | 18 |
| 294 | `test.test_textwrap` | OK | 68 | 0 | 0 | 0 |
| 295 | `test.test_thread` | FAILED | 35 | 0 | 3 | 2 |
| 296 | `test.test_thread_local_bytecode` | OK | 6 | 0 | 0 | 6 |
| 297 | `test.test_threadedtempfile` | OK | 1 | 0 | 0 | 1 |
| 298 | `test.test_threading` | FAILED | 230 | 15 | 11 | 26 |
| 299 | `test.test_threading_local` | FAILED | 22 | 1 | 1 | 2 |
| 300 | `test.test_time` | FAILED | 64 | 2 | 0 | 17 |
| 301 | `test.test_timeit` | OK | 41 | 0 | 0 | 0 |
| 302 | `test.test_timeout` | OK | 14 | 0 | 0 | 1 |
| 303 | `test.test_tokenize` | OK | 132 | 0 | 0 | 0 |
| 304 | `test.test_tomllib` | OK | 18 | 0 | 0 | 0 |
| 305 | `test.test_tools` | OK | 8 | 0 | 0 | 8 |
| 306 | `test.test_trace` | FAILED | 27 | 3 | 6 | 0 |
| 307 | `test.test_traceback` | FAILED | 377 | 52 | 92 | 134 |
| 308 | `test.test_tstring` | FAILED | 17 | 14 | 0 | 0 |
| 309 | `test.test_tty` | OK | 4 | 0 | 0 | 4 |
| 310 | `test.test_tuple` | FAILED | 39 | 6 | 1 | 0 |
| 311 | `test.test_type_aliases` | FAILED | 31 | 14 | 139 | 0 |
| 312 | `test.test_type_annotations` | FAILED | 49 | 11 | 10 | 0 |
| 313 | `test.test_type_comments` | FAILED | 18 | 14 | 0 | 1 |
| 314 | `test.test_type_params` | FAILED | 109 | 3 | 15 | 0 |
| 315 | `test.test_typechecks` | OK | 6 | 0 | 0 | 0 |
| 316 | `test.test_types` | OK | 128 | 0 | 0 | 2 |
| 317 | `test.test_typing` | FAILED | 715 | 108 | 323 | 0 |
| 318 | `test.test_ucn` | FAILED | 18 | 0 | 9 | 1 |
| 319 | `test.test_unary` | OK | 6 | 0 | 0 | 0 |
| 320 | `test.test_unicode_file` | OK | 2 | 0 | 0 | 0 |
| 321 | `test.test_unicode_file_functions` | OK | 30 | 0 | 0 | 10 |
| 322 | `test.test_unicode_identifiers` | OK | 3 | 0 | 0 | 0 |
| 323 | `test.test_unicodedata` | FAILED | 61 | 4 | 18 | 0 |
| 324 | `test.test_unittest` | FAILED | 952 | 19 | 224 | 4 |
| 325 | `test.test_univnewlines` | FAILED | 34 | 1 | 0 | 0 |
| 326 | `test.test_unpack` | OK | 2 | 0 | 0 | 0 |
| 327 | `test.test_unpack_ex` | FAILED | 1 | 1 | 0 | 0 |
| 328 | `test.test_unparse` | FAILED | 79 | 3 | 3 | 0 |
| 329 | `test.test_urllib` | OK | 106 | 0 | 0 | 2 |
| 330 | `test.test_urllib2` | OK | 84 | 0 | 0 | 1 |
| 331 | `test.test_urllib2_localnet` | OK | 21 | 0 | 0 | 0 |
| 332 | `test.test_urllib2net` | OK | 16 | 0 | 0 | 1 |
| 333 | `test.test_urllib_response` | OK | 4 | 0 | 0 | 0 |
| 334 | `test.test_urllibnet` | OK | 12 | 0 | 0 | 1 |
| 335 | `test.test_urlparse` | FAILED | 77 | 0 | 1 | 5 |
| 336 | `test.test_userdict` | FAILED | 28 | 1 | 0 | 0 |
| 337 | `test.test_userlist` | FAILED | 54 | 2 | 5 | 0 |
| 338 | `test.test_userstring` | OK | 71 | 0 | 0 | 2 |
| 339 | `test.test_utf8_mode` | OK | 12 | 0 | 0 | 1 |
| 340 | `test.test_utf8source` | FAILED | 3 | 0 | 1 | 0 |
| 341 | `test.test_uuid` | OK | 120 | 0 | 0 | 18 |
| 342 | `test.test_venv` | FAILED | 42 | 0 | 1 | 10 |
| 343 | `test.test_warnings` | FAILED | 201 | 6 | 0 | 8 |
| 344 | `test.test_wave` | OK | 113 | 0 | 0 | 0 |
| 345 | `test.test_weakref` | FAILED | 139 | 27 | 13 | 2 |
| 346 | `test.test_weakset` | FAILED | 46 | 9 | 1 | 0 |
| 347 | `test.test_webbrowser` | OK | 58 | 0 | 0 | 4 |
| 348 | `test.test_with` | FAILED | 54 | 1 | 0 | 0 |
| 349 | `test.test_wsgiref` | OK | 45 | 0 | 0 | 1 |
| 350 | `test.test_xml_dom_minicompat` | FAILED | 11 | 0 | 2 | 0 |
| 351 | `test.test_xml_dom_xmlbuilder` | FAILED | 4 | 0 | 2 | 0 |
| 352 | `test.test_xml_etree` | OK | 233 | 0 | 0 | 7 |
| 353 | `test.test_xml_etree_c` | OK | 250 | 0 | 0 | 8 |
| 354 | `test.test_xmlrpc` | OK | 94 | 0 | 0 | 0 |
| 355 | `test.test_xpickle` | FAILED | 928 | 0 | 176 | 58 |
| 356 | `test.test_yield_from` | FAILED | 43 | 0 | 1 | 0 |
| 357 | `test.test_zipapp` | OK | 36 | 0 | 0 | 0 |
| 358 | `test.test_zipfile` | OK | 388 | 0 | 0 | 3 |
| 359 | `test.test_zipfile64` | OK | 4 | 0 | 0 | 0 |
| 360 | `test.test_zipimport` | crash | 0 | 0 | 0 | 0 |
| 361 | `test.test_zipimport_support` | FAILED | 4 | 2 | 1 | 0 |
| 362 | `test.test_zlib` | FAILED | 79 | 2 | 3 | 2 |
| 363 | `test.test_zoneinfo` | OK | 277 | 0 | 0 | 30 |
