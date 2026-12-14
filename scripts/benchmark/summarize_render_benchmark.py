#!/usr/bin/env python3
"""Summarize raw RenderBenchmark CSV files.

Usage: summarize_render_benchmark.py <csv> [<csv>...]
Values are milliseconds per frame except heap bytes and server tick nanoseconds.
`item_ber_nanos`, `fluid_ber_nanos`, and `pipe_mesh_nanos` are wall-clock elapsed time;
their `*_cpu_nanos` counterparts are thread CPU time when present.
"""
import csv, statistics, sys
from pathlib import Path

def percentile(values, q):
    if not values: return 0.0
    values = sorted(values)
    pos = (len(values) - 1) * q / 100.0
    lo = int(pos)
    hi = min(lo + 1, len(values) - 1)
    return values[lo] * (hi - pos) + values[hi] * (pos - lo)

def summarize(path):
    rows = list(csv.DictReader(open(path)))
    if not rows: raise SystemExit(f"no rows: {path}")
    def series(name):
        return [int(r[name]) if name in r and r[name] not in ("", None) else 0 for r in rows]
    def ms(name): return [v / 1_000_000 for v in series(name)]
    out = {"file": str(path), "frames": len(rows)}
    for key in [
        "frame_nanos", "render_thread_cpu_nanos",
        "item_ber_nanos", "item_ber_cpu_nanos",
        "fluid_ber_nanos", "fluid_ber_cpu_nanos",
        "pipe_mesh_nanos", "pipe_mesh_cpu_nanos",
    ]:
        vals = ms(key)
        out[key.replace("_nanos", "_mean_ms")] = statistics.fmean(vals)
        out[key.replace("_nanos", "_median_ms")] = percentile(vals, 50)
        out[key.replace("_nanos", "_p95_ms")] = percentile(vals, 95)
        out[key.replace("_nanos", "_p99_ms")] = percentile(vals, 99)
        out[key.replace("_nanos", "_stdev_ms")] = statistics.stdev(vals) if len(vals) > 1 else 0.0
    out["fps_from_mean_frame"] = 1000.0 / out["frame_mean_ms"] if out["frame_mean_ms"] else 0.0
    for key in [
        "item_ber_calls", "fluid_ber_calls", "traveling_items", "nonempty_fluid_pipes",
        "mesh_quads", "pipe_mesh_invalidations", "pipe_mesh_bakes",
    ]:
        vals = series(key)
        out[key + "_mean"] = statistics.fmean(vals)
    gc_delta = series("gc_count")[-1] - series("gc_count")[0]
    gc_ms_delta = series("gc_time_ms")[-1] - series("gc_time_ms")[0]
    heap_delta = series("heap_used_bytes")[-1] - series("heap_used_bytes")[0]
    elapsed_seconds = sum(series("frame_nanos")) / 1_000_000_000
    out["render_thread_allocated_bytes_mean"] = statistics.fmean(series("render_thread_allocated_bytes"))
    out["gc_collections_delta"] = gc_delta
    out["gc_collections_per_second"] = gc_delta / elapsed_seconds if elapsed_seconds > 0 else 0.0
    out["gc_time_delta_ms"] = gc_ms_delta
    out["gc_time_ms_per_second"] = gc_ms_delta / elapsed_seconds if elapsed_seconds > 0 else 0.0
    out["heap_used_delta_bytes"] = heap_delta
    out["server_avg_tick_mean_ms"] = statistics.fmean(series("server_avg_tick_nanos")) / 1_000_000
    return out

all_rows = [summarize(Path(p)) for p in sys.argv[1:]]
keys = [
    "file", "frames", "fps_from_mean_frame", "frame_mean_ms", "frame_median_ms", "frame_p95_ms", "frame_p99_ms", "frame_stdev_ms",
    "render_thread_cpu_mean_ms", "render_thread_cpu_stdev_ms", "render_thread_allocated_bytes_mean",
    "item_ber_mean_ms", "item_ber_cpu_mean_ms", "fluid_ber_mean_ms", "fluid_ber_cpu_mean_ms",
    "pipe_mesh_mean_ms", "pipe_mesh_cpu_mean_ms",
    "item_ber_calls_mean", "fluid_ber_calls_mean", "traveling_items_mean", "nonempty_fluid_pipes_mean",
    "mesh_quads_mean", "pipe_mesh_invalidations_mean", "pipe_mesh_bakes_mean",
    "gc_collections_delta", "gc_collections_per_second", "gc_time_delta_ms", "gc_time_ms_per_second",
    "heap_used_delta_bytes", "server_avg_tick_mean_ms",
]
print(",".join(keys))
for row in all_rows:
    print(",".join(str(round(row[k], 4)) if isinstance(row[k], float) else str(row[k]) for k in keys))
