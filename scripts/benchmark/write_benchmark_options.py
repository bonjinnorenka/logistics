#!/usr/bin/env python3
"""Apply the standardized render-benchmark video options to a client run directory.

Usage: write_benchmark_options.py <client-run-directory>
Fixed values: VSync off, FPS limit 260, render/simulation distance 8, clouds off, minimal particles.
"""
import sys
from pathlib import Path

if len(sys.argv) != 2:
    raise SystemExit(__doc__)
path = Path(sys.argv[1]) / "options.txt"
values = {
    "enableVsync": "false",
    "onboardAccessibility": "false",
    "maxFps": "260",
    "particles": "2",
    "renderClouds": '"false"',
    "renderDistance": "8",
    "simulationDistance": "8",
}
lines = path.read_text().splitlines() if path.exists() else []
seen = set()
out = []
for line in lines:
    key = line.split(":", 1)[0]
    if key in values:
        out.append(f"{key}:{values[key]}")
        seen.add(key)
    else:
        out.append(line)
for key, value in values.items():
    if key not in seen:
        out.append(f"{key}:{value}")
path.write_text("\n".join(out) + "\n")
print(path)
