# probes: value_name, param_names, value_repr
def make():
    type X = int
    if True:
        type Y[T] = list[T]
    return X, Y

X, Y = make()
value_name = X.__value__.__name__
param_names = [p.__name__ for p in Y.__type_params__]
value_repr = repr(Y.__value__)
