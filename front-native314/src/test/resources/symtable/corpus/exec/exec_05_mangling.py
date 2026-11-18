class C:
    __private = 1

    def m(self):
        return self.__private

    def n(self):
        return C.__private


class _D:
    __x = 1

    def m(self):
        return self.__x


class __E:
    __y = 1

    def m(self):
        return self.__y
