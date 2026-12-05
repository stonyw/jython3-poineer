package org.python.core;

import java.math.BigInteger;

/**
 * Hashing, split by what has to match CPython and what cannot.
 *
 * Numeric hashes must match: Python guarantees {@code hash(1) == hash(1.0) == hash(True)}, so a
 * {@code {1: 'a'}} lookup has to find the key written as {@code True}. Text and byte hashes cannot
 * match across runs — CPython seeds SipHash13 with a per-process random value — but their shape is
 * the reference's: {@link #siphash13} over the bytes of a {@code str}'s internal representation, a
 * {@code bytes} value, or a {@code memoryview} window, keyed from the 24-byte {@code _Py_HashSecret}.
 *
 * <p>The secret is chosen once, when this class is first touched: {@code PYTHONHASHSEED=0} leaves it
 * zero and turns randomization off, any other number is expanded through the reference's LCG, and an
 * unset value (or {@code random}) asks the operating system for 24 bytes. {@code -R} forces
 * randomization, while {@code -E}/{@code -I} keep the environment's seed out of the decision; the
 * launcher publishes those two switches as system properties before anything Python-level runs,
 * so the choice is made before a map can cache a hash. Python 3.14 hashes with SipHash13, which is
 * why {@code sys.hash_info} names that algorithm and reports 128 seed bits.
 */
public final class PyHash {

    /** 2**61 - 1, the numeric hash modulus. */
    public static final BigInteger MODULUS = BigInteger.ONE.shiftLeft(61).subtract(BigInteger.ONE);

    public static final long INF = 314159;
    public static final long IMAG = 1000003;

    // xxhash64 constants, as used by CPython's tuple hash. Hex, because two of them exceed
    // Long.MAX_VALUE and Java has no unsigned decimal literal.
    private static final long XXPRIME_1 = 0x9E3779B185EBCA87L;
    private static final long XXPRIME_2 = 0xC2B2AE3D27D4EB4FL;
    private static final long XXPRIME_5 = 0x27D4EB2F165667C5L;

    private PyHash() {
    }

    /** -1 signals "error" in CPython's C API, so it is never a legitimate hash. */
    public static long avoidMinusOne(long h) {
        return h == -1 ? -2 : h;
    }

    /**
     * {@code hash(int)}. CPython short-circuits values that fit one internal digit, but the
     * general path is the same function: reduce the magnitude mod 2**61-1, then restore the sign.
     */
    public static long intHash(BigInteger value) {
        long x = value.abs().mod(MODULUS).longValue();
        if (value.signum() < 0) {
            x = -x;
        }
        return avoidMinusOne(x);
    }

    /**
     * {@code hash(float)}, the CPython {@code _Py_HashDouble} loop: pull 28 bits of the mantissa
     * at a time and rotate the exponent into the same modulus. Bit-for-bit, so that
     * {@code hash(10.0**20)} equals {@code hash(10**20)}.
     */
    public static long floatHash(double v) {
        if (Double.isNaN(v)) {
            // CPython hashes NaN by object address, which is not reproducible by design.
            return 0;
        }
        if (Double.isInfinite(v)) {
            return v > 0 ? INF : -INF;
        }
        double m = Math.abs(v);
        if (m == 0.0) {
            return 0;
        }
        int e = Math.getExponent(m) + 1;
        m = Math.scalb(m, -e);

        long x = 0;
        while (m != 0.0) {
            x = ((x << 28) & MODULUS.longValue()) | (x >> (61 - 28));
            m *= 268435456.0;
            e -= 28;
            long y = (long) m;
            m -= y;
            x += y;
            if (x >= MODULUS.longValue()) {
                x -= MODULUS.longValue();
            }
        }
        e = e >= 0 ? e % 61 : 61 - 1 - ((-1 - e) % 61);
        x = ((x << e) & MODULUS.longValue()) | (x >> (61 - e));
        if (v < 0) {
            x = -x;
        }
        return avoidMinusOne(x);
    }

    /** {@code hash(complex)}: the two part hashes combined, not mixed. */
    public static long complexHash(double real, double imag) {
        return avoidMinusOne(floatHash(real) + IMAG * floatHash(imag));
    }

    /** {@code hash(tuple)}, CPython's single-lane xxhash64 over the element hashes. */
    public static long tupleHash(long[] lanes) {
        long acc = XXPRIME_5;
        for (long lane : lanes) {
            acc += lane * XXPRIME_2;
            acc = (acc << 31) | (acc >>> 33);
            acc *= XXPRIME_1;
        }
        acc += lanes.length ^ (XXPRIME_5 ^ 3527539L);
        return acc == -1 ? 1546275796L : acc;
    }

    /** {@code hash(slice)}: the same three-step fold as a tuple, but without its length term. */
    public static long sliceHash(long start, long stop, long step) {
        long acc = XXPRIME_5;
        for (long lane : new long[] {start, stop, step}) {
            acc += lane * XXPRIME_2;
            acc = (acc << 31) | (acc >>> 33);
            acc *= XXPRIME_1;
        }
        return acc == -1 ? 1546275796L : acc;
    }

    // --- the hash secret ---------------------------------------------------------------------

    /** The elements of {@code _Py_HashSecret_t}: {@code k0}, {@code k1}, and the DJBX33A suffix. */
    private static long SIPHASH_K0;
    private static long SIPHASH_K1;
    private static boolean RANDOMIZED;

    static {
        // The launcher must settle the policy before any type is built, because a Java map keyed by
        // a Python object caches the object's hash. It publishes the two switches that decide the
        // seed as system properties; an embedding that sets neither gets the environment's rule.
        boolean ignoreEnvironment =
                Boolean.getBoolean("jy3.hashseed.ignoreEnvironment");
        boolean forceRandomization =
                Boolean.getBoolean("jy3.hashseed.forceRandomization");
        configure(ignoreEnvironment ? null : System.getenv("PYTHONHASHSEED"),
                forceRandomization);
    }

    /**
     * Choose the secret the way the reference's configuration does.
     *
     * <p>{@code seed} is {@code PYTHONHASHSEED} as the launcher decided to read it, or null when
     * {@code -E}/{@code -I} keep the variable out of the configuration. A zero seed pins the secret
     * to zeros and turns randomization off, any other number is expanded through the reference's LCG,
     * and everything else — an absent seed, {@code random}, or a spelling that is not a number —
     * falls back to the operating system's bytes. {@code forceRandom} is {@code -R}, which asks for
     * randomization even when the environment pinned the seed to zero.
     */
    static void configure(String seed, boolean forceRandom) {
        byte[] secret = new byte[24];
        boolean pinnedToZero = false;
        if (!forceRandom && seed != null && !seed.isEmpty() && !seed.equals("random")) {
            Long value = decimalSeed(seed);
            if (value != null && value == 0) {
                // `hash_seed == 0` is the one spelling that disables randomization: the secret stays
                // all zero and `sys.flags.hash_randomization` reports 0.
                pinnedToZero = true;
            } else if (value != null) {
                lcgSecret(value, secret);
            } else {
                // The reference refuses a malformed seed while reading the configuration; there is
                // no configuration phase to fail here, so an unusable spelling falls back to random.
                randomSecret(secret);
            }
        } else {
            randomSecret(secret);
        }
        SIPHASH_K0 = littleEndianLong(secret, 0);
        SIPHASH_K1 = littleEndianLong(secret, 8);
        RANDOMIZED = !pinnedToZero;
    }

    /** Whether {@code sys.flags.hash_randomization} is 1, which it is unless the seed was pinned to zero. */
    public static boolean randomized() {
        return RANDOMIZED;
    }

    /** The seed as an unsigned 32-bit decimal, or null when it is not one. */
    private static Long decimalSeed(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) < '0' || text.charAt(i) > '9') {
                return null;
            }
        }
        try {
            long value = Long.parseLong(text);
            return value <= 0xffffffffL ? value : null;
        } catch (NumberFormatException overflow) {
            return null;
        }
    }

    /** {@code lcg_urandom}: one byte of the seed expansion per turn of the reference's LCG. */
    private static void lcgSecret(long seed, byte[] secret) {
        int x = (int) seed;
        for (int i = 0; i < secret.length; i++) {
            x = x * 214013 + 2531011;
            secret[i] = (byte) ((x >>> 16) & 0xff);
        }
    }

    /** The operating system's contribution, which is what an absent seed asks for. */
    private static void randomSecret(byte[] secret) {
        new java.security.SecureRandom().nextBytes(secret);
    }

    /** The little-endian {@code uint64_t} the reference's {@code _le64toh} reads from the secret. */
    private static long littleEndianLong(byte[] bytes, int offset) {
        long value = 0;
        for (int i = 7; i >= 0; i--) {
            value = (value << 8) | (bytes[offset + i] & 0xff);
        }
        return value;
    }

    // --- SipHash13 ---------------------------------------------------------------------------

    /** {@code siphash13}, transcribed from {@code Python/pyhash.c} with its single round. */
    private static long siphash13(long k0, long k1, byte[] src, int length) {
        long v0 = k0 ^ 0x736f6d6570736575L;
        long v1 = k1 ^ 0x646f72616e646f6dL;
        long v2 = k0 ^ 0x6c7967656e657261L;
        long v3 = k1 ^ 0x7465646279746573L;
        long[] state = {v0, v1, v2, v3};

        int index = 0;
        int remaining = length;
        while (remaining >= 8) {
            long block = littleEndianLong(src, index);
            index += 8;
            remaining -= 8;
            state[3] ^= block;
            singleRound(state);
            state[0] ^= block;
        }

        // The final block is the length in its top byte and the leftover input bytes below it. The
        // C code copies those bytes into a little-endian zeroed word, which this loop does directly.
        long last = (long) length << 56;
        for (int i = 0; i < remaining; i++) {
            last |= (long) (src[index + i] & 0xff) << (8 * i);
        }
        state[3] ^= last;
        singleRound(state);
        state[0] ^= last;
        state[2] ^= 0xff;
        singleRound(state);
        singleRound(state);
        singleRound(state);
        return (state[0] ^ state[1]) ^ (state[2] ^ state[3]);
    }

    /**
     * One {@code SINGLE_ROUND}: two half rounds, each of which adds one lane pair, rotates and
     * xors, and finishes by rotating the first lane half a word.
     */
    private static void singleRound(long[] v) {
        // HALF_ROUND(v0, v1, v2, v3, 13, 16)
        v[0] += v[1];
        v[2] += v[3];
        v[1] = Long.rotateLeft(v[1], 13) ^ v[0];
        v[3] = Long.rotateLeft(v[3], 16) ^ v[2];
        v[0] = Long.rotateLeft(v[0], 32);
        // HALF_ROUND(v2, v1, v0, v3, 17, 21)
        v[2] += v[1];
        v[0] += v[3];
        v[1] = Long.rotateLeft(v[1], 17) ^ v[2];
        v[3] = Long.rotateLeft(v[3], 21) ^ v[0];
        v[2] = Long.rotateLeft(v[2], 32);
    }

    /**
     * {@code Py_HashBuffer}: the empty run is zero (so the secret does not leak through it), and
     * SipHash's own {@code -1} answer is moved to {@code -2} like every other Python hash.
     */
    private static long hashBuffer(byte[] data, int length) {
        if (length == 0) {
            return 0;
        }
        return avoidMinusOne(siphash13(SIPHASH_K0, SIPHASH_K1, data, length));
    }

    /** {@code hash(str)}: SipHash13 over the bytes of the value's internal representation. */
    public static long textHash(String s) {
        if (s.isEmpty()) {
            return 0;
        }
        // CPython stores a string as UCS-1, UCS-2 or UCS-4 and hashes those bytes directly; a
        // non-ASCII character is therefore one, two or four bytes, not its UTF-8 spelling.
        int max = 0;
        int codePoints = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            codePoints++;
            if (cp > max) {
                max = cp;
            }
        }
        int kind = max < 0x100 ? 1 : max < 0x10000 ? 2 : 4;
        byte[] data = new byte[codePoints * kind];
        int at = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            for (int b = 0; b < kind; b++) {
                data[at++] = (byte) (cp >> (8 * b));
            }
        }
        return hashBuffer(data, data.length);
    }

    /** {@code hash(bytes)}: SipHash13 over the bytes themselves. */
    public static long bytesHash(byte[] bytes) {
        return hashBuffer(bytes, bytes.length);
    }

    /**
     * The surrogatepass encoding CPython writes into a marshal stream: a lone surrogate becomes its
     * own three-byte sequence instead of raising.
     *
     * A high surrogate followed by a low one is folded into one four-byte sequence, which is what
     * CPython does for a real astral character and not what it does for two separately stored
     * surrogates. Java cannot tell those apart — both are the same two {@code char}s — so the fold
     * is made for the common case and the exotic one is lost. Only adjacent surrogates coming from
     * invalid data are affected; a surrogate with anything else next to it round-trips exactly.
     */
    public static byte[] encodeUtf8(String s) {
        byte[] out = new byte[s.length() * 3];
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            int cp = s.charAt(i);
            if (Character.isHighSurrogate((char) cp) && i + 1 < s.length()
                    && Character.isLowSurrogate(s.charAt(i + 1))) {
                cp = Character.toCodePoint((char) cp, s.charAt(++i));
            }
            if (cp < 0x80) {
                out[n++] = (byte) cp;
            } else if (cp < 0x800) {
                out[n++] = (byte) (0xc0 | (cp >> 6));
                out[n++] = (byte) (0x80 | (cp & 0x3f));
            } else if (cp < 0x10000) {
                out[n++] = (byte) (0xe0 | (cp >> 12));
                out[n++] = (byte) (0x80 | ((cp >> 6) & 0x3f));
                out[n++] = (byte) (0x80 | (cp & 0x3f));
            } else {
                out[n++] = (byte) (0xf0 | (cp >> 18));
                out[n++] = (byte) (0x80 | ((cp >> 12) & 0x3f));
                out[n++] = (byte) (0x80 | ((cp >> 6) & 0x3f));
                out[n++] = (byte) (0x80 | (cp & 0x3f));
            }
        }
        return java.util.Arrays.copyOf(out, n);
    }
}
