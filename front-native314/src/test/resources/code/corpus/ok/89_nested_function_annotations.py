# probes: inner_qual, inner_names, caught, outer_qual
def outer(a: int) -> str:
    def inner(b: a) -> a:
        return b

    return inner


f = outer(1)
inner_qual = f.__annotate__.__qualname__
inner_names = list(f.__annotations__)
caught = f.__annotations__['b'] == 1
outer_qual = outer.__annotate__.__qualname__
