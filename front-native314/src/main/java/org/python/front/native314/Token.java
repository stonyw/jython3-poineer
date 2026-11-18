package org.python.front.native314;

/**
 * One token as reported by {@code tokenize.generate_tokens} / {@code tokenize.tokenize}.
 *
 * <p>Positions are 0-based {@code (row, column)} pairs counting Unicode code points, matching
 * CPython's {@code TokenInfo}. {@code row == 0} only occurs for the synthetic ENCODING token.
 * {@code line} is the physical (or, for multi-line literals, logical) source line attached by the
 * reference tokenizer, including its trailing newline when one was present.
 */
public record Token(int type, String string, int startRow, int startCol, int endRow, int endCol,
                    String line) {

    public String typeName() {
        return Tokens.name(type);
    }
}
