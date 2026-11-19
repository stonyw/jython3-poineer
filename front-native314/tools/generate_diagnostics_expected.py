#!/usr/bin/env python3
"""Generate the compile-time diagnostics the differential test compares against.

Runs CPython 3.14's ``compile`` over every file in
``src/test/resources/code/diagnostics/corpus/{err,warn}`` and writes one JSON
object per file:

    {"warnings": [{type, message, lineno}], "error": {type, message, lineno,
     offset, end_lineno, end_offset, text}}

``warnings`` is always present and in emission order. A file in ``warn`` must
compile, so it has no ``error`` key; a file in ``err`` adds the
``SyntaxError`` fields. ``warnings`` may be non-empty in ``err`` too: CPython's
AST pre-processing pass emits the ``finally`` warnings before the symbol table
or code generator can fail.

Only the warning category, message and line are compared. CPython passes byte
columns to ``_PyErr_EmitSyntaxWarning``, but ``warnings`` drops them unless the
warning is promoted to an error, so they are not observable here.

Usage:
    python3.14 front-native314/tools/generate_diagnostics_expected.py [--check]
"""

from __future__ import annotations

import json
import sys
import warnings
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
CORPUS = ROOT / "src" / "test" / "resources" / "code" / "diagnostics" / "corpus"
EXPECTED = ROOT / "src" / "test" / "resources" / "code" / "diagnostics" / "expected"


def dumps(value: object) -> str:
    return json.dumps(value, ensure_ascii=True, separators=(",", ":"))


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


def record(path: Path) -> str:
    source = path.read_text(encoding="utf-8")
    error = None
    with warnings.catch_warnings(record=True) as caught:
        warnings.simplefilter("always")
        try:
            compile(source, "<string>", "exec")
        except SyntaxError as exc:
            error = error_record(exc)
    result: dict[str, object] = {
        "warnings": [
            {
                "type": type(entry.message).__name__,
                "message": str(entry.message),
                "lineno": entry.lineno,
            }
            for entry in caught
        ]
    }
    if error is not None:
        result["error"] = error
    return dumps(result)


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
    for batch in ("err", "warn"):
        source_dir = CORPUS / batch
        if not source_dir.is_dir():
            continue
        for path in sorted(source_dir.glob("*.py")):
            text = record(path) + "\n"
            generated += 1
            failures += emit(EXPECTED / batch / (path.stem + ".jsonl"), text, check)
    if check:
        print(f"{generated} reference files checked, {failures} stale", file=sys.stderr)
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
