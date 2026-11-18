# probes: r1, r2, r3, r4
def target():
    pass

target.note = "x"
del target.note
r1 = "deleted attribute"

values = [1, 2, 3]
del values[1]
r2 = values

mapping = {"a": 1, "b": 2}
del mapping["a"]
r3 = mapping

temp = 5
del temp
r4 = "gone"
