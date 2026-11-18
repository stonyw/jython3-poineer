# probes: value_name, param_names, value_repr, has_type_params
class Outer:
    type X = int
    type Y[T] = list[T]

value_name = Outer.X.__value__.__name__
param_names = [p.__name__ for p in Outer.Y.__type_params__]
value_repr = repr(Outer.Y.__value__)
has_type_params = '__type_params__' in vars(Outer)
