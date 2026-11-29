# M6-n 全批汇总

M6-n 是"3.14 行为面征用"批次：以 CPython 3.14.10 的 `test/` 套件为标尺，按失败簇推进，
每片一次提交、门禁 `:runtime:test :front-native314:test :embedding:test` 全绿。
范围含三个前置单点（切片 1–3）、编译期诊断/警告面 20 套（切片 4–19）与容器/迭代/序列协议
16 套（切片 6、8、20–21），另加收尾的警告面与两处真挂起（切片 22–23）。

## 三个单点的实际收敛数

| 单点 | 根因修复 | 标尺与收敛 |
| --- | --- | --- |
| `'%.d'` 整数精度 | `Percent.java` 把整数精度当小数位；改为对整数按精度补零、精度 0 时省略小数点 | `test_peepholer` **6554 blocks → 221 blocks**（142 examples，97F/124E）。改善全部来自 `test_format_combinations`：`-k test_format_combinations` 通过；余项是字节码/`co_linetable` 差异，与格式化无关 |
| `array.array` 序列槽 | `bisect` 的序列判定补 `array.array`；`Classes` 读取 `__abc_tpflags__`，`array.array`/`memoryview` 补 `SEQUENCE` 标志 | `test.datetimetester.ZoneInfoTest`+`IranTest` **1452 blocks → 2 examples**（余两项是 1935 年台湾时区历史数据）；`test_bisect` 对应用例转绿 |
| 内置类型签名文本 | `inspect.signature` 的文本重建对齐参考：`text_signature` 的 `/`、`*`、默认值与注解的排列 | `test_inspect` **64F/427E（491 blocks）→ 68F/33E（101 blocks）**，390 blocks 收敛；余项是 `dis`/`co_code` 与 `getsource` 面 |

## 切片总表

| 切片 | 主题 | 关键收敛 |
| --- | --- | --- |
| 1 | `'%.d'` 整数精度 | `test_peepholer` 6554→221 blocks（见上） |
| 2 | `array.array` 序列槽 | datetime ZoneInfo 1452→2 examples（见上） |
| 3 | 内置类型签名文本 | `test_inspect` 491→101 blocks（见上） |
| 4 | `defaultdict` 缺方法、`match` `TryStar` | `test_defaultdict` 2F/4E→1F/1E；`test_patma` 8→5 errors |
| 5 | 编译簇基线聚簇、字符串/语法文案 | `test_string_literals` 20 examples 全绿；`test_codeop` 8F/5E→4F/4E；编译簇 315→301 blocks（277F/38E） |
| 6 | 迭代器/下标/`bytes` | `test_userlist` 2F/5E→1F；`test_tuple` 6F/1E→5F；`test_list` 2F/1E→1F/1E |
| 7 | `dict` 面 | `test_dict` 9F/6E→2F/4E |
| 8 | 容器协议 | `test_range` 1F→OK；`test_dictviews` 2E→OK；`test_shelve` 12F→OK；`test_contains` 2E→OK |
| 9 | `match` 编译期诊断前置 | `test_patma` 58F/5E→46F/0E；`test_bool`/`test_index` 1F→OK |
| 10 | `match` 诊断续 | `test_patma` 46F→39F |
| 11 | `match` 诊断收束、行号 | `test_patma` **39F→328 例全绿** |
| 12 | 表达式/子句级文案 | `test_syntax` 36→23（19F/4E） |
| 13 | 赋值目标/`with`/`except` 文案 | `test_syntax` 23→7（3F/4E） |
| 14 | 剩余语法文案 | `test_syntax` 7→1（仅模块 doctest） |
| 15 | 源编码/字面量/未闭合输入 | `test_source_encoding` 34F/12E→94 例全绿（skip 1）；`test_utf8source` 1E→全绿；`test_compile` 63F/3E→62F/2E；`test_eof` 3→1 |
| 16 | 交互式未闭合输入、缺失逗号警告 | `test_named_expressions` 1F→74 例全绿；`test_codeop` 1F/2E→13 例全绿；`test_future_stmt`/`test_flufl`/`test_index`/`test_keywordonlyarg` 全绿 |
| 17 | 字面量告警、解析/符号表 | `test_grammar` 15F/2E→75 例全绿；`test_tstring` 14F→17 例全绿 |
| 18 | 类型注释、`feature_version` | `test_type_comments` 14F→18 例全绿（skip 1） |
| 19 | `pass` 无指令、`-OO` 文档串省略 | `test_compile` 56F/2E→48F/2E |
| 20 | `int.__hash__`、`defaultdict` 复制、`groupby`/`tee` | `test_itertools` 8F/39E→7F/36E |
| 21 | 12 个游标类型可派生 | `test_itertools` **7F/36E→7F/4E**（32 个派生 error 清零） |
| 22 | `warn_explicit` 源行、`__main__` 例外 | `test_warnings` 6F→3F |
| 23 | `str` 索引 O(1) 快路、管道写唤醒 | `test_email` 1809 例 **14.5s**（原 >900s 挂起）；`test_xpickle` 928 例 **88s**（原挂起） |

## 两个簇的收尾状态

- **编译期诊断/警告 20 套**：`patma`/`source_encoding`/`utf8source`/`named_expressions`/`codeop`/
  `grammar`/`tstring`/`type_comments`/`future_stmt`/`flufl`/`index`/`keywordonlyarg`/
  `string_literals`/`bool` 全绿。余项为具名墙：`test_compile`（bytecode/`co_linetable`、
  `_testinternalcapi`）、`test_syntax`（PEG 文案 199 例，需先放宽解析再交编译器报错）、
  `test_positional_only_arg`（`co_code` 无内联缓存槽，`dis` 解码偏差）、`test_eof`
  （`PyRun_File` tokenizer 末行换行）、`test_univnewlines`（文件 `seek`）。
- **容器/迭代/序列协议 16 套**：`shelve`/`defaultdict`/`dictviews`/`contains`/`range`/`iterlen`/
  `userdict` 全绿；`itertools` 仅余具名墙。`datetime` 881 项中 748 是 ZoneInfo 历史数据、
  约 96 是 `strftime`；`dict`/`tuple`/`list`/`deque`/`sort`/`userlist` 余项均为 `sys.getsizeof`、
  gc 跟踪、`__del__` 确定性、结果元组复用等具名偏差。唯一可继续但代价大的项是
  `test_set.test_do_not_rehash_dict_keys`（需在 `LinkedHashSet` 旁保存长哈希并打通 dict↔set 四条路径）。

## 两处真挂起（切片 23）

1. **`test_email`**：挂在 `test_get_param_linear_complexity`（10 万参数）。`PyStr` 的
   `charIndex` 每次都用 `String.offsetByCodePoints(0, at)` 从串首扫描，`_parseparam` 的
   `str.find`/`str.count`/切片因此退化为 O(n²)。修法是构造时记下"UTF-16 偏移即码点下标"
   （`codePoints == value.length()`，无代理对），`charIndex`/`between` 走 O(1) 快路；
   16k 参数由约 1.7s 降到 0.18s，10 万参数约 1s。
2. **`test_xpickle`**：挂在 `test_framing_large_objects`。父进程向 worker 的 stdin 一次写
   ~3 MiB，`Fds.write` 在管道缓冲满后 `pipe.wait()`，而 `Fds.read` 消费数据后从不
   `notifyAll`，写者永远不被唤醒（内核管道行为由 `Fds.Pipe` 在进程内模拟）。补上读侧消费后的
   `notifyAll` 即解；小写入（< 64 KiB）从不触发，所以此前只在跨版本大 pickle 上暴露。
