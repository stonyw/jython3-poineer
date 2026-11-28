# probes: class_annotations, function_annotations, module_annotate_absent, flag_annotations, flag_annotate_absent, source_flags, flag_flags
# CO_FUTURE_ANNOTATIONS; the front-end tests run without the __future__ module itself, so the
# future import lives inside compiled source rather than at the top of this file.
ANNOTATIONS_FLAG = 0x1000000

FUTURE = """
class C:
    x: list[int]
    y: "dict[str, int]"


def f(a: int, b: str = "z") -> C:
    return C()
"""

source_flags = compile(
    "from __future__ import annotations\nq: int", "<source>", "exec"
).co_flags & ANNOTATIONS_FLAG
ns = {}
# Executed through the compile flag, because executing the future import itself would need the
# `__future__` module, which the front-end harness does not ship.
exec(compile(FUTURE, "<future>", "exec", flags=ANNOTATIONS_FLAG), ns)

class_annotations = ns["C"].__annotations__
function_annotations = ns["f"].__annotations__
module_annotate_absent = "__annotate__" not in ns

flag_flags = compile("q: int", "<flag>", "exec", flags=ANNOTATIONS_FLAG).co_flags & ANNOTATIONS_FLAG
flag_ns = {}
exec(compile("w: int", "<flag>", "exec", flags=ANNOTATIONS_FLAG), flag_ns)
flag_annotations = flag_ns["__annotations__"]
flag_annotate_absent = "__annotate__" not in flag_ns
