class A:
    x = 1

    def m(self):
        return __class__, x

    def n(self):
        return super().n


class B:
    def m(self):
        class Inner:
            def k(self):
                return __class__

        return Inner
