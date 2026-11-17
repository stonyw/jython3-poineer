"""M5 slice 80: the bytecode cache this runtime writes, and what it reports about writing one.

Two decisions meet here. The first is `sys.dont_write_bytecode`: it starts at the reference's default
and follows an assignment, while `sys.flags` stays the read-only startup snapshot, so the two values
printed below must agree between the interpreters at every step. The second is the cache itself:
`py_compile` writes one even while `dont_write_bytecode` is true (the flag guards the import system's
own writes, not an explicit call), its header is the reference's, and after the source is gone the
module still imports through `SourcelessFileLoader`.

What is *not* compared is the payload: this runtime's cache carries its own code-object form, the
reference's carries a marshal stream. Only the header and the round-trip are printed, because those
are the parts both interpreters can agree on.
"""

import sys

# `os` and `py_compile` are pure-Python standard-library modules, so both interpreters read them from
# the reference library; this runtime reaches them the same way the other corpus scripts do.
STD = "/opt/homebrew/Cellar/python@3.14/3.14.10/Frameworks/Python.framework/Versions/3.14/lib/python3.14"
sys.path.insert(0, STD)

import os
import py_compile
import importlib.util

print("default", sys.dont_write_bytecode, sys.flags.dont_write_bytecode)
sys.dont_write_bytecode = True
print("set-true", sys.dont_write_bytecode, sys.flags.dont_write_bytecode)
sys.dont_write_bytecode = False
print("set-false", sys.dont_write_bytecode, sys.flags.dont_write_bytecode)

# A directory of its own, so the finder that imports from it is built after the cache exists and
# neither interpreter needs a cache invalidation the other might do differently.
try:
    os.mkdir("bcc_dir")
except OSError:
    pass

SUBJECT = "bcc_mod.py"
CACHE = os.path.join("bcc_dir", "bcc_mod.pyc")
for leftover in (SUBJECT, CACHE):
    try:
        os.remove(leftover)
    except OSError:
        pass

with open(SUBJECT, "w", encoding="utf-8") as f:
    f.write("VALUE = 47\n")

# The explicit call writes whether or not the import system would.
sys.dont_write_bytecode = True
cache = py_compile.compile(SUBJECT, cfile=CACHE, doraise=True)
print("explicit-write", cache == CACHE, os.path.exists(CACHE))
sys.dont_write_bytecode = False

data = open(CACHE, "rb").read()
print("header", data[:4] == importlib.util.MAGIC_NUMBER, int.from_bytes(data[4:8], "little"))
print("payload", len(data) - 16 > 0)

os.remove(SUBJECT)
sys.path.insert(0, os.path.dirname(CACHE) or ".")
import bcc_mod
print("sourceless", bcc_mod.VALUE, type(bcc_mod.__loader__).__name__)

os.remove(CACHE)
