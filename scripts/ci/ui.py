#!/usr/bin/env python3
"""Reads a uiautomator dump (argv[1]).

  ui.py dump.xml tap id:<resource-id-end> | text:<exact text, any case> | desc:<content-desc contains>   -> "x y"
  ui.py dump.xml read id:<resource-id-end>        -> the node's text, then its content-desc
Exit 1 when not found.
"""
import html
import re
import sys

xml = open(sys.argv[1], encoding="utf-8", errors="ignore").read()
mode, want = sys.argv[2], sys.argv[3]
kind, value = want.split(":", 1)


def attr(node, name):
    m = re.search(rf' {name}="([^"]*)"', node)
    return html.unescape(m.group(1)) if m else ""


for m in re.finditer(r"<node [^>]*>", xml):
    node = m.group(0)
    if kind == "id":
        ok = attr(node, "resource-id").endswith("/" + value) or attr(node, "resource-id") == value
    elif kind == "text":
        ok = attr(node, "text").strip().lower() == value.lower()
    else:
        ok = value.lower() in attr(node, "content-desc").lower()
    if not ok:
        continue
    if mode == "read":
        print(attr(node, "text"), "|", attr(node, "content-desc"))
        sys.exit(0)
    b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node)
    if b:
        x1, y1, x2, y2 = map(int, b.groups())
        print((x1 + x2) // 2, (y1 + y2) // 2)
        sys.exit(0)
sys.exit(1)
