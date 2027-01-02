#!/usr/bin/env python3
"""Prints which certificates sign an APK, per signature scheme, as JSON (SHA-256 of each certificate).

  apkcert.py <apk>                      -> {"v2": [...], "v3": [...], "v31": [...]}
  apkcert.py <apk> --expect v31=<hex> --expect v2=<hex>   -> exit 1 unless every listed scheme has exactly that one cert

Reads the APK Signing Block directly (no Android tools needed). v3.1 (key rotation for Android 13+) has its own block.
"""
import hashlib
import json
import struct
import sys

IDS = {0x7109871A: "v2", 0xF05368C0: "v3", 0x1B93AD61: "v31"}


def blocks(data):
    eocd = data.rfind(b"PK\x05\x06")
    if eocd < 0:
        raise SystemExit("not a zip")
    cd_off = struct.unpack("<I", data[eocd + 16:eocd + 20])[0]
    if data[cd_off - 16:cd_off] != b"APK Sig Block 42":
        return {}
    size = struct.unpack("<Q", data[cd_off - 24:cd_off - 16])[0]
    p, end, out = cd_off - size - 8 + 8, cd_off - 24, {}
    while p < end:
        ln = struct.unpack("<Q", data[p:p + 8])[0]
        bid = struct.unpack("<I", data[p + 8:p + 12])[0]
        out[bid] = data[p + 12:p + 8 + ln]
        p += 8 + ln
    return out


def lp(b, o):
    n = struct.unpack("<I", b[o:o + 4])[0]
    return b[o + 4:o + 4 + n], o + 4 + n


def certs(blob):
    signers, _ = lp(blob, 0)
    o, res = 0, []
    while o < len(signers):
        s, o = lp(signers, o)
        signed_data, _ = lp(s, 0)
        _digests, q = lp(signed_data, 0)
        cs, _ = lp(signed_data, q)
        c = 0
        while c < len(cs):
            cert, c = lp(cs, c)
            res.append(hashlib.sha256(cert).hexdigest())
    return res


def main():
    apk = sys.argv[1]
    found = {name: [] for name in IDS.values()}
    for bid, blob in blocks(open(apk, "rb").read()).items():
        if bid in IDS:
            found[IDS[bid]] = certs(blob)
    print(json.dumps(found))
    args = sys.argv[2:]
    ok = True
    while args:
        if args[0] != "--expect" or len(args) < 2:
            raise SystemExit("usage: apkcert.py <apk> [--expect scheme=hex ...]")
        scheme, want = args[1].split("=", 1)
        if found.get(scheme) != [want.strip().lower()]:
            print(f"WRONG KEY: {scheme} is signed by {found.get(scheme)}, expected {want}", file=sys.stderr)
            ok = False
        args = args[2:]
    sys.exit(0 if ok else 1)


if __name__ == "__main__":
    main()
