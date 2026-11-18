# probes: r1, r2, r3
def tag(name):
    def wrap(obj):
        obj.tag = name
        return obj
    return wrap

@tag("first")
@tag("second")
class Widget:
    pass

def twice(fn):
    def inner(x):
        return fn(fn(x))
    return inner

@twice
def inc(x):
    return x + 1

r1 = Widget.tag
r2 = inc(5)
r3 = inc(0)
