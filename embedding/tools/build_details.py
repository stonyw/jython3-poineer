"""Write ``build-details.json`` beside the installed standard library.

CPython's installer writes this file from ``Tools/build/generate-build-details.py``.
The jy3 distribution is assembled by Gradle, which has no step for it, so the
installed launcher writes it after ``installDist`` has copied ``Lib/``. Reading the
values from the running installation is what makes the file describe the tree it
sits in rather than the build that assembled that tree.
"""

import json
import os
import sys
import sysconfig


def version_info():
    info = sys.version_info
    return {
        "major": info.major,
        "minor": info.minor,
        "micro": info.micro,
        "releaselevel": info.releaselevel,
        "serial": info.serial,
    }


def main():
    implementation = sys.implementation
    data = {
        "schema_version": "1.0",
        "base_prefix": sys.base_prefix,
        "base_interpreter": sys.executable,
        "platform": sysconfig.get_platform(),
        "language": {
            "version": "%d.%d" % (sys.version_info.major, sys.version_info.minor),
            "version_info": version_info(),
        },
        "implementation": {
            "name": implementation.name,
            "cache_tag": implementation.cache_tag,
            "version": version_info(),
            "hexversion": sys.hexversion,
            "_multiarch": implementation._multiarch,
            "supports_isolated_interpreters": implementation.supports_isolated_interpreters,
        },
        # A relocated installation is never asked to prove these paths exist, but the section
        # itself is part of the schema, so it names where the installation would look for them.
        "c_api": {
            "headers": os.path.join(sys.prefix, "include", "python3.14"),
            "pkgconfig_path": os.path.join(sys.prefix, "lib", "pkgconfig"),
        },
    }
    path = os.path.join(sysconfig.get_path("stdlib"), "build-details.json")
    with open(path, "w", encoding="utf-8") as stream:
        json.dump(data, stream, indent=2)
        stream.write("\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())
