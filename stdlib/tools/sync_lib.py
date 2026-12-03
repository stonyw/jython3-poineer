#!/usr/bin/env python3
"""Assemble the pure-Python standard library into the source tree's ``Lib``.

The runtime implements the extension modules in Java; everything else is the
reference implementation's own ``.py`` files, selected by
``sys.stdlib_module_names`` — a name belongs here exactly when the reference
installation carries ``<name>.py`` or ``<name>/__init__.py`` for it.

One generated module is outside that list and still has to travel.  ``sysconfig``
imports ``_sysconfigdata_<platform>_<os>`` and that module is written by the build
system of the reference installation, not shipped in the source tree, so it has no
entry in ``sys.stdlib_module_names``.  Without it ``import sysconfig`` raises
``ModuleNotFoundError``, and ``ensurepip`` — which queries ``sysconfig`` while being
imported — cannot even load.  Every ``_sysconfigdata_*.py`` is copied for the
same reason the rest of the library is: jy3 has no C build of its own to describe,
and the reference's answer is the one the differential tests compare against.

The destination is a build product, not a library to edit by hand.  ``installDist``
copies it into ``lib/python3.14`` under the installation prefix, so upgrading the
standard library means replacing that directory and rebuilding nothing.

    python3.14 stdlib/tools/sync_lib.py --dest Lib
    python3.14 stdlib/tools/sync_lib.py --dest Lib --check
"""

import argparse
import hashlib
import os
import shutil
import sys
import sysconfig

SKIP_DIRECTORIES = {"__pycache__"}

# `sys.stdlib_module_names` leaves out `test`, but the reference installation ships it beside the
# library and the suite's subprocesses (`assert_python_ok` runs them under `-E`) import
# `test.support` from there. It travels for the same reason the rest does: a test run on the
# installed tree must see what the reference installation shows.
EXTRA_PACKAGES = {"test"}


def pure_modules(source):
    """Yield ``(name, is_package)`` for every stdlib name the source spells in Python."""
    for name in sorted(sys.stdlib_module_names):
        if os.path.isfile(os.path.join(source, name + ".py")):
            yield name, False
        elif os.path.isfile(os.path.join(source, name, "__init__.py")):
            yield name, True


def generated_modules(source):
    """Yield the generated top-level modules the reference build wrote beside the library."""
    for entry in sorted(os.listdir(source)):
        if entry.startswith("_sysconfigdata_") and entry.endswith(".py"):
            yield entry, os.path.join(source, entry)


def expected_files(source):
    """The relative paths the assembled library must contain."""
    expected = {}
    for name, is_package in pure_modules(source):
        if not is_package:
            expected[name + ".py"] = os.path.join(source, name + ".py")
            continue
        root = os.path.join(source, name)
        for directory, subdirectories, files in os.walk(root):
            subdirectories[:] = sorted(d for d in subdirectories if d not in SKIP_DIRECTORIES)
            for entry in sorted(files):
                path = os.path.join(directory, entry)
                expected[os.path.relpath(path, source)] = path
    for name in EXTRA_PACKAGES:
        root = os.path.join(source, name)
        if not os.path.isdir(root):
            continue
        for directory, subdirectories, files in os.walk(root):
            subdirectories[:] = sorted(d for d in subdirectories if d not in SKIP_DIRECTORIES)
            for entry in sorted(files):
                path = os.path.join(directory, entry)
                expected[os.path.relpath(path, source)] = path
    for relative, path in generated_modules(source):
        expected[relative] = path
    return expected


def digest(path):
    with open(path, "rb") as stream:
        return hashlib.sha256(stream.read()).hexdigest()


def assemble(source, destination):
    expected = expected_files(source)
    if os.path.isdir(destination):
        shutil.rmtree(destination)
    for relative, path in expected.items():
        target = os.path.join(destination, relative)
        os.makedirs(os.path.dirname(target), exist_ok=True)
        shutil.copy2(path, target)
    modules = sum(1 for _ in pure_modules(source))
    print(f"assembled {modules} modules ({len(expected)} files) into {destination}")


def check(source, destination):
    expected = expected_files(source)
    problems = []
    for relative, path in expected.items():
        target = os.path.join(destination, relative)
        if not os.path.isfile(target):
            problems.append(f"missing: {relative}")
        elif digest(path) != digest(target):
            problems.append(f"stale: {relative}")
    if os.path.isdir(destination):
        for directory, subdirectories, files in os.walk(destination):
            subdirectories[:] = [d for d in subdirectories if d not in SKIP_DIRECTORIES]
            for entry in files:
                relative = os.path.relpath(os.path.join(directory, entry), destination)
                if relative not in expected:
                    problems.append(f"unexpected: {relative}")
    if problems:
        for problem in problems[:20]:
            print(problem, file=sys.stderr)
        if len(problems) > 20:
            print(f"... and {len(problems) - 20} more", file=sys.stderr)
        print("the assembled library is stale: run `./gradlew :stdlib:syncLib`", file=sys.stderr)
        return 1
    print(f"{destination} matches {source}")
    return 0


def main(argv):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", default=sysconfig.get_path("stdlib"),
                        help="the reference installation's Lib directory")
    parser.add_argument("--dest", required=True, help="where to assemble the library")
    parser.add_argument("--check", action="store_true",
                        help="report whether --dest already matches --source")
    arguments = parser.parse_args(argv)
    if not os.path.isdir(arguments.source):
        parser.error(f"no standard library at {arguments.source}")
    if arguments.check:
        return check(arguments.source, arguments.dest)
    assemble(arguments.source, arguments.dest)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
