#!/usr/bin/env python3
"""Generate the CJK codec mapping resource used by MultibyteCodecModule.

The tables are probed from the reference CPython 3.14 interpreter, the same
interpreter the codec test suites are written for:

    python3.14 runtime/tools/gen_cjk_tables.py runtime/src/main/resources/org/python/core/cjk-tables.txt.gz

Two directions are recorded per codec: every byte sequence the reference decodes
(`D`), every code point it encodes (`E`), and, for the codecs whose encoder pairs
a base character with a combining modifier, those pairs (`P`).  GB18030's
four-byte form is algorithmic in the reference, so it is recorded as pointer
ranges (`R`) plus the handful of point exceptions (`X`).
"""
import gzip
import sys

assert sys.version_info[:2] == (3, 14), 'run with python3.14'

CODECS = [
    ('gb2312', False), ('gbk', False), ('gb18030', False),
    ('big5hkscs', False), ('shift_jis', False), ('cp932', False), ('euc_jp', True),
    ('shift_jis_2004', False), ('shift_jisx0213', False),
    ('euc_jis_2004', True), ('euc_jisx0213', True),
    ('euc_kr', False), ('cp949', False), ('johab', False), ('big5', False), ('cp950', False),
]
PAIR_CODECS = {'big5hkscs', 'shift_jis_2004', 'shift_jisx0213', 'euc_jis_2004', 'euc_jisx0213'}


def probe_decode(enc, three):
    singles = {}
    for b in range(256):
        try:
            singles[(b,)] = bytes([b]).decode(enc)
        except Exception:
            pass
    table = dict(singles)
    for b1 in range(256):
        if (b1,) in singles:
            continue
        for b2 in range(256):
            try:
                table[(b1, b2)] = bytes([b1, b2]).decode(enc)
            except Exception:
                pass
    if three:
        for b2 in range(256):
            for b3 in range(256):
                try:
                    table[(0x8f, b2, b3)] = bytes([0x8f, b2, b3]).decode(enc)
                except Exception:
                    pass
    return table


def probe_encode(enc, skip4=False):
    table = {}
    for cp in range(0x110000):
        if 0xd800 <= cp < 0xe000:
            continue
        try:
            b = chr(cp).encode(enc)
        except Exception:
            continue
        if skip4 and len(b) == 4:
            continue
        table[cp] = b
    return table


def gb18030_ranges():
    """The four-byte form: pointer -> code point, packed into runs."""

    def tobytes(p):
        b4 = p % 10
        p //= 10
        b3 = p % 126
        p //= 126
        b2 = p % 10
        p //= 10
        return bytes([p + 0x81, b2 + 0x30, b3 + 0x81, b4 + 0x30])

    m = {}
    for p in range(126 * 10 * 126 * 10):
        try:
            u = tobytes(p).decode('gb18030')
        except Exception:
            continue
        if len(u) == 1:
            m[p] = ord(u)
    segs = []
    pts = sorted(m)
    start = pts[0]
    cp0 = m[start]
    prevp = start
    prevcp = cp0
    for p in pts[1:]:
        if p == prevp + 1 and m[p] == prevcp + 1:
            prevp = p
            prevcp = m[p]
            continue
        segs.append((start, cp0, prevp - start + 1))
        start = p
        cp0 = m[p]
        prevp = p
        prevcp = m[p]
    segs.append((start, cp0, prevp - start + 1))

    def pointer(cp):
        for (ps, cs, n) in segs:
            if cs <= cp < cs + n:
                return ps + (cp - cs)
        return None

    exceptions = []
    for cp in range(0x110000):
        if 0xd800 <= cp < 0xe000:
            continue
        try:
            b = chr(cp).encode('gb18030')
        except Exception:
            continue
        if len(b) != 4:
            continue
        p = pointer(cp)
        if p is None or tobytes(p) != b:
            exceptions.append((cp, b))
    return segs, exceptions


def main(out):
    lines = ['1']
    for enc, three in CODECS:
        sys.stderr.write('probing %s\n' % enc)
        dec = probe_decode(enc, three)
        encmap = probe_encode(enc, skip4=(enc == 'gb18030'))
        lines.append('@' + enc)
        for key in sorted(dec):
            u = dec[key]
            lines.append('D %s %s' % (bytes(key).hex(), '+'.join('%x' % ord(c) for c in u)))
        for cp in sorted(encmap):
            lines.append('E %x %s' % (cp, encmap[cp].hex()))
        if enc in PAIR_CODECS:
            pairs = {}
            for key in sorted(dec):
                u = dec[key]
                if len(u) == 2:
                    pairs[(ord(u[0]), ord(u[1]))] = bytes(key)
            for (cp1, cp2) in sorted(pairs):
                b = pairs[(cp1, cp2)]
                try:
                    cur = (chr(cp1) + chr(cp2)).encode(enc)
                except Exception:
                    continue
                if cur != b:
                    sys.stderr.write('pair mismatch %s %x %x %s %s\n'
                                     % (enc, cp1, cp2, b.hex(), cur.hex()))
                    continue
                lines.append('P %x %x %s' % (cp1, cp2, b.hex()))
        if enc == 'gb18030':
            segs, exceptions = gb18030_ranges()
            for (ps, cs, n) in segs:
                lines.append('R %x %x %x' % (ps, cs, n))
            for cp, b in exceptions:
                lines.append('X %x %s' % (cp, b.hex()))
            sys.stderr.write('gb18030 segments=%d exceptions=%d\n' % (len(segs), len(exceptions)))
    g2 = []
    for b in range(0xa0, 0x100):
        try:
            g2.append('%x' % ord(bytes([b]).decode('iso8859-7')))
        except Exception:
            g2.append('0')
    lines.append('@iso8859_7')
    lines.append('U ' + '+'.join(g2))
    data = ('\n'.join(lines) + '\n').encode()
    with gzip.open(out, 'wb', compresslevel=9) as f:
        f.write(data)
    sys.stderr.write('raw=%d gz=%d\n' % (len(data), len(gzip.compress(data, 9))))


if __name__ == '__main__':
    main(sys.argv[1])
