package org.python.core;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.tukaani.xz.ARMThumbOptions;
import org.tukaani.xz.ARMOptions;
import org.tukaani.xz.ArrayCache;
import org.tukaani.xz.CorruptedInputException;
import org.tukaani.xz.DeltaOptions;
import org.tukaani.xz.FilterOptions;
import org.tukaani.xz.FinishableOutputStream;
import org.tukaani.xz.FinishableWrapperOutputStream;
import org.tukaani.xz.IA64Options;
import org.tukaani.xz.LZMA2Options;
import org.tukaani.xz.LZMAInputStream;
import org.tukaani.xz.LZMAOutputStream;
import org.tukaani.xz.PowerPCOptions;
import org.tukaani.xz.SPARCOptions;
import org.tukaani.xz.SingleXZInputStream;
import org.tukaani.xz.UnsupportedOptionsException;
import org.tukaani.xz.X86Options;
import org.tukaani.xz.XZFormatException;
import org.tukaani.xz.XZOutputStream;

/**
 * {@code _lzma}: the C module {@code lzma} is written over, answered with XZ for Java.
 *
 * <p>The three container formats map onto the library's three entry points: XZ onto
 * {@link SingleXZInputStream} and {@link XZOutputStream}, the legacy {@code .lzma} format onto
 * {@link LZMAInputStream} and {@link LZMAOutputStream}, and a raw filter chain onto
 * {@link FilterOptions} stacked in the order the format's grammar fixes. The one place the library's
 * model differs from liblzma's is incremental decoding: XZ for Java decodes a stream chunk at a time,
 * so a truncated prefix of an XZ stream yields no output until the whole LZMA2 chunk has arrived,
 * where liblzma's range decoder produces bytes as they come. The decompressor here therefore
 * re-decodes the input accumulated so far and hands back the slices {@code max_length} asks for; the
 * named deviation is that a stream cut in the middle of its first LZMA2 chunk cannot answer a bounded
 * read with partial output. See {@code docs/plan/hard-walls-and-deviations.md}.
 */
final class LzmaModule {

    static final int FORMAT_AUTO = 0;
    static final int FORMAT_XZ = 1;
    static final int FORMAT_ALONE = 2;
    static final int FORMAT_RAW = 3;

    static final int CHECK_NONE = 0;
    static final int CHECK_CRC32 = 1;
    static final int CHECK_CRC64 = 4;
    static final int CHECK_SHA256 = 10;
    static final int CHECK_ID_MAX = 15;
    static final int CHECK_UNKNOWN = 16;

    static final long FILTER_LZMA1 = 0x4000000000000001L;
    static final int FILTER_LZMA2 = 0x21;
    static final int FILTER_DELTA = 0x03;
    static final int FILTER_X86 = 0x04;
    static final int FILTER_POWERPC = 0x05;
    static final int FILTER_IA64 = 0x06;
    static final int FILTER_ARM = 0x07;
    static final int FILTER_ARMTHUMB = 0x08;
    static final int FILTER_SPARC = 0x09;

    static final int MF_HC3 = 0x03;
    static final int MF_HC4 = 0x04;
    static final int MF_BT2 = 0x12;
    static final int MF_BT3 = 0x13;
    static final int MF_BT4 = 0x14;

    static final int MODE_FAST = 1;
    static final int MODE_NORMAL = 2;

    static final int PRESET_DEFAULT = 6;
    static final long PRESET_EXTREME = 1L << 31;

    static final int DICT_SIZE_DEFAULT = 1 << 23;

    private static final byte[] EMPTY = new byte[0];
    private static final ArrayCache CACHE = ArrayCache.getDefaultCache();

    /** What liblzma's {@code LZMA_FORMAT_ERROR} reads as in {@code _lzma}'s message table. */
    private static final String FORMAT_ERROR = "Input format not supported by decoder";

    private LzmaModule() {
    }

    static PyModule newModule() {
        PyModule module = new PyModule("_lzma");
        PyRuntime.markBuiltIn(module, "_lzma");
        module.set("LZMAError", ExceptionTypes.LZMA_ERROR);
        module.set("LZMACompressor", PyType.LZMA_COMPRESSOR);
        module.set("LZMADecompressor", PyType.LZMA_DECOMPRESSOR);
        module.set("FORMAT_AUTO", PyInt.of(FORMAT_AUTO));
        module.set("FORMAT_XZ", PyInt.of(FORMAT_XZ));
        module.set("FORMAT_ALONE", PyInt.of(FORMAT_ALONE));
        module.set("FORMAT_RAW", PyInt.of(FORMAT_RAW));
        module.set("CHECK_NONE", PyInt.of(CHECK_NONE));
        module.set("CHECK_CRC32", PyInt.of(CHECK_CRC32));
        module.set("CHECK_CRC64", PyInt.of(CHECK_CRC64));
        module.set("CHECK_SHA256", PyInt.of(CHECK_SHA256));
        module.set("CHECK_ID_MAX", PyInt.of(CHECK_ID_MAX));
        module.set("CHECK_UNKNOWN", PyInt.of(CHECK_UNKNOWN));
        module.set("FILTER_LZMA1", PyInt.of(FILTER_LZMA1));
        module.set("FILTER_LZMA2", PyInt.of(FILTER_LZMA2));
        module.set("FILTER_DELTA", PyInt.of(FILTER_DELTA));
        module.set("FILTER_X86", PyInt.of(FILTER_X86));
        module.set("FILTER_POWERPC", PyInt.of(FILTER_POWERPC));
        module.set("FILTER_IA64", PyInt.of(FILTER_IA64));
        module.set("FILTER_ARM", PyInt.of(FILTER_ARM));
        module.set("FILTER_ARMTHUMB", PyInt.of(FILTER_ARMTHUMB));
        module.set("FILTER_SPARC", PyInt.of(FILTER_SPARC));
        module.set("MF_HC3", PyInt.of(MF_HC3));
        module.set("MF_HC4", PyInt.of(MF_HC4));
        module.set("MF_BT2", PyInt.of(MF_BT2));
        module.set("MF_BT3", PyInt.of(MF_BT3));
        module.set("MF_BT4", PyInt.of(MF_BT4));
        module.set("MODE_FAST", PyInt.of(MODE_FAST));
        module.set("MODE_NORMAL", PyInt.of(MODE_NORMAL));
        module.set("PRESET_DEFAULT", PyInt.of(PRESET_DEFAULT));
        module.set("PRESET_EXTREME", PyInt.of(PRESET_EXTREME));
        module.set(
                "is_check_supported",
                new PyNativeFunction("is_check_supported", LzmaModule::isCheckSupported));
        module.set(
                "_encode_filter_properties",
                new PyNativeFunction(
                        "_encode_filter_properties", LzmaModule::encodeFilterProperties));
        module.set(
                "_decode_filter_properties",
                new PyNativeFunction(
                        "_decode_filter_properties", LzmaModule::decodeFilterProperties));
        Compressor.members();
        Decompressor.members();
        return module;
    }

    static boolean constructs(PyType type) {
        return type == PyType.LZMA_COMPRESSOR || type == PyType.LZMA_DECOMPRESSOR;
    }

    static PyObject constructWithType(PyType type, PyObject[] args, String[] kwNames) {
        if (type == PyType.LZMA_COMPRESSOR) {
            return Compressor.build(type, args, kwNames);
        }
        return Decompressor.build(type, args, kwNames);
    }

    // --- module-level functions ----------------------------------------------------------------

    private static PyObject isCheckSupported(PyObject[] args, String[] kwNames) {
        Arguments.exactlyOne("is_check_supported", args, kwNames);
        BigInteger value = Numbers.asIndex(args[0]);
        return PyBool.of(
                value.equals(BigInteger.valueOf(CHECK_NONE))
                        || value.equals(BigInteger.valueOf(CHECK_CRC32))
                        || value.equals(BigInteger.valueOf(CHECK_CRC64))
                        || value.equals(BigInteger.valueOf(CHECK_SHA256)));
    }

    private static PyObject encodeFilterProperties(PyObject[] args, String[] kwNames) {
        Arguments.exactlyOne("_encode_filter_properties", args, kwNames);
        Spec spec = Spec.parse(args[0]);
        return PyBytes.of(spec.encodeProperties());
    }

    private static PyObject decodeFilterProperties(PyObject[] args, String[] kwNames) {
        Arguments.between("_decode_filter_properties", args, kwNames, 2, 2);
        PyObject[] values =
                Arguments.fill(
                        "_decode_filter_properties",
                        args,
                        kwNames,
                        new String[] {"filter_id", "encoded_filter_properties"},
                        new PyObject[] {null, null});
        if (values[0] == null) {
            throw Slots.typeError(
                    "_decode_filter_properties() missing required argument 'filter_id' (pos 1)");
        }
        if (values[1] == null) {
            throw Slots.typeError(
                    "_decode_filter_properties() missing required argument"
                            + " 'encoded_filter_properties' (pos 2)");
        }
        BigInteger id = Numbers.asIndex(values[0]);
        byte[] props = PyMemoryView.bufferOctets(values[1]);
        return decodeProperties(id, props);
    }

    static PyDict decodeProperties(BigInteger id, byte[] props) {
        PyDict answer = PyDict.empty();
        answer.put(PyStr.of("id"), PyInt.of(id));
        if (id.equals(BigInteger.valueOf(FILTER_LZMA1))) {
            if (props.length != 5 || (props[0] & 0xFF) >= 225) {
                throw lzmaError("Invalid or unsupported options");
            }
            int byteValue = props[0] & 0xFF;
            answer.put(PyStr.of("lc"), PyInt.of(byteValue % 9));
            answer.put(PyStr.of("lp"), PyInt.of((byteValue / 9) % 5));
            answer.put(PyStr.of("pb"), PyInt.of(byteValue / 45));
            answer.put(PyStr.of("dict_size"), PyInt.of(readLittle(props, 1)));
        } else if (id.equals(BigInteger.valueOf(FILTER_LZMA2))) {
            if (props.length != 1 || (props[0] & 0xFF) > 40) {
                throw lzmaError("Invalid or unsupported options");
            }
            int prop = props[0] & 0xFF;
            long dict =
                    prop == 40
                            ? 0xFFFFFFFFL
                            : (long) ((2 | (prop & 1)) << (prop / 2 + 11));
            answer.put(PyStr.of("dict_size"), PyInt.of(dict));
        } else if (id.equals(BigInteger.valueOf(FILTER_DELTA))) {
            if (props.length != 1) {
                throw lzmaError("Invalid or unsupported options");
            }
            answer.put(PyStr.of("dist"), PyInt.of((props[0] & 0xFF) + 1));
        } else if (isBcj(id.longValue())) {
            if (props.length == 0) {
                return answer;
            }
            if (props.length != 4) {
                throw lzmaError("Invalid or unsupported options");
            }
            answer.put(PyStr.of("start_offset"), PyInt.of(readLittle(props, 0)));
        } else {
            throw Slots.valueError("Invalid filter ID: %d", id.longValue());
        }
        return answer;
    }

    // --- LZMACompressor ------------------------------------------------------------------------

    static final class Compressor extends PyObject {

        private static Members members;

        private int format = FORMAT_XZ;
        private int check = -1;
        private int checkType = CHECK_CRC64;
        private BigInteger preset;
        private Filters filters;
        private final ByteArrayOutputStream pending = new ByteArrayOutputStream();
        private boolean flushed;

        private Compressor(PyType type) {
            super(type);
        }

        static Members members() {
            if (members == null) {
                members = Members.of(PyType.LZMA_COMPRESSOR)
                        .addClassNamed("__new__", Compressor::newRow)
                        .add("__init__", (self, args, kw) -> ((Compressor) self).init(args, kw))
                        .add("compress", (self, args, kw) -> ((Compressor) self).compress(args, kw))
                        .add("flush", (self, args, kw) -> ((Compressor) self).flush(args, kw))
                        .add("__reduce__", Compressor::reduce);
            }
            return members;
        }

        @Override
        public PyObject getAttr(String name) {
            return Members.find(this, name);
        }

        static PyObject build(PyType type, PyObject[] args, String[] kwNames) {
            Compressor compressor = new Compressor(type);
            compressor.init(args, kwNames);
            return compressor;
        }

        private static PyObject newRow(PyObject kind, PyObject[] args, String[] kwNames) {
            PyType type = kind instanceof PyType given ? given : PyType.LZMA_COMPRESSOR;
            if (args.length > 0 && args[0] == type) {
                args = Arrays.copyOfRange(args, 1, args.length);
            }
            return build(type, args, kwNames);
        }

        private PyObject init(PyObject[] args, String[] kwNames) {
            int positional = Arguments.positional(args, kwNames);
            if (positional > 4) {
                throw Slots.typeError(
                        "LZMACompressor() takes at most 4 arguments (%d given)", positional);
            }
            PyObject[] values =
                    Arguments.fill(
                            "LZMACompressor",
                            args,
                            kwNames,
                            new String[] {"format", "check", "preset", "filters"},
                            new PyObject[] {
                                PyInt.of(FORMAT_XZ), PyInt.of(-1), PyNone.INSTANCE, PyNone.INSTANCE
                            });
            int chosenFormat = (int) Numbers.clipped(values[0]);
            if (chosenFormat < FORMAT_XZ || chosenFormat > FORMAT_RAW) {
                throw Slots.valueError("Invalid container format: %d", chosenFormat);
            }
            int chosenCheck = (int) Numbers.clipped(values[1]);
            BigInteger chosenPreset = optionalIndex(values[2]);
            Filters chosenFilters = Filters.parse(values[3]);

            if (chosenPreset != null && chosenFilters != null) {
                throw Slots.valueError("Cannot specify both preset and filters");
            }
            if (chosenPreset != null) {
                validatePreset(chosenPreset);
            }
            if (chosenFormat == FORMAT_XZ) {
                this.checkType = xzCheckType(chosenCheck);
                if (chosenFilters != null) {
                    chosenFilters.requireXz();
                }
            } else {
                if (chosenCheck != -1 && chosenCheck != CHECK_NONE) {
                    throw Slots.valueError(
                            "Integrity checks are only supported by FORMAT_XZ");
                }
                if (chosenFormat == FORMAT_ALONE && chosenFilters != null) {
                    chosenFilters.requireSingleLzma1();
                }
                if (chosenFormat == FORMAT_RAW && chosenFilters == null) {
                    throw Slots.valueError("Must specify filters for FORMAT_RAW");
                }
            }
            this.format = chosenFormat;
            this.check = chosenCheck;
            this.preset = chosenPreset;
            this.filters = chosenFilters;
            this.pending.reset();
            this.flushed = false;
            return PyNone.INSTANCE;
        }

        private PyObject compress(PyObject[] args, String[] kwNames) {
            Arguments.exactlyOne("LZMACompressor.compress()", args, kwNames);
            if (flushed) {
                throw Slots.valueError("Compressor has been flushed");
            }
            pending.writeBytes(PyMemoryView.bufferOctets(args[0]));
            return PyBytes.of(EMPTY);
        }

        private PyObject flush(PyObject[] args, String[] kwNames) {
            Arguments.none("LZMACompressor.flush()", args, kwNames);
            if (flushed) {
                throw Slots.valueError("Repeated call to flush()");
            }
            flushed = true;
            return PyBytes.of(encode(pending.toByteArray(), format, checkType, preset, filters));
        }

        private static PyObject reduce(PyObject self, PyObject[] args, String[] kwNames) {
            throw Slots.typeError("cannot pickle '%s' object", self.getType().filedName());
        }
    }

    // --- LZMADecompressor ----------------------------------------------------------------------

    static final class Decompressor extends PyObject {

        private static Members members;

        private int format = FORMAT_AUTO;
        private int memLimitKiB = -1;
        private Filters filters;

        private byte[] input = EMPTY;
        private int decodedLength = -1;
        private Result result;
        private int emitted;
        private boolean failed;
        private boolean eof;
        private int check = CHECK_UNKNOWN;
        private byte[] unused = EMPTY;

        private Decompressor(PyType type) {
            super(type);
        }

        static Members members() {
            if (members == null) {
                members = Members.of(PyType.LZMA_DECOMPRESSOR)
                        .addClassNamed("__new__", Decompressor::newRow)
                        .add("__init__", (self, args, kw) -> ((Decompressor) self).init(args, kw))
                        .add(
                                "decompress",
                                (self, args, kw) -> ((Decompressor) self).decompress(args, kw))
                        .add("__reduce__", Decompressor::reduce);
            }
            return members;
        }

        @Override
        public PyObject getAttr(String name) {
            switch (name) {
                case "eof":
                    return PyBool.of(eof);
                case "needs_input":
                    return PyBool.of(!eof && result != null && emitted >= result.output.length);
                case "unused_data":
                    return PyBytes.of(unused);
                case "check":
                    return PyInt.of(check);
                default:
                    return Members.find(this, name);
            }
        }

        static PyObject build(PyType type, PyObject[] args, String[] kwNames) {
            Decompressor decompressor = new Decompressor(type);
            decompressor.init(args, kwNames);
            return decompressor;
        }

        private static PyObject newRow(PyObject kind, PyObject[] args, String[] kwNames) {
            PyType type = kind instanceof PyType given ? given : PyType.LZMA_DECOMPRESSOR;
            if (args.length > 0 && args[0] == type) {
                args = Arrays.copyOfRange(args, 1, args.length);
            }
            return build(type, args, kwNames);
        }

        private PyObject init(PyObject[] args, String[] kwNames) {
            int positional = Arguments.positional(args, kwNames);
            if (positional > 3) {
                throw Slots.typeError(
                        "LZMADecompressor() takes at most 3 arguments (%d given)", positional);
            }
            PyObject[] values =
                    Arguments.fill(
                            "LZMADecompressor",
                            args,
                            kwNames,
                            new String[] {"format", "memlimit", "filters"},
                            new PyObject[] {
                                PyInt.of(FORMAT_AUTO), PyNone.INSTANCE, PyNone.INSTANCE
                            });
            int chosenFormat = (int) Numbers.clipped(values[0]);
            if (chosenFormat < FORMAT_AUTO || chosenFormat > FORMAT_RAW) {
                throw Slots.valueError("Invalid container format: %d", chosenFormat);
            }
            long limitBytes = optionalLimit(values[1]);
            Filters chosenFilters = Filters.parse(values[2]);
            if (chosenFormat == FORMAT_RAW) {
                if (limitBytes != -1) {
                    throw Slots.valueError("Cannot specify a memory limit with FORMAT_RAW");
                }
                if (chosenFilters == null) {
                    throw Slots.valueError("Must specify filters for FORMAT_RAW");
                }
                chosenFilters.requireRawDecoder();
            } else if (chosenFilters != null) {
                throw Slots.valueError("Can only specify a custom filter chain with FORMAT_RAW");
            }
            this.format = chosenFormat;
            this.memLimitKiB = limitBytes < 0 ? -1 : (int) Math.min((limitBytes + 1023) / 1024, Integer.MAX_VALUE);
            this.filters = chosenFilters;
            this.input = EMPTY;
            this.decodedLength = -1;
            this.result = null;
            this.emitted = 0;
            this.failed = false;
            this.eof = false;
            this.check = CHECK_UNKNOWN;
            this.unused = EMPTY;
            return PyNone.INSTANCE;
        }

        private PyObject decompress(PyObject[] args, String[] kwNames) {
            int positional = Arguments.positional(args, kwNames);
            if (positional < 1) {
                throw Slots.typeError(
                        "decompress() missing required argument 'data' (pos 1)");
            }
            if (args.length > 2) {
                throw Slots.typeError(
                        "decompress() takes at most 2 arguments (%d given)", args.length);
            }
            PyObject[] values =
                    Arguments.fill(
                            "decompress",
                            args,
                            kwNames,
                            new String[] {"data", "max_length"},
                            new PyObject[] {null, PyInt.of(-1)});
            byte[] data = PyMemoryView.bufferOctets(values[0]);
            long maxLength = values[1] == null ? -1 : Numbers.asIndex(values[1]).longValue();

            if (failed) {
                throw lzmaError("Internal error");
            }
            if (eof) {
                throw PyRaise.raise(ExceptionTypes.EOF_ERROR, "End of stream already reached");
            }
            if (data.length != 0) {
                input = concat(input, data);
            }
            if (input.length != decodedLength) {
                result = decode();
                decodedLength = input.length;
            }
            byte[] output = result == null ? EMPTY : result.output;
            int available = output.length - emitted;
            int take = maxLength < 0 ? available : (int) Math.min(available, maxLength);
            byte[] answer = Arrays.copyOfRange(output, emitted, emitted + take);
            emitted += take;
            if (result != null && result.ended) {
                unused = Arrays.copyOfRange(input, result.consumed, input.length);
                check = result.checkType;
                eof = emitted >= output.length;
            }
            return PyBytes.of(answer);
        }

        private Result decode() {
            if (input.length == 0) {
                return new Result(EMPTY, false, 0, CHECK_UNKNOWN);
            }
            int kind = format;
            if (kind == FORMAT_AUTO) {
                kind = (input[0] & 0xFF) == 0xFD ? FORMAT_XZ : FORMAT_ALONE;
            }
            ByteArrayInputStream source = new ByteArrayInputStream(input);
            ByteArrayOutputStream sink = new ByteArrayOutputStream();
            String problem;
            if (kind == FORMAT_ALONE) {
                problem = Filters.aloneHeaderProblem(input);
            } else if (kind == FORMAT_RAW) {
                problem = Filters.rawStartProblem(input, filters);
            } else {
                problem = null;
            }
            if (problem != null) {
                // liblzma rejects these headers before it builds a decoder, and the stream stays
                // unusable afterwards, which is what the reference reports on the next call.
                failed = true;
                check = CHECK_NONE;
                throw lzmaError(problem);
            }
            InputStream stream;
            try {
                if (kind == FORMAT_XZ) {
                    SingleXZInputStream xz = new SingleXZInputStream(source, memLimitKiB);
                    drain(xz, sink);
                    return new Result(
                            sink.toByteArray(), true, source.available() == 0 ? input.length : input.length - source.available(), xz.getCheckType());
                }
                if (kind == FORMAT_ALONE) {
                    stream = new LZMAInputStream(source, memLimitKiB);
                    drain(stream, sink);
                    return new Result(
                            sink.toByteArray(), true, input.length - source.available(), CHECK_NONE);
                }
                stream = filters.decodeStream(source);
                drain(stream, sink);
                return new Result(
                        sink.toByteArray(), true, input.length - source.available(), CHECK_NONE);
            } catch (EOFException e) {
                // The input stops in the middle of the stream: what has been decoded so far is the
                // answer, and the caller may bring more.
                return new Result(sink.toByteArray(), false, 0, CHECK_UNKNOWN);
            } catch (XZFormatException e) {
                // Data that does not start with the XZ magic is what liblzma reports as a format
                // error rather than as corrupt data.
                failed = true;
                check = CHECK_NONE;
                throw lzmaError(FORMAT_ERROR);
            } catch (CorruptedInputException | UnsupportedOptionsException e) {
                failed = true;
                check = CHECK_NONE;
                throw lzmaError(e.getMessage() == null ? "Corrupt input data" : e.getMessage());
            } catch (IOException e) {
                failed = true;
                check = CHECK_NONE;
                throw lzmaError("Corrupt input data");
            }
        }

        private static PyObject reduce(PyObject self, PyObject[] args, String[] kwNames) {
            throw Slots.typeError("cannot pickle '%s' object", self.getType().filedName());
        }
    }

    private record Result(byte[] output, boolean ended, int consumed, int checkType) {}

    // --- filter chains -------------------------------------------------------------------------

    /** One entry of a filter chain: {@code {"id": ..., "dict_size": ..., ...}}. */
    static final class Spec {

        long id;
        BigInteger preset;
        BigInteger dictSize;
        int lc = -1;
        int lp = -1;
        int pb = -1;
        int mode = -1;
        int niceLen = -1;
        int mf = -1;
        int depth = -1;
        int dist = 1;
        boolean hasStartOffset;
        long startOffset;

        static Spec parse(PyObject value) {
            PyObject specifier = value;
            if (!(specifier instanceof PyDict)) {
                if (specifier instanceof PyStr) {
                    throw Slots.typeError("string indices must be integers, not 'str'");
                }
                throw Slots.typeError("Filter specifier must be a dict or dict-like object");
            }
            PyDict dict = (PyDict) specifier;
            PyObject idValue = dict.get(PyStr.of("id"));
            if (idValue == null) {
                throw Slots.valueError("Filter specifier must have an \"id\" entry");
            }
            Spec spec = new Spec();
            spec.id = vli(idValue);
            if (spec.id == FILTER_LZMA1 || spec.id == FILTER_LZMA2) {
                spec.preset = optionalKey(dict, "preset");
                spec.dictSize = optionalKey(dict, "dict_size");
                spec.lc = intKey(dict, "lc");
                spec.lp = intKey(dict, "lp");
                spec.pb = intKey(dict, "pb");
                spec.mode = intKey(dict, "mode");
                spec.niceLen = intKey(dict, "nice_len");
                spec.mf = intKey(dict, "mf");
                spec.depth = intKey(dict, "depth");
                spec.requireKeys(dict, "id", "preset", "dict_size", "lc", "lp", "pb", "mode",
                        "nice_len", "mf", "depth");
                if (spec.preset != null) {
                    validatePreset(spec.preset);
                }
            } else if (spec.id == FILTER_DELTA) {
                int distance = intKey(dict, "dist");
                if (distance >= 0) {
                    // liblzma accepts distances 1..256 only; anything else is rejected before the
                    // encoder is ever built.
                    if (distance < 1 || distance > 256) {
                        throw lzmaError("Invalid or unsupported options");
                    }
                    spec.dist = distance;
                }
                spec.requireKeys(dict, "id", "dist");
            } else if (isBcj(spec.id)) {
                PyObject offset = dict.get(PyStr.of("start_offset"));
                if (offset != null) {
                    spec.startOffset = uint32(offset);
                    spec.hasStartOffset = true;
                }
                spec.requireKeys(dict, "id", "start_offset");
            } else {
                throw Slots.valueError("Invalid filter ID: %d", spec.id);
            }
            return spec;
        }

        private void requireKeys(PyDict dict, String... allowed) {
            for (PyObject key : dict.keys()) {
                if (!(key instanceof PyStr text)) {
                    throw Slots.valueError("Invalid filter specifier");
                }
                boolean known = false;
                for (String name : allowed) {
                    if (name.equals(text.getValue())) {
                        known = true;
                        break;
                    }
                }
                if (!known) {
                    throw Slots.valueError("Invalid filter specifier");
                }
            }
        }

        private static BigInteger optionalKey(PyDict dict, String name) {
            PyObject value = dict.get(PyStr.of(name));
            return value == null || value == PyNone.INSTANCE ? null : Numbers.asIndex(value);
        }

        private static int intKey(PyDict dict, String name) {
            PyObject value = dict.get(PyStr.of(name));
            if (value == null || value == PyNone.INSTANCE) {
                return -1;
            }
            long number = uint32(value);
            if (number > Integer.MAX_VALUE) {
                throw lzmaError("Invalid or unsupported options");
            }
            return (int) number;
        }

        private boolean isLzma1() {
            return id == FILTER_LZMA1;
        }

        private boolean isLzma2() {
            return id == FILTER_LZMA2;
        }

        /** The encoder/decoder options for an LZMA1 or LZMA2 filter. */
        LZMA2Options lzmaOptions() {
            try {
                LZMA2Options options = new LZMA2Options();
                if (preset != null) {
                    options.setPreset((int) (preset.longValue() & 0x7FFFFFFFL));
                    if ((preset.longValue() & PRESET_EXTREME) != 0) {
                        extreme(options);
                    }
                }
                if (dictSize != null) {
                    options.setDictSize((int) dictSize.longValue());
                }
                if (lc >= 0) {
                    options.setLc(lc);
                }
                if (lp >= 0) {
                    options.setLp(lp);
                }
                if (pb >= 0) {
                    options.setPb(pb);
                }
                if (mode >= 0) {
                    options.setMode(mode);
                }
                if (niceLen >= 0) {
                    options.setNiceLen(niceLen);
                }
                if (mf >= 0) {
                    options.setMatchFinder(mf);
                }
                if (depth >= 0) {
                    options.setDepthLimit(depth);
                }
                return options;
            } catch (UnsupportedOptionsException e) {
                throw lzmaError("Invalid or unsupported options");
            }
        }

        /** The dictionary size an LZMA1 filter announces, for {@code LZMAInputStream}. */
        int dictSizeBytes() {
            return dictSize == null ? DICT_SIZE_DEFAULT : (int) dictSize.longValue();
        }

        byte[] encodeProperties() {
            if (isLzma1()) {
                LZMA2Options options = lzmaOptions();
                byte[] props = new byte[5];
                props[0] =
                        (byte)
                                ((options.getPb() * 5 + options.getLp()) * 9
                                        + options.getLc());
                writeLittle(props, 1, options.getDictSize());
                return props;
            }
            if (isLzma2()) {
                return new byte[] {(byte) lzma2Property(lzmaOptions().getDictSize())};
            }
            if (id == FILTER_DELTA) {
                return new byte[] {(byte) (dist - 1)};
            }
            if (isBcj(id)) {
                if (!hasStartOffset) {
                    return EMPTY;
                }
                byte[] props = new byte[4];
                writeLittle(props, 0, startOffset);
                return props;
            }
            throw lzmaError("Invalid or unsupported options");
        }

        FilterOptions decoderOptions() {
            try {
                if (isLzma2()) {
                    LZMA2Options options = new LZMA2Options();
                    if (dictSize != null) {
                        options.setDictSize((int) dictSize.longValue());
                    } else if (preset != null) {
                        options.setDictSize(presetDictSize(preset.longValue()));
                    }
                    return options;
                }
                if (id == FILTER_DELTA) {
                    return new DeltaOptions(dist);
                }
                return bcjOptions();
            } catch (UnsupportedOptionsException e) {
                throw lzmaError("Invalid or unsupported options");
            }
        }

        private FilterOptions bcjOptions() {
            try {
                if (id == FILTER_X86) {
                    X86Options options = new X86Options();
                    if (hasStartOffset) {
                        options.setStartOffset((int) startOffset);
                    }
                    return options;
                }
                if (id == FILTER_POWERPC) {
                    PowerPCOptions options = new PowerPCOptions();
                    if (hasStartOffset) {
                        options.setStartOffset((int) startOffset);
                    }
                    return options;
                }
                if (id == FILTER_IA64) {
                    IA64Options options = new IA64Options();
                    if (hasStartOffset) {
                        options.setStartOffset((int) startOffset);
                    }
                    return options;
                }
                if (id == FILTER_ARM) {
                    ARMOptions options = new ARMOptions();
                    if (hasStartOffset) {
                        options.setStartOffset((int) startOffset);
                    }
                    return options;
                }
                if (id == FILTER_ARMTHUMB) {
                    ARMThumbOptions options = new ARMThumbOptions();
                    if (hasStartOffset) {
                        options.setStartOffset((int) startOffset);
                    }
                    return options;
                }
                SPARCOptions options = new SPARCOptions();
                if (hasStartOffset) {
                    options.setStartOffset((int) startOffset);
                }
                return options;
            } catch (UnsupportedOptionsException e) {
                throw lzmaError("Invalid or unsupported options");
            }
        }

        FilterOptions encoderOptions() {
            return isLzma1() || isLzma2() ? lzmaOptions() : decoderOptions();
        }
    }

    /** A parsed {@code filters=} argument. */
    static final class Filters {

        private final Spec[] specs;

        private Filters(Spec[] specs) {
            this.specs = specs;
        }

        static Filters parse(PyObject value) {
            if (value == null || value == PyNone.INSTANCE) {
                return null;
            }
            if (value instanceof PyDict) {
                throw Slots.typeError("dict is not a sequence");
            }
            int length = (int) Numbers.asIndex(Slots.length(value)).longValue();
            List<Spec> specs = new ArrayList<>(length);
            for (int i = 0; i < length; i++) {
                specs.add(Spec.parse(Slots.getItem(value, PyInt.of(i))));
            }
            return new Filters(specs.toArray(new Spec[0]));
        }

        void requireXz() {
            if (specs.length == 0 || !specs[specs.length - 1].isLzma2()) {
                throw Slots.valueError(
                        "Invalid filter chain for FORMAT_XZ: the last filter must be LZMA2");
            }
        }

        void requireSingleLzma1() {
            if (specs.length != 1 || !specs[0].isLzma1()) {
                throw Slots.valueError(
                        "Invalid filter chain for FORMAT_ALONE:"
                                + " the filter chain must be a single LZMA1 filter");
            }
        }

        void requireRawDecoder() {
            if (specs.length == 0 || !(specs[specs.length - 1].isLzma2()
                    || specs[specs.length - 1].isLzma1())) {
                throw Slots.valueError(
                        "Invalid filter chain: the last filter must be LZMA1 or LZMA2");
            }
        }

        InputStream decodeStream(ByteArrayInputStream source) throws IOException {
            Spec last = specs[specs.length - 1];
            InputStream stream;
            if (last.isLzma1()) {
                int props =
                        (last.pb < 0 ? 2 : last.pb) * 5 * 9
                                + (last.lp < 0 ? 0 : last.lp) * 9
                                + (last.lc < 0 ? 3 : last.lc);
                stream = new LZMAInputStream(source, -1, (byte) props, last.dictSizeBytes());
            } else {
                stream = last.decoderOptions().getInputStream(source, CACHE);
            }
            for (int i = specs.length - 2; i >= 0; i--) {
                stream = specs[i].decoderOptions().getInputStream(stream, CACHE);
            }
            return stream;
        }

        FilterOptions[] encoderChain() {
            FilterOptions[] chain = new FilterOptions[specs.length];
            for (int i = 0; i < specs.length; i++) {
                chain[i] = specs[i].encoderOptions();
            }
            return chain;
        }

        /**
         * Whether an LZMA properties byte describes a chain no liblzma build can decode:
         * {@code props >= 9 * 5 * 5} is out of range, and {@code lc + lp > 4} is a lc/lp pair the
         * reference refuses before it builds a decoder.
         */
        private static boolean badProperties(int props) {
            if (props >= 225) {
                return true;
            }
            int lc = props % 9;
            int lp = (props / 9) % 5;
            return lc + lp > 4;
        }

        /** The 13-byte FORMAT_ALONE header starts with the LZMA1 properties byte. */
        static String aloneHeaderProblem(byte[] data) {
            if (data.length == 0) {
                return null;
            }
            if (badProperties(data[0] & 0xFF)) {
                return FORMAT_ERROR;
            }
            if (data.length < 5) {
                // The properties byte alone is already enough to accept the stream.
                return null;
            }
            // liblzma's alone decoder takes the 32-bit little-endian dictionary size and only
            // accepts a power of two, the "unknown" sentinel, or 1.5 GiB (its maximum). Anything
            // else is a format error — and rejecting it here keeps a tar header's filename bytes
            // from being read as a ~1 GiB dictionary and allocated.
            long dictSize = Integer.toUnsignedLong(
                    (data[1] & 0xFF)
                            | (data[2] & 0xFF) << 8
                            | (data[3] & 0xFF) << 16
                            | (data[4] & 0xFF) << 24);
            boolean known =
                    dictSize == 0
                            || dictSize == 0xFFFFFFFFL
                            || dictSize == 0x60000000L
                            || (dictSize != 0 && (dictSize & (dictSize - 1)) == 0
                                    && dictSize <= 0x40000000L);
            return known ? null : FORMAT_ERROR;
        }

        /**
         * An LZMA2 chunk header is control, usize high, usize low, compressed size high, compressed
         * size low, then (for a compressed chunk, control >= 0xC0) the properties byte.  liblzma
         * rejects an impossible chain as soon as it sees the header; xz for Java would only notice
         * after decoding the whole chunk.
         */
        static String rawStartProblem(byte[] data, Filters filters) {
            Spec last = filters == null ? null : filters.specs[filters.specs.length - 1];
            if (last == null || !last.isLzma2() || data.length == 0) {
                return null;
            }
            int control = data[0] & 0xFF;
            if (control < 0x80 || control == 0x00) {
                return null;
            }
            if (control >= 0xC0 && data.length >= 6 && badProperties(data[5] & 0xFF)) {
                return "Corrupt input data";
            }
            return null;
        }
    }

    // --- encoding ------------------------------------------------------------------------------

    private static byte[] encode(
            byte[] data, int format, int checkType, BigInteger preset, Filters filters) {
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        try {
            if (format == FORMAT_XZ) {
                FilterOptions[] chain =
                        filters == null
                                ? new FilterOptions[] {presetOptions(preset)}
                                : filters.encoderChain();
                try (XZOutputStream out = new XZOutputStream(sink, chain, checkType)) {
                    out.write(data);
                }
            } else if (format == FORMAT_ALONE) {
                LZMA2Options options =
                        filters == null ? presetOptions(preset) : filters.specs[0].lzmaOptions();
                try (LZMAOutputStream out = new LZMAOutputStream(sink, options, -1L)) {
                    out.write(data);
                }
            } else {
                writeRaw(sink, data, filters);
            }
        } catch (UnsupportedOptionsException e) {
            throw lzmaError("Invalid or unsupported options");
        } catch (IOException e) {
            throw lzmaError("Internal error");
        }
        return sink.toByteArray();
    }

    private static void writeRaw(ByteArrayOutputStream sink, byte[] data, Filters filters)
            throws IOException {
        FinishableOutputStream out = new FinishableWrapperOutputStream(sink);
        for (int i = filters.specs.length - 1; i >= 0; i--) {
            Spec spec = filters.specs[i];
            if (i == filters.specs.length - 1 && spec.isLzma1()) {
                out = new LZMAOutputStream(out, spec.lzmaOptions(), true);
            } else {
                out = spec.encoderOptions().getOutputStream(out, CACHE);
            }
        }
        out.write(data);
        out.close();
    }

    private static LZMA2Options presetOptions(BigInteger preset) {
        try {
            long value = preset == null ? PRESET_DEFAULT : preset.longValue();
            LZMA2Options options = new LZMA2Options((int) (value & 0x7FFFFFFFL));
            if ((value & PRESET_EXTREME) != 0) {
                extreme(options);
            }
            return options;
        } catch (UnsupportedOptionsException e) {
            throw lzmaError("Invalid or unsupported options");
        }
    }

    /**
     * liblzma's {@code PRESET_EXTREME} widens the search: XZ for Java has no switch of its own, so the
     * two knobs the C library turns are set here, which is the named rounding of the flag.
     */
    private static void extreme(LZMA2Options options) throws UnsupportedOptionsException {
        options.setNiceLen(273);
        options.setDepthLimit(0);
    }

    private static int xzCheckType(int check) {
        if (check == -1) {
            return CHECK_CRC64;
        }
        if (check < -1 || check > CHECK_ID_MAX) {
            throw lzmaError("Internal error");
        }
        if (check != CHECK_NONE
                && check != CHECK_CRC32
                && check != CHECK_CRC64
                && check != CHECK_SHA256) {
            throw lzmaError("Unsupported integrity check");
        }
        return check;
    }

    // --- helpers -------------------------------------------------------------------------------

    private static void validatePreset(BigInteger preset) {
        if (preset.signum() < 0) {
            throw Slots.valueError("Cannot convert negative int");
        }
        if (preset.bitLength() > 32) {
            throw PyRaise.raise(
                    ExceptionTypes.OVERFLOW_ERROR, "Python int too large for C uint32_t");
        }
        long level = preset.longValue() & 0x7FFFFFFFL;
        if (level > 9) {
            throw lzmaError("Invalid or unsupported options");
        }
    }

    private static int presetDictSize(long preset) {
        int level = (int) (preset & 0x7FFFFFFFL);
        switch (level) {
            case 0:
                return 1 << 18;
            case 1:
                return 1 << 20;
            case 2:
                return 1 << 21;
            case 3:
            case 4:
                return 1 << 22;
            case 5:
            case 6:
                return 1 << 23;
            case 7:
                return 1 << 24;
            case 8:
                return 1 << 25;
            default:
                return 1 << 26;
        }
    }

    private static int lzma2Property(int dictSize) {
        if (dictSize == -1 || dictSize > 0x7FFFFFFF) {
            return 40;
        }
        for (int i = 0; i <= 40; i++) {
            long candidate = (long) (2 | (i & 1)) << (i / 2 + 11);
            if (dictSize <= candidate) {
                return i;
            }
        }
        return 40;
    }

    private static boolean isBcj(long id) {
        return id == FILTER_X86
                || id == FILTER_POWERPC
                || id == FILTER_IA64
                || id == FILTER_ARM
                || id == FILTER_ARMTHUMB
                || id == FILTER_SPARC;
    }

    private static long vli(PyObject value) {
        BigInteger number = Numbers.asIndex(value);
        if (number.signum() < 0) {
            throw Slots.valueError("Cannot convert negative int");
        }
        if (number.bitLength() > 64) {
            throw PyRaise.raise(
                    ExceptionTypes.OVERFLOW_ERROR, "Python int too large for C uint64_t");
        }
        return number.longValue();
    }

    private static long uint32(PyObject value) {
        BigInteger number = Numbers.asIndex(value);
        if (number.signum() < 0) {
            throw Slots.valueError("Cannot convert negative int");
        }
        if (number.bitLength() > 32) {
            throw PyRaise.raise(
                    ExceptionTypes.OVERFLOW_ERROR, "Python int too large for C uint32_t");
        }
        return number.longValue();
    }

    private static BigInteger optionalIndex(PyObject value) {
        if (value == null || value == PyNone.INSTANCE) {
            return null;
        }
        return Numbers.asIndex(value);
    }

    private static long optionalLimit(PyObject value) {
        if (value == null || value == PyNone.INSTANCE) {
            return -1;
        }
        BigInteger number = Numbers.asIndex(value);
        if (number.signum() < 0) {
            throw Slots.valueError("Cannot convert negative int");
        }
        if (number.bitLength() > 64) {
            throw PyRaise.raise(
                    ExceptionTypes.OVERFLOW_ERROR, "Python int too large for C uint64_t");
        }
        return number.longValue();
    }

    private static void drain(InputStream stream, ByteArrayOutputStream sink) throws IOException {
        byte[] buffer = new byte[8192];
        int n;
        while ((n = stream.read(buffer)) != -1) {
            sink.write(buffer, 0, n);
        }
    }

    private static long readLittle(byte[] data, int at) {
        return (data[at] & 0xFFL)
                | ((data[at + 1] & 0xFFL) << 8)
                | ((data[at + 2] & 0xFFL) << 16)
                | ((data[at + 3] & 0xFFL) << 24);
    }

    private static void writeLittle(byte[] data, int at, long value) {
        data[at] = (byte) value;
        data[at + 1] = (byte) (value >>> 8);
        data[at + 2] = (byte) (value >>> 16);
        data[at + 3] = (byte) (value >>> 24);
    }

    private static byte[] concat(byte[] a, byte[] b) {
        if (a.length == 0) {
            return b;
        }
        byte[] joined = new byte[a.length + b.length];
        System.arraycopy(a, 0, joined, 0, a.length);
        System.arraycopy(b, 0, joined, a.length, b.length);
        return joined;
    }

    static PyRaise lzmaError(String message) {
        return PyRaise.raise(ExceptionTypes.LZMA_ERROR, message);
    }
}
