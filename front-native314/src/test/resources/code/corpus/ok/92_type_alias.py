# probes: alias_type, alias_name, value_name, value_callable, param_names
type X = int

alias_type = type(X).__name__
alias_name = X.__name__
value_name = X.__value__.__name__
value_callable = callable(X.__value__)
param_names = [p.__name__ for p in X.__type_params__]
