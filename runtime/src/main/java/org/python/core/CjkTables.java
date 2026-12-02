package org.python.core;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;

/**
 * The mapping tables behind the CJK codecs, generated from the reference's own codecs by
 * {@code runtime/tools/gen_cjk_tables.py}.
 *
 * <p>The resource holds, for each codec, every sequence the reference decodes and every code point
 * it encodes, plus the base/modifier pairs some of the JIS X 0213 and Big5-HKSCS encoders combine.
 * GB18030's four-byte form is algorithmic in the reference and is stored as pointer runs.
 *
 * <p>The whole resource is parsed once, the first time a CJK codec is asked for a table; a codec's
 * table is then three hash maps and two lead-byte bitmaps.
 */
final class CjkTables {

    private static final String RESOURCE = "/org/python/core/cjk-tables.txt.gz";

    /** One codec's tables. */
    static final class Codec {
        final String name;
        private final Map<Long, int[]> decode = new HashMap<>();
        private final Map<Integer, byte[]> encode = new HashMap<>();
        private final Map<Integer, byte[]> exceptions = new HashMap<>();
        private final Map<Long, byte[]> pairs = new HashMap<>();
        private final Set<Integer> pairBases = new HashSet<>();
        private final boolean[] single = new boolean[256];
        private final boolean[] lead2 = new boolean[256];
        private final boolean[] lead3 = new boolean[256];
        private boolean gb18030;
        private long[] segPtr = new long[0];
        private long[] segCp = new long[0];
        private long[] segEnd = new long[0];
        private long[] cpPtr = new long[0];
        private long[] cpStart = new long[0];
        private long[] cpEnd = new long[0];

        Codec(String name) {
            this.name = name;
        }

        /** The text one stored sequence decodes to, or null when the sequence is not in the table. */
        String decode(byte[] data, int at, int length) {
            int[] cps = decode.get(key(data, at, length));
            if (cps == null) {
                return null;
            }
            return new String(cps, 0, cps.length);
        }

        /** The reference's canonical encoding of one code point, or null. */
        byte[] encode(int codePoint) {
            byte[] found = encode.get(codePoint);
            if (found != null) {
                return found;
            }
            if (gb18030) {
                found = exceptions.get(codePoint);
                if (found != null) {
                    return found;
                }
                return gbPointer(codePoint);
            }
            return null;
        }

        /** The encoding of a base character and its combining modifier, or null for no pair. */
        byte[] pair(int first, int second) {
            return pairs.get(((long) first << 32) | (second & 0xffffffffL));
        }

        boolean isPairBase(int codePoint) {
            return pairBases.contains(codePoint);
        }

        boolean isSingle(int octet) {
            return single[octet];
        }

        boolean isThree(int octet) {
            return lead3[octet];
        }

        /** GB18030's four-byte leads: every octet from 0x81 to 0xFE. */
        boolean isGbLead(int octet) {
            return gb18030 && octet >= 0x81 && octet <= 0xfe;
        }

        /** GB18030's four-byte sequence for a code point, when the two-byte table does not cover it. */
        byte[] gbPointer(int codePoint) {
            int at = upperBound(cpStart, codePoint) - 1;
            if (at < 0 || codePoint >= cpEnd[at]) {
                return null;
            }
            long pointer = cpPtr[at] + (codePoint - cpStart[at]);
            return pointerBytes(pointer);
        }

        /** GB18030's four-byte decode; null when the pointer is unassigned or the form is wrong. */
        String gbDecode(byte[] data, int at) {
            int b2 = data[at + 1] & 0xff;
            int b3 = data[at + 2] & 0xff;
            int b4 = data[at + 3] & 0xff;
            if (b2 < 0x30 || b2 > 0x39 || b3 < 0x81 || b3 > 0xfe || b4 < 0x30 || b4 > 0x39) {
                return null;
            }
            long pointer = ((((data[at] & 0xff) - 0x81) * 10L + (b2 - 0x30)) * 126
                    + (b3 - 0x81)) * 10 + (b4 - 0x30);
            int slot = upperBound(segPtr, pointer) - 1;
            if (slot < 0 || pointer >= segEnd[slot]) {
                return null;
            }
            int codePoint = (int) (segCp[slot] + (pointer - segPtr[slot]));
            return new String(Character.toChars(codePoint));
        }

        private static byte[] pointerBytes(long pointer) {
            int b4 = (int) (pointer % 10);
            pointer /= 10;
            int b3 = (int) (pointer % 126);
            pointer /= 126;
            int b2 = (int) (pointer % 10);
            pointer /= 10;
            return new byte[] {(byte) (pointer + 0x81), (byte) (b2 + 0x30),
                    (byte) (b3 + 0x81), (byte) (b4 + 0x30)};
        }
    }

    private static Map<String, Codec> loaded;
    private static int[] latin7;

    private CjkTables() {}

    /** One codec's tables, by the name the reference uses. */
    static synchronized Codec get(String name) {
        if (loaded == null) {
            loaded = load();
        }
        return loaded.get(name);
    }

    /** ISO-8859-7's upper half, as ISO-2022-JP-2's G2 plane needs it; 0 marks an unused octet. */
    static synchronized int[] latin7() {
        if (loaded == null) {
            loaded = load();
        }
        return latin7;
    }

    private static Map<String, Codec> load() {
        Map<String, Codec> all = new HashMap<>();
        try (InputStream raw = CjkTables.class.getResourceAsStream(RESOURCE)) {
            if (raw == null) {
                throw new IllegalStateException("missing codec table resource " + RESOURCE);
            }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    new GZIPInputStream(raw), StandardCharsets.UTF_8))) {
                String line;
                Codec current = null;
                int[] latin = new int[96];
                while ((line = reader.readLine()) != null) {
                    if (line.isEmpty() || line.equals("1")) {
                        continue;
                    }
                    char kind = line.charAt(0);
                    if (kind == '@') {
                        String name = line.substring(1);
                        if ("iso8859_7".equals(name)) {
                            current = null;
                        } else {
                            current = new Codec(name);
                            all.put(name, current);
                        }
                        continue;
                    }
                    String body = line.substring(2);
                    if (current == null) {
                        if (kind == 'U') {
                            String[] fields = body.split("\\+");
                            for (int at = 0; at < fields.length && at < 96; at++) {
                                latin[at] = Integer.parseInt(fields[at], 16);
                            }
                        }
                        continue;
                    }
                    switch (kind) {
                        case 'D' -> decodeLine(current, body);
                        case 'E' -> encodeLine(current, body);
                        case 'P' -> pairLine(current, body);
                        case 'R' -> rangeLine(current, body);
                        case 'X' -> exceptionLine(current, body);
                        default -> {
                        }
                    }
                }
                latin7 = latin;
            }
        } catch (java.io.IOException failed) {
            throw new IllegalStateException("cannot read the codec tables", failed);
        }
        return all;
    }

    private static void decodeLine(Codec codec, String body) {
        int space = body.indexOf(' ');
        byte[] bytes = hex(body.substring(0, space));
        String[] fields = body.substring(space + 1).split("\\+");
        int[] cps = new int[fields.length];
        for (int at = 0; at < fields.length; at++) {
            cps[at] = Integer.parseInt(fields[at], 16);
        }
        codec.decode.put(key(bytes, 0, bytes.length), cps);
        int lead = bytes[0] & 0xff;
        if (bytes.length == 1) {
            codec.single[lead] = true;
        } else if (bytes.length == 2) {
            codec.lead2[lead] = true;
        } else if (bytes.length == 3) {
            codec.lead3[lead] = true;
        }
        if (bytes.length == 4) {
            codec.gb18030 = true;
        }
    }

    private static void encodeLine(Codec codec, String body) {
        int space = body.indexOf(' ');
        int codePoint = Integer.parseInt(body.substring(0, space), 16);
        codec.encode.put(codePoint, hex(body.substring(space + 1)));
    }

    private static void pairLine(Codec codec, String body) {
        String[] fields = body.split(" ");
        int first = Integer.parseInt(fields[0], 16);
        int second = Integer.parseInt(fields[1], 16);
        codec.pairs.put(((long) first << 32) | (second & 0xffffffffL), hex(fields[2]));
        codec.pairBases.add(first);
    }

    private static void rangeLine(Codec codec, String body) {
        String[] fields = body.split(" ");
        long pointer = Long.parseLong(fields[0], 16);
        long codePoint = Long.parseLong(fields[1], 16);
        long count = Long.parseLong(fields[2], 16);
        codec.segPtr = append(codec.segPtr, pointer);
        codec.segCp = append(codec.segCp, codePoint);
        codec.segEnd = append(codec.segEnd, pointer + count);
        codec.gb18030 = true;
        // And the same runs keyed by code point, for the encoding direction.
        int at = 0;
        while (at < codec.cpStart.length && codec.cpStart[at] < codePoint) {
            at++;
        }
        codec.cpStart = insert(codec.cpStart, at, codePoint);
        codec.cpPtr = insert(codec.cpPtr, at, pointer);
        codec.cpEnd = insert(codec.cpEnd, at, codePoint + count);
    }

    private static void exceptionLine(Codec codec, String body) {
        int space = body.indexOf(' ');
        codec.exceptions.put(Integer.parseInt(body.substring(0, space), 16),
                hex(body.substring(space + 1)));
    }

    private static byte[] hex(String text) {
        int length = text.length() / 2;
        byte[] out = new byte[length];
        for (int at = 0; at < length; at++) {
            out[at] = (byte) Integer.parseInt(text.substring(at * 2, at * 2 + 2), 16);
        }
        return out;
    }

    private static long key(byte[] data, int at, int length) {
        long low = 0;
        for (int step = 0; step < length; step++) {
            low = (low << 8) | (data[at + step] & 0xff);
        }
        return ((long) length << 32) | low;
    }

    private static int upperBound(long[] values, long wanted) {
        int low = 0;
        int high = values.length;
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (values[middle] <= wanted) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        return low;
    }

    private static long[] append(long[] values, long value) {
        long[] out = java.util.Arrays.copyOf(values, values.length + 1);
        out[values.length] = value;
        return out;
    }

    private static long[] insert(long[] values, int at, long value) {
        long[] out = new long[values.length + 1];
        System.arraycopy(values, 0, out, 0, at);
        out[at] = value;
        System.arraycopy(values, at, out, at + 1, values.length - at);
        return out;
    }
}
