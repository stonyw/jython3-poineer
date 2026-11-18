l = [x for x in range(10) if x % 2]
s = {x for x in y}
d = {k: v for k, v in items}
g = (x for x in y)
nested = [[y for y in row] for row in grid]
filtered = [x for x in a for y in b if x and y]
tuple_target = [x for x, y in pairs]
walrus = [y for x in data if (y := f(x)) is not None]


async def async_comps():
    a = [x async for x in agen]
    b = {x async for x in agen if x}
    c = {k: v async for k, v in aiter}
    d = (x async for x in agen)
    return a, b, c, d
