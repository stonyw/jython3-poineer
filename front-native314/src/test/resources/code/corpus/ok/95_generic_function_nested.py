# probes: param_names, called, ann_x, ann_ret
def make(base):
    def f[T](x: T) -> T:
        return x + base
    return f

f = make(10)
param_names = [p.__name__ for p in f.__type_params__]
called = f(5)
ann_x = f.__annotations__['x'].__name__
ann_ret = f.__annotations__['return'].__name__
