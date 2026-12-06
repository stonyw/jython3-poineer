package org.python.jsr223;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import javax.script.Bindings;
import javax.script.ScriptContext;
import javax.script.ScriptEngine;
import javax.script.ScriptEngineFactory;
import javax.script.ScriptEngineManager;
import javax.script.ScriptException;
import org.junit.jupiter.api.Test;

/** JSR-223 discovery, evaluation and bindings over {@link org.python.util.PythonInterpreter}. */
class PythonScriptEngineTest {

    @Test
    void theServiceLoaderFindsTheFactoryAndRunsPython() throws Exception {
        ScriptEngine engine = new ScriptEngineManager().getEngineByName("jython3");

        assertThat(engine).isInstanceOf(PythonScriptEngine.class);
        assertThat(engine.eval("6 * 7")).isEqualTo(42);
    }

    @Test
    void theFactoryMetadataNamesPythonAndTheEngine() {
        ScriptEngineFactory factory = new PythonScriptEngineFactory();

        assertThat(factory.getEngineName()).isEqualTo("jython3");
        assertThat(factory.getEngineVersion()).isEqualTo("3.14.0");
        assertThat(factory.getLanguageName()).isEqualTo("python");
        assertThat(factory.getLanguageVersion()).isEqualTo("3.14");
        assertThat(factory.getNames()).containsExactly("jython3", "python", "jython");
        assertThat(factory.getExtensions()).containsExactly("py");
        assertThat(factory.getMimeTypes())
                .containsExactly(
                        "text/python", "application/python", "text/x-python", "application/x-python");
        assertThat(factory.getParameter(ScriptEngine.ENGINE)).isEqualTo("jython3");
        assertThat(factory.getParameter(ScriptEngine.LANGUAGE)).isEqualTo("python");
        assertThat(factory.getParameter(ScriptEngine.LANGUAGE_VERSION)).isEqualTo("3.14");
        assertThat(factory.getParameter("THREADING")).isNull();
        assertThat(factory.getMethodCallSyntax("panel", "onOpen", "\"title\""))
                .isEqualTo("panel.onOpen(\"title\")");
        assertThat(factory.getOutputStatement("a\"b")).isEqualTo("print(\"a\\\"b\")");
        assertThat(factory.getProgram("a = 1", "b = 2")).isEqualTo("a = 1\nb = 2\n");
    }

    @Test
    void bindingsCrossInBeforeAndOutAfterEachScript() throws Exception {
        ScriptEngine engine = new PythonScriptEngineFactory().getScriptEngine();
        engine.put("x", 40);

        assertThat(engine.eval("x + 2")).isEqualTo(42);

        assertThat(engine.eval("y = x * 2")).isNull();
        assertThat(engine.get("y")).isEqualTo(80);
        assertThat(engine.getBindings(ScriptContext.ENGINE_SCOPE)).containsEntry("y", 80);

        assertThat(engine.eval("nothing = None")).isNull();
        assertThat(engine.get("nothing")).isNull();
        assertThat(engine.getBindings(ScriptContext.ENGINE_SCOPE)).doesNotContainKey("nothing");
    }

    @Test
    void anExplicitBindingSetIsBothReadAndFilled() throws Exception {
        ScriptEngine engine = new PythonScriptEngineFactory().getScriptEngine();
        Bindings bindings = engine.createBindings();
        bindings.put("x", 5);

        assertThat(engine.eval("x * 3", bindings)).isEqualTo(15);

        engine.eval("z = x + 1", bindings);
        assertThat(bindings).containsEntry("z", 6);
    }

    @Test
    void aPythonFailureIsTheCheckedScriptException() {
        ScriptEngine engine = new PythonScriptEngineFactory().getScriptEngine();

        assertThatThrownBy(() -> engine.eval("1 / 0"))
                .isInstanceOf(ScriptException.class)
                .hasMessageContaining("ZeroDivisionError");

        assertThatThrownBy(() -> engine.eval("def broken(:"))
                .isInstanceOf(ScriptException.class)
                .hasMessageContaining("SyntaxError");
    }
}
