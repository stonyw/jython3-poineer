"""`_abc`: the state helpers `abc.py` imports when the C module is present.

The reference implements these in `Modules/_abc.c`; `_py_abc.py` mirrors the same
semantics for platforms without it. This file keeps the parts that are plain attribute
and weakset work — initialization, registration, the dumps and the counter. The two
checking helpers (`_abc_instancecheck`, `_abc_subclasscheck`) are installed from Java
in `AbcModule`, because the reference's are C and must not leave a Python frame.
"""

from _weakrefset import WeakSet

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


def _abc_register(cls, subclass):
    global _counter
    if not isinstance(subclass, type):
        raise TypeError('Can only register classes')
    if issubclass(subclass, cls):
        return subclass
    if issubclass(cls, subclass):
        raise RuntimeError('Refusing to create an inheritance cycle')
    cls._abc_registry.add(subclass)
    _counter += 1
    return subclass
