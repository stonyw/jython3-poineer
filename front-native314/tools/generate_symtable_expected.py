#!/usr/bin/env python3
"""Generate the reference symbol tables used by the differential tests.

Runs CPython 3.14's ``_symtable.symtable`` over every file in
``src/test/resources/symtable/corpus/{exec,eval,single,err}`` and writes one JSON
object per file, on the same single-line contract the parser corpus uses:

* ``exec`` -> ``{"text": "<B/S/V lines>"}``
* ``eval`` / ``single`` -> ``{"mode": "<mode>", "text": "<B/S/V lines>"}``
* ``err``  -> ``{"error": {type, message, lineno, offset, end_lineno,
  end_offset, text}}``

The text is exactly what ``_symtable`` exposes: one ``B`` line per block
(type, line, nested, base64 name, symbol count, varname count, child count),
then one ``S`` line per symbol (base64 name, flags) in the block's own order,
then one ``V`` line per varname, then the children recursively.

One caveat is baked into the generator on purpose: when free variables are
propagated, CPython inserts them by iterating a ``set``, so the order of pure
``FREE << 12`` (16384) symbols depends on ``PYTHONHASHSEED``. The generator
therefore sorts those names inside each block (and only those) so the file is
stable; the test applies the same normalization before comparing.

Usage:
    python3.14 front-native314/tools/generate_symtable_expected.py [--check]
"""

from __future__ import annotations

import base64
import json
import sys
from pathlib import Path

import _symtable

ROOT = Path(__file__).resolve().parents[1]
CORPUS = ROOT / "src" / "test" / "resources" / "symtable" / "corpus"
EXPECTED = ROOT / "src" / "test" / "resources" / "symtable" / "expected"

FREE_ONLY = 4 << 12


def dumps(value: object) -> str:
    return json.dumps(value, ensure_ascii=True, separators=(",", ":"))


def b64(text: str) -> str:
    return base64.b64encode(text.encode("utf-8")).decode("ascii")


def stable_lines(block: _symtable.Symtable) -> list[str]:
    """Write one block with the pure-FREE tail in sorted order."""
    lines = [
        "B\t%d\t%d\t%d\t%s\t%d\t%d\t%d"
        % (
            block.type,
            block.lineno,
            1 if block.nested else 0,
            b64(block.name),
            len(block.symbols),
            len(block.varnames),
            len(block.children),
        )
    ]
    symbols = list(block.symbols.items())
    anchored = [(name, flags) for name, flags in symbols if flags != FREE_ONLY]
    free = sorted((name, flags) for name, flags in symbols if flags == FREE_ONLY)
    for name, flags in anchored + free:
        lines.append("S\t%s\t%d" % (b64(name), flags))
    for name in block.varnames:
        lines.append("V\t%s" % b64(name))
    for child in block.children:
        lines.extend(stable_lines(child))
    return lines


def error_record(exc: SyntaxError) -> dict[str, object]:
    return {
        "type": type(exc).__name__,
        "message": exc.msg,
        "lineno": exc.lineno,
        "offset": exc.offset,
        "end_lineno": exc.end_lineno,
        "end_offset": exc.end_offset,
        "text": exc.text,
    }


def record(path: Path, mode: str) -> str:
    source = path.read_text(encoding="utf-8")
    try:
        table = _symtable.symtable(source, "<string>", mode)
    except SyntaxError as exc:
        return dumps({"mode": mode, "error": error_record(exc)} if mode != "exec"
                     else {"error": error_record(exc)})
    text = "\n".join(stable_lines(table)) + "\n"
    return dumps({"text": text} if mode == "exec" else {"mode": mode, "text": text})


def emit(target: Path, text: str, check: bool) -> int:
    if check:
        current = target.read_text(encoding="utf-8") if target.exists() else None
        if current != text:
            print(f"STALE {target.relative_to(ROOT)}", file=sys.stderr)
            return 1
        return 0
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(text, encoding="utf-8")
    print(f"wrote {target.relative_to(ROOT)}")
    return 0


def main(argv: list[str]) -> int:
    check = "--check" in argv
    failures = 0
    generated = 0
    for mode in ("exec", "eval", "single", "err"):
        source_dir = CORPUS / mode
        if not source_dir.is_dir():
            continue
        for path in sorted(source_dir.glob("*.py")):
            text = record(path, "exec" if mode == "err" else mode) + "\n"
            generated += 1
            failures += emit(EXPECTED / mode / (path.stem + ".jsonl"), text, check)
    if check:
        print(f"{generated} reference files checked, {failures} stale", file=sys.stderr)
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
