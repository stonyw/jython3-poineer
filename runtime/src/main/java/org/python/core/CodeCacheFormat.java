package org.python.core;

/**
 * The shape this runtime writes a code object as, for the {@code .pyc} files {@code py_compile} and
 * {@code compileall} produce.
 *
 * <p>It is not CPython's marshal stream. A cache written here is this runtime's own form: the
 * reference interpreter reads its header and then fails on the payload, so a file produced by one
 * interpreter is never executed by the other. That is deliberate — the runtime's code objects are its
 * own, and a cache that claimed to be CPython bytecode while carrying something else would be a lie
 * that only shows up when the two are mixed.
 *
 * <p>The implementation lives in the front end that owns the code object type and is handed down with
 * {@link PyRuntime#setCodeCacheFormat}, exactly as the compiler is. The layer that writes a cache in
 * {@code importlib._bootstrap_external} and the loader that reads one back both go through that
 * hand-in.
 */
public interface CodeCacheFormat {

    /**
     * The payload for {@code code}, or {@code null} when this format does not describe that object.
     *
     * <p>A {@code null} answer is what makes {@code _code_to_timestamp_pyc} raise rather than write a
     * header over bytes that could not be loaded back.
     */
    byte[] encode(PyCode code);

    /**
     * The code object {@code payload} carries, or {@code null} when it is not this format at all.
     *
     * <p>{@code null} is the answer for a payload written by the reference interpreter, which the
     * loaders turn into the named refusal of CPython bytecode. A payload that carries this format's
     * marker but is truncated or otherwise malformed raises {@link IllegalArgumentException} naming
     * the damage, so that "not ours" and "ours but broken" stay distinguishable.
     */
    PyCode decode(byte[] payload);
}
