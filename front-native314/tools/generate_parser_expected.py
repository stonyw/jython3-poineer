#!/usr/bin/env python3
"""Generate the reference parse results used by ParserDifferentialTest.

Runs CPython 3.14's ``ast.parse`` over every file in
``src/test/resources/parser/corpus/{ok,err}`` and writes one JSON object per
file:

* ``ok``  -> ``{"dump": ast.dump(tree, include_attributes=True)}``
* ``err`` -> ``{"error": {type, message, lineno, offset, end_lineno,
  end_offset, text}}``

Only the file itself is read; no subprocess is used on the Java side, and the
reference side never sees the Java output. JSON is emitted with the escaping of
``json.dumps(ensure_ascii=True, separators=(",", ":"))`` so it can be compared
byte for byte with ``Jsonl`` on the Java side.

Usage:
    python3.14 front-native314/tools/generate_parser_expected.py [--check]
"""

from __future__ import annotations

import ast
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
CORPUS = ROOT / "src" / "test" / "resources" / "parser" / "corpus"
EXPECTED = ROOT / "src" / "test" / "resources" / "parser" / "expected"


def dumps(value: object) -> str:
    return json.dumps(value, ensure_ascii=True, separators=(",", ":"))


def ok_record(path: Path) -> str:
    source = path.read_text(encoding="utf-8")
    tree = ast.parse(source, filename="<unknown>")
    return dumps({"dump": ast.dump(tree, include_attributes=True)})


def err_record(path: Path) -> str:
    source = path.read_text(encoding="utf-8")
    try:
        ast.parse(source, filename="<unknown>")
    except SyntaxError as exc:
        record = {
            "type": type(exc).__name__,
            "message": exc.msg,
            "lineno": exc.lineno,
            "offset": exc.offset,
            "end_lineno": exc.end_lineno,
            "end_offset": exc.end_offset,
            "text": exc.text,
        }
        return dumps({"error": record})
    except Exception as exc:  # noqa: BLE001 - surface anything unexpected
        raise SystemExit(f"{path}: reference accepted the file ({exc!r})")
    raise SystemExit(f"{path}: reference accepted the file")


def main(argv: list[str]) -> int:
    check = "--check" in argv
    failures = 0
    generated = 0
    for batch in ("ok", "err"):
        source_dir = CORPUS / batch
        if not source_dir.is_dir():
            continue
        target_dir = EXPECTED / batch
        target_dir.mkdir(parents=True, exist_ok=True)
        for path in sorted(source_dir.glob("*.py")):
            text = (ok_record if batch == "ok" else err_record)(path) + "\n"
            target = target_dir / (path.stem + ".jsonl")
            generated += 1
            if check:
                current = target.read_text(encoding="utf-8") if target.exists() else None
                if current != text:
                    print(f"STALE {target.relative_to(ROOT)}", file=sys.stderr)
                    failures += 1
            else:
                target.write_text(text, encoding="utf-8")
                print(f"wrote {target.relative_to(ROOT)}")
    if check:
        print(f"{generated} reference files checked, {failures} stale", file=sys.stderr)
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
