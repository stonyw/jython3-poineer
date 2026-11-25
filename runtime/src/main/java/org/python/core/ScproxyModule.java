package org.python.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code _scproxy}: the macOS SystemConfiguration proxy bridge.
 *
 * <p>{@code Modules/_scproxy.c} asks {@code SCDynamicStoreCopyProxies} for the live proxy dictionary
 * and answers two questions about it. The JVM has no SystemConfiguration binding and this runtime has
 * no JNI, but macOS ships {@code scutil}, whose {@code --proxy} mode prints the very dictionary the C
 * module reads. So the answer is read from there rather than invented: while no proxy is configured
 * this module answers exactly what the reference answers on the same machine, and when one is, the
 * same {@code *Enable}/{@code *Proxy}/{@code *Port} keys carry it.
 *
 * <p>Only the two shapes the C module publishes exist here. {@code _get_proxy_settings()} is
 * {@code None} when the dictionary cannot be read (the C code returns None when
 * {@code SCDynamicStoreCopyProxies} fails), otherwise a dict with {@code exclude_simple} and, when the
 * system has any, {@code exceptions}. {@code _get_proxies()} is always a dict, empty when nothing is
 * enabled, and each entry is spelled {@code http://host[:port]} exactly as {@code set_proxy} spells it.
 *
 * <p>The module is registered on macOS only, matching the reference, which builds this file only on
 * darwin.
 */
final class ScproxyModule {

    /** The five protocol prefixes {@code get_proxies} walks, with their SystemConfiguration stems. */
    private static final String[][] PROTOCOLS = {
        {"http", "HTTP"},
        {"https", "HTTPS"},
        {"ftp", "FTP"},
        {"gopher", "Gopher"},
        {"socks", "SOCKS"},
    };

    private ScproxyModule() {}

    static PyModule newModule() {
        PyModule module = new PyModule("_scproxy");
        module.set(
                "_get_proxy_settings",
                new PyNativeFunction("_get_proxy_settings", ScproxyModule::proxySettings));
        module.set("_get_proxies", new PyNativeFunction("_get_proxies", ScproxyModule::proxies));
        PyRuntime.markBuiltIn(module, "_scproxy");
        return module;
    }

    // --- the two calls ---------------------------------------------------------------------------

    private static PyObject proxySettings(PyObject[] args, String[] kwNames) {
        Arguments.none("_get_proxy_settings()", args, kwNames);
        Map<String, Object> proxies = readProxies();
        if (proxies == null) {
            return PyNone.INSTANCE;
        }
        PyDict settings = PyDict.empty();
        settings.setItem(
                PyStr.of("exclude_simple"), PyBool.of(enabled(proxies.get("ExcludeSimpleHostnames"))));
        Object exceptions = proxies.get("ExceptionsList");
        if (exceptions instanceof List<?> items) {
            PyObject[] values = new PyObject[items.size()];
            for (int i = 0; i < values.length; i++) {
                Object item = items.get(i);
                values[i] = item instanceof String text ? PyStr.of(text) : PyNone.INSTANCE;
            }
            settings.setItem(PyStr.of("exceptions"), PyTuple.of(values));
        }
        return settings;
    }

    private static PyObject proxies(PyObject[] args, String[] kwNames) {
        Arguments.none("_get_proxies()", args, kwNames);
        PyDict result = PyDict.empty();
        Map<String, Object> proxies = readProxies();
        if (proxies == null) {
            return result;
        }
        for (String[] protocol : PROTOCOLS) {
            String stem = protocol[1];
            if (!enabled(proxies.get(stem + "Enable"))) {
                continue;
            }
            Object host = proxies.get(stem + "Proxy");
            if (!(host instanceof String name)) {
                continue;
            }
            Object port = proxies.get(stem + "Port");
            String url = "http://" + name;
            if (port instanceof Long number) {
                url = url + ":" + number;
            }
            result.setItem(PyStr.of(protocol[0]), PyStr.of(url));
        }
        return result;
    }

    /** {@code cfnum_to_int32} on the key, and the "absent means 0" the C code applies to Enable. */
    private static boolean enabled(Object value) {
        return value instanceof Long number && number != 0;
    }

    // --- the dictionary --------------------------------------------------------------------------

    /**
     * The proxy dictionary, or {@code null} when {@code scutil} cannot be run or fails.
     *
     * <p>Both the C module and {@code scutil --proxy} read {@code SCDynamicStoreCopyProxies(NULL)}, so
     * the keys are the {@code kSCPropNetProxies*} constants without their prefix.
     */
    private static Map<String, Object> readProxies() {
        for (String binary : new String[] {"/usr/sbin/scutil", "/usr/bin/scutil"}) {
            if (!Files.isExecutable(Path.of(binary))) {
                continue;
            }
            try {
                Process process = new ProcessBuilder(binary, "--proxy").start();
                String output =
                        new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                if (process.waitFor() != 0) {
                    return null;
                }
                Object parsed = parse(output);
                if (parsed instanceof Map<?, ?> values) {
                    return cast(values);
                }
                return null;
            } catch (IOException | InterruptedException unavailable) {
                if (unavailable instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                return null;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Map<?, ?> values) {
        return (Map<String, Object>) values;
    }

    /**
     * Parses the {@code CFShow} layout {@code scutil --proxy} prints: one entry per line, {@code key :
     * value}, with {@code <dictionary> {} / <array> {}} opening a nested container on the same line as
     * its key and a lone {@code }} closing it.
     *
     * <p>Numbers become {@code Long}, everything else stays the string it printed, and an array's
     * indices are ignored because the entries already arrive in order.
     */
    private static Object parse(String text) {
        Deque<Frame> stack = new ArrayDeque<>();
        Object root = null;
        for (String raw : text.split("\n")) {
            String line = raw.strip();
            if (line.isEmpty()) {
                continue;
            }
            if (line.equals("}")) {
                if (!stack.isEmpty()) {
                    stack.pop();
                }
                continue;
            }
            int split = line.indexOf(" : ");
            String key;
            String value;
            if (split < 0) {
                key = null;
                value = line;
            } else {
                key = line.substring(0, split).strip();
                value = line.substring(split + 3).strip();
            }
            boolean dictionary = value.equals("<dictionary> {");
            boolean array = value.equals("<array> {");
            Object made;
            if (dictionary) {
                made = new LinkedHashMap<String, Object>();
            } else if (array) {
                made = new ArrayList<Object>();
            } else {
                made = scalar(value);
            }
            if (stack.isEmpty()) {
                root = made;
                if (dictionary || array) {
                    stack.push(new Frame(made));
                }
                continue;
            }
            Frame frame = stack.peek();
            if (frame.dict != null) {
                if (key == null) {
                    continue;
                }
                if (array && frame.dict.containsKey(key)) {
                    // A repeated key replaces the value, as a CFDictionary would.
                    frame.dict.remove(key);
                }
                frame.dict.put(key, made);
            } else if (frame.array != null) {
                frame.array.add(made);
            }
            if (dictionary || array) {
                stack.push(new Frame(made));
            }
        }
        return root;
    }

    /** An integer printed by {@code CFShow} is a {@code CFNumber}; anything else is a string. */
    private static Object scalar(String value) {
        try {
            return Long.valueOf(value);
        } catch (NumberFormatException notANumber) {
            return value;
        }
    }

    /** One open {@code <dictionary>} or {@code <array>} while the text is being read. */
    private static final class Frame {
        final Map<String, Object> dict;
        final List<Object> array;

        @SuppressWarnings("unchecked")
        Frame(Object container) {
            if (container instanceof Map<?, ?> values) {
                dict = cast(values);
                array = null;
            } else {
                dict = null;
                array = (List<Object>) container;
            }
        }
    }
}
