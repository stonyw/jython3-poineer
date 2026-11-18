a = 1
b = 2
empty = f""
plain = f"no fields"
simple = f"{a}"
conv = f"{a!r}"
conv_s = f"{a!s} {b!a}"
spec = f"{a:>10}"
nested_spec = f"{a:{b}}"
literal_braces = f"{{literal}}"
debug = f"{a=}"
debug_spec = f"{a = !r:>{b}}"
spaces = f"{ a + b }"
single_nested = f"{'text'}"
nested_fstring = f"{f'{a}'}"
mixed = f"pre{a}mid{b}post"
subscript = f'{a!s:{b}.{a}}'
dict_literal = f"{ {'k': 1} }"
backslash_expr = f"{'\x41'}"
multiline = f"""first
{a}
last"""
multiline_expr = f"{
    a
}"
comment_expr = f"{a # comment
}"
triple_nested = f"""{f"""{a}"""}"""
raw_fstring = rf"raw {a} \n"
fr_fstring = fr"raw {a} \t"
