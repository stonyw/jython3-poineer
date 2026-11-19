package org.python.util;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Runs a program as its own process, which is how a user runs it.
 *
 * <p>In-process would be shorter and would miss the point: {@code print} has to reach the OS
 * descriptors through {@code sys.stdout}, and a stream that a test swapped in is not the stream a
 * milestone's acceptance script is measured against. The same reasoning is why the launcher's exit
 * code is read from the process rather than returned by a method.
 */
public final class Jy3Process {

    /** A script that stops answering is a bug to find, not a test to wait out. */
    private static final long TIMEOUT_SECONDS = 120;

    private Jy3Process() {
    }

    /** {@code jy3 <arguments>}, with the working directory the test's own. */
    public static Result jy3(Path work, String... arguments) throws Exception {
        return run(work, jy3Command(), List.of(arguments), null);
    }

    /** The launcher, in this same JVM's classpath, as a process rather than as a method call. */
    public static List<String> jy3Command() {
        return jy3Command(null);
    }

    /**
     * The same launcher with the native front end selected, which the tests' class path supplies.
     *
     * <p>The switch is the launcher's own: {@code -Djy3.compiler=native} is what a user of this build
     * would type too, so a test that passes it is measuring the product, not a test-only entry point.
     */
    public static List<String> jy3CommandNative() {
        return jy3Command("-Djy3.compiler=native");
    }

    private static List<String> jy3Command(String property) {
        String classpath = System.getProperty("java.class.path");
        if (classpath == null || classpath.isEmpty()) {
            throw new IllegalStateException(
                    "this test must run with the runtime classpath visible to java.class.path");
        }
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        // The installed launcher is what a user types, so a child that `sys.executable` names has to
        // be that same program. Gradle's test task points this property at build/install/jy3/bin/jy3.
        String launcher = System.getProperty("jy3.launcher", "");
        if (!launcher.isEmpty() && Files.isExecutable(Path.of(launcher))) {
            command.add("-Djy3.executable=" + launcher);
        }
        if (property != null) {
            command.add(property);
        }
        command.add("-cp");
        command.add(classpath);
        command.add("org.python.util.jy3");
        return List.copyOf(command);
    }

    public static Result run(
            Path work, List<String> command, List<String> arguments, String input) throws Exception {
        return run(work, command, arguments, input, null);
    }

    /**
     * The same, with variables the child sees set (or, for a null value, removed).
     *
     * <p>{@code -m} needs one: the module it names is found through a path, and the path is part of
     * what the reference and this runtime are compared on rather than something either invents.
     */
    public static Result run(
            Path work, List<String> command, List<String> arguments, String input,
            Map<String, String> environment) throws Exception {
        return runWithOctets(
                work,
                command,
                arguments,
                input == null ? null : input.getBytes(StandardCharsets.UTF_8),
                environment);
    }

    /**
     * The same, with the descriptor's contents given as octets rather than as text.
     *
     * <p>A Java {@code String} cannot hold a byte sequence that is not valid UTF-8, and the stream cases
     * ask what a pipe does with exactly that, so they hand over the octets themselves. A null means the
     * program's stdin is closed without a word, which is the same thing the text form does with null.
     */
    public static Result runWithOctets(
            Path work, List<String> command, List<String> arguments, byte[] input) throws Exception {
        return runWithOctets(work, command, arguments, input, null);
    }

    public static Result runWithOctets(
            Path work, List<String> command, List<String> arguments, byte[] input,
            Map<String, String> environment) throws Exception {
        List<String> line = new ArrayList<>(command);
        line.addAll(arguments);
        ProcessBuilder builder =
                new ProcessBuilder(line).directory(work.toFile()).redirectErrorStream(false);
        if (environment != null) {
            for (Map.Entry<String, String> variable : environment.entrySet()) {
                if (variable.getValue() == null) {
                    builder.environment().remove(variable.getKey());
                } else {
                    builder.environment().put(variable.getKey(), variable.getValue());
                }
            }
        }
        Process process = builder.start();
        if (input != null) {
            process.getOutputStream().write(input);
        }
        process.getOutputStream().close();
        String out = read(process.getInputStream());
        String err = read(process.getErrorStream());
        if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IllegalStateException(
                    command + " " + arguments + " did not finish in " + TIMEOUT_SECONDS + "s");
        }
        return new Result(process.exitValue(), out, err);
    }

    /** A resource on the test classpath, so an acceptance script is one file a human can also run. */
    public static String resource(String name) {
        try (InputStream in =
                Jy3Process.class.getClassLoader().getResourceAsStream(name)) {
            if (in == null) {
                throw new IllegalStateException("test resource " + name + " is not on the classpath");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static Path write(Path work, String name, String source) throws IOException {
        return Files.writeString(work.resolve(name), source);
    }

    /**
     * The last non-empty line of a stream, which is where a Python report puts its complaint.
     *
     * <p>The frames above it are rendered, but an interop failure's frames name Java code that this test
     * is not comparing, so those cases ask for the complaint alone.
     */
    public static String lastLine(String text) {
        String trimmed = text.strip();
        int end = trimmed.lastIndexOf('\n');
        return end < 0 ? trimmed : trimmed.substring(end + 1);
    }

    private static String read(InputStream stream) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        stream.transferTo(buffer);
        return buffer.toString(StandardCharsets.UTF_8);
    }

    public record Result(int exit, String out, String err) {}
}
