# probes: n0, bound0, c0, c1, n2, n3, n4, default4
def f[T: int, U: (int, str), *Ts, **P, D = int](a: T) -> T:
    return a

n0 = f.__type_params__[0].__name__
bound0 = f.__type_params__[0].__bound__.__name__
c0 = f.__type_params__[1].__constraints__[0].__name__
c1 = f.__type_params__[1].__constraints__[1].__name__
n2 = f.__type_params__[2].__name__
n3 = f.__type_params__[3].__name__
n4 = f.__type_params__[4].__name__
default4 = f.__type_params__[4].__default__.__name__
