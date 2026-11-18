# probes: param_names, an_x, an_ret, called
def f[T](x: T) -> T:
    return x

param_names = [p.__name__ for p in f.__type_params__]
an_x = f.__annotations__['x'].__name__
an_ret = f.__annotations__['return'].__name__
called = f(3)
