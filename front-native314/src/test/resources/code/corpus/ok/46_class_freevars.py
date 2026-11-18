# probes: r1, r2
def build(base):
    class Node:
        step = base + 1

        def value(self):
            return base * 10

    return Node

K = build(4)
r1 = K.step
r2 = K().value()
