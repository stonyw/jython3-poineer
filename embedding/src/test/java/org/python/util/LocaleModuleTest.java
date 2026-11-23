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
 * The tables and refusals {@code _locale} copies from the reference, and the {@code posix.uname}
 * sequence {@code os.uname} answers with.
 *
 * <p>{@code _locale}'s langinfo strings, the {@code localeconv} parameters and the accepted spellings
 * are all libc's answers read off one machine, which is exactly the kind of transcribed table that
 * rots silently: {@code test_locale} only exercises en_US and the C locale's dates and numbers, not
 * item 45 next to item 56. The first test runs one script under the reference and here and compares
 * the output, the same way {@code sync_lib.py --check} compares what was copied — so an item that
 * changes upstream, or a spelling libc starts accepting, fails here rather than answering a stale
 * table. The second test pins the two sequences' shape without needing the reference binary.
 */
class LocaleModuleTest {

    @TempDir
    Path work;

    @Test
    void theCopiedTablesAndRefusalsMatchTheReference() throws Exception {
        String program = String.join("\n",
                "import _locale",
                "import os",
                "",
                "print(repr(_locale.__doc__))",
                "print(sorted(n for n in dir(_locale) if not n.startswith('__')))",
                "print(_locale.Error.__name__, _locale.Error.__module__, repr(_locale.Error.__doc__))",
                "for name in sorted(n for n in dir(_locale) if n.isupper()):",
                "    print(name, getattr(_locale, name))",
                "for name in ('setlocale', 'localeconv', 'nl_langinfo', 'getencoding',",
                "             'strcoll', 'strxfrm'):",
                "    function = getattr(_locale, name)",
                "    print(name, repr(function.__doc__), repr(function.__text_signature__))",
                "",
                "def show(label, call):",
                "    try:",
                "        print(label, repr(call()))",
                "    except BaseException as error:",
                "        print(label, 'error', type(error).__name__, error)",
                "",
                "print('initial', repr(_locale.setlocale(_locale.LC_ALL)),",
                "      repr(_locale.getencoding()), repr(_locale.nl_langinfo(_locale.CODESET)))",
                "show('noargs', lambda: _locale.setlocale())",
                "show('three', lambda: _locale.setlocale(0, 'C', 2))",
                "show('keyword', lambda: _locale.setlocale(category=1))",
                "show('str-category', lambda: _locale.setlocale('1'))",
                "show('query-nine', lambda: _locale.setlocale(9))",
                "show('set-nine', lambda: _locale.setlocale(9, 'C'))",
                "show('bytes', lambda: _locale.setlocale(1, b'C'))",
                "show('int', lambda: _locale.setlocale(1, 1))",
                "show('C.utf8', lambda: _locale.setlocale(1, 'C.utf8'))",
                "show('C.utf8-ctype', lambda: _locale.setlocale(2, 'C.utf8'))",
                "show('utf8', lambda: _locale.setlocale(1, 'utf8'))",
                "show('UTF-8', lambda: _locale.setlocale(1, 'UTF-8'))",
                "show('en_US.utf8', lambda: _locale.setlocale(1, 'en_US.utf8'))",
                "show('en_US.utf-8', lambda: _locale.setlocale(1, 'en_US.utf-8'))",
                "show('EN_us.UTF-8', lambda: _locale.setlocale(1, 'EN_us.UTF-8'))",
                "show('all-empty', lambda: _locale.setlocale(_locale.LC_ALL, ''))",
                "show('all-C', lambda: _locale.setlocale(_locale.LC_ALL, 'C'))",
                "show('all-after-C', lambda: [_locale.setlocale(i) for i in range(7)])",
                "show('encoding-C', lambda: _locale.getencoding())",
                "show('codeset-C', lambda: _locale.nl_langinfo(_locale.CODESET))",
                "show('conventions-C', lambda: _locale.localeconv())",
                "show('composite', lambda: _locale.setlocale(_locale.LC_ALL, 'C/C.UTF-8/C/C/C/C'))",
                "show('composite-state', lambda: [_locale.setlocale(i) for i in range(7)])",
                "show('composite-short', lambda: _locale.setlocale(_locale.LC_ALL, 'C/C.UTF-8'))",
                "show('composite-long', lambda: _locale.setlocale(_locale.LC_ALL, 'C/C.UTF-8/C/C/C/C/bogus'))",
                "show('composite-bad', lambda: _locale.setlocale(_locale.LC_ALL, 'C/bogus/C/C/C/C'))",
                "",
                "_locale.setlocale(_locale.LC_ALL, 'C')",
                "for key in list(range(0, 57)) + [-2, 60, 127]:",
                "    show('item-%d' % key, lambda key=key: _locale.nl_langinfo(key))",
                "show('item-none', lambda: _locale.nl_langinfo())",
                "show('item-two', lambda: _locale.nl_langinfo(1, 2))",
                "show('item-keyword', lambda: _locale.nl_langinfo(key=1))",
                "show('item-float', lambda: _locale.nl_langinfo(1.0))",
                "show('item-str', lambda: _locale.nl_langinfo('1'))",
                "show('item-huge', lambda: _locale.nl_langinfo(2**70))",
                "show('conventions-arg', lambda: _locale.localeconv(1))",
                "show('encoding-arg', lambda: _locale.getencoding(1))",
                "",
                "for pair in [('a', 'b'), ('b', 'a'), ('a', 'a'), ('', 'a'), ('A', 'a'), ('ab', 'a')]:",
                "    show('coll-%r-%r' % pair, lambda pair=pair: _locale.strcoll(*pair))",
                "show('coll-one', lambda: _locale.strcoll('a'))",
                "show('coll-three', lambda: _locale.strcoll(1, 2, 3))",
                "show('coll-int', lambda: _locale.strcoll(1, 'a'))",
                "show('coll-none', lambda: _locale.strcoll('a', None))",
                "show('coll-keyword', lambda: _locale.strcoll(os1='a', os2='b'))",
                "show('coll-null', lambda: _locale.strcoll('a\\0b', 'c'))",
                "show('xform-abc', lambda: _locale.strxfrm('abc'))",
                "show('xform-empty', lambda: _locale.strxfrm(''))",
                "show('xform-none', lambda: _locale.strxfrm())",
                "show('xform-two', lambda: _locale.strxfrm('a', 'b'))",
                "show('xform-null-arg', lambda: _locale.strxfrm(None))",
                "show('xform-keyword', lambda: _locale.strxfrm(string='a'))",
                "show('xform-null', lambda: _locale.strxfrm('a\\0b'))",
                "",
                "_locale.setlocale(_locale.LC_CTYPE, 'en_US.UTF-8')",
                "_locale.setlocale(_locale.LC_NUMERIC, 'en_US.UTF-8')",
                "_locale.setlocale(_locale.LC_MONETARY, 'en_US.UTF-8')",
                "show('encoding-en', lambda: _locale.getencoding())",
                "show('conventions-en', lambda: _locale.localeconv())",
                "_locale.setlocale(_locale.LC_CTYPE, 'en_US.ISO8859-1')",
                "show('encoding-iso', lambda: _locale.getencoding())",
                "_locale.setlocale(_locale.LC_CTYPE, 'en_US')",
                "show('encoding-bare', lambda: _locale.getencoding())",
                "_locale.setlocale(_locale.LC_CTYPE, 'C')",
                "show('encoding-back', lambda: _locale.getencoding())",
                "",
                "uname = os.uname()",
                "print('uname', type(uname).__module__, type(uname).__name__, repr(uname))",
                "print('fields', tuple(uname))",
                "print('counts', uname.n_sequence_fields, uname.n_fields, uname.n_unnamed_fields)",
                "print('match', uname.__match_args__)",
                "print('doc', repr(type(uname).__doc__))",
                "print('fielddocs', [getattr(type(uname), f).__doc__ for f in uname.__match_args__])",
                "print('reduce', uname.__reduce__())",
                "show('make', lambda: os.uname_result(('a', 'b', 'c', 'd', 'e')))",
                "show('make-4', lambda: os.uname_result(('a', 'b', 'c', 'd')))",
                "show('make-6', lambda: os.uname_result(('a', 'b', 'c', 'd', 'e', 'f')))",
                "show('make-keyword', lambda: os.uname_result(sequence=('a', 'b', 'c', 'd', 'e')))",
                "show('make-none', lambda: os.uname_result(None))",
                "show('make-str', lambda: os.uname_result('abcde'))",
                "show('make-dict', lambda: os.uname_result({'a': 1}))",
                "show('make-int', lambda: os.uname_result(5))",
                "show('uname-one', lambda: os.uname(1))",
                "show('uname-keyword', lambda: os.uname(x=1))",
                "made = os.uname_result(('a', 'b', 'c', 'd', 'e'))",
                "show('readonly', lambda: setattr(made, 'sysname', 'x'))",
                "show('no-new-attribute', lambda: setattr(made, 'zzz', 'x'))");

        Result reference = run(referenceCommand(), List.of("-c", program));
        Result jy3 = run(Jy3Process.jy3Command(), List.of("-c", program));

        assertThat(reference.exit()).isZero();
        assertThat(jy3.exit()).isZero();
        assertThat(jy3.err()).isEmpty();
        assertThat(jy3.out()).isEqualTo(reference.out());
    }

    @Test
    void theLanginfoTableHasTheReferenceShape() throws Exception {
        String program = String.join("\n",
                "import _locale",
                "",
                "_locale.setlocale(_locale.LC_ALL, 'C')",
                "answers = [_locale.nl_langinfo(key) for key in range(57) if key not in (54, 55)]",
                "print(len(answers), sum(1 for answer in answers if isinstance(answer, str)))",
                "for key in (54, 55, -1, 57, 127):",
                "    try:",
                "        _locale.nl_langinfo(key)",
                "    except ValueError as error:",
                "        print(key, type(error).__name__, error)",
                "print(_locale.nl_langinfo(_locale.RADIXCHAR),",
                "      _locale.nl_langinfo(_locale.YESEXPR),",
                "      _locale.nl_langinfo(_locale.NOEXPR))",
                "conventions = _locale.localeconv()",
                "print(sorted(conventions), len(conventions))",
                "print(conventions['decimal_point'], conventions['grouping'],",
                "      conventions['int_frac_digits'], conventions['n_sign_posn'])");

        Result jy3 = run(Jy3Process.jy3Command(), List.of("-c", program));
        assertThat(jy3.exit()).isZero();
        assertThat(jy3.err()).isEmpty();
        assertThat(jy3.out()).isEqualTo(String.join("\n",
                "55 55",
                "54 ValueError unsupported langinfo constant",
                "55 ValueError unsupported langinfo constant",
                "-1 ValueError unsupported langinfo constant",
                "57 ValueError unsupported langinfo constant",
                "127 ValueError unsupported langinfo constant",
                ". ^[yY] ^[nN]",
                "["
                        + "'currency_symbol', 'decimal_point', 'frac_digits', 'grouping', "
                        + "'int_curr_symbol', 'int_frac_digits', 'mon_decimal_point', "
                        + "'mon_grouping', 'mon_thousands_sep', 'n_cs_precedes', "
                        + "'n_sep_by_space', 'n_sign_posn', 'negative_sign', 'p_cs_precedes', "
                        + "'p_sep_by_space', 'p_sign_posn', 'positive_sign', 'thousands_sep'] 18",
                ". [] 127 127") + "\n");
    }

    private Result run(List<String> command, List<String> arguments) throws Exception {
        Map<String, String> environment = new HashMap<>();
        environment.put("PYTHONHOME", null);
        environment.put("PYTHONPATH", null);
        environment.put("PYTHONWARNINGS", null);
        environment.put("PYTHONUTF8", null);
        environment.put("PYTHONCOERCECLOCALE", null);
        environment.put("LANG", null);
        environment.put("LC_ALL", null);
        environment.put("LC_COLLATE", null);
        environment.put("LC_CTYPE", null);
        environment.put("LC_MONETARY", null);
        environment.put("LC_NUMERIC", null);
        environment.put("LC_TIME", null);
        environment.put("LC_MESSAGES", null);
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
