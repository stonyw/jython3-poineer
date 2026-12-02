package org.python.core;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The CJK codec family: {@code _multibytecodec} and the six per-language modules that register their
 * codecs with it.
 *
 * <p>In the reference these are C codecs with hand-written tables ({@code Modules/cjkcodecs}). This
 * runtime carries the same maps as a generated resource ({@link CjkTables}, produced from the
 * reference's own codecs by {@code runtime/tools/gen_cjk_tables.py}), so every byte sequence and
 * canonical encoding is the reference's — including cp932's 0x5C/0x7E and the 2000/2004 split of the
 * JIS X 0213 codecs. The walk over sequences, the error ranges and the handler protocol are written
 * here to match {@code multibytecodec.c}.
 *
 * <p>Three families are stateful and cannot be a flat table lookup. {@code hz}, the six
 * {@code iso2022_jp} variants and {@code iso2022_kr} are written as small state machines, because
 * their incremental encoders and decoders must carry shift state across calls — the reference's
 * {@code IncrementalEncoder('iso2022_jp').encode('あ')} is {@code b'\x1b$B$"'} with no return to ASCII,
 * and it keeps that state until the next call or the final flush.
 *
 * <p>The four types in {@code _multibytecodec} are ordinary classes rather than C types: the codec is a
 * class with {@code encode}/{@code decode} methods, and the incremental and stream classes are bases the
 * {@code encodings} modules subclass. {@code MultibyteStreamReader} and {@code MultibyteStreamWriter}
 * deliberately define no read/write methods at all, so the real work is inherited from
 * {@code codecs.StreamReader}/{@code codecs.StreamWriter} further down the subclass's MRO — those are
 * written against the same {@code (result, consumed)} protocol the codec's own methods answer with.
 */
final class MultibyteCodecModule {

    private static final String MULTIBYTECODEC = "_multibytecodec";

    /** The modules this class builds, in the order the runtime files them. */
    static final List<String> MODULES = List.of(
            MULTIBYTECODEC, "_codecs_cn", "_codecs_hk", "_codecs_jp", "_codecs_kr", "_codecs_tw",
            "_codecs_iso2022");

    /** How a codec reaches its characters: the generated tables, or one of the state machines. */
    private enum Kind { STATELESS, HZ, ISO2022_JP, ISO2022_KR }

    /** One codec: the name the reference reports, its shape, and the ISO-2022 profile it follows. */
    private record Spec(String name, Kind kind, String profile) {}

    private static final Map<String, Spec> SPECS = new HashMap<>();

    /** What each {@code _codecs_XX} module's {@code getcodec} answers, in the reference's order. */
    private static final Map<String, List<String>> EXPORTS = new HashMap<>();

    static {
        add(new Spec("gb2312", Kind.STATELESS, null));
        add(new Spec("gbk", Kind.STATELESS, null));
        add(new Spec("gb18030", Kind.STATELESS, null));
        add(new Spec("hz", Kind.HZ, null));
        add(new Spec("big5hkscs", Kind.STATELESS, null));
        add(new Spec("shift_jis", Kind.STATELESS, null));
        add(new Spec("cp932", Kind.STATELESS, null));
        add(new Spec("euc_jp", Kind.STATELESS, null));
        add(new Spec("shift_jis_2004", Kind.STATELESS, null));
        add(new Spec("shift_jisx0213", Kind.STATELESS, null));
        add(new Spec("euc_jis_2004", Kind.STATELESS, null));
        add(new Spec("euc_jisx0213", Kind.STATELESS, null));
        add(new Spec("euc_kr", Kind.STATELESS, null));
        add(new Spec("cp949", Kind.STATELESS, null));
        add(new Spec("johab", Kind.STATELESS, null));
        add(new Spec("big5", Kind.STATELESS, null));
        add(new Spec("cp950", Kind.STATELESS, null));
        add(new Spec("iso2022_kr", Kind.ISO2022_KR, "kr"));
        add(new Spec("iso2022_jp", Kind.ISO2022_JP, "jp"));
        add(new Spec("iso2022_jp_1", Kind.ISO2022_JP, "jp_1"));
        add(new Spec("iso2022_jp_2", Kind.ISO2022_JP, "jp_2"));
        add(new Spec("iso2022_jp_2004", Kind.ISO2022_JP, "jp_2004"));
        add(new Spec("iso2022_jp_3", Kind.ISO2022_JP, "jp_3"));
        add(new Spec("iso2022_jp_ext", Kind.ISO2022_JP, "jp_ext"));

        EXPORTS.put("_codecs_cn", List.of("gb2312", "gbk", "gb18030", "hz"));
        EXPORTS.put("_codecs_hk", List.of("big5hkscs"));
        EXPORTS.put("_codecs_jp", List.of(
                "shift_jis", "cp932", "euc_jp", "shift_jis_2004", "euc_jis_2004", "euc_jisx0213",
                "shift_jisx0213"));
        EXPORTS.put("_codecs_kr", List.of("euc_kr", "cp949", "johab"));
        EXPORTS.put("_codecs_tw", List.of("big5", "cp950"));
        EXPORTS.put("_codecs_iso2022", List.of(
                "iso2022_kr", "iso2022_jp", "iso2022_jp_1", "iso2022_jp_2", "iso2022_jp_2004",
                "iso2022_jp_3", "iso2022_jp_ext"));
    }

    private static void add(Spec spec) {
        SPECS.put(spec.name(), spec);
    }

    private static PyClass codecType;
    private static PyClass incrementalEncoderType;
    private static PyClass incrementalDecoderType;
    private static PyClass streamReaderType;
    private static PyClass streamWriterType;

    private static final byte[] EMPTY = new byte[0];

    /**
     * What {@link Arguments} must see for a bound method here: it counts arguments as a vectorcall
     * receives them, so the receiver this module's methods are handed has to come off first.
     */
    private static PyObject[] own(PyObject[] args) {
        return Arrays.copyOfRange(args, 1, args.length);
    }

    private MultibyteCodecModule() {}

    // --- module building ---------------------------------------------------------------------

    /** One of the seven modules, by name. */
    static PyModule newModule(String name) {
        return MULTIBYTECODEC.equals(name) ? newMultibyteCodec() : newLanguageModule(name);
    }

    private static PyModule newMultibyteCodec() {
        PyModule module = new PyModule(MULTIBYTECODEC);
        module.set("MultibyteIncrementalEncoder", incrementalEncoderType());
        module.set("MultibyteIncrementalDecoder", incrementalDecoderType());
        module.set("MultibyteStreamReader", streamReaderType());
        module.set("MultibyteStreamWriter", streamWriterType());
        module.set("__create_codec", PyNativeFunction.positional("__create_codec", args -> {
            Arguments.exactlyOne("__create_codec", args, null);
            // The reference takes a capsule a C codec module made. No capsule exists in this runtime,
            // so every argument is the one this function refuses.
            throw Slots.valueError("argument type invalid");
        }));
        PyRuntime.markBuiltIn(module, MULTIBYTECODEC);
        return module;
    }

    private static PyModule newLanguageModule(String name) {
        PyModule module = new PyModule(name);
        List<String> exported = EXPORTS.get(name);
        module.set("getcodec", PyNativeFunction.positional("getcodec", args -> {
            Arguments.exactlyOne("getcodec", args, null);
            if (!(args[0] instanceof PyStr text)) {
                throw Slots.typeError("getcodec() argument must be str, not %s",
                        args[0].getType().filedName());
            }
            String wanted = text.getValue();
            Spec spec = exported.contains(wanted) ? SPECS.get(wanted) : null;
            if (spec == null) {
                throw Slots.lookupError("no such codec is supported.");
            }
            return newCodec(spec);
        }));
        PyRuntime.markBuiltIn(module, name);
        return module;
    }

    // --- the classes -------------------------------------------------------------------------

    private static synchronized PyClass codecType() {
        if (codecType == null) {
            PyDict namespace = PyDict.empty();
            namespace.put(PyStr.interned("__module__"), PyStr.of(MULTIBYTECODEC));
            namespace.put(PyStr.interned("__qualname__"), PyStr.of("MultibyteCodec"));
            namespace.put(PyStr.interned("__new__"),
                    PyNativeFunction.method("__new__", (args, kwNames) -> {
                        throw Slots.typeError(
                                "cannot create '%s.MultibyteCodec' instances", MULTIBYTECODEC);
                    }));
            namespace.put(PyStr.interned("encode"),
                    PyNativeFunction.method("encode", MultibyteCodecModule::codecEncode));
            namespace.put(PyStr.interned("decode"),
                    PyNativeFunction.method("decode", MultibyteCodecModule::codecDecode));
            codecType = Classes.declare("MultibyteCodec", PyTuple.of(PyType.OBJECT), namespace,
                    PyType.TYPE, new PyObject[0], null);
        }
        return codecType;
    }

    private static PyClass incrementalEncoderType() {
        if (incrementalEncoderType == null) {
            PyDict namespace = baseNamespace("MultibyteIncrementalEncoder");
            namespace.put(PyStr.interned("errors"), errorsDescriptor());
            namespace.put(PyStr.interned("__init__"),
                    PyNativeFunction.method("__init__", MultibyteCodecModule::encoderInit));
            namespace.put(PyStr.interned("encode"),
                    PyNativeFunction.method("encode", MultibyteCodecModule::encoderEncode));
            namespace.put(PyStr.interned("getstate"),
                    PyNativeFunction.method("getstate", (args, kwNames) -> {
                        Arguments.none(
                                "MultibyteIncrementalEncoder.getstate()", own(args), kwNames);
                        return encoderState(args[0]);
                    }));
            namespace.put(PyStr.interned("setstate"),
                    PyNativeFunction.method("setstate", (args, kwNames) -> {
                        Arguments.exactlyOne(
                                "MultibyteIncrementalEncoder.setstate()", own(args), kwNames);
                        return encoderSetState(args[0], args[1]);
                    }));
            namespace.put(PyStr.interned("reset"),
                    PyNativeFunction.method("reset", (args, kwNames) -> {
                        Arguments.none("MultibyteIncrementalEncoder.reset()", own(args), kwNames);
                        Spec spec = specOfIncremental(args[0]);
                        setStateValue(args[0], initialState(spec, true));
                        Slots.setAttr(args[0], "_pending", PyBytes.of(EMPTY));
                        return PyNone.INSTANCE;
                    }));
            incrementalEncoderType = Classes.declare("MultibyteIncrementalEncoder",
                    PyTuple.of(PyType.OBJECT), namespace, PyType.TYPE, new PyObject[0], null);
        }
        return incrementalEncoderType;
    }

    private static PyClass incrementalDecoderType() {
        if (incrementalDecoderType == null) {
            PyDict namespace = baseNamespace("MultibyteIncrementalDecoder");
            namespace.put(PyStr.interned("errors"), errorsDescriptor());
            namespace.put(PyStr.interned("__init__"),
                    PyNativeFunction.method("__init__", MultibyteCodecModule::decoderInit));
            namespace.put(PyStr.interned("decode"),
                    PyNativeFunction.method("decode", MultibyteCodecModule::decoderDecode));
            namespace.put(PyStr.interned("getstate"),
                    PyNativeFunction.method("getstate", (args, kwNames) -> {
                        Arguments.none(
                                "MultibyteIncrementalDecoder.getstate()", own(args), kwNames);
                        return decoderState(args[0]);
                    }));
            namespace.put(PyStr.interned("setstate"),
                    PyNativeFunction.method("setstate", (args, kwNames) -> {
                        Arguments.exactlyOne(
                                "MultibyteIncrementalDecoder.setstate()", own(args), kwNames);
                        return decoderSetState(args[0], args[1]);
                    }));
            namespace.put(PyStr.interned("reset"),
                    PyNativeFunction.method("reset", (args, kwNames) -> {
                        Arguments.none("MultibyteIncrementalDecoder.reset()", own(args), kwNames);
                        Spec spec = specOfIncremental(args[0]);
                        Slots.setAttr(args[0], "_pending", PyBytes.of(EMPTY));
                        setStateValue(args[0], initialState(spec, false));
                        return PyNone.INSTANCE;
                    }));
            incrementalDecoderType = Classes.declare("MultibyteIncrementalDecoder",
                    PyTuple.of(PyType.OBJECT), namespace, PyType.TYPE, new PyObject[0], null);
        }
        return incrementalDecoderType;
    }

    /**
     * {@code MultibyteStreamReader}: a base whose only job is to refuse a subclass that forgot
     * {@code codec}, exactly as the C {@code streamreader_init} does. The reading itself comes from
     * {@code codecs.StreamReader}, later in the subclass's MRO.
     */
    private static PyClass streamReaderType() {
        if (streamReaderType == null) {
            PyDict namespace = baseNamespace("MultibyteStreamReader");
            namespace.put(PyStr.interned("__init__"),
                    PyNativeFunction.method("__init__", (args, kwNames) -> {
                        PyObject[] call = streamArguments("StreamReader", args, kwNames);
                        requireCodec(args[0]);
                        Slots.setAttr(args[0], "stream", call[0]);
                        Slots.setAttr(args[0], "errors", call[1]);
                        Slots.setAttr(args[0], "bytebuffer", PyBytes.of(EMPTY));
                        Slots.setAttr(args[0], "_empty_charbuffer", PyStr.of(""));
                        Slots.setAttr(args[0], "charbuffer", PyStr.of(""));
                        Slots.setAttr(args[0], "linebuffer", PyNone.INSTANCE);
                        Spec spec = specOfIncremental(args[0]);
                        Slots.setAttr(args[0], "_state", PyInt.of(initialState(spec, false)));
                        Slots.setAttr(args[0], "_pending", PyBytes.of(EMPTY));
                        return PyNone.INSTANCE;
                    }));
            // The C stream reader owns its decoder: bytes that end in the middle of a sequence stay
            // pending until the next read, which is what makes `read(1)` work on a two-byte codec.
            namespace.put(PyStr.interned("read"),
                    PyNativeFunction.method("read", MultibyteCodecModule::streamRead));
            streamReaderType = Classes.declare("MultibyteStreamReader",
                    PyTuple.of(PyType.OBJECT), namespace, PyType.TYPE, new PyObject[0], null);
        }
        return streamReaderType;
    }

    /** {@code MultibyteStreamWriter}, the write half of the same arrangement. */
    private static PyClass streamWriterType() {
        if (streamWriterType == null) {
            PyDict namespace = baseNamespace("MultibyteStreamWriter");
            namespace.put(PyStr.interned("__init__"),
                    PyNativeFunction.method("__init__", (args, kwNames) -> {
                        PyObject[] call = streamArguments("StreamWriter", args, kwNames);
                        requireCodec(args[0]);
                        Slots.setAttr(args[0], "stream", call[0]);
                        Slots.setAttr(args[0], "errors", call[1]);
                        Spec spec = specOfIncremental(args[0]);
                        Slots.setAttr(args[0], "_state", PyInt.of(initialState(spec, true)));
                        Slots.setAttr(args[0], "_pending", PyBytes.of(EMPTY));
                        return PyNone.INSTANCE;
                    }));
            // Likewise the writer keeps its encoder, so a shift state or a base/modifier pair
            // carries across writes instead of being flushed after every chunk.
            namespace.put(PyStr.interned("write"),
                    PyNativeFunction.method("write", MultibyteCodecModule::streamWrite));
            namespace.put(PyStr.interned("reset"),
                    PyNativeFunction.method("reset", (args, kwNames) -> {
                        Arguments.none("MultibyteStreamWriter.reset()", own(args), kwNames);
                        PyObject self = args[0];
                        Spec spec = specOfIncremental(self);
                        byte[] tail = encodeWithState(self, spec, "", errorsOf(self), true);
                        if (tail.length > 0) {
                            writeToStream(self, tail);
                        }
                        return PyNone.INSTANCE;
                    }));
            streamWriterType = Classes.declare("MultibyteStreamWriter",
                    PyTuple.of(PyType.OBJECT), namespace, PyType.TYPE, new PyObject[0], null);
        }
        return streamWriterType;
    }

    /** {@code MultibyteStreamReader.read(size=-1, chars=-1, firstline=False)}. */
    private static PyObject streamRead(PyObject[] args, String[] kwNames) {
        PyObject self = args[0];
        int positional = Arguments.positional(args, kwNames);
        int given = positional - 1;
        int keywords = kwNames == null ? 0 : kwNames.length;
        if (given > 2) {
            throw Slots.typeError("read() takes at most 2 arguments (%d given)", given);
        }
        PyObject sizeArg = given >= 1 ? args[1] : null;
        PyObject charsArg = given >= 2 ? args[2] : null;
        PyObject firstlineArg = null;
        for (int at = 0; at < keywords; at++) {
            String key = kwNames[at];
            PyObject value = args[positional + at];
            switch (key) {
                case "size" -> sizeArg = value;
                case "chars" -> charsArg = value;
                case "firstline" -> firstlineArg = value;
                default -> throw Slots.typeError(
                        "read() got an unexpected keyword argument '%s'", key);
            }
        }
        long size = readCount("read", sizeArg);
        long chars = readCount("read", charsArg);
        if (chars < 0) {
            chars = size;
        }
        PyObject stream = Slots.findAttr(self, "stream");
        Spec spec = specOfIncremental(self);
        String errors = errorsOf(self);
        StringBuilder held = new StringBuilder();
        PyObject buffered = Slots.findAttr(self, "charbuffer");
        if (buffered instanceof PyStr text) {
            held.append(text.getValue());
        }
        while (chars < 0 || held.codePointCount(0, held.length()) < chars) {
            PyObject data = size < 0
                    ? Slots.call(Slots.findAttr(stream, "read"), new PyObject[0], null)
                    : Slots.call(Slots.findAttr(stream, "read"),
                            new PyObject[] {PyInt.of(size)}, null);
            byte[] octets = octets(data);
            if (octets.length == 0) {
                held.append(incrementalDecode(self, spec, EMPTY, errors, true));
                break;
            }
            held.append(incrementalDecode(self, spec, octets, errors, false));
        }
        String all = held.toString();
        String answer;
        if (chars < 0) {
            answer = all;
            all = "";
        } else {
            long available = all.codePointCount(0, all.length());
            int limit = available <= chars
                    ? all.length()
                    : all.offsetByCodePoints(0, (int) chars);
            answer = all.substring(0, limit);
            all = all.substring(limit);
        }
        Slots.setAttr(self, "charbuffer", PyStr.of(all));
        Slots.setAttr(self, "bytebuffer", PyBytes.of(EMPTY));
        return PyStr.of(answer);
    }

    /** {@code MultibyteStreamWriter.write(object)}: encode with the writer's carried state. */
    private static PyObject streamWrite(PyObject[] args, String[] kwNames) {
        PyObject[] call = callArguments("write", "", args, kwNames);
        PyObject self = args[0];
        Spec spec = specOfIncremental(self);
        String text = textOf(call[0]);
        byte[] encoded = encodeWithState(self, spec, text, errorsOf(self), false);
        writeToStream(self, encoded);
        return PyInt.of(text.codePointCount(0, text.length()));
    }

    private static void writeToStream(PyObject self, byte[] data) {
        if (data.length == 0) {
            return;
        }
        PyObject stream = Slots.findAttr(self, "stream");
        Slots.call(Slots.findAttr(stream, "write"), new PyObject[] {PyBytes.of(data)}, null);
    }

    private static long readCount(String owner, PyObject value) {
        if (value == null || value == PyNone.INSTANCE) {
            return -1;
        }
        return Numbers.asIndex(value).longValue();
    }


    private static PyDict baseNamespace(String name) {
        PyDict namespace = PyDict.empty();
        namespace.put(PyStr.interned("__module__"), PyStr.of(MULTIBYTECODEC));
        namespace.put(PyStr.interned("__qualname__"), PyStr.of(name));
        return namespace;
    }

    /**
     * The incremental types' {@code errors} attribute. {@code multibytecodec.c} declares it as a
     * getset with a setter and no deleter, so {@code del e.errors} raises {@code AttributeError}
     * while reading and assigning keep working.
     */
    private static PyProperty errorsDescriptor() {
        PyObject getter = PyNativeFunction.method("errors", (args, kwNames) -> {
            PyObject value = Slots.findAttr(args[0], "_errors");
            return value == null ? PyStr.of("strict") : value;
        });
        PyObject setter = PyNativeFunction.method("errors", (args, kwNames) -> {
            if (args.length < 2) {
                throw Slots.typeError("errors() takes exactly 1 argument (0 given)");
            }
            Slots.setAttr(args[0], "_errors", args[1]);
            return PyNone.INSTANCE;
        });
        return new PyProperty(getter, setter, null, PyStr.of(""));
    }

    /** A codec instance: state lives in the instance dictionary under {@code _name}. */
    private static PyObject newCodec(Spec spec) {
        PyObject made = Slots.call(
                Slots.findAttr(PyType.OBJECT, "__new__"), new PyObject[] {codecType()}, null);
        Slots.setAttr(made, "_name", PyStr.of(spec.name()));
        return made;
    }

    private static Spec specOf(PyObject codec) {
        PyObject name = Slots.findAttr(codec, "_name");
        if (!(name instanceof PyStr text)) {
            throw Slots.typeError("codec is unexpected type");
        }
        Spec spec = SPECS.get(text.getValue());
        if (spec == null) {
            throw Slots.typeError("codec is unexpected type");
        }
        return spec;
    }

    /** The class-level {@code codec} attribute, which is how the {@code encodings} modules wire a subtype. */
    private static Spec specOfIncremental(PyObject self) {
        requireCodec(self);
        return specOf(Slots.findAttr(self.getType(), "codec"));
    }

    private static void requireCodec(PyObject self) {
        if (Slots.findAttr(self.getType(), "codec") == null) {
            throw Slots.attributeError("type object '%s' has no attribute 'codec'",
                    self.getType().qualifiedName());
        }
    }

    // --- the codec object's own methods ------------------------------------------------------

    private static PyObject codecEncode(PyObject[] args, String[] kwNames) {
        PyObject[] call = callArguments("encode", "errors", args, kwNames);
        // The reference converts anything that is no str with PyObject_Str, so b'a' encodes as "b'a'".
        String text = textOf(call[0]);
        String errors = codecErrors("encode", call[1]);
        Spec spec = specOf(args[0]);
        byte[] encoded = encode(spec, text, errors, new int[] {initialMode(spec)}, true);
        return PyTuple.of(PyBytes.of(encoded), PyInt.of(text.length()));
    }

    private static PyObject codecDecode(PyObject[] args, String[] kwNames) {
        PyObject[] call = callArguments("decode", "errors", args, kwNames);
        byte[] data = octets(call[0]);
        String errors = codecErrors("decode", call[1]);
        Spec spec = specOf(args[0]);
        StringBuilder text = new StringBuilder(data.length);
        decodeInto(spec, data, errors, true, new int[] {initialMode(spec)}, text);
        return PyTuple.of(PyStr.of(text.toString()), PyInt.of(data.length));
    }

    // --- incremental encoder -----------------------------------------------------------------

    private static PyObject encoderInit(PyObject[] args, String[] kwNames) {
        requireCodec(args[0]);
        Slots.setAttr(args[0], "_errors", incrementalErrors("IncrementalEncoder", args, kwNames));
        Slots.setAttr(args[0], "_state", PyInt.of(initialState(specOfIncremental(args[0]), true)));
        Slots.setAttr(args[0], "_pending", PyBytes.of(EMPTY));
        return PyNone.INSTANCE;
    }

    private static PyObject encoderEncode(PyObject[] args, String[] kwNames) {
        PyObject[] call = callArguments("encode", "final", args, kwNames);
        boolean last = call[1] != null && Slots.truth(call[1]);
        PyObject self = args[0];
        Spec spec = specOfIncremental(self);
        return PyBytes.of(encodeWithState(self, spec, textOf(call[0]), errorsOf(self), last));
    }

    /**
     * Encode with the state (and, for the pair-modifier codecs, the base character) the object
     * carried in from an earlier call, and put what is left back afterwards.
     */
    private static byte[] encodeWithState(
            PyObject self, Spec spec, String text, String errors, boolean last) {
        byte[] pending = pendingOf(self).getValue();
        String combined = pending.length == 0
                ? text
                : new String(pending, StandardCharsets.UTF_8) + text;
        int[] state = {modeOf(spec, self)};
        String[] leftover = {null};
        byte[] encoded = switch (spec.kind()) {
            case STATELESS -> encodeTable(spec, combined, errors, last, leftover);
            case HZ -> encodeHz(spec, combined, errors, state, last);
            case ISO2022_JP -> encodeIso2022(spec, combined, errors, state, last, leftover);
            case ISO2022_KR -> encodeIso2022Kr(spec, combined, errors, state, last);
        };
        storeMode(spec, self, state[0]);
        Slots.setAttr(self, "_pending", PyBytes.of(leftover[0] == null
                ? EMPTY
                : leftover[0].getBytes(StandardCharsets.UTF_8)));
        return encoded;
    }

    private static PyObject decoderInit(PyObject[] args, String[] kwNames) {
        requireCodec(args[0]);
        Slots.setAttr(args[0], "_errors", incrementalErrors("IncrementalDecoder", args, kwNames));
        Slots.setAttr(args[0], "_state", PyInt.of(initialState(specOfIncremental(args[0]), false)));
        Slots.setAttr(args[0], "_pending", PyBytes.of(EMPTY));
        return PyNone.INSTANCE;
    }

    private static PyObject decoderDecode(PyObject[] args, String[] kwNames) {
        PyObject[] call = callArguments("decode", "final", args, kwNames);
        boolean last = call[1] != null && Slots.truth(call[1]);
        PyObject self = args[0];
        Spec spec = specOfIncremental(self);
        return PyStr.of(incrementalDecode(self, spec, octets(call[0]), errorsOf(self), last));
    }

    /** Decode bytes carried over from earlier calls plus {@code more}; keep the unfinished tail. */
    private static String incrementalDecode(
            PyObject self, Spec spec, byte[] more, String errors, boolean last) {
        byte[] pending = pendingOf(self).getValue();
        byte[] all = new byte[pending.length + more.length];
        System.arraycopy(pending, 0, all, 0, pending.length);
        System.arraycopy(more, 0, all, pending.length, more.length);
        int[] state = {modeOf(spec, self)};
        StringBuilder text = new StringBuilder(all.length);
        int cut = decodeInto(spec, all, errors, last, state, text);
        storeMode(spec, self, state[0]);
        Slots.setAttr(self, "_pending", PyBytes.of(
                cut < 0 ? EMPTY : Arrays.copyOfRange(all, cut, all.length)));
        return text.toString();
    }

    // --- reading a call's optional arguments -------------------------------------------------

    /**
     * The two leading parameters of the codec and incremental methods: {@code input} and one optional
     * second, named {@code errors} on the codec and {@code final} on the incremental codec.
     *
     * <p>Both methods are clinic functions, so their refusals are the clinic ones, in clinic's order:
     * a count over two is a count complaint, a name the call does not know is refused only after the
     * required parameter has been accounted for, and giving one parameter by name as well as by
     * position names both.
     */
    private static PyObject[] callArguments(
            String name, String second, PyObject[] args, String[] kwNames) {
        int positional = Arguments.positional(args, kwNames);
        int given = positional - 1;
        int keywords = kwNames == null ? 0 : kwNames.length;
        if (given > 2) {
            throw Slots.typeError("%s() takes at most 2 arguments (%d given)", name, given);
        }
        PyObject input = given >= 1 ? args[1] : null;
        PyObject other = given >= 2 ? args[2] : null;
        for (int at = 0; at < keywords; at++) {
            String key = kwNames[at];
            PyObject value = args[positional + at];
            if ("input".equals(key)) {
                if (input != null) {
                    throw Slots.typeError(
                            "argument for %s() given by name ('input') and position (1)", name);
                }
                input = value;
            } else if (second.equals(key)) {
                if (other != null) {
                    throw Slots.typeError(
                            "argument for %s() given by name ('%s') and position (2)", name, key);
                }
                other = value;
            } else if (input == null) {
                // Clinic reports the parameter it never got before the name it does not know.
                throw Slots.typeError("%s() missing required argument 'input' (pos 1)", name);
            } else {
                throw Slots.typeError(
                        "%s() got an unexpected keyword argument '%s'", name, key);
            }
        }
        if (input == null) {
            throw Slots.typeError("%s() missing required argument 'input' (pos 1)", name);
        }
        return new PyObject[] {input, other};
    }

    /**
     * A codec method's {@code errors} parameter, which clinic declares as {@code str} accepting
     * {@code None}: the sentence quotes the parameter by name and names both types it takes.
     */
    private static String codecErrors(String name, PyObject value) {
        if (value == null || value == PyNone.INSTANCE) {
            return "strict";
        }
        if (value instanceof PyStr text) {
            return text.getValue();
        }
        throw Slots.typeError(
                "%s() argument 'errors' must be str or None, not %s",
                name, value.getType().filedName());
    }

    /**
     * An {@code errors} parameter parsed by {@code PyArg_ParseTupleAndKeywords} with {@code 's'},
     * whose refusal names the position rather than the parameter.
     */
    private static PyObject plainErrors(String owner, int at, PyObject value) {
        if (value == null || value == PyNone.INSTANCE) {
            return PyStr.of("strict");
        }
        if (value instanceof PyStr) {
            return value;
        }
        throw Slots.typeError(
                "%s() argument %d must be str, not %s",
                owner, at, Slots.argumentName(value));
    }

    /**
     * The {@code O|s:StreamReader} parameter list: a stream any object may be, then {@code errors}.
     * The two names are the only ones {@code PyArg_ParseTupleAndKeywords} was given.
     */
    private static PyObject[] streamArguments(String owner, PyObject[] args, String[] kwNames) {
        int positional = Arguments.positional(args, kwNames);
        int given = positional - 1;
        int keywords = kwNames == null ? 0 : kwNames.length;
        if (given > 2) {
            throw Slots.typeError("%s() takes at most 2 arguments (%d given)", owner, given);
        }
        if (keywords > 2) {
            throw Slots.typeError("%s() takes at most 2 keyword arguments (%d given)",
                    owner, keywords);
        }
        PyObject stream = given >= 1 ? args[1] : null;
        PyObject errors = given >= 2 ? args[2] : null;
        for (int at = 0; at < keywords; at++) {
            String key = kwNames[at];
            PyObject value = args[positional + at];
            if ("stream".equals(key)) {
                if (stream != null) {
                    throw Slots.typeError(
                            "argument for %s() given by name ('stream') and position (1)", owner);
                }
                stream = value;
            } else if ("errors".equals(key)) {
                if (errors != null) {
                    throw Slots.typeError(
                            "argument for %s() given by name ('errors') and position (2)", owner);
                }
                errors = value;
            } else if (stream == null) {
                throw Slots.typeError("%s() missing required argument 'stream' (pos 1)", owner);
            } else {
                throw Slots.typeError(
                        "%s() got an unexpected keyword argument '%s'", owner, key);
            }
        }
        if (stream == null) {
            throw Slots.typeError("%s() missing required argument 'stream' (pos 1)", owner);
        }
        return new PyObject[] {stream, plainErrors(owner, 2, errors)};
    }

    /**
     * The {@code |s:IncrementalEncoder} parameter list: one optional {@code errors}, and PyArg's
     * count complaints, which say {@code keyword argument} when only names were given.
     */
    private static PyObject incrementalErrors(String owner, PyObject[] args, String[] kwNames) {
        int positional = Arguments.positional(args, kwNames);
        int given = positional - 1;
        int keywords = kwNames == null ? 0 : kwNames.length;
        if (given > 1) {
            throw Slots.typeError("%s() takes at most 1 argument (%d given)", owner, given);
        }
        if (keywords > 1) {
            throw Slots.typeError("%s() takes at most 1 keyword argument (%d given)",
                    owner, keywords);
        }
        PyObject errors = given >= 1 ? args[1] : null;
        if (keywords == 1) {
            if (!"errors".equals(kwNames[0])) {
                throw Slots.typeError(
                        "%s() got an unexpected keyword argument '%s'", owner, kwNames[0]);
            }
            if (errors != null) {
                throw Slots.typeError(
                        "argument for %s() given by name ('errors') and position (1)", owner);
            }
            errors = args[positional];
        }
        return plainErrors(owner, 1, errors);
    }

    /**
     * The reference's {@code PyLong_FromByteArray}: the little-endian integer the nine (encoder) or
     * eight (decoder) state bytes pack into, which is what {@code getstate()} answers.
     */
    private static BigInteger packLe(byte[] bytes) {
        BigInteger value = BigInteger.ZERO;
        for (int at = bytes.length - 1; at >= 0; at--) {
            value = value.shiftLeft(8).or(BigInteger.valueOf(bytes[at] & 0xff));
        }
        return value;
    }

    /** The other direction: {@code width} low bytes of an integer, least significant first. */
    private static byte[] unpackLe(BigInteger value, int width) {
        byte[] out = new byte[width];
        BigInteger rest = value;
        BigInteger mask = BigInteger.valueOf(0xff);
        for (int at = 0; at < width; at++) {
            out[at] = (byte) rest.and(mask).intValue();
            rest = rest.shiftRight(8);
        }
        return out;
    }

    private static BigInteger stateValue(PyObject self) {
        PyObject state = Slots.findAttr(self, "_state");
        return state == null ? BigInteger.ZERO : Numbers.longOf(state);
    }

    private static void setStateValue(PyObject self, BigInteger value) {
        Slots.setAttr(self, "_state", PyInt.of(value));
    }

    /** The eight state bytes the codec's {@code state.c} holds, in the reference's order. */
    private static byte[] stateBytes(PyObject self) {
        return unpackLe(stateValue(self), 8);
    }

    /**
     * The engine's own small state, read out of the eight bytes: a mode number for the state
     * machines, and the untouched bytes' meaning for the flat codecs.
     *
     * <p>{@code iso2022_jp} keeps its current G0 designation in {@code state.c[0]}: {@code 'B'} is
     * ASCII, {@code 'J'} is JIS X 0201 Roman, {@code 'B'|0x80} is JIS X 0208 reached by {@code ESC $ B}
     * and {@code '@'|0x80} the same plane reached by {@code ESC $ @}, and any other byte is the
     * invalid designation {@code setstate} can install. {@code iso2022_kr} keeps its two designations
     * in {@code state.c[0]} (G0) and {@code state.c[1]} (G1), each {@code 'B'} for ASCII or
     * {@code 'C'|0x80} once KSC 5601 has been designated, and packs its SO/SI shift and its
     * escape-throughout flag into the two low bits of {@code state.c[4]}.
     */
    /** The engine's starting mode: every codec starts at zero except the KR designations. */
    private static int initialMode(Spec spec) {
        return spec.kind() == Kind.ISO2022_KR ? 0x42 | (0x42 << 8) : 0;
    }

    private static int modeOf(Spec spec, PyObject self) {
        byte[] c = stateBytes(self);
        return switch (spec.kind()) {
            case STATELESS -> 0;
            case HZ -> c[0] & 0xff;
            case ISO2022_JP -> {
                int g0 = switch (c[0] & 0xff) {
                    case 0x42 -> 0;   // ESC ( B, ASCII
                    case 0x4a -> 2;   // ESC ( J, JIS X 0201 Roman
                    case 0xc2 -> 1;   // ESC $ B, JIS X 0208
                    case 0xc0 -> 4;   // ESC $ @, the same plane the other way
                    case 0xc4 -> 5;   // ESC $ ( D, JIS X 0212
                    case 0xc3 -> 6;   // ESC $ ( C, KSC 5601
                    case 0xc1 -> 7;   // ESC $ ( A, GB 2312
                    case 0xcf -> 8;   // ESC $ ( O, JIS X 0213:2000 plane 1
                    case 0xd1 -> 9;   // ESC $ ( Q, JIS X 0213:2004 plane 1
                    case 0xd0 -> 10;  // ESC $ ( P, JIS X 0213 plane 2
                    case 0x49 -> 11;  // ESC ( I, JIS X 0201 Kana
                    default -> 3;
                };
                int g2 = switch (c[1] & 0xff) {
                    case 0x41 -> 1;   // ESC . A, ISO-8859-1
                    case 0x46 -> 2;   // ESC . F, ISO-8859-7
                    case 0x4a -> 3;   // ESC . J, refused when used
                    default -> 0;     // the default identity half
                };
                yield g0 | (g2 << 8);
            }
            case ISO2022_KR -> {
                int g0 = c[0] & 0xff;
                int g1 = c[1] & 0xff;
                int flags = c[4] & 0xff;
                int mode = g0 | (g1 << 8);
                if ((flags & 1) != 0) {
                    mode |= KR_SHIFTED;
                }
                if ((flags & 2) != 0) {
                    mode |= KR_ESCTHROUGH;
                }
                yield mode;
            }
        };
    }

    /** Write the engine's state back into the eight bytes, except for the codecs that have none. */
    private static void storeMode(Spec spec, PyObject self, int mode) {
        byte[] c = stateBytes(self);
        switch (spec.kind()) {
            case STATELESS -> {
                return;
            }
            case HZ -> {
                c[0] = (byte) mode;
                c[1] = 0;
                c[2] = 0;
                c[3] = 0;
                c[4] = 0;
                c[5] = 0;
                c[6] = 0;
                c[7] = 0;
            }
            case ISO2022_JP -> {
                c[0] = (byte) switch (mode & 0xff) {
                    case 1 -> 0xc2;
                    case 2 -> 0x4a;
                    case 3 -> 0xff;
                    case 4 -> 0xc0;
                    case 5 -> 0xc4;
                    case 6 -> 0xc3;
                    case 7 -> 0xc1;
                    case 8 -> 0xcf;
                    case 9 -> 0xd1;
                    case 10 -> 0xd0;
                    case 11 -> 0x49;
                    default -> 0x42;
                };
                if ("jp_2".equals(spec.profile())) {
                    c[1] = (byte) switch (mode >>> 8) {
                        case 1 -> 0x41;
                        case 2 -> 0x46;
                        case 3 -> 0x4a;
                        default -> 0x42;
                    };
                }
                // For the other profiles G1 and G2 are left as they were: the reference's init sets
                // both to 'B', and nothing in them ever rewrites the pair, so `getstate` keeps them.
            }
            case ISO2022_KR -> {
                c[0] = (byte) (mode & 0xff);
                c[1] = (byte) ((mode >>> 8) & 0xff);
                c[3] = 0;
                c[4] = (byte) (((mode & KR_SHIFTED) != 0 ? 1 : 0)
                        | ((mode & KR_ESCTHROUGH) != 0 ? 2 : 0));
                c[5] = 0;
                c[6] = 0;
                c[7] = 0;
                // c[2] is G2: neither this codec's encoder nor its decoder ever rewrites it.
            }
        }
        setStateValue(self, packLe(c));
    }

    /** What {@code encoder_init} and {@code decoder_init} leave in {@code state.c}. */
    private static BigInteger initialState(Spec spec, boolean encoder) {
        byte[] c = new byte[8];
        switch (spec.kind()) {
            case STATELESS -> {
            }
            case HZ -> {
            }
            case ISO2022_JP -> {
                c[0] = 0x42;
                c[1] = 0x42;
                if (!encoder) {
                    c[2] = 0x42;
                }
            }
            case ISO2022_KR -> {
                c[0] = 0x42;
                c[1] = 0x42;
                c[2] = (byte) (encoder ? 0 : 0x42);
            }
        }
        return packLe(c);
    }

    private static PyBytes pendingOf(PyObject self) {
        PyObject pending = Slots.findAttr(self, "_pending");
        return pending instanceof PyBytes bytes ? bytes : PyBytes.of(EMPTY);
    }

    /**
     * {@code getstate()} of an incremental encoder: the pending UTF-8 bytes behind a length byte, then
     * the eight state bytes, as one little-endian integer.
     */
    private static PyObject encoderState(PyObject self) {
        byte[] pending = pendingOf(self).getValue();
        byte[] c = stateBytes(self);
        byte[] all = new byte[1 + pending.length + 8];
        all[0] = (byte) pending.length;
        System.arraycopy(pending, 0, all, 1, pending.length);
        System.arraycopy(c, 0, all, 1 + pending.length, 8);
        return PyInt.of(packLe(all));
    }

    /**
     * {@code setstate()} of an incremental encoder, with the reference's refusals in its order: an
     * integer that does not fit seventeen bytes, a pending buffer longer than eight, and pending bytes
     * that are not UTF-8.
     */
    private static PyObject encoderSetState(PyObject self, PyObject state) {
        Spec spec = specOfIncremental(self);
        BigInteger value = integerOf(state);
        if (value.signum() < 0 || value.bitLength() > 17 * 8) {
            throw Slots.overflowError("Python int too large to convert to C unsigned long");
        }
        byte[] all = unpackLe(value, 17);
        int pendingLength = all[0] & 0xff;
        if (pendingLength > 8) {
            throw PyRaise.raise(ExceptionTypes.UNICODE_ERROR, "pending buffer too large");
        }
        byte[] pending = Arrays.copyOfRange(all, 1, 1 + pendingLength);
        requireUtf8(spec, pending);
        byte[] c = Arrays.copyOfRange(all, 1 + pendingLength, 9 + pendingLength);
        Slots.setAttr(self, "_pending", PyBytes.of(pending));
        setStateValue(self, packLe(c));
        return PyNone.INSTANCE;
    }

    /** {@code getstate()} of an incremental decoder: the pending octets and the state integer. */
    private static PyObject decoderState(PyObject self) {
        return PyTuple.of(pendingOf(self), PyInt.of(stateValue(self)));
    }

    /**
     * {@code setstate()} of an incremental decoder: a {@code (bytes, int)} pair, the octets no longer
     * than eight, the integer no wider than eight bytes.
     */
    private static PyObject decoderSetState(PyObject self, PyObject state) {
        Spec spec = specOfIncremental(self);
        if (!(state instanceof PyTuple pair)) {
            throw Slots.typeError(
                    "setstate() argument must be tuple, not %s", Slots.argumentName(state));
        }
        if (pair.size() != 2) {
            throw Slots.typeError("setstate() takes exactly 2 arguments (%d given)", pair.size());
        }
        if (!(pair.at(0) instanceof PyBytes pending) || !(pair.at(1) instanceof PyInt)) {
            // PyArg's `S` and `O!` share one sentence, the one after the semicolon.
            throw Slots.typeError("setstate(): illegal state argument");
        }
        BigInteger value = integerOf(pair.at(1));
        if (value.signum() < 0 || value.bitLength() > 8 * 8) {
            throw Slots.overflowError("Python int too large to convert to C unsigned long");
        }
        byte[] bytes = pending.getValue();
        if (bytes.length > 8) {
            throw Slots.unicodeDecode(
                    spec.name(), bytes, 0, bytes.length, "pending buffer too large");
        }
        Slots.setAttr(self, "_pending", PyBytes.of(bytes));
        setStateValue(self, value);
        return PyNone.INSTANCE;
    }

    private static BigInteger integerOf(PyObject value) {
        if (!(value instanceof PyInt)) {
            throw Slots.typeError(
                    "setstate() argument must be int, not %s", Slots.argumentName(value));
        }
        return Numbers.longOf(value);
    }

    /** The pending bytes must be UTF-8, which is the only shape an encoder can hold them in. */
    private static void requireUtf8(Spec spec, byte[] pending) {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            decoder.decode(ByteBuffer.wrap(pending));
        } catch (CharacterCodingException refused) {
            throw Slots.unicodeDecode(spec.name(), pending, 0, pending.length,
                    "invalid start byte");
        }
    }

    private static String errorsOf(PyObject self) {
        PyObject errors = Slots.findAttr(self, "errors");
        return errors == null ? "strict" : Numbers.asText(errors);
    }

    /** The octets of a bytes-like argument, or the buffer protocol's refusal. */
    private static byte[] octets(PyObject value) {
        if (value instanceof PyBytes || value instanceof PyByteArray) {
            return PyBytes.octets(value);
        }
        throw Slots.typeError("a bytes-like object is required, not '%s'",
                value.getType().filedName());
    }

    private static String textOf(PyObject value) {
        return value instanceof PyStr text ? text.getValue() : value.str();
    }

    // --- encoding ----------------------------------------------------------------------------

    /** The replacement a handler answered with: text to route through the codec, or raw octets. */
    private record EncodeReply(String text, byte[] raw, int resume) {}

    private static byte[] encode(Spec spec, String text, String errors, int[] state, boolean last) {
        return switch (spec.kind()) {
            case STATELESS -> encodeTable(spec, text, errors, last, null);
            case HZ -> encodeHz(spec, text, errors, state, last);
            case ISO2022_JP -> encodeIso2022(spec, text, errors, state, last, null);
            case ISO2022_KR -> encodeIso2022Kr(spec, text, errors, state, last);
        };
    }

    /** {@code hz}: ASCII outside {@code ~{...~}}, GB 2312 in seven-bit pairs between them. */
    private static byte[] encodeHz(Spec spec, String text, String errors, int[] state, boolean last) {
        CjkTables.Codec gb = CjkTables.get("gb2312");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        boolean[] gbMode = {state[0] == 1};
        int at = 0;
        while (at < text.length()) {
            int codePoint = text.codePointAt(at);
            int width = Character.charCount(codePoint);
            byte[] bytes = gb.encode(codePoint);
            boolean usable = codePoint < 0x80 || (bytes != null && bytes.length == 2);
            if (usable) {
                hzPut(out, text.substring(at, at + width), gbMode, gb);
                at += width;
                continue;
            }
            EncodeReply reply = encodeError(spec, text, at, at + width, errors, null);
            if (reply.text() != null) {
                hzPut(out, reply.text(), gbMode, gb);
            } else {
                out.write(reply.raw(), 0, reply.raw().length);
            }
            at = reply.resume();
        }
        if (gbMode[0] && last) {
            out.write('~');
            out.write('}');
            gbMode[0] = false;
        }
        state[0] = gbMode[0] ? 1 : 0;
        return out.toByteArray();
    }

    private static void hzPut(
            ByteArrayOutputStream out, String text, boolean[] gbMode, CjkTables.Codec gb) {
        for (int at = 0; at < text.length(); ) {
            int codePoint = text.codePointAt(at);
            int width = Character.charCount(codePoint);
            if (codePoint < 0x80) {
                if (gbMode[0]) {
                    out.write('~');
                    out.write('}');
                    gbMode[0] = false;
                }
                if (codePoint == '~') {
                    out.write('~');
                }
                out.write(codePoint);
            } else {
                byte[] bytes = gb.encode(codePoint);
                if (bytes == null || bytes.length != 2) {
                    out.write('?');
                } else {
                    if (!gbMode[0]) {
                        out.write('~');
                        out.write('{');
                        gbMode[0] = true;
                    }
                    // HZ carries GB 2312 in seven bits: each octet is the GB 2312 octet minus 0x80.
                    out.write((bytes[0] & 0xff) - 0x80);
                    out.write((bytes[1] & 0xff) - 0x80);
                }
            }
            at += width;
        }
    }

    /** {@code iso2022_kr}: ASCII, and KSC 5601 designated once and shifted in with SO/SI. */
    private static byte[] encodeIso2022Kr(Spec spec, String text, String errors, int[] state, boolean last) {
        CjkTables.Codec euc = CjkTables.get("euc_kr");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        boolean[] designated = {((state[0] >>> 8) & 0xff) == 0xc3};
        boolean[] shifted = {(state[0] & KR_SHIFTED) != 0};
        int at = 0;
        while (at < text.length()) {
            int codePoint = text.codePointAt(at);
            int width = Character.charCount(codePoint);
            String one = text.substring(at, at + width);
            byte[] bytes = codePoint < 0x80 ? null : krBytes(codePoint, euc);
            if (codePoint < 0x80 || bytes != null) {
                krPut(out, one, designated, shifted, euc);
                at += width;
                continue;
            }
            EncodeReply reply = encodeError(spec, text, at, at + width, errors, null);
            if (reply.text() != null) {
                krPut(out, reply.text(), designated, shifted, euc);
            } else {
                out.write(reply.raw(), 0, reply.raw().length);
            }
            at = reply.resume();
        }
        if (shifted[0] && last) {
            out.write(0x0f);
            shifted[0] = false;
        }
        state[0] = 0x42 | ((designated[0] ? 0xc3 : 0x42) << 8) | (shifted[0] ? KR_SHIFTED : 0);
        return out.toByteArray();
    }

    private static byte[] krBytes(int codePoint, CjkTables.Codec euc) {
        byte[] bytes = euc.encode(codePoint);
        return bytes != null && bytes.length == 2 && (bytes[0] & 0xff) >= 0xa1 ? bytes : null;
    }

    private static void krPut(
            ByteArrayOutputStream out,
            String text,
            boolean[] designated,
            boolean[] shifted,
            CjkTables.Codec euc) {
        for (int at = 0; at < text.length(); ) {
            int codePoint = text.codePointAt(at);
            int width = Character.charCount(codePoint);
            if (codePoint < 0x80) {
                if (shifted[0]) {
                    out.write(0x0f);
                    shifted[0] = false;
                }
                out.write(codePoint);
            } else {
                byte[] bytes = krBytes(codePoint, euc);
                if (bytes == null) {
                    out.write('?');
                } else {
                    if (!designated[0]) {
                        out.write(0x1b);
                        out.write('$');
                        out.write(')');
                        out.write('C');
                        designated[0] = true;
                    }
                    if (!shifted[0]) {
                        out.write(0x0e);
                        shifted[0] = true;
                    }
                    out.write((bytes[0] & 0xff) - 0x80);
                    out.write((bytes[1] & 0xff) - 0x80);
                }
            }
            at += width;
        }
    }

    /**
     * One refusal on the encode side: the exception the handler is shown, and its answer routed back
     * through the codec — text as text, octets (which only {@code surrogateescape} answers with) as raw
     * bytes, exactly as {@code multibytecodec_encerror} writes the two shapes.
     */
    private static EncodeReply encodeError(
            Spec spec, String text, int start, int end, String errors, Charset charset) {
        // The reference's error positions count characters, not UTF-16 units, so an astral character
        // is one position wide however many units this runtime stores it in.
        int first = text.codePointCount(0, start);
        int last = first + text.codePointCount(start, end);
        PyRaise failure =
                Slots.unicodeEncode(spec.name(), text, first, last, "illegal multibyte sequence");
        PyObject answer = Slots.call(
                ErrorHandlers.lookup(errors), new PyObject[] {failure.value()}, null);
        PyObject replacement = Slots.getItem(answer, PyInt.of(0));
        int resume = resumePoint(
                "encoding",
                Numbers.longOf(Slots.getItem(answer, PyInt.of(1))),
                text.codePointCount(0, text.length()));
        int units = text.offsetByCodePoints(0, resume);
        if (replacement instanceof PyStr str) {
            return new EncodeReply(str.getValue(), null, units);
        }
        if (replacement instanceof PyBytes bytes) {
            return new EncodeReply(null, bytes.getValue(), units);
        }
        throw Slots.typeError("encode error handler returned wrong type");
    }

    // --- decoding ----------------------------------------------------------------------------

    /** Walk {@code data}, appending to {@code text}; answer where an unfinished tail starts, or -1. */
    private static int decodeInto(
            Spec spec, byte[] data, String errors, boolean last, int[] state, StringBuilder text) {
        return switch (spec.kind()) {
            case STATELESS -> decodeStateless(spec, data, errors, last, text);
            case HZ -> decodeHz(spec, data, errors, last, state, text);
            case ISO2022_JP -> decodeIso2022(spec, data, errors, last, state, text);
            case ISO2022_KR -> decodeIso2022Kr(spec, data, errors, last, state, text);
        };
    }

    private static int decodeStateless(
            Spec spec, byte[] data, String errors, boolean last, StringBuilder text) {
        CjkTables.Codec codec = CjkTables.get(spec.name());
        int size = data.length;
        int at = 0;
        while (at < size) {
            int octet = data[at] & 0xff;
            if ("euc_kr".equals(spec.name()) && octet == 0xa4 && size - at >= 2
                    && (data[at + 1] & 0xff) == 0xd4) {
                // KS X 1001:1998's make-up sequence for a syllable outside the coded set:
                // A4 D4 A4 <choseong> A4 <jungseong> A4 <jongseong>.
                if (size - at < 8) {
                    if (!last) {
                        return at;
                    }
                    at = decodeError(spec, data, at, size,
                            "incomplete multibyte sequence", errors, text);
                    continue;
                }
                String made = eucKrMakeup(data, at);
                if (made == null) {
                    at = decodeError(spec, data, at, at + 1,
                            "illegal multibyte sequence", errors, text);
                } else {
                    text.append(made);
                    at += 8;
                }
                continue;
            }
            if (codec.isSingle(octet)) {
                String one = codec.decode(data, at, 1);
                text.append(one);
                at += 1;
                continue;
            }
            int need = codec.isThree(octet) ? 3 : 2;
            if (codec.isGbLead(octet)) {
                // GB18030's four-byte form: a lead octet followed by a digit octet.
                if (size - at >= 2 && (data[at + 1] & 0xff) >= 0x30
                        && (data[at + 1] & 0xff) <= 0x39) {
                    if (size - at < 4) {
                        if (!last) {
                            return at;
                        }
                        at = decodeError(spec, data, at, size,
                                "incomplete multibyte sequence", errors, text);
                        continue;
                    }
                    String one = codec.gbDecode(data, at);
                    if (one != null) {
                        text.append(one);
                        at += 4;
                    } else {
                        at = decodeError(spec, data, at, at + 1,
                                "illegal multibyte sequence", errors, text);
                    }
                    continue;
                }
            }
            if (size - at < need) {
                if (!last) {
                    return at;
                }
                at = decodeError(spec, data, at, size, "incomplete multibyte sequence", errors, text);
                continue;
            }
            String one = codec.decode(data, at, need);
            if (one != null) {
                text.append(one);
                at += need;
            } else {
                at = decodeError(spec, data, at, at + 1, "illegal multibyte sequence", errors, text);
            }
        }
        return -1;
    }

    /** {@code hz} decoding: ASCII, {@code ~{...~}} GB mode, {@code ~~} for a literal tilde. */
    /**
     * KS X 1001's syllable make-up sequence, the four 0xA4-led pairs the reference's {@code euc_kr}
     * decoder accepts for Hangul syllables the coded set itself does not carry.
     */
    private static String eucKrMakeup(byte[] data, int at) {
        if ((data[at + 2] & 0xff) != 0xa4
                || (data[at + 4] & 0xff) != 0xa4
                || (data[at + 6] & 0xff) != 0xa4) {
            return null;
        }
        int cho = makeUpIndex(EUCKR_CHOSEONG, data[at + 3] & 0xff);
        int jungByte = data[at + 5] & 0xff;
        int jung = jungByte >= 0xbf && jungByte <= 0xd3 ? jungByte - 0xbf : -1;
        int jong;
        if ((data[at + 7] & 0xff) == 0xd4) {
            jong = 0;
        } else {
            jong = makeUpIndex(EUCKR_JONGSEONG, data[at + 7] & 0xff);
        }
        if (cho < 0 || jung < 0 || jong < 0) {
            return null;
        }
        return new String(Character.toChars(0xac00 + cho * 588 + jung * 28 + jong));
    }

    private static int makeUpIndex(int[] table, int octet) {
        if (octet < 0xa1 || octet > 0xbe || table[octet - 0xa1] < 0) {
            return -1;
        }
        return table[octet - 0xa1];
    }

    /** {@code cgk2u_choseong}, indexed by {@code octet - 0xA1}. */
    private static final int[] EUCKR_CHOSEONG = {
        0, 1, -1, 2, -1, -1, 3, 4, 5, -1, -1, -1, -1, -1, -1, -1,
        6, 7, 8, -1, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18,
    };

    /** {@code cgk2u_jongseong}, indexed by {@code octet - 0xA1}. */
    private static final int[] EUCKR_JONGSEONG = {
        1, 2, 3, 4, 5, 6, 7, -1, 8, 9, 10, 11, 12, 13, 14, 15,
        16, 17, -1, 18, 19, 20, 21, 22, -1, 23, 24, 25, 26, 27,
    };

    private static int decodeHz(
            Spec spec, byte[] data, String errors, boolean last, int[] state, StringBuilder text) {
        CjkTables.Codec gb = CjkTables.get("gb2312");
        boolean gbMode = state[0] == 1;
        int size = data.length;
        int at = 0;
        while (at < size) {
            int octet = data[at] & 0xff;
            if (octet == '~') {
                if (at + 1 >= size) {
                    if (!last) {
                        state[0] = gbMode ? 1 : 0;
                        return at;
                    }
                    at = decodeError(spec, data, at, size, "incomplete multibyte sequence", errors, text);
                    continue;
                }
                int next = data[at + 1] & 0xff;
                if (gbMode) {
                    // Inside the shifted state only `~}` is a sequence; `~~`, `~\n` and nested `~{`
                    // are refused as one illegal octet, the tilde.
                    if (next == '}') {
                        gbMode = false;
                        at += 2;
                    } else {
                        at = decodeError(spec, data, at, at + 1, "illegal multibyte sequence", errors, text);
                    }
                    continue;
                }
                if (next == '~') {
                    text.append('~');
                    at += 2;
                } else if (next == '\n') {
                    at += 2;
                } else if (next == '{') {
                    gbMode = true;
                    at += 2;
                } else {
                    at = decodeError(spec, data, at, at + 1, "illegal multibyte sequence", errors, text);
                }
                continue;
            }
            if (!gbMode) {
                if (octet < 0x80) {
                    text.append((char) octet);
                    at += 1;
                } else {
                    at = decodeError(spec, data, at, at + 1, "illegal multibyte sequence", errors, text);
                }
                continue;
            }
            if (size - at < 2) {
                if (!last) {
                    state[0] = 1;
                    return at;
                }
                at = decodeError(spec, data, at, size, "incomplete multibyte sequence", errors, text);
                continue;
            }
            String one = null;
            int first = octet;
            int second = data[at + 1] & 0xff;
            if (first >= 0x21 && first <= 0x7e && second >= 0x21 && second <= 0x7e) {
                byte[] pair = {(byte) (first + 0x80), (byte) (second + 0x80)};
                one = gb.decode(pair, 0, 2);
            }
            if (one != null) {
                text.append(one);
                at += 2;
            } else {
                at = decodeError(spec, data, at, at + 1, "illegal multibyte sequence", errors, text);
            }
        }
        state[0] = gbMode ? 1 : 0;
        return -1;
    }

    /** The escape sequence length the reference scans for before giving up: {@code MAX_ESCSEQLEN}. */
    private static final int MAX_ESCSEQLEN = 16;

    /** Whether an octet ends an escape sequence: {@code A-Z} or {@code @}. */
    private static boolean isEscEnd(int octet) {
        return (octet >= 'A' && octet <= 'Z') || octet == '@';
    }

    /** Whether an octet can open a CJK ISO-2022 escape sequence, as {@code IS_ISO2022ESC}. */
    private static boolean isIso2022Header(int octet) {
        return octet == '(' || octet == ')' || octet == '$' || octet == '.' || octet == '&';
    }

    /** The state bits {@code iso2022_kr} packs alongside its two designations. */
    private static final int KR_SHIFTED = 1 << 16;
    private static final int KR_ESCTHROUGH = 1 << 17;

    /**
     * {@code iso2022_kr} decoding: 7-bit KSC 5601, designated into G0 or G1 and shifted in with
     * SO/SI. The escape walk, the byte classes and the error spans follow {@code iso2022processesc}
     * in the reference: an escape runs up to the first {@code A-Z}/{@code @}, a truncated one waits
     * for more input (or is one incomplete error when final), and an octet after ESC that cannot
     * begin an escape is the ESC itself, with following bytes passed through as Latin-1 until an
     * escape terminator shows up.
     */
    private static int decodeIso2022Kr(
            Spec spec, byte[] data, String errors, boolean last, int[] state, StringBuilder text) {
        CjkTables.Codec euc = CjkTables.get("euc_kr");
        int g0 = state[0] & 0xff;
        int g1 = (state[0] >>> 8) & 0xff;
        boolean shifted = (state[0] & KR_SHIFTED) != 0;
        boolean through = (state[0] & KR_ESCTHROUGH) != 0;
        int size = data.length;
        int at = 0;
        while (at < size) {
            int octet = data[at] & 0xff;
            if (through) {
                text.append((char) octet);
                at += 1;
                if (isEscEnd(octet)) {
                    through = false;
                }
                continue;
            }
            if (octet == 0x1b) {
                int start = at;
                if (start + 1 >= size) {
                    if (!last) {
                        state[0] = g0 | (g1 << 8) | (shifted ? KR_SHIFTED : 0)
                                | (through ? KR_ESCTHROUGH : 0);
                        return start;
                    }
                    at = decodeError(spec, data, at, size,
                            "incomplete multibyte sequence", errors, text);
                    continue;
                }
                int second = data[start + 1] & 0xff;
                if (!isIso2022Header(second)) {
                    // Not an ISO-2022 escape: the ESC stands alone and the octets after it are
                    // passed through as they are until an escape terminator.
                    text.append('\u001b');
                    through = true;
                    at += 1;
                    continue;
                }
                int escLen = 0;
                boolean truncated = false;
                for (int i = 1; i < MAX_ESCSEQLEN; i++) {
                    if (start + i >= size) {
                        truncated = true;
                        break;
                    }
                    if (isEscEnd(data[start + i] & 0xff)) {
                        escLen = i + 1;
                        break;
                    }
                }
                if (truncated) {
                    if (!last) {
                        state[0] = g0 | (g1 << 8) | (shifted ? KR_SHIFTED : 0)
                                | (through ? KR_ESCTHROUGH : 0);
                        return start;
                    }
                    at = decodeError(spec, data, at, size,
                            "incomplete multibyte sequence", errors, text);
                    continue;
                }
                if (escLen == 0) {
                    at = decodeError(spec, data, at, at + 1,
                            "illegal multibyte sequence", errors, text);
                    continue;
                }
                int charset = -1;
                int designation = -1;
                if (escLen == 3) {
                    if (second == '$') {
                        charset = (data[start + 2] & 0xff) | 0x80;
                        designation = 0;
                    } else {
                        charset = data[start + 2] & 0xff;
                        if (second == '(') {
                            designation = 0;
                        } else if (second == ')') {
                            designation = 1;
                        }
                    }
                } else if (escLen == 4 && second == '$') {
                    int third = data[start + 2] & 0xff;
                    charset = (data[start + 3] & 0xff) | 0x80;
                    if (third == '(') {
                        designation = 0;
                    } else if (third == ')') {
                        designation = 1;
                    }
                }
                if (designation < 0 || (charset != 0x42 && charset != 0xc3)) {
                    at = decodeError(spec, data, at, at + escLen,
                            "illegal multibyte sequence", errors, text);
                    continue;
                }
                if (designation == 0) {
                    g0 = charset;
                } else {
                    g1 = charset;
                }
                at += escLen;
                continue;
            }
            if (octet == 0x0e) {
                shifted = true;
                at += 1;
                continue;
            }
            if (octet == 0x0f) {
                shifted = false;
                at += 1;
                continue;
            }
            if (octet == '\n') {
                shifted = false;
                text.append('\n');
                at += 1;
                continue;
            }
            if (octet < 0x20) {
                text.append((char) octet);
                at += 1;
                continue;
            }
            if (octet >= 0x80) {
                at = decodeError(spec, data, at, at + 1,
                        "illegal multibyte sequence", errors, text);
                continue;
            }
            int charset = shifted ? g1 : g0;
            if (charset != 0xc3) {
                if (charset == 0x42) {
                    text.append((char) octet);
                    at += 1;
                } else {
                    at = decodeError(spec, data, at, at + 1,
                            "illegal multibyte sequence", errors, text);
                }
                continue;
            }
            if (size - at < 2) {
                if (!last) {
                    state[0] = g0 | (g1 << 8) | (shifted ? KR_SHIFTED : 0)
                            | (through ? KR_ESCTHROUGH : 0);
                    return at;
                }
                at = decodeError(spec, data, at, size,
                        "incomplete multibyte sequence", errors, text);
                continue;
            }
            int first = octet;
            int pairSecond = data[at + 1] & 0xff;
            String one = null;
            if (first >= 0x21 && first <= 0x7e && pairSecond >= 0x21 && pairSecond <= 0x7e) {
                byte[] pair = {(byte) (first + 0x80), (byte) (pairSecond + 0x80)};
                one = euc.decode(pair, 0, 2);
            }
            if (one != null) {
                text.append(one);
                at += 2;
            } else {
                at = decodeError(spec, data, at, at + 2,
                        "illegal multibyte sequence", errors, text);
            }
        }
        state[0] = g0 | (g1 << 8) | (shifted ? KR_SHIFTED : 0) | (through ? KR_ESCTHROUGH : 0);
        return -1;
    }

    /**
     * One refusal on the decode side: the exception the handler is shown and the text it answers with.
     * The walk resumes where the handler says, not at the end of the range it was shown.
     */
    private static int decodeError(
            Spec spec,
            byte[] data,
            int start,
            int end,
            String reason,
            String errors,
            StringBuilder text) {
        PyRaise failure = Slots.unicodeDecode(spec.name(), data, start, end, reason);
        PyObject answer = Slots.call(
                ErrorHandlers.lookup(errors), new PyObject[] {failure.value()}, null);
        PyObject replacement = Slots.getItem(answer, PyInt.of(0));
        int resume = resumePoint(
                "decoding", Numbers.longOf(Slots.getItem(answer, PyInt.of(1))), data.length);
        if (replacement instanceof PyStr str) {
            text.append(str.getValue());
        } else if (replacement instanceof PyBytes bytes) {
            text.append(new String(bytes.getValue(), java.nio.charset.StandardCharsets.ISO_8859_1));
        }
        return resume;
    }

    /**
     * An error handler's resumption index, checked the way {@code multibytecodec} checks it: a negative
     * index counts from the end of the buffer, and anything outside it is an {@code IndexError} rather
     * than a silent wrap.
     */
    private static int resumePoint(String side, BigInteger answer, int length) {
        if (answer == null) {
            // A handler that answers a position which is not an int — `None` included — gets the
            // refusal the reference words as the tuple shape it expected.
            throw Slots.typeError("%s error handler must return (str, int) tuple", side);
        }
        BigInteger resume = answer.signum() < 0
                ? answer.add(BigInteger.valueOf(length))
                : answer;
        if (resume.signum() < 0 || resume.compareTo(BigInteger.valueOf(length)) > 0) {
            throw Slots.indexError("position %s from error handler out of bounds", answer);
        }
        return resume.intValueExact();
    }

    // --- table-driven stateless codecs -------------------------------------------------------

    /**
     * One flat codec: each code point's canonical bytes come from the table, and the JIS X 0213 and
     * Big5-HKSCS families may hold a base character back until the next character shows whether it
     * forms a base/modifier pair.
     */
    private static byte[] encodeTable(
            Spec spec, String text, String errors, boolean last, String[] leftover) {
        CjkTables.Codec codec = CjkTables.get(spec.name());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String buffer = null;
        int at = 0;
        while (at < text.length()) {
            int codePoint = text.codePointAt(at);
            int width = Character.charCount(codePoint);
            if (buffer != null) {
                int held = buffer.codePointAt(0);
                byte[] pair = codec.pair(held, codePoint);
                if (pair != null) {
                    out.write(pair, 0, pair.length);
                    buffer = null;
                    at += width;
                    continue;
                }
                byte[] heldBytes = codec.encode(held);
                boolean currentOk = codec.encode(codePoint) != null
                        || (codePoint >= 0x80 && codec.isPairBase(codePoint));
                if (!currentOk) {
                    // The reference raises while the base character is still buffered.
                    EncodeReply reply = encodeError(spec, text, at, at + width, errors, null);
                    out.write(heldBytes, 0, heldBytes.length);
                    buffer = null;
                    appendReplacement(codec, out, reply);
                    at = reply.resume();
                    continue;
                }
                out.write(heldBytes, 0, heldBytes.length);
                buffer = null;
                continue;
            }
            if (codePoint >= 0x80 && codec.isPairBase(codePoint) && codec.encode(codePoint) != null) {
                buffer = text.substring(at, at + width);
                at += width;
                continue;
            }
            byte[] bytes = codec.encode(codePoint);
            if (bytes != null) {
                out.write(bytes, 0, bytes.length);
                at += width;
                continue;
            }
            EncodeReply reply = encodeError(spec, text, at, at + width, errors, null);
            appendReplacement(codec, out, reply);
            at = reply.resume();
        }
        if (last && buffer != null) {
            byte[] bytes = codec.encode(buffer.codePointAt(0));
            out.write(bytes, 0, bytes.length);
            buffer = null;
        }
        if (leftover != null) {
            leftover[0] = buffer;
        }
        return out.toByteArray();
    }

    /** Route an encode handler's answer back through the same codec, '?' for what it cannot hold. */
    private static void appendReplacement(
            CjkTables.Codec codec, ByteArrayOutputStream out, EncodeReply reply) {
        if (reply.text() == null) {
            out.write(reply.raw(), 0, reply.raw().length);
            return;
        }
        String text = reply.text();
        for (int at = 0; at < text.length(); ) {
            int codePoint = text.codePointAt(at);
            byte[] bytes = codec.encode(codePoint);
            if (bytes == null) {
                out.write('?');
            } else {
                out.write(bytes, 0, bytes.length);
            }
            at += Character.charCount(codePoint);
        }
    }

    // --- ISO-2022 ----------------------------------------------------------------------------

    /** The planes an ISO-2022 profile can reach, in encoder preference order. */
    private static final int PLANE_ASCII = 0;
    private static final int PLANE_0208 = 1;
    private static final int PLANE_ROMAN = 2;
    private static final int PLANE_0212 = 5;
    private static final int PLANE_KSC = 6;
    private static final int PLANE_GB = 7;
    private static final int PLANE_P1_2000 = 8;
    private static final int PLANE_P1_2004 = 9;
    private static final int PLANE_P2 = 10;
    private static final int PLANE_KANA = 11;

    /** One wide plane: its designation, the table behind it, and whether it uses the 0x8F form. */
    private record IsoPlane(int id, String table, boolean triple) {}

    private static List<IsoPlane> isoPlanes(Spec spec) {
        List<IsoPlane> planes = new java.util.ArrayList<>();
        planes.add(new IsoPlane(PLANE_0208, "euc_jp", false));
        switch (spec.profile()) {
            case "jp_1" -> planes.add(new IsoPlane(PLANE_0212, "euc_jp", true));
            case "jp_2" -> {
                planes.add(new IsoPlane(PLANE_0212, "euc_jp", true));
                planes.add(new IsoPlane(PLANE_KSC, "euc_kr", false));
                planes.add(new IsoPlane(PLANE_GB, "gb2312", false));
            }
            case "jp_3" -> {
                planes.add(new IsoPlane(PLANE_P1_2000, "euc_jisx0213", false));
                planes.add(new IsoPlane(PLANE_P2, "euc_jisx0213", true));
            }
            case "jp_2004" -> {
                planes.add(new IsoPlane(PLANE_P1_2004, "euc_jis_2004", false));
                planes.add(new IsoPlane(PLANE_P2, "euc_jis_2004", true));
            }
            case "jp_ext" -> planes.add(new IsoPlane(PLANE_0212, "euc_jp", true));
            default -> {
            }
        }
        return planes;
    }

    private static boolean isoRoman(Spec spec) {
        return switch (spec.profile()) {
            case "jp_3", "jp_2004" -> false;
            default -> true;
        };
    }

    private static boolean isoKana(Spec spec) {
        return "jp_ext".equals(spec.profile());
    }

    /** The codec whose pair table the JIS X 0213 profiles combine, or null. */
    private static CjkTables.Codec isoPairCodec(Spec spec) {
        return switch (spec.profile()) {
            case "jp_3" -> CjkTables.get("euc_jisx0213");
            case "jp_2004" -> CjkTables.get("euc_jis_2004");
            default -> null;
        };
    }

    private static byte[] isoEscape(int plane) {
        return switch (plane) {
            case PLANE_ROMAN -> new byte[] {0x1b, '(', 'J'};
            case PLANE_KANA -> new byte[] {0x1b, '(', 'I'};
            case PLANE_0208 -> new byte[] {0x1b, '$', 'B'};
            case PLANE_0212 -> new byte[] {0x1b, '$', '(', 'D'};
            case PLANE_KSC -> new byte[] {0x1b, '$', '(', 'C'};
            case PLANE_GB -> new byte[] {0x1b, '$', '(', 'A'};
            case PLANE_P1_2000 -> new byte[] {0x1b, '$', '(', 'O'};
            case PLANE_P1_2004 -> new byte[] {0x1b, '$', '(', 'Q'};
            case PLANE_P2 -> new byte[] {0x1b, '$', '(', 'P'};
            default -> new byte[] {0x1b, '(', 'B'};
        };
    }

    /** Move G0 to {@code want}, writing the escape only when the state is not already there. */
    private static void isoDesignate(ByteArrayOutputStream out, int want, int[] mode) {
        if (mode[0] == want) {
            return;
        }
        byte[] escape = isoEscape(want);
        out.write(escape, 0, escape.length);
        mode[0] = want;
    }

    /** The seven-bit form of one character in one plane, or null when the plane lacks it. */
    private static byte[] isoBytes(CjkTables.Codec codec, boolean triple, int codePoint) {
        byte[] bytes = codec.encode(codePoint);
        if (bytes == null) {
            return null;
        }
        if (triple) {
            if (bytes.length == 3 && (bytes[0] & 0xff) == 0x8f) {
                return new byte[] {(byte) ((bytes[1] & 0xff) - 0x80),
                        (byte) ((bytes[2] & 0xff) - 0x80)};
            }
            return null;
        }
        if (bytes.length == 2 && (bytes[0] & 0xff) >= 0xa1) {
            return new byte[] {(byte) ((bytes[0] & 0xff) - 0x80),
                    (byte) ((bytes[1] & 0xff) - 0x80)};
        }
        return null;
    }

    /** One character through the current G0; false when no supported plane has it. */
    private static boolean isoWrite(Spec spec, ByteArrayOutputStream out, int codePoint, int[] mode) {
        if (codePoint < 0x80) {
            isoDesignate(out, PLANE_ASCII, mode);
            out.write(codePoint);
            return true;
        }
        if (isoRoman(spec) && (codePoint == 0xa5 || codePoint == 0x203e)) {
            isoDesignate(out, PLANE_ROMAN, mode);
            out.write(codePoint == 0xa5 ? 0x5c : 0x7e);
            return true;
        }
        if (isoKana(spec) && codePoint >= 0xff61 && codePoint <= 0xff9f) {
            isoDesignate(out, PLANE_KANA, mode);
            out.write(codePoint - 0xff40);
            return true;
        }
        for (IsoPlane plane : isoPlanes(spec)) {
            byte[] bytes = isoBytes(CjkTables.get(plane.table()), plane.triple(), codePoint);
            if (bytes != null) {
                isoDesignate(out, plane.id(), mode);
                out.write(bytes[0]);
                out.write(bytes[1]);
                return true;
            }
        }
        return false;
    }

    private static boolean isoHasPair(Spec spec, int first, int second) {
        CjkTables.Codec pairs = isoPairCodec(spec);
        return pairs != null && pairs.pair(first, second) != null;
    }

    private static boolean isoEncodable(Spec spec, int codePoint) {
        if (codePoint < 0x80 || (isoRoman(spec)
                && (codePoint == 0xa5 || codePoint == 0x203e))
                || (isoKana(spec) && codePoint >= 0xff61 && codePoint <= 0xff9f)) {
            return true;
        }
        for (IsoPlane plane : isoPlanes(spec)) {
            if (isoBytes(CjkTables.get(plane.table()), plane.triple(), codePoint) != null) {
                return true;
            }
        }
        CjkTables.Codec pairs = isoPairCodec(spec);
        return pairs != null && pairs.isPairBase(codePoint);
    }

    private static void isoWritePair(
            Spec spec, ByteArrayOutputStream out, byte[] euc, int[] mode) {
        boolean triple = euc.length == 3 && (euc[0] & 0xff) == 0x8f;
        int plane = triple
                ? PLANE_P2
                : "jp_3".equals(spec.profile()) ? PLANE_P1_2000 : PLANE_P1_2004;
        isoDesignate(out, plane, mode);
        int first = triple ? 1 : 0;
        out.write((euc[first] & 0xff) - 0x80);
        out.write((euc[first + 1] & 0xff) - 0x80);
    }

    private static byte[] encodeIso2022(
            Spec spec, String text, String errors, int[] state, boolean last, String[] leftover) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int[] mode = {state[0]};
        String buffer = null;
        int at = 0;
        while (at < text.length()) {
            int codePoint = text.codePointAt(at);
            int width = Character.charCount(codePoint);
            if (buffer != null) {
                int held = buffer.codePointAt(0);
                byte[] pair = isoPairCodec(spec) == null
                        ? null
                        : isoPairCodec(spec).pair(held, codePoint);
                if (pair != null) {
                    isoWritePair(spec, out, pair, mode);
                    buffer = null;
                    at += width;
                    continue;
                }
                boolean currentOk = isoEncodable(spec, codePoint);
                if (!currentOk) {
                    EncodeReply reply = encodeError(spec, text, at, at + width, errors, null);
                    isoWrite(spec, out, held, mode);
                    buffer = null;
                    appendIsoReplacement(spec, out, mode, reply);
                    at = reply.resume();
                    continue;
                }
                isoWrite(spec, out, held, mode);
                buffer = null;
                continue;
            }
            CjkTables.Codec pairs = isoPairCodec(spec);
            if (pairs != null && codePoint >= 0x80 && pairs.isPairBase(codePoint)
                    && isoEncodable(spec, codePoint)) {
                buffer = text.substring(at, at + width);
                at += width;
                continue;
            }
            if (isoWrite(spec, out, codePoint, mode)) {
                at += width;
                continue;
            }
            EncodeReply reply = encodeError(spec, text, at, at + width, errors, null);
            appendIsoReplacement(spec, out, mode, reply);
            at = reply.resume();
        }
        if (last && buffer != null) {
            isoWrite(spec, out, buffer.codePointAt(0), mode);
            buffer = null;
        }
        if (last && mode[0] != PLANE_ASCII) {
            isoDesignate(out, PLANE_ASCII, mode);
        }
        if (leftover != null) {
            leftover[0] = buffer;
        }
        state[0] = mode[0];
        return out.toByteArray();
    }

    private static void appendIsoReplacement(
            Spec spec, ByteArrayOutputStream out, int[] mode, EncodeReply reply) {
        if (reply.text() == null) {
            out.write(reply.raw(), 0, reply.raw().length);
            return;
        }
        String text = reply.text();
        for (int at = 0; at < text.length(); ) {
            int codePoint = text.codePointAt(at);
            if (!isoWrite(spec, out, codePoint, mode)) {
                out.write('?');
            }
            at += Character.charCount(codePoint);
        }
    }

    /** Which plane a designation names, or -1 for an unknown one. */
    private static int isoSmallDesignation(Spec spec, int designator) {
        if (designator == 'B') {
            return PLANE_ASCII;
        }
        if (designator == 'J' && isoRoman(spec)) {
            return PLANE_ROMAN;
        }
        if (designator == 'I' && isoKana(spec)) {
            return PLANE_KANA;
        }
        return -1;
    }

    /** Which wide plane one of the {@code ESC $ ...} finals names, or -1. */
    private static int isoWideDesignation(Spec spec, int designator) {
        String profile = spec.profile();
        switch (designator) {
            case 'B' -> {
                return PLANE_0208;
            }
            case '@' -> {
                return "jp_2004".equals(profile) || "jp_3".equals(profile) ? -1 : PLANE_0208;
            }
            case 'D' -> {
                return switch (profile) {
                    case "jp_1", "jp_2", "jp_ext" -> PLANE_0212;
                    default -> -1;
                };
            }
            case 'C' -> {
                return "jp_2".equals(profile) ? PLANE_KSC : -1;
            }
            case 'A' -> {
                return "jp_2".equals(profile) ? PLANE_GB : -1;
            }
            case 'O' -> {
                return "jp_3".equals(profile) ? PLANE_P1_2000 : -1;
            }
            case 'Q' -> {
                return "jp_2004".equals(profile) ? PLANE_P1_2004 : -1;
            }
            case 'P' -> {
                return switch (profile) {
                    case "jp_3", "jp_2004" -> PLANE_P2;
                    default -> -1;
                };
            }
            default -> {
                return -1;
            }
        }
    }

    private static IsoPlane isoWidePlane(Spec spec, int id) {
        for (IsoPlane plane : isoPlanes(spec)) {
            if (plane.id() == id) {
                return plane;
            }
        }
        return switch (id) {
            case PLANE_0212 -> new IsoPlane(PLANE_0212, "euc_jp", true);
            case PLANE_KSC -> new IsoPlane(PLANE_KSC, "euc_kr", false);
            case PLANE_GB -> new IsoPlane(PLANE_GB, "gb2312", false);
            case PLANE_P1_2000 -> new IsoPlane(PLANE_P1_2000, "euc_jisx0213", false);
            case PLANE_P1_2004 -> new IsoPlane(PLANE_P1_2004, "euc_jis_2004", false);
            case PLANE_P2 -> new IsoPlane(PLANE_P2,
                    "jp_3".equals(spec.profile()) ? "euc_jisx0213" : "euc_jis_2004", true);
            default -> new IsoPlane(PLANE_0208, "euc_jp", false);
        };
    }

    private static String isoLookup(IsoPlane plane, int first, int second) {
        CjkTables.Codec codec = CjkTables.get(plane.table());
        if (plane.triple()) {
            byte[] key = {(byte) 0x8f, (byte) (first + 0x80), (byte) (second + 0x80)};
            return codec.decode(key, 0, 3);
        }
        byte[] key = {(byte) (first + 0x80), (byte) (second + 0x80)};
        return codec.decode(key, 0, 2);
    }

    /** One SS2 byte through ISO-2022-JP-2's G2, named by its designator. */
    private static String isoG2(int g2, int octet) {
        if (g2 == 3 || octet < 0x20 || octet > 0x7f) {
            return null;
        }
        if (g2 == 1) {
            return new String(new char[] {(char) (octet + 0x80)});
        }
        if (g2 == 2) {
            int codePoint = CjkTables.latin7()[octet - 0x20];
            return codePoint == 0 ? null : new String(Character.toChars(codePoint));
        }
        // The default half is the identity, which is what `ESC N d` decodes to when G2 was never
        // designated.
        return new String(new char[] {(char) octet});
    }

    private static int decodeIso2022(
            Spec spec, byte[] data, String errors, boolean last, int[] state, StringBuilder text) {
        int mode = state[0];
        int g0 = mode & 0xff;
        int g2 = mode >>> 8;
        int size = data.length;
        int at = 0;
        while (at < size) {
            int octet = data[at] & 0xff;
            if (octet == 0x1b) {
                int[] held = {g0 | (g2 << 8)};
                int next = isoEscapeAt(spec, data, errors, last, text, at, held);
                if (next < 0) {
                    state[0] = held[0];
                    return at;
                }
                g0 = held[0] & 0xff;
                g2 = held[0] >>> 8;
                at = next;
                continue;
            }
            if (g0 == 3) {
                at = decodeError(spec, data, at, at + 1, "illegal multibyte sequence", errors, text);
                continue;
            }
            if (g0 == PLANE_ASCII || g0 == PLANE_ROMAN || g0 == PLANE_KANA) {
                if (octet >= 0x80) {
                    at = decodeError(spec, data, at, at + 1, "illegal multibyte sequence", errors, text);
                    continue;
                }
                if (g0 == PLANE_ROMAN && octet == 0x5c) {
                    text.append('\u00a5');
                } else if (g0 == PLANE_ROMAN && octet == 0x7e) {
                    text.append('\u203e');
                } else if (g0 == PLANE_KANA && octet >= 0x21 && octet <= 0x5f) {
                    text.append((char) (0xff61 + octet - 0x21));
                } else {
                    text.append((char) octet);
                }
                at += 1;
                continue;
            }
            if (octet >= 0x80) {
                at = decodeError(spec, data, at, at + 1, "illegal multibyte sequence", errors, text);
                continue;
            }
            if (size - at < 2) {
                if (!last) {
                    state[0] = g0 | (g2 << 8);
                    return at;
                }
                at = decodeError(spec, data, at, size, "incomplete multibyte sequence", errors, text);
                continue;
            }
            int first = octet;
            int second = data[at + 1] & 0xff;
            if (first < 0x21 || first > 0x7e || second < 0x21 || second > 0x7e) {
                at = decodeError(spec, data, at, at + 2, "illegal multibyte sequence", errors, text);
                continue;
            }
            String one = isoLookup(isoWidePlane(spec, g0), first, second);
            if (one != null) {
                text.append(one);
                at += 2;
            } else {
                at = decodeError(spec, data, at, at + 2, "illegal multibyte sequence", errors, text);
            }
        }
        state[0] = g0 | (g2 << 8);
        return -1;
    }

    /**
     * Handle the escape at {@code at}; answer the next offset, or -1 when the escape is cut short
     * and the whole tail has to wait for more input.
     */
    private static int isoEscapeAt(
            Spec spec, byte[] data, String errors, boolean last, StringBuilder text,
            int at, int[] held) {
        int size = data.length;
        if (at + 1 >= size) {
            if (!last) {
                return -1;
            }
            decodeError(spec, data, at, size, "incomplete multibyte sequence", errors, text);
            return size;
        }
        int second = data[at + 1] & 0xff;
        if (second == '(') {
            if (at + 2 >= size) {
                if (!last) {
                    return -1;
                }
                decodeError(spec, data, at, size, "incomplete multibyte sequence", errors, text);
                return size;
            }
            int id = isoSmallDesignation(spec, data[at + 2] & 0xff);
            if (id >= 0) {
                held[0] = id | (held[0] & ~0xff);
                return at + 3;
            }
            return decodeError(spec, data, at, at + 3, "illegal multibyte sequence", errors, text);
        }
        if (second == '$') {
            if (at + 2 >= size) {
                if (!last) {
                    return -1;
                }
                decodeError(spec, data, at, size, "incomplete multibyte sequence", errors, text);
                return size;
            }
            int third = data[at + 2] & 0xff;
            if (third == '(') {
                if (at + 3 >= size) {
                    if (!last) {
                        return -1;
                    }
                    decodeError(spec, data, at, size, "incomplete multibyte sequence", errors, text);
                    return size;
                }
                int fourth = data[at + 3] & 0xff;
                int id = isoWideDesignation(spec, fourth);
                if (id >= 0) {
                    held[0] = id | (held[0] & ~0xff);
                    return at + 4;
                }
                return decodeError(spec, data, at, at + 4, "illegal multibyte sequence", errors, text);
            }
            int id = isoWideDesignation(spec, third);
            if (id >= 0) {
                held[0] = id | (held[0] & ~0xff);
                return at + 3;
            }
            if ((third >= 'A' && third <= 'Z') || third == '@') {
                return decodeError(spec, data, at, at + 3, "illegal multibyte sequence", errors, text);
            }
            if (!last) {
                return -1;
            }
            decodeError(spec, data, at, size, "incomplete multibyte sequence", errors, text);
            return size;
        }
        boolean jp2 = "jp_2".equals(spec.profile());
        if (second == '.' && jp2) {
            if (at + 2 >= size) {
                if (!last) {
                    return -1;
                }
                decodeError(spec, data, at, size, "incomplete multibyte sequence", errors, text);
                return size;
            }
            int id = switch (data[at + 2] & 0xff) {
                case 'A' -> 1;
                case 'F' -> 2;
                case 'J' -> 3;
                case 'B' -> 0;
                default -> -1;
            };
            if (id >= 0) {
                held[0] = (held[0] & 0xff) | (id << 8);
                return at + 3;
            }
            return decodeError(spec, data, at, at + 3, "illegal multibyte sequence", errors, text);
        }
        if (second == 'N' && jp2) {
            if (at + 2 >= size) {
                if (!last) {
                    return -1;
                }
                decodeError(spec, data, at, size, "incomplete multibyte sequence", errors, text);
                return size;
            }
            String one = isoG2(held[0] >>> 8, data[at + 2] & 0xff);
            if (one == null) {
                return decodeError(spec, data, at + 2, at + 3,
                        "illegal multibyte sequence", errors, text);
            }
            text.append(one);
            return at + 3;
        }
        if (second == '.') {
            if (at + 2 >= size) {
                if (!last) {
                    return -1;
                }
                decodeError(spec, data, at, size, "incomplete multibyte sequence", errors, text);
                return size;
            }
            return decodeError(spec, data, at, at + 3, "illegal multibyte sequence", errors, text);
        }
        // Any other octet after ESC is not a designation: the ESC stands alone and the octet is
        // decoded normally next time round.
        text.append('\u001b');
        return at + 1;
    }
}
