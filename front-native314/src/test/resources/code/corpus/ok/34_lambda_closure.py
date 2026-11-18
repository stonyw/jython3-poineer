# probes: r1, r2, r3, r4
def make_adder(n):
    return lambda x: x + n

def make_variadic():
    return lambda *args, **kwargs: (len(args), kwargs["step"])

add5 = make_adder(5)
r1 = add5(10)
r2 = add5.__name__
r3 = add5.__qualname__
v = make_variadic()
r4 = v(1, 2, 3, step=4)
