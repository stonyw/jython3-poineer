# probes: r1, r2, r3
limit = 10

def scaled(values):
    return values * limit

r1 = scaled(2)
limit = 3
r2 = scaled(2)

def shadow(limit):
    return limit + 1

r3 = shadow(1)
