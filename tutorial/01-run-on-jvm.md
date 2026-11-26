# 01 · 在 JVM 上运行 Jython 3

## 1. 前置条件

- **JDK 21 LTS 或更高**。仓库用 jenv 固定本机版本，构建时：

  ```bash
  export JAVA_HOME=$(jenv javahome)   # 或直接指向 JDK 21/25 的安装目录
  java -version                       # 21 或 25 均可
  ```

- **不需要安装 CPython**。默认编译器是 Java 原生实现；发行产物自带标准库。
  只有显式设置 `-Djy3.compiler=stage-a`（或环境变量 `JY3_COMPILER=stage-a`）时才需要
  `python3.14`，那是调试用的可选前端。

## 2. 构建安装产物

```bash
./gradlew :embedding:installDist
```

产物在 `embedding/build/install/jy3/`：

```
bin/jy3                    # 启动脚本（Unix；Windows 是 bin/jy3.bat）
lib/*.jar                  # runtime / front-native314 / javainterop / embedding
                           # + xz / commons-compress(+io/lang3/codec)：_bz2、_lzma 的纯 Java 依赖
lib/python3.14/            # 随发行的标准库（153 个顶层模块 + 36 个包，共 716 个 .py，约 23 MB）
```

`./gradlew :embedding:distZip` 可生成可分发的 zip；`installDist`/`distZip` 都不包含 Stage A
前端 jar（`front-cpython314`）。

下文所有命令里的 `jy3` 均指 `embedding/build/install/jy3/bin/jy3`。也可以放进 `PATH`：

```bash
export PATH="$PWD/embedding/build/install/jy3/bin:$PATH"
```

在源码树里直接 `java -cp` 启动也可以，但 `sys.prefix` 的推导会退化为「找到含 `Lib/os.py` 的
目录」，推荐用安装版启动脚本。

## 3. 三种最基本的运行方式

### 3.1 `-c`：一行程序

```bash
jy3 -c "print(1 + 1)"
```

预期输出：

```
2
```

### 3.2 脚本文件

`examples/hello.py`：

```python
import sys

print("hello, jvm")
print("python", ".".join(map(str, sys.version_info[:3])))
print("argv:", sys.argv)
```

```bash
jy3 examples/hello.py a b
```

预期输出（`sys.argv[0]` 是脚本名）：

```
hello, jvm
python 3.14.0
argv: ['examples/hello.py', 'a', 'b']
```

### 3.3 `-m`：以模块方式运行

`-m` 走标准库自己的 `runpy`，所以包/`__main__.py`/`__spec__` 的语义与 CPython 一致：

```bash
cd lib-python/3.14
jy3 -m unittest test.test_json
```

### 3.4 交互式 REPL

在终端里直接执行 `jy3` 进入 REPL；也可以用管道喂输入（`-i` 让管道内容按交互方式逐条执行）：

```bash
printf 'x = 2\nx * 21\n' | jy3 -i
```

预期输出：

```
42
```

REPL 支持多行块（`def`/`class`/`with`）与出错后续跑；`-i` 加在脚本后面表示「跑完脚本再进交互」。
REPL 不打印 `>>> ` 提示符（本运行时没有行编辑器），只输出表达式的值。

## 4. 常用选项

| 选项 | 含义 | 状态 |
|---|---|---|
| `-c cmd` | 执行字符串 | 可用 |
| `-m mod` | 以脚本方式运行模块（终止选项解析） | 可用 |
| `-` | 从标准输入读程序 | 可用 |
| `-i` | 程序运行后进入交互循环 | 可用 |
| `-S` | 不导入 `site` | 可用 |
| `-E` | 忽略 `PYTHONPATH`/`PYTHONHOME`/`PYTHONWARNINGS` | 可用 |
| `-I` | 隔离模式（隐含 `-E`/`-s`，且不把当前目录放入 `sys.path`） | 可用 |
| `-B` | 不写字节码缓存 | 可用（本运行时不写 `.pyc`，该行为恒成立） |
| `-W arg` | 警告过滤（原样交给 `warnings`） | 可用 |
| `-X utf8/dev/faulthandler` | 实现选项 | 仅这三个键 |
| `-cp p` / `--class-path p` | 追加 Java 类路径（目录或 jar） | 可用，Jython 3 自有选项 |
| `-O` / `-OO` | 优化等级 | 接受但 `__debug__` 不会因此改变（具名偏差） |
| `-b` / `-bb` | `BytesWarning` | 未实现，退出码 3 |

未实现的选项会打印原因并以 `NOT_IMPLEMENTED`（退出码 3）退出，不会静默忽略。

## 5. 标准库与搜索路径

- 安装版启动时 `sys.prefix` 是安装根，`sys.path` 首项是脚本目录（或 `-m` 的工作目录），
  然后才是 `<prefix>/lib/python3.14`；`site` 在启动期导入（除非 `-S`），`site-packages` 与
  `.pth` 由 `site` 自己处理。
- 源码树里运行（`java -cp ... org.python.util.jy3`）时，`Lib/` 被当作标准库目录。
- 本运行时不写 CPython `.pyc`，也不会把 `__pycache__` 当作源码来源；`__cached__` 与
  `sys.dont_write_bytecode` 的语义保留，但落盘产物只可能是自有 `JY3C` 格式（由
  `py_compile` 写出，只有本运行时能读回）。

实测（清空 `PYTHONPATH`）：

```bash
env -u PYTHONPATH jy3 -c "import sys; print(sys.prefix); print(sys.path[:3])"
```

## 6. 退出码

| 情况 | 退出码 |
|---|---|
| 正常结束 / `sys.exit()` / `sys.exit(0)` | 0 |
| 未捕获异常 | 1 |
| 用法错误、脚本不可读 | 2 |
| 功能未实现（`-b`、未知 `-X` 等） | 3 |
| 内部错误（安装损坏等） | 70 |
| `KeyboardInterrupt` | 130 或信号终止 |

`sys.exit("message")` 会把字符串打印到 stderr 并返回 1，与 CPython 一致。

## 7. 运行测试门禁

仓库自带 JUnit 门禁与 CPython 回归对拍：

```bash
export JAVA_HOME=$(jenv javahome)
env -u PYTHONPATH ./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false
```

单独跑 CPython 某套回归（工作目录必须是含 `test/` 的 `lib-python/3.14`）：

```bash
cd lib-python/3.14
jy3 -m unittest test.test_json          # 包形式的套件用 -m unittest
jy3 --harness test_types                # test/<name>.py 形式，走 harness 退出码协议
```
