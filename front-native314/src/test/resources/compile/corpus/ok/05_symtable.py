# probes: r1, r2, r3
import _symtable
st = _symtable.symtable("def f(a):\n    return a + b\n", "<s>", "single")
r1 = (st.type, st.name, st.nested, st.lineno)
child = st.children[0]
r2 = (child.type, child.name, sorted(child.symbols.items()))
r3 = (child.varnames, child.nested, child.lineno)
