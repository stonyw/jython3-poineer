#!/usr/bin/env python3
"""Generate the reference parse results used by the differential tests.

Runs CPython 3.14's ``ast.parse`` over every file in
``src/test/resources/parser/corpus/{ok,err}`` and writes one JSON object per
file:

* ``ok``  -> ``{"dump": ast.dump(tree, include_attributes=True)}``
* ``err`` -> ``{"error": {type, message, lineno, offset, end_lineno,
  end_offset, text}}``

The ``ok`` batch also gets the constructor text the AST seam hands to
``runtime``: ``src/test/resources/parser/expected_ast/ok/<stem>.txt``. It is
written with the same rules as the reference compiler's ``write()`` — every
field including ``None``, then the attributes — so a rebuilt node keeps the
optional fields ``ast.dump`` hides.

``corpus/modes/{ok,err}`` holds mode-specific sources; the file name's first
segment is the mode (``eval_01_arith.py`` -> ``eval``). Their records live in
``expected_modes/{ok,err}`` and carry the mode::

    {"mode":"eval","dump":...}  or  {"mode":"eval","error":{...}}

Only files are read; no subprocess is used on the Java side, and the reference
side never sees the Java output. JSON is emitted with the escaping of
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
EXPECTED_AST = ROOT / "src" / "test" / "resources" / "parser" / "expected_ast"
MODES = CORPUS / "modes"
EXPECTED_MODES = ROOT / "src" / "test" / "resources" / "parser" / "expected_modes"


def dumps(value: object) -> str:
    return json.dumps(value, ensure_ascii=True, separators=(",", ":"))


def write_float(value: float) -> str:
    if value != value:
        return "(1e999-1e999)"
    if value == float("inf"):
        return "1e999"
    if value == float("-inf"):
        return "-1e999"
    return repr(value)


def write(node: object) -> str:
    """The reference compiler's own node writer, copied from its driver."""
    if isinstance(node, ast.AST):
        parts = []
        for name in node._fields:
            try:
                value = getattr(node, name)
            except AttributeError:
                continue
            parts.append(f"{name}={write(value)}")
        for name in node._attributes:
            try:
                value = getattr(node, name)
            except AttributeError:
                continue
            parts.append(f"{name}={write(value)}")
        return "%s(%s)" % (type(node).__name__, ", ".join(parts))
    if isinstance(node, list):
        return "[%s]" % ", ".join(write(item) for item in node)
    if isinstance(node, float):
        return write_float(node)
    return repr(node)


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


def parse(path: Path, mode: str = "exec") -> ast.AST:
    return ast.parse(path.read_text(encoding="utf-8"), filename="<unknown>", mode=mode)


def ok_record(path: Path) -> str:
    return dumps({"dump": ast.dump(parse(path), include_attributes=True)})


def err_record(path: Path) -> str:
    try:
        parse(path)
    except SyntaxError as exc:
        return dumps({"error": error_record(exc)})
    except Exception as exc:  # noqa: BLE001 - surface anything unexpected
        raise SystemExit(f"{path}: reference accepted the file ({exc!r})")
    raise SystemExit(f"{path}: reference accepted the file")


def mode_record(path: Path, mode: str) -> str:
    try:
        tree = parse(path, mode)
    except SyntaxError as exc:
        return dumps({"mode": mode, "error": error_record(exc)})
    return dumps({"mode": mode, "dump": ast.dump(tree, include_attributes=True)})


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
    for batch in ("ok", "err"):
        source_dir = CORPUS / batch
        if not source_dir.is_dir():
            continue
        for path in sorted(source_dir.glob("*.py")):
            text = (ok_record if batch == "ok" else err_record)(path) + "\n"
            generated += 1
            failures += emit(EXPECTED / batch / (path.stem + ".jsonl"), text, check)
            if batch == "ok":
                text = write(parse(path)) + "\n"
                generated += 1
                failures += emit(EXPECTED_AST / batch / (path.stem + ".txt"), text, check)
    for batch in ("ok", "err"):
        source_dir = MODES / batch
        if not source_dir.is_dir():
            continue
        for path in sorted(source_dir.glob("*.py")):
            mode = path.stem.split("_", 1)[0]
            generated += 1
            failures += emit(
                EXPECTED_MODES / batch / (path.stem + ".jsonl"),
                mode_record(path, mode) + "\n",
                check,
            )
    if check:
        print(f"{generated} reference files checked, {failures} stale", file=sys.stderr)
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
