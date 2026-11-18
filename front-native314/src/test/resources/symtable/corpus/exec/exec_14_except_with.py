def f(path):
    try:
        raise ValueError("x")
    except ValueError as err:
        print(err)
    except (TypeError, KeyError):
        pass
    else:
        pass
    finally:
        pass
    with open(path) as fh, open(path) as gh:
        return fh, gh
