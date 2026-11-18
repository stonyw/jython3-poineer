package org.python.front.native314;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Standalone entry point: {@code ParserMain <source.py>} prints one JSON line, either the AST dump
 * or the {@code SyntaxError} fields. Differential counterpart of {@code ast.parse}.
 */
public final class ParserMain {

    private ParserMain() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 1) {
            System.err.println("usage: ParserMain <source-file>");
            System.exit(2);
        }
        String source = Files.readString(Path.of(args[0]), StandardCharsets.UTF_8);
        String line;
        try {
            line = Jsonl.ast(Parser.parse(source));
        } catch (ParseError error) {
            line = Jsonl.parseError(error);
        }
        PrintStream out = new PrintStream(System.out, false, StandardCharsets.UTF_8);
        out.println(line);
        out.flush();
    }
}
