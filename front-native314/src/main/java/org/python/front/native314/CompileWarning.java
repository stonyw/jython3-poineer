package org.python.front.native314;

/**
 * One {@code SyntaxWarning} the compiler emits while building a code object.
 *
 * <p>The shape follows what {@code warnings.catch_warnings} can observe: the category name, the
 * message text and the line the warning points at. CPython passes byte columns to
 * {@code _PyErr_EmitSyntaxWarning} as well, but the {@code warnings} module drops them unless the
 * warning is turned into an error, so they are not part of this record.
 */
public record CompileWarning(String type, String message, int lineno) {}
