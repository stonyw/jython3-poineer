package org.python.core;

import java.util.Locale;

/**
 * {@code _hmac}: the built-in keyed digest that the reference's {@code hmac.py} prefers over OpenSSL's
 * for a digest named by a string.
 *
 * <p>The C module carries its own copy of the algorithm; here the keying is shared with
 * {@link HashlibModule.HashObject}, because a digest computed either way is the same RFC 2104 value.
 * What is reproduced from the C module is the surface: the name table (with its {@code sha2_256} and
 * {@code sha256} spellings), the one-shot {@code compute_*} functions, {@code _GIL_MINSIZE}, and
 * {@code UnknownHashError} for every name the table does not hold.
 *
 * <p>A name is matched exactly first and then in lower case, so {@code SHA256} is accepted while
 * {@code SHA2_256} is not — the C table stores only the lower-case spellings and the second pass only
 * lowercases the query. The error quotes the value's {@code repr}, which is why a bytes name reports
 * {@code b'sha256'}.
 */
final class HmacModule {

    private HmacModule() {
    }

    /** Every name the C table holds, each with the hashlib algorithm it selects. */
    private static final String[][] ALGORITHMS = {
        {"md5", "md5"},
        {"sha1", "sha1"},
        {"sha2_224", "sha224"},
        {"sha224", "sha224"},
        {"sha2_256", "sha256"},
        {"sha256", "sha256"},
        {"sha2_384", "sha384"},
        {"sha384", "sha384"},
        {"sha2_512", "sha512"},
        {"sha512", "sha512"},
        {"sha3_224", "sha3_224"},
        {"sha3_256", "sha3_256"},
        {"sha3_384", "sha3_384"},
        {"sha3_512", "sha3_512"},
        {"blake2s_32", "blake2s"},
        {"blake2s", "blake2s"},
        {"blake2b_32", "blake2b"},
        {"blake2b", "blake2b"},
    };

    /** The one-shot rows, by the suffix their exported name carries. */
    private static final String[][] ONE_SHOT = {
        {"md5", "md5"},
        {"sha1", "sha1"},
        {"sha224", "sha224"},
        {"sha256", "sha256"},
        {"sha384", "sha384"},
        {"sha512", "sha512"},
        {"sha3_224", "sha3_224"},
        {"sha3_256", "sha3_256"},
        {"sha3_384", "sha3_384"},
        {"sha3_512", "sha3_512"},
        {"blake2s_32", "blake2s"},
        {"blake2b_32", "blake2b"},
    };

    static PyModule newModule() {
        PyModule module = new PyModule("_hmac");
        module.set("HMAC", PyType.HMAC_BUILTIN);
        module.set("UnknownHashError", ExceptionTypes.UNKNOWN_HASH_ERROR);
        module.set("_GIL_MINSIZE", PyInt.of(2048));
        module.set("new", new PyNativeFunction("new", HmacModule::newHmac)
                .documented("($module, /, key, msg=None, digestmod=None)\n--\n\nReturn a new HMAC object."));
        module.set("compute_digest", new PyNativeFunction("compute_digest", HmacModule::computeDigest)
                .documented("($module, /, key, msg, digest)\n--\n\n"));
        for (String[] row : ONE_SHOT) {
            String exported = "compute_" + row[0];
            String algorithm = row[1];
            module.set(exported, new PyNativeFunction(exported,
                    (args, kwNames) -> oneShot(exported, algorithm, args, kwNames))
                    .documented("($module, key, msg, /)\n--\n\n"));
        }
        return module;
    }

    /** {@code _hmac.new(key, msg=None, digestmod)}: a fresh keyed digest, the message optional. */
    private static PyObject newHmac(PyObject[] args, String[] kwNames) {
        PyObject[] values = Arguments.unpackKeywords("new", args, kwNames,
                new String[] {"key", "msg", "digestmod"}, 1, 3);
        if (values[2] == null) {
            throw Slots.typeError("new() missing 1 required argument 'digestmod'");
        }
        HashlibModule.HashObject prototype = prototype(values[2]);
        byte[] key = HashlibModule.octets(values[0]);
        byte[] message = values[1] == null || values[1] == PyNone.INSTANCE
                ? null
                : HashlibModule.octets(values[1]);
        return HashlibModule.hmac(prototype, key, message);
    }

    /** {@code _hmac.compute_digest(key, msg, digest)}: one RFC 2104 value, no object handed back. */
    private static PyObject computeDigest(PyObject[] args, String[] kwNames) {
        PyObject[] values = Arguments.unpackKeywords("compute_digest", args, kwNames,
                new String[] {"key", "msg", "digest"}, 3, 3);
        HashlibModule.HashObject prototype = prototype(values[2]);
        byte[] key = HashlibModule.octets(values[0]);
        byte[] message = HashlibModule.octets(values[1]);
        return PyBytes.of(HashlibModule.hmac(prototype, key, message).snapshot());
    }

    /** One {@code compute_<name>} row: exactly {@code (key, msg)}, no keywords, no digest argument. */
    private static PyObject oneShot(String exported, String algorithm, PyObject[] args, String[] kwNames) {
        Arguments.noKeywords("_hmac." + exported + "()", kwNames);
        Arguments.exactly(exported, args, kwNames, 2);
        byte[] key = HashlibModule.octets(args[0]);
        byte[] message = HashlibModule.octets(args[1]);
        return PyBytes.of(HashlibModule.hmac(HashlibModule.newHash(algorithm), key, message).snapshot());
    }

    /** The prototype whose name and sizes the keyed digest borrows, from a name or any other value. */
    private static HashlibModule.HashObject prototype(PyObject digestmod) {
        if (digestmod instanceof PyStr named) {
            String text = named.getValue();
            for (String[] row : ALGORITHMS) {
                if (row[0].equals(text)) {
                    return HashlibModule.newHash(row[1]);
                }
            }
            String lower = text.toLowerCase(Locale.ROOT);
            for (String[] row : ALGORITHMS) {
                if (row[0].equals(lower)) {
                    return HashlibModule.newHash(row[1]);
                }
            }
        }
        throw PyRaise.raise(ExceptionTypes.UNKNOWN_HASH_ERROR,
                "unsupported hash type: " + digestmod.repr());
    }
}
