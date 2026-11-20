package org.python.core;

/**
 * No source compiler can run in this process.
 *
 * <p>Distinct from {@link SourceRefused}, which is the compiler answering about the source: this is
 * the compiler being unable to answer at all — no reference interpreter behind an explicit
 * {@code stage-a}, a subprocess that cannot start, a report that is not a report. The message is
 * what to tell the user, including what to install or set, so the launcher can print it as one
 * sentence and an embedder can surface it unchanged.
 *
 * <p>It lives in the runtime because the launcher must be able to catch it without linking against a
 * particular front end: Stage A extends it, and the launcher runs when that module is absent.
 */
public class SourceUnavailable extends RuntimeException {

    public SourceUnavailable(String advice) {
        super(advice, null, false, false);
    }

    /** What to tell the user: the failure plus how to fix it. */
    public String advice() {
        return getMessage();
    }
}
