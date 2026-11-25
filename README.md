# Jython 3（`jy3`）——在 JVM 上运行 Python 3.14

`jy3` 是把 CPython 3.14 的语义搬到 JVM 上的 Python 运行时：Python 源码由 Java 侧的前端编译成自有
code object，再由 JVM 上的解释器执行；Java 对象与 Python 对象可双向互操作，也提供从 Java 嵌入
Python 的 API。

目标是**贴近 CPython 3.14 的可观察语义**，不是 `.pyc` 二进制兼容：运行时既不读也不写 CPython
的字节码缓存，自有缓存格式为 `JY3C`。与参考实现的结构性偏差集中在
[docs/plan/hard-walls-and-deviations.md](docs/plan/hard-walls-and-deviations.md)。

当前进度：M0–M5 已收口（默认编译前端为原生前端，运行 Python 不再需要本机装 CPython）；M6 的 C 扩展
兼容按批次推进中。里程碑、验收判据与切片计数以 [PLAN.md](PLAN.md) 为准，逐切片明细在
[PLAN-progress.md](PLAN-progress.md)。面向使用者的上手教程（运行、互操作、嵌入）见
[tutorial/README.md](tutorial/README.md)，本文件讲维护、构建与验证。

---

## 1. 前置条件

| 用途 | 要求 | 说明 |
|---|---|---|
| 运行 `jy3` | JDK 21 或更高 | 发行版自带原生前端与纯 Python 标准库，运行期不需要 CPython |
| 构建 / 门禁 | JDK 21（必须已安装） | Gradle toolchain 固定 21、`--release 21`；JDK 25 可运行构建（CI 矩阵 21/25），但不能作为编译目标 |
| 构建 / 门禁 | CPython **3.14** | 校验 opcode 表、生成 marshal 语料与 vendored 测试树、装配 `Lib/`；默认取 `PATH` 上的 `python3.14` |
| 构建 | Gradle Wrapper 9.8.1 | 首次执行 `./gradlew` 会自动下载 |

本地 JDK 用 **jenv** 管理，仓库根的 `.java-version` 固定为 `21.0.12.1`：

```sh
# 先用系统包管理器装好 JDK 21，再把它注册进 jenv（只需一次）
jenv add <JDK-21-home>     # macOS Temurin: /Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home
jenv local 21.0.12.1       # 与仓库的 .java-version 一致
export JAVA_HOME=$(jenv javahome)
./gradlew doctor           # 打印 Gradle daemon、toolchain 目标与 jenv 选择
```

`gradle.properties` 关闭了 toolchain 自动下载，因此**必须事先装好 JDK 21**；只装 JDK 25 会因找不到
21 而失败。不用 jenv 时，装任意 Temurin 21 并把 `JAVA_HOME` 指过去即可。`jenv versions` 可确认
21 已被识别。

CPython 3.14 只是构建期依赖。确认它已就位：

```sh
command -v python3.14 && python3.14 -V
```

`jy3` 本身在原生前端下不调用它；只有显式选择 Stage A 前端时才需要。

---

## 2. 快速开始

```sh
git clone <repo-url> jython3-poineer
cd jython3-poineer
export JAVA_HOME=$(jenv javahome)

./gradlew :embedding:installDist
./embedding/build/install/jy3/bin/jy3 -c "print(1 + 1)"    # 2
```

首次构建会下载 Gradle 发行版与 Maven Central 上的依赖。`installDist` 会先执行
`:stdlib:syncLib`，从参考 CPython 3.14 安装里装配纯 Python 标准库到 `Lib/`，再复制进安装目录的
`lib/python3.14`。产物布局：

```text
embedding/build/install/jy3/
  bin/jy3
  lib/
    embedding-0.1.0-M0.jar
    front-native314-0.1.0-M0.jar
    javainterop-0.1.0-M0.jar
    runtime-0.1.0-M0.jar
    python3.14/            # 纯 Python 标准库（由 Lib/ 复制而来）
```

需要可分发的压缩包时用 `./gradlew :embedding:distZip`（或 `distTar`），产物在
`embedding/build/distributions/`。压缩包已内含标准库，解压到目标机器即可运行——目标机器只需要
JDK 21+，不需要 CPython 3.14 或 Gradle。

开发期也可以不安装，直接从源码树运行：

```sh
./gradlew :embedding:run --args="-c \"import os; print(os.name)\""
```

从仓库内启动时，启动器会向上寻找带 `Lib/os.py` 的目录作为源码树前缀；`installDist` 的产物则用
`bin/jy3` 所在的安装根作为 `sys.prefix`。

---

## 3. 运行 Python

安装后的 `jy3` 与 CPython 的命令行习惯基本一致：

```sh
jy3 -c "import sys; print(sys.version)"
jy3 hello.py
jy3 -m json.tool < data.json
jy3                                  # 交互式 REPL
jy3 -i script.py                     # 脚本结束后进入 REPL
echo 'print(40 + 2)' | jy3 -
```

下文示例里的 `jy3` 指 `embedding/build/install/jy3/bin/jy3`（把它加入 `PATH` 后可直接写 `jy3`）。
`sys.argv`、`__name__`、`sys.path` 与参考实现同形；脚本异常时退出码为 1，用法错误为 2，
未实现的命令行选项为 3，`sys.exit(n)` 按 `n` 退出。

### 3.1 命令行选项

| 选项 | 作用 |
|---|---|
| `-c cmd` | 执行一段源码 |
| `-m mod` | 以脚本方式运行模块（`runpy` 语义） |
| `-` | 从 stdin 读程序 |
| `-i` | 脚本结束后进入交互模式 |
| `-cp p` / `--class-path p` | 把目录或 jar 加入 Java 互操作类路径（可重复） |
| `-B` | 不写字节码缓存；本运行时的 `import` 本就不落盘缓存（显式 `py_compile` 除外） |
| `-O` / `-OO` | 打开优化级别：`__debug__` 为 False，`sys.flags.optimize` 相应变化 |
| `-E` | 忽略 `PYTHONPATH` / `PYTHONHOME` / `PYTHONWARNINGS` |
| `-I` | 隔离模式：等价于 `-E -s`，且不把工作目录放进 `sys.path[0]` |
| `-S` | 不导入 `site` |
| `-s` | 不把用户 site 目录加入 `sys.path` |
| `-u` | 接受该选项；标准流直接使用 JVM 的流，不再叠加 Python 层缓冲 |
| `-W arg` | 警告控制，原样交给 `warnings` |
| `-X utf8\|dev\|faulthandler` | 运行时选项；其他 `-X` 键会按名字拒绝 |
| `-V` / `-h` | 版本 / 帮助 |

未实现的选项会明确报告，而不是静默忽略：`-b` / `-bb`（需要比较点的 `BytesWarning`）会以退出码 3
拒绝，未知的 `-X` 键也会按名字拒绝。需要第三方 Java 类时，用 `-cp` 或把 jar 放进 JVM 自己的
classpath：

```sh
jy3 -cp libs/acme.jar app.py
```

### 3.2 离线运行

原生前端是默认值。确认发行版不依赖外部 CPython 与 `PYTHONPATH`：

```sh
env -u PYTHONPATH -u JY3_REF_PYTHON \
  PATH=/usr/bin:/bin JAVA_HOME=$(jenv javahome) \
  ./embedding/build/install/jy3/bin/jy3 \
  -c "import os, json, pathlib, dataclasses, asyncio; print('offline ok')"
```

### 3.3 Python 调用 Java

```python
import java.util
from java.util import ArrayList

items = ArrayList()
items.add(1)
items.add(2)
print(type(items).__name__, list(items), sum(items))   # ArrayList [1, 2] 3
```

`import java.util`、`from java.util import ArrayList`、重载选择、静态成员、SAM 接口等已支持的
互操作面见 [docs/plan/embedding-interop.md](docs/plan/embedding-interop.md)；Java 类的继承与
Java 接口的实现目前仍是缺口，文档里逐项登记。Java 类需要在本 JVM 的 classpath 上（或通过
`-cp` 加入）。

---

## 4. 编译前端：原生默认，Stage A 可选

运行时有两个编译前端，接口由 `runtime` 的 `SourceCompiler` 定义（决策 D2）：

| 前端 | 模块 | 是否需要 CPython | 说明 |
|---|---|---|---|
| **原生（默认）** | `front-native314` | 否 | Java 侧 tokenizer + PEG 解析器 + AST + symtable + 自有 `NativeCode` / `JY3C` 缓存 |
| Stage A（可选） | `front-cpython314` | 是 | 启动 `python3.14` 子进程生成 marshal v5 code object，JVM 侧解释执行 |

默认发行版**不包含** Stage A 的 jar。安装后的 `bin/jy3` 直接就是原生前端；可显式要求原生并对缺失
报错：

```sh
JY3_OPTS="-Djy3.compiler=native" ./embedding/build/install/jy3/bin/jy3 -c "print(1 + 1)"
# 等价写法：JY3_COMPILER=native ./embedding/build/install/jy3/bin/jy3 -c "print(1 + 1)"
```

`JY3_OPTS` 是启动脚本透传给 JVM 的选项变量；属性优先于环境变量。

想调试 Stage A 时，先构建它的 jar，再用 `java -cp` 直接运行启动器：

```sh
./gradlew :front-cpython314:jar
java -cp "embedding/build/install/jy3/lib/*:front-cpython314/build/libs/front-cpython314-0.1.0-M0.jar" \
  -Djy3.compiler=stage-a \
  -Djy3.prefix="$PWD" \
  org.python.util.jy3 -c "print(1 + 1)"
```

说明：

- 绕过启动脚本时，不在源码树内就用 `-Djy3.prefix` 指定安装根或源码树根；从仓库根运行会自动
  识别源码树。
- 运行时**没有**「原生编译失败就悄悄回退 Stage A」的路径；显式选择缺失的前端会得到一句点名原因。
- 参考解释器可用 `JY3_REF_PYTHON=<bin>` 或 `-Djython3.refPython=<bin>` 指定。

---

## 5. 从 Java 嵌入

`PythonInterpreter` 的可用面：`exec`、`eval`、`eval(String, Class<T>)`、`invoke`、`get`、
`getPyObject`、`set`、`export(Class<I>)` 与 `PythonInterpreter.interp()`（共享 `__main__`）。

```java
import java.util.List;
import org.python.core.PyRuntime;
import org.python.util.PythonInterpreter;

public class EmbedDemo {
    public static void main(String[] args) {
        // 标准库目录：安装产物是 <prefix>/lib/python3.14；源码树是 <repo>/Lib
        PyRuntime.setSysPath(List.of(args[0]));

        PythonInterpreter interp = new PythonInterpreter();
        interp.exec("import json, math");
        interp.set("x", 41);
        interp.exec("y = x + 1");
        System.out.println(interp.get("y"));                 // 42
        System.out.println(interp.eval("json.dumps({'a': 1})"));
        System.out.println(interp.eval("math.sqrt(16)"));    // 4.0
    }
}
```

编译与运行（使用安装产物的 jar 与标准库；Windows 上类路径分隔符换成 `;`）：

```sh
CP="embedding/build/install/jy3/lib/*"
javac -cp "$CP" EmbedDemo.java
java -cp ".:$CP" EmbedDemo "$PWD/embedding/build/install/jy3/lib/python3.14"
```

要点：

- 嵌入时不经过 `bin/jy3` 启动脚本，**`sys.path` 不会自动包含标准库**，需像上面一样调用
  `PyRuntime.setSysPath(...)`；只设置 `-Djy3.prefix` 不会把目录加入 `sys.path`。
- 构造 `PythonInterpreter` 时按「显式选择 → 原生 → 可运行的 Stage A」安装编译器，因此嵌入者也
  不需要本机 CPython。
- Python 异常跨边界为 `PyRaise`；Java 异常进入 Python 后由 `PyJavaThrowable` 带回原对象。

---

## 6. 构建、测试与门禁

常用任务：

| 命令 | 作用 | 需要 CPython 3.14 |
|---|---|---|
| `./gradlew doctor` | 核对 daemon JDK、jenv 选择与编译目标 | 否 |
| `./gradlew build` | 编译 + 单元测试 + 各模块 `check` | 是 |
| `./gradlew check` | 门禁：测试与一致性检查 | 是 |
| `./gradlew :embedding:installDist` | 装配标准库并生成可运行的 `jy3` | 是 |
| `./gradlew :stdlib:syncLib` | 只装配 `Lib/` | 是 |
| `./gradlew :harness:syncCpythonTests` | 把参考解释器自带的 `Lib/test` 复制到 `lib-python/3.14` | 是 |
| `./gradlew :harness:harnessCpythonRef` | 用参考 CPython 跑 smoke 套件（校验测量工具本身） | 是 |
| `./gradlew :harness:harnessJy3` | 用 `jy3` 跑 smoke 套件 | 是（且需 `installDist`） |
| `./gradlew :front-cpython314:jar` | 构建可选的 Stage A 前端 jar | 否 |
| `./gradlew :embedding:run --args="..."` | 从源码树直接运行 CLI | 否（导入标准库前需 `Lib/`） |

「需要 CPython 3.14」指全新检出或参考解释器版本变化时：`Lib/`、`lib-python/` 已存在且输入未变
时 Gradle 可能复用缓存，但门禁仍会在一致性任务里调用参考解释器。

### 6.1 门禁命令

仓库统一使用下面这条命令作为门禁（清空 `PYTHONPATH`，并关闭文件系统监视）：

```sh
env -u PYTHONPATH ./gradlew check --no-watch-fs -Dorg.gradle.vfs.watch=false
```

`check` 会顺带执行：`runtime:checkOpcodes`（opcode 表与参考解释器一致）、
`front-cpython314:syncMarshalFixtures` 与对应测试、`stdlib:checkLib`（`Lib/` 与参考安装一致）、
`harness:harnessCpythonRef`，以及各模块的 JUnit 5 测试。

只跑某个模块或某个测试类：

```sh
./gradlew :embedding:test --tests 'org.python.util.Jy3LauncherTest'
```

### 6.2 参考解释器与版本一致性

构建脚本在不同位置读取同一个参考解释器，两种来源（Gradle 属性优先于环境变量）：

1. Gradle 属性 `-Pjython3.refPython=<bin>`（opcode 表、marshal 语料、harness）与
   `-Pjy3.refPython=<bin>`（`Lib/` 装配）——注意两个属性名不同；
2. 环境变量 `JY3_REF_PYTHON=<bin>`（所有构建任务都认，**推荐统一设置**）；
3. 都没有时取默认 `python3.14`。

```sh
export JY3_REF_PYTHON=/opt/homebrew/bin/python3.14
./gradlew check
```

版本一致性是硬要求：marshal 语料、vendored 测试树都由**同一个**参考二进制生成。不要拿一棵
`3.14` 分支源码树去配一个不同小版本的二进制——`test.support` 可能调用该二进制不存在的符号，
harness 会把版本漂移误报成运行时崩溃。需要刻意固定测试树时用
`-Pjython3.cpythonTestDir=<dir>`。

### 6.3 CI

[.github/workflows/ci.yml](.github/workflows/ci.yml) 在 Ubuntu / macOS 14 与 JDK 21 / 25 的矩阵上：

1. `:harness:syncCpythonTests`；
2. `./gradlew build`；
3. `:harness:harnessCpythonRef`；
4. `:harness:harnessJy3`（当前允许失败，用于观察）。

CI 不覆盖 Windows。仓库带了 `gradlew.bat` 与生成的 `jy3.bat`，但 Windows 未纳入验证矩阵，
遇到问题按未验证环境处理。

---

## 7. 目录与模块

| 路径 | 职责 |
|---|---|
| `runtime/` | `org.python.core`：Python 3 对象模型、槽位、帧、异常、导入系统、内建模块。**不含**任何 CPython 字节码细节 |
| `front-cpython314/` | Stage A 前端：marshal v5 读取 + CPython wordcode 解释；可选，不随默认发行版 |
| `front-native314/` | Stage B 原生前端：tokenizer、PEG 解析器、AST、symtable、`NativeCode`、`JY3C` 缓存 |
| `javainterop/` | `PyJavaType`、`JavaMethods`/`Overloads`、`JavaConvert`、`PackageIndex`、`PyJavaThrowable` 等 Java 互操作 |
| `embedding/` | `PythonInterpreter`、`jy3` CLI、REPL、编译器装配 |
| `stdlib/` | `Lib/` 装配脚本（按参考的 `sys.stdlib_module_names` 取样） |
| `harness/` | 黄金测试工具：vendored CPython 测试树 + 双向意外检测（不随发行版） |
| `Lib/` | **生成物**：纯 Python 标准库，由 `:stdlib:syncLib` 写入，不提交 |
| `lib-python/3.14/` | **生成物**：vendored CPython 测试树，不提交 |
| `refs/` | 本地参考克隆（Jython 2.7 / CPython 等），不参与构建，不提交 |
| `docs/plan/` | 专题计划文档：原生前端、嵌入互操作、扩展批次、硬墙清单等 |
| `PLAN.md` / `PLAN-progress.md` | 里程碑主线 / 逐切片明细 |

`Lib/`、`lib-python/`、`refs/`、`build/`、`.gradle/` 都在 `.gitignore` 中，**不要手工编辑或提交**；
升级标准库用 `:stdlib:syncLib` 重新生成。

测试语料分布在各模块的 `src/test/resources/` 下（例如原生前端的 `corpus/`、`expected/`、
`diagnostics/`，嵌入层的 `m1`–`m6a` 语料），修改行为时应同步更新对应语料与断言。

---

## 8. 代码维护约定

- **文档同源**：`PLAN.md` 只保留里程碑与判据主线；切片明细追加到 `PLAN-progress.md`；长专题放
  `docs/plan/`。完成一个切片时同步更新对应计划文档。
- **一次提交**：代码、语料、门禁结果与计划文档更新放在同一次提交里，不拆成两次。
- **提交信息**：用英文；按里程碑推进时以「里程碑 + 切片序号」开头，例如
  `M6-e 3: close four runtime gaps`。只有确实指向中文等非英文内容时才保留原文。
- **不造假值**：JVM 结构性做不到的能力登记到
  [docs/plan/hard-walls-and-deviations.md](docs/plan/hard-walls-and-deviations.md)，不得用常量、
  空壳实现或修改断言去凑绿。
- **参考一致性**：语法、错误消息、行号列号、测试终值都以同一版 CPython 3.14 为准；新差异要么
  修掉，要么在计划文档中具名。

---

## 9. 常见故障

| 现象 | 原因 | 处理 |
|---|---|---|
| `No matching toolchains found ... languageVersion=21` | 本机没有 JDK 21，且禁止自动下载 | 安装 Temurin 21 并用 `jenv add <JDK-21-home>` 注册，再 `./gradlew doctor` |
| `'python3.14' could not generate marshal fixtures` | 构建期找不到参考解释器 | 装 CPython 3.14，或 `export JY3_REF_PYTHON=<bin>` |
| `cannot query 'python3.14' for its stdlib path` | 同上 | 同上；或 `-Pjython3.cpythonTestDir=<dir>` 指定测试树 |
| `ModuleNotFoundError: No module named 'os'`（安装版） | `Lib/` 未生成或未复制进安装目录 | `./gradlew :stdlib:syncLib :embedding:installDist` |
| 嵌入时 `import json` 失败 | 没把标准库目录告诉运行时 | 先 `PyRuntime.setSysPath(List.of("<prefix>/lib/python3.14"))` |
| `the Stage A front end is not on this classpath` | 默认发行版不带 Stage A，却强制了 `stage-a` | 按 §4 构建 jar 并用 `java -cp` 加入；或改回默认原生 |
| `no source compiler is available: ...` | classpath 缺 `front-native314`，且没有可用的 CPython 3.14 | 使用完整安装产物，或补齐原生 jar |
| `checkOpcodes` 失败 | `Opcodes.java` 与当前参考解释器的指令集不一致 | 先确认所有构建任务用的是同一个 3.14；确需升级参考版本时再重新生成并走评审：`python3.14 runtime/tools/gen_opcodes.py > runtime/src/main/java/org/python/core/Opcodes.java` |
| harness 报 `CRASH` / `_testlimitedcapi` 相关 | vendored 测试树与参考二进制小版本不一致 | 用默认 `:harness:syncCpythonTests` 重新取样，或让 `-Pjython3.cpythonTestDir` 指向匹配的树 |
| 期望 `__pycache__/*.pyc` 可导入 | 本运行时按设计不读 CPython 字节码 | 使用源码或自有 `JY3C` 产物；legacy `.pyc` 会抛出点名原因的 `ImportError` |

---

## 10. 已知边界

- **JVM 结构性硬墙**：`sys.getrefcount` 只对长生对象回答哨兵值、其余明确拒绝；`__del__` 的确定性
  终结时机；`sys.getsizeof`、`sys.gettrace`/`settrace`；`fork`/`exec`/`posix_spawn`；
  `chmod` 的 SUID/SGID/sticky；`st_blksize`/`st_blocks`/`st_gen`；`zlib` windowBits 等。逐条说明见
  [docs/plan/hard-walls-and-deviations.md](docs/plan/hard-walls-and-deviations.md)。
- **不做的方向**：CPython C-API 扩展模块（numpy 等）、`.class` 导出、Python 子类化 Java、
  `_sqlite3`（改走 JDBC 上的 `zxJDBC`）、`_ctypes`、`_tkinter`、Windows 专属模块、子解释器。
- **标准库面**：发行版带 187 个纯 Python 模块；扩展支撑面由 Java 实现或按需裁剪，`ctypes`、
  `lzma`、`bz2`、`curses`、`tkinter`、`readline` 等离线不可用。
- **字节码缓存**：不产生也不读取 CPython `.pyc`；`py_compile` / `compileall` 写出自有 `JY3C`
  形式，只有本运行时的 loader 能读回。

更细的边界、每个测试套件的终值与偏差说明见 [PLAN.md](PLAN.md) 与
[PLAN-progress.md](PLAN-progress.md)。
