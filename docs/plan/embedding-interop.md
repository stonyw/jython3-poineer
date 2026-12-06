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

## 6. M7：Python 类继承 Java 类 / 实现 Java 接口（2026-12-06 立项）

调研已实测确认的事实（直接采用，不再重新调研）：

- `javainterop` 已支持包导入、类型包装、构造与方法重载、字段、异常映射、数组互操作、
  第三方 jar 与 SAM lambda。
- 缺口在 `runtime/src/main/java/org/python/core/Classes.java` 的
  `canDeriveFrom()` 白名单（约 304–315 行）：它只列 `PyClass`、`object`、`type`、内建容器与
  少数可派生内建，没有 `PyJavaType`，所以 `class X(java.awt.Point)`（先 `import java.awt`）
  报 `NotImplementedError: subclassing 'Point' is not implemented`。
- Python 侧集合/代理面还有两个小缺口：`dict(java.util.HashMap)` 目前把 Map 当成键序列而
  `ValueError: dictionary update sequence element #0 has length 1; 2 is required`；
  `ArrayList()[1:4]` 目前报 `TypeError: ArrayList indices must be integers or slices, not slice`。
  `jarray` 模块不存在（`ModuleNotFoundError`）。
- 泛型在运行期擦除，Python 类继承 Java 类后也无法获得 Java 泛型参数，故不做泛型推断。

### 6.1 切片

| 切片 | 优先级 | 目标 | 验收判据 |
|---|---|---|---|
| J1 | 低 | `dict(java.util.Map)` 走映射协议；`ArrayList` 等 Java List 支持切片（对齐现有数组互操作语义）；补 `jarray` 兼容模块 | `dict(Map)` 与 Java Map 同键值；`ArrayList()[1:4]`／`[::-1]` 返回同序复制且不改原表，写切片按既有数组语义拒绝；`from jarray import array, zeros` 可按类型码或 Java 类造数组 |
| J2 | 中 | `JavaInterop.proxy` 从"仅接受 callable"扩展到"任意 PyInstance / 类字典"，支持多方法接口实现 | Python 实例或方法字典满足多方法 Java 接口；缺方法仍在调用点报 `AbstractMethodError`；SAM lambda 不回归 |
| J3 | 高 | Python 类继承 Java 类：运行期生成子类字节码并接到 Java 虚分派 | 先做可行性骨架（J3-1），其他子片见 §6.3 |
| J4 | 低中 | 基于 `PythonInterpreter` 实现 JSR-223 `ScriptEngineFactory` | `ScriptEngineManager` 可发现；`eval`／`put`／`get`／`createBindings` 与 Python 命名空间互通；工厂元数据自洽 |
| J5 | 不做 | 泛型推断 | 运行期擦除，收益不抵成本 |

**进度（2026-12-06）**：J1 已完成。`PyJavaObject` 为 `Map` 补 `keys()` 映射协议成员，
`List` 的切片读出复制为 `ArrayList`、写切片按数组语义拒绝；`jarray` 作为
`javainterop` 的模块 finder 注册，提供 `array`／`zeros`／`array_class`，类型参数接受
Jython 类型码或 Java 类。对应测试在 `JavaFromPythonTest`：`aJavaMapIsReadAsAPythonMapping`、
`aJavaListIsSlicedLikeAJavaArray`、`jarrayCreatesJavaArraysByTypeCodeOrJavaClass`。

J2 也已完成。转换表在 `PyObject` 规范类型上把接口候选放宽为“可调用值，或至少提供一个
抽象方法名的 `PyInstance`／`PyDict`”，`PyDict` 同时仍可按参数选择被当作 `Map`；代理分派按方法名
查实例属性或字典键，缺失的抽象方法报 `AbstractMethodError`，接口默认方法通过
`InvocationHandler.invokeDefault` 走 Java 自己的实现。对应测试：
`aPythonNamespaceImplementsAMultiMethodInterface`。

J4 也已完成。`embedding` 新增 `org.python.jsr223.PythonScriptEngineFactory`／
`PythonScriptEngine`，通过 `META-INF/services/javax.script.ScriptEngineFactory` 被
`ScriptEngineManager` 发现；每个引擎持有自己的 `PythonInterpreter`，`eval` 前把引擎作用域
bindings 拷入命名空间、执行后把普通名字拷回，表达式走 `eval`、只能按语句解析的源走 `exec`
并返回 `null`；Python 异常转换为受检的 `ScriptException`。对应测试：
`PythonScriptEngineTest`。

### 6.2 与现有实现的关系

- J1 的 Map 映射协议与 List 切片都在 `PyJavaObject` 的容器协议里落地，不改变
  `PyObject` 的通用槽；`jarray` 作为 `javainterop` 提供的兼容模块注册，不放进 `Lib/`。
- J2 只放宽转换表与代理分派，`PyJavaType` 本身仍是 Java 类的 Python 视图，不做子类生成。
- J3 才是真正的 `PyJavaType` 派生：`Classes.canDeriveFrom()` 通过 runtime 侧的
  `PyForeignType` 扩展点承认 Java 类型，`Classes.allocate` 再把值的创建交给它；
  `javainterop` 用 `MethodHandles.Lookup#defineClass` 定义生成的子类，不引入新依赖。
  本轮只做到 J3-1（构造器桥接与身份包装），方法覆盖等方法面由后续子片补齐。

### 6.3 J3 子片

| 子片 | 目标 | 状态 |
|---|---|---|
| J3-1 | 可行性骨架：运行期生成 Java 子类、构造器桥接、Python 侧拿到可用的 `this` 包装 | ✅ 完成（2026-12-07） |
| J3-2 | 方法覆盖与虚分派：按 Java 方法签名生成 override，方法体回调到 Python；重载按参数匹配选签名 | ✅ 完成（2026-12-07） |
| J3-3 | 抽象类与接口：未实现抽象方法在实例化时报 `AbstractMethodError`；与 `JavaInterop.proxy` 复用 | ✅ 完成（2026-12-07） |
| J3-4 | 对象身份与 Object 契约：`toString`／`equals`／`hashCode` 双向映射，Java `this` 与 Python 包装同一身份 | ✅ 完成（2026-12-07） |
| J3-5 | 边角：字段访问控制、异常跨界、构造期虚调用 | ✅ 完成（2026-12-07） |
| J3-6 | 方法级 `super()`：`super().method(args)` 直达 Java 基类非虚实现，不被生成 override 绕回 | ✅ 完成（2026-12-07） |
| J3-7 | 包级私有 Java 类与成员：同包时可继承/构造/覆盖/`super()`，越界保持原拒绝 | ✅ 完成（2026-12-07） |

J3-1 的落地方式：`runtime` 新增 `PyForeignType`（`allowsPythonSubclass`／`concreteForSubclass`／`allocateSubclass`），`PyJavaType` 改为继承它；`Classes.bestBase`
把 Java 类视为自带存储的唯一基类、接口不占 layout；`PyClass` 的 `__init__` 在 Java 构造器
已消费参数后不再回落到 `object.__init__`。`javainterop` 新增 `JavaSubclass`，手写
class 文件（major 49，无 StackMapTable）生成继承目标类的子类，构造器逐一桥接；子类带
`PythonProxy` 字段，构造完成后绑定 `PyJavaInstance`（`PyInstance` 子类，Java 字段/方法经
`inherited` 读取，Python 属性落实例字典）。`super().__init__(...)` 经 `PySuper` 的
`PyForeignType.superAttribute` 钩子接受参数；Java 值回传 Python 时 `toPython` 通过
`PythonProxy` 返回同一个包装，保证身份。测试：`JavaInheritanceTest`
（`aPythonClassExtendsAJavaClassAndKeepsItsJavaIdentity`、
`aPythonInitialiserRunsAndSuperReachesTheJavaConstructor`）。

J3-2 的落地方式：`JavaSubclass` 对 Python 类声明过的每个方法名，遍历目标类的
`getMethods()`，按 Java 签名逐一生成 override（跳过 static/final/bridge/synthetic）。
方法体先读 `PythonProxy` 字段：构造期尚未绑定 Python 值时回落到 `super` 的实现；已绑定则
把参数装箱成 `Object[]`，经 `JavaSubclassSupport.invoke` 找到 Python 类字典里的方法并调用，
再把结果拆箱/强转回 Java 返回类型。Java 侧的重载在进入 override 前按描述符选定，因此同名
的 `label(int)` 与 `label(String)` 各生成一个方法；Python 侧按 Java 选择后的实参接收。
`JavaMethods.receiverFor` 与 `JavaConvert` 接受 `PyJavaInstance`，使
`ArrayList.size(t)` 这类显式 unbound 调用也走同一条虚分派。测试：
`aPythonOverrideIsWhatJavaVirtualDispatchReaches`、`eachSignatureOfAnOverloadIsGenerated`。

J3-3 的落地方式：`PyJavaType.allowsPythonSubclass` 放开 abstract 类与接口。接口-only 的 Python
类不再生成字节码，而是复用 `JavaInterop.proxy` 的 `Proxy` 路线：新增
`JavaInterop.proxyInterfaces`，代理同时实现 `PythonProxy`，因此 Java 回传时仍得到同一个包装；
默认方法仍由 `InvocationHandler.invokeDefault` 执行。抽象类仍走生成子类，接口列表写进 class
文件的 `interfaces`；`JavaSubclass.requireAbstractMethods` 在实例化前检查抽象方法名是否被
Python 类声明，缺一个就以 `AbstractMethodError`（经 `PyJavaException` 包装）拒绝实例化。
抽象方法没有 `super` 实现，生成的方法在 Python 值未绑定时抛 `AbstractMethodError`。测试：
`anInterfaceOnlyClassIsAJavaProxy`、`aSwingListenerWrittenInPythonReceivesEvents`、
`anUnimplementedAbstractMethodFailsAtInstantiation`。

J3-4 的落地方式：生成 override 时把 Python 的特殊方法名映射回 Object 契约 ——
`__str__`→`toString()`、`__eq__`→`equals(Object)`、`__hash__`→`hashCode()`；显式写了 Java
名字时仍按字面名字优先。`JavaSubclassSupport.invoke` 收到的是映射后的 Python 名，参数和
返回值照常转换。身份由 `PythonProxy` 保证：`JavaConvert.toPython` 见到代理直接返回已绑定的
`PyJavaInstance`，因此 `Objects.requireNonNull(p) is p` 为真；`equals` 的 Java 实参经同一
路径回到 Python 包装，`__eq__` 看到的是自己人。测试：
`objectContractMapsBothWaysAndIdentityIsShared`。

J3-5 的落地方式：字段访问沿用 Java 反射的可见性 —— 公共字段可读写，`final` 字段写入由
`PyJavaObject.writeMember` 转成 `AttributeError`，私有字段不暴露、同名赋值落回 Python
实例字典。异常跨界保持身份：Python 方法抛出的 `PyRaise` 穿过 Java 虚调用后，由
`Overloads`/`JavaInterop.causedBy` 原样返回，`except ValueError` 仍能抓到。构造期虚调用
在生成的方法体里显式处理：`PythonProxy` 字段尚未绑定时回落到 `super` 的 Java 实现（抽象
方法则抛 `AbstractMethodError`），因此 Java 构造器调用被覆盖的方法不会看到半初始化的
Python 值。测试：`aJavaConstructorSeesTheBaseMethodBeforePythonIsAttached`、
`aPythonExceptionCrossesJavaAndKeepsItsType`。

J3-6 的落地方式：虚调用会把 `super().method()` 直接送回 Python override，所以生成类为每个
被覆盖的 Java 签名额外生成一个唯一命名的 `jy3$super$N` 桥方法，桥体以 `invokespecial`
调用声明类的原实现。桥方法按 Python 名（含 Object 契约映射）与 Java 名登记，`super` 的
foreign 钩子返回一个绑定可调用对象，调用时经 `Overloads` 按参数选择桥并以 Java 对象为
receiver 反射执行。这样 `super().label(3)`、`super().size()`、`super().__str__()` 都命中
Java 基类实现，而 `java.util.ArrayList.size(t)` 这类 Java 侧虚调用仍然回到 Python override。
测试：`superCallsTheJavaBodyRatherThanThePythonOverride`、
`superMapsTheObjectContractNamesBackToJava`。

J3-7 的落地方式：包级私有类只能从自己的包里被命名，所以生成类在
`MethodHandles.privateLookupIn(base, lookup())` 成功时定义到基类所在包
（`<basePackage>.PySubclass$N`），失败时回到 `org.python.javaclass` 并保持原有拒绝（如
`java.util` 的包级私有实现类仍是 `NotImplementedError`）。同包时构造器桥接纳入包级私有
构造器，可覆盖方法纳入包级私有方法，`super()` 桥与构造期回落的 `invokespecial` 也允许
包级私有声明类；private 类因生成代码无法命名而始终拒绝。测试夹具 `Widget.Hidden` 由
`Widget.hiddenClass()` 暴露，测试 `aPackagePrivateJavaClassIsExtendableFromItsOwnPackage`
与 `aPackagePrivateClassElsewhereIsStillRefused`。

至此 J3 达成“最小可用版”：可继承非抽象/抽象 Java 类与接口、覆盖方法并接收 Java 虚调用、
使用方法级 `super()`、继承同包包级私有类、Swing 监听器可用；更远的语义边界（如多重 Java
类继承、泛型桥接细节）不在本轮范围。


