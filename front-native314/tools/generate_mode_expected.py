#!/usr/bin/env python3
"""Generate the expected code shapes for the eval/single/exec mode corpora.

The JUnit test `CodeModesDifferentialTest` must not need a Python interpreter, so the reference
answer for every corpus file lives in a checked-in JSON file produced here. Re-run with `--check`
after touching a corpus file or the compiler constants; a stale record fails the drift check just
like `generate_code_expected.py --check` does for the execution corpus.

Each record is one JSON object with the properties the two front-ends are expected to agree on:

    name, qualname, flags, argcount, posonlyargcount, kwonlyargcount, firstlineno,
    names, varnames, cellvars, freevars, consts

`consts` renders a code object as `<code NAME>` and everything else with `repr`, so constant order
and identity are visible without serialising arbitrary objects. `eval` records additionally carry
the `repr` of the value the expression evaluates to; `single` records the text the statement would
echo to `sys.stdout`; `exec` records only the shape, because the slice is about `co_consts` order.
"""

import io
import json
import sys
import types
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent / "src" / "test" / "resources" / "code" / "modes"
MODES = ("eval", "single", "exec")

# The values the harness binds before running a corpus file. Both this script and the JUnit test
# use exactly these names and values, so `x`, `y` and `s` mean the same thing on both sides.
ENV = {"x": 3, "y": 4, "s": "hi"}


def const_text(value):
    if isinstance(value, types.CodeType):
        return f"<code {value.co_name}>"
    return repr(value)


def shape(code):
    return {
        "name": code.co_name,
        "qualname": code.co_qualname,
        "flags": code.co_flags,
        "argcount": code.co_argcount,
        "posonlyargcount": code.co_posonlyargcount,
        "kwonlyargcount": code.co_kwonlyargcount,
        "firstlineno": code.co_firstlineno,
        "names": list(code.co_names),
        "varnames": list(code.co_varnames),
        "cellvars": list(code.co_cellvars),
        "freevars": list(code.co_freevars),
        "consts": [const_text(value) for value in code.co_consts],
    }


def evaluate(source):
    code = compile(source, "<eval>", "eval", dont_inherit=True)
    record = shape(code)
    record["result"] = repr(eval(code, dict(ENV)))
    return record


def intermediates(source):
    code = compile(source, "<single>", "single", dont_inherit=True)
    record = shape(code)
    buffer = io.StringIO()
    saved = sys.stdout
    sys.stdout = buffer
    try:
        exec(code, dict(ENV))
    finally:
        sys.stdout = saved
    record["output"] = buffer.getvalue()
    return record


def execute(source):
    code = compile(source, "<exec>", "exec", dont_inherit=True)
    return shape(code)


BUILDERS = {"eval": evaluate, "single": intermediates, "exec": execute}


def expected_path(mode, source):
    return ROOT / "expected" / mode / (source.stem + ".jsonl")


def generate():
    stale = []
    total = 0
    for mode in MODES:
        for source in sorted((ROOT / mode).glob("*.py")):
            record = BUILDERS[mode](source.read_text())
            text = json.dumps(record, ensure_ascii=True, sort_keys=True) + "\n"
            target = expected_path(mode, source)
            total += 1
            if not target.exists() or target.read_text() != text:
                stale.append(target)
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_text(text)
    return total, stale


def check():
    total = 0
    stale = []
    for mode in MODES:
        for source in sorted((ROOT / mode).glob("*.py")):
            record = BUILDERS[mode](source.read_text())
            text = json.dumps(record, ensure_ascii=True, sort_keys=True) + "\n"
            target = expected_path(mode, source)
            total += 1
            if not target.exists() or target.read_text() != text:
                stale.append(target)
    if stale:
        for target in stale:
            print(f"stale: {target}")
        print(f"{len(stale)} stale of {total}")
        return 1
    print(f"{total} records, 0 stale")
    return 0


def main():
    if "--check" in sys.argv[1:]:
        return check()
    total, stale = generate()
    print(f"{total} records, {len(stale)} written")
    return 0


if __name__ == "__main__":
    sys.exit(main())
