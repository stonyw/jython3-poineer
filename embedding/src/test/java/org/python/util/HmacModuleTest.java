package org.python.util;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.python.util.Jy3Process.Result;

/**
 * The name table and refusals {@code _hmac} copies from the reference, and the shape {@code _uuid}
 * promises.
 *
 * <p>{@code _hmac}'s accepted names, aliases and error text all come from CPython's C table, which is
 * the kind of copied table that silently rots when nobody re-checks it. {@code test_hmac} exercises the
 * common spellings but not, say, {@code sha2_256} next to {@code sha256}; the first test runs the same
 * script under the reference and here and compares the output, the same way {@code sync_lib.py --check}
 * compares what was copied. The second test pins {@code _uuid} to the configuration this build reports
 * ({@code uuid_generate_time_safe} absent), which is what makes {@code uuid.uuid1} report
 * {@code SafeUUID.unknown}.
 */
class HmacModuleTest {

    @TempDir
    Path work;

    @Test
    void theNameTableAndRefusalsMatchTheReference() throws Exception {
        String program = String.join("\n",
                "import _hmac",
                "",
                "print(sorted(n for n in dir(_hmac) if not n.startswith('__')))",
                "print(_hmac._GIL_MINSIZE, repr(_hmac.__doc__))",
                "print(repr(_hmac.new.__doc__), repr(_hmac.new.__text_signature__))",
                "print(repr(_hmac.compute_digest.__doc__), repr(_hmac.compute_digest.__text_signature__))",
                "",
                "names = ['md5', 'sha1', 'sha224', 'sha256', 'sha384', 'sha512',",
                "         'sha3_224', 'sha3_256', 'sha3_384', 'sha3_512',",
                "         'blake2s_32', 'blake2b_32']",
                "for name in names:",
                "    fresh = _hmac.new(b'key', b'msg', name)",
                "    one_shot = getattr(_hmac, 'compute_' + name)(b'key', b'msg')",
                "    print(name, fresh.hexdigest(), one_shot.hex(), fresh.name,",
                "          fresh.digest_size, fresh.block_size)",
                "",
                "for alias in ['SHA256', 'Sha256', 'sha2_256', 'SHA2_256', 'sha2-256',",
                "              'blake2s', 'blake2b', 'sha224', 'MD5']:",
                "    try:",
                "        print(alias, _hmac.new(b'k', b'm', alias).name)",
                "    except Exception as error:",
                "        print(alias, type(error).__name__, error)",
                "",
                "calls = [",
                "    lambda: _hmac.new(),",
                "    lambda: _hmac.new(b'k'),",
                "    lambda: _hmac.new(b'k', b'm'),",
                "    lambda: _hmac.new(b'k', b'm', 'unknown'),",
                "    lambda: _hmac.new(b'k', b'm', None),",
                "    lambda: _hmac.new(b'k', b'm', 1234),",
                "    lambda: _hmac.new(b'k', b'm', b'sha256'),",
                "    lambda: _hmac.new(b'k', b'm', 'sha256', 1),",
                "    lambda: _hmac.new(b'k', b'm', 'sha256', digestmod='sha256'),",
                "    lambda: _hmac.new(b'k', b'm', nope='sha256'),",
                "    lambda: _hmac.new('k', b'm', 'sha256'),",
                "    lambda: _hmac.new(b'k', 'm', 'sha256'),",
                "    lambda: _hmac.new('k', 'm', 'unknown'),",
                "    lambda: _hmac.new(b'k', None, 'sha256').hexdigest(),",
                "    lambda: _hmac.new(bytearray(b'k'), memoryview(b'm'), 'sha256').hexdigest(),",
                "    lambda: _hmac.new(b'k', digestmod='sha256').update('x'),",
                "    lambda: _hmac.compute_digest(b'k', b'm', 'sha256').hex(),",
                "    lambda: _hmac.compute_digest(key=b'k', msg=b'm', digest='sha256').hex(),",
                "    lambda: _hmac.compute_digest(b'k', b'm', digest='sha256').hex(),",
                "    lambda: _hmac.compute_digest(b'k', b'm', digestmod='sha256'),",
                "    lambda: _hmac.compute_digest(),",
                "    lambda: _hmac.compute_digest(b'k'),",
                "    lambda: _hmac.compute_digest(b'k', b'm'),",
                "    lambda: _hmac.compute_digest('k', b'm', 'unknown'),",
                "    lambda: _hmac.compute_digest(b'k', 'm', 'sha256'),",
                "    lambda: _hmac.compute_digest(b'k', None, 'sha256'),",
                "    lambda: _hmac.compute_digest(b'k', b'm', 'sha256', 1),",
                "    lambda: _hmac.compute_sha256(b'k', b'm').hex(),",
                "    lambda: _hmac.compute_sha256(b'k'),",
                "    lambda: _hmac.compute_sha256(b'k', b'm', b'x'),",
                "    lambda: _hmac.compute_sha256(),",
                "    lambda: _hmac.compute_sha256('k', b'm'),",
                "    lambda: _hmac.compute_sha256(b'k', 'm'),",
                "    lambda: _hmac.compute_sha256(b'k', msg=b'm'),",
                "    lambda: _hmac.compute_sha256(key=b'k', msg=b'm'),",
                "]",
                "for call in calls:",
                "    try:",
                "        print('OK', call())",
                "    except Exception as error:",
                "        print('ERR', type(error).__name__, error)",
                "",
                "print(repr(_hmac.HMAC), _hmac.HMAC.__module__, _hmac.HMAC.__name__)",
                "print([t.__name__ for t in _hmac.UnknownHashError.__mro__])",
                "digest = _hmac.new(b'key', b'msg', 'sha256')",
                "print(type(digest).__module__, type(digest).__name__,",
                "      type(digest.copy()) is _hmac.HMAC)");

        Result reference = run(referenceCommand(), List.of("-c", program));
        Result jy3 = run(Jy3Process.jy3Command(), List.of("-c", program));

        assertThat(reference.exit()).isZero();
        assertThat(jy3.exit()).isZero();
        assertThat(jy3.err()).isEmpty();
        assertThat(jy3.out()).isEqualTo(reference.out());
    }

    @Test
    void uuidReportsTheConfigurationTheReferenceBuildHas() throws Exception {
        String program = String.join("\n",
                "import uuid",
                "import _uuid",
                "",
                "print(_uuid.has_uuid_generate_time_safe, _uuid.has_stable_extractable_node)",
                "print(sorted(n for n in dir(_uuid) if not n.startswith('__')))",
                "print(repr(_uuid.generate_time_safe.__doc__),",
                "      repr(_uuid.generate_time_safe.__text_signature__))",
                "data, safe = _uuid.generate_time_safe()",
                "print(type(data).__name__, len(data), safe)",
                "parsed = uuid.UUID(bytes=data)",
                "print(parsed.version, parsed.variant, parsed.is_safe)",
                "made = uuid.uuid1()",
                "print(made.version, made.variant, made.is_safe)",
                "print(len({uuid.uuid1() for _ in range(500)}))",
                "node = uuid.getnode()",
                "print(isinstance(node, int), node == uuid.getnode())");

        Result jy3 = run(Jy3Process.jy3Command(), List.of("-c", program));
        assertThat(jy3.exit()).isZero();
        assertThat(jy3.err()).isEmpty();
        assertThat(jy3.out()).isEqualTo(String.join("\n",
                "0 0",
                "['generate_time_safe', 'has_stable_extractable_node', 'has_uuid_generate_time_safe']",
                "None '($self, /)'",
                "bytes 16 None",
                "1 specified in RFC 4122 SafeUUID.unknown",
                "1 specified in RFC 4122 SafeUUID.unknown",
                "500",
                "True True") + "\n");
    }

    private Result run(List<String> command, List<String> arguments) throws Exception {
        Map<String, String> environment = new HashMap<>();
        environment.put("PYTHONHOME", null);
        environment.put("PYTHONPATH", null);
        environment.put("PYTHONWARNINGS", null);
        return Jy3Process.run(work, command, arguments, null, environment);
    }

    private static List<String> referenceCommand() {
        String configured = System.getProperty("jython3.refPython");
        if (configured == null || configured.isEmpty()) {
            configured = System.getenv("JY3_REF_PYTHON");
        }
        return List.of(configured == null || configured.isEmpty() ? "python3.14" : configured);
    }
}
