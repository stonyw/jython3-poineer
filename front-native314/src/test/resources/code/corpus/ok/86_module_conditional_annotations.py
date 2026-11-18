# probes: names, types, marks, zval
x: int
if False:
    y: float
z: str = 'hi'

annotate = globals()['__annotate__']
names = list(annotate(1))
types = [annotate(1)[name].__name__ for name in names]
marks = sorted(globals()['__conditional_annotations__'])
zval = z
