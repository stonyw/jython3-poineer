# probes: plain_value, plain_kw, outer_value, outer_kw, method_value, method_kw, method_annotations, nested_value, nested_kw, closure_value, closure_kw, lambda_value, lambda_kw, generic_value, generic_kw

def plain(*, __x=1):
    return __x

def outer():
    def inner(*, __a=1):
        return __a
    return inner

outer_fn = outer()

class C:
    def method(self, *, __y: int = 2):
        return __y

    def nested(self):
        def inner(*, __z=3):
            return __z
        return inner

    def closure(self, value):
        def inner(*, __w=value):
            return __w
        return inner

    lam = lambda self, *, __q=4: __q

    def gmethod[T](self, *, __g=5):
        return __g

plain_value = plain()
plain_kw = plain.__kwdefaults__
outer_value = outer_fn()
outer_kw = outer_fn.__kwdefaults__
method_value = C().method()
method_kw = C.method.__kwdefaults__
method_annotations = C.method.__annotations__

nested = C().nested()
nested_value = nested()
nested_kw = nested.__kwdefaults__

closed = C().closure(6)
closure_value = closed()
closure_kw = closed.__kwdefaults__

lambda_value = C().lam()
lambda_kw = C.lam.__kwdefaults__

generic_value = C().gmethod()
generic_kw = C.gmethod.__kwdefaults__
