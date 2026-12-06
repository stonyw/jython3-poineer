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

    // --- running -------------------------------------------------------------------------

    private String run(String source) throws Exception {
        Result result = jy3(work, write(work, "m7-j3.py", source).toString());
        assertThat(result.err()).isEmpty();
        assertThat(result.exit()).as("exit code, stderr was: " + result.err()).isEqualTo(0);
        return result.out();
    }
}
