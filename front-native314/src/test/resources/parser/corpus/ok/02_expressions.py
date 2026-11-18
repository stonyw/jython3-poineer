a = 1 + 2 * 3 - 4 / 5 // 6 % 7 @ 8
b = 2 ** 3 ** 4
c = -a + +b - ~a
d = not a and b or c
e = a < b <= c == d != e is f is not g in h not in i
f = a if b else c
g = (a := 10)
h = lambda a, b=1, *args, c, **kw: a + b
i = obj.attr1.attr2
j = obj[1]
k = obj[1:2]
l = obj[1:2:3]
m = obj[:]
n = obj[::2]
o = obj[1, 2]
p = obj[1,]
q = obj[*a]
r = obj[1, 2:3]
s = f(1, 2, *args, k=1, **kw)
t = f(x for x in y)
u = (1, 2, 3)
v = [1, 2, 3]
w = {1, 2, 3}
x = {"a": 1, **other}
y = ()
z = []
aa = {}
ab = {**a, "b": 2}
ac = (1,)
ad = 1,
ae = *a, *b,
af = [*a, *b]
ag = {*a, *b}
ah = ()
ai = [x := 1]
