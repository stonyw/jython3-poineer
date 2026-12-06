package org.python.interop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.python.util.Jy3Process.jy3;
import static org.python.util.Jy3Process.write;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.python.util.Jy3Process.Result;

/**
 * Python classes that extend Java classes.
 *
 * <p>The first slice covers the skeleton: a subclass is generated at run time, its constructor bridges
 * to one the Java class declares, and the Python value and the Java object are one identity. Method
 * overriding is measured by its own slice.
 */
class JavaInheritanceTest {

    @TempDir
    Path work;

    @Test
    void aPythonClassExtendsAJavaClassAndKeepsItsJavaIdentity() throws Exception {
        String out = run("""
                import java.awt

                class P(java.awt.Point):
                    pass

                p = P(3, 4)
                print(p.x, p.y, p.getX(), p.getY())
                print(isinstance(p, java.awt.Point), type(p).__name__)

                p.x = 10
                print(p.x, p.getX())
                print(p.distance(0, 0))
                """);

        assertThat(out).isEqualTo("""
                3 4 3.0 4.0
                True P
                10 10.0
                10.770329614269007
                """);
    }

    @Test
    void aPythonInitialiserRunsAndSuperReachesTheJavaConstructor() throws Exception {
        String out = run("""
                import java.awt

                class Tagged(java.awt.Point):
                    def __init__(self, x, y):
                        super().__init__(x, y)
                        self.tag = "tagged"

                t = Tagged(7, 8)
                print(t.x, t.y, t.tag)
                print(t.getX() + t.getY())
                """);

        assertThat(out).isEqualTo("""
                7 8 tagged
                15.0
                """);
    }

    @Test
    void aPythonOverrideIsWhatJavaVirtualDispatchReaches() throws Exception {
        String out = run("""
                import java.util

                class Traced(java.util.ArrayList):
                    def size(self):
                        return 42

                    def get(self, index):
                        return "py:" + str(index)

                t = Traced()
                t.add("a")
                t.add("b")
                print(t.size(), t.get(1))
                print(java.util.ArrayList.size(t), java.util.ArrayList.get(t, 1))
                """);

        assertThat(out).isEqualTo("""
                42 py:1
                42 py:1
                """);
    }

    @Test
    void eachSignatureOfAnOverloadIsGenerated() throws Exception {
        String out = run("""
                from org.python.interop.fixtures import Widget

                class Labelled(Widget):
                    def label(self, value):
                        return type(value).__name__ + ":" + str(value)

                w = Labelled("steel", 2)
                print(Widget.label(w, 3))
                print(Widget.label(w, "x"))
                print(w.area())
                """);

        assertThat(out).isEqualTo("""
                int:3
                str:x
                4
                """);
    }

    @Test
    void anInterfaceOnlyClassIsAJavaProxy() throws Exception {
        String out = run("""
                import java.lang

                class Hello(java.lang.Runnable):
                    def __init__(self):
                        self.seen = []

                    def run(self):
                        self.seen.append("ran")

                h = Hello()
                java.lang.Thread(h).run()
                print(h.seen)
                print(isinstance(h, java.lang.Runnable))
                """);

        assertThat(out).isEqualTo("""
                ['ran']
                True
                """);
    }

    @Test
    void aSwingListenerWrittenInPythonReceivesEvents() throws Exception {
        String out = run("""
                import java.awt.event
                import javax.swing

                class Counting(java.awt.event.ActionListener):
                    def __init__(self):
                        self.count = 0

                    def actionPerformed(self, event):
                        self.count += 1

                button = javax.swing.JButton("go")
                listener = Counting()
                button.addActionListener(listener)
                button.doClick()
                button.doClick()
                print(listener.count)
                """);

        assertThat(out).isEqualTo("""
                2
                """);
    }

    @Test
    void anUnimplementedAbstractMethodFailsAtInstantiation() throws Exception {
        String out = run("""
                import java.io
                import java.lang

                class Missing(java.io.InputStream):
                    pass

                class AlsoMissing(java.lang.Runnable):
                    pass

                for kind in (Missing, AlsoMissing):
                    try:
                        kind()
                    except Exception as error:
                        print(type(error).__name__)
                """);

        assertThat(out).isEqualTo("""
                AbstractMethodError
                AbstractMethodError
                """);
    }

    @Test
    void objectContractMapsBothWaysAndIdentityIsShared() throws Exception {
        String out = run("""
                import java.awt
                import java.lang
                import java.util

                class P(java.awt.Point):
                    def __init__(self, x, y):
                        super().__init__(x, y)

                    def __str__(self):
                        return "P(%d,%d)" % (self.x, self.y)

                    def __eq__(self, other):
                        return isinstance(other, P) and self.x == other.x and self.y == other.y

                    def __hash__(self):
                        return self.x * 100 + self.y

                p = P(1, 2)
                q = P(1, 2)
                print(str(p))
                print(java.lang.String.valueOf(p))
                print(p == q, p == p)
                print(java.util.Objects.equals(p, q), java.util.Objects.hashCode(p))
                same = java.util.Objects.requireNonNull(p)
                print(same is p, type(same) is P)
                """);

        assertThat(out).isEqualTo("""
                P(1,2)
                P(1,2)
                True True
                True 102
                True True
                """);
    }

    @Test
    void aJavaConstructorSeesTheBaseMethodBeforePythonIsAttached() throws Exception {
        String out = run("""
                from org.python.interop.fixtures import Eager

                class PyEager(Eager):
                    def describe(self):
                        return "python"

                eager = PyEager()
                print(eager.seen(), eager.describe())

                try:
                    eager.id = 5
                except AttributeError:
                    print("final")

                try:
                    print(eager.secret)
                except AttributeError:
                    print("private")
                """);

        assertThat(out).isEqualTo("""
                java python
                final
                private
                """);
    }

    @Test
    void aPythonExceptionCrossesJavaAndKeepsItsType() throws Exception {
        String out = run("""
                from org.python.interop.fixtures import Widget

                class Boom(Widget):
                    def area(self):
                        raise ValueError("boom")

                boom = Boom("x", 1)
                try:
                    Widget.area(boom)
                except ValueError as error:
                    print(type(error).__name__, str(error))
                """);

        assertThat(out).isEqualTo("""
                ValueError boom
                """);
    }

    @Test
    void superCallsTheJavaBodyRatherThanThePythonOverride() throws Exception {
        String out = run("""
                import java.util
                from org.python.interop.fixtures import Widget

                class Deeper(Widget):
                    def label(self, value):
                        return "py+" + super().label(value)

                d = Deeper("x", 2)
                print(d.label(3))
                print(d.label("y"))
                print(Widget.label(d, 4))
                print(d.area())

                class Counted(java.util.ArrayList):
                    def size(self):
                        return super().size() + 100

                c = Counted()
                c.add("a")
                c.add("b")
                print(c.size(), java.util.ArrayList.size(c))
                """);

        assertThat(out).isEqualTo("""
                py+int:3
                py+str:y
                py+int:4
                4
                102 102
                """);
    }

    @Test
    void superMapsTheObjectContractNamesBackToJava() throws Exception {
        String out = run("""
                from org.python.interop.fixtures import Widget

                class Marked(Widget):
                    def __init__(self, name, size):
                        super().__init__(name, size)

                    def __str__(self):
                        return "M<" + super().__str__() + ">"

                m = Marked("steel", 2)
                print(str(m))
                """);

        assertThat(out).isEqualTo("""
                M<Widget[steel,2]>
                """);
    }

    @Test
    void aPackagePrivateJavaClassIsExtendableFromItsOwnPackage() throws Exception {
        String out = run("""
                from org.python.interop.fixtures import Widget

                class HiddenLike(Widget.hiddenClass()):
                    def __init__(self, value):
                        super().__init__(value)

                    def flavor(self):
                        return super().flavor() + "+py"

                h = HiddenLike(5)
                print(Widget.valueOfHidden(h))
                print(Widget.describeHidden(h))
                """);

        assertThat(out).isEqualTo("""
                5
                hidden:java+py
                """);
    }

    @Test
    void aPackagePrivateClassElsewhereIsStillRefused() throws Exception {
        String out = run("""
                import java.util

                try:
                    class Blocked(
                            java.util.Collections.unmodifiableList(
                                    java.util.ArrayList()).getClass()):
                        pass
                    print("allowed")
                except NotImplementedError:
                    print("refused")
                """);

        assertThat(out).isEqualTo("""
                refused
                """);
    }

    // --- running -------------------------------------------------------------------------

    private String run(String source) throws Exception {
        Result result = jy3(work, write(work, "m7-j3.py", source).toString());
        assertThat(result.err()).isEmpty();
        assertThat(result.exit()).as("exit code, stderr was: " + result.err()).isEqualTo(0);
        return result.out();
    }
}
