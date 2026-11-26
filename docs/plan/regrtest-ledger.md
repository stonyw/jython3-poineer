# regrtest 全量台账（导入级）

> 2026-11-26 实测。口径：Homebrew CPython 3.14.10 的 `lib/python3.14/test/test_*.py`（含包），
> 逐个在 `jy3` 里 `import test.<name>`。`ok` = 模块能导入（用例可被发现），`err` = 导入失败
> 及异常首行。**这不是用例执行结果**；执行级数字见各专题章节（`test_ensurepip` 32/32、
> `test_venv` 42 ran/12 ok/4F/16E/10S、`test_bz2` 101 ok/1S 等）。
>
> 全部 **433 个模块：ok 357／err 76**。`err` 里绝大多数是缺 C 模块（`_ctypes`、
> `_tkinter`、`curses`、`_sqlite3`、`_zstd`…）、平台专属（`msvcrt`、`winreg`、`epoll`、
> `kqueue`、`devpoll`、`osx`…）或模块自己的 skip 条件，不构成执行级结论。
>
> 全量导入顺带挖出并修掉 9 处真缺陷（编译器 2、解析器 3、运行时 4），逐条见
> [hard-walls-and-deviations.md](hard-walls-and-deviations.md) §3.16 与 `PLAN-progress.md`
> 「P1 第 4 项」。仍红的导入缺口按同节具名，其中结构性的是：PEP 646 星号下标
> （`tuple[*Ts]`，挡住 `test_annotationlib`／`test_typing`／`test_genericalias`）、
> 嵌套格式说明里的二级嵌套字段（`test_fstring`）、CPython 格式的 `co_linetable` 替换
> （`test_dis`）、`sys.getsizeof`（硬墙第 3 条，`test_marshal`）、内建类型子类化
> （`test_enumerate`／`test_functools`）、`sys.int_info`（`test_embed`／`test_long`）与
> `sys.thread_info`（`test_threadsignals`）。

| # | 模块 | 状态 | 异常（首行） |
|---|---|---|---|
| 1 | `test.test___all__` | ok |  |
| 2 | `test.test__colorize` | ok |  |
| 3 | `test.test__interpchannels` | err | unittest.case.SkipTest: No module named '_interpchannels' |
| 4 | `test.test__interpreters` | err | unittest.case.SkipTest: No module named '_interpreters' |
| 5 | `test.test__locale` | ok |  |
| 6 | `test.test__opcode` | ok |  |
| 7 | `test.test__osx_support` | ok |  |
| 8 | `test.test_abc` | ok |  |
| 9 | `test.test_abstract_numbers` | ok |  |
| 10 | `test.test_android` | err | unittest.case.SkipTest: Android-specific |
| 11 | `test.test_annotationlib` | err | NotImplementedError: ('starred expressions outside calls, displays and targets is not implemented until slice 5b', ('/opt/homebrew/Cellar/python@3.14/3.14.10/Frameworks/Python.framework/Versions/3.14/lib/python3.14/test/test_annotationlib.py', 295, 19, None, 295, 21)) |
| 12 | `test.test_apple` | ok |  |
| 13 | `test.test_argparse` | ok |  |
| 14 | `test.test_array` | ok |  |
| 15 | `test.test_asdl_parser` | err | unittest.case.SkipTest: test irrelevant for an installed Python |
| 16 | `test.test_ast` | ok |  |
| 17 | `test.test_asyncgen` | ok |  |
| 18 | `test.test_asyncio` | ok |  |
| 19 | `test.test_atexit` | ok |  |
| 20 | `test.test_audit` | ok |  |
| 21 | `test.test_augassign` | ok |  |
| 22 | `test.test_base64` | ok |  |
| 23 | `test.test_baseexception` | ok |  |
| 24 | `test.test_bdb` | ok |  |
| 25 | `test.test_bigaddrspace` | ok |  |
| 26 | `test.test_bigmem` | ok |  |
| 27 | `test.test_binascii` | ok |  |
| 28 | `test.test_binop` | ok |  |
| 29 | `test.test_bisect` | ok |  |
| 30 | `test.test_bool` | ok |  |
| 31 | `test.test_buffer` | ok |  |
| 32 | `test.test_bufio` | ok |  |
| 33 | `test.test_build_details` | ok |  |
| 34 | `test.test_builtin` | ok |  |
| 35 | `test.test_bytes` | err | unittest.case.SkipTest: No module named '_testlimitedcapi' |
| 36 | `test.test_bz2` | ok |  |
| 37 | `test.test_c_locale_coercion` | ok |  |
| 38 | `test.test_calendar` | ok |  |
| 39 | `test.test_call` | ok |  |
| 40 | `test.test_capi` | ok |  |
| 41 | `test.test_cext` | ok |  |
| 42 | `test.test_charmapcodec` | ok |  |
| 43 | `test.test_class` | ok |  |
| 44 | `test.test_clinic` | err | unittest.case.SkipTest: clinic directory could not be found |
| 45 | `test.test_cmath` | ok |  |
| 46 | `test.test_cmd` | ok |  |
| 47 | `test.test_cmd_line` | ok |  |
| 48 | `test.test_cmd_line_script` | ok |  |
| 49 | `test.test_code` | ok |  |
| 50 | `test.test_code_module` | ok |  |
| 51 | `test.test_codeccallbacks` | ok |  |
| 52 | `test.test_codecencodings_cn` | ok |  |
| 53 | `test.test_codecencodings_hk` | ok |  |
| 54 | `test.test_codecencodings_iso2022` | ok |  |
| 55 | `test.test_codecencodings_jp` | ok |  |
| 56 | `test.test_codecencodings_kr` | ok |  |
| 57 | `test.test_codecencodings_tw` | ok |  |
| 58 | `test.test_codecmaps_cn` | ok |  |
| 59 | `test.test_codecmaps_hk` | ok |  |
| 60 | `test.test_codecmaps_jp` | ok |  |
| 61 | `test.test_codecmaps_kr` | ok |  |
| 62 | `test.test_codecmaps_tw` | ok |  |
| 63 | `test.test_codecs` | ok |  |
| 64 | `test.test_codeop` | ok |  |
| 65 | `test.test_collections` | ok |  |
| 66 | `test.test_colorsys` | ok |  |
| 67 | `test.test_compare` | ok |  |
| 68 | `test.test_compile` | ok |  |
| 69 | `test.test_compileall` | err | unittest.case.SkipTest: No module named '_testmultiphase' |
| 70 | `test.test_compiler_assemble` | ok |  |
| 71 | `test.test_compiler_codegen` | ok |  |
| 72 | `test.test_complex` | ok |  |
| 73 | `test.test_concurrent_futures` | ok |  |
| 74 | `test.test_configparser` | ok |  |
| 75 | `test.test_contains` | ok |  |
| 76 | `test.test_context` | ok |  |
| 77 | `test.test_contextlib` | ok |  |
| 78 | `test.test_contextlib_async` | ok |  |
| 79 | `test.test_copy` | ok |  |
| 80 | `test.test_copyreg` | ok |  |
| 81 | `test.test_coroutines` | ok |  |
| 82 | `test.test_cprofile` | ok |  |
| 83 | `test.test_crossinterp` | err | unittest.case.SkipTest: No module named '_interpreters' |
| 84 | `test.test_csv` | ok |  |
| 85 | `test.test_ctypes` | err | unittest.case.SkipTest: No module named '_ctypes' |
| 86 | `test.test_curses` | err | unittest.case.SkipTest: No module named '_curses' |
| 87 | `test.test_dataclasses` | ok |  |
| 88 | `test.test_datetime` | ok |  |
| 89 | `test.test_dbm` | ok |  |
| 90 | `test.test_dbm_dumb` | ok |  |
| 91 | `test.test_dbm_gnu` | err | unittest.case.SkipTest: No module named '_gdbm' |
| 92 | `test.test_dbm_ndbm` | err | unittest.case.SkipTest: No module named '_dbm' |
| 93 | `test.test_dbm_sqlite3` | err | unittest.case.SkipTest: No module named '_sqlite3' |
| 94 | `test.test_decimal` | ok |  |
| 95 | `test.test_decorators` | ok |  |
| 96 | `test.test_defaultdict` | ok |  |
| 97 | `test.test_deque` | ok |  |
| 98 | `test.test_descr` | ok |  |
| 99 | `test.test_descrtut` | ok |  |
| 100 | `test.test_devpoll` | err | unittest.case.SkipTest: test works only on Solaris OS family |
| 101 | `test.test_dict` | ok |  |
| 102 | `test.test_dictcomps` | ok |  |
| 103 | `test.test_dictviews` | ok |  |
| 104 | `test.test_difflib` | ok |  |
| 105 | `test.test_dis` | crash | crash: jy3: internal error: java.lang.IllegalArgumentException: native code: co_linetable is 1 bytes for 4 units, not the native 16 bytes per unit |
| 106 | `test.test_doctest` | ok |  |
| 107 | `test.test_docxmlrpc` | ok |  |
| 108 | `test.test_dtrace` | ok |  |
| 109 | `test.test_dynamic` | ok |  |
| 110 | `test.test_dynamicclassattribute` | ok |  |
| 111 | `test.test_eintr` | ok |  |
| 112 | `test.test_email` | ok |  |
| 113 | `test.test_embed` | err | AttributeError: module 'sys' has no attribute 'int_info'. Did you mean: 'exc_info'? |
| 114 | `test.test_ensurepip` | ok |  |
| 115 | `test.test_enum` | ok |  |
| 116 | `test.test_enumerate` | err | NotImplementedError: subclassing 'enumerate' is not implemented |
| 117 | `test.test_eof` | ok |  |
| 118 | `test.test_epoll` | err | unittest.case.SkipTest: test works only on Linux 2.6 |
| 119 | `test.test_errno` | ok |  |
| 120 | `test.test_except_star` | ok |  |
| 121 | `test.test_exception_group` | ok |  |
| 122 | `test.test_exception_hierarchy` | ok |  |
| 123 | `test.test_exception_variations` | ok |  |
| 124 | `test.test_exceptions` | ok |  |
| 125 | `test.test_extcall` | ok |  |
| 126 | `test.test_external_inspection` | err | unittest.case.SkipTest: Test only runs when _remote_debugging is available |
| 127 | `test.test_faulthandler` | err | ModuleNotFoundError: No module named 'faulthandler' |
| 128 | `test.test_fcntl` | err | unittest.case.SkipTest: No module named 'fcntl' |
| 129 | `test.test_file` | ok |  |
| 130 | `test.test_file_eintr` | ok |  |
| 131 | `test.test_filecmp` | ok |  |
| 132 | `test.test_fileinput` | ok |  |
| 133 | `test.test_fileio` | ok |  |
| 134 | `test.test_fileutils` | ok |  |
| 135 | `test.test_finalization` | ok |  |
| 136 | `test.test_float` | ok |  |
| 137 | `test.test_flufl` | ok |  |
| 138 | `test.test_fnmatch` | ok |  |
| 139 | `test.test_fork1` | err | unittest.case.SkipTest: test module requires working os.fork |
| 140 | `test.test_format` | ok |  |
| 141 | `test.test_fractions` | ok |  |
| 142 | `test.test_frame` | ok |  |
| 143 | `test.test_free_threading` | err | unittest.case.SkipTest: GIL enabled |
| 144 | `test.test_frozen` | ok |  |
| 145 | `test.test_fstring` | err | SyntaxError: invalid syntax |
| 146 | `test.test_ftplib` | ok |  |
| 147 | `test.test_funcattrs` | ok |  |
| 148 | `test.test_functools` | err | NotImplementedError: subclassing 'partial' is not implemented |
| 149 | `test.test_future_stmt` | ok |  |
| 150 | `test.test_gc` | ok |  |
| 151 | `test.test_gdb` | err | unittest.case.SkipTest: test_gdb only works on source builds at the moment. |
| 152 | `test.test_generated_cases` | err | unittest.case.SkipTest: cases_generator directory could not be found |
| 153 | `test.test_generator_stop` | ok |  |
| 154 | `test.test_generators` | ok |  |
| 155 | `test.test_genericalias` | err | TypeError: Value after * must be an iterable, not GenericAlias |
| 156 | `test.test_genericclass` | ok |  |
| 157 | `test.test_genericpath` | ok |  |
| 158 | `test.test_genexps` | ok |  |
| 159 | `test.test_getopt` | ok |  |
| 160 | `test.test_getpass` | ok |  |
| 161 | `test.test_getpath` | err | ImportError: cannot import name 'get_getpath_codeobject' from '_testinternalcapi' (unknown location) |
| 162 | `test.test_gettext` | ok |  |
| 163 | `test.test_glob` | ok |  |
| 164 | `test.test_global` | ok |  |
| 165 | `test.test_grammar` | ok |  |
| 166 | `test.test_graphlib` | ok |  |
| 167 | `test.test_grp` | err | unittest.case.SkipTest: No module named 'grp' |
| 168 | `test.test_gzip` | ok |  |
| 169 | `test.test_hash` | ok |  |
| 170 | `test.test_hashlib` | ok |  |
| 171 | `test.test_heapq` | ok |  |
| 172 | `test.test_hmac` | ok |  |
| 173 | `test.test_html` | ok |  |
| 174 | `test.test_htmlparser` | ok |  |
| 175 | `test.test_http_cookiejar` | ok |  |
| 176 | `test.test_http_cookies` | ok |  |
| 177 | `test.test_httplib` | ok |  |
| 178 | `test.test_httpservers` | ok |  |
| 179 | `test.test_idle` | err | unittest.case.SkipTest: No module named '_tkinter' |
| 180 | `test.test_imaplib` | ok |  |
| 181 | `test.test_import` | err | unittest.case.SkipTest: No module named '_testmultiphase' |
| 182 | `test.test_importlib` | ok |  |
| 183 | `test.test_index` | ok |  |
| 184 | `test.test_inspect` | ok |  |
| 185 | `test.test_int` | ok |  |
| 186 | `test.test_int_literal` | ok |  |
| 187 | `test.test_interpreters` | ok |  |
| 188 | `test.test_io` | ok |  |
| 189 | `test.test_ioctl` | err | unittest.case.SkipTest: No module named 'fcntl' |
| 190 | `test.test_ipaddress` | ok |  |
| 191 | `test.test_isinstance` | ok |  |
| 192 | `test.test_iter` | ok |  |
| 193 | `test.test_iterlen` | ok |  |
| 194 | `test.test_itertools` | ok |  |
| 195 | `test.test_json` | ok |  |
| 196 | `test.test_keyword` | ok |  |
| 197 | `test.test_keywordonlyarg` | ok |  |
| 198 | `test.test_kqueue` | err | unittest.case.SkipTest: test works only on BSD |
| 199 | `test.test_largefile` | ok |  |
| 200 | `test.test_launcher` | err | unittest.case.SkipTest: test only applies to Windows |
| 201 | `test.test_linecache` | ok |  |
| 202 | `test.test_list` | ok |  |
| 203 | `test.test_listcomps` | ok |  |
| 204 | `test.test_lltrace` | ok |  |
| 205 | `test.test_locale` | ok |  |
| 206 | `test.test_logging` | ok |  |
| 207 | `test.test_long` | err | AttributeError: module 'sys' has no attribute 'int_info'. Did you mean: 'exc_info'? |
| 208 | `test.test_longexp` | ok |  |
| 209 | `test.test_lzma` | ok |  |
| 210 | `test.test_mailbox` | ok |  |
| 211 | `test.test_marshal` | err | AttributeError: module 'sys' has no attribute 'getsizeof' |
| 212 | `test.test_math` | ok |  |
| 213 | `test.test_math_property` | ok |  |
| 214 | `test.test_memoryio` | ok |  |
| 215 | `test.test_memoryview` | ok |  |
| 216 | `test.test_metaclass` | ok |  |
| 217 | `test.test_mimetypes` | ok |  |
| 218 | `test.test_minidom` | ok |  |
| 219 | `test.test_mmap` | ok |  |
| 220 | `test.test_module` | ok |  |
| 221 | `test.test_modulefinder` | ok |  |
| 222 | `test.test_monitoring` | ok |  |
| 223 | `test.test_msvcrt` | err | unittest.case.SkipTest: windows related tests |
| 224 | `test.test_multibytecodec` | ok |  |
| 225 | `test.test_multiprocessing_fork` | err | unittest.case.SkipTest: test may crash on macOS (bpo-33725) |
| 226 | `test.test_multiprocessing_forkserver` | ok |  |
| 227 | `test.test_multiprocessing_main_handling` | err | unittest.case.SkipTest: No module named '_multiprocessing' |
| 228 | `test.test_multiprocessing_spawn` | ok |  |
| 229 | `test.test_named_expressions` | ok |  |
| 230 | `test.test_netrc` | ok |  |
| 231 | `test.test_ntpath` | ok |  |
| 232 | `test.test_nturl2path` | ok |  |
| 233 | `test.test_numeric_tower` | ok |  |
| 234 | `test.test_opcache` | ok |  |
| 235 | `test.test_opcodes` | ok |  |
| 236 | `test.test_openpty` | err | unittest.case.SkipTest: os.openpty() not available. |
| 237 | `test.test_operator` | ok |  |
| 238 | `test.test_optimizer` | ok |  |
| 239 | `test.test_optparse` | ok |  |
| 240 | `test.test_ordered_dict` | ok |  |
| 241 | `test.test_os` | ok |  |
| 242 | `test.test_osx_env` | ok |  |
| 243 | `test.test_pathlib` | ok |  |
| 244 | `test.test_patma` | ok |  |
| 245 | `test.test_pdb` | ok |  |
| 246 | `test.test_peepholer` | ok |  |
| 247 | `test.test_peg_generator` | ok |  |
| 248 | `test.test_pep646_syntax` | ok |  |
| 249 | `test.test_perf_profiler` | err | unittest.case.SkipTest: perf trampoline profiling not supported |
| 250 | `test.test_perfmaps` | err | unittest.case.SkipTest: requires _testinternalcapi |
| 251 | `test.test_pickle` | ok |  |
| 252 | `test.test_picklebuffer` | ok |  |
| 253 | `test.test_pickletools` | ok |  |
| 254 | `test.test_pkg` | ok |  |
| 255 | `test.test_pkgutil` | err | unittest.case.SkipTest: No module named '_testmultiphase' |
| 256 | `test.test_platform` | ok |  |
| 257 | `test.test_plistlib` | ok |  |
| 258 | `test.test_poll` | err | unittest.case.SkipTest: select.poll not defined |
| 259 | `test.test_popen` | ok |  |
| 260 | `test.test_poplib` | ok |  |
| 261 | `test.test_positional_only_arg` | ok |  |
| 262 | `test.test_posix` | ok |  |
| 263 | `test.test_posixpath` | ok |  |
| 264 | `test.test_pow` | ok |  |
| 265 | `test.test_pprint` | ok |  |
| 266 | `test.test_print` | ok |  |
| 267 | `test.test_profile` | ok |  |
| 268 | `test.test_property` | ok |  |
| 269 | `test.test_pstats` | ok |  |
| 270 | `test.test_pty` | ok |  |
| 271 | `test.test_pulldom` | ok |  |
| 272 | `test.test_pwd` | err | unittest.case.SkipTest: No module named 'pwd' |
| 273 | `test.test_py_compile` | ok |  |
| 274 | `test.test_pyclbr` | err | unittest.case.SkipTest: No module named '_testmultiphase' |
| 275 | `test.test_pydoc` | ok |  |
| 276 | `test.test_pyexpat` | ok |  |
| 277 | `test.test_pyrepl` | ok |  |
| 278 | `test.test_queue` | ok |  |
| 279 | `test.test_quopri` | ok |  |
| 280 | `test.test_raise` | ok |  |
| 281 | `test.test_random` | ok |  |
| 282 | `test.test_range` | ok |  |
| 283 | `test.test_re` | ok |  |
| 284 | `test.test_readline` | err | unittest.case.SkipTest: No module named 'readline' |
| 285 | `test.test_regrtest` | err | ModuleNotFoundError: No module named 'faulthandler' |
| 286 | `test.test_remote_pdb` | err | unittest.case.SkipTest: remote debugging is disabled |
| 287 | `test.test_repl` | ok |  |
| 288 | `test.test_reprlib` | ok |  |
| 289 | `test.test_resource` | ok |  |
| 290 | `test.test_richcmp` | ok |  |
| 291 | `test.test_rlcompleter` | ok |  |
| 292 | `test.test_robotparser` | ok |  |
| 293 | `test.test_runpy` | ok |  |
| 294 | `test.test_sax` | ok |  |
| 295 | `test.test_sched` | ok |  |
| 296 | `test.test_scope` | ok |  |
| 297 | `test.test_script_helper` | ok |  |
| 298 | `test.test_secrets` | ok |  |
| 299 | `test.test_select` | ok |  |
| 300 | `test.test_selectors` | ok |  |
| 301 | `test.test_set` | ok |  |
| 302 | `test.test_setcomps` | ok |  |
| 303 | `test.test_shelve` | ok |  |
| 304 | `test.test_shlex` | ok |  |
| 305 | `test.test_shutil` | ok |  |
| 306 | `test.test_signal` | ok |  |
| 307 | `test.test_site` | ok |  |
| 308 | `test.test_slice` | ok |  |
| 309 | `test.test_smtplib` | ok |  |
| 310 | `test.test_smtpnet` | ok |  |
| 311 | `test.test_socket` | ok |  |
| 312 | `test.test_socketserver` | ok |  |
| 313 | `test.test_sort` | ok |  |
| 314 | `test.test_source_encoding` | ok |  |
| 315 | `test.test_sqlite3` | err | unittest.case.SkipTest: No module named '_sqlite3' |
| 316 | `test.test_ssl` | ok |  |
| 317 | `test.test_stable_abi_ctypes` | err | unittest.case.SkipTest: requires _testcapi |
| 318 | `test.test_startfile` | err | unittest.case.SkipTest: object <module 'os' from '/opt/homebrew/Cellar/python@3.14/3.14.10/Frameworks/Python.framework/Versions/3.14/lib/python3.14/os.py'> has no attribute 'startfile' |
| 319 | `test.test_stat` | ok |  |
| 320 | `test.test_statistics` | ok |  |
| 321 | `test.test_str` | ok |  |
| 322 | `test.test_strftime` | ok |  |
| 323 | `test.test_string` | ok |  |
| 324 | `test.test_string_literals` | ok |  |
| 325 | `test.test_stringprep` | ok |  |
| 326 | `test.test_strptime` | ok |  |
| 327 | `test.test_strtod` | ok |  |
| 328 | `test.test_struct` | ok |  |
| 329 | `test.test_structseq` | ok |  |
| 330 | `test.test_subclassinit` | ok |  |
| 331 | `test.test_subprocess` | err | PermissionError: [Errno 13] Permission denied: 'launchctl' |
| 332 | `test.test_sundry` | ok |  |
| 333 | `test.test_super` | ok |  |
| 334 | `test.test_support` | ok |  |
| 335 | `test.test_symtable` | ok |  |
| 336 | `test.test_syntax` | ok |  |
| 337 | `test.test_sys` | ok |  |
| 338 | `test.test_sys_setprofile` | ok |  |
| 339 | `test.test_sys_settrace` | ok |  |
| 340 | `test.test_sysconfig` | ok |  |
| 341 | `test.test_syslog` | err | unittest.case.SkipTest: No module named 'syslog' |
| 342 | `test.test_tabnanny` | ok |  |
| 343 | `test.test_tarfile` | ok |  |
| 344 | `test.test_tcl` | err | unittest.case.SkipTest: No module named '_tkinter' |
| 345 | `test.test_tempfile` | ok |  |
| 346 | `test.test_termios` | ok |  |
| 347 | `test.test_textwrap` | ok |  |
| 348 | `test.test_thread` | ok |  |
| 349 | `test.test_thread_local_bytecode` | ok |  |
| 350 | `test.test_threadedtempfile` | ok |  |
| 351 | `test.test_threading` | ok |  |
| 352 | `test.test_threading_local` | ok |  |
| 353 | `test.test_threadsignals` | err | AttributeError: module 'sys' has no attribute 'thread_info' |
| 354 | `test.test_time` | ok |  |
| 355 | `test.test_timeit` | ok |  |
| 356 | `test.test_timeout` | ok |  |
| 357 | `test.test_tkinter` | err | unittest.case.SkipTest: No module named '_tkinter' |
| 358 | `test.test_tokenize` | ok |  |
| 359 | `test.test_tomllib` | ok |  |
| 360 | `test.test_tools` | ok |  |
| 361 | `test.test_trace` | ok |  |
| 362 | `test.test_traceback` | ok |  |
| 363 | `test.test_tracemalloc` | err | ModuleNotFoundError: No module named '_tracemalloc' |
| 364 | `test.test_tstring` | ok |  |
| 365 | `test.test_ttk` | err | unittest.case.SkipTest: No module named '_tkinter' |
| 366 | `test.test_ttk_textonly` | err | unittest.case.SkipTest: No module named '_tkinter' |
| 367 | `test.test_tty` | ok |  |
| 368 | `test.test_tuple` | ok |  |
| 369 | `test.test_turtle` | err | unittest.case.SkipTest: No module named '_tkinter' |
| 370 | `test.test_type_aliases` | ok |  |
| 371 | `test.test_type_annotations` | ok |  |
| 372 | `test.test_type_cache` | err | unittest.case.SkipTest: No module named '_testcapi' |
| 373 | `test.test_type_comments` | ok |  |
| 374 | `test.test_type_params` | err | TypeError: Parameters to Generic[...] must all be type variables or parameter specification variables. |
| 375 | `test.test_typechecks` | ok |  |
| 376 | `test.test_types` | ok |  |
| 377 | `test.test_typing` | err | NotImplementedError: ('starred expressions outside calls, displays and targets is not implemented until slice 5b', ('/opt/homebrew/Cellar/python@3.14/3.14.10/Frameworks/Python.framework/Versions/3.14/lib/python3.14/test/test_typing.py', 1617, 25, None, 1617, 28)) |
| 378 | `test.test_ucn` | ok |  |
| 379 | `test.test_unary` | ok |  |
| 380 | `test.test_unicode_file` | ok |  |
| 381 | `test.test_unicode_file_functions` | ok |  |
| 382 | `test.test_unicode_identifiers` | ok |  |
| 383 | `test.test_unicodedata` | ok |  |
| 384 | `test.test_unittest` | ok |  |
| 385 | `test.test_univnewlines` | ok |  |
| 386 | `test.test_unpack` | ok |  |
| 387 | `test.test_unpack_ex` | ok |  |
| 388 | `test.test_unparse` | ok |  |
| 389 | `test.test_urllib` | ok |  |
| 390 | `test.test_urllib2` | ok |  |
| 391 | `test.test_urllib2_localnet` | ok |  |
| 392 | `test.test_urllib2net` | ok |  |
| 393 | `test.test_urllib_response` | ok |  |
| 394 | `test.test_urllibnet` | ok |  |
| 395 | `test.test_urlparse` | ok |  |
| 396 | `test.test_userdict` | ok |  |
| 397 | `test.test_userlist` | ok |  |
| 398 | `test.test_userstring` | ok |  |
| 399 | `test.test_utf8_mode` | ok |  |
| 400 | `test.test_utf8source` | ok |  |
| 401 | `test.test_uuid` | ok |  |
| 402 | `test.test_venv` | ok |  |
| 403 | `test.test_wait3` | err | unittest.case.SkipTest: requires working os.fork() |
| 404 | `test.test_wait4` | err | unittest.case.SkipTest: requires working os.fork() |
| 405 | `test.test_warnings` | ok |  |
| 406 | `test.test_wave` | ok |  |
| 407 | `test.test_weakref` | ok |  |
| 408 | `test.test_weakset` | ok |  |
| 409 | `test.test_webbrowser` | ok |  |
| 410 | `test.test_winapi` | err | unittest.case.SkipTest: No module named '_winapi' |
| 411 | `test.test_winconsoleio` | err | unittest.case.SkipTest: test only relevant on win32 |
| 412 | `test.test_winreg` | err | unittest.case.SkipTest: No module named 'winreg' |
| 413 | `test.test_winsound` | err | unittest.case.SkipTest: No module named 'winsound' |
| 414 | `test.test_with` | ok |  |
| 415 | `test.test_wmi` | err | unittest.case.SkipTest: No module named '_wmi' |
| 416 | `test.test_wsgiref` | ok |  |
| 417 | `test.test_xml_dom_minicompat` | ok |  |
| 418 | `test.test_xml_dom_xmlbuilder` | ok |  |
| 419 | `test.test_xml_etree` | ok |  |
| 420 | `test.test_xml_etree_c` | ok |  |
| 421 | `test.test_xmlrpc` | ok |  |
| 422 | `test.test_xpickle` | ok |  |
| 423 | `test.test_xxlimited` | err | unittest.case.SkipTest: No module named 'xxlimited' |
| 424 | `test.test_xxtestfuzz` | err | ModuleNotFoundError: No module named 'faulthandler' |
| 425 | `test.test_yield_from` | ok |  |
| 426 | `test.test_zipapp` | ok |  |
| 427 | `test.test_zipfile` | ok |  |
| 428 | `test.test_zipfile64` | ok |  |
| 429 | `test.test_zipimport` | ok |  |
| 430 | `test.test_zipimport_support` | ok |  |
| 431 | `test.test_zlib` | ok |  |
| 432 | `test.test_zoneinfo` | ok |  |
| 433 | `test.test_zstd` | err | unittest.case.SkipTest: No module named '_zstd' |
