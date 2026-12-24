#!/usr/bin/env python3
"""Print the centre 'x y' of the first UI node whose text equals argv[2], from a uiautomator dump (argv[1])."""
import re
import sys

xml = open(sys.argv[1], encoding="utf-8", errors="ignore").read()
want = sys.argv[2]
for m in re.finditer(r'<node [^>]*>', xml):
    node = m.group(0)
    t = re.search(r' text="([^"]*)"', node)
    b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node)
    # case-insensitive: some buttons are drawn in capitals (Android then reports them that way)
    if t and b and t.group(1).strip().lower() == want.lower():
        x1, y1, x2, y2 = map(int, b.groups())
        print((x1 + x2) // 2, (y1 + y2) // 2)
        sys.exit(0)
sys.exit(1)
