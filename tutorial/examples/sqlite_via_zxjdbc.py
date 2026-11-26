"""SQLite through zxJDBC: the DB-API 2.0 route this runtime documents instead of `_sqlite3`.

The runtime does not bind libsqlite3 (`sqlite3` / `_sqlite3` are recorded as not done in
`docs/sqlite3-inventory.md`).  The supported route is Jython 2's `zxJDBC`: a DB-API 2.0 face
over any JDBC driver, with the driver supplied on the classpath.

Run it with a driver:

    jy3 -cp /path/to/sqlite-jdbc-3.54.1.0.jar sqlite_via_zxjdbc.py

Without one the module still imports and `connect` answers the documented `InterfaceError`;
this script then prints where the jar comes from and the exact command, and exits 0, because
the driver is an optional dependency rather than a missing module.
"""

import zxJDBC

URL = "jdbc:sqlite::memory:"
DRIVER = "org.sqlite.JDBC"


def main():
    try:
        connection = zxJDBC.connect(URL, None, None, DRIVER)
    except zxJDBC.InterfaceError as exc:
        print("zxJDBC imported, but no SQLite driver is on the classpath:")
        print(" ", exc)
        print("Get org.xerial:sqlite-jdbc:3.54.1.0 (Maven Central) and put it on -cp:")
        print("  jy3 -cp sqlite-jdbc-3.54.1.0.jar sqlite_via_zxjdbc.py")
        return 0

    cursor = connection.cursor()
    try:
        cursor.execute("create table item (id integer primary key, name text, price real)")
        cursor.executemany(
            "insert into item (name, price) values (?, ?)",
            [("spanner", 3.5), ("bolt", 0.25)],
        )
        print("inserted", cursor.rowcount, "lastrowid", cursor.lastrowid)

        cursor.execute("select id, name, price from item order by id")
        print("columns", [column[0] for column in cursor.description])
        for row in cursor:
            print("row", row)

        cursor.execute("select name from item where price > ?", (1.0,))
        print("fetchall", cursor.fetchall())

        cursor.execute("update item set price = price + 1 where id = ?", (1,))
        connection.commit()
        cursor.execute("select price from item where id = 1")
        print("updated", cursor.fetchone()[0])

        try:
            cursor.execute("insert into item (id, name) values (1, 'duplicate')")
        except zxJDBC.IntegrityError as exc:
            print("IntegrityError", exc)
        connection.rollback()
    finally:
        cursor.close()
        connection.close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
