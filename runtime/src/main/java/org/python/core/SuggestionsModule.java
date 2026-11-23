package org.python.core;

import java.util.ArrayList;
import java.util.List;

/**
 * {@code _suggestions}: {@code _generate_suggestions(candidates, item, /)}.
 *
 * <p>The wrapper is {@code Modules/_suggestions.c}: the clinic-generated conversion of {@code item}
 * runs first, then the exact-list and all-strings checks, and the chooser is
 * {@code _Py_CalculateSuggestions}. That chooser is already ported as
 * {@link Suggestions#closest(List, String)} — the same UTF-8 byte distance, the same 750-candidate
 * refusal and the same first-wins tie-break tracebacks use — so there is no table here and nothing
 * to drift: the module only refuses the argument shapes the C wrapper refuses and maps "no
 * candidate" to {@code None}.
 */
final class SuggestionsModule {

    private static final String GENERATE_DOC =
            "_generate_suggestions($module, candidates, item, /)\n--\n\n"
                    + "Returns the candidate in candidates that's closest to item";

    private SuggestionsModule() {
    }

    static PyModule newModule() {
        PyModule module = new PyModule("_suggestions");
        PyRuntime.markBuiltIn(module, "_suggestions");
        module.set("_generate_suggestions",
                new PyNativeFunction("_generate_suggestions", SuggestionsModule::generate)
                        .documented(GENERATE_DOC));
        return module;
    }

    private static PyObject generate(PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("_suggestions._generate_suggestions()", kwNames);
        if (args.length != 2) {
            throw Slots.typeError(
                    "_generate_suggestions expected 2 arguments, got %d", args.length);
        }
        // Clinic converts `item: unicode` before the body runs, so a bad second argument is
        // reported even when the first is not a list.
        if (!(args[1] instanceof PyStr item)) {
            throw Slots.typeError(
                    "_generate_suggestions() argument 2 must be str, not %s",
                    Slots.argumentName(args[1]));
        }
        if (!(args[0] instanceof PyList candidates)) {
            throw Slots.typeError("candidates must be a list");
        }
        List<String> names = new ArrayList<>(candidates.size());
        for (PyObject element : candidates.getItems()) {
            if (!(element instanceof PyStr text)) {
                throw Slots.typeError("all elements in 'candidates' must be strings");
            }
            names.add(text.getValue());
        }
        String best = Suggestions.closest(names, item.getValue());
        return best == null ? PyNone.INSTANCE : PyStr.of(best);
    }
}
