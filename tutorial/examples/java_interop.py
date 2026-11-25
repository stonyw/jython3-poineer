"""Python 调用 Java：导入、重载、静态成员、集合协议、异常、SAM。

运行：
    jy3 java_interop.py
"""

from java.lang import Integer, Math, StringBuilder, Thread
from java.util import ArrayList, HashMap
import java.util as util

# 1) 导入形式
xs = ArrayList()
for i in range(3):
    xs.add(i * i)
print("list:", len(xs), xs[0], xs[-1], list(xs))

# 2) 映射协议：len/index/iterate/赋值
sizes = HashMap()
sizes["a"] = 1
print("map:", len(sizes), sizes["a"], sorted(sizes.keySet()))

# 3) 静态成员与重载选择
print("static:", Integer.parseInt("42"), Integer.MAX_VALUE, Math.max(3, 7))
print("same class:", util.ArrayList is ArrayList)

# 4) 同名方法按参数类型选重载
sb = StringBuilder("jy")
sb.append(3).append("-")
sb.append("ok")
print("builder:", sb.toString())

# 5) Java 异常以 Python 异常形式抛出（类名保持 Java 类型名）
try:
    Integer.parseInt("not-a-number")
except Exception as exc:
    print("java exception:", type(exc).__name__, exc)

# 6) SAM：函数式接口可直接传 lambda
box = []
worker = Thread(lambda: box.append("ran"))
worker.start()
worker.join()
print("sam:", box)

# 7) 子类化 Java 类暂不支持，会明确报 NotImplementedError
try:
    class MyList(ArrayList):
        pass
except NotImplementedError as exc:
    print("subclass:", exc)
