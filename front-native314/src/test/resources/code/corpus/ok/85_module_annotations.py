# probes: names, types, value, marks, unbound
x: int
y: str = 'hello'
z: list = [1, 2]

annotate = globals()['__annotate__']
names = list(annotate(1))
types = [annotate(1)[name].__name__ for name in names]
value = y
marks = sorted(globals()['__conditional_annotations__'])
unbound = 'x' in globals()
