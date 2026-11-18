match = 1
case = 2
type = 3
_ = 4
match(case, type, _)
match.attr
match[0]
type.mro
类型 = 5
变量 = 类型 + é
é = "é"
ćwiczenie = 6


def soft(match, case, type):
    return match, case, type


def outer():
    x = 1

    def inner():
        nonlocal x
        x += 1
        return x

    return inner


long_line = 1 + \
    2

joined = (1 +
          2 +
          3)

d = {"k": "v"}
quotes = f"{d["k"]}"
nested = f"{"inner" + f"{'deep'}"}"
triple = f"""{
    d["k"]
}"""

raw_backslash = r"C:\path\n"
unicode_escape = "\N{BULLET}\u00e9\t"
bytes_lit = b"abc" b"\x00"
