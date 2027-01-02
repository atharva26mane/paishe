#!/usr/bin/env python3
"""Writes latest.json, the file Paishe Updater reads (format: docs/UPDATES.md).

latest_json.py --tag v0.10.0 \
  --app com.paishe.app:out/paishe.apk:paishe-v0.10.0-arm64.apk:1000:0.10.0:release-notes/v0.10.0.md \
  --app com.paishe.updater:out/updater.apk:paishe-updater-v1.0.0.apk:1:1.0.0:updater/notes.md \
  [--sha-override com.paishe.app=<hex>] [--code-override com.paishe.app=<n>]   (only for emulator tests)

Notes: the lines starting with "- " in the notes file (markdown), at most 8, markdown marks removed, 300 chars each.
"""
import argparse
import hashlib
import json
import os
import re
import sys

REPO = "atharva26mane/paishe"
PACKAGES = ("com.paishe.app", "com.paishe.updater")


def notes_from(path):
    out = []
    for line in open(path, encoding="utf-8"):
        line = line.strip()
        if not line.startswith("- "):
            continue
        text = re.sub(r"[*_`]", "", line[2:]).strip()
        text = re.sub(r"\[([^\]]+)\]\([^)]*\)", r"\1", text)  # [text](link) -> text
        if text:
            out.append(text[:300])
        if len(out) == 8:
            break
    if not out:
        sys.exit(f"{path}: no '- ' lines for the notes")
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--tag", required=True)
    ap.add_argument("--app", action="append", required=True)
    ap.add_argument("--sha-override", action="append", default=[])
    ap.add_argument("--code-override", action="append", default=[])
    a = ap.parse_args()
    if not re.fullmatch(r"v\d+\.\d+\.\d+", a.tag):
        sys.exit("tag must look like v1.2.3")
    sha_over = dict(x.split("=", 1) for x in a.sha_override)
    code_over = dict(x.split("=", 1) for x in a.code_override)
    apps = []
    for spec in a.app:
        pkg, path, asset, code, name, notes = spec.split(":", 5)
        if pkg not in PACKAGES:
            sys.exit(f"unknown package {pkg}")
        if not re.fullmatch(r"[A-Za-z0-9._-]{1,100}\.apk", asset):
            sys.exit(f"bad asset name {asset}")
        data = open(path, "rb").read()
        apps.append({
            "package": pkg,
            "versionCode": int(code_over.get(pkg, code)),
            "versionName": name,
            "apk": f"https://github.com/{REPO}/releases/download/{a.tag}/{asset}",
            "size": len(data),
            "sha256": sha_over.get(pkg, hashlib.sha256(data).hexdigest()),
            "notes": notes_from(notes),
        })
    print(json.dumps({
        "schema": 1,
        "tag": a.tag,
        "releasePage": f"https://github.com/{REPO}/releases/tag/{a.tag}",
        "apps": apps,
    }, indent=2, ensure_ascii=False))


if __name__ == "__main__":
    main()
