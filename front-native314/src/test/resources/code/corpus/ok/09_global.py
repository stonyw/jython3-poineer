# probes: r1, r2, r3
counter = 0

def bump(step):
    global counter
    counter += step
    return counter

r1 = bump(2)
r2 = bump(3)
r3 = counter
