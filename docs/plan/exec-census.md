# regrtest 执行级普查（2026-12-05 重建）

> 本文件是单一权威数据，旧表的逐行累加已作废。口径：参考 CPython 3.14.10 的 `test` 包共 433 个模块，先逐个在 `jy3` 下导入（`import test.<name>`，独立进程），导入 ok 的 370 套逐个执行
> `jy3 -m unittest test.<name>`；cwd 为一次性临时目录，`PYTHONPATH` 指向参考 stdlib，
> `JY3_OPTS=-Xmx1g`，4 个并发，单套超时 600s。`elapsed` 是该进程墙钟（含 JVM 启动）。
> 状态：`OK`；`FAILED`（括号内为 unittest 汇总的 failures/errors/skipped，列 F/E/S 同源）；
> `timeout` 为 600s 内未打印汇总；`crash` 为 Java 层终止（`jy3: internal error`、
> `Exception in thread "..."` 带 `java.*`/`org.python.*` 栈、`OutOfMemoryError`）；
> `no-summary` 为无汇总且无 Java 终止标记。测试线程自己的 Python traceback 不计 crash。
> 计数取每份输出的最后一条 `Ran ... / OK|FAILED`（父进程汇总），避免被子进程捕获的
> “Ran 1 test”覆盖。timeout/crash 另以 1200/600/300s 串行复跑，结果并入本表。
> 切片 45 后，`test_unittest`/`test_threadsignals`/`test_signal` 用安装后的运行时
> 复跑，表内为复跑值；切片 46 后 `test_c_locale_coercion` 同样复跑（52 块→OK）。
> 切片 47 后 `test_sys_settrace`/`test_compile`/`test_dis`/`test_exceptions`，切片 48 后
> `test_asyncgen`/`test_asyncio`/`test_coroutines`/`test_contextlib_async`/`test_builtin`，
> 切片 49 后 `test_support`/`test_cmd_line`/`test_cmd_line_script`/`test_venv`/
> `test_cprofile`/`test_sys`，切片 50 后 `test_fileio`，切片 51 后 `test_tempfile`/
> `test_shutil`/`test_os` 再次复跑，切片 52 后 `test_binascii`，切片 53 后
> `test_struct`，切片 54 后 `test_audit`/`test_cmd_line`/`test_cmd_line_script`，
> 切片 55 后 `test_cmd_line` 再次复跑，切片 56 后同一套件按帮助面、切片 57 后按
> `os._exit`、切片 58 后按 `-c` 去缩进与 `-i -m`、切片 59 后按 `-X cpu_count`、
> 切片 60 后按标准流 encoding/codec 与 displayhook 回退、切片 61 后按目录/ZIP 与缓存入口、
> 切片 62 后按交互式源码登记、切片 63 后按顶层诊断源码与 NUL/转义位置、切片 64 后按
> `warnings.warn` 的 `stacklevel=0`、切片 65 后按可重入 `detach`、切片 66 后按 IOBase
> 迭代与 `os.readinto`、切片 67 后按注册文本 codec、切片 68 后按审计 hook 管理、切片 69
> 后按模块审计事件、切片 71 后按导入缓存失效、pyc 头检查与 UTF-7 源码、切片 72 后按 `_ssl`
> 静态类型协议、切片 73 后按 `unicodedata` 全属性面、切片 74 后按 `_collections._tuplegetter`、
> 切片 75 后按 `FrameLocalsProxy` 映射面、切片 76 后按 PEP 688 `__buffer__` 与 BytesIO
> 活导出再复跑，表内为复跑值；切片 83 后 `test_call`／`test_dataclasses`／
> `test_binascii` 再次复跑，切片 84 后 `test_apple` 再次复跑，切片 85 后 `test_doctest`
> 转 OK 并复跑 `test_compile`／`test_bdb`／`test_code`／`test_trace`／
> `test_frame`／`test_sys_settrace`／`test_traceback`／`test_exceptions`／`test_dis`，
> 切片 86 后 `test_enum` 转 OK 并复跑 `test_str`／`test_inspect`／`test_frame`／
> `test_class`／`test_descr`／`test_types`／`test_annotationlib`／`test_dataclasses`／
> `test_int`／`test_bool`／`test_format`，切片 87 后 `test_argparse`／
> `test_zipimport_support` 转 OK 并复跑 `test_cmd_line_script`／`test_runpy`／
> `test_cmd_line`，切片 88 后 `test_email` 复跑并复跑 `test_codecs`，切片 89 后
> `test_isinstance` 转 OK 并复跑 `test_typing`／`test_abc`／`test_collections`／
> `test_class`／`test_descr`／`test_enum`／`test_builtin`，表内为复跑值；切片 90 后
> `test_property` 转 OK 并复跑 `test_descr`／`test_funcattrs`／`test_abc`／`test_class`／
> `test_types`／`test_inspect`／`test_enum`，表内为复跑值；切片 91 后 `test_pprint`
> 转 OK 并复跑 `test_descr`／`test_class`／`test_types`／`test_dict`／`test_list`／
> `test_tuple`／`test_set`／`test_collections`／`test_copy`／`test_reprlib`／
> `test_weakref`，表内为复跑值；切片 93 后 `test_yield_from` 转 OK 并复跑
> `test_generators`／`test_coroutines`／`test_asyncgen`／`test_contextlib_async`／
> `test_exceptions`／`test_generator_stop`，表内为复跑值；切片 95 后 `test_funcattrs`
> 转 OK 并复跑 `test_types`／`test_inspect`／`test_functools`／`test_descr`／`test_code`／
> `test_scope`／`test_super`，表内为复跑值；切片 96 后 `test_threading_local` 转 OK 并复跑
> `test_threading`／`test_thread`／`test_concurrent_futures`，表内为复跑值；切片 97 后
> `test_functools` 复跑（12→4 块）并复跑 `test_typing`／`test_annotationlib`／`test_enum`／
> `test_compare`／`test_class`／`test_descr`／`test_inspect`／`test_types`／
> `test_funcattrs`／`test_sys`，表内为复跑值；切片 98 后 `test_mailbox`／`test_unparse`
> 转 OK 并复跑 `test_logging`／`test_fstring`／`test_ast`／`test_compile`／`test_io`／
> `test_fileio`，表内为复跑值；切片 99 后 `test_exceptions` 复跑（16→6 块）并复跑
> `test_fstring`／`test_unparse`／`test_ast`／`test_compile`／`test_syntax`／
> `test_grammar`，表内为复跑值；切片 100 后 `test_random` 复跑（6→1 块）并复跑
> `test_generators`／`test_asyncgen`，表内为复跑值；切片 101 后 `test_re` 复跑
> （33→16 块）；切片 102 后 `test_inspect` 复跑（32→26 块），切片 103 后
> `test_inspect` 复跑（26→13 块）、`test_collections` 复跑（2→1 块）；切片 104 后
> `test_time` 与 `test_xml_dom_minicompat` 转 OK（各 2、1 块清零）、`test_select` 复跑
> （2→1 块）；切片 105 后 `test_frame` 复跑（4→3 块）、切片 106 后 `test_exceptions`
> 复跑（6→4 块），表内为复跑值；切片 107 后 `test_fileio` 转 OK，并复跑 `test_io`／
> `test_buffer`／`test_struct`／`test_mmap`，表内为复跑值（`test_io` 39 块、`test_buffer`
> 8 块）；切片 108 后 `test_httpservers` 转 OK，并复跑 `test_builtin`／`test_posix`／
> `test_httpservers` 与本轮抽检的 `test_asyncio`（87 块）／`test_exceptions`（2 块）／
> `test_gc`（37 块）／`test_finalization`（1 块）／`test_ordered_dict`（23 块）／
> `test_pickle`（28 块）／`test_memoryio`（7 块）／`test_ssl`（46 块）等，表内为复跑值。
> 切片 109/110/111 后 `test_marshal` 复跑（35→21→1 块），表内为复跑值（F/E=1/0）。
> 切片 112 后 `test_builtin`（2→1 块）、`test_compile`（29→28）、`test_peepholer`
> （96→94）复跑，表内为复跑值；`test_code`（8F/142E）与 `test_dis`（83F）不变。
> 切片 113 后 `test_site` 6→**0** 转 OK（`._pth`/`PYTHONNOUSERSITE`/惰性 `atexit`/`_sre`/
> `_abc` 自带 `WeakSet`），并复跑 `test_abc`（OK）、`test_atexit`（OK）、`test_importlib`（OK）、
> `test_builtin`（1 块）、`test_sys`（11F/5E）、`test_re`（12F/4E）；表内为复跑值。
> 切片 114 后 `test_io` 的增量 codec 族（`test_seek_and_tell`/`test_multibyte_seek_and_tell`/
> `test_reentrant_seek_during_tell`）转 ok，块数仍 39（28F/11E/20S），余项全为析构/GC/
> `getsizeof`/关机输出硬墙；`test_codecs`（24F/8E）与 `test_unicodedata`（4F）不变。
> 切片 115 后 `test_posix` 19→**17 块**（`test_osexlock`/`test_osshlock` 转 ok；余 17 块为
> `TestPosixWeaklinking` 的 `_have_functions` 能力模型硬墙）；`test_os`（2F/1E）不变。
> 切片 116 后 `test_codecs` 32→**16 块**（24F/8E→10F/6E；UTF-7 代理对/移位、`unicode_escape`
> 与 `raw_unicode_escape` 的 `final` 缺省与 `str` 入参、无效转义告警、`escape_decode` 行连接
> 均已收口；余 10F 为 UTF-16 代理对同一性硬墙，5E 为增量解码续读，1E 为 `readbuffer_encode`
> 的 `array.array` 缓冲），表内为复跑值；`test_pickletools`/`test_ucn`/`test_source_encoding` 仍 OK。
> 切片 117 后 `test_codecs` 16→**10 块**（10F/6E→10F/0E；增量 UTF-16 携留高位代理、
> 非 final 的 `ED A0..BF` 截断代理三元组携留、`readbuffer_encode` 的缓冲协议均已收口；
> 余 10F 全为 §3.28 代理对同一性硬墙），表内为复跑值；`test_io`（28F/11E）、
> `test_buffer`（5F/3E）、`test_memoryio`（2F/5E）、`test_struct`（3F/2E）与 `test_fileio`（OK）不变。
> 切片 118 后 `test_tarfile` 11→**1 块**（0F/11E→0F/1E；`BufferedReader.readable()` 改为只问 raw，
> 10 个 `test_extractfile_attrs` 清零；余 1E 是 `os.pathconf_names`/`os.pathconf` 缺口），表内为复跑值；
> `test_io`（28F/11E）、`test_bufio`（OK）、`test_fileio`（OK）、`test_buffer`（5F/3E）、
> `test_memoryio`（2F/5E）不变。
> 切片 119 后 `test_socket` 19→**11 块**（7F/12E→7F/4E；挂起连接上的 `getsockname()` 先
> `finishConnect()`、负 `fileno` 报 `ValueError`；`test_socketserver` 2E、`test_httpservers` OK、
> `test_ssl` 35F/11E 不变），表内为复跑值。
> 切片 120 后 `test_str` 8→**6 块**（7F/1E→6F/0E；`str.format` 的键扫描/嵌套规格/大索引与
> `%c` 的 `%T` 名收口），`test_codeccallbacks` 11→**9 块**（4F/5E，转义解码接受缓冲；余项
> 全为代理对同一性硬墙），`test_descr` 6→**4 块**（1F/3E），`test_class` 1F→**OK**，
> `test_format`（19 例）仍 OK；`test_codecs`（10F）、`test_tarfile`（1E）不变。表内为复跑值。
> 切片 121 后 `test_tempfile` 10→**5 块**（4F/6E→3F/2E；名字被 unlink 的打开描述符上
> `fstat` 改按句柄合成 stat，`SpooledTemporaryFile` 的 5 个块清零；余项为析构/GC/引用计数
> 与 `dir_fd` 硬墙），表内为复跑值；`test_fileio`、`test_file` 仍 OK，`test_os`（2F/1E）不变。
> 切片 122 后 `test_module` 5→**3 块**（3F/2E→2F/1E；模块类型补上自带的 `__doc__`，
> 其子类的 `__slots__` 写入改走描述符；余项为 `__del__` GC、关机输出与 `NamespaceLoader`），
> 表内为复跑值；`test_types`、`test_class` 仍 OK，`test_descr`（1F/3E）不变。
> 切片 123 后 `test_dynamic` 2→**OK**（1F/1E；函数帧的 `f_builtins` 在建立时定下，
> 不再现查 `globals["__builtins__"]`），同时复核 `test_file` 0F/1E→**OK**、
> `test_scope` 1F→**OK**（两者均为此前切片收口，本次复跑确认），表内为复跑值；
> `test_builtin`（1F）、`test_funcattrs`（OK）不变。
> 切片 124 后 `test_getpass` 5→**OK**（0F/5E；`types.MethodType` 不在构造时读
> `__qualname__`/`__name__`，改为读时转调被包裹的 callable），表内为复跑值；
> `test_types`、`test_funcattrs` 仍 OK，`test_call`（2F/1E）、`test_descr`（1F/3E）不变。
> 切片 125 后 `test_ntpath` 1→**OK**（0F/1E；unlinked 描述符的合成 stat 用句柄身份作
> `st_ino`，`sameopenfile` 不再把两个临时文件认成同一个），表内为复跑值；
> `test_tempfile`（3F/2E）、`test_os`（2F/1E）、`test_posix`（17F）不变。
> 切片 126 后 `test_dictcomps`（2F）、`test_setcomps`（2F）、`test_with`（1F）→ **OK**：
> 内联推导式的 `GET_ITER`/`FOR_ITER` 改记可迭代表达式的位置（`next()`/`__iter__` 的
> traceback 因此指向 `BrokenIter(...)`），`__exit__` 调用改记 `item.context_expr`；
> 相关 `test_listcomps`（2F/6E）、`test_genexps`（1F）、`test_asyncgen`（5F）不变。
> 切片 127 后 `test_syntax` 的 doctest 失败例 121→**51**（参数列表具名拒绝、`'not' after an
> operator`、import 目标提示、`Invalid star expression`；行内仍是 1 个 doctest F），
> `test_grammar`（75 例）与 `test_compile`（28F/2E）不变。
> 其余仍是本次普查基线。
> 切片 128 后 `test_raise` 3→**1 块**（1F/2E→0F/1E；`raise ... from <class>` 的
> `__new__` 返回非异常实例时改用参考的 `calling ... should have returned an instance of
> BaseException` 文案，余项为 `TracebackType(...)` 构造未实现），
> `test_exceptions`（2F/0E）不变。
> 切片 129 后 `test_string`（0F/2E）、`test_super`（1F/2E）→ **OK**：`Template`/
> `TemplateIter`/`Interpolation` 按参考拒绝子类化；类体 `__class__` 的 free/cell 槽分别
> 寻址、classcell 在 MRO 前填充、`firstArgument()` 只解引用编译器 cell 槽。
> `test_metaclass` 仍 OK（`sys._getframemodulename` 改读建帧时捕获的模块名）；
> `test_modulefinder` 3F/1E 不变（`dis` 内联缓存偏差 D2）。
>
> **370 套：OK 238 / FAILED 128 / timeout 1 / crash 3 / no-summary 0。**
> 导入级：ok 370 / err 63（err 为缺 C 模块、平台专属或模块自身 skip 条件，见
> [regrtest-ledger.md](regrtest-ledger.md)，不构成执行级结论）。
> 非 OK 的 132 套逐套归簇见 [failure-clusters.md](failure-clusters.md)，两份文件的合计一致。
> 原始数据（构建产物，不入库）：`build/scratch/census/import.jsonl`、`exec_final.jsonl`（由 `exec.jsonl` + 复跑合并）、`logs/`。

## 1. 全量执行结果

| # | 套件 | 状态 | ran | F | E | S | elapsed(s) |
|---|---|---|---|---|---|---|---|
| 1 | `test.test___all__` | OK | 1 | 0 | 0 | 0 | 8.8 |
| 2 | `test.test__colorize` | OK | 7 | 0 | 0 | 1 | 3.2 |
| 3 | `test.test__locale` | FAILED | 6 | 3 | 0 | 72 | 3.1 |
| 4 | `test.test__opcode` | FAILED | 7 | 0 | 2 | 0 | 2.9 |
| 5 | `test.test__osx_support` | OK | 16 | 0 | 0 | 0 | 2.8 |
| 6 | `test.test_abc` | OK | 76 | 0 | 0 | 0 | 2.6 |
| 7 | `test.test_abstract_numbers` | OK | 7 | 0 | 0 | 0 | 2.3 |
| 8 | `test.test_annotationlib` | OK | 118 | 0 | 0 | 0 | 4.6 |
| 9 | `test.test_apple` | FAILED | 12 | 1 | 0 | 0 | 2.8 |
| 10 | `test.test_argparse` | OK | 1654 | 0 | 0 | 1 | 33.0 |
| 11 | `test.test_array` | FAILED | 893 | 14 | 0 | 14 | 7.8 |
| 12 | `test.test_ast` | FAILED | 217 | 1 | 0 | 4 | 73.5 |
| 13 | `test.test_asyncgen` | FAILED | 85 | 5 | 0 | 0 | 3.1 |
| 14 | `test.test_asyncio` | FAILED | 2587 | 48 | 39 | 94 | 281.5 |
| 15 | `test.test_atexit` | OK | 8 | 0 | 0 | 5 | 6.4 |
| 16 | `test.test_audit` | FAILED | 30 | 5 | 0 | 8 | 29.9 |
| 17 | `test.test_augassign` | OK | 7 | 0 | 0 | 0 | 2.0 |
| 18 | `test.test_base64` | OK | 41 | 0 | 0 | 0 | 9.7 |
| 19 | `test.test_baseexception` | OK | 11 | 0 | 0 | 0 | 1.8 |
| 20 | `test.test_bdb` | FAILED | 36 | 17 | 1 | 0 | 2.5 |
| 21 | `test.test_bigaddrspace` | OK | 6 | 0 | 0 | 6 | 2.0 |
| 22 | `test.test_bigmem` | OK | 166 | 0 | 0 | 1 | 2.2 |
| 23 | `test.test_binascii` | OK | 93 | 0 | 0 | 17 | 2.0 |
| 24 | `test.test_binop` | OK | 12 | 0 | 0 | 0 | 1.9 |
| 25 | `test.test_bisect` | OK | 46 | 0 | 0 | 0 | 2.5 |
| 26 | `test.test_bool` | OK | 31 | 0 | 0 | 0 | 2.3 |
| 27 | `test.test_buffer` | FAILED | 95 | 5 | 3 | 80 | 3.1 |
| 28 | `test.test_bufio` | OK | 4 | 0 | 0 | 0 | 4.1 |
| 29 | `test.test_build_details` | OK | 17 | 0 | 0 | 10 | 2.1 |
| 30 | `test.test_builtin` | FAILED | 147 | 1 | 0 | 8 | 5.2 |
| 31 | `test.test_bz2` | OK | 102 | 0 | 0 | 1 | 4.9 |
| 32 | `test.test_c_locale_coercion` | OK | 8 | 0 | 0 | 0 | 42.3 |
| 33 | `test.test_calendar` | OK | 79 | 0 | 0 | 0 | 75.7 |
| 34 | `test.test_call` | FAILED | 189 | 2 | 1 | 131 | 2.6 |
| 35 | `test.test_capi` | FAILED | 134 | 0 | 1 | 133 | 2.8 |
| 36 | `test.test_cext` | OK | 0 | 0 | 0 | 1 | 2.1 |
| 37 | `test.test_charmapcodec` | OK | 4 | 0 | 0 | 0 | 1.7 |
| 38 | `test.test_class` | OK | 42 | 0 | 0 | 3 | 2.1 |
| 39 | `test.test_cmath` | OK | 33 | 0 | 0 | 1 | 2.5 |
| 40 | `test.test_cmd` | OK | 5 | 0 | 0 | 1 | 4.4 |
| 41 | `test.test_cmd_line` | FAILED | 79 | 13 | 4 | 12 | 102.5 |
| 42 | `test.test_cmd_line_script` | FAILED | 49 | 2 | 0 | 0 | 59.9 |
| 43 | `test.test_code` | FAILED | 37 | 8 | 142 | 5 | 6.3 |
| 44 | `test.test_code_module` | OK | 18 | 0 | 0 | 0 | 2.8 |
| 45 | `test.test_codeccallbacks` | FAILED | 44 | 4 | 5 | 0 | 2.2 |
| 46 | `test.test_codecencodings_cn` | OK | 76 | 0 | 0 | 2 | 3.3 |
| 47 | `test.test_codecencodings_hk` | OK | 19 | 0 | 0 | 0 | 2.4 |
| 48 | `test.test_codecencodings_iso2022` | OK | 95 | 0 | 0 | 1 | 4.4 |
| 49 | `test.test_codecencodings_jp` | OK | 133 | 0 | 0 | 0 | 4.6 |
| 50 | `test.test_codecencodings_kr` | OK | 57 | 0 | 0 | 0 | 3.1 |
| 51 | `test.test_codecencodings_tw` | OK | 19 | 0 | 0 | 0 | 2.6 |
| 52 | `test.test_codecmaps_cn` | OK | 9 | 0 | 0 | 0 | 4.2 |
| 53 | `test.test_codecmaps_hk` | OK | 3 | 0 | 0 | 0 | 2.6 |
| 54 | `test.test_codecmaps_jp` | OK | 15 | 0 | 0 | 0 | 4.5 |
| 55 | `test.test_codecmaps_kr` | OK | 9 | 0 | 0 | 0 | 4.1 |
| 56 | `test.test_codecmaps_tw` | OK | 6 | 0 | 0 | 0 | 3.7 |
| 57 | `test.test_codecs` | FAILED | 288 | 10 | 0 | 14 | 7.7 |
| 58 | `test.test_codeop` | OK | 13 | 0 | 0 | 0 | 2.4 |
| 59 | `test.test_collections` | FAILED | 116 | 1 | 0 | 0 | 22.3 |
| 60 | `test.test_colorsys` | OK | 8 | 0 | 0 | 0 | 1.9 |
| 61 | `test.test_compare` | OK | 16 | 0 | 0 | 0 | 2.4 |
| 62 | `test.test_compile` | FAILED | 185 | 28 | 2 | 34 | 7.6 |
| 63 | `test.test_compiler_assemble` | FAILED | 3 | 0 | 3 | 0 | 2.1 |
| 64 | `test.test_compiler_codegen` | FAILED | 5 | 0 | 5 | 0 | 2.0 |
| 65 | `test.test_complex` | OK | 38 | 0 | 0 | 1 | 2.8 |
| 66 | `test.test_concurrent_futures` | FAILED | 9 | 0 | 9 | 0 | 2.9 |
| 67 | `test.test_configparser` | OK | 383 | 0 | 0 | 5 | 10.2 |
| 68 | `test.test_contains` | OK | 4 | 0 | 0 | 0 | 2.2 |
| 69 | `test.test_context` | FAILED | 58 | 1 | 0 | 24 | 2.4 |
| 70 | `test.test_contextlib` | OK | 91 | 0 | 0 | 0 | 2.1 |
| 71 | `test.test_contextlib_async` | OK | 58 | 0 | 0 | 0 | 2.0 |
| 72 | `test.test_copy` | OK | 81 | 0 | 0 | 5 | 4.3 |
| 73 | `test.test_copyreg` | OK | 6 | 0 | 0 | 0 | 4.0 |
| 74 | `test.test_coroutines` | FAILED | 100 | 8 | 10 | 3 | 5.6 |
| 75 | `test.test_cprofile` | FAILED | 27 | 2 | 0 | 0 | 15.6 |
| 76 | `test.test_csv` | OK | 134 | 0 | 0 | 4 | 6.2 |
| 77 | `test.test_dataclasses` | FAILED | 280 | 9 | 0 | 1 | 4.1 |
| 78 | `test.test_datetime` | FAILED | 3614 | 17 | 0 | 54 | 783.1 |
| 79 | `test.test_dbm` | OK | 18 | 0 | 0 | 3 | 2.3 |
| 80 | `test.test_dbm_dumb` | OK | 27 | 0 | 0 | 0 | 2.4 |
| 81 | `test.test_decimal` | OK | 584 | 0 | 0 | 201 | 21.9 |
| 82 | `test.test_decorators` | OK | 16 | 0 | 0 | 0 | 1.5 |
| 83 | `test.test_defaultdict` | OK | 13 | 0 | 0 | 0 | 1.6 |
| 84 | `test.test_deque` | FAILED | 82 | 1 | 0 | 1 | 6.9 |
| 85 | `test.test_descr` | FAILED | 163 | 1 | 3 | 10 | 5.4 |
| 86 | `test.test_descrtut` | OK | 8 | 0 | 0 | 0 | 2.5 |
| 87 | `test.test_dict` | FAILED | 122 | 3 | 0 | 1 | 3.8 |
| 88 | `test.test_dictcomps` | OK | 10 | 0 | 0 | 0 | 2.6 |
| 89 | `test.test_dictviews` | OK | 16 | 0 | 0 | 1 | 2.4 |
| 90 | `test.test_difflib` | OK | 59 | 0 | 0 | 0 | 4.5 |
| 91 | `test.test_dis` | FAILED | 145 | 83 | 0 | 10 | 3.6 |
| 92 | `test.test_doctest` | OK | 73 | 0 | 0 | 0 | 23.2 |
| 93 | `test.test_docxmlrpc` | OK | 9 | 0 | 0 | 0 | 6.9 |
| 94 | `test.test_dtrace` | OK | 0 | 0 | 0 | 5 | 1.9 |
| 95 | `test.test_dynamic` | OK | 11 | 0 | 0 | 0 | 1.8 |
| 96 | `test.test_dynamicclassattribute` | OK | 12 | 0 | 0 | 1 | 1.6 |
| 97 | `test.test_eintr` | OK | 1 | 0 | 0 | 1 | 2.0 |
| 98 | `test.test_email` | FAILED | 1809 | 1 | 0 | 1 | 14.5 |
| 99 | `test.test_embed` | OK | 84 | 0 | 0 | 84 | 1.7 |
| 100 | `test.test_ensurepip` | OK | 32 | 0 | 0 | 0 | 2.3 |
| 101 | `test.test_enum` | OK | 1083 | 0 | 0 | 4 | 7.9 |
| 102 | `test.test_enumerate` | FAILED | 105 | 7 | 1 | 0 | 2.3 |
| 103 | `test.test_eof` | OK | 6 | 0 | 0 | 0 | 13.4 |
| 104 | `test.test_errno` | OK | 3 | 0 | 0 | 0 | 1.6 |
| 105 | `test.test_except_star` | OK | 60 | 0 | 0 | 0 | 1.9 |
| 106 | `test.test_exception_group` | OK | 53 | 0 | 0 | 2 | 1.9 |
| 107 | `test.test_exception_hierarchy` | OK | 16 | 0 | 0 | 1 | 1.7 |
| 108 | `test.test_exception_variations` | OK | 30 | 0 | 0 | 0 | 1.8 |
| 109 | `test.test_exceptions` | FAILED | 113 | 2 | 0 | 13 | 31.3 |
| 110 | `test.test_extcall` | OK | 1 | 0 | 0 | 0 | 2.3 |
| 111 | `test.test_file` | OK | 36 | 0 | 0 | 2 | 2.4 |
| 112 | `test.test_file_eintr` | FAILED | 18 | 0 | 18 | 0 | 19.7 |
| 113 | `test.test_filecmp` | OK | 16 | 0 | 0 | 0 | 2.1 |
| 114 | `test.test_fileinput` | OK | 57 | 0 | 0 | 0 | 2.2 |
| 115 | `test.test_fileio` | OK | 100 | 0 | 0 | 3 | 2.7 |
| 116 | `test.test_fileutils` | OK | 1 | 0 | 0 | 0 | 2.2 |
| 117 | `test.test_finalization` | FAILED | 18 | 1 | 0 | 5 | 2.8 |
| 118 | `test.test_float` | OK | 54 | 0 | 0 | 2 | 2.6 |
| 119 | `test.test_flufl` | OK | 4 | 0 | 0 | 0 | 1.6 |
| 120 | `test.test_fnmatch` | OK | 24 | 0 | 0 | 0 | 1.9 |
| 121 | `test.test_format` | OK | 19 | 0 | 0 | 2 | 2.1 |
| 122 | `test.test_fractions` | OK | 50 | 0 | 0 | 0 | 2.5 |
| 123 | `test.test_frame` | FAILED | 61 | 2 | 1 | 10 | 1.5 |
| 124 | `test.test_frozen` | FAILED | 3 | 2 | 0 | 0 | 1.8 |
| 125 | `test.test_fstring` | OK | 95 | 0 | 0 | 0 | 10.5 |
| 126 | `test.test_ftplib` | OK | 96 | 0 | 0 | 1 | 5.6 |
| 127 | `test.test_funcattrs` | OK | 38 | 0 | 0 | 0 | 1.9 |
| 128 | `test.test_functools` | FAILED | 325 | 4 | 0 | 5 | 5.0 |
| 129 | `test.test_future_stmt` | OK | 31 | 0 | 0 | 0 | 3.5 |
| 130 | `test.test_gc` | FAILED | 59 | 30 | 7 | 7 | 16.2 |
| 131 | `test.test_generator_stop` | OK | 2 | 0 | 0 | 0 | 1.7 |
| 132 | `test.test_generators` | FAILED | 59 | 4 | 2 | 1 | 2.9 |
| 133 | `test.test_genericalias` | OK | 37 | 0 | 0 | 0 | 2.5 |
| 134 | `test.test_genericclass` | OK | 22 | 0 | 0 | 1 | 1.8 |
| 135 | `test.test_genericpath` | OK | 25 | 0 | 0 | 2 | 1.7 |
| 136 | `test.test_genexps` | FAILED | 1 | 1 | 0 | 0 | 2.3 |
| 137 | `test.test_getopt` | OK | 10 | 0 | 0 | 1 | 2.3 |
| 138 | `test.test_getpass` | OK | 24 | 0 | 0 | 0 | 2.4 |
| 139 | `test.test_gettext` | OK | 74 | 0 | 0 | 0 | 4.2 |
| 140 | `test.test_glob` | OK | 24 | 0 | 0 | 2 | 4.6 |
| 141 | `test.test_global` | OK | 20 | 0 | 0 | 0 | 1.7 |
| 142 | `test.test_grammar` | OK | 75 | 0 | 0 | 0 | 2.2 |
| 143 | `test.test_graphlib` | OK | 17 | 0 | 0 | 0 | 4.5 |
| 144 | `test.test_gzip` | FAILED | 76 | 1 | 0 | 0 | 16.3 |
| 145 | `test.test_hash` | OK | 30 | 0 | 0 | 0 | 24.0 |
| 146 | `test.test_hashlib` | OK | 90 | 0 | 0 | 6 | 23.3 |
| 147 | `test.test_heapq` | OK | 69 | 0 | 0 | 0 | 3.5 |
| 148 | `test.test_hmac` | OK | 146 | 0 | 0 | 3 | 2.7 |
| 149 | `test.test_html` | OK | 2 | 0 | 0 | 0 | 1.5 |
| 150 | `test.test_htmlparser` | FAILED | 68 | 0 | 1 | 0 | 6.6 |
| 151 | `test.test_http_cookiejar` | OK | 81 | 0 | 0 | 0 | 2.5 |
| 152 | `test.test_http_cookies` | FAILED | 33 | 0 | 2 | 0 | 2.4 |
| 153 | `test.test_httplib` | OK | 148 | 0 | 0 | 1 | 8.7 |
| 154 | `test.test_httpservers` | OK | 93 | 0 | 0 | 4 | 56.6 |
| 155 | `test.test_imaplib` | OK | 234 | 0 | 0 | 0 | 15.5 |
| 156 | `test.test_importlib` | OK | 335 | 0 | 0 | 38 | 6.6 |
| 157 | `test.test_index` | OK | 55 | 0 | 0 | 0 | 1.7 |
| 158 | `test.test_inspect` | FAILED | 363 | 10 | 3 | 8 | 10.5 |
| 159 | `test.test_int` | OK | 52 | 0 | 0 | 5 | 13.2 |
| 160 | `test.test_int_literal` | OK | 6 | 0 | 0 | 0 | 1.5 |
| 161 | `test.test_interpreters` | OK | 5 | 0 | 0 | 5 | 1.9 |
| 162 | `test.test_io` | FAILED | 675 | 28 | 11 | 20 | 81.7 |
| 163 | `test.test_ipaddress` | OK | 211 | 0 | 0 | 0 | 2.7 |
| 164 | `test.test_isinstance` | OK | 23 | 0 | 0 | 4 | 1.8 |
| 165 | `test.test_iter` | FAILED | 57 | 3 | 0 | 0 | 2.2 |
| 166 | `test.test_iterlen` | OK | 22 | 0 | 0 | 0 | 1.5 |
| 167 | `test.test_itertools` | FAILED | 136 | 11 | 0 | 4 | 6.7 |
| 168 | `test.test_json` | OK | 225 | 0 | 0 | 5 | 99.3 |
| 169 | `test.test_keyword` | OK | 11 | 0 | 0 | 0 | 1.6 |
| 170 | `test.test_keywordonlyarg` | OK | 11 | 0 | 0 | 0 | 1.7 |
| 171 | `test.test_largefile` | OK | 16 | 0 | 0 | 6 | 2.0 |
| 172 | `test.test_linecache` | OK | 36 | 0 | 0 | 0 | 4.2 |
| 173 | `test.test_list` | FAILED | 68 | 1 | 0 | 2 | 4.0 |
| 174 | `test.test_listcomps` | FAILED | 66 | 2 | 6 | 0 | 2.5 |
| 175 | `test.test_lltrace` | OK | 3 | 0 | 0 | 3 | 1.8 |
| 176 | `test.test_locale` | OK | 66 | 0 | 0 | 1 | 4.3 |
| 177 | `test.test_logging` | FAILED | 277 | 2 | 2 | 10 | 31.6 |
| 178 | `test.test_long` | FAILED | 48 | 2 | 3 | 0 | 6.1 |
| 179 | `test.test_longexp` | OK | 1 | 0 | 0 | 0 | 1.7 |
| 180 | `test.test_lzma` | FAILED | 121 | 2 | 0 | 1 | 2.1 |
| 181 | `test.test_mailbox` | OK | 376 | 0 | 0 | 5 | 1.5 |
| 182 | `test.test_marshal` | FAILED | 79 | 1 | 0 | 14 | 8.7 |
| 183 | `test.test_math` | timeout | 0 | 0 | 0 | 0 | 600.2 |
| 184 | `test.test_math_property` | OK | 2 | 0 | 0 | 2 | 2.0 |
| 185 | `test.test_memoryio` | FAILED | 188 | 2 | 5 | 2 | 2.5 |
| 186 | `test.test_memoryview` | FAILED | 171 | 0 | 20 | 20 | 3.8 |
| 187 | `test.test_metaclass` | OK | 1 | 0 | 0 | 0 | 2.0 |
| 188 | `test.test_mimetypes` | OK | 46 | 0 | 0 | 3 | 19.0 |
| 189 | `test.test_minidom` | OK | 133 | 0 | 0 | 0 | 2.6 |
| 190 | `test.test_mmap` | FAILED | 53 | 0 | 2 | 11 | 2.6 |
| 191 | `test.test_module` | FAILED | 39 | 2 | 1 | 0 | 5.2 |
| 192 | `test.test_modulefinder` | FAILED | 17 | 3 | 1 | 0 | 1.6 |
| 193 | `test.test_monitoring` | FAILED | 89 | 79 | 0 | 0 | 3.5 |
| 194 | `test.test_multibytecodec` | OK | 39 | 0 | 0 | 1 | 4.6 |
| 195 | `test.test_multiprocessing_forkserver` | OK | 4 | 0 | 0 | 4 | 2.1 |
| 196 | `test.test_multiprocessing_spawn` | OK | 4 | 0 | 0 | 4 | 2.3 |
| 197 | `test.test_named_expressions` | OK | 74 | 0 | 0 | 0 | 2.0 |
| 198 | `test.test_netrc` | OK | 24 | 0 | 0 | 2 | 2.1 |
| 199 | `test.test_ntpath` | OK | 108 | 0 | 0 | 26 | 165.5 |
| 200 | `test.test_nturl2path` | OK | 6 | 0 | 0 | 0 | 1.8 |
| 201 | `test.test_numeric_tower` | OK | 9 | 0 | 0 | 0 | 2.6 |
| 202 | `test.test_opcache` | FAILED | 73 | 40 | 11 | 0 | 2.3 |
| 203 | `test.test_opcodes` | OK | 8 | 0 | 0 | 0 | 1.7 |
| 204 | `test.test_operator` | OK | 112 | 0 | 0 | 0 | 2.1 |
| 205 | `test.test_optimizer` | OK | 6 | 0 | 0 | 1 | 1.6 |
| 206 | `test.test_optparse` | FAILED | 154 | 0 | 1 | 1 | 4.0 |
| 207 | `test.test_ordered_dict` | FAILED | 299 | 23 | 0 | 0 | 5.5 |
| 208 | `test.test_os` | FAILED | 385 | 2 | 1 | 176 | 16.6 |
| 209 | `test.test_osx_env` | OK | 1 | 0 | 0 | 0 | 3.2 |
| 210 | `test.test_pathlib` | OK | 1369 | 0 | 0 | 412 | 18.0 |
| 211 | `test.test_patma` | OK | 328 | 0 | 0 | 0 | 2.1 |
| 212 | `test.test_pdb` | crash | 0 | 0 | 0 | 0 | 117.4 |
| 213 | `test.test_peepholer` | FAILED | 142 | 94 | 123 | 0 | 5.4 |
| 214 | `test.test_peg_generator` | OK | 4 | 0 | 0 | 4 | 2.1 |
| 215 | `test.test_pep646_syntax` | FAILED | 1 | 1 | 0 | 0 | 2.4 |
| 216 | `test.test_pickle` | FAILED | 1014 | 28 | 0 | 51 | 79.1 |
| 217 | `test.test_picklebuffer` | FAILED | 9 | 0 | 1 | 3 | 1.7 |
| 218 | `test.test_pickletools` | OK | 190 | 0 | 0 | 13 | 15.1 |
| 219 | `test.test_pkg` | OK | 8 | 0 | 0 | 0 | 1.8 |
| 220 | `test.test_platform` | FAILED | 39 | 0 | 1 | 3 | 5.7 |
| 221 | `test.test_plistlib` | OK | 71 | 0 | 0 | 0 | 2.9 |
| 222 | `test.test_popen` | OK | 5 | 0 | 0 | 0 | 4.3 |
| 223 | `test.test_poplib` | OK | 71 | 0 | 0 | 0 | 3.9 |
| 224 | `test.test_positional_only_arg` | FAILED | 28 | 1 | 0 | 0 | 2.3 |
| 225 | `test.test_posix` | FAILED | 180 | 17 | 0 | 129 | 0.6 |
| 226 | `test.test_posixpath` | OK | 94 | 0 | 0 | 7 | 90.9 |
| 227 | `test.test_pow` | OK | 7 | 0 | 0 | 0 | 3.9 |
| 228 | `test.test_pprint` | OK | 45 | 0 | 0 | 0 | 5.8 |
| 229 | `test.test_print` | OK | 9 | 0 | 0 | 0 | 1.7 |
| 230 | `test.test_profile` | OK | 7 | 0 | 0 | 0 | 7.2 |
| 231 | `test.test_property` | OK | 31 | 0 | 0 | 2 | 1.7 |
| 232 | `test.test_pstats` | OK | 13 | 0 | 0 | 0 | 4.1 |
| 233 | `test.test_pty` | FAILED | 6 | 0 | 4 | 1 | 1.8 |
| 234 | `test.test_pulldom` | OK | 11 | 3 | 0 | 0 | 2.1 |
| 235 | `test.test_py_compile` | OK | 34 | 0 | 0 | 0 | 8.0 |
| 236 | `test.test_pydoc` | crash | 0 | 0 | 0 | 0 | 5.3 |
| 237 | `test.test_pyexpat` | FAILED | 86 | 13 | 2 | 18 | 2.5 |
| 238 | `test.test_pyrepl` | FAILED | 62 | 0 | 6 | 15 | 2.5 |
| 239 | `test.test_queue` | OK | 164 | 0 | 0 | 6 | 24.5 |
| 240 | `test.test_quopri` | OK | 11 | 0 | 0 | 0 | 3.4 |
| 241 | `test.test_raise` | FAILED | 37 | 0 | 1 | 0 | 1.7 |
| 242 | `test.test_random` | FAILED | 116 | 0 | 1 | 3 | 2.5 |
| 243 | `test.test_range` | OK | 29 | 0 | 0 | 0 | 2.9 |
| 244 | `test.test_re` | FAILED | 166 | 12 | 4 | 4 | 2.7 |
| 245 | `test.test_repl` | FAILED | 18 | 13 | 1 | 1 | 26.8 |
| 246 | `test.test_reprlib` | OK | 33 | 0 | 0 | 2 | 2.1 |
| 247 | `test.test_resource` | OK | 13 | 0 | 0 | 3 | 2.6 |
| 248 | `test.test_richcmp` | OK | 11 | 0 | 0 | 0 | 1.9 |
| 249 | `test.test_rlcompleter` | OK | 11 | 0 | 0 | 0 | 2.4 |
| 250 | `test.test_robotparser` | OK | 110 | 0 | 0 | 0 | 4.3 |
| 251 | `test.test_runpy` | FAILED | 40 | 0 | 11 | 0 | 10.9 |
| 252 | `test.test_sax` | FAILED | 191 | 3 | 0 | 1 | 3.7 |
| 253 | `test.test_sched` | OK | 11 | 0 | 0 | 0 | 2.6 |
| 254 | `test.test_scope` | OK | 41 | 0 | 0 | 0 | 2.2 |
| 255 | `test.test_script_helper` | OK | 10 | 0 | 0 | 0 | 7.8 |
| 256 | `test.test_secrets` | OK | 11 | 0 | 0 | 0 | 2.1 |
| 257 | `test.test_select` | FAILED | 6 | 0 | 1 | 1 | 3.3 |
| 258 | `test.test_selectors` | OK | 121 | 0 | 0 | 89 | 4.8 |
| 259 | `test.test_set` | FAILED | 630 | 8 | 0 | 0 | 19.2 |
| 260 | `test.test_setcomps` | OK | 2 | 0 | 0 | 0 | 2.7 |
| 261 | `test.test_shelve` | OK | 182 | 0 | 0 | 0 | 3.1 |
| 262 | `test.test_shlex` | OK | 45 | 0 | 0 | 0 | 4.4 |
| 263 | `test.test_shutil` | FAILED | 225 | 0 | 8 | 81 | 3.5 |
| 264 | `test.test_signal` | FAILED | 57 | 2 | 0 | 38 | 6.1 |
| 265 | `test.test_site` | OK | 43 | 0 | 0 | 4 | 20.5 |
| 266 | `test.test_slice` | OK | 11 | 0 | 0 | 0 | 2.3 |
| 267 | `test.test_smtplib` | OK | 85 | 0 | 0 | 0 | 4.1 |
| 268 | `test.test_smtpnet` | OK | 8 | 0 | 0 | 0 | 19.7 |
| 269 | `test.test_socket` | FAILED | 749 | 7 | 4 | 505 | 58.9 |
| 270 | `test.test_socketserver` | FAILED | 27 | 0 | 2 | 7 | 2.2 |
| 271 | `test.test_sort` | FAILED | 21 | 1 | 0 | 0 | 3.1 |
| 272 | `test.test_source_encoding` | OK | 94 | 0 | 0 | 1 | 48.5 |
| 273 | `test.test_ssl` | FAILED | 207 | 35 | 11 | 32 | 44.1 |
| 274 | `test.test_stat` | OK | 22 | 0 | 0 | 2 | 2.2 |
| 275 | `test.test_statistics` | OK | 400 | 0 | 0 | 0 | 234.9 |
| 276 | `test.test_str` | FAILED | 139 | 6 | 0 | 7 | 20.6 |
| 277 | `test.test_strftime` | OK | 4 | 0 | 0 | 0 | 2.9 |
| 278 | `test.test_string` | OK | 55 | 0 | 0 | 0 | 3.7 |
| 279 | `test.test_string_literals` | OK | 20 | 0 | 0 | 0 | 2.2 |
| 280 | `test.test_stringprep` | OK | 1 | 0 | 0 | 0 | 1.7 |
| 281 | `test.test_strptime` | FAILED | 57 | 6 | 0 | 48 | 3.1 |
| 282 | `test.test_strtod` | OK | 9 | 0 | 0 | 1 | 3.3 |
| 283 | `test.test_struct` | FAILED | 44 | 3 | 2 | 2 | 5.0 |
| 284 | `test.test_structseq` | OK | 25 | 0 | 0 | 0 | 4.2 |
| 285 | `test.test_subclassinit` | OK | 17 | 0 | 0 | 0 | 1.7 |
| 286 | `test.test_sundry` | OK | 1 | 0 | 0 | 0 | 2.2 |
| 287 | `test.test_super` | OK | 40 | 0 | 0 | 0 | 2.7 |
| 288 | `test.test_support` | OK | 72 | 0 | 0 | 4 | 76.0 |
| 289 | `test.test_symtable` | OK | 36 | 0 | 0 | 0 | 2.6 |
| 290 | `test.test_syntax` | FAILED | 48 | 1 | 0 | 0 | 4.7 |
| 291 | `test.test_sys` | FAILED | 103 | 11 | 5 | 35 | 30.7 |
| 292 | `test.test_sys_setprofile` | FAILED | 29 | 2 | 0 | 0 | 2.2 |
| 293 | `test.test_sys_settrace` | FAILED | 448 | 6 | 0 | 10 | 5.1 |
| 294 | `test.test_sysconfig` | FAILED | 39 | 5 | 1 | 6 | 12.2 |
| 295 | `test.test_tabnanny` | OK | 20 | 0 | 0 | 0 | 11.1 |
| 296 | `test.test_tarfile` | FAILED | 768 | 0 | 1 | 39 | 191.2 |
| 297 | `test.test_tempfile` | FAILED | 121 | 3 | 2 | 8 | 13.1 |
| 298 | `test.test_termios` | OK | 21 | 0 | 0 | 18 | 2.4 |
| 299 | `test.test_textwrap` | OK | 68 | 0 | 0 | 0 | 2.5 |
| 300 | `test.test_thread` | FAILED | 35 | 0 | 3 | 2 | 5.0 |
| 301 | `test.test_thread_local_bytecode` | OK | 6 | 0 | 0 | 6 | 2.7 |
| 302 | `test.test_threadedtempfile` | OK | 1 | 0 | 0 | 1 | 2.6 |
| 303 | `test.test_threading` | FAILED | 230 | 15 | 11 | 26 | 68.8 |
| 304 | `test.test_threading_local` | OK | 22 | 0 | 0 | 2 | 3.5 |
| 305 | `test.test_threadsignals` | FAILED | 6 | 1 | 0 | 2 | 5.1 |
| 306 | `test.test_time` | OK | 64 | 0 | 0 | 15 | 3.4 |
| 307 | `test.test_timeit` | OK | 41 | 0 | 0 | 0 | 2.4 |
| 308 | `test.test_timeout` | OK | 14 | 0 | 0 | 1 | 10.8 |
| 309 | `test.test_tokenize` | OK | 132 | 0 | 0 | 0 | 91.1 |
| 310 | `test.test_tomllib` | OK | 18 | 0 | 0 | 0 | 2.1 |
| 311 | `test.test_tools` | OK | 8 | 0 | 0 | 8 | 2.0 |
| 312 | `test.test_trace` | FAILED | 27 | 3 | 6 | 0 | 109.8 |
| 313 | `test.test_traceback` | FAILED | 377 | 7 | 91 | 134 | 95.6 |
| 314 | `test.test_tstring` | OK | 17 | 0 | 0 | 0 | 5.2 |
| 315 | `test.test_tty` | OK | 4 | 0 | 0 | 4 | 2.1 |
| 316 | `test.test_tuple` | FAILED | 39 | 1 | 0 | 1 | 4.3 |
| 317 | `test.test_type_aliases` | OK | 31 | 0 | 0 | 0 | 2.3 |
| 318 | `test.test_type_annotations` | OK | 49 | 0 | 0 | 0 | 2.0 |
| 319 | `test.test_type_comments` | OK | 18 | 0 | 0 | 1 | 2.2 |
| 320 | `test.test_type_params` | OK | 109 | 0 | 0 | 0 | 2.5 |
| 321 | `test.test_typechecks` | OK | 6 | 0 | 0 | 0 | 1.6 |
| 322 | `test.test_types` | OK | 128 | 0 | 0 | 2 | 4.9 |
| 323 | `test.test_typing` | FAILED | 714 | 1 | 0 | 1 | 8.1 |
| 324 | `test.test_ucn` | OK | 18 | 0 | 0 | 1 | 1.0 |
| 325 | `test.test_unary` | OK | 6 | 0 | 0 | 0 | 2.0 |
| 326 | `test.test_unicode_file` | OK | 2 | 0 | 0 | 0 | 2.2 |
| 327 | `test.test_unicode_file_functions` | OK | 30 | 0 | 0 | 10 | 2.7 |
| 328 | `test.test_unicode_identifiers` | OK | 3 | 0 | 0 | 0 | 2.2 |
| 329 | `test.test_unicodedata` | FAILED | 61 | 4 | 0 | 0 | 57.1 |
| 330 | `test.test_unittest` | FAILED | 952 | 16 | 5 | 4 | 22.3 |
| 331 | `test.test_univnewlines` | OK | 34 | 0 | 0 | 0 | 2.1 |
| 332 | `test.test_unpack` | OK | 2 | 0 | 0 | 0 | 2.3 |
| 333 | `test.test_unpack_ex` | OK | 1 | 0 | 0 | 0 | 2.4 |
| 334 | `test.test_unparse` | OK | 79 | 0 | 0 | 0 | 212.4 |
| 335 | `test.test_urllib` | OK | 106 | 0 | 0 | 2 | 2.9 |
| 336 | `test.test_urllib2` | OK | 84 | 0 | 0 | 1 | 4.3 |
| 337 | `test.test_urllib2_localnet` | OK | 21 | 0 | 0 | 0 | 4.9 |
| 338 | `test.test_urllib2net` | OK | 16 | 0 | 0 | 1 | 39.8 |
| 339 | `test.test_urllib_response` | OK | 4 | 0 | 0 | 0 | 1.6 |
| 340 | `test.test_urllibnet` | OK | 12 | 0 | 0 | 1 | 8.7 |
| 341 | `test.test_urlparse` | OK | 77 | 0 | 0 | 5 | 2.8 |
| 342 | `test.test_userdict` | OK | 28 | 0 | 0 | 1 | 1.9 |
| 343 | `test.test_userlist` | FAILED | 54 | 1 | 0 | 1 | 1.7 |
| 344 | `test.test_userstring` | OK | 71 | 0 | 0 | 2 | 11.3 |
| 345 | `test.test_utf8_mode` | OK | 12 | 0 | 0 | 1 | 31.5 |
| 346 | `test.test_utf8source` | OK | 3 | 0 | 0 | 0 | 1.6 |
| 347 | `test.test_uuid` | OK | 120 | 0 | 0 | 18 | 5.3 |
| 348 | `test.test_venv` | FAILED | 42 | 0 | 1 | 10 | 29.7 |
| 349 | `test.test_warnings` | FAILED | 201 | 3 | 0 | 8 | 27.7 |
| 350 | `test.test_wave` | OK | 113 | 0 | 0 | 0 | 2.2 |
| 351 | `test.test_weakref` | FAILED | 139 | 24 | 13 | 2 | 36.7 |
| 352 | `test.test_weakset` | FAILED | 46 | 9 | 1 | 0 | 3.2 |
| 353 | `test.test_webbrowser` | OK | 58 | 0 | 0 | 4 | 2.3 |
| 354 | `test.test_with` | OK | 54 | 0 | 0 | 0 | 1.7 |
| 355 | `test.test_wsgiref` | OK | 45 | 0 | 0 | 1 | 2.7 |
| 356 | `test.test_xml_dom_minicompat` | OK | 11 | 0 | 0 | 0 | 0.1 |
| 357 | `test.test_xml_dom_xmlbuilder` | OK | 4 | 0 | 0 | 0 | 2.1 |
| 358 | `test.test_xml_etree` | OK | 233 | 0 | 0 | 8 | 4.0 |
| 359 | `test.test_xml_etree_c` | OK | 250 | 0 | 0 | 8 | 6.4 |
| 360 | `test.test_xmlrpc` | OK | 94 | 0 | 0 | 0 | 30.3 |
| 361 | `test.test_xpickle` | OK | 0 | 0 | 0 | 26 | 5.6 |
| 362 | `test.test_yield_from` | OK | 43 | 0 | 0 | 0 | 1.8 |
| 363 | `test.test_zipapp` | OK | 36 | 0 | 0 | 0 | 2.2 |
| 364 | `test.test_zipfile` | OK | 388 | 0 | 0 | 3 | 42.1 |
| 365 | `test.test_zipfile64` | OK | 4 | 0 | 0 | 0 | 213.1 |
| 366 | `test.test_zipimport` | crash | 0 | 0 | 0 | 0 | 26.2 |
| 367 | `test.test_zipimport_support` | OK | 4 | 0 | 0 | 0 | 7.5 |
| 368 | `test.test_zlib` | FAILED | 79 | 2 | 3 | 2 | 2.4 |
| 369 | `test.test_zoneinfo` | OK | 277 | 0 | 0 | 30 | 9.7 |
| 370 | `test.test_zstd` | FAILED | 121 | 12 | 3 | 3 | 3.5 |

## 2. 耗时最长的 15 套

| 套件 | 状态 | elapsed(s) |
|---|---|---|
| `test.test_datetime` | FAILED | 783.1 |
| `test.test_math` | timeout | 600.2 |
| `test.test_unparse` | OK | 212.4 |
| `test.test_asyncio` | FAILED | 236.1 |
| `test.test_statistics` | OK | 234.9 |
| `test.test_zipfile64` | OK | 213.1 |
| `test.test_tarfile` | FAILED | 191.2 |
| `test.test_ntpath` | FAILED | 165.5 |
| `test.test_pdb` | crash | 117.4 |
| `test.test_cmd_line` | FAILED | 102.5 |
| `test.test_json` | OK | 99.3 |
| `test.test_traceback` | FAILED | 95.6 |
| `test.test_tokenize` | OK | 91.1 |
| `test.test_posixpath` | OK | 90.9 |
| `test.test_pickle` | FAILED | 85.7 |

## 3. 非 OK 归因

非 OK 的 132 套不在这里重复展开：逐套归簇、主签名与簇合计见 [failure-clusters.md](failure-clusters.md)。
