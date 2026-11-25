"""最小示例：确认 Jython 3 在 JVM 上启动。

运行：
    jy3 hello.py 参数1 参数2
"""

import sys

print("hello, jvm")
print("python", ".".join(map(str, sys.version_info[:3])))
print("implementation:", sys.implementation.name)
print("argv:", sys.argv)
