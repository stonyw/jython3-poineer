package org.python.front.native314;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Standalone entry point: {@code SymtableMain <mode> <source.py>} prints the {@code B}/{@code S}/
 * {@code V} symbol-table lines, or the {@code SyntaxError} fields as one JSON line.
 *
 * <p>{@code mode} is {@code exec} or {@code eval}; {@code single} still needs the
 * {@code Interactive} grammar (see the slice notes in {@code docs/plan/native-frontend.md}).
 */
public final class SymtableMain {

    private SymtableMain() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 2) {
            System.err.println("usage: SymtableMain <exec|eval> <source-file>");
            System.exit(2);
        }
        String source = Files.readString(Path.of(args[1]), StandardCharsets.UTF_8);
        PrintStream out = new PrintStream(System.out, false, StandardCharsets.UTF_8);
        try {
            Ast root = switch (args[0]) {
                case "exec" -> Parser.parse(source, "<string>");
                case "eval" -> Parser.parseExpression(source, "<string>");
                default -> throw new IllegalArgumentException("unsupported mode " + args[0]);
            };
            out.print(Symtable.build(root, "<string>").text());
        } catch (ParseError error) {
            out.println(Jsonl.parseError(error));
        }
        out.flush();
    }
}
