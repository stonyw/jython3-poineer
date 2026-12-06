package org.python.jsr223;

import java.io.IOException;
import java.io.Reader;
import java.util.Map;
import javax.script.AbstractScriptEngine;
import javax.script.Bindings;
import javax.script.ScriptContext;
import javax.script.ScriptEngineFactory;
import javax.script.ScriptException;
import javax.script.SimpleBindings;
import org.python.core.ExceptionTypes;
import org.python.core.PyObject;
import org.python.core.PyRaise;
import org.python.core.PyStr;
import org.python.core.Slots;
import org.python.javaclass.JavaConvert;
import org.python.util.PythonInterpreter;

/**
 * JSR-223's {@code ScriptEngine} over {@link PythonInterpreter}.
 *
 * <p>Each engine owns one interpreter, so its Python namespace is its engine-scope bindings. Every
 * {@code eval} copies those bindings in before running and copies the namespace back out after, which
 * is what makes {@code put} visible to the script and a name the script created visible to {@code get}.
 *
 * <p>A source is first tried as an expression, because JSR-223 callers expect the value of a script
 * with one expression. A source Python can only parse as statements — an assignment, an import, a
 * {@code for} loop — runs through {@link PythonInterpreter#exec} and answers {@code null}, the same
 * "no value" a Java {@code void} call has.
 */
final class PythonScriptEngine extends AbstractScriptEngine {

    private final PythonInterpreter interpreter = new PythonInterpreter();
    private final ScriptEngineFactory factory;

    PythonScriptEngine(ScriptEngineFactory factory) {
        this.factory = factory;
    }

    @Override
    public Object eval(String script, ScriptContext context) throws ScriptException {
        copyIn(context);
        try {
            Object value;
            try {
                value = interpreter.eval(script);
            } catch (PyRaise raised) {
                if (!raised.value().exceptionType().matches(ExceptionTypes.SYNTAX_ERROR)) {
                    throw raised;
                }
                interpreter.exec(script);
                value = null;
            }
            copyOut(context);
            return value;
        } catch (PyRaise raised) {
            throw scriptException(raised);
        }
    }

    @Override
    public ScriptEngineFactory getFactory() {
        return factory;
    }

    @Override
    public Object eval(Reader reader, ScriptContext context) throws ScriptException {
        StringBuilder source = new StringBuilder();
        char[] buffer = new char[4096];
        try {
            for (int read = reader.read(buffer); read != -1; read = reader.read(buffer)) {
                source.append(buffer, 0, read);
            }
        } catch (IOException failure) {
            throw new ScriptException(failure);
        }
        return eval(source.toString(), context);
    }

    @Override
    public Bindings createBindings() {
        return new SimpleBindings();
    }

    /** Engine-scope bindings are the interpreter's globals, copied in before a script runs. */
    private void copyIn(ScriptContext context) {
        Bindings bindings = context.getBindings(ScriptContext.ENGINE_SCOPE);
        if (bindings == null) {
            return;
        }
        for (Map.Entry<String, Object> entry : bindings.entrySet()) {
            interpreter.set(entry.getKey(), entry.getValue());
        }
    }

    /** And the other way after it, so a name the script created is readable through the bindings. */
    private void copyOut(ScriptContext context) {
        Bindings bindings = context.getBindings(ScriptContext.ENGINE_SCOPE);
        if (bindings == null) {
            return;
        }
        for (Map.Entry<PyObject, PyObject> entry
                : interpreter.namespace().dictionary().getItems().entrySet()) {
            String name = entry.getKey() instanceof PyStr text ? text.getValue() : null;
            if (name == null || name.startsWith("__")) {
                continue;
            }
            Object value = JavaConvert.toJava(entry.getValue());
            if (value == null) {
                // Bindings reject null values, and Python's None is the absence of a Java value.
                bindings.remove(name);
            } else {
                bindings.put(name, value);
            }
        }
    }

    /** A Python exception as the checked exception a JSR-223 caller sees. */
    private static ScriptException scriptException(PyRaise raised) {
        String message = raised.value().exceptionType().name();
        String detail = Slots.str(raised.value());
        if (!detail.isEmpty()) {
            message += ": " + detail;
        }
        ScriptException error = new ScriptException(message);
        error.initCause(raised);
        return error;
    }
}
