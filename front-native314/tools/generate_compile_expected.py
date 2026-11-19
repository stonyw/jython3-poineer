#!/usr/bin/env python3
"""Generate the reference records the compile()-surface differential test compares against.

Every file under ``src/test/resources/compile/corpus/{ok,err}`` names its probes in a header line
``# probes: r1, r2, r3``. The generator executes the file once in a fresh namespace with CPython
3.14 and writes one JSON object per line to ``src/test/resources/compile/expected/{ok,err}``:

* one ``{"probe": "<name>", "repr": "<repr(value)>"}`` line per probe, in header order;
* a single ``{"error": {"type", "message", "lineno"}}`` line when the program raises, with
  ``lineno`` taken from the last traceback frame.

The corpus files exercise ``compile``, ``eval`` and ``exec`` from inside a module the native front
end compiles, so the runtime's seams are what the records test. The ``err`` corpus must raise.

Usage:
    python3.14 front-native314/tools/generate_compile_expected.py [--check]
"""

from __future__ import annotations

import json
import re
import sys
import traceback
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
CORPUS = ROOT / "src" / "test" / "resources" / "compile" / "corpus"
EXPECTED = ROOT / "src" / "test" / "resources" / "compile" / "expected"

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
    status = 0
    for batch in ("ok", "err"):
        directory = CORPUS / batch
        for path in sorted(directory.glob("*.py")):
            text = run(path, probes_of(path.read_text(encoding="utf-8")))
            raises = text.startswith('{"error"')
            if batch == "err" and not raises:
                raise SystemExit(f"{path}: err corpus must raise, but it completed")
            if batch == "ok" and raises:
                raise SystemExit(f"{path}: ok corpus must complete, but it raised:\n{text}")
            status |= emit(EXPECTED / batch / (path.stem + ".jsonl"), text, check)
    return status


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
