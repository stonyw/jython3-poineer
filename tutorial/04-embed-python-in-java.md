# 04 · 在 Java 程序里嵌入 Python 解释器

嵌入 API 是 `org.python.util.PythonInterpreter`，位于 `embedding` 模块。它能做的事刻意很小：
执行语句、求一个表达式、按名字调用函数、在两边传值、把命名空间伪装成 Java 接口。

本文示例是 [examples/EmbedDemo.java](examples/EmbedDemo.java)，下面所有输出都是本机实测。

## 1. 准备类路径

先构建安装产物：

```bash
./gradlew :embedding:installDist
```

安装目录的 `lib/` 里是编译与运行都需要的 jar：

```
embedding-*.jar  runtime-*.jar  front-native314-*.jar  javainterop-*.jar
```

编译并运行示例（示例不依赖任何第三方库）：

```bash
CP=embedding/build/install/jy3/lib
javac -cp "$CP/*" -d /tmp/jy3embed tutorial/examples/EmbedDemo.java
java  -cp "/tmp/jy3embed:$CP/*" EmbedDemo
```

预期输出：

```
add(2, 3) = 5
sum(range(10)) = 45
names = [ada, grace]
add(scale, 4) = 7
raised = ZeroDivisionError: division by zero
exported = hello, jvm
```

在仓库内的 Gradle 工程里使用时，声明对 `:embedding` 的依赖即可（它 `api` 导出 `:runtime`）：

```kotlin
dependencies {
    implementation(project(":embedding"))
}
```

`front-native314` 是默认编译前端，会被 `installDist` 一起放进 `lib/`；如果你手工拼 classpath，
不要漏掉它，否则构造解释器时会得到一条点名的失败信息，而不是链接错误。

## 2. 两个命名空间

| 构造方式 | 命名空间 | 用途 |
|---|---|---|
| `new PythonInterpreter()` | 独立的 `PyModule("__main__")` | 每个嵌入方互不可见（推荐） |
| `PythonInterpreter.interp()` | 运行时共享的 `__main__` | 与同进程脚本共享全局名字 |

两者的 `__name__` 都是 `"__main__"`；区别在于背后是**不同的字典**。Jython 2.7 让所有实例写同一
个 `__main__`，两个子系统会互相抹掉全局变量，这里刻意不再如此。

## 3. API 一览

| 方法 | 作用 |
|---|---|
| `void exec(String source)` | 按模块顶层执行语句，名字留在命名空间里；源码名是 `<string>` |
| `Object eval(String source)` | 求一个表达式，返回 Java 侧对象（见 §5 的类型映射） |
| `<T> T eval(String source, Class<T> required)` | 求值并强制转换成 `T`，失败抛 `IllegalArgumentException` |
| `Object invoke(String name, Object... args)` | 调用命名空间里的函数；名字不存在抛 `NameError` |
| `void set(String name, Object value)` | 注入 Java 值（不拷贝，Python 侧直接操作同一对象） |
| `Object get(String name)` | 取回 Java 侧对象；名字未绑定返回 `null` |
| `<T> T get(String name, Class<T> required)` | 取回并转换，失败抛 `IllegalArgumentException` |
| `PyObject getPyObject(String name)` | 取回原始 `PyObject`（需要 Python 语义时用） |
| `<I> I export(Class<I> face)` | 把命名空间伪装成 Java 接口实现 |

## 4. 典型用法

### 4.1 执行片段并调用函数

```java
PythonInterpreter interp = new PythonInterpreter();
interp.exec("""
        def add(a, b):
            return a + b
        """);
Object result = interp.invoke("add", 2, 3);   // 5
```

参数按边界规则转换（Java `int` → Python `int`，Java `String` → Python `str`，Java 集合 →
可迭代对象），返回值反向转换。

### 4.2 求值表达式

```java
Object n = interp.eval("sum(range(10))");          // Long 45
Integer m = interp.eval("40 + 2", Integer.class);  // 42
```

`eval` 返回的是边界转换后的普通 Java 对象，不是 `PyObject`。

### 4.3 传值与共享对象

```java
java.util.List<String> items = new java.util.ArrayList<>();
interp.set("items", items);
interp.exec("items.add('from-py')");
// items 现在是 ["from-py"]，没有发生拷贝
```

这也是把 Java 服务注入 Python 代码的最短路径：`set("repo", repository)` 之后 Python 里
`repo.find(...)` 直接可用。

### 4.4 接口代理：Python 实现 Java 接口

```java
public interface Greeter {
    String greet(String name);
}

interp.exec("""
        def greet(name):
            return 'hello, ' + name
        """);
Greeter greeter = interp.export(Greeter.class);
System.out.println(greeter.greet("jvm"));   // hello, jvm
```

规则：接口的每个抽象方法按**方法名**去命名空间里找同名 Python 函数。当前版本只支持模块级函数
（命名空间就是一个模块），Python 类实例作为接口实现尚未开放。

### 4.5 异常处理

```java
try {
    interp.exec("1 / 0");
} catch (PyRaise e) {
    System.out.println(e.value().exceptionType().name() + ": " + e.value().str());
    // ZeroDivisionError: division by zero
}
```

- Python 异常统一跨成 `PyRaise`，`value()` 是异常对象本身，可读类型名与参数。
- Java 代码在 Python 之下抛出的异常也会变成 `PyRaise`，其 `value()` 是
  `org.python.javaclass.PyJavaThrowable`，可取出原始 `Throwable`。
- 语法错误同样是 `PyRaise`，类型是 `SyntaxError`：

  ```java
  try { interp.exec("1 +"); }
  catch (PyRaise e) { /* SyntaxError: invalid syntax (<string>, line 1) */ }
  ```

- 调用不存在的函数：

  ```java
  try { interp.invoke("nope"); }
  catch (PyRaise e) { /* NameError: name 'nope' is not defined */ }
  ```

## 5. 返回值类型映射（实测）

| Python 值 | `eval` 返回的 Java 类型 |
|---|---|
| `1 + 1` | `java.lang.Integer` |
| `[1, 2]` | `java.util.ArrayList` |
| `(1, 2)` | `java.util.ArrayList` |
| `{'a': 1}` | `java.util.LinkedHashMap` |
| `None` | `null` |
| `"text"` | `java.lang.String` |
| 函数 / 自定义实例 | 包装对象（需要时用 `getPyObject` 拿 `PyObject`） |

需要保留 Python 语义时用 `getPyObject`；需要普通 Java 值时用 `get`/`eval`。

## 6. 运行环境说明

- 解释器构造时安装**构建自带的**前端（默认原生前端），嵌入方不需要安装 CPython。
- 如果你有自己的编译器，可在构造后调用 `PyRuntime.setSourceCompiler(...)` 覆盖，契约与 D2 相同。
- 一个 `PythonInterpreter` 实例对应一个命名空间；需要隔离就 `new` 多个，不要共享。
- 本 API 不提供 `close()`/`shutdown()`：嵌入的解释器与 JVM 同生命周期。
- 嵌入模式下 `sys.argv` 为 `['jy3']`（没有真实脚本名），`sys.executable` 为 `jy3`。

## 7. 已知边界

- 只能导出**接口**，不能导出抽象类；接口方法必须全部由同名 Python 函数实现，缺失时调用抛
  `AttributeError`。
- 不能从 Java 侧继承 Python 类。
- Python 代码里的 `__del__` 不会在确定时点执行，不要用它做资源释放；请在 Java 侧显式调用
  Python 的关闭函数（例如 `interp.invoke("close")`）。
- 线程安全与 GIL 语义未承诺；跨线程使用同一实例前请在应用层加锁，或每个线程一个实例。
