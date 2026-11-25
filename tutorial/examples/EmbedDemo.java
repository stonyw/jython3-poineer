import org.python.util.PythonInterpreter;
import org.python.core.PyRaise;

/**
 * 在 Java 里嵌入 Jython 3 解释器的最小示例。
 *
 * 编译与运行（先执行 ./gradlew :embedding:installDist）：
 *   CP=embedding/build/install/jy3/lib
 *   javac -cp "$CP/*" -d /tmp/jy3embed tutorial/examples/EmbedDemo.java
 *   java -cp "/tmp/jy3embed:$CP/*" EmbedDemo
 */
public class EmbedDemo {

    /** 由 Python 侧实现、Java 侧调用的接口。 */
    public interface Greeter {
        String greet(String name);
    }

    public static void main(String[] args) {
        PythonInterpreter interp = new PythonInterpreter();

        // 1) 执行一段 Python 源码（定义函数与变量）
        interp.exec("""
                def add(a, b):
                    return a + b

                names = ['ada', 'grace']
                """);

        // 2) 调用 Python 函数，Java 值自动转换
        Object sum = interp.invoke("add", 2, 3);
        System.out.println("add(2, 3) = " + sum);

        // 3) 求值表达式
        System.out.println("sum(range(10)) = " + interp.eval("sum(range(10))"));

        // 4) 读取 Python 变量；PyObject 可以直接打印
        System.out.println("names = " + interp.get("names"));

        // 5) 从 Java 注入变量，再在 Python 里使用
        interp.set("scale", 3);
        System.out.println("add(scale, 4) = " + interp.eval("add(scale, 4)"));

        // 6) Python 异常映射为 PyRaise
        try {
            interp.exec("1 / 0");
        } catch (PyRaise e) {
            System.out.println("raised = " + e.value().exceptionType().name()
                    + ": " + e.value().str());
        }

        // 7) 把 Python 函数导出成 Java 接口实现（方法名按接口定义查找同名 Python 函数）
        interp.exec("""
                def greet(name):
                    return 'hello, ' + name
                """);
        Greeter greeter = interp.export(Greeter.class);
        System.out.println("exported = " + greeter.greet("jvm"));
    }
}
