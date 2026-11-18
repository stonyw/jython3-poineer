# probes:
class Context:
    async def __aenter__(self):
        return 1

    async def __aexit__(self, exc_type, exc, tb):
        return False


async def failing():
    async with Context():
        raise ValueError('boom')


def run(c):
    try:
        c.send(None)
    except StopIteration as exc:
        return exc.value


run(failing())
