#!/usr/bin/env python3
"""Aggregate same-runner before/after transport benchmark JSONL files."""

from __future__ import annotations

import json
import statistics
import sys
from collections import defaultdict
from pathlib import Path

METRICS = ("measuredSpeed", "itemsPerSecond", "avgMspt", "p50Mspt", "p95Mspt", "p99Mspt", "gcCount", "gcTimeMs")


def load(path: Path) -> dict[tuple[str, str, str], list[dict]]:
    rows: dict[tuple[str, str, str], list[dict]] = defaultdict(list)
    if not path.exists():
        return rows
    for line in path.read_text().splitlines():
        if not line.strip():
            continue
        row = json.loads(line)
        rows[(str(row["distance"]), row["speedSetting"], row["load"])].append(row)
    return rows


def median(rows: list[dict], metric: str) -> float:
    if not rows or any(metric not in row for row in rows):
        return float("nan")
    return statistics.median(float(row[metric]) for row in rows)


def main() -> int:
    before_path = Path(sys.argv[1]) if len(sys.argv) > 1 else Path("before.jsonl")
    after_path = Path(sys.argv[2]) if len(sys.argv) > 2 else Path("after.jsonl")
    output = Path(sys.argv[3]) if len(sys.argv) > 3 else Path("benchmark-comparison.md")
    before = load(before_path)
    after = load(after_path)
    keys = sorted(set(before) | set(after), key=lambda k: (int(k[0]), k[1], k[2]))

    lines = [
        "# Transport benchmark comparison",
        "",
        "Before and after ran sequentially on the same GitHub-hosted runner. Do not compare these absolute values with runs from other runners.",
        "",
        "| distance | speed setting | load | metric | before | after | delta |",
        "|---:|---|---|---|---:|---:|---:|",
    ]
    for key in keys:
        for metric in METRICS:
            b = median(before[key], metric) if key in before else float("nan")
            a = median(after[key], metric) if key in after else float("nan")
            delta = a - b if b == b and a == a else float("nan")
            lines.append(f"| {key[0]} | {key[1]} | {key[2]} | {metric} | {b:.6g} | {a:.6g} | {delta:.6g} |")
    output.write_text("\n".join(lines) + "\n")
    print(output.read_text())
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
