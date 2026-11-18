# probes: alias_type, alias_name, param_names, value_repr, param_type
type X[T] = list[T]

alias_type = type(X).__name__
alias_name = X.__name__
param_names = [p.__name__ for p in X.__type_params__]
value_repr = repr(X.__value__)
param_type = type(X.__type_params__[0]).__name__
