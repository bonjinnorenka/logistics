#!/usr/bin/env python3
"""Write per-client Logistics pipe render settings for a benchmark run.

Usage: write_render_settings.py <run-directory> <items:true|false> <fluids:true|false> <bodies:true|false> <distance>
"""
import json, sys
from pathlib import Path

if len(sys.argv) != 6:
    raise SystemExit(__doc__)
run = Path(sys.argv[1])
settings = {
    "renderTransportItems": sys.argv[2] == "true",
    "renderTransportFluids": sys.argv[3] == "true",
    "renderPipeBodies": sys.argv[4] == "true",
    "dynamicRenderDistance": int(sys.argv[5]),
}
path = run / "config" / "logistics-client-render.json"
path.parent.mkdir(parents=True, exist_ok=True)
path.write_text(json.dumps(settings, indent=2) + "\n")
print(path)
