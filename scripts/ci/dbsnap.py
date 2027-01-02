#!/usr/bin/env python3
"""Compares Paishe's data before and after an update (emulator test).

  dbsnap.py snap <paishe.db> <out.json>     rows of every table (the -wal file next to the db is read too)
  dbsnap.py compare <before.json> <after.json>
      Fails unless every row that was there before is still there after (compared on the columns both have),
      and every table is still there. New tables/columns/rows are fine (migrations may add them).
"""
import json
import sqlite3
import sys


def snap(db, out):
    con = sqlite3.connect(f"file:{db}?mode=ro", uri=True)
    tables = [r[0] for r in con.execute("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'")]
    data = {}
    for t in tables:
        cols = [r[1] for r in con.execute(f'PRAGMA table_info("{t}")')]
        rows = [list(map(lambda v: v if not isinstance(v, bytes) else v.hex(), r)) for r in con.execute(f'SELECT * FROM "{t}"')]
        data[t] = {"columns": cols, "rows": rows}
    json.dump(data, open(out, "w"), indent=1, default=str)
    print("tables:", {t: len(v["rows"]) for t, v in data.items()})


def compare(a, b):
    before, after = json.load(open(a)), json.load(open(b))
    bad = []
    for t, v in before.items():
        if t not in after:
            bad.append(f"table {t} is gone")
            continue
        common = [c for c in v["columns"] if c in after[t]["columns"]]
        ib = [v["columns"].index(c) for c in common]
        ia = [after[t]["columns"].index(c) for c in common]
        have = {json.dumps([r[i] for i in ia], default=str) for r in after[t]["rows"]}
        missing = [r for r in v["rows"] if json.dumps([r[i] for i in ib], default=str) not in have]
        if missing:
            bad.append(f"table {t}: {len(missing)} of {len(v['rows'])} rows missing or changed, e.g. {missing[0]}")
    total = sum(len(v["rows"]) for v in before.values())
    if bad:
        print("DATA LOST:\n  " + "\n  ".join(bad))
        sys.exit(1)
    print(f"all data kept: {total} rows in {len(before)} tables are still there")


if __name__ == "__main__":
    {"snap": snap, "compare": compare}[sys.argv[1]](*sys.argv[2:])
