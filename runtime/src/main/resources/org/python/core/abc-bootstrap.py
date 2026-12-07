"""`_abc`: the state helpers `abc.py` imports when the C module is present.

The reference implements these in `Modules/_abc.c`; `_py_abc.py` mirrors the same
semantics for platforms without it. This file keeps the parts that are plain attribute
and weakset work — initialization, the dumps and the counter. The three checking and
registering helpers (`_abc_instancecheck`, `_abc_subclasscheck`, `_abc_register`) are
installed from Java in `AbcModule`, because the reference's are C, must not leave a
Python frame, and registration also writes the type's pattern flags.
"""

from _weakref import ref


class WeakSet:
    """The part of `_weakrefset.WeakSet` the ABC state needs, and no more.

    The reference's `_abc` is C and keeps its registries in its own weak sets, so
    importing `abc` does not drag in `_weakrefset` — and through it `types`, which
    a startup with `-I` must not carry. This class is a weak set over one dict,
    with the same `add`/`clear`/`__contains__`/`__iter__` surface the helpers and
    the Java checking functions use.
    """

    def __init__(self):
        self.data = {}

    def add(self, item):
        key = id(item)

        def gone(_reference, data=self.data, key=key):
            data.pop(key, None)

        self.data[key] = ref(item, gone)

    def __contains__(self, item):
        entry = self.data.get(id(item))
        return entry is not None and entry() is item

    def __iter__(self):
        for entry in list(self.data.values()):
            item = entry()
            if item is not None:
                yield item

    def __len__(self):
        return sum(1 for entry in self.data.values() if entry() is not None)

    def clear(self):
        self.data.clear()

_counter = 0


def get_cache_token():
    return _counter


def _reset_registry(cls):
    cls._abc_registry.clear()


def _reset_caches(cls):
    cls._abc_cache.clear()
    cls._abc_negative_cache.clear()


def _get_dump(cls):
    return (cls._abc_registry,
            frozenset(cls._abc_cache),
            frozenset(cls._abc_negative_cache),
            cls._abc_negative_cache_version)


def _abc_init(cls):
    global _counter
    abstracts = {name for name, value in cls.__dict__.items()
                 if getattr(value, '__isabstractmethod__', False)}
    for base in cls.__bases__:
        for name in getattr(base, '__abstractmethods__', ()):
            value = getattr(cls, name, None)
            if getattr(value, '__isabstractmethod__', False):
                abstracts.add(name)
    cls.__abstractmethods__ = frozenset(abstracts)
    cls._abc_registry = WeakSet()
    cls._abc_cache = WeakSet()
    cls._abc_negative_cache = WeakSet()
    cls._abc_negative_cache_version = _counter

