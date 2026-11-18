# probes:
async def failing_gen():
    yield 1
    raise KeyError('late')


def first(ag):
    try:
        ag.__anext__().send(None)
    except StopIteration as exc:
        return exc.value


gen = failing_gen()
first(gen)
gen.__anext__().send(None)
