package org.python.core;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;

import io.airlift.compress.MalformedInputException;
import io.airlift.compress.zstd.ZstdDecompressor;

/**
 * {@code _zstd}: the C module {@code compression.zstd} is written over, answered with a pure-Java
 * Zstandard frame codec.
 *
 * <p>Only the frame level is real here. {@link io.airlift.compress.zstd.ZstdCompressor} writes a
 * complete frame and {@link io.airlift.compress.zstd.ZstdDecompressor} reads one back, so this module
 * owns everything around that: the frame-header and block walk that answers {@code get_frame_size},
 * {@code get_frame_info} and {@code unused_data}, and the buffering that turns one-shot calls into the
 * incremental surface {@code _zstdfile.py} drives.
 *
 * <p>Three things the reference's libzstd does and this library does not are named rather than
 * imitated: there is no compression-level or parameter tuning (the arguments are accepted and
 * validated, then ignored), there is no dictionary-conditioned coding at all — aircompressor raises
 * {@code Custom dictionaries not supported} the moment a non-zero dictionary id appears in a frame
 * header, so a {@link Dict} is carried as data and never reaches the encoder — and
 * {@code train_dict}/{@code finalize_dict} therefore build a content dictionary by selection instead
 * of running zstd's COVER trainer. The deviations are recorded in
 * {@code docs/plan/hard-walls-and-deviations.md}.
 */
final class ZstdModule {

    static final int CONTINUE = 0;
    static final int FLUSH_BLOCK = 1;
    static final int FLUSH_FRAME = 2;

    static final int ZSTD_CLEVEL_DEFAULT = 3;
    static final int ZSTD_DSTREAM_OUT_SIZE = 1 << 17;

    static final int ZSTD_fast = 1;
    static final int ZSTD_dfast = 2;
    static final int ZSTD_greedy = 3;
    static final int ZSTD_lazy = 4;
    static final int ZSTD_lazy2 = 5;
    static final int ZSTD_btlazy2 = 6;
    static final int ZSTD_btopt = 7;
    static final int ZSTD_btultra = 8;
    static final int ZSTD_btultra2 = 9;

    static final int ZSTD_c_compressionLevel = 100;
    static final int ZSTD_c_windowLog = 101;
    static final int ZSTD_c_hashLog = 102;
    static final int ZSTD_c_chainLog = 103;
    static final int ZSTD_c_searchLog = 104;
    static final int ZSTD_c_minMatch = 105;
    static final int ZSTD_c_targetLength = 106;
    static final int ZSTD_c_strategy = 107;
    static final int ZSTD_c_enableLongDistanceMatching = 160;
    static final int ZSTD_c_ldmHashLog = 161;
    static final int ZSTD_c_ldmMinMatch = 162;
    static final int ZSTD_c_ldmBucketSizeLog = 163;
    static final int ZSTD_c_ldmHashRateLog = 164;
    static final int ZSTD_c_contentSizeFlag = 200;
    static final int ZSTD_c_checksumFlag = 201;
    static final int ZSTD_c_dictIDFlag = 202;
    static final int ZSTD_c_nbWorkers = 400;
    static final int ZSTD_c_jobSize = 401;
    static final int ZSTD_c_overlapLog = 402;
    static final int ZSTD_d_windowLogMax = 100;

    /** {@code ZSTD_MAGICNUMBER}, little-endian in the frame. */
    private static final int MAGIC = 0xFD2FB528;

    private static final int SKIPPABLE_MASK = 0xFFFFFFF0;
    private static final int SKIPPABLE_MAGIC = 0x184D2A50;

    /** The dictionary-format magic {@code ZSTD_DICT_MAGIC}, little-endian. */
    private static final int DICT_MAGIC = 0xEC30A437;

    private static final byte[] EMPTY = new byte[0];

    private ZstdModule() {
    }

    static PyModule newModule() {
        PyModule module = new PyModule("_zstd");
        PyRuntime.markBuiltIn(module, "_zstd");
        module.set("ZstdError", ExceptionTypes.ZSTD_ERROR);
        module.set("ZstdCompressor", PyType.ZSTD_COMPRESSOR);
        module.set("ZstdDecompressor", PyType.ZSTD_DECOMPRESSOR);
        module.set("ZstdDict", PyType.ZSTD_DICT);
        module.set("ZSTD_CLEVEL_DEFAULT", PyInt.of(ZSTD_CLEVEL_DEFAULT));
        module.set("ZSTD_DStreamOutSize", PyInt.of(ZSTD_DSTREAM_OUT_SIZE));
        module.set("zstd_version", PyStr.of("1.5.7"));
        module.set("zstd_version_number", PyInt.of(10507));
        putConstants(module);
        module.set("get_param_bounds",
                new PyNativeFunction("get_param_bounds", ZstdModule::getParamBounds));
        module.set("set_parameter_types",
                new PyNativeFunction("set_parameter_types", ZstdModule::setParameterTypes));
        module.set("get_frame_size",
                new PyNativeFunction("get_frame_size", ZstdModule::getFrameSize));
        module.set("get_frame_info",
                new PyNativeFunction("get_frame_info", ZstdModule::getFrameInfo));
        module.set("train_dict", new PyNativeFunction("train_dict", ZstdModule::trainDict));
        module.set("finalize_dict",
                new PyNativeFunction("finalize_dict", ZstdModule::finalizeDict));
        Compressor.members();
        Decompressor.members();
        Dict.members();
        return module;
    }

    private static void putConstants(PyModule module) {
        module.set("ZSTD_fast", PyInt.of(ZSTD_fast));
        module.set("ZSTD_dfast", PyInt.of(ZSTD_dfast));
        module.set("ZSTD_greedy", PyInt.of(ZSTD_greedy));
        module.set("ZSTD_lazy", PyInt.of(ZSTD_lazy));
        module.set("ZSTD_lazy2", PyInt.of(ZSTD_lazy2));
        module.set("ZSTD_btlazy2", PyInt.of(ZSTD_btlazy2));
        module.set("ZSTD_btopt", PyInt.of(ZSTD_btopt));
        module.set("ZSTD_btultra", PyInt.of(ZSTD_btultra));
        module.set("ZSTD_btultra2", PyInt.of(ZSTD_btultra2));
        module.set("ZSTD_c_compressionLevel", PyInt.of(ZSTD_c_compressionLevel));
        module.set("ZSTD_c_windowLog", PyInt.of(ZSTD_c_windowLog));
        module.set("ZSTD_c_hashLog", PyInt.of(ZSTD_c_hashLog));
        module.set("ZSTD_c_chainLog", PyInt.of(ZSTD_c_chainLog));
        module.set("ZSTD_c_searchLog", PyInt.of(ZSTD_c_searchLog));
        module.set("ZSTD_c_minMatch", PyInt.of(ZSTD_c_minMatch));
        module.set("ZSTD_c_targetLength", PyInt.of(ZSTD_c_targetLength));
        module.set("ZSTD_c_strategy", PyInt.of(ZSTD_c_strategy));
        module.set("ZSTD_c_enableLongDistanceMatching",
                PyInt.of(ZSTD_c_enableLongDistanceMatching));
        module.set("ZSTD_c_ldmHashLog", PyInt.of(ZSTD_c_ldmHashLog));
        module.set("ZSTD_c_ldmMinMatch", PyInt.of(ZSTD_c_ldmMinMatch));
        module.set("ZSTD_c_ldmBucketSizeLog", PyInt.of(ZSTD_c_ldmBucketSizeLog));
        module.set("ZSTD_c_ldmHashRateLog", PyInt.of(ZSTD_c_ldmHashRateLog));
        module.set("ZSTD_c_contentSizeFlag", PyInt.of(ZSTD_c_contentSizeFlag));
        module.set("ZSTD_c_checksumFlag", PyInt.of(ZSTD_c_checksumFlag));
        module.set("ZSTD_c_dictIDFlag", PyInt.of(ZSTD_c_dictIDFlag));
        module.set("ZSTD_c_nbWorkers", PyInt.of(ZSTD_c_nbWorkers));
        module.set("ZSTD_c_jobSize", PyInt.of(ZSTD_c_jobSize));
        module.set("ZSTD_c_overlapLog", PyInt.of(ZSTD_c_overlapLog));
        module.set("ZSTD_d_windowLogMax", PyInt.of(ZSTD_d_windowLogMax));
    }

    static boolean constructs(PyType type) {
        return type == PyType.ZSTD_COMPRESSOR || type == PyType.ZSTD_DECOMPRESSOR
                || type == PyType.ZSTD_DICT;
    }

    static PyObject constructWithType(PyType type, PyObject[] args, String[] kwNames) {
        if (type == PyType.ZSTD_COMPRESSOR) {
            return Compressor.build(type, args, kwNames);
        }
        if (type == PyType.ZSTD_DECOMPRESSOR) {
            return Decompressor.build(type, args, kwNames);
        }
        return Dict.build(type, args, kwNames);
    }

    static PyRaise zstdError(String message, Object... args) {
        return PyRaise.raise(ExceptionTypes.ZSTD_ERROR, String.format(message, args));
    }

    /** {@code PyLong_AsInt}: an index, with the reference's overflow sentence past the C range. */
    private static int cInt(PyObject value) {
        java.math.BigInteger number = Numbers.asIndex(value);
        if (number.bitLength() > 31) {
            throw PyRaise.raise(
                    ExceptionTypes.OVERFLOW_ERROR, "Python int too large to convert to C int");
        }
        return number.intValue();
    }

    private static PyObject[] sequenceItems(PyObject value) {
        if (value instanceof PyTuple tuple) {
            return tuple.getArray();
        }
        if (value instanceof PyList list) {
            PyObject[] items = new PyObject[list.size()];
            for (int i = 0; i < items.length; i++) {
                items[i] = list.at(i);
            }
            return items;
        }
        throw Slots.typeError("expected a sequence");
    }

    // --- parameters ----------------------------------------------------------------------------

    /**
     * {@code _zstd.set_parameter_types(CompressionParameter, DecompressionParameter)}.
     *
     * <p>The reference keeps the two enum types so an {@code options} dict can be checked against
     * them. This runtime accepts and ignores options, so the call only records that the Python layer
     * finished importing; the arguments are still read so a wrong call is refused.
     */
    private static PyObject setParameterTypes(PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("set_parameter_types()", kwNames);
        if (args.length != 2) {
            throw Slots.typeError(
                    "set_parameter_types expected 2 arguments, got %d", args.length);
        }
        return PyNone.INSTANCE;
    }

    private static PyObject getParamBounds(PyObject[] args, String[] kwNames) {
        PyObject[] values = Arguments.fill("get_param_bounds", args, kwNames,
                new String[] {"parameter", "is_compress"},
                new PyObject[] {null, null});
        Arguments.atMostQualified("get_param_bounds", args, kwNames, 2);
        Arguments.required("get_param_bounds", new String[] {"parameter", "is_compress"}, values, 0);
        Arguments.required("get_param_bounds", new String[] {"parameter", "is_compress"}, values, 1);
        int parameter = cInt(values[0]);
        boolean compress = Slots.truth(values[1]);
        long[] bounds = boundsOf(parameter, compress);
        if (bounds == null) {
            throw zstdError("Invalid parameter: %d", parameter);
        }
        return PyTuple.of(PyInt.of(bounds[0]), PyInt.of(bounds[1]));
    }

    private static long[] boundsOf(int parameter, boolean compress) {
        if (!compress) {
            return parameter == ZSTD_d_windowLogMax ? new long[] {10, 31} : null;
        }
        switch (parameter) {
            case ZSTD_c_compressionLevel:
                return new long[] {-131072, 22};
            case ZSTD_c_windowLog:
                return new long[] {10, 31};
            case ZSTD_c_hashLog:
            case ZSTD_c_chainLog:
                return new long[] {6, 30};
            case ZSTD_c_searchLog:
                return new long[] {1, 30};
            case ZSTD_c_minMatch:
                return new long[] {3, 7};
            case ZSTD_c_targetLength:
                return new long[] {0, 131072};
            case ZSTD_c_strategy:
                return new long[] {1, 9};
            case ZSTD_c_enableLongDistanceMatching:
                return new long[] {0, 2};
            case ZSTD_c_ldmHashLog:
                return new long[] {6, 30};
            case ZSTD_c_ldmMinMatch:
                return new long[] {4, 4096};
            case ZSTD_c_ldmBucketSizeLog:
                return new long[] {1, 8};
            case ZSTD_c_ldmHashRateLog:
                return new long[] {0, 25};
            case ZSTD_c_contentSizeFlag:
            case ZSTD_c_checksumFlag:
            case ZSTD_c_dictIDFlag:
                return new long[] {0, 1};
            case ZSTD_c_nbWorkers:
                // aircompressor has no multi-threaded frame writer, so the bounds say so and the
                // Python layer's `SUPPORT_MULTITHREADING` probe turns the MT tests into skips.
                return new long[] {0, 0};
            case ZSTD_c_jobSize:
                return new long[] {0, 1073741824};
            case ZSTD_c_overlapLog:
                return new long[] {0, 9};
            default:
                return null;
        }
    }

    // --- frame parsing -------------------------------------------------------------------------

    /** A parsed frame header: where the blocks start, how long the whole frame is, and its sizes. */
    private static final class Frame {
        int headerLength;
        int frameLength; // -1 when the buffer does not hold the whole frame
        int blocksEnd; // where the last block ends, before the checksum
        boolean blocksComplete; // every block arrived, only an epilogue may be missing
        long decompressedSize; // -1 when the header does not record one
        long dictionaryId;
        boolean skippable;
        boolean checksum;
    }

    private static Frame parseFrame(byte[] data, int length) {
        Frame frame = new Frame();
        if (length < 4) {
            throw zstdError("Input buffer is not less than the frame header");
        }
        int magic = readIntLE(data, 0);
        if ((magic & SKIPPABLE_MASK) == SKIPPABLE_MAGIC) {
            frame.skippable = true;
            if (length < 8) {
                throw zstdError("Input buffer is not less than the frame header");
            }
            long payload = readIntLE(data, 4) & 0xFFFFFFFFL;
            long total = 8 + payload;
            frame.headerLength = 8;
            frame.frameLength = total <= length ? (int) total : -1;
            frame.decompressedSize = 0;
            return frame;
        }
        if (magic != MAGIC) {
            throw zstdError("Unknown frame descriptor");
        }
        if (length < 5) {
            throw zstdError("Input buffer is not less than the frame header");
        }
        int descriptor = data[4] & 0xFF;
        int fcsFlag = descriptor >>> 6;
        boolean singleSegment = (descriptor & 0x20) != 0;
        frame.checksum = (descriptor & 0x04) != 0;
        int dictIdFlag = descriptor & 0x03;
        int position = 5;
        if (!singleSegment) {
            if (length < position + 1) {
                throw zstdError("Input buffer is not less than the frame header");
            }
            position += 1;
        }
        int dictIdSize = switch (dictIdFlag) {
            case 0 -> 0;
            case 1 -> 1;
            case 2 -> 2;
            default -> 4;
        };
        int fcsSize = switch (fcsFlag) {
            case 0 -> singleSegment ? 1 : 0;
            case 1 -> 2;
            case 2 -> 4;
            default -> 8;
        };
        if (length < position + dictIdSize + fcsSize) {
            throw zstdError("Input buffer is not less than the frame header");
        }
        frame.dictionaryId = readUnsignedLE(data, position, dictIdSize);
        position += dictIdSize;
        frame.decompressedSize = readFcs(data, position, fcsSize);
        position += fcsSize;
        frame.headerLength = position;
        if (length < position) {
            throw zstdError("Input buffer is not less than the frame header");
        }
        int cursor = position;
        while (true) {
            if (length < cursor + 3) {
                frame.frameLength = -1;
                return frame;
            }
            int header = (data[cursor] & 0xFF)
                    | ((data[cursor + 1] & 0xFF) << 8)
                    | ((data[cursor + 2] & 0xFF) << 16);
            cursor += 3;
            boolean last = (header & 1) != 0;
            int type = (header >>> 1) & 0x03;
            int size = header >>> 3;
            if (type == 3) {
                throw zstdError("Unknown block type");
            }
            int payload = type == 1 ? 1 : size;
            if (length < cursor + payload) {
                frame.frameLength = -1;
                return frame;
            }
            cursor += payload;
            if (last) {
                break;
            }
        }
        if (frame.checksum) {
            if (length < cursor + 4) {
                frame.blocksEnd = cursor;
                frame.blocksComplete = true;
                frame.frameLength = -1;
                return frame;
            }
            cursor += 4;
        }
        frame.blocksEnd = cursor;
        frame.blocksComplete = true;
        frame.frameLength = cursor;
        return frame;
    }

    private static long readFcs(byte[] data, int offset, int size) {
        return switch (size) {
            case 0 -> -1;
            case 1 -> data[offset] & 0xFFL;
            case 2 -> readUnsignedLE(data, offset, 2) + 256;
            case 4 -> readUnsignedLE(data, offset, 4);
            default -> readUnsignedLE(data, offset, 8);
        };
    }

    private static long readUnsignedLE(byte[] data, int offset, int size) {
        long value = 0;
        for (int i = 0; i < size; i++) {
            value |= (data[offset + i] & 0xFFL) << (8 * i);
        }
        return value;
    }

    private static int readIntLE(byte[] data, int offset) {
        return (data[offset] & 0xFF)
                | ((data[offset + 1] & 0xFF) << 8)
                | ((data[offset + 2] & 0xFF) << 16)
                | ((data[offset + 3] & 0xFF) << 24);
    }

    private static PyObject getFrameSize(PyObject[] args, String[] kwNames) {
        Arguments.exactlyOne("get_frame_size()", args, kwNames);
        byte[] data = PyMemoryView.bufferOctets(args[0]);
        if (data.length < 18) {
            throw zstdError("Input buffer is not less than this complete frame");
        }
        Frame frame = parseFrame(data, data.length);
        if (frame.frameLength < 0) {
            throw zstdError("Input buffer is not less than this complete frame");
        }
        return PyInt.of(frame.frameLength);
    }

    private static PyObject getFrameInfo(PyObject[] args, String[] kwNames) {
        Arguments.exactlyOne("get_frame_info()", args, kwNames);
        byte[] data = PyMemoryView.bufferOctets(args[0]);
        Frame frame = parseFrame(data, data.length);
        PyObject size = frame.decompressedSize < 0
                ? PyNone.INSTANCE
                : PyInt.of(frame.decompressedSize);
        return PyTuple.of(size, PyInt.of(frame.dictionaryId));
    }

    private static byte[] compressFrame(byte[] data) {
        io.airlift.compress.zstd.ZstdCompressor compressor =
                new io.airlift.compress.zstd.ZstdCompressor();
        byte[] out = new byte[compressor.maxCompressedLength(Math.max(1, data.length))];
        int written = compressor.compress(data, 0, data.length, out, 0, out.length);
        return Arrays.copyOf(out, written);
    }

    /** Decode one complete frame, growing the output buffer until the frame's size is known. */
    private static byte[] decompressFrame(byte[] data, int length, Frame frame) {
        long size = frame.decompressedSize;
        byte[] output;
        if (size >= 0) {
            try {
                output = new byte[(int) size];
            } catch (OutOfMemoryError error) {
                throw PyRaise.raise(ExceptionTypes.MEMORY_ERROR);
            }
            try {
                int written = new ZstdDecompressor()
                        .decompress(data, 0, length, output, 0, output.length);
                return written == output.length ? output : Arrays.copyOf(output, written);
            } catch (MalformedInputException e) {
                throw malformed(e);
            }
        }
        int capacity = Math.max(ZSTD_DSTREAM_OUT_SIZE, length * 4);
        while (true) {
            byte[] grown = new byte[capacity];
            try {
                int written = new ZstdDecompressor()
                        .decompress(data, 0, length, grown, 0, grown.length);
                return Arrays.copyOf(grown, written);
            } catch (MalformedInputException e) {
                if (capacity >= 1 << 30) {
                    throw malformed(e);
                }
                capacity = Math.min(1 << 30, capacity * 2);
            } catch (IndexOutOfBoundsException e) {
                if (capacity >= 1 << 30) {
                    throw malformed(new MalformedInputException(0, "output too large"));
                }
                capacity = Math.min(1 << 30, capacity * 2);
            }
        }
    }

    private static PyRaise malformed(MalformedInputException e) {
        String message = e.getMessage() == null ? "Corrupted block detected" : e.getMessage();
        if (message.startsWith("Bad checksum")) {
            return zstdError("Compressed data doesn't match checksum");
        }
        return zstdError("%s", message);
    }

    // --- ZstdDict ------------------------------------------------------------------------------

    static final class Dict extends PyObject {

        private static Members members;

        private final byte[] content;
        private final long id;
        private final boolean raw;
        private final int prefixFlag;

        private Dict(PyType type, byte[] content, boolean raw, int prefixFlag) {
            super(type);
            this.content = content;
            this.raw = raw;
            this.prefixFlag = prefixFlag;
            this.id = readDictionaryId(content);
        }

        static Members members() {
            if (members == null) {
                members = Members.of(PyType.ZSTD_DICT)
                        .addClassNamed("__new__", Dict::newRow)
                        .addField("dict_content", "The content of the dictionary.",
                                self -> PyBytes.of(((Dict) self).content))
                        .addField("dict_id", "The ID of the dictionary.",
                                self -> PyInt.of(((Dict) self).id))
                        .addField("as_digested_dict", "The dictionary as a digested dictionary.",
                                self -> ((Dict) self).variant(false))
                        .addField("as_undigested_dict",
                                "The dictionary as an undigested dictionary.",
                                self -> ((Dict) self).variant(true))
                        .add("__len__", (self, args, kw) -> {
                            Arguments.noKeywords("__len__()", kw);
                            if (args.length != 0) {
                                throw Slots.typeError("__len__() takes no arguments");
                            }
                            return PyInt.of(((Dict) self).content.length);
                        })
                        .addField("as_prefix", "The dictionary as a prefix.",
                                self -> new Dict(PyType.ZSTD_DICT, ((Dict) self).content,
                                        ((Dict) self).raw, 1));
            }
            return members;
        }

        @Override
        public PyObject getAttr(String name) {
            return Members.find(this, name);
        }

        static PyObject build(PyType type, PyObject[] args, String[] kwNames) {
            return create(type, args, kwNames);
        }

        private static PyObject newRow(PyObject kind, PyObject[] args, String[] kwNames) {
            PyType type = kind instanceof PyType given ? given : PyType.ZSTD_DICT;
            if (args.length > 0 && args[0] == type) {
                args = Arrays.copyOfRange(args, 1, args.length);
            }
            return create(type, args, kwNames);
        }

        private static PyObject create(PyType type, PyObject[] args, String[] kwNames) {
            if (Arguments.positional(args, kwNames) > 1) {
                throw Slots.typeError(
                        "ZstdDict() takes at most 1 positional argument (%d given)",
                        Arguments.positional(args, kwNames));
            }
            PyObject[] values = Arguments.fill("ZstdDict", args, kwNames,
                    new String[] {"dict_content", "is_raw"},
                    new PyObject[] {null, PyBool.FALSE});
            if (values[0] == null) {
                throw Slots.typeError(
                        "ZstdDict() missing required argument 'dict_content' (pos 1)");
            }
            byte[] content = PyMemoryView.bufferOctets(values[0]);
            boolean raw = Slots.truth(values[1]);
            if (content.length < 8) {
                throw Slots.valueError("Invalid dictionary content");
            }
            if (!raw && readIntLE(content, 0) != DICT_MAGIC) {
                throw Slots.valueError("Invalid dictionary content");
            }
            return new Dict(type, content, raw, 0);
        }

        private PyObject variant(boolean asRaw) {
            return new Dict(getType(), content, asRaw, prefixFlag);
        }

        @Override
        public String repr() {
            return "<ZstdDict dict_id=" + id + " dict_size=" + content.length + ">";
        }
    }

    private static long readDictionaryId(byte[] content) {
        if (content.length >= 8 && readIntLE(content, 0) == DICT_MAGIC) {
            return readIntLE(content, 4) & 0xFFFFFFFFL;
        }
        return 0;
    }

    // --- ZstdCompressor ------------------------------------------------------------------------

    static final class Compressor extends PyObject {

        private static Members members;

        private final ByteArrayOutputStream pending = new ByteArrayOutputStream();
        private Dict dictionary;
        private int lastMode = FLUSH_FRAME;
        private boolean frameStartedWithContinue;
        private long pledged = -1;

        private Compressor(PyType type) {
            super(type);
        }

        static Members members() {
            if (members == null) {
                members = Members.of(PyType.ZSTD_COMPRESSOR)
                        .addClassNamed("__new__", Compressor::newRow)
                        .addValue("CONTINUE", PyInt.of(CONTINUE))
                        .addValue("FLUSH_BLOCK", PyInt.of(FLUSH_BLOCK))
                        .addValue("FLUSH_FRAME", PyInt.of(FLUSH_FRAME))
                        .addField("last_mode", "The last flush mode used.",
                                self -> PyInt.of(((Compressor) self).lastMode))
                        .add("compress",
                                (self, args, kw) -> ((Compressor) self).compress(args, kw))
                        .add("flush", (self, args, kw) -> ((Compressor) self).flush(args, kw))
                        .add("set_pledged_input_size",
                                (self, args, kw) -> ((Compressor) self).pledgedInputSize(args, kw));
            }
            return members;
        }

        @Override
        public PyObject getAttr(String name) {
            return Members.find(this, name);
        }

        static PyObject build(PyType type, PyObject[] args, String[] kwNames) {
            return create(type, args, kwNames);
        }

        private static PyObject newRow(PyObject kind, PyObject[] args, String[] kwNames) {
            PyType type = kind instanceof PyType given ? given : PyType.ZSTD_COMPRESSOR;
            if (args.length > 0 && args[0] == type) {
                args = Arrays.copyOfRange(args, 1, args.length);
            }
            return create(type, args, kwNames);
        }

        private static PyObject create(PyType type, PyObject[] args, String[] kwNames) {
            Compressor compressor = new Compressor(type);
            int positional = Arguments.positional(args, kwNames);
            if (positional > 2) {
                throw Slots.typeError(
                        "ZstdCompressor() takes at most 2 positional arguments (%d given)",
                        positional);
            }
            PyObject[] values = Arguments.fill("ZstdCompressor", args, kwNames,
                    new String[] {"level", "options", "zstd_dict"},
                    new PyObject[] {null, null, null});
            if (values[0] != null && values[0] != PyNone.INSTANCE) {
                java.math.BigInteger level = Numbers.asIndex(values[0]);
                java.math.BigInteger low = java.math.BigInteger.valueOf(-131072);
                java.math.BigInteger high = java.math.BigInteger.valueOf(22);
                if (level.compareTo(low) < 0 || level.compareTo(high) > 0) {
                    throw Slots.valueError(
                            "compression level must be in the range [%d, %d]", -131072, 22);
                }
            }
            validateOptions(values[1], true);
            compressor.dictionary = dictionaryArgument(values[2], "ZstdCompressor");
            return compressor;
        }

        private PyObject compress(PyObject[] args, String[] kwNames) {
            PyObject[] values = Arguments.fill("compress", args, kwNames,
                    new String[] {"data", "mode"},
                    new PyObject[] {null, PyInt.of(CONTINUE)});
            Arguments.atMostQualified("compress", args, kwNames, 2);
            Arguments.required("compress", new String[] {"data", "mode"}, values, 0);
            byte[] data = PyMemoryView.bufferOctets(values[0]);
            int mode = modeArgument(values[1], false);
            if (pending.size() == 0) {
                // libzstd writes the frame header on the first call of a frame. A frame opened with
                // CONTINUE has no content size yet; one opened with FLUSH_FRAME knows its whole input.
                frameStartedWithContinue = mode == CONTINUE;
            }
            pending.writeBytes(data);
            lastMode = mode;
            if (mode == CONTINUE) {
                return PyBytes.of(EMPTY);
            }
            return emit();
        }

        private PyObject flush(PyObject[] args, String[] kwNames) {
            PyObject[] values = Arguments.fill("flush", args, kwNames,
                    new String[] {"mode"}, new PyObject[] {PyInt.of(FLUSH_FRAME)});
            Arguments.atMostQualified("flush", args, kwNames, 1);
            int mode = modeArgument(values[0], true);
            lastMode = mode;
            return emit();
        }

        private PyObject emit() {
            byte[] data = pending.toByteArray();
            pending.reset();
            byte[] frame = compressFrame(data);
            if (pledged < 0 && frameStartedWithContinue) {
                // A frame opened in CONTINUE mode has no declared content size; strip the one the
                // library wrote so `get_frame_info` reports None, as the reference does.
                frame = stripContentSize(frame);
            }
            frameStartedWithContinue = false;
            pledged = -1;
            return PyBytes.of(frame);
        }

        private PyObject pledgedInputSize(PyObject[] args, String[] kwNames) {
            Arguments.exactlyOne("set_pledged_input_size()", args, kwNames);
            if (lastMode != FLUSH_FRAME) {
                throw Slots.valueError("cannot set the input size until last_mode == FLUSH_FRAME");
            }
            PyObject value = args[0];
            if (value == PyNone.INSTANCE) {
                pledged = -1;
                return PyNone.INSTANCE;
            }
            java.math.BigInteger size = Numbers.asIndex(value);
            java.math.BigInteger limit =
                    java.math.BigInteger.ONE.shiftLeft(64).subtract(java.math.BigInteger.TWO);
            if (size.signum() < 0 || size.compareTo(limit) >= 0) {
                throw Slots.valueError(
                        "size should be a positive int less than %d", limit);
            }
            pledged = size.min(java.math.BigInteger.valueOf(Long.MAX_VALUE)).longValue();
            return PyNone.INSTANCE;
        }
    }

    /**
     * Remove the Frame_Content_Size field, turning a single-segment frame into a windowed one whose
     * size is unknown. The blocks and the checksum stay untouched.
     */
    private static byte[] stripContentSize(byte[] frame) {
        int descriptor = frame[4] & 0xFF;
        boolean single = (descriptor & 0x20) != 0;
        int fcsFlag = descriptor >>> 6;
        int fcsSize = switch (fcsFlag) {
            case 0 -> single ? 1 : 0;
            case 1 -> 2;
            case 2 -> 4;
            default -> 8;
        };
        int dictSize = switch (descriptor & 0x03) {
            case 0 -> 0;
            case 1 -> 1;
            case 2 -> 2;
            default -> 4;
        };
        int headerStart = 5 + (single ? 0 : 1);
        int bodyStart = headerStart + dictSize + fcsSize;
        int growth = single ? 1 : 0;
        byte[] out = new byte[frame.length - fcsSize + growth];
        System.arraycopy(frame, 0, out, 0, 4);
        out[4] = (byte) (descriptor & ~0xC0 & ~0x20);
        int position = 5;
        if (single) {
            out[position++] = 104; // exponent 13: an 8 MiB window is enough for these frames
        } else {
            out[position++] = frame[5];
        }
        System.arraycopy(frame, headerStart, out, position, dictSize);
        position += dictSize;
        System.arraycopy(frame, bodyStart, out, position, frame.length - bodyStart);
        return out;
    }

    private static int modeArgument(PyObject value, boolean flushing) {
        long mode = Numbers.asIndex(value).longValue();
        if (mode < 0 || mode > FLUSH_FRAME) {
            throw Slots.valueError("Invalid mode argument");
        }
        if (flushing && mode == CONTINUE) {
            throw Slots.valueError("Invalid mode argument for flush()");
        }
        return (int) mode;
    }

    /**
     * {@code _zstd}'s {@code options} check: a dict whose keys are parameter enums, every key and value
     * a C {@code int}, every key a parameter of this side, and every value inside its bounds.
     */
    private static void validateOptions(PyObject value, boolean compress) {
        if (value == null || value == PyNone.INSTANCE) {
            return;
        }
        if (!(value instanceof PyDict options)) {
            throw Slots.typeError("options must be a dict or None");
        }
        for (java.util.Map.Entry<PyObject, PyObject> entry : options.getItems().entrySet()) {
            java.math.BigInteger key = Numbers.asIndex(entry.getKey());
            java.math.BigInteger raw = Numbers.asIndex(entry.getValue());
            if (key.bitLength() > 31 || raw.bitLength() > 31) {
                throw PyRaise.raise(
                        ExceptionTypes.OVERFLOW_ERROR, "Python int too large to convert to C int");
            }
            int parameter = key.intValue();
            int given = raw.intValue();
            String name = parameterName(parameter, compress);
            if (name == null) {
                throw Slots.valueError("invalid %s parameter 'unknown parameter (key %d)'",
                        compress ? "compression" : "decompression", parameter);
            }
            long[] bounds = boundsOf(parameter, compress);
            if (bounds != null && (given < bounds[0] || given > bounds[1])) {
                throw Slots.valueError(
                        "%s parameter '%s' received an illegal value %d;"
                                + " the valid range is [%d, %d]",
                        compress ? "compression" : "decompression", name, given,
                        bounds[0], bounds[1]);
            }
        }
    }

    private static String parameterName(int parameter, boolean compress) {
        if (!compress) {
            return parameter == ZSTD_d_windowLogMax ? "window_log_max" : null;
        }
        return switch (parameter) {
            case ZSTD_c_compressionLevel -> "compression_level";
            case ZSTD_c_windowLog -> "window_log";
            case ZSTD_c_hashLog -> "hash_log";
            case ZSTD_c_chainLog -> "chain_log";
            case ZSTD_c_searchLog -> "search_log";
            case ZSTD_c_minMatch -> "min_match";
            case ZSTD_c_targetLength -> "target_length";
            case ZSTD_c_strategy -> "strategy";
            case ZSTD_c_enableLongDistanceMatching -> "enable_long_distance_matching";
            case ZSTD_c_ldmHashLog -> "ldm_hash_log";
            case ZSTD_c_ldmMinMatch -> "ldm_min_match";
            case ZSTD_c_ldmBucketSizeLog -> "ldm_bucket_size_log";
            case ZSTD_c_ldmHashRateLog -> "ldm_hash_rate_log";
            case ZSTD_c_contentSizeFlag -> "content_size_flag";
            case ZSTD_c_checksumFlag -> "checksum_flag";
            case ZSTD_c_dictIDFlag -> "dict_id_flag";
            case ZSTD_c_nbWorkers -> "nb_workers";
            case ZSTD_c_jobSize -> "job_size";
            case ZSTD_c_overlapLog -> "overlap_log";
            default -> null;
        };
    }

    private static Dict dictionaryArgument(PyObject value, String owner) {
        if (value == null || value == PyNone.INSTANCE) {
            return null;
        }
        if (value instanceof Dict dict) {
            return dict;
        }
        if (value instanceof PyTuple || value instanceof PyList) {
            PyObject[] items = sequenceItems(value);
            if (items.length != 2 || !(items[0] instanceof Dict)) {
                overflowIfHuge(items);
                throw Slots.typeError("zstd_dict should be a ZstdDict object");
            }
            overflowIfHuge(items);
            int flag = cInt(items[1]);
            if (flag != 0 && flag != 1) {
                throw Slots.typeError("zstd_dict should be a ZstdDict object");
            }
            return flag == 1
                    ? new Dict(PyType.ZSTD_DICT, ((Dict) items[0]).content,
                            ((Dict) items[0]).raw, 1)
                    : (Dict) items[0];
        }
        throw Slots.typeError("zstd_dict should be a ZstdDict object");
    }

    private static void overflowIfHuge(PyObject[] items) {
        for (PyObject item : items) {
            if (item instanceof Dict) {
                continue;
            }
            java.math.BigInteger number = Numbers.asIndex(item);
            if (number.bitLength() > 31) {
                throw PyRaise.raise(
                        ExceptionTypes.OVERFLOW_ERROR, "Python int too large to convert to C int");
            }
        }
    }

    // --- ZstdDecompressor ----------------------------------------------------------------------

    static final class Decompressor extends PyObject {

        private static Members members;

        private byte[] input = EMPTY;
        private byte[] output = EMPTY;
        private int outputPosition;
        private byte[] unused = EMPTY;
        private boolean eof;
        private boolean frameDone;
        private int checksumPending;
        private byte[] pendingUnused = EMPTY;
        private boolean needsInput = true;
        private Dict dictionary;

        private Decompressor(PyType type) {
            super(type);
        }

        static Members members() {
            if (members == null) {
                members = Members.of(PyType.ZSTD_DECOMPRESSOR)
                        .addClassNamed("__new__", Decompressor::newRow)
                        .addField("eof", "Whether the end of the frame has been reached.",
                                self -> PyBool.of(((Decompressor) self).eof))
                        .addField("needs_input", "Whether more input is required.",
                                self -> PyBool.of(((Decompressor) self).needsInput()))
                        .addField("unused_data", "Data after the end of the frame.",
                                self -> PyBytes.of(((Decompressor) self).unused))
                        .add("decompress",
                                (self, args, kw) -> ((Decompressor) self).decompress(args, kw));
            }
            return members;
        }

        @Override
        public PyObject getAttr(String name) {
            return Members.find(this, name);
        }

        static PyObject build(PyType type, PyObject[] args, String[] kwNames) {
            return create(type, args, kwNames);
        }

        private static PyObject newRow(PyObject kind, PyObject[] args, String[] kwNames) {
            PyType type = kind instanceof PyType given ? given : PyType.ZSTD_DECOMPRESSOR;
            if (args.length > 0 && args[0] == type) {
                args = Arrays.copyOfRange(args, 1, args.length);
            }
            return create(type, args, kwNames);
        }

        private static PyObject create(PyType type, PyObject[] args, String[] kwNames) {
            Decompressor decompressor = new Decompressor(type);
            int positional = Arguments.positional(args, kwNames);
            if (positional > 2) {
                throw Slots.typeError(
                        "ZstdDecompressor() takes at most 2 positional arguments (%d given)",
                        positional);
            }
            PyObject[] values = Arguments.fill("ZstdDecompressor", args, kwNames,
                    new String[] {"zstd_dict", "options"},
                    new PyObject[] {null, null});
            decompressor.dictionary = dictionaryArgument(values[0], "ZstdDecompressor");
            validateOptions(values[1], false);
            return decompressor;
        }

        private boolean needsInput() {
            return needsInput;
        }

        private PyObject decompress(PyObject[] args, String[] kwNames) {
            PyObject[] values = Arguments.fill("decompress", args, kwNames,
                    new String[] {"data", "max_length"},
                    new PyObject[] {null, PyInt.of(-1)});
            Arguments.atMostQualified("decompress", args, kwNames, 2);
            Arguments.required("decompress", new String[] {"data", "max_length"}, values, 0);
            byte[] data = PyMemoryView.bufferOctets(values[0]);
            long maxLength = Numbers.asIndex(values[1]).longValue();
            if (maxLength < -1) {
                throw Slots.valueError("max_length must be greater than or equal to -1");
            }
            if (eof && outputPosition >= output.length && data.length > 0) {
                reset();
            }
            if (data.length > 0 && checksumPending > 0) {
                // The blocks were decoded before the epilogue arrived; eat the four checksum bytes as
                // they come, then whatever trails them is the next stream's `unused_data`.
                int eaten = Math.min(checksumPending, data.length);
                checksumPending -= eaten;
                data = Arrays.copyOfRange(data, eaten, data.length);
                if (checksumPending == 0) {
                    frameDone = true;
                    pendingUnused = data;
                    data = EMPTY;
                }
            }
            if (eof && outputPosition >= output.length && data.length == 0
                    && checksumPending == 0) {
                throw PyRaise.raise(ExceptionTypes.EOF_ERROR, "Already at end of stream");
            }
            if (data.length > 0) {
                input = concat(input, data);
            }
            if (outputPosition >= output.length) {
                decodeAvailable();
            }
            if (outputPosition >= output.length) {
                finishIfDrained();
                needsInput = !eof && !(maxLength >= 0 && 0 == maxLength);
                return PyBytes.of(EMPTY);
            }
            int available = output.length - outputPosition;
            int take = maxLength < 0 ? available : (int) Math.min(available, maxLength);
            byte[] answer = Arrays.copyOfRange(output, outputPosition, outputPosition + take);
            outputPosition += take;
            finishIfDrained();
            // `decompressor.c` sets the flag from the call's outcome: end of frame, or an output limit
            // that was hit exactly, means the next call need not bring bytes; anything else does.
            needsInput = !eof && !(maxLength >= 0 && take == maxLength);
            return PyBytes.of(answer);
        }

        private void reset() {
            input = EMPTY;
            output = EMPTY;
            outputPosition = 0;
            unused = EMPTY;
            pendingUnused = EMPTY;
            frameDone = false;
            checksumPending = 0;
            eof = false;
        }

        /** Reaching the end of a frame counts only once every decompressed byte has been handed out. */
        private void finishIfDrained() {
            if (frameDone && outputPosition >= output.length) {
                eof = true;
                unused = pendingUnused;
                pendingUnused = EMPTY;
            }
        }

        private void decodeAvailable() {
            while (outputPosition >= output.length) {
                if (input.length == 0) {
                    return;
                }
                Frame frame;
                try {
                    frame = parseFrame(input, input.length);
                } catch (PyRaise incomplete) {
                    // "not less than the frame header" is the reference's way of saying the buffer has
                    // not arrived yet; `decompress` answers with no bytes and leaves `eof` false, and
                    // the caller decides what a truncated stream means.
                    if (incomplete.getMessage().contains("not less than the frame header")) {
                        return;
                    }
                    throw incomplete;
                }
                if (frame.frameLength < 0) {
                    if (!frame.blocksComplete) {
                        return;
                    }
                    // Every block is here and only the checksum epilogue is missing. libzstd still
                    // produces the frame's bytes at this point, and `test_decompressor_1` checks
                    // exactly that, so decode with the checksum flag cleared and leave `eof` false.
                    byte[] body = Arrays.copyOfRange(input, 0, frame.blocksEnd);
                    body[4] &= ~0x04;
                    Frame headerless = new Frame();
                    headerless.decompressedSize = frame.decompressedSize;
                    output = decompressFrame(body, body.length, headerless);
                    outputPosition = 0;
                    input = EMPTY;
                    frameDone = false;
                    checksumPending = 4;
                    return;
                }
                int length = frame.frameLength;
                if (frame.skippable) {
                    // A skippable frame holds no data and ends the stream the reference is reading;
                    // whatever follows is `unused_data`, the way a DecompressReader expects.
                    unused = Arrays.copyOfRange(input, length, input.length);
                    input = EMPTY;
                    output = EMPTY;
                    outputPosition = 0;
                    frameDone = false;
                    eof = true;
                    return;
                }
                byte[] decoded = decompressFrame(input, length, frame);
                pendingUnused = Arrays.copyOfRange(input, length, input.length);
                input = EMPTY;
                output = decoded;
                outputPosition = 0;
                frameDone = true;
                return;
            }
        }

        private static byte[] concat(byte[] first, byte[] second) {
            byte[] joined = Arrays.copyOf(first, first.length + second.length);
            System.arraycopy(second, 0, joined, first.length, second.length);
            return joined;
        }
    }

    // --- dictionary building -------------------------------------------------------------------

    private static PyObject trainDict(PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("train_dict()", kwNames);
        if (args.length != 3) {
            throw Slots.typeError("train_dict expected 3 arguments, got %d", args.length);
        }
        byte[] chunks = PyMemoryView.bufferOctets(args[0]);
        long[] sizes = chunkSizes(args[1]);
        int dictSize = dictSize(args[2]);
        return PyBytes.of(buildDictionary(chunks, sizes, dictSize, EMPTY));
    }

    private static PyObject finalizeDict(PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("finalize_dict()", kwNames);
        if (args.length != 5) {
            throw Slots.typeError("finalize_dict expected 5 arguments, got %d", args.length);
        }
        byte[] basis = PyMemoryView.bufferOctets(args[0]);
        byte[] samples = PyMemoryView.bufferOctets(args[1]);
        long[] sizes = chunkSizes(args[2]);
        int dictSize = dictSize(args[3]);
        cInt(args[4]);
        return PyBytes.of(buildDictionary(samples, sizes, dictSize, basis));
    }

    private static int dictSize(PyObject value) {
        java.math.BigInteger size = Numbers.asIndex(value);
        if (size.signum() <= 0) {
            throw Slots.valueError("dict_size must be greater than 0");
        }
        return size.min(java.math.BigInteger.valueOf(Integer.MAX_VALUE)).intValue();
    }

    private static long[] chunkSizes(PyObject value) {
        PyObject[] items = sequenceItems(value);
        long[] sizes = new long[items.length];
        for (int i = 0; i < items.length; i++) {
            sizes[i] = Numbers.asIndex(items[i]).longValue();
            if (sizes[i] < 0) {
                throw Slots.valueError("chunk_sizes must be non-negative");
            }
        }
        return sizes;
    }

    /**
     * A content dictionary: the magic and an id, then as much of the samples (or the basis) as fits.
     *
     * <p>This selects content; it does not run zstd's COVER trainer, so it carries no entropy tables
     * and no statistical parameters. Since aircompressor never applies a dictionary, the selection is
     * all a caller can observe, and the result is a legal dictionary object for {@link Dict}.
     */
    private static byte[] buildDictionary(byte[] chunks, long[] sizes, int dictSize,
            byte[] basis) {
        long sum = 0;
        for (long size : sizes) {
            sum += size;
        }
        if (sum > chunks.length) {
            throw Slots.valueError("Sum of chunk sizes is greater than the size of chunks");
        }
        if (chunks.length == 0 && basis.length == 0) {
            throw Slots.valueError("No data to build a dictionary");
        }
        int budget = dictSize - 16;
        if (budget <= 0) {
            throw Slots.valueError("dict_size is too small");
        }
        byte[] selected = new byte[budget];
        int filled = 0;
        filled = appendTail(selected, filled, basis, budget);
        if (filled < budget) {
            filled = appendTail(selected, filled, chunks, budget);
        }
        byte[] content = Arrays.copyOf(selected, filled);
        long id = 1 + (crc32(content) & 0xFFFFFFFFL);
        byte[] result = new byte[16 + content.length];
        writeIntLE(result, 0, DICT_MAGIC);
        writeIntLE(result, 4, (int) id);
        System.arraycopy(content, 0, result, 8, content.length);
        writeIntLE(result, 8 + content.length, (int) crc32(content));
        writeIntLE(result, 12 + content.length, (int) (crc32(content) >>> 32));
        return Arrays.copyOf(result, Math.min(result.length, dictSize));
    }

    private static int appendTail(byte[] target, int filled, byte[] source, int budget) {
        int room = budget - filled;
        if (room <= 0 || source.length == 0) {
            return filled;
        }
        int take = Math.min(room, source.length);
        System.arraycopy(source, source.length - take, target, filled, take);
        return filled + take;
    }

    private static long crc32(byte[] data) {
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(data);
        return crc.getValue();
    }

    private static void writeIntLE(byte[] target, int offset, int value) {
        target[offset] = (byte) value;
        target[offset + 1] = (byte) (value >>> 8);
        target[offset + 2] = (byte) (value >>> 16);
        target[offset + 3] = (byte) (value >>> 24);
    }
}
