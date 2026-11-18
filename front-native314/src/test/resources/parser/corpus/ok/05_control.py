if a:
    pass
elif b:
    pass
elif c:
    pass
else:
    pass

while a:
    break
else:
    pass

for i in range(3):
    continue
else:
    pass

for x, *y in z:
    pass

try:
    x = 1
except ValueError as e:
    raise
except (TypeError, KeyError):
    raise e from None
else:
    pass
finally:
    pass

try:
    pass
except* ValueError:
    pass
except* TypeError as e:
    pass
finally:
    pass

with open("f") as fh:
    pass

with (open("a") as a, open("b") as b, open("c")):
    pass

with a as b, c as d:
    pass


async def af():
    await g()
    async for x in y:
        pass
    async with cm() as v:
        pass
    return [i async for i in y]
