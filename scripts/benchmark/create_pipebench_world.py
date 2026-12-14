#!/usr/bin/env python3
"""Create deterministic pipe render benchmark datapacks inside an existing world.

Usage: create_pipebench_world.py <world-save-directory>
Then run `/reload` and one of:
  /function pipebench:setup_empty
  /function pipebench:setup_100
  /function pipebench:setup_1000
  /function pipebench:setup_5000
Each non-empty layout is half copper item pipes and half copper fluid pipes.
The fixed camera is vertically above the center at y=125.
"""
from pathlib import Path
import sys

if len(sys.argv) != 2:
    raise SystemExit(__doc__)
world = Path(sys.argv[1])
(world / "logistics-render-benchmark-world.marker").write_text("pipe render benchmark world\n")
root = world / "datapacks" / "pipebench"
functions = root / "data" / "pipebench" / "function"
functions.mkdir(parents=True, exist_ok=True)
(root / "pack.mcmeta").write_text('{"pack":{"pack_format":48,"description":"pipe benchmark"}}' + chr(10))

def base():
    return [
        "fill -55 99 -55 55 105 55 minecraft:air",
        "fill -55 100 -55 55 100 55 minecraft:stone",
    ]

def write(name, lines):
    lines = base() + lines + ["tp @p 0.5 125 0.5 0 90"]
    newline = chr(10)
    (functions / f"{name}.mcfunction").write_text(newline.join(lines) + newline)
    print(f"wrote {len(lines)} commands to {functions / (name + '.mcfunction')}")

write("setup_empty", [])

# 100 pipes in a compact 10×10 footprint: 50 item and 50 fluid.
lines=[]
for z in range(-5, 0):
    lines.append(f"fill -4 101 {z} 5 101 {z} logistics:pipe/copper_transport_pipe")
for z in range(0, 5):
    lines.append(f"fill -4 101 {z} 5 101 {z} logistics:pipe/copper_fluid_pipe")
write("setup_100", lines)

# 1,000 pipes in a compact 50×20 footprint: 500 item and 500 fluid.
lines=[]
for z in range(-10, 0):
    lines.append(f"fill -24 101 {z} 25 101 {z} logistics:pipe/copper_transport_pipe")
for z in range(0, 10):
    lines.append(f"fill -24 101 {z} 25 101 {z} logistics:pipe/copper_fluid_pipe")
write("setup_1000", lines)

# 5,000 pipes: twenty-five adjacent rows of each type. Rows are contiguous so
# all pipes are inside vanilla's 64-block BER distance from the fixed camera.
lines=[]
for z in range(-25, 0):
    lines.append(f"fill -49 101 {z} 50 101 {z} logistics:pipe/copper_transport_pipe")
for z in range(0, 25):
    lines.append(f"fill -49 101 {z} 50 101 {z} logistics:pipe/copper_fluid_pipe")
write("setup_5000", lines)
