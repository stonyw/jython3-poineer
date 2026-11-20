# probes: r1
# The builtin method is reached through an attribute call, so the refusal names the class that
# defines the method (`BaseException`), not the class of the value.
class Sharp(ValueError):
    pass


r1 = Sharp().with_traceback()
