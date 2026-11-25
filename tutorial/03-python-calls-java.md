# 03 · Python 调用 Java

Jython 3 的 Java 互操作由 `javainterop` 模块实现：`import java.*` 会把 JDK 类暴露成可实例化、
可调用、可继承自 Python 对象的类（方法名保持 Java 原名）。

本文所有示例来自 [examples/java_interop.py](examples/java_interop.py)，实测输出见文末。

## 1. 导入形式

```python
from java.lang import Integer, Math, StringBuilder, Thread
from java.util import ArrayList, HashMap, Map
from java.util import *          # 通配导入该类所在包的全部公开类
import java.util                 # 绑定包名 java，访问 java.util.ArrayList
import java.util as util         # 只绑定 util；此时 java 这个名字不存在（与 CPython 一致）
```

- 嵌套类按属性访问：`from java.util import Map` 之后 `Map.Entry` 可用。
- 拿到的类对象可用于 `isinstance`？**不**：Java `String` 会映射成 Python `str`（见 §5），
  对普通类可以 `isinstance(obj, TheClass)`（该类已导入时）。
- 未导入的包不会自动出现在 `sys.modules`。

## 2. 实例化与调用

```python
xs = ArrayList()
for i in range(3):
    xs.add(i * i)
print(len(xs), xs[0], xs[-1], list(xs))    # 3 0 4 [0, 1, 4]

sizes = HashMap()
sizes["a"] = 1
print(len(sizes), sizes["a"], sorted(sizes.keySet()))   # 1 1 ['a']
```

- 构造器按参数类型做**重载选择**；`ArrayList()`, `ArrayList(5)`, `ArrayList([1, 2])` 均可用，
  Python 列表会按需转换成 Java `Collection`。
- 重载选择同样适用于普通方法与静态方法：`Integer.parseInt("42")`、`Math.max(3, 7)`、
  `StringBuilder.append` 的多个重载都按实参类型挑选。
- 类型不匹配时抛 `TypeError` 并列出候选签名，例如
  `TypeError: no matching overloads of newInstance() available ...`。

## 3. 集合协议

Java 集合与 Python 内置协议打通：

| Python 写法 | 作用 |
|---|---|
| `len(x)` | `size()` |
| `x[i]` / `x[i] = v` | `get(i)` / `set(i, v)` |
| `for v in x` | `iterator()` |
| `v in x` | `contains(v)` |
| `list(x)` | 拷贝成 Python 列表 |
| `sorted(x.keySet())` | Java 视图先转成可迭代对象再排序 |

**限制**：切片不支持——`ArrayList([1,2,3])[0:2]` 抛
`TypeError: ArrayList indices must be integers or slices, not slice`。

## 4. 属性

- Java **bean 属性**可直接用属性名访问：`File("/tmp").name` 等价于 `getName()`，
  `File("/tmp").path` 等价于 `getPath()`；显式调用 `getName()` 当然也可以。
- 公有字段按属性访问。
- `Class` 对象上的 `getName()`、`getSimpleName()` 正常。

## 5. 类型映射

| Java | Python |
|---|---|
| `boolean` / `Boolean` | `bool` |
| `byte` `short` `int` `long` | `int`（超出 64 位时保留为 Java `long`） |
| `float` `double` | `float` |
| `char` | 单字符 `str` |
| `java.lang.String` | **`str`**（不是 Java 对象；`isinstance(s, String)` 为 `False`） |
| `null` | `None` |
| 数组 | 不是 Python `list`，但可 `len()`/索引/`list()` 遍历 |
| `Iterable` / `Collection` | 可迭代、`len`、`in` |
| `Map` | 支持 `[]`、赋值、`len`、迭代键 |

因此对 Java 字符串请用 Python 方式（`len(s)`、`s.upper()`），不要调 `s.length()`。

## 6. 创建 Java 数组

```python
from java.lang import Integer
from java.lang.reflect import Array

a = Array.newInstance(Integer.TYPE, 3)   # int[3]
Array.set(a, 0, 7)
print(Array.get(a, 0), list(a))          # 7 [7, 0, 0]
print(a.getClass().getName())            # [I
```

`Integer.TYPE` 这类 `Class` 常量可直接当 `newInstance` 的组件类型。`jarray` 模块**不存在**。

## 7. Java 异常

Java 抛出的异常以 Python 异常形式传播，`type(e).__name__` 保持 Java 类名：

```python
from java.lang import Integer
try:
    Integer.parseInt("not-a-number")
except Exception as exc:
    print(type(exc).__name__, exc)
    # NumberFormatException For input string: "not-a-number"
```

可以 `except java.lang.NumberFormatException`（先 `import java.lang`）精确捕获；
也可以用 `except Exception` 捕获全部 Java 运行时异常。

## 8. SAM：函数式接口

只有一个抽象方法的接口可以直接传 lambda：

```python
from java.lang import Thread
box = []
t = Thread(lambda: box.append("ran"))
t.start(); t.join()
print(box)          # ['ran']
```

同理可用于 `Runnable`、`Comparator`、`Callable` 等。

## 9. 使用第三方 jar / 类目录

用 `-cp`（或 `--class-path`）追加类路径，可重复：

```bash
# 假设 /tmp/jarlib/lib.jar 里有 demo.Tool.hi(String)
jy3 -cp /tmp/jarlib/lib.jar -c "from demo import Tool; print(Tool.hi('jar'))"
```

预期输出：

```
hi jar
```

`-cp` 同时接受目录（`classes/`）与 jar；多次出现时按顺序追加。这条路径只影响 Java 类查找，
不会改动 Python 的 `sys.path`；要加载 jar 里的 Python 代码请把 jar 加入 `sys.path`（zipimport）。

## 10. 完整示例与实测输出

```bash
jy3 tutorial/examples/java_interop.py
```

```
list: 3 0 4 [0, 1, 4]
map: 1 1 ['a']
static: 42 2147483647 7
same class: True
builder: jy3-ok
java exception: NumberFormatException For input string: "not-a-number"
sam: ['ran']
subclass: subclassing 'ArrayList' is not implemented
```

## 11. 边界

- **不能继承 Java 类**：`class MyList(ArrayList)` 抛
  `NotImplementedError: subclassing 'ArrayList' is not implemented`。
  需要定制行为时用组合（把 Java 对象作为字段）或 Java 侧实现接口后由 Python 调用。
- Java 的泛型在运行时擦除，Python 侧看不到类型参数。
- 注解、`synchronized`、`volatile` 等修饰符对 Python 不可见。
- 调用 Java 的受检异常不需要声明，直接按 Python 异常处理。
- 访问非 public 成员会得到 `AttributeError` 或 Java 的 `IllegalAccessError`，取决于 JVM 模块边界。
