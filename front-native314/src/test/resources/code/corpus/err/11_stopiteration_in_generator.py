# probes: r1
def f():
    raise StopIteration('oops')
    yield


list(f())
