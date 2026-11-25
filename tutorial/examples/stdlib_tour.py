"""标准库巡览：随发行版装配的纯 Python 模块 + 运行时提供的 Java 实现模块。

运行：
    jy3 stdlib_tour.py
"""

import asyncio
import collections
import csv
import dataclasses
import datetime
import decimal
import fractions
import hashlib
import io
import json
import logging
import pathlib
import re
import sys
import xml.etree.ElementTree as ET


@dataclasses.dataclass
class Item:
    name: str
    qty: int


print("json:", json.dumps({"items": [dataclasses.asdict(Item("bolt", 3))]}, ensure_ascii=False))
print("pathlib:", pathlib.PurePosixPath("/opt") / "lib" / "x.so")
print("re:", re.sub(r"\d+", "#", "a12b3"))

rows = list(csv.reader(io.StringIO("name,qty\nbolt,3\n")))
print("csv:", rows[1])

print("hashlib:", hashlib.sha256(b"abc").hexdigest()[:16])
print("decimal:", decimal.Decimal("1.1") + decimal.Decimal("2.2"))
print("fractions:", fractions.Fraction(1, 3) + fractions.Fraction(1, 6))
print("datetime:", datetime.date(2026, 11, 25).isoformat())

counter = collections.Counter("abracadabra")
print("collections:", counter.most_common(2))

root = ET.fromstring("<r><c>1</c></r>")
print("elementtree:", root[0].text)

logging.basicConfig(level=logging.INFO, format="%(levelname)s:%(message)s")
logging.info("logging works")


async def main():
    await asyncio.sleep(0.01)
    return "asyncio ok"


print(asyncio.run(main()))

print("stdlib names:", len(sys.stdlib_module_names), "| implementation:", sys.implementation.name)

# 未实现模块会给出明确的 ModuleNotFoundError，而不是崩溃
try:
    import sqlite3
except ModuleNotFoundError as exc:
    print("sqlite3:", exc)
