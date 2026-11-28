# 嵌入与 Java 互操作

> §1 为 M2 里程碑行原文（2026-10-19 验收）；§2 起为 2026-11-17 只读核实结论。
> 本轮未改任何代码。

## 1. M2 里程碑行（原文）

| 阶段 | 目标 | 验收判据 | 量级 | 验收结果 |
|---|---|---|---|---|
| **M2** 双向互操作 → **MVP②③④** | py3 原生重写 `PyJavaType`/`ReflectedArgs`/`PyArray`/包扫描/`@Exposed`；重载、可变参数、装箱、泛型擦除、SAM 函数式接口、静态成员、bean 属性、`__tojava__`；Java→Python：`PythonInterpreter`、片段求值、`PyObject`→Java 接口代理、跨边界异常；JPMS/`--add-opens` 边界 | 四条 MVP 各有可运行 demo + `tests/java` 用例；`import java.util.*`、`from java.awt import Point`、Java 调 py 函数取回 `List` | 3–6 周 | ✅ **四条 MVP 全部达成并实测（2026-10-19）**。本格只留进度：demo 逐条（②③④）、实现要点、测试基线与偏差 ⓪–⑦ 已移到下面的 **§3.1 里程碑进度明细**，一行一条；④⑤ 由 M3 切片 2 的方法表与 MRO 作废、⑥ 由切片 1 的异常表作废、⑦ 由切片 9 的未捕获异常显示作废（都写在行内），⓪ 只是判据措辞，仍开着的偏差是 ①（数组的切片）、②（`@Exposed`）与 ③（`__tojava__` 的另一侧）。 |

## 2. Java → Python（2026-11-17 实测）

`PythonInterpreter` 的可用面：`exec(String)`、`eval(String)`、`eval(String, Class<T>)`、
`invoke(String, Object...)`、`get`、`getPyObject`、`set`、`export(Class<I>)`、`interp()`（共享
`__main__`）。探针结果：`sqrt=4.0`、`double=42`、`run from java`、异常转为
`PyRaise ZeroDivisionError: division by zero`。`export` 返回 namespace 动态代理。
实现见 `embedding/src/main/java/org/python/util/PythonInterpreter.java`。

## 3. Python → Java（2026-11-17 实测）

- `import java.util` 可用；`from java.util import ArrayList` 可用。
- `import java.util.ArrayList`（含 `as`）失败：`ModuleNotFoundError: No module named 'java.util.ArrayList'`。
- 实例化、重载选择、静态成员可用。
- `class C(JavaClass)` 继承与 `class C(JavaInterface)` 实现均报 `NotImplementedError`。
- SAM 代理可用（`Thread(lambda: ...)`）。
- 第三方 jar 必须进 JVM classpath；`jy3` 没有 `-cp`。
- 注解面已由 M6-j 落地 `@ExposedType`/`@ExposedMethod`/`@ExposedGet`/`@ExposedSet`（声明面见 §4），
  M6-k 补上字段上的 `@ExposedGet`/`@ExposedSet` 与 `@ExposedDelete`；
- 泛型推断完全没做。

## 4. 类型边界（2026-11-17 核实）

Java→Python：`null→None`、`String/Character→str`、`Boolean→bool`、`Float/Double→float`、
`Integer/Short/Byte/Long/BigInteger→int`、`Class→PyJavaType`、`byte[]→bytes`、其余→
`PyJavaObject`；Java 集合/数组进入 Python **保持包装**（不拷贝）。

Python→Java：`None→null`、`PyJavaObject` 解包、`bool→truth`、`char` 长度 1、数值按目标窄化、
`list/tuple→数组或 List`（拷贝）、`dict→LinkedHashMap`（拷贝）、接口 + callable→proxy；
`javaOf` 按 31/63 位选 `Integer`/`Long`/`BigInteger`。M6-j 起，`PyInstance` 类声明的
`__tojava__(cls)` 在普通规则全部拒绝后参与转换：钩子收到目标类的 `PyJavaType`，返回值再走
本表；M6-l 起引用参数与**原始参数**都可到达，返回值自己也声明钩子时会继续被追问（`HOOK_STEPS=4`
上限，返回自身立即停止）。原始目标在代价里记 `HOOK_PRIMITIVE`，最近候选转换失败时按代价重试其余
候选，因此一个返回 `int` 的钩子先遇到 `f(str)` 也不会误报。数组的 `a[i:j]` 复制出同组件类型的新数组。

缺口（具名）：`bytes→byte[]` 缺失；`set` 双向都没有一等映射；`tuple→ArrayList` 丢类型；
Java `Long→Python int→Object` 回 Java 变 `Integer`；Java `Float` 提升为 `double`；
`Character→str` 单向；`PyBytes`/`PySet` 没有 `canonical` 分支。

## 5. 与里程碑的关系

- M2 的四条 MVP 已达成；残差 ①数组切片 ②`@Exposed` ③`__tojava__` 另一侧已由 M6-j～M6-l
  收口（2026-11-28）：数组读切片复制同组件类型新数组、写切片按 Java 定长拒绝；`@ExposedType`
  声明面取代反射面，支持方法改名、显式 get/set/delete、`@ExposedNew` 构造与
  `@ExposedClassMethod`（`PyType` 首参）；Python 实例的 `__tojava__` 在普通转换规则拒绝后满足
  引用与原始参数，并可有界链式。见
  [hard-walls-and-deviations.md](hard-walls-and-deviations.md) §3.17。
- 「嵌入层无法注入编译器」与「CLI 无离线/classpath 入口」不是 M2 的遗留，而是
  [native-frontend.md](native-frontend.md) §2 的第 3、4 条拦路问题，落在 **M5.3**。
- 类型边界里的缺口不阻塞 M5/M6；按需单独立项，不在本轮范围。
