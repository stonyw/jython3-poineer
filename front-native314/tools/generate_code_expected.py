#!/usr/bin/env python3
"""Generate the reference probe records the native-code differential tests compare against.

Every file under ``src/test/resources/code/corpus/{ok,err}`` names its probes in a header line
``# probes: r1, r2, r3``.  The generator executes the file once in a fresh namespace with CPython
3.14 and writes one JSON object per line to ``src/test/resources/code/expected/{ok,err}``:

* one ``{"probe": "<name>", "repr": "<repr(value)>"}`` line per probe, in header order;
* a single ``{"error": {"type", "message", "lineno"}}`` line when the program raises, with
  ``lineno`` taken from the last traceback frame.

The ``err`` corpus must raise: a file there that completes normally is a corpus bug, and the
generator fails loudly instead of writing a record the test could never match.

Usage:
    python3.14 front-native314/tools/generate_code_expected.py [--check]
"""

from __future__ import annotations

import json
import re
import sys
import traceback
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
CORPUS = ROOT / "src" / "test" / "resources" / "code" / "corpus"
EXPECTED = ROOT / "src" / "test" / "resources" / "code" / "expected"

PROBES = re.compile(r"^#\s*probes:\s*(.*)$")


def probes_of(source: str) -> list[str]:
    for line in source.splitlines():
        match = PROBES.match(line)
        if match:
            return [name.strip() for name in match.group(1).split(",") if name.strip()]
    raise SystemExit("corpus file has no '# probes:' header:\n" + source[:80])


def dumps(value: object) -> str:
    return json.dumps(value, ensure_ascii=True, separators=(",", ":"))


def run(path: Path, probes: list[str]) -> str:
    source = path.read_text(encoding="utf-8")
    namespace: dict[str, object] = {"__name__": "__main__"}
    try:
        # dont_inherit keeps this module's own future flags out of the corpus: with
        # ``from __future__ import annotations`` every annotation would turn into a string.
        exec(compile(source, "<corpus>", "exec", dont_inherit=True), namespace)
    except BaseException as exc:  # a corpus file that raises is the point of the err batch
        frames = traceback.extract_tb(exc.__traceback__)
        lineno = frames[-1].lineno if frames else -1
        record = {"type": type(exc).__name__, "message": str(exc), "lineno": lineno}
        return dumps({"error": record}) + "\n"
    lines = []
    for probe in probes:
        if probe not in namespace:
            raise SystemExit(f"{path}: probe '{probe}' was never assigned")
        lines.append(dumps({"probe": probe, "repr": repr(namespace[probe])}))
    return "\n".join(lines) + "\n"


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
            text = run(path, probes_of(path.read_text(encoding="utf-8")))
            if batch == "err" and text.startswith('{"probe"'):
                print(f"NOT RAISED {path.relative_to(ROOT)}", file=sys.stderr)
                failures += 1
                continue
            generated += 1
            failures += emit(EXPECTED / batch / (path.stem + ".jsonl"), text, check)
    if check:
        print(f"{generated} reference files checked, {failures} stale", file=sys.stderr)
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
