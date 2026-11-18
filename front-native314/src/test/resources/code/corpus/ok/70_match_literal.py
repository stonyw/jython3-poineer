# probes: r1, r2, r3
class Color:
    RED = 'red'
    BLUE = 'blue'


def number(x):
    match x:
        case 1:
            return 'one'
        case -2:
            return 'minus two'
        case 3.5:
            return 'float'
        case 'a':
            return 'letter'
    return 'other'


def color(c):
    match c:
        case Color.RED:
            return 'red!'
        case Color.BLUE:
            return 'blue!'
        case _:
            return 'unknown'


r1 = number(-2)
r2 = number(3.5)
r3 = color('blue')
