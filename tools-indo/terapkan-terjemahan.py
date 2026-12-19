#!/usr/bin/env python3
"""Terapkan terjemahan Indonesia ke source muse-switcher (lucaisgrowing).
Pakai: python3 terapkan-terjemahan.py [path-repo]
Hanya mengganti string UI Mandarin persis seperti di kamus; tidak mengubah
fitur/desain/perilaku. String pencocok halaman Muse di muse_bridge.js
sengaja dilewati. Laporkan string Mandarin baru yang belum ada di kamus
(supaya rilis berikutnya ketahuan ada string baru)."""
import os, re, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from terjemahan_id import TERJEMAHAN, TERJEMAHAN_BERSARANG

repo = sys.argv[1] if len(sys.argv) > 1 else os.path.join(
    os.path.dirname(os.path.abspath(__file__)), "repo")
root = os.path.join(repo, "android/app/src/main")
cjk = re.compile(r"[\u4e00-\u9fff]")
diganti = 0
sisa = {}
for dp, dn, fn in os.walk(root):
    for f in fn:
        if not f.endswith((".kt", ".xml")):
            continue
        p = os.path.join(dp, f)
        t = open(p, encoding="utf-8").read()
        asal = t
        for zh, idn in TERJEMAHAN_BERSARANG.items():
            if zh in t:
                t = t.replace(zh, idn); diganti += 1
        for zh, idn in TERJEMAHAN.items():
            n = t.count('"' + zh + '"')
            if n:
                t = t.replace('"' + zh + '"', '"' + idn + '"')
                diganti += n
        if t != asal:
            open(p, "w", encoding="utf-8").write(t)
        for m in re.finditer(r'"((?:[^"\\\n]|\\.)*)"', t):
            if cjk.search(m.group(1)):
                sisa.setdefault(m.group(1), []).append(
                    os.path.relpath(p, repo))
print(f"string diganti: {diganti}")
print(f"sisa string Mandarin di UI (.kt/.xml): {len(sisa)}")
for s, loc in sisa.items():
    print(" SISA:", repr(s), loc)
