"""M5 slice 79: how `importlib.metadata` finds a distribution.

The reference reaches distributed metadata through a walk over `sys.meta_path`: every finder that
has `find_distributions` is asked for the distributions under a context's paths. `PathFinder` is
the finder that answers it, by handing the call to `importlib.metadata.MetadataPathFinder`.

This script builds one `.dist-info` and one legacy `.egg-info` in a directory of its own, puts that
directory on `sys.path`, and prints what each public door answers: the finder's presence, the
distribution by name (including a name that needs normalization), its version, metadata, entry
points, files and requirements, the legacy egg, the `PackageNotFoundError` for a name that is not
there, and the three internal spellings the metadata tests read. Nothing prints a temp path, an
address or an ordering that the file system decides.
"""

import sys

STD = "/opt/homebrew/Cellar/python@3.14/3.14.10/Frameworks/Python.framework/Versions/3.14/lib/python3.14"
sys.path.insert(0, STD)

import importlib
import importlib.machinery
import os
import shutil

# This runtime builds `importlib` when the interpreter starts, before a script's own path exists,
# so its `__path__` names no directory until the script points it at the standard library it just
# put on `sys.path`. On the reference the entry is already there, so the insert only repeats it.
importlib.__path__.insert(0, os.path.join(STD, "importlib"))

import importlib.metadata as md

DIR = "meta46"
shutil.rmtree(DIR, ignore_errors=True)
SITE = os.path.abspath(DIR)
DIST_INFO = os.path.join(SITE, "distinfo_pkg-1.0.0.dist-info")
EGG_INFO = os.path.join(SITE, "egginfo_pkg-2.0.0.egg-info")
os.makedirs(DIST_INFO)
os.makedirs(EGG_INFO)

with open(os.path.join(DIST_INFO, "METADATA"), "w") as file:
    file.write("Name: distinfo-pkg\nVersion: 1.0.0\nAuthor: Steven Ma\n\nOnce upon a time\n")
with open(os.path.join(DIST_INFO, "RECORD"), "w") as file:
    file.write("mod.py,sha256=abc,20\n")
with open(os.path.join(DIST_INFO, "entry_points.txt"), "w") as file:
    file.write("[entries]\nmain = mod:main\nns:sub = mod:main\n")
with open(os.path.join(DIST_INFO, "top_level.txt"), "w") as file:
    file.write("mod\n")
with open(os.path.join(EGG_INFO, "METADATA"), "w") as file:
    file.write("Name: egginfo-pkg\nVersion: 2.0.0\n")
with open(os.path.join(EGG_INFO, "top_level.txt"), "w") as file:
    file.write("egg_mod\n")
with open(os.path.join(SITE, "mod.py"), "w") as file:
    file.write("def main():\n    return 'mod'\n")

sys.path.insert(0, SITE)

print("finder", hasattr(importlib.machinery.PathFinder, "find_distributions"))
print("on-meta-path", any(f is importlib.machinery.PathFinder for f in sys.meta_path))

dist = md.distribution("distinfo-pkg")
print("name", dist.name, type(dist).__name__)
print("version", dist.version)
print("metadata", dist.metadata["Name"], dist.metadata["Version"])
print("metadata-json", dist.metadata.json["name"], dist.metadata.json["version"])
print("normalized", md.distribution("DistInfo_Pkg").name, md.version("distinfo-pkg"))
print("read", dist.read_text("entry_points.txt").strip().replace("\n", "|"))
print("files", sorted(path.name for path in dist.files))
print("requires", md.requires("distinfo-pkg"))
print("entry-points", [
    (ep.group, ep.name, ep.value, ep.extras) for ep in dist.entry_points
])
print("at-name", md.Distribution.at(DIST_INFO).name)

egg = md.distribution("egginfo-pkg")
print("egg", egg.name, egg.version, type(egg).__name__)
print("egg-path", os.path.basename(egg._path))
print("egg-top-level", egg.read_text("top_level.txt").strip())

print("discovered", sorted(item.name for item in md.distributions(path=[SITE])))
print("search", sorted(os.path.basename(path) for path in
                       md.MetadataPathFinder._search_paths("distinfo-pkg", [SITE])))
context = md.DistributionFinder.Context(name="distinfo-pkg", path=[SITE])
print("context", sorted(item.name for item in md.MetadataPathFinder.find_distributions(context)))
print("via-finder", sorted(item.name for item in
                           importlib.machinery.PathFinder.find_distributions(context=context)))
print("all", sorted(item.name for item in
                    importlib.machinery.PathFinder.find_distributions(
                        md.DistributionFinder.Context(path=[SITE]))))

try:
    md.distribution("does-not-exist")
except md.PackageNotFoundError as missing:
    print("missing", type(missing).__name__, str(missing))
try:
    md.distribution("")
except ValueError as blank:
    print("blank", type(blank).__name__, str(blank))
