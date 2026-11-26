# regrtest 全量台账（导入级，进行中）

> 2026-11-26 实测。口径：Homebrew CPython 3.14.10 的 `lib/python3.14/test/test_*.py`（含包），
> 逐个在 `jy3` 里 `import test.<name>`。`ok` = 模块能导入（用例可被发现），`err` = 导入失败
> 及异常首行。**这不是用例执行结果**；执行级数字见各专题章节（`test_ensurepip` 32/32、
> `test_venv` 42 ran/12 ok/4F/16E/10S）。

本轮跑到 `test_dict` 为止共 94 个：ok 77，err 17。随后 `test_dictcomps` 的导入触发编译器内部错误，
按「结构做不到就停手」停在 `test_dictcomps`，原因与已修的一半见 §3.15 与「P1 第 4 项」。

| # | 模块 | 状态 | 异常（首行） |
|---|---|---|---|
| 1 | `test.test___all__` | ok |  |
| 2 | `test.test__colorize` | ok |  |
| 3 | `test.test__interpchannels` | err | SkipTest: No module named '_interpchannels' |
| 4 | `test.test__interpreters` | err | SkipTest: No module named '_interpreters' |
| 5 | `test.test__locale` | ok |  |
| 6 | `test.test__opcode` | ok |  |
| 7 | `test.test__osx_support` | ok |  |
| 8 | `test.test_abc` | ok |  |
| 9 | `test.test_abstract_numbers` | ok |  |
| 10 | `test.test_android` | err | SkipTest: Android-specific |
| 11 | `test.test_annotationlib` | err | NotImplementedError: ('starred expressions outside calls, displays and targets is not implemented until slice 5b', ('/opt/homebrew/Cellar/python@3.14/3.14.10/Frameworks/Python.framework/Versions/3.14/lib/python3.14/test/test_annotationlib.py', 295, 19, None, 295, 21)) |
| 12 | `test.test_apple` | ok |  |
| 13 | `test.test_argparse` | ok |  |
| 14 | `test.test_array` | ok |  |
| 15 | `test.test_asdl_parser` | err | SkipTest: test irrelevant for an installed Python |
| 16 | `test.test_asyncgen` | ok |  |
| 17 | `test.test_atexit` | ok |  |
| 18 | `test.test_audit` | err | AttributeError: module 'sys' has no attribute 'is_remote_debug_enabled' |
| 19 | `test.test_augassign` | ok |  |
| 20 | `test.test_base64` | ok |  |
| 21 | `test.test_baseexception` | ok |  |
| 22 | `test.test_bdb` | ok |  |
| 23 | `test.test_bigaddrspace` | ok |  |
| 24 | `test.test_bigmem` | ok |  |
| 25 | `test.test_binascii` | ok |  |
| 26 | `test.test_binop` | ok |  |
| 27 | `test.test_bisect` | ok |  |
| 28 | `test.test_bool` | ok |  |
| 29 | `test.test_buffer` | ok |  |
| 30 | `test.test_bufio` | ok |  |
| 31 | `test.test_build_details` | err | TypeError: expected str, bytes or os.PathLike object, not PosixPath |
| 32 | `test.test_builtin` | ok |  |
| 33 | `test.test_bytes` | err | SkipTest: No module named '_testlimitedcapi' |
| 34 | `test.test_bz2` | ok |  |
| 35 | `test.test_c_locale_coercion` | ok |  |
| 36 | `test.test_calendar` | ok |  |
| 37 | `test.test_call` | ok |  |
| 38 | `test.test_charmapcodec` | ok |  |
| 39 | `test.test_class` | ok |  |
| 40 | `test.test_clinic` | err | SkipTest: clinic directory could not be found |
| 41 | `test.test_cmath` | ok |  |
| 42 | `test.test_cmd` | ok |  |
| 43 | `test.test_cmd_line` | ok |  |
| 44 | `test.test_cmd_line_script` | ok |  |
| 45 | `test.test_code` | ok |  |
| 46 | `test.test_code_module` | ok |  |
| 47 | `test.test_codeccallbacks` | ok |  |
| 48 | `test.test_codecencodings_cn` | ok |  |
| 49 | `test.test_codecencodings_hk` | ok |  |
| 50 | `test.test_codecencodings_iso2022` | ok |  |
| 51 | `test.test_codecencodings_jp` | ok |  |
| 52 | `test.test_codecencodings_kr` | ok |  |
| 53 | `test.test_codecencodings_tw` | ok |  |
| 54 | `test.test_codecmaps_cn` | ok |  |
| 55 | `test.test_codecmaps_hk` | ok |  |
| 56 | `test.test_codecmaps_jp` | ok |  |
| 57 | `test.test_codecmaps_kr` | ok |  |
| 58 | `test.test_codecmaps_tw` | ok |  |
| 59 | `test.test_codecs` | ok |  |
| 60 | `test.test_codeop` | ok |  |
| 61 | `test.test_collections` | ok |  |
| 62 | `test.test_colorsys` | ok |  |
| 63 | `test.test_compare` | ok |  |
| 64 | `test.test_compile` | ok |  |
| 65 | `test.test_compileall` | err | SkipTest: No module named '_testmultiphase' |
| 66 | `test.test_compiler_assemble` | ok |  |
| 67 | `test.test_compiler_codegen` | ok |  |
| 68 | `test.test_complex` | ok |  |
| 69 | `test.test_configparser` | err | SyntaxError: (unicode error) 'unicodeescape' codec can't decode bytes in position 10-15: unknown Unicode character name (test_configparser.py, line 376) |
| 70 | `test.test_contains` | ok |  |
| 71 | `test.test_context` | ok |  |
| 72 | `test.test_contextlib` | ok |  |
| 73 | `test.test_contextlib_async` | ok |  |
| 74 | `test.test_copy` | ok |  |
| 75 | `test.test_copyreg` | ok |  |
| 76 | `test.test_coroutines` | ok |  |
| 77 | `test.test_cprofile` | ok |  |
| 78 | `test.test_crossinterp` | err | SkipTest: No module named '_interpreters' |
| 79 | `test.test_csv` | ok |  |
| 80 | `test.test_curses` | err | SkipTest: No module named '_curses' |
| 81 | `test.test_datetime` | ok |  |
| 82 | `test.test_dbm` | ok |  |
| 83 | `test.test_dbm_dumb` | ok |  |
| 84 | `test.test_dbm_gnu` | err | SkipTest: No module named '_gdbm' |
| 85 | `test.test_dbm_ndbm` | err | SkipTest: No module named '_dbm' |
| 86 | `test.test_dbm_sqlite3` | err | SkipTest: No module named '_sqlite3' |
| 87 | `test.test_decimal` | ok |  |
| 88 | `test.test_decorators` | ok |  |
| 89 | `test.test_defaultdict` | ok |  |
| 90 | `test.test_deque` | ok |  |
| 91 | `test.test_descr` | ok |  |
| 92 | `test.test_descrtut` | ok |  |
| 93 | `test.test_devpoll` | err | SkipTest: test works only on Solaris OS family |
| 94 | `test.test_dict` | ok |  |
