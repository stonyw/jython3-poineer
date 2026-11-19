def f():
    try:
        pass
    finally:
        def nested():
            return 1

        nested()
