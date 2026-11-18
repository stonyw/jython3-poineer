# probes: out, has_annotate, marks
class Box:
    def __init__(self):
        self.x = 0


box = Box()
box.x: int = 5
box.y: int
d = {}
d['k']: str = 'v'
d['j']: int
holder = [0]
holder[0]: bool = True

out = (box.x, d['k'], holder[0])
has_annotate = '__annotate__' in globals()
marks = sorted(globals()['__conditional_annotations__'])
