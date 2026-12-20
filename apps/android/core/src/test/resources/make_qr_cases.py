"""Writes qr-cases.json: QR codes made by the Python qrcode library (byte mode, level M), which Qr.kt must match.

Run from the repo root after `pip install qrcode`:  python3 apps/android/core/src/test/resources/make_qr_cases.py
"""
import hashlib
import json
import os
import sys

import qrcode
from qrcode.util import MODE_8BIT_BYTE, QRData

sys.path.insert(0, os.path.join(os.path.dirname(__file__), "../../../../../../spec"))
import reference  # noqa: E402

theme = reference.derive_theme("Harbor at night", {"bg": "#0A121C", "surface": "#0F1A27", "text": "#EAF1F7", "accent": "#5FB3C9"})
texts = [
    "Siphon",
    "siphon://theme/abc",
    "Thème café — 🎬 ünïcödé",
    reference.theme_link(theme),
    reference.theme_link(reference.derive_theme("A much longer theme name for testing", {"bg": "#F6F1E6", "surface": "#FFFDF8", "text": "#1F2620", "accent": "#9A7430"})),
    "x" * 180,  # the most level M version 9 holds in byte mode
    "x" * 181,  # one more needs version 10, with 16-bit lengths
    "".join(chr(33 + (i * 7) % 90) for i in range(300)),
    "".join(chr(48 + (i * 13) % 75) for i in range(1000)),
    "https://github.com/au12/Siphon",
]
cases = []
for text in texts:
    qr = qrcode.QRCode(error_correction=qrcode.constants.ERROR_CORRECT_M, border=0)
    qr.add_data(QRData(text.encode("utf-8"), mode=MODE_8BIT_BYTE))
    qr.make(fit=True)
    rows = ["".join("1" if m else "0" for m in row) for row in qr.modules]
    # Which mask the library picked, read back from the format bits.
    case = {"text": text, "version": qr.version, "sha256": hashlib.sha256("\n".join(rows).encode()).hexdigest()}
    if qr.version <= 3:
        case["rows"] = rows
    cases.append(case)
path = os.path.join(os.path.dirname(__file__), "qr-cases.json")
with open(path, "w", encoding="utf-8") as f:
    json.dump(cases, f, ensure_ascii=False, indent=1)
    f.write("\n")
print("wrote", len(cases), "cases:", [c["version"] for c in cases])
