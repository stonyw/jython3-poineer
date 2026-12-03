package org.python.core;

/**
 * {@code _zoneinfo}: the C accelerator's module name, answered by the pure-Python implementation.
 *
 * <p>CPython builds this module from {@code Modules/_zoneinfo.c} on {@code datetime_CAPI}; this
 * runtime has no C extension, so {@code zoneinfo}'s own {@code _zoneinfo.py} provides the class.
 * Having the name as a built-in module matters for a reason beyond the class itself: {@code import
 * zoneinfo} then takes its accelerator path and a fresh import with {@code _zoneinfo} blocked falls
 * back to the package's copy, which is the pair of module identities the reference's tests set up.
 *
 * <p>The only visible difference is the wording of a non-ASCII POSIX TZ string: the C accelerator
 * parses the footer's bytes, so its complaint quotes them, while the pure-Python copy names the
 * decoded text. The source below swaps the parser the package's module calls, which keeps that
 * difference local to this module identity.
 */
final class ZoneinfoModule {

    private static final String SOURCE =
            "import weakref\n"
            + "import zoneinfo._zoneinfo as _impl\n"
            + "_original = _impl._parse_tz_str\n"
            + "def _parse_tz_str(tz_str):\n"
            + "    if not tz_str.isascii():\n"
            + "        raise ValueError(f\"{tz_str.encode('utf-8')!r} is not a valid TZ string\")\n"
            + "    return _original(tz_str)\n"
            + "_impl._parse_tz_str = _parse_tz_str\n"
            + "_weak = weakref.WeakValueDictionary()\n"
            + "class _NoWeakCache:\n"
            + "    def __get__(self, obj, owner=None):\n"
            + "        raise AttributeError('_weak_cache')\n"
            + "class ZoneInfo(_impl.ZoneInfo):\n"
            + "    __module__ = 'zoneinfo'\n"
            + "    def __new__(cls, key):\n"
            + "        cache = _weak if cls is ZoneInfo else cls._weak_cache\n"
            + "        instance = cache.get(key, None)\n"
            + "        if instance is None:\n"
            + "            tmp = cls._new_instance(key)\n"
            + "            tmp._from_cache = True\n"
            + "            instance = cache.setdefault(key, tmp)\n"
            + "        if not isinstance(instance, cls):\n"
            + "            raise RuntimeError(\n"
            + "                f\"Unexpected instance of {type(instance).__name__} in \"\n"
            + "                f\"{cls.__name__} weak cache for key {key!r}\")\n"
            + "        cls._strong_cache[key] = cls._strong_cache.pop(key, instance)\n"
            + "        if len(cls._strong_cache) > cls._strong_cache_size:\n"
            + "            try:\n"
            + "                cls._strong_cache.popitem(last=False)\n"
            + "            except KeyError:\n"
            + "                pass\n"
            + "        return instance\n"
            + "    @classmethod\n"
            + "    def clear_cache(cls, *, only_keys=None):\n"
            + "        cache = _weak if cls is ZoneInfo else cls._weak_cache\n"
            + "        if only_keys is not None:\n"
            + "            for key in only_keys:\n"
            + "                cache.pop(key, None)\n"
            + "                cls._strong_cache.pop(key, None)\n"
            + "        else:\n"
            + "            cache.clear()\n"
            + "            cls._strong_cache.clear()\n"
            + "ZoneInfo._weak_cache = _NoWeakCache()\n";

    private static PyModule module;

    private ZoneinfoModule() {
    }

    /** The module, built on first use. Synchronized because two frames may import it in one process. */
    static synchronized PyModule install() {
        if (module != null) {
            return module;
        }
        if (!PyRuntime.hasSourceCompiler()) {
            throw Slots.notImplemented("_zoneinfo needs a compiler (setSourceCompiler)");
        }
        PyModule built = PyRuntime.namespace(new PyModule("_zoneinfo"));
        PyRuntime.markBuiltIn(built, "_zoneinfo");
        PyDict globals = built.dictionary();
        PyRuntime.runIn(PyRuntime.compileSource(SOURCE, "<_zoneinfo>"), globals, globals);
        built.set("__name__", PyStr.interned("_zoneinfo"));
        PyRuntime.registerBuiltInModule("_zoneinfo", built);
        module = built;
        return built;
    }
}
