package org.python.jsr223;

import java.util.List;
import javax.script.ScriptEngine;
import javax.script.ScriptEngineFactory;
import org.python.core.PyRuntime;

/**
 * The JSR-223 entry point, discovered through {@code META-INF/services}.
 *
 * <p>The metadata mirrors Jython 2.7's factory with the Python 3 spelling of the output statement:
 * the same {@code python} and {@code jython} names are published, plus {@code jython3}, so a caller
 * that asks for either historical name finds this engine. Each call to {@link #getScriptEngine()}
 * makes a fresh interpreter rather than sharing one, which is the isolation a {@code ScriptEngine}
 * caller expects.
 */
public final class PythonScriptEngineFactory implements ScriptEngineFactory {

    @Override
    public String getEngineName() {
        return "jython3";
    }

    @Override
    public String getEngineVersion() {
        return PyRuntime.pythonVersion();
    }

    @Override
    public List<String> getExtensions() {
        return List.of("py");
    }

    @Override
    public List<String> getMimeTypes() {
        return List.of("text/python", "application/python", "text/x-python", "application/x-python");
    }

    @Override
    public List<String> getNames() {
        return List.of("jython3", "python", "jython");
    }

    @Override
    public String getLanguageName() {
        return "python";
    }

    @Override
    public String getLanguageVersion() {
        String version = PyRuntime.pythonVersion();
        int last = version.lastIndexOf('.');
        return last > 0 ? version.substring(0, last) : version;
    }

    @Override
    public Object getParameter(String key) {
        return switch (key) {
            case ScriptEngine.ENGINE -> getEngineName();
            case ScriptEngine.ENGINE_VERSION -> getEngineVersion();
            case ScriptEngine.NAME -> getEngineName();
            case ScriptEngine.LANGUAGE -> getLanguageName();
            case ScriptEngine.LANGUAGE_VERSION -> getLanguageVersion();
            // One interpreter is one namespace; sharing it across threads is the caller's job.
            default -> null;
        };
    }

    @Override
    public String getMethodCallSyntax(String object, String method, String... arguments) {
        return object + "." + method + "(" + String.join(", ", arguments) + ")";
    }

    @Override
    public String getOutputStatement(String toDisplay) {
        return "print(" + quoted(toDisplay) + ")";
    }

    @Override
    public String getProgram(String... statements) {
        return String.join("\n", statements) + "\n";
    }

    @Override
    public ScriptEngine getScriptEngine() {
        return new PythonScriptEngine(this);
    }

    /** A Python double-quoted string literal, which is what {@code getOutputStatement} prints. */
    private static String quoted(String text) {
        StringBuilder out = new StringBuilder(text.length() + 2).append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '"' -> out.append("\\\"");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\x%02x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.append('"').toString();
    }
}
