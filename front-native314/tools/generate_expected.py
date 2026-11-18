#!/usr/bin/env python3
"""Generate the reference token streams used by TokenizerDifferentialTest.

Runs CPython 3.14's ``tokenize.tokenize`` (the byte-oriented public API, which is
the one the Java port mirrors) over every corpus file and writes one JSON object
per line, using exactly the escaping of ``json.dumps(ensure_ascii=True)`` so the
output can be compared byte for byte with ``Jsonl`` on the Java side.

Usage:
    python3.14 front-native314/tools/generate_expected.py [--check]

``--check`` regenerates in memory and fails if the committed files differ, which
is what CI-grade reproducibility needs on a machine with python3.14 installed.
"""

from __future__ import annotations

import io
import json
import sys
import tokenize
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
CORPUS = ROOT / "src" / "test" / "resources" / "corpus"
EXPECTED = ROOT / "src" / "test" / "resources" / "expected"


def dumps(value: object) -> str:
    return json.dumps(value, ensure_ascii=True, separators=(",", ":"))


def token_record(tok: tokenize.TokenInfo) -> str:
    return dumps(
        {
            "type": tokenize.tok_name[tok.type],
            "string": tok.string,
            "start": [tok.start[0], tok.start[1]],
            "end": [tok.end[0], tok.end[1]],
            "line": tok.line,
        }
    )


def error_record(exc: BaseException) -> str:
    if isinstance(exc, tokenize.TokenError):
        message, location = exc.args
        record = {
            "type": "TokenError",
            "message": message,
            "row": location[0],
            "offset": location[1],
            "text": None,
        }
    elif isinstance(exc, SyntaxError):
        record = {
            "type": type(exc).__name__,
            "message": exc.msg,
            "row": exc.lineno,
            "offset": exc.offset,
            "text": exc.text,
        }
    else:
        raise exc
    return dumps({"error": record})


def tokenize_file(path: Path) -> list[str]:
    data = path.read_bytes()
    lines: list[str] = []
    stream = tokenize.tokenize(io.BytesIO(data).readline)
    try:
        for tok in stream:
            lines.append(token_record(tok))
    except Exception as exc:  # noqa: BLE001 - the reference decides what escapes
        lines.append(error_record(exc))
    return lines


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
            lines = tokenize_file(path)
            text = "\n".join(lines) + "\n"
            target = target_dir / (path.stem + ".jsonl")
            generated += 1
            if check:
                current = target.read_text(encoding="utf-8") if target.exists() else None
                if current != text:
                    print(f"STALE {target.relative_to(ROOT)}", file=sys.stderr)
                    failures += 1
            else:
                target.write_text(text, encoding="utf-8")
                print(f"wrote {target.relative_to(ROOT)} ({len(lines)} lines)")
    if check:
        print(f"{generated} reference files checked, {failures} stale", file=sys.stderr)
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
