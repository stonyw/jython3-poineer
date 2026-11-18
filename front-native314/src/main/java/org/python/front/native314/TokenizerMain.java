package org.python.front.native314;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Standalone entry point: {@code TokenizerMain <source.py>} prints the token stream as JSON Lines.
 *
 * <p>This is the differential-testing counterpart of running {@code tokenize.tokenize} over the
 * same file; it does not touch the Stage A execution path.
 */
public final class TokenizerMain {

    private TokenizerMain() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 1) {
            System.err.println("usage: TokenizerMain <source-file>");
            System.exit(2);
        }
        byte[] source = Files.readAllBytes(Path.of(args[0]));
        StringBuilder sb = new StringBuilder();
        try {
            List<Token> tokens = Tokenizer.tokenize(source);
            for (Token token : tokens) {
                sb.append(Jsonl.token(token)).append('\n');
            }
        } catch (TokenizerException error) {
            for (Token token : error.tokens()) {
                sb.append(Jsonl.token(token)).append('\n');
            }
            sb.append(Jsonl.error(error)).append('\n');
        }
        PrintStream out = new PrintStream(System.out, false, StandardCharsets.UTF_8);
        out.print(sb);
        out.flush();
    }
}
