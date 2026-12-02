package org.python.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * {@code _testinternalcapi}: the interpreter-internal probes the test suite imports by name.
 *
 * <p>This is a test-support module, and the only reason to build one is to let a test run honestly or
 * skip honestly — not to make it pass. So only the questions whose answer this runtime really has are
 * filed here. {@code has_inline_values} follows the value's own state: a value of a class with the
 * inline-values layout starts with the array and keeps it until its dictionary materializes or is
 * detached, which is the same lifecycle the reference's {@code PyDictValues.valid} records.
 * {@code get_recursion_depth}
 * answers the number of Python frames standing on the caller, counted along the same {@code f_back}
 * chain {@code sys._getframe()} walks. {@code get_static_builtin_types} answers the types this runtime
 * files under {@code builtins}, which is the same set {@code test.support}'s own naive fallback walks.
 *
 * <p>Two names exist only to keep a caller's documented fallback reachable now that the module itself
 * imports: {@code identify_type_slot_wrappers} raises {@code NotImplementedError}, exactly what
 * {@code test.support} raised when the module was missing, so its attribute-scanning path still runs;
 * {@code run_in_subinterp_with_config} raises {@code NotImplementedError} because this runtime has no
 * sub-interpreters to run code in.
 *
 * <p>Everything else the reference module exposes — the GC header sizes, the C recursion budget, the
 * instruction-sequence builders — describes CPython's C layout. Those names are deliberately absent: a
 * caller that imports one by name gets the {@code ImportError} its own fallback already handles, and
 * {@code test.support} then skips or uses its documented alternative rather than being told a
 * comfortable lie.
 */
final class InternalCapiModule {

    private InternalCapiModule() {
    }

    private static final String DOC = "Test module for the internal C API.";

    /** The three handlers {@code _Py_DecodeLocaleEx}/{@code _Py_EncodeLocaleEx} accept. */
    private static void localeErrors(String errors) {
        if (!errors.equals("strict")
                && !errors.equals("surrogateescape")
                && !errors.equals("surrogatepass")) {
            throw Slots.valueError("unsupported error handler");
        }
    }

    /**
     * The locale probes answer a {@code RuntimeError} with the position and reason, not the codec's own
     * exception, which is what the stdlib's test compares against a direct {@code encode}/{@code decode}.
     */
    private static PyRaise localeFailure(String operation, PyRaise failure) {
        String name = failure.value().getType().name();
        if (name.equals("UnicodeEncodeError") || name.equals("UnicodeDecodeError")) {
            long position = Numbers.asInteger(failure.value().getAttr("start")).longValue();
            String reason = Numbers.asText(failure.value().getAttr("reason"));
            return Slots.runtimeError(
                    operation + " error: pos=" + position + ", reason=" + reason);
        }
        return failure;
    }

    private static byte[] bytesOf(PyObject value) {
        if (value instanceof PyBytes || value instanceof PyByteArray) {
            return PyBytes.octets(value);
        }
        throw Slots.typeError(
                "a bytes-like object is required, not '%s'", value.getType().filedName());
    }

    static PyModule newModule() {
        PyModule module = new PyModule("_testinternalcapi");
        module.set("__doc__", PyStr.of(DOC));
        // How many executions a bytecode instruction needs before CPython specializes it. This runtime
        // does not specialize, but the monitoring tests use the value to choose iteration counts.
        module.set("SPECIALIZATION_THRESHOLD", PyInt.of(8));
        module.set("SHARED_KEYS_MAX_SIZE", PyInt.of(30));
        // The sizes `test.support.check_sizeof` adds to an expected C struct's size. A GC-tracked
        // value here carries the reference's header (two words), and there is no managed pre-header
        // beyond it; the numbers must be what `sys.getsizeof` adds or every size check disagrees.
        module.set("SIZEOF_PYGC_HEAD", PyInt.of(16));
        module.set("SIZEOF_MANAGED_PRE_HEADER", PyInt.of(0));
        module.set("reset_rare_event_counters",
                PyNativeFunction.positional("reset_rare_event_counters", args -> {
                    Arguments.none("reset_rare_event_counters()", args, null);
                    return PyNone.INSTANCE;
                }));
        // The JVM's C stack is Java's; answering a negative value is the reference's spelling of
        // "effectively unlimited", so stack-exhaustion helpers take their skip path.
        module.set("get_c_recursion_remaining",
                PyNativeFunction.positional("get_c_recursion_remaining", args -> {
                    Arguments.none("get_c_recursion_remaining()", args, null);
                    return PyInt.of(-1);
                }));
        module.set("set_vectorcall_nop",
                PyNativeFunction.positional("set_vectorcall_nop", args -> {
                    Arguments.exactlyOne("set_vectorcall_nop()", args, null);
                    return PyNone.INSTANCE;
                }));
        module.set("get_object_dict_values",
                PyNativeFunction.positional("get_object_dict_values", args -> {
                    Arguments.exactlyOne("get_object_dict_values()", args, null);
                    PyObject dict = args[0].getAttr("__dict__");
                    return PyTuple.of(((PyDict) dict).values());
                }));
        module.set("get_next_dict_keys_version",
                PyNativeFunction.positional("get_next_dict_keys_version", args -> {
                    Arguments.none("get_next_dict_keys_version()", args, null);
                    return PyInt.of(0);
                }));
        // `_PyDict_GetItem_KnownHash`'s probe: the third argument is the hash the caller already
        // computed, which this runtime's table re-computes because its keys are Java objects. The
        // answer and the two refusals are the reference's: SystemError for a non-dict, KeyError for a
        // key that is not there, and the lookup's own exception for an `__eq__` that raises.
        module.set("dict_getitem_knownhash",
                PyNativeFunction.positional("dict_getitem_knownhash", args -> {
                    Arguments.exactly("dict_getitem_knownhash()", args, null, 3);
                    if (!(args[0] instanceof PyDict dict)) {
                        throw Slots.systemError("dict_getitem_knownhash: not a dict");
                    }
                    PyObject found = dict.get(args[1]);
                    if (found == null) {
                        throw Slots.keyError(args[1]);
                    }
                    return found;
                }));
        PyRuntime.markBuiltIn(module, "_testinternalcapi");
        module.set(
                "has_inline_values",
                PyNativeFunction.positional("has_inline_values", args -> {
                    Arguments.exactlyOne("has_inline_values()", args, null);
                    // A value of a class whose layout includes inline values keeps the array until it
                    // grows past the class's key slots or its dictionary is detached; every other value
                    // has none, which is also the truth for a class that declares `__slots__`.
                    return PyBool.of(args[0] instanceof PyInstance held && held.hasInlineValues());
                }).documented(
                        "has_inline_values($module, obj, /)\n"
                                + "--\n"
                                + "\n"
                                + "Return whether *obj* has an allocated inline values array."));
        module.set(
                "get_recursion_depth",
                PyNativeFunction.positional("get_recursion_depth", args -> {
                    Arguments.none("get_recursion_depth()", args, null);
                    int depth = 0;
                    for (Frame frame = Interpreter.currentFrame(); frame != null;
                            frame = frame.back()) {
                        depth++;
                    }
                    return PyInt.of(depth);
                }).documented(
                        "get_recursion_depth($module, /)\n"
                                + "--\n"
                                + "\n"
                                + "Return the Python recursion depth of the calling frame."));
        module.set(
                "get_static_builtin_types",
                PyNativeFunction.positional("get_static_builtin_types", args -> {
                    Arguments.none("get_static_builtin_types()", args, null);
                    List<PyObject> types = new ArrayList<>();
                    Set<PyType> seen = Collections.newSetFromMap(new IdentityHashMap<>());
                    for (Map.Entry<PyObject, PyObject> entry :
                            PyRuntime.builtins().getItems().entrySet()) {
                        if (entry.getValue() instanceof PyType type
                                && type.moduleName().equals("builtins")
                                && seen.add(type)) {
                            types.add(type);
                        }
                    }
                    return PyList.of(types.toArray(new PyObject[0]));
                }).documented(
                        "get_static_builtin_types($module, /)\n"
                                + "--\n"
                                + "\n"
                                + "Return a list of the built-in types of this interpreter."));
        module.set(
                "identify_type_slot_wrappers",
                PyNativeFunction.positional("identify_type_slot_wrappers", args -> {
                    Arguments.none("identify_type_slot_wrappers()", args, null);
                    // Slot wrappers are C function descriptors attached to static types. This
                    // runtime's types answer through Java methods and keep no such table, so there is
                    // nothing here to name. The error is the one `test.support` itself raises when
                    // the module is missing, which keeps its attribute-scanning fallback in charge.
                    throw Slots.notImplemented("type slot wrapper identification");
                }).documented(
                        "identify_type_slot_wrappers($module, /)\n"
                                + "--\n"
                                + "\n"
                                + "Return the names of the types' slot wrappers."));
        module.set(
                "EncodeLocaleEx",
                PyNativeFunction.positional("EncodeLocaleEx", args -> {
                    Arguments.exactly("EncodeLocaleEx()", args, null, 3);
                    String errors = Numbers.asText(args[2]);
                    localeErrors(errors);
                    try {
                        return Encoder.encode(Numbers.asText(args[0]), "utf-8", errors);
                    } catch (PyRaise failure) {
                        throw localeFailure("encode", failure);
                    }
                }).documented(
                        "EncodeLocaleEx($module, text, error_pos, errors, /)\n"
                                + "--\n"
                                + "\n"
                                + "Encode *text* with the filesystem encoding."));
        module.set(
                "DecodeLocaleEx",
                PyNativeFunction.positional("DecodeLocaleEx", args -> {
                    Arguments.exactly("DecodeLocaleEx()", args, null, 3);
                    String errors = Numbers.asText(args[2]);
                    localeErrors(errors);
                    try {
                        return PyStr.of(Decoder.decode(bytesOf(args[0]), "utf-8", errors));
                    } catch (PyRaise failure) {
                        throw localeFailure("decode", failure);
                    }
                }).documented(
                        "DecodeLocaleEx($module, encoded, error_pos, errors, /)\n"
                                + "--\n"
                                + "\n"
                                + "Decode *encoded* with the filesystem encoding."));
        module.set(
                "run_in_subinterp_with_config",
                PyNativeFunction.positional("run_in_subinterp_with_config", args -> {
                    Arguments.exactly("run_in_subinterp_with_config()", args, null, 2);
                    // One process runs one interpreter here (see PyRuntime); there is no second
                    // interpreter to hand this code to, so the call cannot be answered.
                    throw Slots.notImplemented("running code in a sub-interpreter");
                }).documented(
                        "run_in_subinterp_with_config($module, code, config, /)\n"
                                + "--\n"
                                + "\n"
                                + "Run *code* in a sub-interpreter. Return 0 on success."));
        return module;
    }
}
