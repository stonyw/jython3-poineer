# probes: r1, r2, r3
def classify(n):
    if n < 0:
        return "negative"
    elif n == 0:
        return "zero"
    else:
        return "positive"

r1 = classify(-3)
r2 = classify(0)
r3 = classify(9)
