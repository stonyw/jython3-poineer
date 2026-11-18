package org.python.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The hand-in point for a parser that cannot yet produce code.
 *
 * <p>{@code ast.parse} asks the installed {@link AstParser} for a tree and keeps using the
 * {@link SourceCompiler} only to evaluate the constructor text against {@code _ast}; a build with a
 * compiler but no separate parser still gets the compiler's answer. These tests pin that order
 * without needing either side to be real.
 */
class AstParserSeamTest {

    @AfterEach
    void clearHandIns() {
        PyRuntime.setAstParser(null);
        PyRuntime.setSourceCompiler(null);
    }

    @Test
    void astParsePrefersTheInstalledParser() {
        boolean[] asked = {false};
        PyRuntime.setSourceCompiler(new StubCompiler());
        PyRuntime.setAstParser(new AstParser() {
            @Override
            public String parseAst(
                    String source, String fileName, String mode, int flags, int optimize,
                    int featureVersion) {
                asked[0] = true;
                throw new Marker("parser");
            }

            @Override
            public String parseAstBytes(
                    byte[] source, String fileName, String mode, int flags, int optimize,
                    int featureVersion) {
                asked[0] = true;
                throw new Marker("parser");
            }
        });

        assertThatThrownBy(() -> PyRuntime.parseAst("x = 1\n", "<test>", "exec", 0, 0, -1))
                .isInstanceOf(Marker.class)
                .hasMessage("parser");
        assertThat(asked[0]).isTrue();
    }

    @Test
    void astParseFallsBackToTheCompiler() {
        PyRuntime.setSourceCompiler(new StubCompiler());

        assertThatThrownBy(() -> PyRuntime.parseAst("x = 1\n", "<test>", "exec", 0, 0, -1))
                .isInstanceOf(Marker.class)
                .hasMessage("compiler");
    }

    /** Every member marks itself; whichever one runs tells the test who answered. */
    private static final class Marker extends RuntimeException {
        Marker(String who) {
            super(who);
        }
    }

    private static final class StubCompiler implements SourceCompiler {
        @Override
        public PyCode compile(String source, String fileName) {
            throw new Marker("compiler");
        }

        @Override
        public PyCode compileExpression(String source, String fileName) {
            throw new Marker("compiler");
        }

        @Override
        public PyCode compile(
                String source, String fileName, String mode, int flags, int optimize,
                int featureVersion) {
            throw new Marker("compiler");
        }

        @Override
        public PyCode compileBytes(
                byte[] source, String fileName, String mode, int flags, int optimize,
                int featureVersion) {
            throw new Marker("compiler");
        }

        @Override
        public String parseAst(
                String source, String fileName, String mode, int flags, int optimize,
                int featureVersion) {
            throw new Marker("compiler");
        }

        @Override
        public String parseAstBytes(
                byte[] source, String fileName, String mode, int flags, int optimize,
                int featureVersion) {
            throw new Marker("compiler");
        }

        @Override
        public PyCode compileAst(
                String tree, String fileName, String mode, int flags, int optimize,
                int featureVersion) {
            throw new Marker("compiler");
        }

        @Override
        public String rebuildAst(
                String tree, String fileName, String mode, int flags, int optimize,
                int featureVersion) {
            throw new Marker("compiler");
        }

        @Override
        public String symtable(String source, String fileName, String mode) {
            throw new Marker("compiler");
        }

        @Override
        public String symtableBytes(byte[] source, String fileName, String mode) {
            throw new Marker("compiler");
        }
    }
}
