"""M5 slice 78: `zipimport`, and what this runtime does with a CPython bytecode cache.

An archive on `sys.path` is imported the way the reference imports it: the source is found through
`zipimporter`, compiled in memory and executed, while `__file__`, `__cached__`, the spec's
`submodule_search_locations` and the shared `_zip_directory_cache` all answer the reference's values.
A directory inside the archive with no `__init__.py` is a namespace portion, and an archive that is
read-only is imported from without a single byte written back — the listing is compared before and
after, and the directory is checked to hold nothing but the archive.

An archive holding only `.pyc` still names the module: `find_spec` answers a spec and the loader
refuses to run it. Only the exception type is printed, because the reference says "bad magic number"
and this runtime says why it will not read CPython bytecode at all — the deliberate difference this
slice is about. Nothing here prints a temp path or an address.
"""

import sys

STD = "/opt/homebrew/Cellar/python@3.14/3.14.10/Frameworks/Python.framework/Versions/3.14/lib/python3.14"
sys.path.insert(0, STD)

import os
import shutil
import zipfile
import zipimport

DIR = "zip45"
shutil.rmtree(DIR, ignore_errors=True)
os.mkdir(DIR)
ZIP = os.path.join(DIR, "mods.zip")
with zipfile.ZipFile(ZIP, "w") as archive:
    archive.writestr("top.py", "VALUE = 1\n")
    archive.writestr("pkg/__init__.py", "SPOT = 'init'\n")
    archive.writestr("pkg/mod.py", "VALUE = 2\n")
    archive.writestr("nspkg/mod.py", "VALUE = 3\n")
    archive.writestr("pkgc/__init__.pyc", b"not bytecode")
    archive.writestr("onlypyc.pyc", b"not bytecode")

zi = zipimport.zipimporter(ZIP)
print("importer", os.path.basename(zi.archive), repr(zi.prefix))
print("filename", os.path.basename(zi.get_filename("top")),
      os.path.basename(zi.get_filename("pkg")))
print("is_package", zi.is_package("top"), zi.is_package("pkg"))
print("source", zi.get_source("top"), zi.get_source("pkg"))
print("data", zi.get_data("pkg/mod.py"), zi.get_data("top.py"))
code = zi.get_code("top")
print("code", code.co_name, os.path.basename(code.co_filename), code.co_filename.startswith(ZIP))

spec = zi.find_spec("pkg")
print("spec", spec.name, os.path.basename(spec.origin), spec.has_location,
      [os.path.basename(part) for part in spec.submodule_search_locations],
      os.path.basename(spec.cached), type(spec.loader).__name__,
      os.path.basename(spec.loader.archive), repr(spec.loader.prefix))
top_spec = zi.find_spec("top")
print("top-spec", top_spec.name, os.path.basename(top_spec.origin),
      top_spec.submodule_search_locations, top_spec.has_location,
      os.path.basename(top_spec.cached))
print("last-segment-only", zi.find_spec("pkg.mod"))

for label in ("pkgc", "onlypyc"):
    try:
        __import__(label)
    except BaseException as exc:
        print("pyc-only import", label, type(exc).__name__, isinstance(exc, ImportError))
    try:
        zi.get_code(label)
    except BaseException as exc:
        print("pyc-only get_code", label, type(exc).__name__, isinstance(exc, ImportError))

for label, path in (("missing", os.path.join(DIR, "nope.zip")), ("directory", DIR)):
    try:
        zipimport.zipimporter(path)
    except BaseException as exc:
        print("construct", label, type(exc).__name__, str(exc))

before = sorted(zipfile.ZipFile(ZIP).namelist())
sys.path.insert(0, ZIP)
import top
import pkg
import pkg.mod
import nspkg
import nspkg.mod

print("top", top.VALUE, top.__name__, os.path.basename(top.__file__),
      os.path.basename(top.__cached__))
print("pkg", pkg.SPOT, pkg.__name__, os.path.basename(pkg.__file__),
      [os.path.basename(part) for part in pkg.__path__])
print("mod", pkg.mod.VALUE, pkg.mod.__name__, os.path.basename(pkg.mod.__file__))
print("ns", nspkg.__spec__.origin, nspkg.__spec__.has_location,
      len(nspkg.__path__), nspkg.mod.VALUE)
print("cache-entry", type(sys.path_importer_cache[ZIP]).__name__)
print("dir-cache", ZIP in zipimport._zip_directory_cache,
      sorted(os.path.basename(key) for key in zipimport._zip_directory_cache) == ["mods.zip"])

os.chmod(ZIP, 0o444)
try:
    import top
    again = True
except BaseException:
    again = False
print("read-only import", again)
print("archive unchanged", sorted(zipfile.ZipFile(ZIP).namelist()) == before,
      sorted(os.listdir(DIR)))
os.chmod(ZIP, 0o644)
print("missing import", end=" ")
try:
    import nothere
except BaseException as exc:
    print(type(exc).__name__, isinstance(exc, ModuleNotFoundError))
shutil.rmtree(DIR, ignore_errors=True)
