#!/usr/bin/env python3
"""Run generated Room statements against synthetic, in-memory SQLite. Build :app:kspDebugKotlin first."""
import json
import re
import sqlite3
from pathlib import Path


def generated_database():
    base = Path(__file__).resolve().parents[1] / "app/build/generated/ksp/debug"
    impl = next(base.rglob("BookkeeperDatabase_Impl.java"), None)
    if not impl:
        raise SystemExit("Run ./gradlew :app:kspDebugKotlin first")
    db = sqlite3.connect(":memory:")
    for ddl in re.findall(r'db.execSQL\("(CREATE [^"]+)"\)', impl.read_text()):
        if "`bills`" in ddl:
            db.execute(ddl)
    dao = (impl.parent / "dao/BillDao_Impl.java").read_text()
    statements = dict(re.findall(
        r'public [^\n(]+ (\w+)\([^)]*\) \{\s+final String _sql = "([^"]+)";', dao
    ))
    statements["updateTags"] = re.search(r'_query = "(UPDATE bills SET tag_ids_json[^"]+)"', dao)[1]
    return db, statements


def verify():
    db, sql = generated_database()

    def rows(method, *args):
        return db.execute(sql[method], args).fetchall()

    def plan(method, *args):
        return " ".join(x[-1] for x in db.execute("EXPLAIN QUERY PLAN " + sql[method], args))

    # ID, book, direction, cents, category, labels, time, source. All other fields stay constant.
    insert = """INSERT INTO bills VALUES (?,?,?,?,?,?,0,0,?,'note','[]',0,0,?,0,'',0,'text','wallet',0,0,0)"""
    db.executemany(insert, [
        (1, 1, 0, 100, 2, "[1,2]", 10, 0),
        (2, 1, 0, 200, 3, "[2, 1, 3]", 20, 0),
        (3, 1, 0, 300, 4, "[2,1]", 20, 2),
        (4, 1, 1, 100, 5, "[1]", 20, 0),
        (5, 1, 2, 100, 6, "[11]", 21, 0),
        (6, 1, 0, 777, 7, "[]", 22, 3),
        (7, 1, 0, 0, 8, "[]", 22, 0),
        (8, 2, 0, 888, 9, "[1]", 22, 0),
    ])
    assert rows("findRecentCategoryIdByTag", 1, 1) == [(5,)]
    hits = rows("taggedBills", 1, 1)
    assert sorted(i for i, _ in hits) == [1, 2, 3, 4]
    for bill_id, tags in hits:
        rows("updateTags", json.dumps([i for i in json.loads(tags) if i != 1]), bill_id)
    assert not rows("taggedBills", 1, 1)
    assert rows("taggedBills", 2, 1) == [(8, "[1]")]
    assert rows("taggedBills", 1, 11) == [(5, "[11]")]
    assert db.execute("SELECT tag_ids_json, remark, ocr_raw_text FROM bills WHERE bill_id=2").fetchone() == (
        "[2, 3]", "note", "text"
    )
    assert rows("expenseSummary", 20, 22, 20, 22, 1, 3, 10, 22) == [(600, 500, 2)]
    assert rows("expenseSummary", 20, 22, 20, 22, 3, 3, 10, 22) == [(0, 0, 0)]
    assert rows("countByTimeRange", 1, 20, 22) == [(6,)]
    assert rows("lastExpenseBetween", 1, 3, 10, 22) == [(300, "note")]
    assert sorted(r[1] for r in rows("observeReportRows", 1, 20, 22, 3)) == [100, 200, 300]
    assert [r[0] for offset in (0, 2) for r in rows("queryPaged", 1, 20, 20, 2, offset)] == [4, 3, 2]
    assert [r[0] for r in rows("receiptCandidates", 1, 100, 0, 10, 22)] == [1]
    print("PASS tag, direction, adjustment, time bounds, empty book, cross-book isolation, stable paging")

    size = 100_000
    db.executemany(insert, ((i + 8, 3, 0, i % 499 + 1, 1, "[1]" if i % 1000 == 0 else "[]", i * 1000, 2)
                            for i in range(1, size + 1)))
    for name, args, expected in [
        ("countByTimeRange", (3, 0, size * 1000), 1),
        ("queryPaged", (3, 0, size * 1000, 50, 0), 50),
        ("findByTimeRange", (3, 49_910_000, 50_090_000), 181),
        ("receiptCandidates", (3, 101, 0, 49_910_000, 50_090_000), 1),
        ("observeReportRows", (3, 49_910_000, 50_090_000, 3), 181),
        ("taggedBills", (3, 1), 100),
    ]:
        result = rows(name, *args)
        detail = plan(name, *args)
        assert len(result) == expected and "SEARCH bills" in detail, (name, len(result), detail)
        if name == "queryPaged":
            assert "TEMP B-TREE" not in detail
        print(f"{name}: {len(result)} rows x {len(result[0])} columns; {detail}")


if __name__ == "__main__":
    verify()
