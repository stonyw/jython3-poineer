plain = "double"
single = 'single'
escaped = "quote \" and \\ and \n and \t and \x41 and \101"
raw = r"raw \n \" still one backslash"
raw_single = r'\''
byte = b"bytes\x00"
raw_byte = rb"raw bytes \x00"
raw_byte_caps = BR'upper prefixes'
unicode_pfx = u"legacy prefix"
adjacent = "a" "b" 'c' r"d" b"e"
triple = """line1
line2"""
triple_single = '''it's
fine'''
triple_empty = """"""
triple_escape = """ends with \""""
triple_quotes = """contains "" inside"""
concat_triple = """a""" """b"""
nonascii = "caf\u00e9 \N{BULLET}"
empty = ""
