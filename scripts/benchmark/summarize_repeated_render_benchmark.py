#!/usr/bin/env python3
"""Aggregate repeated render-benchmark CSVs whose names end in _r<repetition>."""
import csv, re, statistics, sys
from collections import defaultdict
from pathlib import Path

def percentile(values, q):
    values = sorted(values)
    if not values: return 0.0
    pos = (len(values) - 1) * q / 100.0
    lo = int(pos)
    hi = min(lo + 1, len(values) - 1)
    return values[lo] * (hi - pos) + values[hi] * (pos - lo)

def one(path):
    rows = list(csv.DictReader(open(path)))
    def ints(name):
        return [int(r[name]) if name in r and r[name] not in ('', None) else 0 for r in rows]
    frames = ints('frame_nanos')
    wall = ints('measurement_wall_nanos') if 'measurement_wall_nanos' in rows[0] else []
    elapsed = wall[-1] / 1e9 if wall and wall[-1] > 0 else sum(frames) / 1e9
    gc = ints('gc_count')
    return {
        'frames': len(rows),
        'frame_mean_ms': statistics.fmean(frames) / 1e6,
        'frame_median_ms': percentile(frames, 50) / 1e6,
        'frame_p95_ms': percentile(frames, 95) / 1e6,
        'frame_p99_ms': percentile(frames, 99) / 1e6,
        'render_cpu_mean_ms': statistics.fmean(ints('render_thread_cpu_nanos')) / 1e6,
        'item_ber_mean_ms': statistics.fmean(ints('item_ber_nanos')) / 1e6,
        'fluid_ber_mean_ms': statistics.fmean(ints('fluid_ber_nanos')) / 1e6,
        'alloc_mb_per_frame': statistics.fmean(ints('render_thread_allocated_bytes')) / 1e6,
        'gc_collections_per_second': (gc[-1] - gc[0]) / elapsed if elapsed else 0.0,
        'server_tick_mean_ms': statistics.fmean(ints('server_avg_tick_nanos')) / 1e6,
    }

groups = defaultdict(list)
for arg in sys.argv[1:]:
    path = Path(arg)
    match = re.match(r'(?:followup_)?logistics-render-benchmark-(.+)_r(\d+)\.csv$', path.name)
    if not match:
        raise SystemExit(f'not a repeated benchmark CSV: {path}')
    groups[match.group(1)].append(one(path))

keys = ['frames','frame_mean_ms','frame_median_ms','frame_p95_ms','frame_p99_ms','render_cpu_mean_ms',
        'item_ber_mean_ms','fluid_ber_mean_ms','alloc_mb_per_frame','gc_collections_per_second','server_tick_mean_ms']
print('group,repetitions,' + ','.join(k + '_mean' for k in keys) + ',' + ','.join(k + '_stdev' for k in keys))
for group in sorted(groups):
    rows = groups[group]
    means = [statistics.fmean(row[k] for row in rows) for k in keys]
    stdevs = [statistics.stdev([row[k] for row in rows]) if len(rows) > 1 else 0.0 for k in keys]
    print(group + ',' + str(len(rows)) + ',' + ','.join(f'{v:.4f}' for v in means) + ',' + ','.join(f'{v:.4f}' for v in stdevs))
