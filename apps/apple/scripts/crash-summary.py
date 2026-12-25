#!/usr/bin/env python3
"""Prints why the app ended and where, from the crash reports (.ips) given, for a CI log."""
import json
import os
import sys

for path in sys.argv[1:]:
    if not os.path.exists(path):
        continue
    with open(path) as f:
        f.readline()  # A one-line header comes before the report itself.
        report = json.load(f)
    print("==", os.path.basename(path), report.get("captureTime"))
    print("exception:", report.get("exception"), "termination:", report.get("termination"), "asi:", report.get("asi"))
    images = report.get("usedImages", [])
    for thread in report.get("threads", []):
        if not thread.get("triggered"):
            continue
        print("thread:", thread.get("name") or thread.get("queue"))
        for frame in thread.get("frames", [])[:40]:
            image = images[frame["imageIndex"]].get("name", "?") if frame.get("imageIndex", -1) < len(images) else "?"
            print("  ", image, frame.get("symbol", hex(frame.get("imageOffset", 0))), frame.get("sourceFile", ""), frame.get("sourceLine", ""))
