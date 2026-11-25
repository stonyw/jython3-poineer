package org.python.core;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;

import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream;

/**
 * {@code _bz2}: the two classes {@code bz2} is written over.
 *
 * <p>Compression is {@link BZip2CompressorOutputStream} from commons-compress, whose block and
 * Huffman coding reproduce libbzip2 byte for byte on the samples measured here (levels 1, 5 and 9,
 * including the empty stream {@code BZh9\x17rE8P\x90...}). Decompression is a transcription of
 * libbzip2's {@code decompress.c} in this file: the prebuilt decoder is the one piece of the C
 * module's behaviour that a Java library cannot reproduce, because the reference distinguishes a
 * stream that merely ended early from one that is corrupt, and only the former is allowed to come
 * back as a short read. See {@code docs/plan/hard-walls-and-deviations.md} for the one named
 * deviation: a block with the deprecated {@code randomised} bit set is reported as a data error
 * rather than decoded.
 */
final class Bz2Module {

    private static final byte[] EMPTY = new byte[0];

    private Bz2Module() {
    }

    static PyModule newModule() {
        PyModule module = new PyModule("_bz2");
        PyRuntime.markBuiltIn(module, "_bz2");
        module.set("BZ2Compressor", PyType.BZ2_COMPRESSOR);
        module.set("BZ2Decompressor", PyType.BZ2_DECOMPRESSOR);
        Compressor.members();
        Decompressor.members();
        return module;
    }

    static boolean constructs(PyType type) {
        return type == PyType.BZ2_COMPRESSOR || type == PyType.BZ2_DECOMPRESSOR;
    }

    static PyObject constructWithType(PyType type, PyObject[] args, String[] kwNames) {
        if (type == PyType.BZ2_COMPRESSOR) {
            return Compressor.build(type, args, kwNames);
        }
        return Decompressor.build(type, args, kwNames);
    }

    // --- BZ2Compressor -------------------------------------------------------------------------

    static final class Compressor extends PyObject {

        private static Members members;

        private final int level;
        private final ByteArrayOutputStream sink = new ByteArrayOutputStream();
        private BZip2CompressorOutputStream out;
        private int drained;
        private boolean flushed;

        private Compressor(PyType type, int level) {
            super(type);
            this.level = level;
            try {
                this.out = new BZip2CompressorOutputStream(sink, level);
            } catch (java.io.IOException e) {
                throw PyRaise.raise(ExceptionTypes.OS_ERROR, e.getMessage());
            }
        }

        static Members members() {
            if (members == null) {
                members = Members.of(PyType.BZ2_COMPRESSOR)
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
            return new Compressor(type, levelArgument(args, kwNames));
        }

        private static PyObject newRow(PyObject kind, PyObject[] args, String[] kwNames) {
            PyType type = kind instanceof PyType given ? given : PyType.BZ2_COMPRESSOR;
            if (args.length > 0 && args[0] == type) {
                args = java.util.Arrays.copyOfRange(args, 1, args.length);
            }
            return new Compressor(type, levelArgument(args, kwNames));
        }

        private static int levelArgument(PyObject[] args, String[] kwNames) {
            int positional = Arguments.positional(args, kwNames);
            if (positional > 1) {
                throw Slots.typeError(
                        "BZ2Compressor() takes at most 1 argument (%d given)", positional);
            }
            PyObject[] values = Arguments.fill(
                    "BZ2Compressor",
                    args,
                    kwNames,
                    new String[] {"compresslevel"},
                    new PyObject[] {PyInt.of(9)});
            int level = (int) Numbers.clipped(values[0]);
            if (level < 1 || level > 9) {
                throw Slots.valueError("compresslevel must be between 1 and 9");
            }
            return level;
        }

        private PyObject init(PyObject[] args, String[] kwNames) {
            // `__init__` may be called again on a finished compressor; the reference resets it.
            Arguments.none("BZ2Compressor.__init__()", args, kwNames);
            return PyNone.INSTANCE;
        }

        private PyObject compress(PyObject[] args, String[] kwNames) {
            Arguments.exactlyOne("BZ2Compressor.compress()", args, kwNames);
            if (flushed) {
                throw Slots.valueError("Compressor has been flushed");
            }
            try {
                out.write(PyMemoryView.bufferOctets(args[0]));
                out.flush();
            } catch (java.io.IOException e) {
                throw PyRaise.raise(ExceptionTypes.OS_ERROR, e.getMessage());
            }
            return PyBytes.of(drain());
        }

        private PyObject flush(PyObject[] args, String[] kwNames) {
            Arguments.none("BZ2Compressor.flush()", args, kwNames);
            if (flushed) {
                throw Slots.valueError("Repeated call to flush()");
            }
            try {
                out.finish();
                out.flush();
            } catch (java.io.IOException e) {
                throw PyRaise.raise(ExceptionTypes.OS_ERROR, e.getMessage());
            }
            flushed = true;
            return PyBytes.of(drain());
        }

        private byte[] drain() {
            byte[] all = sink.toByteArray();
            byte[] fresh = java.util.Arrays.copyOfRange(all, drained, all.length);
            drained = all.length;
            return fresh;
        }

        private static PyObject reduce(PyObject self, PyObject[] args, String[] kwNames) {
            throw Slots.typeError("cannot pickle '%s' object", self.getType().filedName());
        }
    }

    // --- BZ2Decompressor -----------------------------------------------------------------------

    static final class Decompressor extends PyObject {

        private static Members members;

        private byte[] input = EMPTY;
        private Decoded decoded;
        private int decodedLength = -1;
        private int emitted;
        private boolean failed;
        private boolean eof;

        private Decompressor(PyType type) {
            super(type);
        }

        static Members members() {
            if (members == null) {
                members = Members.of(PyType.BZ2_DECOMPRESSOR)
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
                    return PyBool.of(!failed && !eof && emitted >= output().length);
                case "unused_data":
                    return PyBytes.of(unusedData());
                default:
                    return Members.find(this, name);
            }
        }

        static PyObject build(PyType type, PyObject[] args, String[] kwNames) {
            Arguments.none("BZ2Decompressor", args, kwNames);
            return new Decompressor(type);
        }

        private static PyObject newRow(PyObject kind, PyObject[] args, String[] kwNames) {
            PyType type = kind instanceof PyType given ? given : PyType.BZ2_DECOMPRESSOR;
            if (args.length > 0 && args[0] == type) {
                args = Arrays.copyOfRange(args, 1, args.length);
            }
            Arguments.none("BZ2Decompressor.__new__", args, kwNames);
            return new Decompressor(type);
        }

        private PyObject init(PyObject[] args, String[] kwNames) {
            Arguments.none("BZ2Decompressor.__init__()", args, kwNames);
            input = EMPTY;
            decoded = null;
            decodedLength = -1;
            emitted = 0;
            failed = false;
            eof = false;
            return PyNone.INSTANCE;
        }

        private byte[] output() {
            return decoded == null ? EMPTY : decoded.output;
        }

        private byte[] unusedData() {
            if (decoded == null || !decoded.ended) {
                return EMPTY;
            }
            int from = Math.min(decoded.consumed, input.length);
            return Arrays.copyOfRange(input, from, input.length);
        }

        private PyObject decompress(PyObject[] args, String[] kwNames) {
            if (failed) {
                throw Slots.valueError("Decompressor is unusable after a previous error");
            }
            if (eof) {
                throw PyRaise.raise(ExceptionTypes.EOF_ERROR, "End of stream already reached");
            }
            if (args.length < 1) {
                throw Slots.typeError(
                        "decompress() takes at least 1 argument (0 given)");
            }
            if (args.length > 2) {
                throw Slots.typeError(
                        "decompress() takes at most 2 arguments (%d given)", args.length);
            }
            byte[] data = PyMemoryView.bufferOctets(args[0]);
            long maxLength = -1;
            if (args.length == 2) {
                maxLength = Numbers.clipped(args[1]);
            }

            if (data.length != 0) {
                byte[] grown = Arrays.copyOf(input, input.length + data.length);
                System.arraycopy(data, 0, grown, input.length, data.length);
                input = grown;
            }
            if (decoded == null || input.length != decodedLength) {
                decoded = Bz2Decoder.decode(input);
                decodedLength = input.length;
            }
            if (decoded.failed) {
                failed = true;
                throw PyRaise.raise(ExceptionTypes.OS_ERROR, "Invalid data stream");
            }

            byte[] out = decoded.output;
            int available = out.length - emitted;
            int take = maxLength < 0 ? available : (int) Math.min(Math.max(maxLength, 0), available);
            byte[] result = Arrays.copyOfRange(out, emitted, emitted + take);
            emitted += take;
            eof = decoded.ended && emitted >= out.length;
            return PyBytes.of(result);
        }

        private static PyObject reduce(PyObject self, PyObject[] args, String[] kwNames) {
            throw Slots.typeError("cannot pickle '%s' object", self.getType().filedName());
        }
    }

    // --- the decoder ---------------------------------------------------------------------------

    /** What one pass over an input prefix could make of it. */
    static final class Decoded {
        final byte[] output;
        final boolean ended;
        final int consumed;
        final boolean failed;

        Decoded(byte[] output, boolean ended, int consumed, boolean failed) {
            this.output = output;
            this.ended = ended;
            this.consumed = consumed;
            this.failed = failed;
        }
    }

    private static final class NeedMore extends RuntimeException {
        static final NeedMore NEED_MORE = new NeedMore();

        private NeedMore() {
            super(null, null, false, false);
        }
    }

    private static final class BadData extends RuntimeException {
        static final BadData BAD_DATA = new BadData();

        private BadData() {
            super(null, null, false, false);
        }
    }

    static final class Bz2Decoder {

        private static final int MAX_CODE_LEN = 23;
        private static final int[] CRC = new int[256];

        static {
            for (int i = 0; i < 256; i++) {
                int c = i << 24;
                for (int k = 0; k < 8; k++) {
                    c = (c & 0x80000000) != 0 ? (c << 1) ^ 0x04C11DB7 : c << 1;
                }
                CRC[i] = c;
            }
        }

        private Bz2Decoder() {
        }

        static Decoded decode(byte[] in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try {
                if (in.length < 4) {
                    throw NeedMore.NEED_MORE;
                }
                if (in[0] != 'B' || in[1] != 'Z' || in[2] != 'h') {
                    throw BadData.BAD_DATA;
                }
                int level = in[3] - '0';
                if (level < 1 || level > 9) {
                    throw BadData.BAD_DATA;
                }
                Bits bits = new Bits(in, 4);
                int combined = 0;
                while (true) {
                    long magic = bits.readLong(48);
                    if (magic == 0x314159265359L) {
                        int storedCrc = (int) bits.readLong(32);
                        if (bits.readBit() != 0) {
                            // The deprecated randomised flag: named deviation.
                            throw BadData.BAD_DATA;
                        }
                        int origPtr = (int) bits.readLong(24);
                        combined = Integer.rotateLeft(combined, 1) ^ decodeBlock(bits, out, level, origPtr, storedCrc);
                    } else if (magic == 0x177245385090L) {
                        int storedCombined = (int) bits.readLong(32);
                        if (storedCombined != combined) {
                            throw BadData.BAD_DATA;
                        }
                        return new Decoded(out.toByteArray(), true, bits.bytePosition(), false);
                    } else {
                        throw BadData.BAD_DATA;
                    }
                }
            } catch (NeedMore more) {
                return new Decoded(out.toByteArray(), false, in.length, false);
            } catch (BadData bad) {
                return new Decoded(EMPTY, false, 0, true);
            }
        }

        private static int decodeBlock(
                Bits bits, ByteArrayOutputStream out, int level, int origPtr, int storedCrc) {
            boolean[] inUse16 = new boolean[16];
            for (int i = 0; i < 16; i++) {
                inUse16[i] = bits.readBit() == 1;
            }
            int nInUse = 0;
            boolean[] inUse = new boolean[256];
            for (int i = 0; i < 16; i++) {
                if (inUse16[i]) {
                    for (int j = 0; j < 16; j++) {
                        if (bits.readBit() == 1) {
                            inUse[i * 16 + j] = true;
                            nInUse++;
                        }
                    }
                }
            }
            if (nInUse == 0) {
                throw BadData.BAD_DATA;
            }
            byte[] seqToUnseq = new byte[nInUse];
            int at = 0;
            for (int i = 0; i < 256; i++) {
                if (inUse[i]) {
                    seqToUnseq[at++] = (byte) i;
                }
            }
            int alphaSize = nInUse + 2;
            int nGroups = (int) bits.readLong(3);
            if (nGroups < 2 || nGroups > 6) {
                throw BadData.BAD_DATA;
            }
            int nSelectors = (int) bits.readLong(15);
            if (nSelectors < 1) {
                throw BadData.BAD_DATA;
            }
            int[] selectorMtf = new int[nSelectors];
            for (int i = 0; i < nSelectors; i++) {
                int j = 0;
                while (bits.readBit() == 1) {
                    j++;
                    if (j >= nGroups) {
                        throw BadData.BAD_DATA;
                    }
                }
                selectorMtf[i] = j;
            }
            int[] selectors = new int[nSelectors];
            int[] order = new int[nGroups];
            for (int i = 0; i < nGroups; i++) {
                order[i] = i;
            }
            for (int i = 0; i < nSelectors; i++) {
                int j = selectorMtf[i];
                int tmp = order[j];
                while (j > 0) {
                    order[j] = order[j - 1];
                    j--;
                }
                order[0] = tmp;
                selectors[i] = tmp;
            }
            int[][] lengths = new int[nGroups][alphaSize];
            for (int t = 0; t < nGroups; t++) {
                int curr = (int) bits.readLong(5);
                for (int i = 0; i < alphaSize; i++) {
                    while (true) {
                        if (curr < 1 || curr > 20) {
                            throw BadData.BAD_DATA;
                        }
                        if (bits.readBit() == 0) {
                            break;
                        }
                        if (bits.readBit() == 0) {
                            curr++;
                        } else {
                            curr--;
                        }
                    }
                    lengths[t][i] = curr;
                }
            }
            int[][] limit = new int[nGroups][MAX_CODE_LEN];
            int[][] base = new int[nGroups][MAX_CODE_LEN];
            int[][] perm = new int[nGroups][alphaSize];
            int[] minLens = new int[nGroups];
            for (int t = 0; t < nGroups; t++) {
                int min = 32;
                int max = 0;
                for (int i = 0; i < alphaSize; i++) {
                    int len = lengths[t][i];
                    if (len < min) {
                        min = len;
                    }
                    if (len > max) {
                        max = len;
                    }
                }
                if (max == 0) {
                    throw BadData.BAD_DATA;
                }
                minLens[t] = min;
                buildTables(limit[t], base[t], perm[t], lengths[t], min, max, alphaSize);
            }

            int blockSizeMax = level * 100000;
            int[] unzftab = new int[256];
            int[] yy = new int[256];
            for (int i = 0; i < 256; i++) {
                yy[i] = i;
            }
            byte[] ll8 = new byte[blockSizeMax];
            int nblock = 0;
            int eob = nInUse + 1;
            int groupNo = -1;
            int groupPos = 0;
            while (true) {
                if (groupPos == 0) {
                    groupNo++;
                    if (groupNo >= nSelectors) {
                        throw BadData.BAD_DATA;
                    }
                    groupPos = 50;
                }
                groupPos--;
                int sym = symbol(bits, selectors[groupNo], limit, base, perm, minLens);
                if (sym == eob) {
                    break;
                }
                if (sym <= 1) {
                    int es = -1;
                    int n = 1;
                    do {
                        if (n >= 2 * 1024 * 1024) {
                            throw BadData.BAD_DATA;
                        }
                        es += sym == 0 ? n : 2 * n;
                        n <<= 1;
                        if (groupPos == 0) {
                            groupNo++;
                            if (groupNo >= nSelectors) {
                                throw BadData.BAD_DATA;
                            }
                            groupPos = 50;
                        }
                        groupPos--;
                        sym = symbol(bits, selectors[groupNo], limit, base, perm, minLens);
                    } while (sym <= 1);
                    es++;
                    if (nblock + es > blockSizeMax) {
                        throw BadData.BAD_DATA;
                    }
                    int uch = seqToUnseq[yy[0]] & 0xff;
                    unzftab[uch] += es;
                    for (int j = 0; j < es; j++) {
                        ll8[nblock++] = (byte) uch;
                    }
                    if (sym == eob) {
                        break;
                    }
                }
                int nn = sym - 1;
                if (nn >= nInUse) {
                    throw BadData.BAD_DATA;
                }
                int uch = seqToUnseq[yy[nn]] & 0xff;
                unzftab[uch]++;
                ll8[nblock++] = (byte) uch;
                int tmp = yy[nn];
                for (int j = nn; j > 0; j--) {
                    yy[j] = yy[j - 1];
                }
                yy[0] = tmp;
            }

            int[] cftab = new int[257];
            for (int i = 0; i < 256; i++) {
                cftab[i + 1] = unzftab[i];
            }
            for (int i = 1; i <= 256; i++) {
                cftab[i] += cftab[i - 1];
            }
            int[] tt = new int[nblock];
            for (int i = 0; i < nblock; i++) {
                tt[cftab[ll8[i] & 0xff]++] = i;
            }
            if (origPtr < 0 || origPtr >= nblock) {
                throw BadData.BAD_DATA;
            }
            int crc = 0xFFFFFFFF;
            if (nblock > 0) {
                int tPos = tt[origPtr];
                int prev = -1;
                int count = 0;
                int i = 0;
                while (i < nblock) {
                    int ch = ll8[tPos] & 0xff;
                    tPos = tt[tPos];
                    i++;
                    crc = (crc << 8) ^ CRC[((crc >>> 24) ^ ch) & 0xff];
                    out.write(ch);
                    if (ch != prev) {
                        prev = ch;
                        count = 1;
                    } else {
                        count++;
                        if (count == 4) {
                            if (i >= nblock) {
                                throw BadData.BAD_DATA;
                            }
                            int z = ll8[tPos] & 0xff;
                            tPos = tt[tPos];
                            i++;
                            for (int j = 0; j < z; j++) {
                                crc = (crc << 8) ^ CRC[((crc >>> 24) ^ ch) & 0xff];
                                out.write(ch);
                            }
                            count = 0;
                        }
                    }
                }
            }
            crc = ~crc;
            if (crc != storedCrc) {
                throw BadData.BAD_DATA;
            }
            return crc;
        }

        private static int symbol(
                Bits bits,
                int group,
                int[][] limit,
                int[][] base,
                int[][] perm,
                int[] minLens) {
            int zn = minLens[group];
            int zvec = (int) bits.readLong(zn);
            while (zn < MAX_CODE_LEN && zvec > limit[group][zn]) {
                zn++;
                if (zn >= MAX_CODE_LEN) {
                    throw BadData.BAD_DATA;
                }
                zvec = (zvec << 1) | bits.readBit();
            }
            if (zn >= MAX_CODE_LEN) {
                throw BadData.BAD_DATA;
            }
            int index = zvec - base[group][zn];
            if (index < 0 || index >= perm[group].length) {
                throw BadData.BAD_DATA;
            }
            return perm[group][index];
        }

        private static void buildTables(
                int[] limit,
                int[] base,
                int[] perm,
                int[] length,
                int minLen,
                int maxLen,
                int alphaSize) {
            int pp = 0;
            for (int i = minLen; i <= maxLen; i++) {
                for (int j = 0; j < alphaSize; j++) {
                    if (length[j] == i) {
                        perm[pp++] = j;
                    }
                }
            }
            Arrays.fill(base, 0);
            for (int i = 0; i < alphaSize; i++) {
                base[length[i] + 1]++;
            }
            for (int i = 1; i < MAX_CODE_LEN; i++) {
                base[i] += base[i - 1];
            }
            Arrays.fill(limit, 0);
            int vec = 0;
            for (int i = minLen; i <= maxLen; i++) {
                vec += base[i + 1] - base[i];
                limit[i] = vec - 1;
                vec <<= 1;
            }
            for (int i = minLen + 1; i <= maxLen; i++) {
                base[i] = ((limit[i - 1] + 1) << 1) - base[i];
            }
        }

        /** A most-significant-bit-first reader, the bit order libbzip2's {@code bsGetBit} uses. */
        private static final class Bits {
            private final byte[] data;
            private int pos;
            private int bit;

            Bits(byte[] data, int start) {
                this.data = data;
                this.pos = start;
            }

            int readBit() {
                if (pos >= data.length) {
                    throw NeedMore.NEED_MORE;
                }
                int value = (data[pos] >> (7 - bit)) & 1;
                bit++;
                if (bit == 8) {
                    bit = 0;
                    pos++;
                }
                return value;
            }

            long readLong(int count) {
                long value = 0;
                for (int i = 0; i < count; i++) {
                    value = (value << 1) | readBit();
                }
                return value;
            }

            int bytePosition() {
                return bit == 0 ? pos : pos + 1;
            }
        }
    }
}
